package com.mindful.app.data.recording

import com.mindful.app.core.time.WallClock
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.EcgSampleBatch
import com.mindful.app.domain.model.GsrSampleBatch
import com.mindful.app.domain.model.SensorDevice
import com.mindful.app.domain.model.SensorDeviceInfo
import com.mindful.app.domain.model.SensorSourceKind

/** Builders for recorder and assembler tests. Values are arbitrary test data, not physiology. */
object RecordingFixtures {
    val BLE = SensorDevice("AA:BB:CC:DD:EE:FF", "AIMH-0C6C", SensorSourceKind.BLE_DEVICE)
    val SIM = SensorDevice("simulated", "AIMH simulated device", SensorSourceKind.SIMULATED)

    fun info(rateHz: Double = 125.0) = SensorDeviceInfo(
        "test-fw", rateHz, 12, 4, 2_420, 4_096, 128, listOf(0x00, 0xA0, 0x40, 0x60, 0xF2, 0x03)
    )

    /** Device period of the bench ADS1292R: about 8.021 ms (0.26 % slower than 125 Hz). */
    const val ECG_PERIOD_US = 8_021L

    fun ecg(
        firstIndex: Long,
        n: Int = 10,
        source: SensorSourceKind = SensorSourceKind.BLE_DEVICE,
        segment: Int = 1,
        periodUs: Long = ECG_PERIOD_US,
        firstTimeUs: Long = 1_000_000L + (firstIndex - 1) * periodUs,
        invalidMask: Int = 0,
        flags: Set<DataQualityFlag> = setOf(DataQualityFlag.LEAD_OFF_NOT_MONITORED, DataQualityFlag.RESPIRATION_UNVERIFIED),
        arrivalWallMillis: Long = 0L
    ) = EcgSampleBatch(
        source = source,
        segment = segment,
        firstSampleIndex = firstIndex,
        ecgCounts = List(n) { (firstIndex + it).toInt() * 3 },
        ch1Counts = List(n) { -(firstIndex + it).toInt() },
        invalidMask = invalidMask,
        firstSampleDeviceTimeUs = firstTimeUs,
        lastSampleOffsetUs = if (n > 1) (n - 1) * periodUs else 0L,
        firstSampleWallClockMillis = arrivalWallMillis,
        qualityFlags = flags + if (source == SensorSourceKind.SIMULATED) setOf(DataQualityFlag.SIMULATED) else emptySet()
    )

    fun gsr(firstIndex: Long, n: Int = 10, segment: Int = 1, firstTimeUs: Long = 1_000_000L + firstIndex * 9_400) =
        GsrSampleBatch(
            source = SensorSourceKind.BLE_DEVICE,
            segment = segment,
            firstSampleIndex = firstIndex,
            rawCounts = List(n) { 900 + it },
            offsetsUs = List(n) { it * 9_410L },
            firstSampleDeviceTimeUs = firstTimeUs,
            firstSampleWallClockMillis = 0L,
            qualityFlags = setOf(DataQualityFlag.GSR_UNVALIDATED)
        )

    /** A recorder that is recording, linked to [device] with [info]. */
    fun recording(
        device: SensorDevice = BLE,
        info: SensorDeviceInfo? = info(),
        capacity: RecorderCapacity = RecorderCapacity()
    ): SensorRecorder {
        var now = 1_700_000_000_000L
        return SensorRecorder(capacity, WallClock { now++ }).apply {
            start()
            onLinkStarting(device, device.source)
            info?.let(::onDeviceInfo)
        }
    }
}
