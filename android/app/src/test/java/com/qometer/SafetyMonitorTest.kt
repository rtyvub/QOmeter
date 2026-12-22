package com.qometer

import com.qometer.ble.LiveTelemetryReading
import com.qometer.ble.PlugTransport
import com.qometer.ble.ProvisionResult
import com.qometer.ble.RelayCommandResult
import com.qometer.ble.TransportConnectionState
import com.qometer.ble.WifiScannerHelper
import com.qometer.data.SecurePlugState
import com.qometer.data.db.DailyStatEntity
import com.qometer.domain.SafetyAlertNotifier
import com.qometer.domain.SafetyConfig
import com.qometer.domain.SafetyMonitor
import com.qometer.domain.SafetyStateSource
import com.qometer.domain.SafetyTelemetrySource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeTransport : PlugTransport {
    override val connectionState = MutableStateFlow<TransportConnectionState>(TransportConnectionState.Idle)
    override val liveReading = MutableStateFlow<LiveTelemetryReading?>(null)
    override val lastDiagnosticError = MutableStateFlow<String?>(null)

    val relayRequests = mutableListOf<Boolean>()
    var relayHandler: suspend (Boolean) -> RelayCommandResult = { RelayCommandResult.Confirmed(it) }

    override fun startMonitoring(macAddress: String, securityKey: String) {}
    override suspend fun stopMonitoring() {}
    override suspend fun setRelay(on: Boolean): RelayCommandResult {
        relayRequests += on
        return relayHandler(on)
    }
    override suspend fun testConnection(macAddress: String): Result<String?> = Result.success("HSP02")
    override suspend fun provision(
        macAddress: String,
        ssid: String,
        password: String,
        securityKey: String,
        onProgress: (String) -> Unit,
    ): ProvisionResult = ProvisionResult.Failure("unused")
}

private class FakeSafetyStateSource(initial: SecurePlugState) : SafetyStateSource {
    val flow = MutableStateFlow(initial)
    var countdownClearedCount = 0
    override val state: Flow<SecurePlugState> = flow
    override suspend fun clearCountdownEnd() {
        countdownClearedCount++
        flow.value = flow.value.copy(safety = flow.value.safety.copy(countdownEndUtcMs = null))
    }
}

private class FakeSafetyTelemetrySource : SafetyTelemetrySource {
    val todayFlow = MutableStateFlow<DailyStatEntity?>(null)
    val events = mutableListOf<Triple<String, String, Long>>()
    override fun observeTodayStat(): Flow<DailyStatEntity?> = todayFlow
    override suspend fun recordEvent(type: String, details: String, timestampMs: Long) {
        events += Triple(type, details, timestampMs)
    }
}

class SafetyMonitorTest {

    private fun reading(
        wallMs: Long,
        watts: Double,
        relayOn: Boolean = true,
        epoch: Long = 1L,
    ) = LiveTelemetryReading(
        timestampUtcMs = wallMs,
        relayOn = relayOn,
        rawWatts = watts,
        calibratedWatts = watts,
        voltageVolts = 230.0,
        currentAmps = watts / 230.0,
        statusCode = "E_05",
        modelString = "HSP02",
        rawVoltageVolts = 230.0,
        connectionEpoch = epoch,
    )

