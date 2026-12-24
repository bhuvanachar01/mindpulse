// AIMH ESP32-S3 acquisition firmware - configuration.
//
// Wiring values below come from the team's AIMH wiring record, received
// 2026-10-25. If the rig is rewired,
// change the values here; a value set back to AIMH_UNSET makes the
// firmware refuse that sensor at boot (it never falls back to a default pin).
//
// Cross-check: the record's pins match the installed ESP32 Arduino core 3.3.12
// variant "esp32s3" default buses (variants/esp32s3/pins_arduino.h):
//   SPI: SS=10 MOSI=11 MISO=13 SCK=12      I2C: SDA=8 SCL=9
// and the core's default SPI object is FSPI on the ESP32-S3 (SPI.cpp), the bus
// the record names. GPIO 4/5/6 avoid the ESP32-S3 strapping pins (0, 3, 45,
// 46), the native USB pins (19, 20) and the octal-PSRAM pins (35-37).
//
// STILL NOT IN THE RECORD: the SJ1 position and the ADS1292R supply voltage.
// Check both before powering the board: see docs/HARDWARE.md.
#pragma once

#include <stddef.h>
#include <stdint.h>

#define AIMH_UNSET (-1)

// ---------------------------------------------------------------------------
// ADS1292R (ProtoCentral breakout v3) - SPI + three control lines.
// Breakout pin labels: CS, DRDY, START, PWDN/RESET, MOSI, MISO, SCK, VDD, GND.
// SAFETY: the breakout's logic side runs at the VCC selected by solder jumper
// SJ1 (+5V or +3V3, schematic pc_ads1292r_brk_v3). For the ESP32-S3 it MUST
// select +3V3, or MISO/DRDY will drive 5 V into the ESP32-S3. See docs/HARDWARE.md.
// ---------------------------------------------------------------------------
static const int PIN_ADS_SCK   = 12;   // wiring record: SCLK/SCK  -> GPIO 12
static const int PIN_ADS_MISO  = 13;   // wiring record: DOUT/MISO -> GPIO 13
static const int PIN_ADS_MOSI  = 11;   // wiring record: DIN/MOSI  -> GPIO 11
static const int PIN_ADS_CS    = 10;   // wiring record: CS/CSB    -> GPIO 10
static const int PIN_ADS_DRDY  = 4;    // wiring record: DRDY      -> GPIO 4
static const int PIN_ADS_START = 5;    // wiring record: START     -> GPIO 5
static const int PIN_ADS_PWDN  = 6;    // wiring record: RESET/PWDN -> GPIO 6

// SPI clock and mode: 1 MHz, MSB first, SPI mode 1 (CPOL=0, CPHA=1).
// Source: ProtoCentral example SPISettings(1000000, MSBFIRST, SPI_MODE1) and
// ADS1292R datasheet SBAS502B p10 "SPI settings are CPOL = 0 and CPHA = 1".
// The wiring record reports ID reads of 0x73 at 125 kHz, 500 kHz and 1 MHz
// with these settings on this rig (team diagnostic; its log is not in the
// project).
static const uint32_t ADS_SPI_HZ = 1000000;

// Register values written at init: the ProtoCentral library's ads1292Init()
// (protocentral-ads1292r-arduino, src/protocentralAds1292r.cpp), decoded with
// the datasheet. These are the VENDOR REFERENCE configuration, not a project
// decision. Decoding (datasheet SBAS502B):
//   CONFIG1  0x00 continuous mode, DR=000 -> 125 SPS (datasheet default is 500)
//   CONFIG2  0xA0 lead-off comparators OFF, reference buffer ON, VREF 2.42 V,
//                 test signal OFF
//   LOFF     0x10 lead-off defaults
//   CH1SET   0x40 normal electrode input, PGA gain 4   (vendor comment says 6)
//   CH2SET   0x60 normal electrode input, PGA gain 12  (vendor comment says 6)
//   RLD_SENS 0x2C as vendor
//   LOFF_SENS 0x00 lead-off detection DISABLED -> status lead-off bits must be
//                 ignored (datasheet p47)
//   RESP1    0xF2 respiration modulation + demodulation ON for CHANNEL 1,
//                 phase code 1100 (135 deg at 32 kHz; vendor comment says 0)
//   RESP2    0x03 calibration off, RESP_FREQ 32 kHz, RLDREF internal
// Channel mapping per datasheet + vendor: CH1 = respiration path, CH2 = ECG.
// (The legacy UNO R4 firmware treated CH1 as ECG - not copied.)
static const uint8_t ADS_REG_CONFIG1   = 0x00;
static const uint8_t ADS_REG_CONFIG2   = 0xA0;
static const uint8_t ADS_REG_LOFF      = 0x10;
static const uint8_t ADS_REG_CH1SET    = 0x40;
static const uint8_t ADS_REG_CH2SET    = 0x60;
static const uint8_t ADS_REG_RLDSENS   = 0x2C;
static const uint8_t ADS_REG_LOFFSENS  = 0x00;
static const uint8_t ADS_REG_RESP1     = 0xF2;
static const uint8_t ADS_REG_RESP2     = 0x03;
static const float   ADS_NOMINAL_SPS   = 125.0f;   // follows from CONFIG1 above
static const float   ADS_VREF_V        = 2.42f;    // follows from CONFIG2 VREF_4V=0
static const uint8_t ADS_EXPECTED_ID   = 0x73;     // datasheet p39: ADS1292R

