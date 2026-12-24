# Lossless recording and ECG session assembly

This is how the Mindpulse app keeps every received sensor sample, and how it cuts recordings into ECG sessions for offline analysis.

**Status (2026-10-28):**
- **Implemented:** recording, session assembly, local persistence, export, the foreground keep-alive and protocol-phase marks.
- **Tests:** JVM tests with simulated and scripted data cover all of it. Instrumented tests on an emulator cover the SQLite catalogue and the save path.
- **On hardware (2026-10-27, Android phone with the board):**
  - recording and export, with exact sample parity against serial;
  - recordings surviving the app being killed;
  - reconnection after a board reset.
- **Not yet on the phone:** the phase-mark buttons and the keep-alive notification.

## Where data could be lost before, and what changed

| Point | Before | Now |
|---|---|---|
| BLE callback → transport event buffer (1,024 events) | `tryEmit` failure **silently dropped** a notification | Counted in `droppedEventCount`, surfaced as `transportOverflowEvents` in StreamStats and the recording. A recording with any overflow is **not** called lossless |
| BLE `LinkLost` with a full buffer | Could be dropped, so reconnection never started | Falls back to a suspending emit, so it is always delivered |
| Repository → `ecgBatches` / `gsrBatches` (DROP_OLDEST) | The only consumer path, so a slow screen skipped batches | Now **display only**. Recording uses a separate synchronous path (below) |
| Nothing stored samples | — | `SensorRecorder` stores every accepted sample |
| UI refresh | Every batch | `throttleLatest(100 ms)` on the screen state only; the recorder is never throttled |

## Recording path (`data/recording/SensorRecorder`)

- **Order and loss.** The repository calls the recorder synchronously, in packet order, under the same lock as gap tracking. There is no queue between decoding and storage.
- **Storage.** Primitive growable arrays: sample index, raw counts, ch1 (respiration path, unverified), device time, validity, and per-sample quality flags.
- **Bounded.** The limits are 30 min of ECG at the nominal 125 Hz, 30 min of GSR, 2 h of STATUS reports and 200 segments. At a limit the recording stops (`STOPPED_CAPACITY`), nothing is overwritten, and every later sample is counted in `samplesDiscardedAtCapacity` until the user stops it.
- **Boundaries, never merged:**
  - **segment** = one link session (connect until link loss, user disconnect, source change, stop or capacity);
  - **run** = one protocol stream segment inside it (seq 0, index restart, reconnect).
- **Inside a run:**
  - a packet or sample gap is stored as a `StreamGap`;
  - invalid samples (bad status header) are stored and marked;
  - nothing is filled in.
