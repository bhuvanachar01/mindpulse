#include "ble_link.h"

#if AIMH_ENABLE_BLE

#include <BLE2902.h>
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <esp_timer.h>
#include <freertos/FreeRTOS.h>
#include <freertos/queue.h>

#include <atomic>

using namespace aimh_ble;

namespace {

BLEServer* g_server = nullptr;
BLECharacteristic* g_info = nullptr;
BLECharacteristic* g_status = nullptr;
BLECharacteristic* g_ecg = nullptr;
BLECharacteristic* g_gsr = nullptr;
BLECharacteristic* g_control = nullptr;
QueueHandle_t g_ops = nullptr;

// Written from the BLE task, read from the loop.
std::atomic<bool> g_connected{false};
std::atomic<bool> g_disconnect_event{false};
std::atomic<uint16_t> g_mtu{23};
std::atomic<uint32_t> g_dropped{0};
std::atomic<uint16_t> g_rejected{0};

const uint32_t MTU_POLL_MS = 250;
const uint32_t READVERTISE_DELAY_MS = 500;   // as in the core's Notify example
uint32_t g_last_mtu_poll_ms = 0;

class ServerCallbacks : public BLEServerCallbacks {
  void onConnect(BLEServer*) override { g_connected = true; }
  void onDisconnect(BLEServer*) override {
    g_connected = false;
    g_mtu = 23;
    g_disconnect_event = true;
  }
};

class DataCallbacks : public BLECharacteristicCallbacks {
  // Only a failed send counts as dropped; "nobody subscribed" is not a drop.
  void onStatus(BLECharacteristic*, Status s, uint32_t) override {
    if (s == ERROR_GATT || s == ERROR_INDICATE_FAILURE) g_dropped++;
  }
};

class ControlCallbacks : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic* c) override {
    const String v = c->getValue();
    const uint8_t op = v.length() == 1 ? uint8_t(v[0]) : 0;
    if (v.length() != 1 || !g_ops || xQueueSend(g_ops, &op, 0) != pdTRUE) g_rejected++;
  }
};

ServerCallbacks g_server_callbacks;
DataCallbacks g_data_callbacks;
ControlCallbacks g_control_callbacks;

void notify(BLECharacteristic* c, const uint8_t* buf, size_t len) {
  c->setValue(const_cast<uint8_t*>(buf), len);
  c->notify();
}

}  // namespace

bool BleLink::begin(const DeviceInfo& info) {
  const uint64_t mac = ESP.getEfuseMac();   // byte 0 of the MAC is the low byte
  char name[16];
  snprintf(name, sizeof(name), "AIMH-%02X%02X", unsigned((mac >> 32) & 0xFF),
           unsigned((mac >> 40) & 0xFF));
  BLEDevice::init(name);
  BLEDevice::setMTU(AIMH_BLE_PREFERRED_MTU);
  g_ops = xQueueCreate(8, sizeof(uint8_t));

  g_server = BLEDevice::createServer();
  g_server->setCallbacks(&g_server_callbacks);
  BLEService* svc = g_server->createService(SERVICE_UUID);
  g_info = svc->createCharacteristic(DEVICE_INFO_UUID, BLECharacteristic::PROPERTY_READ);
  g_status = svc->createCharacteristic(
      STATUS_UUID, BLECharacteristic::PROPERTY_READ | BLECharacteristic::PROPERTY_NOTIFY);
  g_ecg = svc->createCharacteristic(ECG_DATA_UUID, BLECharacteristic::PROPERTY_NOTIFY);
  g_gsr = svc->createCharacteristic(GSR_DATA_UUID, BLECharacteristic::PROPERTY_NOTIFY);
  g_control = svc->createCharacteristic(CONTROL_UUID, BLECharacteristic::PROPERTY_WRITE);
#if defined(CONFIG_BLUEDROID_ENABLED)
  // NimBLE adds the 0x2902 descriptor to notify characteristics itself.
  g_status->addDescriptor(new BLE2902());
  g_ecg->addDescriptor(new BLE2902());
  g_gsr->addDescriptor(new BLE2902());
#endif
  g_ecg->setCallbacks(&g_data_callbacks);
  g_gsr->setCallbacks(&g_data_callbacks);
  g_control->setCallbacks(&g_control_callbacks);

  uint8_t buf[DEVICE_INFO_BYTES];
  g_info->setValue(buf, encodeDeviceInfo(buf, info));
  svc->start();

  BLEAdvertising* adv = BLEDevice::getAdvertising();
  adv->addServiceUUID(SERVICE_UUID);
  adv->setScanResponse(true);   // the 128-bit UUID fills the advertising packet; name goes here
  BLEDevice::startAdvertising();
  Serial.printf("# BLE: advertising as %s, AIMH protocol v%u, service %s\n", name,
                unsigned(PROTOCOL_VERSION), SERVICE_UUID);
  return g_ops != nullptr;
}

