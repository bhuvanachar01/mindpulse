// GSR acquisition through an ADS1115 for the AIMH ESP32-S3 firmware.
// Uses the installed Adafruit_ADS1X15 2.6.2 library (non-blocking single-shot
// conversions), so GSR sampling never stalls the ECG loop.
#pragma once

#include <Adafruit_ADS1X15.h>
#include <Arduino.h>

struct GsrSample {
  uint32_t seq;
  int64_t t_us;       // esp_timer time the conversion result was read
  int16_t raw;        // ADS1115 counts
  float millivolts;   // library computeVolts(), at the configured gain
};

struct GsrStats {
  uint32_t samples = 0;
  uint32_t timeouts = 0;   // conversion not ready within 4x the nominal period
};

class GsrAds1115 {
 public:
  // Scans 0x48-0x4B and resolves the address (configured, or exactly one found).
  bool begin(int sda, int scl, int configured_address, int channel);
  bool ready() const { return ready_; }
  uint8_t address() const { return address_; }
  const String& lastError() const { return error_; }

  bool startStreaming();
  void stopStreaming() { streaming_ = false; }
  bool streaming() const { return streaming_; }
  bool poll(GsrSample& out);
  const GsrStats& stats() const { return stats_; }

  // Addresses that ACK on the bus (0x08-0x77). Requires begin() to have set up Wire.
  static String scanBus();

  // Read-only input survey (not while streaming): 16 single-shot reads of each
  // input AIN0-AIN3 at GAIN_ONE, AIN0 again at GAIN_SIXTEEN (+/-0.256 V), and
  // the config register read back over I2C and decoded. Restores the gain.
  String survey();

 private:
  Adafruit_ADS1115 ads_;
  bool ready_ = false;
  bool streaming_ = false;
  bool wire_started_ = false;
  uint8_t address_ = 0;
  int channel_ = -1;
  uint32_t seq_ = 0;
  int64_t started_us_ = 0;
  String error_;
  GsrStats stats_;
};