- **Provenance kept per segment:** source (SIMULATED or BLE_DEVICE), device id and name, DEVICE_INFO (firmware, nominal rate, gains, register snapshot), and every STATUS report (the firmware's own missed and bad-frame counters).
- **Integrity reported honestly:**
  - `appLossless`: every successfully received sample was stored, with no malformed values, no transport overflow and no capacity discards. When saving is on, the saved copy must also be complete: not interrupted, not damaged, no failed write.
  - `streamComplete`: additionally no packet or sample gaps and no link loss.
  - Duplicates are counted but don't affect either claim, because nothing unique was lost.

## Persistence (`data/recording/store/`)

**Design.**
- **Journal.** Every change to a recording is appended to that recording's **journal** as it happens: `<id>.aimhrec` in private app storage, format `aimh.recording-journal.v1` (see `RecordingJournalFormat.kt`).
- **Catalogue.** Which recordings exist, and their state, live in a **catalogue** in the platform's SQLite (`SqliteRecordingCatalog`, one transaction per change).
- **No new library.** Room is not in the offline build cache, and the platform database needs none.
- **One event path.** The recorder applies each event to its in-memory model and to the journal with the same arguments (`RecordingEvents`). Replaying a journal therefore rebuilds the same recording, which the tests check field by field, sample by sample.
- **Thread.** Starting and stopping run off the main thread.

**Journal records.**
- **Framing:** each record is `type | length | payload | CRC-32`.
- **Write path:** each record is one `write()`, so a killed app leaves at most one partial record. The file is synced every 64 records and at the end.
- **Kept:** sample indices, raw counts, ch1, per-sample device times, validity and quality flags, gaps, DEVICE_INFO, every STATUS report, segment and run boundaries with end reasons, counters, and the recording status.
- **Counter increments** are written just before the next record. So the post-capacity discards of a long-forgotten recording cannot grow the file.

**Bounded storage.**
- **Per recording:** at most `JournalFormat.maxJournalBytes(capacity)`, about 49 MB in the worst case of one sample per packet; a real 30-minute ECG + GSR recording is about 8.5 MB.
- **Free space:** a recording is saved only if the device has that much free space plus 64 MiB.
- **Total:** all journals together stay under 1 GiB.
- **When a limit is hit:** the recording still runs in memory, but it is marked **not saved** (`PersistenceStatus.FAILED`, `storageWriteFailed`). Older recordings are never deleted automatically.

**States** (`StoredRecordingState`):

| State | Meaning | Integrity |
|---|---|---|
| OPEN | Being recorded | |
| FINALIZED | Stopped by the app; END present; size and SHA-256 stored | As recorded |
| RECOVERED | The app was killed or crashed first. The next start replays the journal up to the last intact record | `interrupted`, plus `journalDamaged` if a partial record was dropped. Never lossless |
| WRITE_FAILED | A write failed while recording; the saved copy ends there | `storageWriteFailed`. Never lossless |
| DAMAGED | Journal missing, unreadable, or changed since it was catalogued (found on load) | `journalDamaged`. Never lossless |

**Recovery** (`RecordingArchiveRepository.refresh`, run when the device screen opens):
- catalogues interrupted recordings and seals write-failed ones;
- treats a journal that ends in END but was never catalogued (crash during the catalogue update) as FINALIZED;
- adopts journals that have no catalogue entry, instead of ignoring them.

**Load** re-verifies the journal against the stored checksum and size.

**Export.** See `ECG_EXPORT_FORMAT.md`. It is written atomically and read back by the app's own reader before it is reported as verified.

## Protocol-phase marks (labels for data collection)

While recording, the device screen offers **Baseline**, **Stress task**, **Recovery** and **End phase**, plus an optional task name. Each mark:
- **Needs ECG:** it is refused until ECG is arriving in the open segment, so it always has a device-time anchor (the newest sample received).
- **Is saved** in the journal (format version 2, record `PHASE_MARK`; version 1 journals still read) and exported in `aimh.ecg-session-export.v2` (see `ECG_EXPORT_FORMAT.md`).
- **Ends at a link loss:** the phase ends, and the operator marks again after reconnecting. Phases never cross segments.
- **Is bounded:** at most 200 marks per recording; task names up to 64 characters.

Marks are labels from the protocol, never derived from the signal. They change nothing about inference eligibility.

## Automatic session

**Start automatic session** on the device screen runs the whole protocol with one tap. `AutoProtocolController`:
1. starts recording, if it is not already running;
2. marks Baseline, Stress task and Recovery for 2 min 10 s each (6.5 minutes in total), with a countdown on screen;
3. stops and saves: CSV files, plus cloud upload if it is set up.

**Phase length.** Three model windows (60 s every 30 s) need 120 s of data, and a phase holds slightly less than its wall time. The extra 10 s makes sure all three fit.

**What happens when something goes wrong:**
- **No ECG yet:** a phase's timer starts only when its mark is accepted, which needs ECG arriving.
- **Link drop:** the phase is marked again once ECG returns, and still ends at its original time.
- **Recording stopped by hand, or storage limit reached:** the session ends there.
- **Cancel automatic session:** the timers stop, and the recording continues until **Stop and save**.

The session runs in the application scope, so it continues on other screens. The manual phase buttons are disabled while it runs.

## Keeping a recording alive in the background

**Keep the app open while recording.** Some phones drop Bluetooth packets after the screen has been off for a few minutes. The app therefore keeps the screen on while it is visible and a recording is running (`MainActivity`).


While a recording is open (recording or saving), `RecordingKeepAlive` starts `RecordingForegroundService`:
- a `connectedDevice` foreground service with a notification;
- a partial wake lock, capped at 4 hours.

Both stop when the recording is closed. On Android 14+ the service needs BLUETOOTH_CONNECT. If it cannot start, the screen says the recording is unprotected rather than failing silently.

## Session assembly (`data/recording/EcgSessionAssembler`)

A session is a maximal stretch of one run in which every sample:
1. follows the previous one in sample index;
2. is valid;
3. has a device-time step above 0 and at most 2× the nominal period (registered `qc.gap.tolerance_factor`);
4. has the same TEST_SIGNAL state as its neighbours.

Anything else ends the session, with the reason recorded. Sample times are **device** times (seconds since device boot), never the phone's arrival time. The output fields match the Python `EcgSession`: samples, `sampling_rate_hz` (nominal), `sample_times_s`, and source.

**Eligibility** mirrors the Python input contract and can only be stricter. Today **no session is eligible**, as required:
- simulated: never;
- AIMH device: device ECG path not validated;
- 125 Hz: unsupported (validated rate is 256 Hz only; nothing is resampled);
- internal test signal: not electrodes;
- unknown rate: refused.

Shorter than one 60 s window is flagged. The Python side re-validates everything.

## Limitations of protocol v1 for session assembly (documented, not guessed around)

1. **No per-sample ECG timestamps.** Each packet carries its first sample's time and the span to its last. The times in between are spread evenly, as the protocol defines (spec §4.2). That rests on the ADS1292R's DRDY regularity: ±25 µs jitter on the bench.
2. **Device clock only.** Times are µs since device boot; there is no absolute time. Wall-clock anchoring is approximate (it includes BLE latency).
3. **No participant or session identity on the link.** The device sends only its BLE address. Who wore it must come from the app, where an optional participant code can be set in the study profile.
4. **Loss during a link outage cannot be counted across the reconnect.** The receiver starts a new segment. The firmware's STATUS counters, kept with each segment, allow later reconciliation.
5. **No electrode-contact signal.** LOFF_SENS = 0, so a flat or noisy stretch from a loose electrode is indistinguishable from data.
6. **DEVICE_INFO reports configured registers, not live ones.** The test signal temporarily changes CHnSET; that is covered by the per-packet TEST_SIGNAL flag.

## Tests

**JVM** (`./gradlew --offline :app:testDebugUnitTest`):
- **Persistence and export** (36): `RecordingJournalTest` (8), `RecordingStoreTest` (14), `EcgSessionExportTest` (11), `StrictJsonTest` (3). The export tests cover the v3 GSR series too: every stored GSR sample read back, the split at a GSR gap, no voltage without DEVICE_INFO, 21 GSR rule violations, and v2 and v1 files still read.
- **Live screen** (17): `LiveSignalBuffersTest` (11) and `LiveMonitorViewModelTest` (6).
- **Automatic session** (5): `AutoProtocolControllerTest`.
- **Phase marks and keep-alive** (11): `PhaseMarkerTest` (5) and `RecordingKeepAliveTest` (6). Phase marks are also covered in the journal, store and export suites:
  - v2 golden file;
  - v1 journals and exports still read;
  - every mark and phase rule.
- **What they cover:**
  - replay identical to the live recording;
  - truncation at every byte;
  - corrupted bytes, unknown records and data after END;
  - the size bound in the worst case;
  - persistence across store re-creation;
  - interrupted recordings with and without a torn tail;
  - capacity overflow, write failure, no space, a crash between END and the catalogue update;
  - a changed journal detected on load;
  - orphan adoption and delete, and export of a recording not yet recovered;
  - a full 30-minute recording through journal and export;
  - export/import parity;
  - the golden file byte for byte;
  - 23 contract-rule violations, corrupted, truncated and edited exports, duplicate keys and NaN.

**Instrumented** (`./gradlew --offline :app:connectedDebugAndroidTest`, emulator): `SqliteRecordingCatalogTest` (4) and `RecordingStoreOnDeviceTest` (2), which exercise the real SQLite catalogue and the save, restart, recovery and export path on Android.

**Recording tests:** `SensorRecorderTest` (13), `EcgSessionAssemblerTest` (11), `RecordingIntegrationTest` (6) and `ThrottleLatestTest` (2), alongside the earlier 45. They cover:
- high-volume streams (200,000 samples in order);
- a slow display consumer with a complete recording;
- sequence gaps and duplicates;
- capacity overflow with exact discard counts;
- malformed values and transport overflow;
- disconnect and reconnect, and segment and run boundaries;
- device-time versus arrival-time handling;
- invalid-sample and timestamp splitting;
- test-signal splitting;
- refusal of simulated, 125 Hz and unknown-rate data, and of 256 Hz device data.
