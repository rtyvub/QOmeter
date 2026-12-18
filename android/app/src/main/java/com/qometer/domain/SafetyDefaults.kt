package com.qometer.domain

import kotlinx.serialization.Serializable

@Serializable
data class CalibrationConfig(
    val zeroOffsetWatts: Double = 0.0,
    val gainMultiplier: Double = 1.0,
    val noiseFloorWatts: Double = 0.5,
)

@Serializable
data class SafetyConfig(
    val overloadEnabled: Boolean = true,
    val overloadLimitWatts: Double = 1800.0,
    val overloadGraceSeconds: Int = 3,
    val idleCutoffEnabled: Boolean = false,
    val idleArmAboveWatts: Double = 15.0,
    val idleBelowWatts: Double = 5.0,
    val idleDurationMinutes: Int = 15,
    val idleNotifyOnly: Boolean = false,
    val toggleLockEnabled: Boolean = false,
    val dailyKwhCap: Double? = null,
    val dailyInrCap: Double? = null,
    val backgroundMonitoringEnabled: Boolean = false,
    val countdownEndUtcMs: Long? = null,
)

@Serializable
data class SessionBenchmarkRecord(
    val label: String = "Session",
    val startUtcMs: Long = 0L,
    val endUtcMs: Long? = null,
    val totalWh: Double = 0.0,
    val peakWatts: Double = 0.0,
    val monitoredSeconds: Long = 0L,
    val costInr: Double = 0.0,
) {
    val averageWatts: Double
        get() = if (monitoredSeconds > 0L) (totalWh * 3600.0) / monitoredSeconds else 0.0
}