    @Test
    fun shutoffMismatch_reportsFailureAndPreservesCountdownUntilConfirmedOff() = runTest {
        var wallMs = 100_000L
        var elapsedMs = 1_000L
        val transport = FakeTransport()
        val stateSource = FakeSafetyStateSource(
            SecurePlugState(
                plugMac = "AA:BB:CC:DD:EE:FF",
                securityKey = "1234567890123456",
                safety = SafetyConfig(countdownEndUtcMs = 100_000L),
            )
        )
        val telemetry = FakeSafetyTelemetrySource()
        val alerts = mutableListOf<String>()

        val monitor = SafetyMonitor(
            appScope = backgroundScope,
            transport = transport,
            stateSource = stateSource,
            telemetrySource = telemetry,
            alertNotifier = SafetyAlertNotifier { title, _ -> alerts += title },
            clockMs = { wallMs },
            elapsedMs = { elapsedMs },
            todayKeyProvider = { "2026-12-20" },
        )
        monitor.updateConfigForTest(stateSource.flow.value)
        transport.connectionState.value = TransportConnectionState.Connected("Plug", "HSP02", "E_05", connectionEpoch = 1L)
        transport.relayHandler = { RelayCommandResult.StateMismatch(requestedOn = false, observedRelayOn = true) }

        monitor.evaluateTimerTick()

        assertEquals(2, transport.relayRequests.size)
        assertTrue(monitor.runtimeState.value.lastShutoffFailed)
        assertTrue(telemetry.events.any { it.first == "SHUTOFF_FAILED" })
        assertFalse(telemetry.events.any { it.first == "TIMER_OFF" })
        assertEquals(0, stateSource.countdownClearedCount)

        // Advance past shutoff throttle; next attempt succeeds and confirms OFF
        elapsedMs += 6_000L
        wallMs += 6_000L
        transport.relayHandler = { RelayCommandResult.Confirmed(false) }
        monitor.evaluateTimerTick()

        assertFalse(monitor.runtimeState.value.lastShutoffFailed)
        assertEquals(1, stateSource.countdownClearedCount)
        assertTrue(telemetry.events.any { it.first == "TIMER_OFF" })
    }

    @Test
    fun disconnectMidIdleCountdown_resetsContinuityAndRejectsMissingGapTime() = runTest {
        var wallMs = 1_000_000L
        var elapsedMs = 10_000L
        val transport = FakeTransport()
        val safety = SafetyConfig(
            overloadEnabled = false,
            idleCutoffEnabled = true,
            idleArmAboveWatts = 20.0,
            idleBelowWatts = 5.0,
            idleDurationMinutes = 5,
            idleNotifyOnly = false,
        )
        val stateSource = FakeSafetyStateSource(SecurePlugState(safety = safety))
        val telemetry = FakeSafetyTelemetrySource()
        val monitor = SafetyMonitor(
            appScope = backgroundScope,
            transport = transport,
            stateSource = stateSource,
            telemetrySource = telemetry,
            alertNotifier = SafetyAlertNotifier { _, _ -> },
            clockMs = { wallMs },
            elapsedMs = { elapsedMs },
            todayKeyProvider = { "2026-12-20" },
        )
        monitor.updateConfigForTest(stateSource.flow.value)
        transport.connectionState.value = TransportConnectionState.Connected("Plug", "HSP02", "E_05", connectionEpoch = 1L)

        // Arm idle watcher (>20W), then run 1 minute below 5W
        monitor.evaluateReading(reading(wallMs, 50.0, epoch = 1L))
        assertTrue(monitor.runtimeState.value.idleArmed)

        wallMs += 1_500L
        elapsedMs += 1_500L
        monitor.evaluateReading(reading(wallMs, 2.0, epoch = 1L))

        wallMs += 3_000L
        elapsedMs += 3_000L
        monitor.evaluateReading(reading(wallMs, 2.0, epoch = 1L))
        assertTrue(transport.relayRequests.isEmpty())

        // Disconnect for 10 minutes
        transport.connectionState.value = TransportConnectionState.Disconnected("timeout")
        monitor.onConnectionStateChanged(transport.connectionState.value)
        assertFalse(monitor.runtimeState.value.idleArmed)

        wallMs += 600_000L
        elapsedMs += 600_000L
        transport.connectionState.value = TransportConnectionState.Connected("Plug", "HSP02", "E_05", connectionEpoch = 2L)
        monitor.onConnectionStateChanged(transport.connectionState.value)

        // Resumes with <5W on new epoch: must NOT count unmonitored 10 minutes or stay armed
        monitor.evaluateReading(reading(wallMs, 2.0, epoch = 2L))
        assertTrue(transport.relayRequests.isEmpty())
        assertFalse(monitor.runtimeState.value.idleArmed)
    }

