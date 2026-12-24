// ADS1292R driver for the AIMH ESP32-S3 firmware.
//
// Command codes, register map, data format and SPI mode are from the ADS1292R
// datasheet (TI SBAS502B) and the ProtoCentral library; the init sequence and
// register values follow ProtoCentral's ads1292Init(). See aimh_config.h.
#pragma once

#include <Arduino.h>
#include <SPI.h>

struct AdsPins {
  int sck, miso, mosi, cs, drdy, start, pwdn;
};

struct AdsFrame {
  uint32_t status;      // 24-bit status word: 1100 + LOFF_STAT[4:0] + GPIO[1:0] + 13 zeros
  int32_t ch1;          // 24-bit two's complement, sign-extended (respiration path per datasheet)
  int32_t ch2;          // 24-bit two's complement, sign-extended (ECG per datasheet/vendor)
  int64_t drdy_us;      // esp_timer time of the DRDY falling edge for this frame
  uint32_t drdy_index;  // running count of DRDY edges since streaming started
};

struct AdsStats {
  uint32_t frames_read = 0;
  uint32_t frames_missed = 0;      // DRDY edges with no frame read before the next edge
  uint32_t bad_status_header = 0;  // status word top nibble != 0b1100
  uint32_t drdy_edges = 0;
};

class Ads1292r {
 public:
  // Lists any pin still AIMH_UNSET; returns false if one is.
  static bool pinsConfigured(const AdsPins& p, String& missing);

  // Reset, stop continuous read, check ID, write vendor registers, verify by
  // readback. Leaves the device stopped (START low, SDATAC). Returns false on
  // any failure; lastError() explains.
  bool begin(const AdsPins& pins);
  bool ready() const { return ready_; }
  uint8_t deviceId() const { return id_; }
  const String& lastError() const { return error_; }

  // Read count registers from addr (device must not be streaming).
  bool readRegisters(uint8_t addr, uint8_t* out, uint8_t count);

  // Wiring diagnostic; writes no registers and gives no reset pulse. Reports
  // whether MISO is driven (CS high and low), DRDY edges with the START pin low
  // vs high, DRDY edges after the START and STOP opcodes (tests CS/SCK/MOSI
  // without MISO), and the ID register read at 1 MHz, 500 kHz and 125 kHz.
  // Leaves START low, PWDN high, SDATAC, and the driver not ready (send 'a').
  String diagnose(const AdsPins& pins);

  // Datasheet internal test signal (CONFIG2 INT_TEST=1, TEST_FREQ=1 -> 1 Hz
  // square wave, amplitude +/-(VREFP-VREFN)/2400) routed to both channels
  // (CHnSET MUX=0101). false restores the vendor register values.
  bool setTestSignal(bool on);
  bool testSignalOn() const { return test_on_; }

  bool startStreaming();
  void stopStreaming();
  bool streaming() const { return streaming_; }

  // Reads one frame if a DRDY edge is pending. Returns true if a frame was read.
  bool poll(AdsFrame& out);

  const AdsStats& stats() const { return stats_; }
  uint32_t msSinceLastDrdy() const;

  // mV at the electrode for a raw count, using the channel's programmed gain.
  float countsToMillivolts(int32_t counts, uint8_t chset) const;
  uint8_t ch1set() const { return ch1set_; }
  uint8_t ch2set() const { return ch2set_; }

 private:
  SPISettings spiSettings() const;
  void command(uint8_t op);
  bool writeRegister(uint8_t addr, uint8_t value);
  static uint8_t enforceFixedBits(uint8_t addr, uint8_t value);
  bool writeAndVerify(uint8_t addr, uint8_t value);
  static int32_t signExtend24(uint32_t v);

  AdsPins pins_{};
  bool ready_ = false;
  bool streaming_ = false;
  bool test_on_ = false;
  uint8_t id_ = 0;
  uint8_t ch1set_ = 0, ch2set_ = 0;
  String error_;
  AdsStats stats_;
  uint32_t last_handled_ = 0;
  uint32_t spi_hz_override_ = 0;   // 0 = ADS_SPI_HZ; set only inside diagnose()
};
