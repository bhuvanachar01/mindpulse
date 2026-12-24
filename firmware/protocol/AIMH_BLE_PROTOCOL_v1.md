# AIMH BLE protocol, version 1

This is the link between the AIMH ESP32-S3 acquisition firmware and the Mindpulse Android app. It is the **normative** description: the firmware (`aimh_esp32s3_acq/aimh_ble_protocol.h`, `ble_link.cpp`) and the app (`com.mindful.app.data.device.protocol`) both implement it.

`tools/aimh_ble_protocol.py` is the executable reference. It generates `golden_vectors_v1.json`, and every implementation must reproduce those bytes exactly.

**Verification status (2026-10-28):**

| Component | Status |
|---|---|
| Reference codec (`tools/test_aimh_ble_protocol.py`) | Tested |
| Android decoder and encoder (JVM unit tests) | Tested |
| Firmware encoder and BLE server | **Run on the board 2026-10-27**: 5/5 golden vectors pass; the laptop and an Android 15 phone each received the stream directly over BLE, sample-identical to the serial output, with the ADS1292R internal test signal. **Not yet tested with electrodes on a person.** |

## 1. Scope and principles

- **Raw data only.** The link carries raw ADC counts, sample indices, device timestamps, and status/quality flags. No heart rate, HRV, stress score or skin conductance is computed on or sent from the device.
- **Conversion factors** come from the DEVICE_INFO characteristic, so the app never hard-codes gains.
- **Mark, never repair.** A sample the firmware knows is bad is flagged as invalid and sent unchanged. A lost sample appears as a gap in the sample index. Receivers must not interpolate or substitute values.
- **Validation status is part of the data.** Flags state when ECG is the internal test signal, when electrode contact is not monitored, when respiration is unverified and when GSR is unvalidated. Receivers must show or carry these flags; they must not drop them.
- **Little-endian everywhere.** Signed values are two's complement.

## 2. Versioning

- Byte 0 of every characteristic value is `protocol_version` (= 1). A receiver must reject any other value (`UNSUPPORTED_VERSION`).
- Any change to a layout or meaning increments the version.
- Bits marked *reserved* are 0 in v1. Receivers ignore reserved **flag** bits, so v1 receivers keep working if later firmware assigns them.

## 3. Advertising and GATT

| Item | Value |
|---|---|
| Advertised name | `AIMH-` + last 2 bytes of the Wi-Fi MAC in hex, e.g. `AIMH-1A2B` (in the scan response) |
| Advertised service | the AIMH service UUID below |
| Required ATT MTU | **≥ 91** (largest default notification is 88 bytes). The app requests 185. Below 91 the firmware sends no data packets and sets `MTU_TOO_SMALL` in STATUS |
| Security (v1) | **None: no pairing, no encryption.** Acceptable for the bench prototype only. Anyone in range can connect, read data and send control opcodes. LE Secure Connections bonding is planned before any use beyond the bench |

UUIDs share the base `28aa____-a512-410a-b948-c2e51a5ed046` (random, generated 2026-10-26).

| Characteristic | UUID | Properties | Content |
|---|---|---|---|
| **Service** | `28aa0001-a512-410a-b948-c2e51a5ed046` | — | AIMH acquisition |
| DEVICE_INFO | `28aa0002-a512-410a-b948-c2e51a5ed046` | read | §6, 56 bytes |
| STATUS | `28aa0003-a512-410a-b948-c2e51a5ed046` | read, notify | §5, 44 bytes, about 1 Hz while connected |
| ECG_DATA | `28aa0004-a512-410a-b948-c2e51a5ed046` | notify | §4.2 |
| GSR_DATA | `28aa0005-a512-410a-b948-c2e51a5ed046` | notify | §4.3 |
| CONTROL | `28aa0006-a512-410a-b948-c2e51a5ed046` | write | §7, 1 byte |

Notify characteristics carry a Client Characteristic Configuration Descriptor (0x2902). The firmware builds data packets for a characteristic only while a client has enabled notifications on it.

## 4. Data packets (ECG_DATA and GSR_DATA)

### 4.1 Header, 28 bytes

| Offset | Type | Field | Meaning |
|---|---|---|---|
| 0 | u8 | `protocol_version` | 1 |
| 1 | u8 | `packet_type` | 0x01 ECG, 0x02 GSR |
| 2 | u16 | `flags` | §4.4 |
| 4 | u32 | `packet_seq` | 0 for the first packet after a stream starts; +1 for every packet the firmware builds, including any the BLE stack then fails to deliver |
| 8 | u32 | `first_sample_index` | ECG: the ADS1292R data-ready count of the first sample (1 = first frame after the stream started). GSR: the GSR sample sequence number of the first sample (0-based) |
| 12 | u64 | `first_sample_time_us` | Device clock (esp_timer, µs since boot). ECG: when the DRDY interrupt fired for the first sample. GSR: when its conversion was read |
| 20 | u32 | `last_sample_offset_us` | Time of the last sample minus the first. **0 if and only if `sample_count` = 1** |
| 24 | u8 | `sample_count` N | 1–16. The firmware default is 10 for both streams |
| 25 | u8 | `channel_mask` | ECG: bit0 = ECG (ADS1292R ch2), bit1 = ch1 respiration path; other bits must be 0. GSR: exactly one bit, bit k = ADS1115 input AINk |
| 26 | u16 | `invalid_mask` | Bit i set = sample i is known bad (ECG: its status word did not start with `1100`). Bits ≥ N must be 0 |
| 28 | … | samples | §4.2 / §4.3 |

