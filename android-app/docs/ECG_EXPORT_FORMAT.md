# Session export: `aimh.ecg-session-export.v3`

**Versions:**
- **v3 (2026-10-28)** adds every stored GSR sample as raw series (§ GSR series). Everything else is v2 unchanged.
- **v2 (2026-10-28)** added operator-marked protocol phases (§ Protocol phases).
- The app writes v3. Both readers still accept v2 and v1 files; a file carrying keys of a later version is refused.

This is the file the Mindpulse app writes when you tap **Export ECG** on a saved recording, and the contract the Python side reads it under.

| Side | Code |
|---|---|
| Writer (app) | `data/recording/export/EcgSessionExporter.kt` |
| Reader (app, checks its own output) | `data/recording/export/EcgExportReader.kt` |
| Golden files | `aimh_ecg_export_v3_golden.json` (current), `aimh_ecg_export_v2_golden.json` and `aimh_ecg_export_v1_golden.json` (backward compatibility), in `app/src/test/resources/` |

Both readers apply every rule below. Any violation rejects the **whole file**; nothing is repaired, defaulted or guessed.

**What a valid file proves:**
- the samples are exactly the ones the app stored;
- nothing was filled into gaps;
- the recording's integrity is reported as found.

It says **nothing** about physiological validity. Passing these checks does not make a session an inference input (see "Inference" below).

## Files

- `<recording id>.aimh-ecg.json`: the export, UTF-8 JSON without a byte-order mark.
- `<recording id>.aimh-ecg.json.sha256`: one line, `<64 lowercase hex>  <file name>`, the SHA-256 of the export's bytes. Readers require it unless told otherwise.

Both files are written to a temporary name, synced and renamed, so a reader never sees half a file. The app then reads its own export back with `EcgExportReader` and compares it with the sessions it came from. The UI reports "read back and verified" only after that succeeds.

**Location on the phone:** `Android/data/com.mindful.app/files/exports/`, readable without extra permissions:

```bash
adb pull /sdcard/Android/data/com.mindful.app/files/exports/ .
```

## JSON rules

The file is one JSON object. Readers refuse:
- invalid UTF-8 or a byte-order mark;
- duplicate keys anywhere;
- anything after the value;
- `NaN` or `Infinity`, numbers that overflow, integers outside 64 bits;
- lone surrogates in strings;
- nesting deeper than 64.

**Keys and types:**
- Every object has **exactly** the keys listed below: a missing key or an unknown key is an error.
- An integer field must be a JSON integer, not `1.0` and not `true`.
- A rate field may be an integer or a decimal.
- `null` is allowed only where shown.

## Structure

```text
{
  "schema": "aimh.ecg-session-export.v3",   (or v2 / v1)
  "exported_at_wall_ms": int >= 0,               phone clock, epoch ms
  "exporter": {"app_id": str, "app_version": str},
  "recording": {
    "recording_id": str (non-empty),
    "storage_state": "FINALIZED" | "RECOVERED" | "WRITE_FAILED" | "DAMAGED",
    "recording_status": "STOPPED" | "STOPPED_CAPACITY" | "RECORDING",
    "started_at_wall_ms": int >= 0,
    "ended_at_wall_ms": int >= 0 | null,          null when the app stopped before closing it
    "integrity": { ...counters and verdicts, below... },
    "segments": [ segment, ... ]                  index order, segment_index = position
  },
  "participant_id": str | null,
  "participant_id_status": "NOT_COLLECTED" (participant_id null) | "COLLECTED" (participant_id set),
  "sessions": [ session, ... ],
  "excluded_sessions": [ excluded, ... ],
  "gsr_series": [ gsr_series, ... ]               v3 only (§ GSR series)
}
```

**`integrity`**
- **Counters** (int ≥ 0): `ecg_samples`, `gsr_samples`, `ecg_invalid_samples`, `lost_packets`, `lost_samples`, `duplicate_packets`, `malformed_values`, `transport_overflow_events`, `samples_discarded_at_capacity`, `link_losses`, `segments`.
- **Persistence flags** (bool):
  - `interrupted`: the app stopped before closing the recording;
  - `journal_damaged`: the saved journal was truncated or failed a checksum;
  - `storage_write_failed`: saving stopped after a write error.
