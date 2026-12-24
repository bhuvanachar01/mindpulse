#include "gsr_ads1115.h"

#include <Wire.h>
#include <esp_timer.h>

#include "aimh_config.h"

// Nominal conversion period at 128 SPS (library default data rate).
static const int64_t kNominalPeriodUs = 1000000 / 128;

static bool ack(uint8_t addr) {
  Wire.beginTransmission(addr);
  return Wire.endTransmission() == 0;
}

String GsrAds1115::scanBus() {
  String found;
  for (uint8_t a = 0x08; a <= 0x77; ++a) {
    if (ack(a)) {
      found += found.length() ? " " : "";
      found += "0x" + String(a, HEX);
    }
  }
  return found.length() ? found : String("none");
}

bool GsrAds1115::begin(int sda, int scl, int configured_address, int channel) {
  ready_ = streaming_ = false;
  error_ = "";
  String missing;
  if (sda == AIMH_UNSET) missing += "PIN_I2C_SDA ";
  if (scl == AIMH_UNSET) missing += "PIN_I2C_SCL ";
  if (channel == AIMH_UNSET) missing += "GSR_ADS1115_CHANNEL ";
  if (missing.length()) {
    error_ = "not configured: " + missing;
    return false;
  }
  if (channel < 0 || channel > 3) {
    error_ = "GSR_ADS1115_CHANNEL must be 0-3";
    return false;
  }
  if (!wire_started_) {
    Wire.begin(sda, scl);
    wire_started_ = true;
  }
  int candidates = 0;
  uint8_t only = 0;
  String seen;
  for (uint8_t a = 0x48; a <= 0x4B; ++a) {
    if (ack(a)) {
      candidates++;
      only = a;
      seen += " 0x" + String(a, HEX);
    }
  }
  if (configured_address != AIMH_UNSET) {
    address_ = static_cast<uint8_t>(configured_address);
    if (!ack(address_)) {
      error_ = "no ACK at configured address 0x" + String(address_, HEX) +
               " (devices in 0x48-0x4B:" + (seen.length() ? seen : String(" none")) + ")";
      return false;
    }
  } else if (candidates == 1) {
    address_ = only;
  } else {
    error_ = candidates == 0 ? String("no device answered in 0x48-0x4B")
                             : "several devices in 0x48-0x4B:" + seen + " - set ADS1115_I2C_ADDRESS";
    return false;
  }
  if (!ads_.begin(address_, &Wire)) {
    error_ = "Adafruit_ADS1115::begin failed at 0x" + String(address_, HEX);
    return false;
  }
  ads_.setGain(ADS1115_GAIN_SETTING);
  ads_.setDataRate(ADS1115_DATA_RATE_SETTING);
  channel_ = channel;
  ready_ = true;
  return true;
}

// 16 blocking single-shot reads of one input at the current gain.
static String surveyLine(Adafruit_ADS1115& ads, int ch, const char* gain_name) {
  int16_t lo = INT16_MAX, hi = INT16_MIN;
  int32_t sum = 0;
  for (int i = 0; i < 16; ++i) {
    const int16_t v = ads.readADC_SingleEnded(ch);
    lo = min(lo, v);
    hi = max(hi, v);
    sum += v;
  }
  const float mean = sum / 16.0f;
  return String("AIN") + ch + " " + gain_name + ": raw min " + lo + ", max " + hi + ", mean " +
         String(mean, 2) + " -> " + String(1000.0f * ads.computeVolts(lo), 4) + " to " +
         String(1000.0f * ads.computeVolts(hi), 4) + " mV\n";
}

String GsrAds1115::survey() {
  if (!ready_) return "refused: ADS1115 not initialised\n";
  if (streaming_) return "refused: stop streaming first (send x)\n";
  String r;
  ads_.setGain(GAIN_ONE);
  for (int ch = 0; ch < 4; ++ch) r += surveyLine(ads_, ch, "GAIN_ONE +/-4.096V");
  ads_.setGain(GAIN_SIXTEEN);
  r += surveyLine(ads_, 0, "GAIN_SIXTEEN +/-0.256V");
  // Config register after an AIN0 conversion at the configured gain (datasheet
  // SBAS444: OS[15] MUX[14:12] PGA[11:9] MODE[8] DR[7:5]).
  ads_.setGain(ADS1115_GAIN_SETTING);
  ads_.readADC_SingleEnded(channel_);
  Wire.beginTransmission(address_);
  Wire.write(0x01);                                  // pointer: config register
  const bool ok = Wire.endTransmission() == 0 && Wire.requestFrom(address_, (uint8_t)2) == 2;
  if (ok) {
    const uint16_t cfg = (uint16_t(Wire.read()) << 8) | Wire.read();
    char b[160];
    snprintf(b, sizeof(b),
             "config register 0x%04X: MUX=%u%u%u (100 = AIN0 vs GND) PGA=%u%u%u (001 = +/-4.096 V) "
             "MODE=%u (1 = single-shot) DR=%u%u%u (100 = 128 SPS)\n",
             cfg, (cfg >> 14) & 1, (cfg >> 13) & 1, (cfg >> 12) & 1, (cfg >> 11) & 1, (cfg >> 10) & 1,
             (cfg >> 9) & 1, (cfg >> 8) & 1, (cfg >> 7) & 1, (cfg >> 6) & 1, (cfg >> 5) & 1);
    r += b;
  } else {
    r += "config register read failed\n";
  }
  return r;
}

bool GsrAds1115::startStreaming() {
  if (!ready_) {
    error_ = "ADS1115 not initialised";
    return false;
  }
  stats_ = GsrStats();
  seq_ = 0;
  ads_.startADCReading(MUX_BY_CHANNEL[channel_], /*continuous=*/false);
  started_us_ = esp_timer_get_time();
  streaming_ = true;
  return true;
}

bool GsrAds1115::poll(GsrSample& out) {
  if (!streaming_) return false;
  const int64_t now = esp_timer_get_time();
  if (!ads_.conversionComplete()) {
    if (now - started_us_ > 4 * kNominalPeriodUs) {
      stats_.timeouts++;
      ads_.startADCReading(MUX_BY_CHANNEL[channel_], false);   // retry
      started_us_ = now;
    }
    return false;
  }
  out.raw = ads_.getLastConversionResults();
  out.millivolts = 1000.0f * ads_.computeVolts(out.raw);
  out.t_us = now;
  out.seq = seq_++;
  stats_.samples++;
  ads_.startADCReading(MUX_BY_CHANNEL[channel_], false);       // next conversion
  started_us_ = now;
  return true;
}
