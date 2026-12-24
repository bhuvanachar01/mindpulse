// AIMH ESP32-S3 sensor-acquisition firmware - bench diagnostics build.
//
// Target: ESP32-S3 N16R8 (Arduino board "ESP32S3 Dev Module", FlashSize=16M,
// PSRAM=OPI). Sensors: ProtoCentral ADS1292R (SPI) and GSR Sensor V2.0 via
// ADS1115 (I2C). ECG and GSR are initialised and streamed independently.
//
// Serial commands (send one letter + Enter):
//   h  help                     c  print configuration and pin status
//   a  initialise ADS1292R      r  read ADS1292R registers 0x00-0x0B
//   d  ADS1292R read-only wiring diagnostic (MISO drive, DRDY edges, ID at 3 clocks)
//   t  toggle ADS1292R internal test signal (1 Hz square wave, no electrodes)
//   e  start ECG stream         g  start GSR stream (initialises ADS1115)
//   i  I2C bus scan             x  stop all streams
//   n  ADS1115 input survey (AIN0-AIN3, AIN0 at +/-0.256 V, config register readback)
//   p  (BLE build only) BLE protocol encoder self-test against the golden vectors
//
// BLE (AIMH_ENABLE_BLE=1 only, off by default; ../protocol/AIMH_BLE_PROTOCOL_v1.md):
// the same samples also go out as protocol v1 notifications, and CONTROL writes
// map onto the serial commands above. Serial output is unchanged.
//
// Output (CSV, '#' lines are comments):
//   E,<seq>,<drdy_us>,<drdy_index>,<status_hex>,<ch1_raw>,<ch2_raw>
//   G,<seq>,<t_us>,<raw>,<mV>
//   S,<ms>,ecg_frames=..,ecg_rate=..,ecg_missed=..,ecg_bad_status=..,
//         gsr_samples=..,gsr_rate=..,gsr_timeouts=..
// ch2 = ECG, ch1 = respiration path (datasheet/vendor mapping; respiration is
// NOT verified - see docs/HARDWARE.md). Status lead-off bits are
// not meaningful with the vendor configuration (LOFF_SENS = 0).
//
// Nothing printed here is a validated physiological measurement until the
// bench tests in docs/HARDWARE.md pass on the physical hardware.

#include <Wire.h>
#include <esp_timer.h>

#include "ads1292r.h"
#include "aimh_config.h"
#include "gsr_ads1115.h"

#if AIMH_ENABLE_BLE
#include "ble_link.h"
static const char* FIRMWARE_VERSION = "aimh-esp32s3-acq 0.2.0-ble (bench diagnostics + BLE v1, unverified)";
static const char* FIRMWARE_ID = "aimh-esp32s3-acq 0.2.0-ble";   // DEVICE_INFO, <= 32 bytes
static BleLink ble;
static uint32_t last_ble_status_ms = 0;
#else
static const char* FIRMWARE_VERSION = "aimh-esp32s3-acq 0.1.0 (bench diagnostics)";
#endif

static Ads1292r ads;
static GsrAds1115 gsr;
static const AdsPins kAdsPins = {PIN_ADS_SCK,  PIN_ADS_MISO, PIN_ADS_MOSI, PIN_ADS_CS,
                                 PIN_ADS_DRDY, PIN_ADS_START, PIN_ADS_PWDN};
static uint32_t ecg_seq = 0;
static uint32_t last_stats_ms = 0;
static uint32_t last_ecg_frames = 0, last_gsr_samples = 0;
static uint32_t ecg_started_ms = 0;
static bool drdy_timeout_reported = false;

static void printPin(const char* name, int pin) {
  Serial.printf("#   %-22s %s\n", name, pin == AIMH_UNSET ? "UNSET" : String(pin).c_str());
}