- **Verdicts:** `app_lossless`, `stream_complete` and `issues`. These must equal their recomputation from the counters and flags:
  - **`app_lossless`** requires all of these to be zero or false: malformed values, transport overflow, capacity discards, `interrupted`, `journal_damaged` and `storage_write_failed`;
  - **`stream_complete`** requires `app_lossless`, and also no lost packets, no lost samples and no link losses;
  - **`issues`** lists, in this order, every issue that applies: `STREAM_GAPS`, `LINK_LOST`, `MALFORMED_VALUES`, `TRANSPORT_OVERFLOW`, `CAPACITY_DISCARD`, `INTERRUPTED`, `JOURNAL_DAMAGED`, `STORAGE_WRITE_FAILED`.

  So a file cannot claim to be lossless while its counters show loss.
- **State consistency:**
  - `RECOVERED` ⇒ `interrupted`;
  - `WRITE_FAILED` ⇒ `storage_write_failed`;
  - `DAMAGED` ⇒ `journal_damaged`;
  - `FINALIZED` ⇒ none of the three, a status other than `RECORDING`, and an `ended_at_wall_ms`.
- **Segment count:** `segments` must equal the number of listed segments.

**`segment`** (one link session)
- **Identity:** `segment_index` (= position), `source` (`"aimh-device"` or `"simulated"`), `device_id`, `device_name`.
- **Times:** `started_at_wall_ms`, `ended_at_wall_ms` (int | null).
- **How it ended:** `end_reason`, one of `LINK_LOST`, `USER_DISCONNECTED`, `SOURCE_CHANGED`, `RECORDING_STOPPED`, `CAPACITY_REACHED`, `INTERRUPTED`, or null; and `end_detail` (str | null).
- **`device_info`**: DEVICE_INFO as received, or null if it never arrived.
  - Fields: `firmware_version`, `ecg_nominal_rate_hz` (> 0), `ecg_ch2_gain`, `ecg_ch1_gain`, `ecg_vref_mv`, `gsr_full_scale_mv`, `gsr_nominal_rate_hz` (ints ≥ 1).
  - `ads1292r_registers`: the configured values, ints 0–255.
- **`status_reports`**: every STATUS the firmware sent.
  - Ten booleans: `ads1292r_ready`, `ecg_streaming`, `test_signal_on`, `ads1115_ready`, `gsr_streaming`, `drdy_timeout`, `lead_off_not_monitored`, `respiration_unverified`, `gsr_unvalidated`, `mtu_too_small`.
  - Nine ints ≥ 0: `ecg_frames`, `ecg_missed`, `ecg_bad_status`, `gsr_samples`, `gsr_timeouts`, `ble_packets_dropped`, `att_mtu`, `control_rejected`, `device_time_us`.
- **`ecg_runs` / `gsr_runs`**: one per protocol stream segment.
  - `run_index` (= position), `stream_segment`, `samples`, `invalid_samples` (ECG only, ≤ samples).
  - `first_sample_index` and `last_sample_index`: null exactly when the run is empty.
  - `quality_flags`.
  - `gaps`: `[{after_sample_index, lost_samples, lost_packets}]`, recorded and never filled.

v1 and v2 export only these GSR run summaries. v3 also exports the samples, in `gsr_series` (§ GSR series). GSR is not validated.

**`session`** (one gap-free stretch of ECG; the unit Python imports)

