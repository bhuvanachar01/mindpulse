param(
  [Parameter(Mandatory)] [string]$Log,
  # ';'-separated steps: listen:<s> | op:<opcode hex>:<s to listen after> | read:<s>
  # e.g. "listen:40" or "op:05:1;op:02:20;op:04:2;op:06:1"
  [string]$Steps = "listen:30",
  [double]$ScanSeconds = 20
)
# Laptop-side BLE central for the AIMH protocol v1 GATT service, using the
# Bluetooth LE API built into Windows 10/11 (nothing to install). It scans for
# the service UUID, connects, reads DEVICE_INFO, subscribes to STATUS, ECG and
# GSR, runs the steps, then unsubscribes and disconnects.
#
# Windows PowerShell 5.1 can call the Bluetooth API but cannot subscribe to its
# events, so a small compiled sink (plain .NET, no Windows SDK) receives them on
# the Bluetooth threads and queues them; this script drains the queue.
#
# Every value is logged unchanged, as hex, one per line:
#   N <host_ms> <status|ecg|gsr> <hex>      notification (host_ms = when it arrived)
#   R <host_ms> <device_info|status> <hex>  read
# Lines starting with ">>>" are host annotations. Decode with tools/ble_session.py.
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Runtime.WindowsRuntime
[void][Windows.Devices.Bluetooth.BluetoothLEDevice, Windows.Devices.Bluetooth, ContentType = WindowsRuntime]
[void][Windows.Devices.Bluetooth.Advertisement.BluetoothLEAdvertisementWatcher, Windows.Devices.Bluetooth, ContentType = WindowsRuntime]
[void][Windows.Devices.Bluetooth.GenericAttributeProfile.GattSession, Windows.Devices.Bluetooth, ContentType = WindowsRuntime]
[void][Windows.Storage.Streams.DataReader, Windows.Storage.Streams, ContentType = WindowsRuntime]
if (-not ('AimhEventSink' -as [type])) {
  Add-Type -TypeDefinition @'
using System;
using System.Collections.Concurrent;
using System.Diagnostics;
using System.Runtime.InteropServices;
[ComImport, Guid("905a0fe0-bc53-11df-8c49-001e4fc686da"), InterfaceType(ComInterfaceType.InterfaceIsIInspectable)]
public interface IAimhBuffer { uint Capacity { get; } uint Length { get; set; } }
[ComImport, Guid("905a0fef-bc53-11df-8c49-001e4fc686da"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
public interface IAimhBufferByteAccess { IntPtr Buffer(); }
public class AimhEventSink {
    public readonly ConcurrentQueue<object[]> Queue = new ConcurrentQueue<object[]>();
    public readonly Stopwatch Clock = Stopwatch.StartNew();
    public Delegate Handler(Type delegateType, string tag) {
        return Delegate.CreateDelegate(delegateType, new Tagged(this, tag), typeof(Tagged).GetMethod("On"));
    }
    // Windows.Storage.Streams.IBuffer -> bytes, through the COM byte-access interface.
    public static byte[] BufferBytes(object buffer) {
        uint n = ((IAimhBuffer)buffer).Length;
        byte[] b = new byte[n];
        if (n > 0) Marshal.Copy(((IAimhBufferByteAccess)buffer).Buffer(), b, 0, (int)n);
        return b;
    }
    public static string Hex(object buffer) { return BitConverter.ToString(BufferBytes(buffer)).Replace("-", "").ToLowerInvariant(); }
    public static void Fill(object buffer, byte[] bytes) {
        Marshal.Copy(bytes, 0, ((IAimhBufferByteAccess)buffer).Buffer(), bytes.Length);
        ((IAimhBuffer)buffer).Length = (uint)bytes.Length;
    }
    public class Tagged {
        private readonly AimhEventSink sink; private readonly string tag;
        public Tagged(AimhEventSink sink, string tag) { this.sink = sink; this.tag = tag; }
        // Value notifications are converted here, on the Bluetooth thread, while the buffer is certainly valid.
        public void On(object sender, object args) {
            object payload = args;
            var p = args == null ? null : args.GetType().GetProperty("CharacteristicValue");
            if (p != null) {
                try { payload = Hex(p.GetValue(args, null)); } catch (Exception e) { payload = "ERROR " + e.Message; }
            }
            sink.Queue.Enqueue(new object[] { sink.Clock.ElapsedMilliseconds, tag, payload });
        }
    }
}
'@
}

$SUFFIX = '-a512-410a-b948-c2e51a5ed046'
$UUID = [ordered]@{ device_info = "28aa0002$SUFFIX"; status = "28aa0003$SUFFIX"; ecg = "28aa0004$SUFFIX"
                    gsr = "28aa0005$SUFFIX"; control = "28aa0006$SUFFIX" }
$SERVICE = [Guid]"28aa0001$SUFFIX"
$Uncached = [Windows.Devices.Bluetooth.BluetoothCacheMode]::Uncached
$NS = 'Windows.Devices.Bluetooth.GenericAttributeProfile'

$asTask = [System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
  $_.Name -eq 'AsTask' -and $_.IsGenericMethod -and $_.GetParameters().Count -eq 1 -and
  $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' } | Select-Object -First 1
function Await($op, [string]$resultType) {
  $task = $asTask.MakeGenericMethod([type]$resultType).Invoke($null, @($op))
  try {
    $done = $task.Wait(15000)
  } catch {
    $e = $_.Exception
    while ($e.InnerException) { $e = $e.InnerException }
    throw ("{0} failed: {1} (HRESULT 0x{2:X8})" -f $resultType.Split('.')[-1], $e.Message.Trim(), $e.HResult)
  }
  if (-not $done) { throw "$($resultType.Split('.')[-1]) timed out" }
  $task.Result
}
function Hex($buffer) { [AimhEventSink]::Hex($buffer) }

$sink = New-Object AimhEventSink
$w = New-Object System.IO.StreamWriter($Log, $false, (New-Object System.Text.UTF8Encoding($false)))
$w.AutoFlush = $true
function Ms { $sink.Clock.ElapsedMilliseconds }
function Note([string]$msg) { $w.WriteLine((">>> host t={0:F3} s: {1}" -f $sink.Clock.Elapsed.TotalSeconds, $msg)) }

$dev = $null; $session = $null; $svc = $null; $chars = @{}
function Drain {
  $item = $null
  while ($sink.Queue.TryDequeue([ref]$item)) {
    $ms, $tag, $a = $item
    if ($tag -eq 'conn') { Note "connection status: $($dev.ConnectionStatus)" }
    elseif ($tag -ne 'adv') { $w.WriteLine("N $ms $tag $a") }
  }
}
function Pump([double]$seconds) {
  $end = $sink.Clock.Elapsed.TotalSeconds + $seconds
  do { Drain; Start-Sleep -Milliseconds 10 } while ($sink.Clock.Elapsed.TotalSeconds -lt $end)
  Drain
}

try {
  Note "scanning up to $ScanSeconds s for service $SERVICE"
  $watcher = New-Object Windows.Devices.Bluetooth.Advertisement.BluetoothLEAdvertisementWatcher
  $watcher.ScanningMode = [Windows.Devices.Bluetooth.Advertisement.BluetoothLEScanningMode]::Active
  $advHandler = $sink.Handler([Windows.Foundation.TypedEventHandler[Windows.Devices.Bluetooth.Advertisement.BluetoothLEAdvertisementWatcher, Windows.Devices.Bluetooth.Advertisement.BluetoothLEAdvertisementReceivedEventArgs]], 'adv')
  $advToken = $watcher.add_Received($advHandler)
  $watcher.Start()
  $addr = $null; $name = $null; $rssi = $null
  while ($sink.Clock.Elapsed.TotalSeconds -lt $ScanSeconds -and -not ($addr -and $name)) {
    $item = $null
    while ($sink.Queue.TryDequeue([ref]$item)) {
      $a = $item[2]
      if (@($a.Advertisement.ServiceUuids) -contains $SERVICE) { $addr = $a.BluetoothAddress; $rssi = $a.RawSignalStrengthInDBm }
      if ($a.Advertisement.LocalName -like 'AIMH-*' -and (-not $addr -or $a.BluetoothAddress -eq $addr)) {
        $name = $a.Advertisement.LocalName; $addr = $a.BluetoothAddress; $rssi = $a.RawSignalStrengthInDBm
      }
    }
    Start-Sleep -Milliseconds 50
  }
  $watcher.Stop()
  $watcher.remove_Received($advToken)
  $item = $null; while ($sink.Queue.TryDequeue([ref]$item)) { }
  if (-not $addr) { throw "no device advertising the AIMH service was found" }
  Note ("found {0} at {1:X12}, RSSI {2} dBm" -f $name, $addr, $rssi)

  $dev = Await ([Windows.Devices.Bluetooth.BluetoothLEDevice]::FromBluetoothAddressAsync($addr)) 'Windows.Devices.Bluetooth.BluetoothLEDevice'
  if (-not $dev) { throw "could not open the device" }
  [void]$dev.add_ConnectionStatusChanged($sink.Handler([Windows.Foundation.TypedEventHandler[Windows.Devices.Bluetooth.BluetoothLEDevice, Object]], 'conn'))
  $session = Await ([Windows.Devices.Bluetooth.GenericAttributeProfile.GattSession]::FromDeviceIdAsync($dev.BluetoothDeviceId)) "$NS.GattSession"
  $session.MaintainConnection = $true
  # Discovery right after connecting is sometimes refused by Windows; retry, alternating cache modes.
  $svc = $null
  for ($attempt = 1; $attempt -le 6 -and -not $svc; $attempt++) {
    $mode = if ($attempt % 2) { [Windows.Devices.Bluetooth.BluetoothCacheMode]::Cached } else { $Uncached }
    try {
      $sr = Await ($dev.GetGattServicesForUuidAsync($SERVICE, $mode)) "$NS.GattDeviceServicesResult"
      if ($sr.Status -eq 'Success' -and $sr.Services.Count -ge 1) { $svc = $sr.Services[0] }
      else { Note "service discovery attempt $attempt ($mode): status $($sr.Status), $($sr.Services.Count) services" }
    } catch {
      Note "service discovery attempt $attempt ($mode): $($_.Exception.Message)"
    }
    if (-not $svc) { Start-Sleep -Milliseconds 1000 }
  }
  if (-not $svc) { throw "service discovery failed" }
  foreach ($k in $UUID.Keys) {
    $cr = Await ($svc.GetCharacteristicsForUuidAsync([Guid]$UUID[$k], $Uncached)) "$NS.GattCharacteristicsResult"
    if ($cr.Status -ne 'Success' -or $cr.Characteristics.Count -lt 1) { throw "characteristic $k not found: $($cr.Status)" }
    $chars[$k] = $cr.Characteristics[0]
  }
  Note "connected: $($dev.ConnectionStatus), GATT service and 5 characteristics found, max PDU $($session.MaxPduSize)"

  $r = Await ($chars.device_info.ReadValueAsync($Uncached)) "$NS.GattReadResult"
  if ($r.Status -ne 'Success') { throw "DEVICE_INFO read failed: $($r.Status)" }
  $w.WriteLine("R $(Ms) device_info $(Hex $r.Value)")

  $valueType = [Windows.Foundation.TypedEventHandler[Windows.Devices.Bluetooth.GenericAttributeProfile.GattCharacteristic, Windows.Devices.Bluetooth.GenericAttributeProfile.GattValueChangedEventArgs]]
  foreach ($k in 'status', 'ecg', 'gsr') {
    [void]$chars[$k].add_ValueChanged($sink.Handler($valueType, $k))
    $st = Await ($chars[$k].WriteClientCharacteristicConfigurationDescriptorAsync(
      [Windows.Devices.Bluetooth.GenericAttributeProfile.GattClientCharacteristicConfigurationDescriptorValue]::Notify)) "$NS.GattCommunicationStatus"
    Note "subscribe $k`: $st"
  }
  Note "max PDU after subscribing: $($session.MaxPduSize)"

  foreach ($step in $Steps.Split(';')) {
    $p = $step.Split(':')
    switch ($p[0]) {
      'listen' { Note "listening $($p[1]) s"; Pump ([double]$p[1]) }
      'read' {
        $r = Await ($chars.status.ReadValueAsync($Uncached)) "$NS.GattReadResult"
        $w.WriteLine("R $(Ms) status $(Hex $r.Value)")
        Pump ([double]$p[1])
      }
      'op' {
        $op = [Convert]::ToByte($p[1], 16)
        $buf = New-Object Windows.Storage.Streams.Buffer 1
        [AimhEventSink]::Fill($buf, [byte[]]@($op))
        $st = Await ($chars.control.WriteValueAsync($buf, [Windows.Devices.Bluetooth.GenericAttributeProfile.GattWriteOption]::WriteWithResponse)) "$NS.GattCommunicationStatus"
        Note ("wrote CONTROL 0x{0:X2}: {1}" -f $op, $st)
        Pump ([double]$p[2])
      }
      default { throw "unknown step $step" }
    }
  }
  Note "max PDU at the end: $($session.MaxPduSize), connection $($dev.ConnectionStatus)"
} catch {
  Drain
  Note "ERROR: $($_.Exception.Message)"
  throw
} finally {
  foreach ($k in 'status', 'ecg', 'gsr') {
    if ($chars.ContainsKey($k)) {
      try {
        $null = Await ($chars[$k].WriteClientCharacteristicConfigurationDescriptorAsync(
          [Windows.Devices.Bluetooth.GenericAttributeProfile.GattClientCharacteristicConfigurationDescriptorValue]::None)) "$NS.GattCommunicationStatus"
      } catch { }
    }
  }
  Drain
  # PowerShell 5.1 cannot Dispose() Windows Runtime objects; the link is released when this process exits.
  foreach ($o in $svc, $session, $dev) { if ($o) { try { $o.Dispose() } catch { } } }
  Note "unsubscribed; the device is released when this process exits"
  $w.Close()
}