static void printConfig() {
  Serial.printf("# firmware: %s\n", FIRMWARE_VERSION);
  Serial.printf("# chip: %s rev %d, %d cores, flash %lu bytes, PSRAM %lu bytes\n",
                ESP.getChipModel(), ESP.getChipRevision(), ESP.getChipCores(),
                (unsigned long)ESP.getFlashChipSize(), (unsigned long)ESP.getPsramSize());
  Serial.println("# ADS1292R pins:");
  printPin("PIN_ADS_SCK", PIN_ADS_SCK);   printPin("PIN_ADS_MISO", PIN_ADS_MISO);
  printPin("PIN_ADS_MOSI", PIN_ADS_MOSI); printPin("PIN_ADS_CS", PIN_ADS_CS);
  printPin("PIN_ADS_DRDY", PIN_ADS_DRDY); printPin("PIN_ADS_START", PIN_ADS_START);
  printPin("PIN_ADS_PWDN", PIN_ADS_PWDN);
  Serial.println("# ADS1115 / GSR:");
  printPin("PIN_I2C_SDA", PIN_I2C_SDA);   printPin("PIN_I2C_SCL", PIN_I2C_SCL);
  printPin("GSR_ADS1115_CHANNEL", GSR_ADS1115_CHANNEL);
  Serial.printf("#   %-22s %s\n", "ADS1115_I2C_ADDRESS",
                ADS1115_I2C_ADDRESS == AIMH_UNSET ? "detect (exactly one in 0x48-0x4B)"
                                                  : String(ADS1115_I2C_ADDRESS, HEX).c_str());
  Serial.printf("# ADS1292R registers (vendor reference): CONFIG1=0x%02X CONFIG2=0x%02X "
                "CH1SET=0x%02X CH2SET=0x%02X RESP1=0x%02X RESP2=0x%02X -> %.0f SPS\n",
                ADS_REG_CONFIG1, ADS_REG_CONFIG2, ADS_REG_CH1SET, ADS_REG_CH2SET,
                ADS_REG_RESP1, ADS_REG_RESP2, ADS_NOMINAL_SPS);
  Serial.printf("# ADS1292R: %s%s\n", ads.ready() ? "ready" : "not initialised",
                ads.ready() ? "" : (" (" + ads.lastError() + ")").c_str());
  Serial.printf("# ADS1115: %s%s\n", gsr.ready() ? "ready" : "not initialised",
                gsr.ready() ? "" : (" (" + gsr.lastError() + ")").c_str());
}

static void printHelp() {
  Serial.println("# commands: h help | c config | a init ADS1292R | r read ADS1292R registers");
  Serial.println("#           d ADS1292R diagnostic | t toggle test signal | e ECG stream");
  Serial.println("#           g GSR stream | i I2C scan | n ADS1115 input survey | x stop");
#if AIMH_ENABLE_BLE
  Serial.println("#           p BLE protocol self-test (golden vectors)");
#endif
}

static void diagnoseAds() {
  const String r = ads.diagnose(kAdsPins);
  int from = 0;
  while (from < (int)r.length()) {
    int nl = r.indexOf('\n', from);
    if (nl < 0) nl = r.length();
    Serial.printf("# ADS-DIAG %s\n", r.substring(from, nl).c_str());
    from = nl + 1;
  }
}

static void initAds() {
  ads.stopStreaming();
  if (ads.begin(kAdsPins)) {
    Serial.printf("# ADS1292R OK: ID=0x%02X (expected 0x%02X), all registers verified by readback\n",
                  ads.deviceId(), ADS_EXPECTED_ID);
  } else {
    Serial.printf("# ADS1292R ERROR: %s\n", ads.lastError().c_str());
  }
}

static void readAdsRegisters() {
  if (!ads.ready()) { Serial.println("# ADS1292R not initialised (send a)"); return; }
  if (ads.streaming()) { Serial.println("# stop streaming first (send x)"); return; }
  uint8_t r[12];
  ads.readRegisters(0x00, r, 12);
  static const char* names[12] = {"ID", "CONFIG1", "CONFIG2", "LOFF", "CH1SET", "CH2SET",
                                  "RLD_SENS", "LOFF_SENS", "LOFF_STAT", "RESP1", "RESP2", "GPIO"};
  for (int i = 0; i < 12; ++i) Serial.printf("# REG 0x%02X %-9s = 0x%02X\n", i, names[i], r[i]);
}