**Within one packet, samples are consecutive.** Sample i has index `first_sample_index + i`. When the firmware detects a jump in the DRDY or GSR index, it ends the current packet early and starts a new one with `GAP_BEFORE` set.

### 4.2 ECG samples

For each sample, one **int24** (3 bytes) per channel present, in channel-bit order: bit0 (ECG) first, then bit1 (ch1). So each sample is 3 or 6 bytes.

- Total length must equal `28 + N × 3 × popcount(channel_mask)`.
- Sample i's time is `first_sample_time_us + i × last_sample_offset_us / (N − 1)`. ECG samples are evenly spaced by the ADS1292R's own oscillator, about 0.26% slower than nominal on the bench board, so the measured spacing is the reference, not the nominal 125 Hz.
- **Units:** input-referred voltage `µV = counts × ecg_vref_mv × 1000 / 8 388 607 / gain`, with the gain for that channel from DEVICE_INFO. This is a voltage at the electrodes, not a validated ECG amplitude.

### 4.3 GSR samples

Each sample is 4 bytes: **int16** raw ADS1115 counts, then **u16** time offset from the first sample in **10 µs** units.

- Total length must equal `28 + N × 4`.
- The first offset must be 0, offsets must not decrease, and the last offset × 10 must equal `last_sample_offset_us`. GSR conversions are not evenly spaced (about 9.2–10.1 ms on the bench), so each sample carries its own time.
- **Units:** `mV at the ADS1115 input = counts × gsr_fsr_mv / 32 768`. **This is not skin conductance.** The GSR module's transfer function is unknown, so no µS value may be derived (`GSR_UNVALIDATED`).

### 4.4 Data flags (u16)

| Bit | Name | Meaning |
|---|---|---|
| 0 | `TEST_SIGNAL` | ECG samples are the ADS1292R internal test signal (1 Hz square, about ±41 943 counts on ch2), **not electrodes** |
| 1 | `RESPIRATION_UNVERIFIED` | ch1 is present and is NOT a verified respiration signal |
| 2 | `LEAD_OFF_NOT_MONITORED` | Lead-off detection is disabled (LOFF_SENS = 0); a flat or noisy trace may mean no electrode contact |
| 3 | `GAP_BEFORE` | The firmware lost samples immediately before this packet. Receivers detect gaps from indices anyway; this bit confirms it |
| 4 | `GSR_UNVALIDATED` | GSR values are raw ADC readings of an unvalidated sensor |
| 5–15 | reserved | 0 |

## 5. STATUS, 44 bytes

| Offset | Type | Field |
|---|---|---|
| 0 | u8 | `protocol_version` = 1 |
| 1 | u8 | `packet_type` = 0x03 |
| 2 | u16 | `status_flags` (below) |
| 4 | u32 | `status_seq`: +1 per STATUS notification since boot |
| 8 | u64 | `device_time_us` |
| 16 | u32 | `ecg_frames`: frames read since the ECG stream started |
| 20 | u32 | `ecg_missed`: DRDY edges with no frame read |
| 24 | u32 | `ecg_bad_status`: frames whose status header was not `1100` |
| 28 | u32 | `gsr_samples` |
| 32 | u32 | `gsr_timeouts` |
| 36 | u32 | `ble_packets_dropped`: data notifications the BLE stack reported as not sent |
| 40 | u16 | `att_mtu`: negotiated MTU of the current connection |
| 42 | u16 | `control_rejected`: CONTROL writes rejected since boot |

STATUS flags:

| Bit | Name |
|---|---|
| 0 | `ADS1292R_READY` (ID 0x73 and all registers verified by readback) |
| 1 | `ECG_STREAMING` |
| 2 | `TEST_SIGNAL` |
| 3 | `ADS1115_READY` |
| 4 | `GSR_STREAMING` |
| 5 | `DRDY_TIMEOUT` (streaming, but no DRDY for over 1 s) |
| 6 | `LEAD_OFF_NOT_MONITORED` |
| 7 | `RESPIRATION_UNVERIFIED` |
| 8 | `GSR_UNVALIDATED` |
| 9 | `MTU_TOO_SMALL` (data packets withheld) |
| 10–15 | reserved |

## 6. DEVICE_INFO, 56 bytes