void BleLink::service(uint32_t now_ms) {
  if (g_disconnect_event.exchange(false)) {
    advertising_restart_pending_ = true;
    disconnected_at_ms_ = now_ms;
  }
  if (advertising_restart_pending_ && now_ms - disconnected_at_ms_ >= READVERTISE_DELAY_MS) {
    BLEDevice::startAdvertising();
    advertising_restart_pending_ = false;
  }
  if (g_connected && now_ms - g_last_mtu_poll_ms >= MTU_POLL_MS) {
    g_mtu = g_server->getPeerMTU(g_server->getConnId());
    g_last_mtu_poll_ms = now_ms;
  }
}

bool BleLink::takeOpcode(uint8_t& op) {
  return g_ops && xQueueReceive(g_ops, &op, 0) == pdTRUE;
}

bool BleLink::connected() const { return g_connected; }
uint16_t BleLink::mtu() const { return g_mtu; }
void BleLink::countRejectedControl() { g_rejected++; }
bool BleLink::canSendData() const { return connected() && mtu() >= MIN_ATT_MTU; }

void BleLink::startEcgStream() {
  ecg_n_ = 0;
  ecg_seq_ = 0;
  ecg_last_index_ = 0;   // the first frame of a stream has drdy_index 1
  ecg_gap_ = false;
}

void BleLink::startGsrStream() {
  gsr_n_ = 0;
  gsr_seq_ = 0;
  gsr_started_ = false;
  gsr_gap_ = false;
}

void BleLink::stopStreams() {
  flushEcg();
  flushGsr();
}

void BleLink::pushEcg(const AdsFrame& f, bool test_signal_on) {
  // A packet holds consecutive frames with one test-signal state only.
  if (ecg_n_ > 0 && (f.drdy_index != ecg_last_index_ + 1 || test_signal_on != ecg_test_)) flushEcg();
  if (ecg_n_ == 0) {
    ecg_gap_ = ecg_gap_ || f.drdy_index != ecg_last_index_ + 1;
    ecg_first_index_ = f.drdy_index;
    ecg_first_us_ = f.drdy_us;
    ecg_test_ = test_signal_on;
    ecg_invalid_ = 0;
  }
  if ((f.status >> 20) != 0xC) ecg_invalid_ |= uint16_t(1u << ecg_n_);   // marked, never repaired
  ecg_ch2_[ecg_n_] = f.ch2;
  ecg_ch1_[ecg_n_] = f.ch1;
  ecg_last_us_ = f.drdy_us;
  ecg_last_index_ = f.drdy_index;
  if (++ecg_n_ >= AIMH_BLE_ECG_SAMPLES_PER_PACKET) flushEcg();
}

void BleLink::flushEcg() {
  if (ecg_n_ == 0) return;
  if (canSendData()) {
    DataHeader h;
    h.type = TYPE_ECG;
    h.flags = uint16_t((ecg_test_ ? FLAG_TEST_SIGNAL : 0) | FLAG_RESPIRATION_UNVERIFIED |
                       (ADS_REG_LOFFSENS == 0 ? FLAG_LEAD_OFF_NOT_MONITORED : 0) |
                       (ecg_gap_ ? FLAG_GAP_BEFORE : 0));
    h.packet_seq = ecg_seq_++;
    h.first_sample_index = ecg_first_index_;
    h.first_sample_time_us = uint64_t(ecg_first_us_);
    h.last_sample_offset_us = uint32_t(ecg_last_us_ - ecg_first_us_);
    h.sample_count = ecg_n_;
    h.channel_mask = 0x03;   // ECG (ch2) + ch1 respiration path (unverified)
    h.invalid_mask = ecg_invalid_;
    uint8_t buf[MAX_DATA_PACKET_BYTES];
    notify(g_ecg, buf, encodeEcg(buf, h, ecg_ch2_, ecg_ch1_));
  }
  ecg_n_ = 0;
  ecg_gap_ = false;
}

void BleLink::pushGsr(const GsrSample& g) {
  if (gsr_n_ > 0) {
    const int64_t off_units = (g.t_us - gsr_first_us_) / int64_t(GSR_TIME_UNIT_US);
    if (g.seq != gsr_last_index_ + 1 || off_units < 0 || off_units > 0xFFFF) flushGsr();
  }
  if (gsr_n_ == 0) {
    gsr_gap_ = gsr_gap_ || (gsr_started_ && g.seq != gsr_last_index_ + 1);
    gsr_first_index_ = g.seq;
    gsr_first_us_ = g.t_us;
  }
  gsr_raw_[gsr_n_] = g.raw;
  gsr_off_[gsr_n_] = uint16_t((g.t_us - gsr_first_us_) / int64_t(GSR_TIME_UNIT_US));
  gsr_last_index_ = g.seq;
  gsr_started_ = true;
  if (++gsr_n_ >= AIMH_BLE_GSR_SAMPLES_PER_PACKET) flushGsr();
}