// ---------------------------------------------------------------------------
// ADS1115 + GSR Sensor V2.0 - I2C.
// SAFETY: the ADS1115 analog input must stay between GND-0.3 V and VDD+0.3 V
// (Adafruit library note: "limited to VDD +0.3V max"). Do not power the GSR
// module from a higher voltage than the ADS1115. If the ADS1115 module has
// I2C pull-ups, they must go to 3.3 V for the ESP32-S3. See docs/HARDWARE.md.
// ---------------------------------------------------------------------------
// Wiring record: ADS1115 VDD = 3.3 V, GSR Sensor V2.0 VCC = 3.3 V, both on
// common GND, so the GSR output cannot legitimately exceed the ADS1115 supply.
static const int PIN_I2C_SDA = 8;   // wiring record: SDA -> GPIO 8
static const int PIN_I2C_SCL = 9;   // wiring record: SCL -> GPIO 9

// Which ADS1115 input (0-3 = A0-A3) carries the GSR output.
static const int GSR_ADS1115_CHANNEL = 0;   // wiring record: GSR OUT -> A0

// ADS1115 I2C address depends on its ADDR pin (0x48 GND, 0x49 VDD, 0x4A SDA,
// 0x4B SCL). AIMH_UNSET = detect: use the address only if EXACTLY ONE device
// answers in 0x48-0x4B; otherwise refuse.
static const int ADS1115_I2C_ADDRESS = 0x48;   // wiring record: ADDR -> GND

// Gain: GAIN_ONE = +/-4.096 V full scale, 0.125 mV per count. Source: the
// wiring record names GAIN_ONE as the tested setting. With a 3.3 V ADS1115
// supply the input is limited to 0 .. VDD+0.3 V, so this range cannot clip a
// valid input and resolves it better than the library default GAIN_TWOTHIRDS
// (+/-6.144 V). A narrower gain needs the measured GSR output range first.
// Data rate: library default 128 SPS (no project decision yet).
#define ADS1115_GAIN_SETTING      GAIN_ONE
#define ADS1115_DATA_RATE_SETTING RATE_ADS1115_128SPS

// ---------------------------------------------------------------------------
// Host link and diagnostics.
// ---------------------------------------------------------------------------
static const uint32_t SERIAL_BAUD      = 115200;  // ignored on native USB CDC
// Software TX buffer for the UART port. The core default is 0 (writes wait on
// the 128-byte hardware FIFO), and with ECG + GSR streaming (~71% of 115200
// baud) the 1 s statistics line then blocked the loop for longer than one 8 ms
// ECG frame: 32 frames lost in 60 s (bench log 12). 4096 bytes absorbs it.
static const size_t   SERIAL_TX_BUFFER_BYTES = 4096;
static const uint32_t STATS_PERIOD_MS  = 1000;
static const uint32_t DRDY_TIMEOUT_MS  = 1000;    // no DRDY for this long = error

// ---------------------------------------------------------------------------
// BLE link to the Mindpulse app (AIMH BLE protocol v1,
// ../protocol/AIMH_BLE_PROTOCOL_v1.md). OFF by default: the default build is
// the bench-verified serial-only firmware. The BLE build is NOT yet verified on
// hardware. Enable with -DAIMH_ENABLE_BLE=1 (see README) or by setting 1 here.
// Size: 652,007 bytes with NimBLE (compiled 2026-10-26 with the 3 MB app
// partition for headroom), which is also under the default 1.25 MB partition.
// It changes no sampling rate, register, gain or GSR setting; it only sends
// what the serial stream already carries.
// ---------------------------------------------------------------------------
#ifndef AIMH_ENABLE_BLE
#define AIMH_ENABLE_BLE 0
#endif
static const uint8_t  AIMH_BLE_ECG_SAMPLES_PER_PACKET = 10;   // 80 ms of ECG per notification
static const uint8_t  AIMH_BLE_GSR_SAMPLES_PER_PACKET = 10;   // ~94 ms of GSR per notification
static const uint16_t AIMH_BLE_PREFERRED_MTU = 185;           // >= protocol minimum of 91
static const uint32_t AIMH_BLE_STATUS_PERIOD_MS = 1000;