| Offset | Type | Field | Bench firmware value |
|---|---|---|---|
| 0 | u8 | `protocol_version` | 1 |
| 1 | u8 | `packet_type` | 0x04 |
| 2 | u16 | reserved | 0 |
| 4 | u16 | `ecg_rate_centihz` | 12500 (nominal 125.00 Hz, from CONFIG1) |
| 6 | u8 | `ecg_ch2_gain` | 12 (CH2SET 0x60) |
| 7 | u8 | `ecg_ch1_gain` | 4 (CH1SET 0x40) |
| 8 | u16 | `ecg_vref_mv` | 2420 |
| 10 | u16 | `gsr_fsr_mv` | 4096 (GAIN_ONE) |
| 12 | u16 | `gsr_rate_hz` | 128 (ADS1115 data rate; the delivered rate is about 105–107 Hz) |
| 14 | u8 | `gsr_ads1115_input` | 0 |
| 15 | u8 | `gsr_ads1115_address` | 0x48 |
| 16 | 6 × u8 | ADS1292R registers | CONFIG1, CONFIG2, CH1SET, CH2SET, RESP1, RESP2 as configured (`00 A0 40 60 F2 03`) |
| 22 | u8 | `ecg_samples_per_packet` | 10 |
| 23 | u8 | `gsr_samples_per_packet` | 10 |
| 24 | 32 bytes | `firmware_version` | Printable ASCII (0x20–0x7E) up to the first NUL, NUL-padded; anything else is `BAD_FIELD` |

The values are reported exactly as configured in `aimh_config.h`. This protocol does not change any sampling rate, register, ADC gain or GSR setting.

## 7. CONTROL (write, 1 byte)

| Opcode | Action | Same as serial command |
|---|---|---|
| 0x01 | Initialise ADS1292R (reset, ID check, vendor registers, readback) | `a` |
| 0x02 | Start ECG stream | `e` |
| 0x03 | Start GSR stream | `g` |
| 0x04 | Stop all streams | `x` |
| 0x05 | Internal test signal ON (only while not streaming) | `t` when off |
| 0x06 | Internal test signal OFF, vendor registers restored | `t` when on |

- Any other value, or a write that isn't exactly 1 byte, is ignored and counted in `control_rejected`.
- Opcodes run in the firmware's main loop, never in the BLE callback.
- Serial commands keep working alongside BLE.

## 8. Receiver rules

1. **Decode errors** reject the whole value and are counted, never partially used. Codes: `TOO_SHORT`, `UNSUPPORTED_VERSION`, `UNKNOWN_TYPE`, `BAD_SAMPLE_COUNT`, `BAD_CHANNEL_MASK`, `LENGTH_MISMATCH`, `BAD_INVALID_MASK`, `BAD_TIMESTAMP`, `BAD_FIELD`.
2. **Packet gaps.** If `packet_seq` jumps forward by k > 1, then k − 1 packets were lost. A repeat or backward step is a duplicate or reordered packet and is dropped.
3. **Sample gaps.** If `first_sample_index` ≠ the previous packet's last index + 1, the difference counts as lost samples. Lost samples are never filled in.
4. **New stream segment** in three cases. Gap counting restarts at each and is not carried across segments.
   - `packet_seq` = 0 (the stream restarted).
   - Sample indices go backwards while `packet_seq` advances.
   - A reconnect. A device reboot always drops the BLE link, so it falls under this case.
   
   Within one connection, notifications on a characteristic arrive in order. A backward `packet_seq` is therefore a duplicate, not a reboot.
5. **Wall-clock time.** The receiver anchors device time to its own clock at the first packet of a segment (`wall = anchor_wall + (t_dev − anchor_dev)`). Device time stays the authoritative sample time.
6. **Invalid samples** (`invalid_mask`) are excluded from any processing and from heart-rate or feature computation.
7. **Flags** from §4.4 and STATUS must reach the UI or the stored record.

## 9. Golden vectors

See `golden_vectors_v1.json` for fields and hex.

| Vector | Bytes | Hex |
|---|---|---|
| `ecg_two_channels_test_signal` | 40 | `0101070005000000b10400005283450200000000541f000002030200dc9e0044f9ff000000000000` |
| `ecg_int24_extremes` | 34 | `01010c00ffffffff01000000ffffffffffff0000401f000002010000000080ffff7f` |
| `gsr_two_samples` | 36 | `01021000030000001e0000003d614c00000000005424000002010000fdff00006801a203` |
| `status` | 44 | `0103db013c0000002806d803000000003c1d00000000000000000000bc1800000000000000000000b9000000` |
| `device_info` | 56 | `01040000d4300c04740900108000004800a04060f2030a0a61696d682d657370333273332d61637120302e322e302d626c65000000000000` |

## 10. Not in version 1

- Any derived physiology (heart rate, HRV, respiration rate, conductance, stress). That belongs in the app or the Python pipeline and carries its own validation status.
- Pairing and encryption.
- Lead-off detection. It would need a register change (LOFF_SENS, CONFIG2), which is a separate, documented decision.
- Changing sampling rates or gains over BLE.
