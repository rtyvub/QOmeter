package com.qometer.ble

import com.qometer.domain.CalibrationConfig
import kotlin.math.max
import kotlin.math.round

data class ParsedTelemetry(
    val relayActiveTelemetry: Boolean,
    val currentAmps: Double,
    val voltageVolts: Double?,
    val rawVoltageVolts: Double,
    val rawWatts: Double,
    val calibratedWatts: Double,
    val rawFrame: String,
)

/**
 * Per-field glitch filter (credit: scharanruka/qubo10a-plug-local-control):
 * drops corrupt single-frame voltage glitches (e.g. `0.57 V`) while carrying the
 * last valid voltage briefly so power/current logging never skips.
 */
class VoltageCarryFilter(
    private val minVolts: Double = V_MIN,
    private val maxVolts: Double = V_MAX,
    private val carryWindowMs: Long = VOLT_CARRY_MS,
) {
    private var lastGoodVolts: Double? = null
    private var badSinceMs: Long? = null

    fun reset() {
        lastGoodVolts = null
        badSinceMs = null
    }

    fun filter(volts: Double, nowMs: Long): Double? {
        if (volts in minVolts..maxVolts) {
            lastGoodVolts = volts
            badSinceMs = null
            return volts
        }
        val badStart = badSinceMs ?: nowMs.also { badSinceMs = it }
        return if (lastGoodVolts != null && (nowMs - badStart) < carryWindowMs) {
            lastGoodVolts
        } else {
            null
        }
    }

    companion object {
        const val V_MIN = 80.0
        const val V_MAX = 300.0
        const val VOLT_CARRY_MS = 60_000L
    }
}

object TelemetryParser {
    const val P_MIN = 0.0
    const val P_MAX = 4000.0

    fun parseDd04(
        rawString: String,
        voltageFilter: VoltageCarryFilter,
        calibration: CalibrationConfig,
        relayKnownOn: Boolean?,
        nowMs: Long,
    ): ParsedTelemetry? {
        val trimmed = rawString.trim()
        if (trimmed == "0") {
            return ParsedTelemetry(
                relayActiveTelemetry = false,
                currentAmps = 0.0,
                voltageVolts = 0.0,
                rawVoltageVolts = 0.0,
                rawWatts = 0.0,
                calibratedWatts = 0.0,
                rawFrame = trimmed,
            )
        }

        val parts = trimmed.split(",")
        if (parts.size != 5) return null

        val currentMa = parts[0].toDoubleOrNull() ?: return null
        val voltsRaw = parts[1].toDoubleOrNull() ?: return null
        val rawWatts = parts[2].toDoubleOrNull() ?: return null

        if (rawWatts !in P_MIN..P_MAX) return null

        val filteredVolts = voltageFilter.filter(voltsRaw, nowMs)
        val currentAmps = round((currentMa / 1000.0) * 1000.0) / 1000.0
        val calibratedWatts = applyCalibration(
            rawWatts = rawWatts,
            relayOn = relayKnownOn ?: true,
            calibration = calibration,
        )

        return ParsedTelemetry(
            relayActiveTelemetry = true,
            currentAmps = currentAmps,
            voltageVolts = filteredVolts,
            rawVoltageVolts = voltsRaw,
            rawWatts = rawWatts,
            calibratedWatts = calibratedWatts,
            rawFrame = trimmed,
        )
    }

    fun applyCalibration(
        rawWatts: Double,
        relayOn: Boolean,
        calibration: CalibrationConfig,
    ): Double {
        if (!relayOn) return 0.0
        val adjusted = (rawWatts - calibration.zeroOffsetWatts) * calibration.gainMultiplier
        if (adjusted < calibration.noiseFloorWatts) return 0.0
        return max(0.0, adjusted)
    }

    /**
     * Zero-interpolation gap rule: returns `0.0 Wh` if `deltaMs > 3 * pollIntervalMs`
     * or `deltaMs <= 0`.
     */
    fun integrateWhOrZeroOnGap(
        calibratedWatts: Double,
        deltaMs: Long,
        pollIntervalMs: Long,
    ): Double {
        if (deltaMs <= 0L || deltaMs > pollIntervalMs * 3L) return 0.0
        return calibratedWatts * (deltaMs / 3_600_000.0)
    }
}
