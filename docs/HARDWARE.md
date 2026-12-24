# Hardware and safety

## Safety

- **This prototype has no electrical isolation.** Do not attach electrodes to a person without a qualified review of the circuit and the approvals your institution requires.
- Never use it on anyone with an implanted electronic device.
- Use the ECG chip's internal test signal, or the app's simulator, for development.
- Connect only one power source at a time. USB and an external supply can feed back into each other.
- **Solder jumper SJ1 on the ADS1292R breakout must connect to +3V3, not +5V.** The +5V position drives 5 V into the ESP32-S3 pins, which are rated for 3.3 V.

## Parts

| Part | Role |
|---|---|
| ESP32-S3 N16R8 development board | Sampling, timestamps and Bluetooth |
| ProtoCentral ADS1292R breakout (v3) | ECG front end |
| ADS1115 | Analogue-to-digital converter for GSR |
| GSR Sensor V2.0 | Skin-response sensor |

## Wiring

| Signal | ESP32-S3 pin |
|---|---|
| ADS1292R SCK | GPIO 12 |
| ADS1292R MISO | GPIO 13 |
| ADS1292R MOSI | GPIO 11 |
| ADS1292R CS | GPIO 10 |
| ADS1292R DRDY | GPIO 4 |
| ADS1292R START | GPIO 5 |
| ADS1292R PWDN / RESET | GPIO 6 |
| ADS1115 SDA | GPIO 8 |
| ADS1115 SCL | GPIO 9 |

The ADS1115 and the GSR sensor run from 3.3 V, and all grounds are common. The GSR output goes to ADS1115 input A0, and the ADDR pin goes to ground (address `0x48`). Check the supply voltage for your ADS1292R breakout in ProtoCentral's documentation.

Use soldered connections. Loose jumper wires on the SPI lines cause corrupted ECG frames.

## Bench status

Tested with the internal test signal, with no person connected:

- The board identifies the ECG chip and verifies its registers.
- The app connected from an Android 15 phone, and its saved recording matched the board's serial output sample for sample.

Still to be verified:

- the GSR sensor's response to skin;
- the respiration channel, which the firmware sends but labels as unverified.
