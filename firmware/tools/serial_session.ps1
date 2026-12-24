param(
  [Parameter(Mandatory)] [string]$Port,
  [Parameter(Mandatory)] [string]$Log,
  [Parameter(Mandatory)] [string]$Steps,   # e.g. "reset:4;a:3;r:1.5" (cmd:seconds-to-listen)
  [int]$Baud = 115200
)
# Raw serial capture. Every byte from the board is written unchanged; lines that
# start with ">>>" are host annotations (when a command was sent), never board output.
$ErrorActionPreference = 'Stop'
$sp = New-Object System.IO.Ports.SerialPort $Port, $Baud, 'None', 8, 'One'
$sp.DtrEnable = $false            # DTR -> IO0 on the auto-reset circuit: keep high (normal boot)
$sp.RtsEnable = $false            # RTS -> EN: keep released
$sp.Encoding = [System.Text.Encoding]::ASCII
$sp.ReadBufferSize = 1048576
$w = New-Object System.IO.StreamWriter($Log, $false, (New-Object System.Text.UTF8Encoding($false)))
$sw = [System.Diagnostics.Stopwatch]::StartNew()
$tail = "`n"
function Pump([double]$seconds) {
  $end = $sw.Elapsed.TotalSeconds + $seconds
  while ($sw.Elapsed.TotalSeconds -lt $end) {
    $s = $sp.ReadExisting()
    if ($s.Length) { $w.Write($s); $script:tail = $s.Substring($s.Length - 1) }
    Start-Sleep -Milliseconds 15
  }
}
function Note([string]$msg) {
  # wait (max 0.5 s) for the current board line to finish so the note never splits it
  $deadline = $sw.Elapsed.TotalSeconds + 0.5
  while ($script:tail -ne "`n" -and $sw.Elapsed.TotalSeconds -lt $deadline) { Pump 0.02 }
  if ($script:tail -ne "`n") { $w.Write("`n") }
  $w.Write((">>> host t={0:F3} s: {1}`n" -f $sw.Elapsed.TotalSeconds, $msg))
  $script:tail = "`n"
}
try {
  $sp.Open()
  Note "opened $Port at $Baud baud (DTR=0, RTS=0)"
  foreach ($step in $Steps.Split(';')) {
    $cmd, $secs = $step.Split(':')
    if ($cmd -eq 'reset') {
      Note "reset pulse on RTS/EN (100 ms), DTR=0 so IO0 stays high (normal boot)"
      $sp.RtsEnable = $true; Start-Sleep -Milliseconds 100; $sp.RtsEnable = $false
    } elseif ($cmd -eq 'listen') {
      Note "listening only"
    } else {
      Note "sent '$cmd'"
      $sp.Write("$cmd`n")
    }
    Pump ([double]$secs)
  }
  Note "closing port"
} finally {
  if ($sp.IsOpen) { $sp.Close() }
  $w.Flush(); $w.Close()
}
