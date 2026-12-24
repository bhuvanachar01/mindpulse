// BLE link for the AIMH firmware: implements AIMH BLE protocol v1
// (../protocol/AIMH_BLE_PROTOCOL_v1.md). Compiled only when AIMH_ENABLE_BLE is 1.
//
// Threading: the BLE stack calls back on its own task. Callbacks only set atomic
// flags, bump counters and queue CONTROL opcodes; every packet is built and sent
// from the Arduino loop, so acquisition code is never entered from the BLE task.
#pragma once

#include "aimh_config.h"

#if AIMH_ENABLE_BLE

#include <Arduino.h>

#include "ads1292r.h"
#include "aimh_ble_protocol.h"
#include "gsr_ads1115.h"

class BleLink {
 public:
  // Starts the BLE stack, the GATT service and advertising. `info` is copied.
  bool begin(const aimh_ble::DeviceInfo& info);

  // Call every loop: restarts advertising after a disconnect and tracks the MTU.
  void service(uint32_t now_ms);

  // Next CONTROL opcode written by the client, if any.
  bool takeOpcode(uint8_t& op);

  // Stream boundaries: packet_seq and the sample-gap tracker restart; stop
  // sends any partially filled packet.
  void startEcgStream();
  void startGsrStream();
  void stopStreams();

  // One acquired sample. Packets go out every ecg/gsr batch size or on a gap.
  void pushEcg(const AdsFrame& f, bool test_signal_on);
  void pushGsr(const GsrSample& g);

  // Fills att_mtu, ble_packets_dropped and control_rejected, then notifies.
  void sendStatus(aimh_ble::Status s);

  bool connected() const;
  uint16_t mtu() const;
  bool mtuTooSmall() const { return connected() && mtu() < aimh_ble::MIN_ATT_MTU; }
  void countRejectedControl();

  // Encodes the protocol golden vectors with this firmware's encoder and prints
  // PASS/FAIL against the bytes in golden_vectors_v1.json (serial command 'p').
  static void printGoldenSelfTest(Print& out);

 private:
  void flushEcg();
  void flushGsr();
  bool canSendData() const;

  // ECG batch under construction.
  int32_t ecg_ch2_[aimh_ble::MAX_SAMPLES_PER_PACKET];
  int32_t ecg_ch1_[aimh_ble::MAX_SAMPLES_PER_PACKET];
  uint8_t ecg_n_ = 0;
  uint16_t ecg_invalid_ = 0;
  uint32_t ecg_first_index_ = 0, ecg_last_index_ = 0;
  int64_t ecg_first_us_ = 0, ecg_last_us_ = 0;
  bool ecg_test_ = false, ecg_gap_ = false;
  uint32_t ecg_seq_ = 0;

  // GSR batch under construction.
  int16_t gsr_raw_[aimh_ble::MAX_SAMPLES_PER_PACKET];
  uint16_t gsr_off_[aimh_ble::MAX_SAMPLES_PER_PACKET];
  uint8_t gsr_n_ = 0;
  uint32_t gsr_first_index_ = 0, gsr_last_index_ = 0;
  int64_t gsr_first_us_ = 0;
  bool gsr_gap_ = false, gsr_started_ = false;
  uint32_t gsr_seq_ = 0;

  uint32_t status_seq_ = 0;
  uint32_t disconnected_at_ms_ = 0;
  bool advertising_restart_pending_ = false;
};

#endif  // AIMH_ENABLE_BLE