void BleLink::flushGsr() {
  if (gsr_n_ == 0) return;
  if (canSendData()) {
    DataHeader h;
    h.type = TYPE_GSR;
    h.flags = uint16_t(FLAG_GSR_UNVALIDATED | (gsr_gap_ ? FLAG_GAP_BEFORE : 0));
    h.packet_seq = gsr_seq_++;
    h.first_sample_index = gsr_first_index_;
    h.first_sample_time_us = uint64_t(gsr_first_us_);
    h.last_sample_offset_us = uint32_t(gsr_off_[gsr_n_ - 1]) * GSR_TIME_UNIT_US;
    h.sample_count = gsr_n_;
    h.channel_mask = uint8_t(1u << GSR_ADS1115_CHANNEL);
    h.invalid_mask = 0;
    uint8_t buf[MAX_DATA_PACKET_BYTES];
    notify(g_gsr, buf, encodeGsr(buf, h, gsr_raw_, gsr_off_));
  }
  gsr_n_ = 0;
  gsr_gap_ = false;
}

void BleLink::sendStatus(Status s) {
  s.status_seq = status_seq_++;
  s.att_mtu = connected() ? mtu() : 0;
  s.ble_packets_dropped = g_dropped;
  s.control_rejected = g_rejected;
  if (mtuTooSmall()) s.status_flags |= STATUS_MTU_TOO_SMALL;
  uint8_t buf[STATUS_BYTES];
  const size_t len = encodeStatus(buf, s);
  g_status->setValue(buf, len);
  if (connected() && mtu() >= STATUS_BYTES + 3) g_status->notify();
}

void BleLink::printGoldenSelfTest(Print& out) {
  // Inputs and expected bytes copied from ../protocol/golden_vectors_v1.json.
  int failures = 0;
  auto check = [&](const char* name, const uint8_t* buf, size_t len, const char* expected_hex) {
    char hex[2 * MAX_DATA_PACKET_BYTES + 1];
    for (size_t i = 0; i < len; ++i) snprintf(hex + 2 * i, 3, "%02x", buf[i]);
    hex[2 * len] = 0;
    const bool ok = strcmp(hex, expected_hex) == 0;
    failures += ok ? 0 : 1;
    out.printf("# BLE-SELFTEST %-30s %s %u bytes %s\n", name, ok ? "PASS" : "FAIL", unsigned(len), hex);
  };
  uint8_t buf[MAX_DATA_PACKET_BYTES];

  const DataHeader h1 = {TYPE_ECG, 0x0007, 5, 1201, 38110034ull, 8020, 2, 0x03, 0x0002};
  const int32_t e1[2] = {40668, 0}, r1[2] = {-1724, 0};
  check("ecg_two_channels_test_signal", buf, encodeEcg(buf, h1, e1, r1),
        "0101070005000000b10400005283450200000000541f000002030200dc9e0044f9ff000000000000");

  const DataHeader h2 = {TYPE_ECG, 0x000C, 0xFFFFFFFFu, 1, 0xFFFFFFFFFFFFull, 8000, 2, 0x01, 0};
  const int32_t e2[2] = {-8388608, 8388607};
  check("ecg_int24_extremes", buf, encodeEcg(buf, h2, e2, nullptr),
        "01010c00ffffffff01000000ffffffffffff0000401f000002010000000080ffff7f");

  const DataHeader h3 = {TYPE_GSR, 0x0010, 3, 30, 5005629ull, 9300, 2, 0x01, 0};
  const int16_t g3[2] = {-3, 360};
  const uint16_t o3[2] = {0, 930};
  check("gsr_two_samples", buf, encodeGsr(buf, h3, g3, o3),
        "01021000030000001e0000003d614c00000000005424000002010000fdff00006801a203");

  const Status s4 = {0x01DB, 60, 64489000ull, 7484, 0, 0, 6332, 0, 0, 185, 0};
  check("status", buf, encodeStatus(buf, s4),
        "0103db013c0000002806d803000000003c1d00000000000000000000bc1800000000000000000000b9000000");

  const DeviceInfo d5 = {12500, 12, 4, 2420, 4096, 128, 0, 0x48, {0x00, 0xA0, 0x40, 0x60, 0xF2, 0x03},
                         10, 10, "aimh-esp32s3-acq 0.2.0-ble"};
  check("device_info", buf, encodeDeviceInfo(buf, d5),
        "01040000d4300c04740900108000004800a04060f2030a0a61696d682d657370333273332d61637120302e322e302d626c65000000000000");

  out.printf("# BLE-SELFTEST %s (%d of 5 golden vectors differ)\n", failures ? "FAILED" : "PASSED", failures);
}

#endif  // AIMH_ENABLE_BLE