| Key | Rule |
|---|---|
| `session_id` | Non-empty and unique in the file: `<recording>/seg<i>/run<r>/s<k>` |
| `segment_index`, `run_index` | Must point to a listed segment and ECG run |
| `source`, `device_id` | Must equal the segment's |
| `nominal_sampling_rate_hz` | Finite and > 0; must equal the segment's `device_info.ecg_nominal_rate_hz` |
| `measured_sampling_rate_hz` | `(n − 1) · 10⁶ / (t_last − t_first)`, within 10⁻⁹ relative; null exactly when `n_samples` = 1 |
| `n_samples` | ≥ 1; equals the length of both arrays |
| `first_sample_index` | Device sample index of the first sample. The session is contiguous: sample *i* has index `first_sample_index + i`, inside its run's range |
| `units` | Exactly `{"ecg": "adc_counts", "device_time": "us_since_device_boot"}` |
| `timing` | Exactly `"PACKET_FIRST_SAMPLE_EXACT_INTRA_PACKET_EVENLY_SPACED"` |
| `ecg_conversion` | `{vref_mv, gain, full_scale_counts}`; equal to the segment's DEVICE_INFO and 8,388,607. Input-referred µV = counts × vref_mv × 1000 / 8,388,607 / gain. This is the datasheet transfer function, not a calibration |
| `quality_flags` | Known names, each once. `SIMULATED` is present exactly when `source` is `"simulated"` |
| `start_reason`, `end_reason` | Why the session starts and ends: gap, invalid sample, timestamp break, test-signal change, run boundary |
| `inference_eligibility` | `{eligible, reasons, shorter_than_one_window}`. `eligible` is true exactly when `reasons` is empty. `shorter_than_one_window` must equal `n_samples < 60 × rate`. `eligible: true` is allowed only for a validated source (none yet) at a supported rate (256 Hz) without `SIMULATED` or `TEST_SIGNAL`, so **today any `true` rejects the file** |
| `data_sha256` | SHA-256 of `device_time_us` as int64 little-endian, followed by `ecg_counts` as int32 little-endian |
| `device_time_us` | Integers ≥ 0, strictly increasing; each step ≤ 2 × the nominal period (`qc.gap.tolerance_factor`). A larger step would be a gap, and sessions never contain one |
| `ecg_counts` | Integers in [−8,388,608, 8,388,607]: ADS1292R channel 2, raw |

**`excluded`**
- **What it is:** a session the format cannot describe, listed instead of dropped. Today the only case is a segment whose DEVICE_INFO never arrived, so its rate is unknown. The reader requires that segment's `device_info` to be null.
- **Keys:** `session_id`, `segment_index`, `run_index`, `n_samples` (≥ 1), `reason`.

## Protocol phases (v2)

**Purpose.** These are the labels a data-collection recording carries: what the protocol was doing, marked by the operator on the phone. Nothing is derived from the signal.

**Recording block: `phase_markers`.** One object per mark, in the order made:

| Key | Rule |
|---|---|
| `index` | Equal to its position (0, 1, …) |
| `phase` | `"BASELINE"`, `"STRESS_TASK"`, `"RECOVERY"`, or `null` = end of the current phase |
| `task_label` | String of 1–64 characters (for example `"Stroop"`), or `null`. Only on a phase start, never on an end |
| `wall_ms` | Phone time of the press (orientation only) |
| `segment_index` | A listed segment |
| `device_time_us`, `sample_index` | The anchor: the newest ECG sample received when the mark was made. Within a segment, anchors never go back in time |

**Interval rule** (the same in both readers):
- **A phase start** opens an interval covering samples with `anchor < t`.
- **It closes** at the next mark in the same segment (start or end), *including* that mark's anchor sample: `t <= next anchor`.
- **If no mark follows** in the segment, it runs to the segment's end.
- **Phases never cross segments.** After a link loss the operator marks again.
- **Two marks on the same sample** give an empty interval, which is left out.

**Session: `protocol_phases`.** The intervals of the session's segment that contain at least one of its samples. Each is `{phase, task_label, after_device_time_us, until_device_time_us}`, where `until` is `null` when open-ended. Readers re-derive these lists from `phase_markers` and require an exact match.

**Precision.** One packet (about 80 ms) plus Bluetooth latency. That is negligible next to 60 s windows.

**Labelling windows (Python).**
- `aimh_export.label_windows(session)` gives the pipeline's 60 s windows with the phase that covers *every* sample of each.
- A window crossing a boundary, or outside any phase, gets `None`.
- Mapping phases to training classes (for example STRESS_TASK → STRESS, RECOVERY and BASELINE → RECOVERY) is a protocol decision, not made by the format.
- Phases never make a session eligible for inference.

## GSR series (v3)

