#include "ads1292r.h"

#include <SPI.h>
#include <esp_timer.h>

#include "aimh_config.h"

// Opcodes - ADS1292R datasheet SBAS502B, SPI command definitions (and the
// ProtoCentral header for the subset it uses).
static const uint8_t OP_START  = 0x08;
static const uint8_t OP_STOP   = 0x0A;
static const uint8_t OP_RDATAC = 0x10;
static const uint8_t OP_SDATAC = 0x11;
static const uint8_t OP_RREG   = 0x20;
static const uint8_t OP_WREG   = 0x40;

// Register addresses (datasheet register map; ProtoCentral header).
static const uint8_t REG_ID = 0x00, REG_CONFIG1 = 0x01, REG_CONFIG2 = 0x02,
                     REG_LOFF = 0x03, REG_CH1SET = 0x04, REG_CH2SET = 0x05,
                     REG_RLDSENS = 0x06, REG_LOFFSENS = 0x07, REG_RESP1 = 0x09,
                     REG_RESP2 = 0x0A;

// Bytes in one RDATAC frame: 24 status bits + 2 x 24 channel bits = 72 bits
// (datasheet p29).
static const int FRAME_BYTES = 9;
// Gap between bytes of a multi-byte command: the datasheet requires at least
// 4 tCLK (~7.8 us at the 512 kHz internal clock); 10 us gives margin.
static const uint32_t BYTE_GAP_US = 10;

static volatile uint32_t g_drdy_count = 0;
static volatile int64_t g_drdy_us = 0;
static bool g_drdy_attached = false;

static void IRAM_ATTR onDrdy() {
  g_drdy_us = esp_timer_get_time();
  g_drdy_count = g_drdy_count + 1;
}

static void attachDrdy(int pin) {
  if (!g_drdy_attached) attachInterrupt(digitalPinToInterrupt(pin), onDrdy, FALLING);
  g_drdy_attached = true;
}

static void detachDrdy(int pin) {
  if (g_drdy_attached) detachInterrupt(digitalPinToInterrupt(pin));
  g_drdy_attached = false;
}

// DRDY falling edges counted over ms milliseconds (interrupt must be attached).
static uint32_t countDrdyEdges(uint32_t ms) {
  noInterrupts(); g_drdy_count = 0; interrupts();
  delay(ms);
  return g_drdy_count;
}

static String hex2(uint8_t v) {
  char b[3];
  snprintf(b, sizeof(b), "%02X", v);
  return String(b);
}

SPISettings Ads1292r::spiSettings() const {
  return SPISettings(spi_hz_override_ ? spi_hz_override_ : ADS_SPI_HZ, MSBFIRST, SPI_MODE1);
}

bool Ads1292r::pinsConfigured(const AdsPins& p, String& missing) {
  missing = "";
  const struct { const char* name; int pin; } all[] = {
      {"PIN_ADS_SCK", p.sck},   {"PIN_ADS_MISO", p.miso}, {"PIN_ADS_MOSI", p.mosi},
      {"PIN_ADS_CS", p.cs},     {"PIN_ADS_DRDY", p.drdy}, {"PIN_ADS_START", p.start},
      {"PIN_ADS_PWDN", p.pwdn}};
  for (const auto& e : all) {
    if (e.pin == AIMH_UNSET) {
      missing += missing.length() ? ", " : "";
      missing += e.name;
    }
  }
  return missing.length() == 0;
}

void Ads1292r::command(uint8_t op) {
  SPI.beginTransaction(spiSettings());
  digitalWrite(pins_.cs, LOW);
  delayMicroseconds(BYTE_GAP_US);
  SPI.transfer(op);
  delayMicroseconds(BYTE_GAP_US);
  digitalWrite(pins_.cs, HIGH);
  SPI.endTransaction();
  delayMicroseconds(BYTE_GAP_US);
}

// Bits the datasheet fixes, enforced exactly as the ProtoCentral driver does.
uint8_t Ads1292r::enforceFixedBits(uint8_t addr, uint8_t v) {
  switch (addr) {
    case 0x01: return v & 0x87;                    // CONFIG1 bits[6:3] = 0
    case 0x02: return (v & 0xFB) | 0x80;           // CONFIG2 bit7 = 1, bit2 = 0
    case 0x03: return (v & 0xFD) | 0x10;           // LOFF
    case 0x07: return v & 0x3F;                    // LOFF_SENS
    case 0x08: return v & 0x5F;                    // LOFF_STAT (only CLK_DIV writable)
    case 0x09: return v | 0x02;                    // RESP1 bit1 = 1
    case 0x0A: return (v & 0x87) | 0x01;           // RESP2 bits[6:3] = 0, bit0 = 1
    case 0x0B: return v & 0x0F;                    // GPIO
    default:   return v;
  }
}

