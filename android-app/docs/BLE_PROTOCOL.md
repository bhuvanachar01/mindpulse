# AIMH BLE protocol in the Mindpulse app

The **normative specification** lives with the firmware and is shared by both sides:

- `../../firmware/protocol/AIMH_BLE_PROTOCOL_v1.md`: UUIDs, packet layouts, flags, units and receiver rules.
- `../../firmware/protocol/golden_vectors_v1.json`: exact bytes every encoder and decoder must match.
- `../../firmware/tools/aimh_ble_protocol.py`: the executable reference codec, which generates the golden vectors.

If anything here disagrees with those files, they win.

## Where it lives in the app

| Layer | Code | Role |
|---|---|---|
| Protocol | `data/device/protocol/` | `AimhBleProtocol` constants, `AimhPacketDecoder` (rejects malformed values whole, with the spec's error codes) and `AimhPacketEncoder` (for the simulator and tests). Pure Kotlin |
| Transports | `data/device/ble/AndroidBleDeviceTransport` | BLE GATT client: scan filtered by service UUID, connect, MTU 185, read DEVICE_INFO, subscribe, CONTROL writes. One GATT operation at a time |
| | `data/device/sim/SimulatedDeviceTransport` | In-app device that speaks the protocol byte for byte |
| Repository | `data/device/DefaultDeviceLinkRepository` | Decoding, receiver rules (`StreamContinuityTracker`), quality flags, reconnection (`ReconnectPolicy`: 1, 2, 4, 8, 16, 16 s, then gives up) |
| Domain | `domain/model/DeviceLinkModels.kt`, `domain/repository/DeviceLinkRepository.kt` | Link state, raw sample batches, device info and status, stream statistics |
| UI | `presentation/deviceconnection/SensorLinkSection.kt` | Source choice, scan, connect and disconnect, stream commands, quality flags, counters, raw ECG trace |

The dashboard, live monitor, insights and history still use `MockMonitoringRepository` (demonstration data). The sensor link derives no heart rate, conductance or stress.

## Testing without hardware

Choose **Simulated device** on the Device Connection screen, then Scan, Connect, and "Start ECG + GSR".

The simulator streams synthetic data labelled SIMULATED:
- with the test signal on, the ADS1292R test-signal square wave (±41,943 counts);
- otherwise an artificial pulse train;
- a slow GSR sine.

`SimulatedDeviceTransport` also offers fault injection for tests: dropped packets, malformed values and link loss.

## Verification status (2026-10-26)

- **Recording, persistence and export:** see `RECORDING_AND_SESSIONS.md` and `ECG_EXPORT_FORMAT.md`.
- **JVM unit tests:** `./gradlew :app:testDebugUnitTest`. All 108 pass (45 link/protocol tests below, 32 recording tests and 31 persistence/export tests). The link/protocol tests cover: codec and golden vectors, malformed packets, sequence gaps, duplicates, segments, timestamps, reconnection, give-up, user disconnect, permissions, commands, and the simulator end to end.
- **Cross-implementation check:** `AimhCrossImplementationTest` decodes 600 reference-generated values (`src/test/resources/aimh_ble_v1_cross_check.tsv`, regenerate with `python tools/aimh_ble_protocol.py --write-cross-check <path>`) and matches the Python reference exactly.
- **Device side tested 2026-10-27 with a laptop, not a phone**. The BLE build runs on the board, and a Windows laptop acting as the central:
  - connected (MTU 185);
  - read DEVICE_INFO;
  - received STATUS, ECG and GSR;
  - drove every CONTROL opcode;
  - reconnected after a link loss.

  Every sample received matched the board's serial output, with no loss.
- **App tested on a phone 2026-10-27** (Android 15):
  - scan, connect (MTU 185) and DEVICE_INFO;
  - CONTROL commands;
  - a 60 s recording saved on the phone.

  The exported recording matched the board's serial output sample for sample, its counts equalled the device's STATUS counters, and invalid frames were flagged and kept out of sessions.
- **Not tested on the phone:** automatic reconnection after a real link loss, long recordings, and other phone models. All data so far is the internal test signal.

  A detail for that test: a client joins mid-stream, so its first `packet_seq` is not 0. Notifications sent before subscription are not delivered, and the tracker treats the first packet as a segment start.