    @Test
    fun notifyOnlyAlert_doesNotSuppressImmediateOverloadShutoff() = runTest {
        var wallMs = 2_000_000L
        var elapsedMs = 20_000L
        val transport = FakeTransport()
        val safety = SafetyConfig(
            overloadEnabled = true,
            overloadLimitWatts = 1000.0,
            overloadGraceSeconds = 0,
            idleCutoffEnabled = true,
            idleArmAboveWatts = 20.0,
            idleBelowWatts = 5.0,
            idleDurationMinutes = 1,
            idleNotifyOnly = true,
        )
        val stateSource = FakeSafetyStateSource(SecurePlugState(safety = safety))
        val telemetry = FakeSafetyTelemetrySource()
        val monitor = SafetyMonitor(
            appScope = backgroundScope,
            transport = transport,
            stateSource = stateSource,
            telemetrySource = telemetry,
            alertNotifier = SafetyAlertNotifier { _, _ -> },
            clockMs = { wallMs },
            elapsedMs = { elapsedMs },
            todayKeyProvider = { "2026-12-20" },
        )
        monitor.updateConfigForTest(stateSource.flow.value)
        transport.connectionState.value = TransportConnectionState.Connected("Plug", "HSP02", "E_05", connectionEpoch = 1L)

        // Trigger cycle-done notify-only event over 60s of continuous 1.5s samples
        monitor.evaluateReading(reading(wallMs, 50.0, epoch = 1L))
        wallMs += 1_500L; elapsedMs += 1_500L
        monitor.evaluateReading(reading(wallMs, 2.0, epoch = 1L))
        for (i in 1..40) {
            wallMs += 1_500L; elapsedMs += 1_500L
            monitor.evaluateReading(reading(wallMs, 2.0, epoch = 1L))
        }
        assertTrue(telemetry.events.any { it.first == "CYCLE_DONE" })
        assertTrue(transport.relayRequests.isEmpty())

        // 1.5s later an overload spike arrives -> MUST NOT be suppressed by CYCLE_DONE alert throttle!
        wallMs += 1_500L; elapsedMs += 1_500L
        monitor.evaluateReading(reading(wallMs, 1500.0, epoch = 1L))
        assertEquals(listOf(false), transport.relayRequests)
        assertTrue(telemetry.events.any { it.first == "OVERLOAD_TRIP" })
    }

    @Test
    fun staleEpochOrInvalidIdleThresholdOrder_isSafelyIgnored() = runTest {
        val wallMs = 50_000L
        val transport = FakeTransport()
        val safety = SafetyConfig(
            overloadEnabled = false,
            idleCutoffEnabled = true,
            idleArmAboveWatts = 5.0,
            idleBelowWatts = 10.0, // Invalid: below > arm
            idleDurationMinutes = 1,
        )
        val stateSource = FakeSafetyStateSource(SecurePlugState(safety = safety))
        val telemetry = FakeSafetyTelemetrySource()
        val monitor = SafetyMonitor(
            appScope = backgroundScope,
            transport = transport,
            stateSource = stateSource,
            telemetrySource = telemetry,
            alertNotifier = SafetyAlertNotifier { _, _ -> },
            clockMs = { wallMs },
            elapsedMs = { 5_000L },
            todayKeyProvider = { "2026-12-20" },
        )
        monitor.updateConfigForTest(stateSource.flow.value)
        transport.connectionState.value = TransportConnectionState.Connected("Plug", "HSP02", "E_05", connectionEpoch = 2L)

        // Old connection epoch reading must not arm or trip
        monitor.evaluateReading(reading(wallMs, 100.0, epoch = 1L))
        assertFalse(monitor.runtimeState.value.idleArmed)

        // Invalid threshold order must never arm
        monitor.evaluateReading(reading(wallMs, 100.0, epoch = 2L))
        assertFalse(monitor.runtimeState.value.idleArmed)

        // Wifi SSID normalization sanity check
        assertEquals("Home_2.4G", WifiScannerHelper.cleanSsid("\"Home_2.4G\""))
        assertNull(WifiScannerHelper.cleanSsid("<unknown ssid>"))
    }
}