bool Ads1292r::writeRegister(uint8_t addr, uint8_t value) {
  SPI.beginTransaction(spiSettings());
  digitalWrite(pins_.cs, LOW);
  delayMicroseconds(BYTE_GAP_US);
  SPI.transfer(OP_WREG | addr);
  delayMicroseconds(BYTE_GAP_US);
  SPI.transfer(0x00);                              // write 1 register (n - 1 = 0)
  delayMicroseconds(BYTE_GAP_US);
  SPI.transfer(enforceFixedBits(addr, value));
  delayMicroseconds(BYTE_GAP_US);
  digitalWrite(pins_.cs, HIGH);
  SPI.endTransaction();
  delayMicroseconds(BYTE_GAP_US);
  return true;
}

bool Ads1292r::readRegisters(uint8_t addr, uint8_t* out, uint8_t count) {
  if (streaming_ || count == 0) return false;
  SPI.beginTransaction(spiSettings());
  digitalWrite(pins_.cs, LOW);
  delayMicroseconds(BYTE_GAP_US);
  SPI.transfer(OP_RREG | addr);
  delayMicroseconds(BYTE_GAP_US);
  SPI.transfer(count - 1);
  for (uint8_t i = 0; i < count; ++i) {
    delayMicroseconds(BYTE_GAP_US);
    out[i] = SPI.transfer(0x00);                   // DIN held low while reading (datasheet)
  }
  delayMicroseconds(BYTE_GAP_US);
  digitalWrite(pins_.cs, HIGH);
  SPI.endTransaction();
  return true;
}

bool Ads1292r::writeAndVerify(uint8_t addr, uint8_t value) {
  writeRegister(addr, value);
  delay(10);                                       // vendor waits 10 ms between writes
  uint8_t back = 0;
  readRegisters(addr, &back, 1);
  const uint8_t expected = enforceFixedBits(addr, value);
  if (back != expected) {
    error_ = "register 0x" + String(addr, HEX) + " wrote 0x" + String(expected, HEX) +
             " read back 0x" + String(back, HEX);
    return false;
  }
  return true;
}

bool Ads1292r::begin(const AdsPins& pins) {
  pins_ = pins;
  ready_ = streaming_ = test_on_ = false;
  error_ = "";
  String missing;
  if (!pinsConfigured(pins, missing)) {
    error_ = "pins not configured: " + missing;
    return false;
  }
  pinMode(pins_.cs, OUTPUT);
  digitalWrite(pins_.cs, HIGH);
  pinMode(pins_.start, OUTPUT);
  pinMode(pins_.pwdn, OUTPUT);
  pinMode(pins_.drdy, INPUT);
  SPI.begin(pins_.sck, pins_.miso, pins_.mosi, -1);   // CS driven manually

  // ProtoCentral ads1292Init() sequence and delays.
  digitalWrite(pins_.pwdn, HIGH); delay(100);         // reset pulse on PWDN/RESET
  digitalWrite(pins_.pwdn, LOW);  delay(100);
  digitalWrite(pins_.pwdn, HIGH); delay(100);
  delay(100);
  digitalWrite(pins_.start, LOW);  delay(20);
  digitalWrite(pins_.start, HIGH); delay(20);
  digitalWrite(pins_.start, LOW);  delay(100);        // hard stop
  command(OP_START);
  command(OP_STOP);
  delay(50);
  command(OP_SDATAC);                                  // registers readable only in SDATAC
  delay(300);

  readRegisters(REG_ID, &id_, 1);
  if (id_ != ADS_EXPECTED_ID) {
    error_ = "device ID 0x" + String(id_, HEX) + " (expected 0x73 for ADS1292R). "
             "0x00 or 0xFF usually means no SPI response: check power, SJ1, wiring, pins.";
    return false;
  }
  const struct { uint8_t addr, value; } regs[] = {
      {REG_CONFIG1, ADS_REG_CONFIG1}, {REG_CONFIG2, ADS_REG_CONFIG2},
      {REG_LOFF, ADS_REG_LOFF},       {REG_CH1SET, ADS_REG_CH1SET},
      {REG_CH2SET, ADS_REG_CH2SET},   {REG_RLDSENS, ADS_REG_RLDSENS},
      {REG_LOFFSENS, ADS_REG_LOFFSENS}, {REG_RESP1, ADS_REG_RESP1},
      {REG_RESP2, ADS_REG_RESP2}};
  for (const auto& r : regs) {
    if (!writeAndVerify(r.addr, r.value)) return false;
  }
  ch1set_ = ADS_REG_CH1SET;
  ch2set_ = ADS_REG_CH2SET;
  attachDrdy(pins_.drdy);
  ready_ = true;
  return true;
}

