# Setup guide

This guide covers building the firmware, building the app, and checking the full chain with the ECG chip's built-in test signal. No electrodes are needed.

## 1. What you need

- ESP32-S3 N16R8 board, ProtoCentral ADS1292R breakout, ADS1115 and a GSR sensor, wired as in [Hardware and safety](HARDWARE.md)
- Arduino IDE 2 and Android Studio
- An Android phone with Android 8.0 or newer (emulators have no Bluetooth LE, so they only work with the simulator)

## 2. Build and upload the firmware

1. In Arduino IDE, install the **esp32** board package (tested with 3.3.12) and the **Adafruit ADS1X15** library (tested with 2.6.2).
2. Open `firmware/aimh_esp32s3_acq/aimh_esp32s3_acq.ino`.
3. In `aimh_config.h`, set `AIMH_ENABLE_BLE` to `1`. Without it the app cannot connect.
4. Choose **ESP32S3 Dev Module**, Flash Size **16MB** and PSRAM **OPI PSRAM**, then upload.

Command-line alternative:

```bash
arduino-cli compile \
  --fqbn "esp32:esp32:esp32s3:FlashSize=16M,PSRAM=opi,FlashMode=qio" \
  --build-property "compiler.cpp.extra_flags=-DAIMH_ENABLE_BLE=1" \
  firmware/aimh_esp32s3_acq
```

## 3. Check the board

Open the Serial Monitor at 115200 baud with line ending **Newline**, and reset the board.

| Send | What it does | Expected result |
|---|---|---|
| `a` | Start the ECG chip | `ID=0x73` and all registers verified |
| `p` | Test the Bluetooth packets | All 5 vectors print PASS |
| `t` then `e` | Stream the internal test signal | About 125 samples per second, `ecg_missed=0`, `ecg_bad_status=0` |
| `x` | Stop streaming | |
| `d` | Diagnose the wiring | Names an open line if the ID reads `0x00` or `0xFF` |

Send `t` again to turn the test signal off.

## 4. Build the app

Open `android-app/` in Android Studio, or run:

```bash
cd android-app
./gradlew testDebugUnitTest
./gradlew assembleDebug
```

The installer is written to `app/build/outputs/apk/debug/`.

## 5. Connect and record

1. Power the board from a laptop USB port.
2. In the app, tap the gear icon, choose **AIMH device (Bluetooth)**, then **Scan** and **Connect**.
3. Tap **Test signal on**, then **Start ECG + GSR**, then **Open Live Monitor**. You should see a 1 Hz square wave.
4. Tap **Start recording**, wait, then tap **Stop and save**.

The recording is good if **frames missed** and **bad frames** both stay at 0. The CSV files are in the phone's `Download/Mindpulse` folder. No stress level is shown for the test signal, because the model only runs on real or simulated ECG.

## Troubleshooting

| Problem | What to try |
|---|---|
| Scan finds nothing | Turn Bluetooth on and allow Nearby devices. On Android 8 to 11, turn Location on. Make sure no other phone is connected |
| The app connects but no data arrives | Disconnect and connect again |
| Bad frames or a flat ECG | Check the SPI wiring, then send `d` in the Serial Monitor |
| No serial output | Try the board's other USB port |
