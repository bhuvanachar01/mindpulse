// AIMH BLE protocol v1 - packet layouts and encoders (no Arduino dependencies).
//
// Normative spec: ../protocol/AIMH_BLE_PROTOCOL_v1.md. Executable reference and
// golden vectors: ../tools/aimh_ble_protocol.py, ../protocol/golden_vectors_v1.json.
// Every encoder here must reproduce the golden bytes exactly (serial command 'p'
// in the BLE build prints them for comparison). Little-endian throughout.
#pragma once

#include <stddef.h>
#include <stdint.h>
#include <string.h>

namespace aimh_ble {

static const uint8_t PROTOCOL_VERSION = 1;

static const char* const SERVICE_UUID     = "28aa0001-a512-410a-b948-c2e51a5ed046";
static const char* const DEVICE_INFO_UUID = "28aa0002-a512-410a-b948-c2e51a5ed046";
static const char* const STATUS_UUID      = "28aa0003-a512-410a-b948-c2e51a5ed046";
static const char* const ECG_DATA_UUID    = "28aa0004-a512-410a-b948-c2e51a5ed046";
static const char* const GSR_DATA_UUID    = "28aa0005-a512-410a-b948-c2e51a5ed046";
static const char* const CONTROL_UUID     = "28aa0006-a512-410a-b948-c2e51a5ed046";

static const uint8_t TYPE_ECG = 0x01, TYPE_GSR = 0x02, TYPE_STATUS = 0x03, TYPE_DEVICE_INFO = 0x04;

// Data-packet flags.
static const uint16_t FLAG_TEST_SIGNAL = 1u << 0;
static const uint16_t FLAG_RESPIRATION_UNVERIFIED = 1u << 1;
static const uint16_t FLAG_LEAD_OFF_NOT_MONITORED = 1u << 2;
static const uint16_t FLAG_GAP_BEFORE = 1u << 3;
static const uint16_t FLAG_GSR_UNVALIDATED = 1u << 4;

// STATUS flags.
static const uint16_t STATUS_ADS1292R_READY = 1u << 0;
static const uint16_t STATUS_ECG_STREAMING = 1u << 1;
static const uint16_t STATUS_TEST_SIGNAL = 1u << 2;
static const uint16_t STATUS_ADS1115_READY = 1u << 3;
static const uint16_t STATUS_GSR_STREAMING = 1u << 4;
static const uint16_t STATUS_DRDY_TIMEOUT = 1u << 5;
static const uint16_t STATUS_LEAD_OFF_NOT_MONITORED = 1u << 6;
static const uint16_t STATUS_RESPIRATION_UNVERIFIED = 1u << 7;
static const uint16_t STATUS_GSR_UNVALIDATED = 1u << 8;
static const uint16_t STATUS_MTU_TOO_SMALL = 1u << 9;

// CONTROL opcodes.
static const uint8_t OP_INIT_ADS1292R = 0x01, OP_START_ECG = 0x02, OP_START_GSR = 0x03,
                     OP_STOP_ALL = 0x04, OP_TEST_SIGNAL_ON = 0x05, OP_TEST_SIGNAL_OFF = 0x06;

static const size_t DATA_HEADER_BYTES = 28;
static const size_t STATUS_BYTES = 44;
static const size_t DEVICE_INFO_BYTES = 56;
static const uint8_t MAX_SAMPLES_PER_PACKET = 16;
static const uint32_t GSR_TIME_UNIT_US = 10;
static const uint16_t MIN_ATT_MTU = 91;
static const size_t MAX_DATA_PACKET_BYTES = DATA_HEADER_BYTES + MAX_SAMPLES_PER_PACKET * 6;

inline uint8_t* putU8(uint8_t* p, uint8_t v) { *p = v; return p + 1; }
inline uint8_t* putU16(uint8_t* p, uint16_t v) {
  p[0] = uint8_t(v); p[1] = uint8_t(v >> 8); return p + 2;
}
inline uint8_t* putU32(uint8_t* p, uint32_t v) {
  for (int i = 0; i < 4; ++i) p[i] = uint8_t(v >> (8 * i));
  return p + 4;
}
inline uint8_t* putU64(uint8_t* p, uint64_t v) {
  for (int i = 0; i < 8; ++i) p[i] = uint8_t(v >> (8 * i));
  return p + 8;
}
inline uint8_t* putI24(uint8_t* p, int32_t v) {   // caller guarantees -2^23 <= v < 2^23
  const uint32_t u = uint32_t(v) & 0xFFFFFFu;
  p[0] = uint8_t(u); p[1] = uint8_t(u >> 8); p[2] = uint8_t(u >> 16);
  return p + 3;
}

struct DataHeader {
  uint8_t type;
  uint16_t flags;
  uint32_t packet_seq;
  uint32_t first_sample_index;
  uint64_t first_sample_time_us;
  uint32_t last_sample_offset_us;
  uint8_t sample_count;
  uint8_t channel_mask;
  uint16_t invalid_mask;
};

inline uint8_t* putHeader(uint8_t* p, const DataHeader& h) {
  p = putU8(p, PROTOCOL_VERSION);
  p = putU8(p, h.type);
  p = putU16(p, h.flags);
  p = putU32(p, h.packet_seq);
  p = putU32(p, h.first_sample_index);
  p = putU64(p, h.first_sample_time_us);
  p = putU32(p, h.last_sample_offset_us);
  p = putU8(p, h.sample_count);
  p = putU8(p, h.channel_mask);
  return putU16(p, h.invalid_mask);
}

// ECG packet: `ecg` (ADS1292R ch2) always; `ch1` (respiration path) when bit1 of
// channel_mask is set. Returns the packet length (buffer >= MAX_DATA_PACKET_BYTES).
inline size_t encodeEcg(uint8_t* out, const DataHeader& h, const int32_t* ecg, const int32_t* ch1) {
  uint8_t* p = putHeader(out, h);
  for (uint8_t i = 0; i < h.sample_count; ++i) {
    if (h.channel_mask & 0x01) p = putI24(p, ecg[i]);
    if (h.channel_mask & 0x02) p = putI24(p, ch1[i]);
  }
  return size_t(p - out);
}

// GSR packet: raw counts plus each sample's offset from the first, in 10 us units.
inline size_t encodeGsr(uint8_t* out, const DataHeader& h, const int16_t* raw,
                        const uint16_t* offset_10us) {
  uint8_t* p = putHeader(out, h);
  for (uint8_t i = 0; i < h.sample_count; ++i) {
    p = putU16(p, uint16_t(raw[i]));
    p = putU16(p, offset_10us[i]);
  }
  return size_t(p - out);
}

struct Status {
  uint16_t status_flags;
  uint32_t status_seq;
  uint64_t device_time_us;
  uint32_t ecg_frames, ecg_missed, ecg_bad_status, gsr_samples, gsr_timeouts;
  uint32_t ble_packets_dropped;
  uint16_t att_mtu;
  uint16_t control_rejected;
};

inline size_t encodeStatus(uint8_t* out, const Status& s) {
  uint8_t* p = putU8(out, PROTOCOL_VERSION);
  p = putU8(p, TYPE_STATUS);
  p = putU16(p, s.status_flags);
  p = putU32(p, s.status_seq);
  p = putU64(p, s.device_time_us);
  p = putU32(p, s.ecg_frames);
  p = putU32(p, s.ecg_missed);
  p = putU32(p, s.ecg_bad_status);
  p = putU32(p, s.gsr_samples);
  p = putU32(p, s.gsr_timeouts);
  p = putU32(p, s.ble_packets_dropped);
  p = putU16(p, s.att_mtu);
  p = putU16(p, s.control_rejected);
  return size_t(p - out);
}

struct DeviceInfo {
  uint16_t ecg_rate_centihz;
  uint8_t ecg_ch2_gain, ecg_ch1_gain;
  uint16_t ecg_vref_mv, gsr_fsr_mv, gsr_rate_hz;
  uint8_t gsr_ads1115_input, gsr_ads1115_address;
  uint8_t ads1292r_registers[6];   // CONFIG1, CONFIG2, CH1SET, CH2SET, RESP1, RESP2
  uint8_t ecg_samples_per_packet, gsr_samples_per_packet;
  const char* firmware_version;    // ASCII, at most 32 bytes (longer is truncated)
};

inline size_t encodeDeviceInfo(uint8_t* out, const DeviceInfo& d) {
  uint8_t* p = putU8(out, PROTOCOL_VERSION);
  p = putU8(p, TYPE_DEVICE_INFO);
  p = putU16(p, 0);
  p = putU16(p, d.ecg_rate_centihz);
  p = putU8(p, d.ecg_ch2_gain);
  p = putU8(p, d.ecg_ch1_gain);
  p = putU16(p, d.ecg_vref_mv);
  p = putU16(p, d.gsr_fsr_mv);
  p = putU16(p, d.gsr_rate_hz);
  p = putU8(p, d.gsr_ads1115_input);
  p = putU8(p, d.gsr_ads1115_address);
  memcpy(p, d.ads1292r_registers, 6);
  p += 6;
  p = putU8(p, d.ecg_samples_per_packet);
  p = putU8(p, d.gsr_samples_per_packet);
  memset(p, 0, 32);
  const size_t n = d.firmware_version ? strnlen(d.firmware_version, 32) : 0;
  if (n) memcpy(p, d.firmware_version, n);
  return size_t(p + 32 - out);
}

}  // namespace aimh_ble