bool Ads1292r::setTestSignal(bool on) {
  if (!ready_ || streaming_) {
    error_ = streaming_ ? "stop streaming first" : "ADS1292R not initialised";
    return false;
  }
  // CONFIG2: INT_TEST (bit1) + TEST_FREQ (bit0). CHnSET: MUX = 0101 (test signal).
  const uint8_t c2 = on ? (ADS_REG_CONFIG2 | 0x03) : ADS_REG_CONFIG2;
  const uint8_t s1 = on ? ((ADS_REG_CH1SET & 0xF0) | 0x05) : ADS_REG_CH1SET;
  const uint8_t s2 = on ? ((ADS_REG_CH2SET & 0xF0) | 0x05) : ADS_REG_CH2SET;
  if (!writeAndVerify(REG_CONFIG2, c2) || !writeAndVerify(REG_CH1SET, s1) ||
      !writeAndVerify(REG_CH2SET, s2)) {
    return false;
  }
  ch1set_ = s1;
  ch2set_ = s2;
  test_on_ = on;
  return true;
}

bool Ads1292r::startStreaming() {
  if (!ready_) {
    error_ = "ADS1292R not initialised";
    return false;
  }
  if (streaming_) return true;
  stats_ = AdsStats();
  noInterrupts();
  g_drdy_count = 0;
  interrupts();
  last_handled_ = 0;
  command(OP_RDATAC);
  delay(10);
  digitalWrite(pins_.start, HIGH);                 // conversions start
  streaming_ = true;
  return true;
}

void Ads1292r::stopStreaming() {
  if (!streaming_) return;
  digitalWrite(pins_.start, LOW);
  command(OP_SDATAC);
  streaming_ = false;
}

int32_t Ads1292r::signExtend24(uint32_t v) {
  return (v & 0x800000) ? static_cast<int32_t>(v | 0xFF000000u) : static_cast<int32_t>(v);
}

bool Ads1292r::poll(AdsFrame& out) {
  if (!streaming_) return false;
  noInterrupts();
  const uint32_t count = g_drdy_count;
  const int64_t t = g_drdy_us;
  interrupts();
  stats_.drdy_edges = count;
  if (count == last_handled_) return false;
  if (count - last_handled_ > 1) stats_.frames_missed += count - last_handled_ - 1;
  last_handled_ = count;

  uint8_t b[FRAME_BYTES];
  SPI.beginTransaction(spiSettings());
  digitalWrite(pins_.cs, LOW);
  for (int i = 0; i < FRAME_BYTES; ++i) b[i] = SPI.transfer(0x00);
  digitalWrite(pins_.cs, HIGH);
  SPI.endTransaction();

  out.status = (uint32_t(b[0]) << 16) | (uint32_t(b[1]) << 8) | b[2];
  out.ch1 = signExtend24((uint32_t(b[3]) << 16) | (uint32_t(b[4]) << 8) | b[5]);
  out.ch2 = signExtend24((uint32_t(b[6]) << 16) | (uint32_t(b[7]) << 8) | b[8]);
  out.drdy_us = t;
  out.drdy_index = count;
  if ((out.status >> 20) != 0xC) stats_.bad_status_header++;
  stats_.frames_read++;
  return true;
}

