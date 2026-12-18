package com.qometer

import com.qometer.ble.TelemetryParser
import com.qometer.ble.VoltageCarryFilter
import com.qometer.data.TelemetryRepository
import com.qometer.domain.CalibrationConfig
import com.qometer.domain.SessionBenchmarkRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class TelemetryParserTest {

    @Test
    fun bareZeroFrame_parsedAsRelayOffZeroWatts() {
        val filter = VoltageCarryFilter()
        val parsed = TelemetryParser.parseDd04(
            rawString = "0",
            voltageFilter = filter,
            calibration = CalibrationConfig(),
            relayKnownOn = false,
            nowMs = 1_000L,
        )
        assertNotNull(parsed)
        assertFalse(parsed!!.relayActiveTelemetry)
        assertEquals(0.0, parsed.calibratedWatts, 1e-6)
        assertEquals(0.0, parsed.voltageVolts!!, 1e-6)
    }

    @Test
    fun liveCsvAndVoltageGlitch_carriesLastValidVoltageFor60s() {
        val filter = VoltageCarryFilter()
        val good = TelemetryParser.parseDd04(
            rawString = "194.46,260.51,32.50,0,0.00",
            voltageFilter = filter,
            calibration = CalibrationConfig(),
            relayKnownOn = true,
            nowMs = 1_000L,
        )
        assertNotNull(good)
        assertTrue(good!!.relayActiveTelemetry)
        assertEquals(0.194, good.currentAmps, 1e-4)
        assertEquals(260.51, good.voltageVolts!!, 1e-2)
        assertEquals(32.50, good.calibratedWatts, 1e-2)

        // Single-frame 0.57V glitch should carry 260.51V while keeping live watts
        val glitch = TelemetryParser.parseDd04(
            rawString = "191.79,0.57,32.10,0,0.00",
            voltageFilter = filter,
            calibration = CalibrationConfig(),
            relayKnownOn = true,
            nowMs = 10_000L,
        )
        assertNotNull(glitch)
        assertEquals(260.51, glitch!!.voltageVolts!!, 1e-2)
        assertEquals(32.10, glitch.calibratedWatts, 1e-2)

        // Past 60s glitch window returns null voltage without dropping watts
        val expired = TelemetryParser.parseDd04(
            rawString = "191.79,0.57,32.10,0,0.00",
            voltageFilter = filter,
            calibration = CalibrationConfig(),
            relayKnownOn = true,
            nowMs = 75_000L,
        )
        assertNotNull(expired)
        assertNull(expired!!.voltageVolts)
        assertEquals(32.10, expired.calibratedWatts, 1e-2)
    }

    @Test
    fun integrateWh_returnsZeroOnDisconnectGapExceeding3xPollInterval() {
        val normal = TelemetryParser.integrateWhOrZeroOnGap(
            calibratedWatts = 100.0,
            deltaMs = 1_500L,
            pollIntervalMs = 1_500L,
        )
        assertEquals(100.0 * (1.5 / 3600.0), normal, 1e-9)

        val gap8Hours = TelemetryParser.integrateWhOrZeroOnGap(
            calibratedWatts = 100.0,
            deltaMs = 8 * 3600 * 1000L,
            pollIntervalMs = 1_500L,
        )
        assertEquals(0.0, gap8Hours, 1e-9)
    }

    @Test
    fun computeStreakDays_handlesActiveStreakAndYesterdayGrace() {
        val today = LocalDate.of(2026, 12, 15)
        assertEquals(
            3,
            TelemetryRepository.computeStreakDays(
                listOf("2026-12-15", "2026-12-14", "2026-12-13", "2026-12-10"),
                today,
            ),
        )
        // If today has not logged yet, streak continues from yesterday
        assertEquals(
            2,
            TelemetryRepository.computeStreakDays(
                listOf("2026-12-14", "2026-12-13", "2026-12-11"),
                today,
            ),
        )
        assertEquals(
            0,
            TelemetryRepository.computeStreakDays(listOf("2026-12-12"), today),
        )
    }

    @Test
    fun sessionBenchmarkRecord_computesExactAverageWatts() {
        val rec = SessionBenchmarkRecord(
            label = "Charge",
            startUtcMs = 0L,
            endUtcMs = 1_800_000L,
            totalWh = 25.0,
            peakWatts = 65.0,
            monitoredSeconds = 1_800L,
            costInr = 0.15,
        )
        assertEquals(50.0, rec.averageWatts, 1e-6)
    }
}