static void startEcg() {
  if (!ads.ready()) initAds();
  if (!ads.ready()) return;
  if (ads.startStreaming()) {
    ecg_seq = 0;
    last_ecg_frames = 0;
    ecg_started_ms = millis();
    drdy_timeout_reported = false;
#if AIMH_ENABLE_BLE
    ble.startEcgStream();
#endif
    Serial.printf("# ECG streaming%s. columns: E,seq,drdy_us,drdy_index,status_hex,ch1_raw,ch2_raw\n",
                  ads.testSignalOn() ? " (INTERNAL TEST SIGNAL, not electrodes)" : "");
    Serial.printf("# ch2 = ECG (gain code 0x%02X), ch1 = respiration path (UNVERIFIED)\n", ads.ch2set());
  } else {
    Serial.printf("# ECG start failed: %s\n", ads.lastError().c_str());
  }
}

static void startGsr() {
  if (!gsr.ready() && !gsr.begin(PIN_I2C_SDA, PIN_I2C_SCL, ADS1115_I2C_ADDRESS, GSR_ADS1115_CHANNEL)) {
    Serial.printf("# ADS1115 ERROR: %s\n", gsr.lastError().c_str());
    return;
  }
  if (gsr.startStreaming()) {
    last_gsr_samples = 0;
#if AIMH_ENABLE_BLE
    ble.startGsrStream();
#endif
    Serial.printf("# GSR streaming from ADS1115 0x%02X AIN%d (GAIN_ONE +/-4.096 V, 128 SPS). "
                  "columns: G,seq,t_us,raw,mV\n", gsr.address(), GSR_ADS1115_CHANNEL);
  }
}

static void surveyGsr() {
  if (!gsr.ready() && !gsr.begin(PIN_I2C_SDA, PIN_I2C_SCL, ADS1115_I2C_ADDRESS, GSR_ADS1115_CHANNEL)) {
    Serial.printf("# ADS1115 ERROR: %s\n", gsr.lastError().c_str());
    return;
  }
  const String r = gsr.survey();
  int from = 0;
  while (from < (int)r.length()) {
    int nl = r.indexOf('\n', from);
    if (nl < 0) nl = r.length();
    Serial.printf("# ADS1115-SURVEY %s\n", r.substring(from, nl).c_str());
    from = nl + 1;
  }
}

static void scanI2c() {
  if (PIN_I2C_SDA == AIMH_UNSET || PIN_I2C_SCL == AIMH_UNSET) {
    Serial.println("# I2C scan refused: PIN_I2C_SDA / PIN_I2C_SCL are UNSET");
    return;
  }
  Wire.begin(PIN_I2C_SDA, PIN_I2C_SCL);
  Serial.printf("# I2C devices: %s\n", GsrAds1115::scanBus().c_str());
}

static void toggleTestSignal() {
  if (!ads.ready()) initAds();
  if (!ads.ready()) return;
  const bool want = !ads.testSignalOn();
  if (ads.setTestSignal(want)) {
    Serial.printf("# ADS1292R internal test signal %s\n", want ? "ON (1 Hz square, both channels)"
                                                              : "OFF (vendor registers restored)");
  } else {
    Serial.printf("# test signal change failed: %s\n", ads.lastError().c_str());
  }
}

static void handleCommand(char c) {
  switch (c) {
    case 'h': printHelp(); break;
    case 'c': printConfig(); break;
    case 'a': initAds(); break;
    case 'r': readAdsRegisters(); break;
    case 'd': diagnoseAds(); break;
    case 't': toggleTestSignal(); break;
    case 'e': startEcg(); break;
    case 'g': startGsr(); break;
    case 'i': scanI2c(); break;
    case 'n': surveyGsr(); break;
    case 'x':
      ads.stopStreaming();
      gsr.stopStreaming();
#if AIMH_ENABLE_BLE
      ble.stopStreams();   // sends any partly filled packet
#endif
      Serial.println("# all streams stopped");
      break;
#if AIMH_ENABLE_BLE
    case 'p': BleLink::printGoldenSelfTest(Serial); break;
#endif
    case '\r': case '\n': case ' ': break;
    default: Serial.printf("# unknown command '%c' (h for help)\n", c);
  }
}