String Ads1292r::diagnose(const AdsPins& pins) {
  if (streaming_) return "refused: stop streaming first (send x)\n";
  String missing;
  if (!pinsConfigured(pins, missing)) return "refused: pins not configured: " + missing + "\n";
  pins_ = pins;
  ready_ = test_on_ = false;                         // send 'a' again afterwards
  String r;

  SPI.end();                                         // release MISO so its level can be read
  detachDrdy(pins_.drdy);
  pinMode(pins_.cs, OUTPUT);    digitalWrite(pins_.cs, HIGH);
  pinMode(pins_.start, OUTPUT); digitalWrite(pins_.start, LOW);
  pinMode(pins_.pwdn, OUTPUT);  digitalWrite(pins_.pwdn, HIGH);   // normal operation, no reset pulse
  pinMode(pins_.drdy, INPUT);
  delay(50);

  // 0. Continuity to the breakout's TXB0108 translator (schematic U1). A pin wired
  // to a TXB0108 channel keeps the level it was last driven to against the
  // ESP32's weak opposite pull (the channel's 4 kOhm buffers hold it); an open
  // wire follows the pull. START (known to work) is the control. PWDN is not
  // toggled (that would reset the chip) and MISO is not driven.
  const struct { const char* name; int pin; } holdPins[] = {
      {"START", pins_.start}, {"CS", pins_.cs}, {"MOSI", pins_.mosi}, {"SCK", pins_.sck}};
  for (const auto& hp : holdPins) {
    pinMode(hp.pin, OUTPUT); digitalWrite(hp.pin, HIGH); delay(2);
    pinMode(hp.pin, INPUT_PULLDOWN); delay(1);
    const int after_high = digitalRead(hp.pin);
    pinMode(hp.pin, OUTPUT); digitalWrite(hp.pin, LOW); delay(2);
    pinMode(hp.pin, INPUT_PULLUP); delay(1);
    const int after_low = digitalRead(hp.pin);
    const char* verdict = (after_high == 1 && after_low == 0) ? "holds driven level: reaches a translator channel"
                          : (after_high == 0 && after_low == 1) ? "follows the pull: OPEN, not connected"
                                                                : "inconclusive";
    r += String("hold test ") + hp.name + " (GPIO " + hp.pin + "): driven high then pull-down reads " +
         after_high + ", driven low then pull-up reads " + after_low + " -> " + verdict + "\n";
  }
  pinMode(pins_.cs, OUTPUT);    digitalWrite(pins_.cs, HIGH);
  pinMode(pins_.start, OUTPUT); digitalWrite(pins_.start, LOW);
  pinMode(pins_.mosi, OUTPUT);  digitalWrite(pins_.mosi, LOW);
  pinMode(pins_.sck, OUTPUT);   digitalWrite(pins_.sck, LOW);
  delay(10);

  // 1. Is MISO driven? A line nobody drives follows the ESP32's weak pull resistor.
  for (int cs_high = 1; cs_high >= 0; --cs_high) {
    digitalWrite(pins_.cs, cs_high ? HIGH : LOW);
    pinMode(pins_.miso, INPUT_PULLUP);   delay(2);
    const int up = digitalRead(pins_.miso);
    pinMode(pins_.miso, INPUT_PULLDOWN); delay(2);
    const int down = digitalRead(pins_.miso);
    r += String("MISO with CS ") + (cs_high ? "high" : "low") + ": pull-up reads " + up +
         ", pull-down reads " + down + (up != down ? " (follows the pull: not driven)\n" : " (driven)\n");
  }
  digitalWrite(pins_.cs, HIGH);
  pinMode(pins_.miso, INPUT);

  // 2. Is the chip converting? Count DRDY falling edges with START low, then high.
  r += "DRDY level with START low: " + String(digitalRead(pins_.drdy)) + "\n";
  attachDrdy(pins_.drdy);
  const uint32_t edges_idle = countDrdyEdges(200);
  digitalWrite(pins_.start, HIGH);
  const uint32_t edges_running = countDrdyEdges(200);
  digitalWrite(pins_.start, LOW);
  delay(20);
  r += "DRDY falling edges in 200 ms: START pin low " + String(edges_idle) + ", START pin high " +
       String(edges_running) + "\n";

  // 3. Does the chip receive SPI commands? With the START pin low, the START
  // opcode must make DRDY run and the STOP opcode must halt it. This needs CS,
  // SCK and MOSI but not MISO. Opcodes only, no register writes.
  SPI.begin(pins_.sck, pins_.miso, pins_.mosi, -1);
  static const uint32_t kCmdHz[] = {1000000, 125000};
  for (uint32_t hz : kCmdHz) {
    spi_hz_override_ = hz;
    command(OP_START);
    const uint32_t after_start = countDrdyEdges(200);
    command(OP_STOP);
    delay(20);
    const uint32_t after_stop = countDrdyEdges(200);
    r += "DRDY edges in 200 ms at " + String(hz / 1000) + " kHz: after START opcode " +
         String(after_start) + ", after STOP opcode " + String(after_stop) + "\n";
  }

  // 4. ID register at the clock rates the wiring record reports (no register writes).
  static const uint32_t kHz[] = {1000000, 500000, 125000};
  for (uint32_t hz : kHz) {
    spi_hz_override_ = hz;
    command(OP_SDATAC);
    delay(10);
    uint8_t id = 0;
    readRegisters(REG_ID, &id, 1);
    r += "ID at " + String(hz / 1000) + " kHz: 0x" + hex2(id) + "\n";
  }
  uint8_t regs[12];
  readRegisters(0x00, regs, 12);                     // still at 125 kHz
  r += "registers 0x00-0x0B at 125 kHz:";
  for (int i = 0; i < 12; ++i) r += " " + hex2(regs[i]);
  r += "\n";
  spi_hz_override_ = 0;

  // 5. Steps 3 and 4 again with bit-banged SPI mode 1 (GPIO only, ~25 kHz), which
  // bypasses the ESP32 SPI peripheral: separates a firmware fault from a wiring one.
  SPI.end();
  pinMode(pins_.sck, OUTPUT);  digitalWrite(pins_.sck, LOW);
  pinMode(pins_.mosi, OUTPUT); digitalWrite(pins_.mosi, LOW);
  pinMode(pins_.miso, INPUT);
  auto bbByte = [&](uint8_t out) {
    uint8_t in = 0;
    for (int b = 7; b >= 0; --b) {
      digitalWrite(pins_.sck, HIGH);                 // mode 1: data out on the rising edge
      digitalWrite(pins_.mosi, (out >> b) & 1);
      delayMicroseconds(20);
      digitalWrite(pins_.sck, LOW);                  // sampled on the falling edge
      in = (in << 1) | (digitalRead(pins_.miso) & 1);
      delayMicroseconds(20);
    }
    return in;
  };
  auto bbSelect = [&](bool on) {
    delayMicroseconds(BYTE_GAP_US);
    digitalWrite(pins_.cs, on ? LOW : HIGH);
    delayMicroseconds(BYTE_GAP_US);
  };
  bbSelect(true); bbByte(OP_START); bbSelect(false);
  const uint32_t bb_after_start = countDrdyEdges(200);
  bbSelect(true); bbByte(OP_STOP); bbSelect(false);
  delay(20);
  const uint32_t bb_after_stop = countDrdyEdges(200);
  r += "bit-banged SPI, DRDY edges in 200 ms: after START opcode " + String(bb_after_start) +
       ", after STOP opcode " + String(bb_after_stop) + "\n";
  bbSelect(true); bbByte(OP_SDATAC); bbSelect(false);
  delay(10);
  bbSelect(true);
  bbByte(OP_RREG | REG_ID);
  delayMicroseconds(BYTE_GAP_US);
  bbByte(0x00);
  delayMicroseconds(BYTE_GAP_US);
  const uint8_t bb_id = bbByte(0x00);
  bbSelect(false);
  r += "bit-banged SPI, ID: 0x" + hex2(bb_id) + "\n";
  detachDrdy(pins_.drdy);
  SPI.begin(pins_.sck, pins_.miso, pins_.mosi, -1);   // hand the pins back to the SPI peripheral
  return r;
}

uint32_t Ads1292r::msSinceLastDrdy() const {
  noInterrupts();
  const int64_t t = g_drdy_us;
  interrupts();
  if (t == 0) return UINT32_MAX;
  return static_cast<uint32_t>((esp_timer_get_time() - t) / 1000);
}

float Ads1292r::countsToMillivolts(int32_t counts, uint8_t chset) const {
  // PGA gain code, CHnSET bits[6:4] (datasheet p43).
  static const float kGain[8] = {6, 1, 2, 3, 4, 8, 12, 0};
  const float gain = kGain[(chset >> 4) & 0x07];
  if (gain == 0) return NAN;
  return 1000.0f * counts * (ADS_VREF_V / 8388607.0f) / gain;
}
