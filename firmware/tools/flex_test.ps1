param(
  [Parameter(Mandatory)] [string]$Port,
  [Parameter(Mandatory)] [string]$Log,
  [int]$Baud = 115200,
  [int]$ReadySeconds = 20,
  [int]$BaselineSeconds = 20,
  [int]$FlexSeconds = 20,
  [int]$RestSeconds = 10
)
# Guided wire-flex test for the ADS1292R wiring. The board streams its internal
# test signal while this window tells the person at the bench, on screen, by beep
# and by voice, which wire to flex and when. Every instruction is written into
# the serial log as a ">>> host ... WINDOW <name>" annotation, so
# tools/flex_analysis.py can attribute each bad frame to the wire being flexed.
# Board output is logged unchanged, as in serial_session.ps1.
#
# No electrodes on anyone. Flex gently: do not pull wires out, and keep metal
# tools away from the pins.
$ErrorActionPreference = 'Stop'
$wires = @(
  @('SCK',    'the S C K wire. ESP32 pin 12 to the breakout S C K pin'),
  @('MISO',   'the MISO wire. ESP32 pin 13 to the breakout D OUT, MISO pin'),
  @('CS',     'the chip select wire. ESP32 pin 10 to the breakout C S pin'),
  @('MOSI',   'the MOSI wire. ESP32 pin 11 to the breakout D IN, MOSI pin'),
  @('DRDY',   'the data ready wire. ESP32 pin 4 to the breakout D R D Y pin'),
  @('START',  'the start wire. ESP32 pin 5 to the breakout START pin'),
  @('PWDN',   'the power down wire. ESP32 pin 6 to the breakout P W D N pin'),
  @('GND',    'the breakout ground wire'),
  @('SUPPLY', 'the breakout supply wire, to its plus 5 volt pin'),
  @('BREAKOUT', 'the breakout board itself. Press gently around the level shifter chip and the header pins'),
  @('ESP32',  'the ESP32 board. Rock it gently in its header or breadboard')
)
$labels = @{
  'SCK' = 'SCK  (ESP32 GPIO 12 -> breakout SCK)'; 'MISO' = 'MISO (ESP32 GPIO 13 -> breakout DOUT/MISO)'
  'CS' = 'CS   (ESP32 GPIO 10 -> breakout CS)'; 'MOSI' = 'MOSI (ESP32 GPIO 11 -> breakout DIN/MOSI)'
  'DRDY' = 'DRDY (ESP32 GPIO 4 -> breakout DRDY)'; 'START' = 'START (ESP32 GPIO 5 -> breakout START)'
  'PWDN' = 'PWDN (ESP32 GPIO 6 -> breakout PWDN)'; 'GND' = 'Breakout GND wire'
  'SUPPLY' = 'Breakout supply wire (+5V pin)'; 'BREAKOUT' = 'Breakout board: press around the TXB0108 chip and header pins'
  'ESP32' = 'ESP32 board: rock it gently in its header/breadboard'
}

$synth = $null
try { Add-Type -AssemblyName System.Speech; $synth = New-Object System.Speech.Synthesis.SpeechSynthesizer; $synth.Volume = 100 } catch { }

$sp = New-Object System.IO.Ports.SerialPort $Port, $Baud, 'None', 8, 'One'
$sp.DtrEnable = $false
$sp.RtsEnable = $false
$sp.Encoding = [System.Text.Encoding]::ASCII
$sp.ReadBufferSize = 1048576
$w = New-Object System.IO.StreamWriter($Log, $false, (New-Object System.Text.UTF8Encoding($false)))
$sw = [System.Diagnostics.Stopwatch]::StartNew()
$tail = "`n"
$banner = ''
function Pump([double]$seconds) {
  $end = $sw.Elapsed.TotalSeconds + $seconds
  $lastShown = -1
  while ($sw.Elapsed.TotalSeconds -lt $end) {
    $s = $sp.ReadExisting()
    if ($s.Length) { $w.Write($s); $script:tail = $s.Substring($s.Length - 1) }
    $left = [int][math]::Ceiling($end - $sw.Elapsed.TotalSeconds)
    if ($banner -and $left -ne $lastShown) { $Host.UI.RawUI.WindowTitle = "$banner  -  $left s"; $lastShown = $left }
    Start-Sleep -Milliseconds 15
  }
}
function Note([string]$msg) {
  $deadline = $sw.Elapsed.TotalSeconds + 0.5
  while ($script:tail -ne "`n" -and $sw.Elapsed.TotalSeconds -lt $deadline) { Pump 0.02 }
  if ($script:tail -ne "`n") { $w.Write("`n") }
  $w.Write((">>> host t={0:F3} s: {1}`n" -f $sw.Elapsed.TotalSeconds, $msg))
  $script:tail = "`n"
}
function Send([string]$cmd, [double]$secs) { Note "sent '$cmd'"; $sp.Write("$cmd`n"); Pump $secs }
function Show([string]$big, [string]$small, [string]$colour, [string]$spoken) {
  Clear-Host
  Write-Host ""
  Write-Host "   AIMH wire-flex test" -ForegroundColor DarkGray
  Write-Host ""
  Write-Host "   $big" -ForegroundColor $colour
  Write-Host ""
  Write-Host "   $small" -ForegroundColor Gray
  $script:banner = $big
  [console]::Beep(880, 250)
  if ($synth) { $synth.SpeakAsyncCancelAll(); [void]$synth.SpeakAsync($spoken) }
}
function Window([string]$name, [double]$secs) { Note "WINDOW $name"; Pump $secs }

try {
  $sp.Open()
  Note "opened $Port at $Baud baud (DTR=0, RTS=0); flex test, $FlexSeconds s per item, $RestSeconds s rest"
  Show 'GET READY - HANDS OFF THE BOARD' 'Starting the test signal. No electrodes on anyone.' 'Yellow' 'Wire flex test. Get ready. Hands off the board.'
  Send 'a' 3
  Send 't' 1.5
  Send 'e' 1
  Window 'ready' ($ReadySeconds - 5.5)
  Show 'BASELINE - DO NOT TOUCH ANYTHING' 'Measuring the clean signal.' 'Cyan' 'Baseline. Do not touch anything.'
  Window 'baseline-start' $BaselineSeconds
  $i = 0
  foreach ($item in $wires) {
    $i++
    Show ("FLEX NOW: " + $labels[$item[0]]) "Gently wiggle it at both ends. Keep it plugged in. ($i of $($wires.Count))" 'Green' ("Flex " + $item[1] + ". Gently, now.")
    Window ("flex:" + $item[0]) $FlexSeconds
    $next = if ($i -lt $wires.Count) { "Next: " + $labels[$wires[$i][0]] } else { 'Next: final baseline' }
    Show 'STOP - HANDS OFF' $next 'Red' 'Stop. Hands off.'
    Window 'rest' $RestSeconds
  }
  Show 'FINAL BASELINE - DO NOT TOUCH ANYTHING' 'Almost done.' 'Cyan' 'Final baseline. Do not touch anything.'
  Window 'baseline-end' $BaselineSeconds
  Note "WINDOW end"
  Send 'x' 2
  Send 'r' 1.5
  Send 'a' 3
  Send 'r' 1.5
  Show 'TEST FINISHED - you can let go' 'The test signal is off and streaming has stopped.' 'Yellow' 'Test finished. Thank you.'
  Note "closing port"
  Start-Sleep -Seconds 3
} finally {
  if ($sp.IsOpen) { $sp.Close() }
  $w.Flush(); $w.Close()
}