static void printStats(uint32_t now) {
  const float dt = (now - last_stats_ms) / 1000.0f;
  const AdsStats& es = ads.stats();
  const GsrStats& gs = gsr.stats();
  Serial.printf("S,%lu,ecg_frames=%lu,ecg_rate=%.1f,ecg_missed=%lu,ecg_bad_status=%lu,"
                "gsr_samples=%lu,gsr_rate=%.1f,gsr_timeouts=%lu\n",
                (unsigned long)now, (unsigned long)es.frames_read,
                ads.streaming() ? (es.frames_read - last_ecg_frames) / dt : 0.0f,
                (unsigned long)es.frames_missed, (unsigned long)es.bad_status_header,
                (unsigned long)gs.samples,
                gsr.streaming() ? (gs.samples - last_gsr_samples) / dt : 0.0f,
                (unsigned long)gs.timeouts);
  last_ecg_frames = es.frames_read;
  last_gsr_samples = gs.samples;
}

#if AIMH_ENABLE_BLE
// Conversion facts for DEVICE_INFO, taken from the configuration actually in use.
static aimh_ble::DeviceInfo bleDeviceInfo() {
  static const uint8_t kPgaGain[8] = {6, 1, 2, 3, 4, 8, 12, 0};   // CHnSET bits[6:4], datasheet
  uint16_t fsr_mv = 0;
  switch (ADS1115_GAIN_SETTING) {
    case GAIN_TWOTHIRDS: fsr_mv = 6144; break;
    case GAIN_ONE:       fsr_mv = 4096; break;
    case GAIN_TWO:       fsr_mv = 2048; break;
    case GAIN_FOUR:      fsr_mv = 1024; break;
    case GAIN_EIGHT:     fsr_mv = 512; break;
    case GAIN_SIXTEEN:   fsr_mv = 256; break;
  }
  static const uint16_t kAds1115Sps[8] = {8, 16, 32, 64, 128, 250, 475, 860};   // DR bits[7:5]
  aimh_ble::DeviceInfo d = {};
  d.ecg_rate_centihz = uint16_t(ADS_NOMINAL_SPS * 100.0f + 0.5f);
  d.ecg_ch2_gain = kPgaGain[(ADS_REG_CH2SET >> 4) & 0x07];
  d.ecg_ch1_gain = kPgaGain[(ADS_REG_CH1SET >> 4) & 0x07];
  d.ecg_vref_mv = uint16_t(ADS_VREF_V * 1000.0f + 0.5f);
  d.gsr_fsr_mv = fsr_mv;
  d.gsr_rate_hz = kAds1115Sps[(ADS1115_DATA_RATE_SETTING >> 5) & 0x07];
  d.gsr_ads1115_input = uint8_t(GSR_ADS1115_CHANNEL);
  d.gsr_ads1115_address = uint8_t(ADS1115_I2C_ADDRESS);
  const uint8_t regs[6] = {ADS_REG_CONFIG1, ADS_REG_CONFIG2, ADS_REG_CH1SET,
                           ADS_REG_CH2SET,  ADS_REG_RESP1,   ADS_REG_RESP2};
  memcpy(d.ads1292r_registers, regs, sizeof(regs));
  d.ecg_samples_per_packet = AIMH_BLE_ECG_SAMPLES_PER_PACKET;
  d.gsr_samples_per_packet = AIMH_BLE_GSR_SAMPLES_PER_PACKET;
  d.firmware_version = FIRMWARE_ID;
  return d;
}

static aimh_ble::Status bleStatus() {
  using namespace aimh_ble;
  const AdsStats& es = ads.stats();
  const GsrStats& gs = gsr.stats();
  Status s = {};
  s.status_flags = uint16_t((ads.ready() ? STATUS_ADS1292R_READY : 0) |
                            (ads.streaming() ? STATUS_ECG_STREAMING : 0) |
                            (ads.testSignalOn() ? STATUS_TEST_SIGNAL : 0) |
                            (gsr.ready() ? STATUS_ADS1115_READY : 0) |
                            (gsr.streaming() ? STATUS_GSR_STREAMING : 0) |
                            (ads.streaming() && drdy_timeout_reported ? STATUS_DRDY_TIMEOUT : 0) |
                            (ADS_REG_LOFFSENS == 0 ? STATUS_LEAD_OFF_NOT_MONITORED : 0) |
                            STATUS_RESPIRATION_UNVERIFIED | STATUS_GSR_UNVALIDATED);
  s.device_time_us = uint64_t(esp_timer_get_time());
  s.ecg_frames = es.frames_read;
  s.ecg_missed = es.frames_missed;
  s.ecg_bad_status = es.bad_status_header;
  s.gsr_samples = gs.samples;
  s.gsr_timeouts = gs.timeouts;
  return s;
}