**Top-level `gsr_series`**, after `excluded_sessions`: every stored GSR sample, cut into **gap-free series**. Each GSR run is split wherever the device's GSR sample index jumps, so within a series sample *k* has index `first_sample_index + k`. Nothing is filled in, resampled or dropped.

| Key | Rule |
|---|---|
| `gsr_series_id` | `<recording id>/seg<segment>/gsr<run>/s<k>`, unique across the file |
| `segment_index`, `run_index` | A listed segment and one of its `gsr_runs` |
| `source`, `device_id` | Equal to the segment's |
| `nominal_sampling_rate_hz` | The segment's DEVICE_INFO `gsr_nominal_rate_hz` (int), or `null` when the segment has no DEVICE_INFO |
| `measured_sampling_rate_hz` | `(n − 1) × 10⁶ / (last time − first time)`, or `null` for one sample or a zero time span. Readers recompute it (relative tolerance 10⁻⁹) |
| `n_samples` (≥ 1), `first_sample_index` | Inside the run's first and last sample index |
| `units` | `{"gsr": "ads1115_counts", "device_time": "us_since_device_boot"}` |
| `timing` | `"PER_SAMPLE_EXACT"`: every GSR sample carries its own device time (protocol v1 §4.3) |
| `gsr_conversion` | `{"full_scale_mv": <DEVICE_INFO gsr_full_scale_mv>, "full_scale_counts": 32768, "quantity": "VOLTAGE_AT_ADC_INPUT_NOT_SKIN_CONDUCTANCE"}`, or `null` without DEVICE_INFO |
| `quality_flags` | As for sessions. `SIMULATED` is present exactly when the source is `"simulated"` |
| `protocol_phases` | The phase intervals of the segment that overlap the series' time span, by the same rule as sessions. GSR and ECG share the device clock |
| `data_sha256` | SHA-256 of the times (int64 LE) then the counts (int32 LE), as for sessions |
| `device_time_us` | int ≥ 0, never going back |
| `gsr_counts` | int16 raw ADS1115 counts, in [−32768, 32767] |

**Coverage rules** (checked by both readers):
- the series of a run hold exactly its `samples`, in order, starting at its `first_sample_index` and ending at its `last_sample_index`;
- consecutive series break exactly at the run's listed `gaps` that lost samples: the previous series ends at `after_sample_index`, the next starts `lost_samples` later;
- all series together hold `integrity.gsr_samples`.

**Units.** `counts × full_scale_mv / 32768` is the voltage at the ADS1115 input. **It is not skin conductance:** the GSR Sensor V2.0's transfer function is unknown, so no µS value is defined. Python: `ExportedGsrSeries.millivolts()` (None without DEVICE_INFO), `sample_index`, and `phase_of_samples(series, start, end)`. GSR never enters inference.

## Timing

- **Clock:** sample times are the **device** clock in microseconds since device boot, never the phone's arrival time.
- **Exact or spread:** each packet's first sample time is exact. The others are spread evenly over the packet's span, as protocol v1 §4.2 defines, because the protocol carries no per-sample ECG time.
- **No absolute time:** the wall-clock fields are phone times, for orientation only.

## Inference

Python:
- `load_export(path)` returns the validated sessions.
- `to_pipeline_session(export, session)` builds an `ecg_pipeline.EcgSession` with:
  - the real `source`;
  - the declared rate;
  - `sample_times_s = device_time_us / 10⁶`;
  - every sample marked valid (invalid samples end a session, so none are inside one);
  - the ADC rails, for the saturation screen.
- `inference_session(...)` runs the pipeline's own `validate_input` and raises with its reasons.

Today every exported session is refused there, by the pipeline's rules, not by this format:
- simulated data is never processed;
- the AIMH device ECG path is not validated;
- 125 Hz is not supported (validated: 256 Hz), and nothing is resampled.

The tests check that even a consistent 256 Hz device file is refused.

## Changing the format

Any change to keys, types or rules is a new schema version (`...v4` next). Readers refuse versions they do not know.
- **Regenerating:** regenerate the golden file with `./gradlew :app:testDebugUnitTest`. When it differs, the test writes the new output to `app/build/golden/`.
- **Copying:** copy it to both locations listed at the top.
- **Updating:** update this document and both readers together.
