package com.mindful.app.domain.model

/** Where the values on the monitoring screens came from. */
enum class MonitoringDataOrigin {
    /** The AIMH board over Bluetooth. */
    DEVICE,

    /** The in-app simulator: synthetic signals, not a person. */
    SIMULATOR,

    /** Nothing has been received yet. */
    NO_DATA
}

/**
 * Display bands of the model's output on a 1-10 level: 1-3 Relaxed, 4-5 All good, 6-8 Elevated,
 * 9-10 Out of range. Levels 1-5 are below the model's decision threshold (0.5) and 6-10 at or
 * above it. The band edges are a display choice, not validated cut-offs.
 */
enum class StressCategory {
    RELAXED,
    NORMAL,
    STRESS,
    HIGHLY_STRESSED;

    companion object {
        /** A 0-100 score (probability x 100) as a level from 1 to 10: 0-10 is 1, 51-60 is 6, 91-100 is 10. */
        fun levelOfScore(score: Int): Int = ((score.coerceIn(0, 100) + 9) / 10).coerceIn(1, 10)

        fun ofLevel(level: Int): StressCategory = when (level) {
            in 1..3 -> RELAXED
            in 4..5 -> NORMAL
            in 6..8 -> STRESS
            else -> HIGHLY_STRESSED
        }

        /** The band of a model probability; [threshold] is kept for callers and is 0.5 for the shipped model. */
        @Suppress("UNUSED_PARAMETER")
        fun of(probability: Double, threshold: Double): StressCategory =
            ofLevel(levelOfScore(Math.round(probability * 100).toInt()))
    }
}

enum class DeviceConnectionState {
    CONNECTED,
    CONNECTING,
    NOT_CONNECTED
}

/**
 * The latest measured values. A null value was not measured: the hardware has no
 * sensor for it (SpO2), its channel is not validated (respiration), or there is no
 * valid signal yet. Nothing is filled in.
 */
data class BiometricSnapshot(
    val heartRateBpm: Int?,
    val spo2Percentage: Int?,
    val respirationRatePerMinute: Int?,
    /** GSR Sensor V2.0 output voltage from the ADS1115: uncalibrated, not skin conductance in microsiemens. */
    val gsrMillivolts: Double?,
    val capturedAtEpochMillis: Long?,
    val dataOrigin: MonitoringDataOrigin
)

data class EcgWaveform(
    val samples: List<Float>,
    val sampleRateHz: Int,
    val capturedAtEpochMillis: Long?,
    val dataOrigin: MonitoringDataOrigin
)

/** The on-phone model's latest output, with the caveat that must be shown beside it. */
data class StressAssessment(
    val score: Int,
    val category: StressCategory,
    val displayLabel: String,
    val dataOrigin: MonitoringDataOrigin,
    val windowEndEpochMillis: Long,
    val modelNote: String
)

data class DeviceConnectionStatus(
    val deviceName: String,
    val state: DeviceConnectionState,
    val lastUpdatedEpochMillis: Long,
    val sourceLabel: String,
    val dataOrigin: MonitoringDataOrigin
)

/** One recording day: the model's mean score over every scored window of that day. */
data class MonitoringHistoryItem(
    val id: String,
    val dateLabel: String,
    val averageStressScore: Int,
    val stressCategory: StressCategory,
    val averageHeartRateBpm: Int?,
    val dataOrigin: MonitoringDataOrigin,
    val dayStartEpochMillis: Long,
    val recordings: Int,
    val windowsScored: Int
)

/** General wellbeing guidance. Not derived from the user's data. */
data class WellnessRecommendation(
    val id: String,
    val title: String,
    val description: String,
    val dataOrigin: MonitoringDataOrigin
)

data class PersistentStressAlert(
    val isActive: Boolean,
    val consecutiveHighStressDays: Int,
    val title: String,
    val message: String,
    val dataOrigin: MonitoringDataOrigin
)

data class CurrentMonitoringSnapshot(
    val biometricSnapshot: BiometricSnapshot,
    val ecgWaveform: EcgWaveform,
    /** Null when there is no current model output; [stressStatus] says why. */
    val stressAssessment: StressAssessment?,
    val stressStatus: String,
    val deviceConnectionStatus: DeviceConnectionStatus,
    val wellnessRecommendations: List<WellnessRecommendation>,
    val persistentStressAlert: PersistentStressAlert,
    val dataOrigin: MonitoringDataOrigin
)