// CONTROL opcodes run here, in the loop, through the same paths as serial commands.
static void handleBleOpcode(uint8_t op) {
  using namespace aimh_ble;
  Serial.printf("# BLE control opcode 0x%02X\n", op);
  switch (op) {
    case OP_INIT_ADS1292R: handleCommand('a'); break;
    case OP_START_ECG: handleCommand('e'); break;
    case OP_START_GSR: handleCommand('g'); break;
    case OP_STOP_ALL: handleCommand('x'); break;
    case OP_TEST_SIGNAL_ON: if (!ads.testSignalOn()) handleCommand('t'); break;
    case OP_TEST_SIGNAL_OFF: if (ads.testSignalOn()) handleCommand('t'); break;
    default: ble.countRejectedControl(); Serial.println("# BLE control opcode rejected");
  }
}
#endif

void setup() {
  Serial.setTxBufferSize(SERIAL_TX_BUFFER_BYTES);   // must precede begin()
  Serial.begin(SERIAL_BAUD);
  const uint32_t t0 = millis();
  while (!Serial && millis() - t0 < 3000) delay(10);   // native-USB hosts need a moment
  Serial.println();
  Serial.println("# ==== AIMH ESP32-S3 acquisition firmware ====");
  printConfig();
  String missing;
  if (!Ads1292r::pinsConfigured(kAdsPins, missing)) {
    Serial.printf("# ADS1292R disabled until configured in aimh_config.h: %s\n", missing.c_str());
  }
  printHelp();
#if AIMH_ENABLE_BLE
  if (!ble.begin(bleDeviceInfo())) Serial.println("# BLE ERROR: control queue not created");
#endif
  last_stats_ms = millis();
}

void loop() {
  while (Serial.available()) handleCommand(static_cast<char>(Serial.read()));

  AdsFrame f;
  while (ads.poll(f)) {
    Serial.printf("E,%lu,%lld,%lu,%06lX,%ld,%ld\n", (unsigned long)ecg_seq++, (long long)f.drdy_us,
                  (unsigned long)f.drdy_index, (unsigned long)f.status, (long)f.ch1, (long)f.ch2);
#if AIMH_ENABLE_BLE
    ble.pushEcg(f, ads.testSignalOn());
#endif
  }
  if (ads.streaming() && !drdy_timeout_reported && millis() - ecg_started_ms > DRDY_TIMEOUT_MS &&
      ads.msSinceLastDrdy() > DRDY_TIMEOUT_MS) {
    Serial.printf("# ECG ERROR: no DRDY edge for %lu ms - check DRDY/START wiring and SJ1\n",
                  (unsigned long)DRDY_TIMEOUT_MS);
    drdy_timeout_reported = true;
  }

  GsrSample g;
  if (gsr.poll(g)) {
    Serial.printf("G,%lu,%lld,%d,%.3f\n", (unsigned long)g.seq, (long long)g.t_us, g.raw, g.millivolts);
#if AIMH_ENABLE_BLE
    ble.pushGsr(g);
#endif
  }

  const uint32_t now = millis();
#if AIMH_ENABLE_BLE
  ble.service(now);
  uint8_t op;
  while (ble.takeOpcode(op)) handleBleOpcode(op);
  if (ble.connected() && now - last_ble_status_ms >= AIMH_BLE_STATUS_PERIOD_MS) {
    ble.sendStatus(bleStatus());
    last_ble_status_ms = now;
  }
#endif
  if ((ads.streaming() || gsr.streaming()) && now - last_stats_ms >= STATS_PERIOD_MS) {
    printStats(now);
    last_stats_ms = now;
  } else if (!ads.streaming() && !gsr.streaming()) {
    last_stats_ms = now;
  }
}
