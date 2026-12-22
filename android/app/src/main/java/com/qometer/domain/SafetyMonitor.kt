package com.qometer.domain

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.qometer.MainActivity
import com.qometer.ble.LiveTelemetryReading
import com.qometer.ble.PlugTransport
import com.qometer.ble.RelayCommandResult
import com.qometer.ble.TransportConnectionState
import com.qometer.data.SecurePlugState
import com.qometer.data.SecurePlugStore
import com.qometer.data.TelemetryRepository
import com.qometer.data.db.DailyStatEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class SafetyRuntimeState(
    val idleArmed: Boolean = false,
    val idleCountdownSecondsRemaining: Long? = null,
    val overloadDurationSeconds: Int = 0,
    val lastTripMessage: String? = null,
    val lastShutoffFailed: Boolean = false,
)

interface SafetyStateSource {
    val state: Flow<SecurePlugState>
    suspend fun clearCountdownEnd()
}

interface SafetyTelemetrySource {
    fun observeTodayStat(): Flow<DailyStatEntity?>
    suspend fun recordEvent(type: String, details: String, timestampMs: Long)
}

fun interface SafetyAlertNotifier {
    fun notifyAlert(title: String, body: String)
}

/**
 * Reactive safety evaluator & confirmed-shutoff coordinator layered over [PlugTransport].
 * Continuity counters use monotonic elapsed time and reset cleanly across disconnects
 * or telemetry gaps; automatic shutoffs require physical `dd02 == "0"` confirmation.
 */
class SafetyMonitor(
    private val appScope: CoroutineScope,
    private val transport: PlugTransport,
    private val stateSource: SafetyStateSource,
    private val telemetrySource: SafetyTelemetrySource,
    private val alertNotifier: SafetyAlertNotifier,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val elapsedMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val todayKeyProvider: () -> String = { TelemetryRepository.todayKey() },
) {
    constructor(
        context: Context,
        appScope: CoroutineScope,
        transport: PlugTransport,
        store: SecurePlugStore,
        repository: TelemetryRepository,
    ) : this(
        appScope = appScope,
        transport = transport,
        stateSource = AndroidSafetyStateSource(store),
        telemetrySource = AndroidSafetyTelemetrySource(repository),
        alertNotifier = AndroidSafetyAlertNotifier(context.applicationContext),
    )

    private val _runtimeState = MutableStateFlow(SafetyRuntimeState())
    val runtimeState: StateFlow<SafetyRuntimeState> = _runtimeState.asStateFlow()

    @Volatile
    private var latestState: SecurePlugState = SecurePlugState()

    @Volatile
    private var todayKwh: Double = 0.0

    @Volatile
    private var todayCostInr: Double = 0.0

    private var overloadStartElapsedMs: Long? = null
    private var idleArmed: Boolean = false
    private var idleLowSinceElapsedMs: Long? = null
    private var lastSampleElapsedMs: Long? = null
    private var lastObservedEpoch: Long? = null

    private var lastCapTripDayKey: String? = null
    private var lastShutoffAttemptElapsedMs: Long? = null
    private var lastNotifyAlertElapsedMs: Long? = null

    private var armedTimerEndMs: Long? = null
    private var pendingTimerShutoffExpiresAtMs: Long? = null

    fun start() {
        appScope.launch(Dispatchers.Default) {
            stateSource.state.collect { latestState = it }
        }
        appScope.launch(Dispatchers.Default) {
            telemetrySource.observeTodayStat().collect { day ->
                todayKwh = (day?.totalWh ?: 0.0) / 1000.0
                todayCostInr = day?.costInr ?: 0.0
            }
        }
        appScope.launch(Dispatchers.Default) {
            transport.connectionState.collect { conn ->
                onConnectionStateChanged(conn)
            }
        }
        appScope.launch(Dispatchers.Default) {
            transport.liveReading.collect { reading ->
                if (reading != null) {
                    evaluateReading(reading)
                }
            }
        }
        appScope.launch(Dispatchers.Default) {
            while (isActive) {
                evaluateTimerTick()
                delay(1_000L)
            }
        }
    }

    fun clearLastTrip() {
        _runtimeState.value = _runtimeState.value.copy(
            lastTripMessage = null,
            lastShutoffFailed = false,
        )
    }

    internal fun updateConfigForTest(state: SecurePlugState) {
        latestState = state
    }

    internal fun updateTodayUsageForTest(kwh: Double, costInr: Double) {
        todayKwh = kwh
        todayCostInr = costInr
    }

    internal fun onConnectionStateChanged(conn: TransportConnectionState) {
        if (conn !is TransportConnectionState.Connected &&
            conn !is TransportConnectionState.Switching
        ) {
            resetTransientCounters()
        }
    }

    internal suspend fun evaluateTimerTick() {
        val now = clockMs()
        val safety = latestState.safety
        val endMs = safety.countdownEndUtcMs
        if (endMs != null && now >= endMs && armedTimerEndMs != endMs) {
            armedTimerEndMs = endMs
            pendingTimerShutoffExpiresAtMs = now + TIMER_GRACE_WINDOW_MS
        } else if (endMs == null && armedTimerEndMs != null && pendingTimerShutoffExpiresAtMs == null) {
            armedTimerEndMs = null
        }

        val pendingExpiry = pendingTimerShutoffExpiresAtMs ?: return
        if (now > pendingExpiry) {
            pendingTimerShutoffExpiresAtMs = null
            armedTimerEndMs = null
            stateSource.clearCountdownEnd()
            telemetrySource.recordEvent(
                "TIMER_MISSED",
                "Countdown ended while plug remained disconnected.",
                now,
            )
            return
        }

        if (transport.connectionState.value is TransportConnectionState.Connected) {
            val confirmedOff = triggerShutoff(
                eventType = "TIMER_OFF",
                title = "Countdown Timer Completed",
                message = "Plug switched OFF at scheduled timer end.",
            )
            if (confirmedOff) {
                pendingTimerShutoffExpiresAtMs = null
                armedTimerEndMs = null
                stateSource.clearCountdownEnd()
            }
        }
    }

    internal suspend fun evaluateReading(reading: LiveTelemetryReading) {
        val conn = transport.connectionState.value
        if (conn !is TransportConnectionState.Connected) {
            resetTransientCounters()
            return
        }
        if (reading.connectionEpoch != conn.connectionEpoch) {
            resetTransientCounters()
            return
        }

        val nowWall = clockMs()
        val sampleAgeMs = nowWall - reading.timestampUtcMs
        if (sampleAgeMs > STALE_READING_MAX_AGE_MS || sampleAgeMs < -STALE_READING_MAX_AGE_MS) {
            resetTransientCounters()
            return
        }

        val nowElapsed = elapsedMs()
        val prevElapsed = lastSampleElapsedMs
        val prevEpoch = lastObservedEpoch
        if (prevEpoch != null && prevEpoch != conn.connectionEpoch) {
            resetTransientCounters()
        } else if (prevElapsed != null && (nowElapsed - prevElapsed > MAX_CONTINUITY_GAP_MS || nowElapsed < prevElapsed)) {
            // Do not carry elapsed idle/overload credit across BLE gaps or stalls.
            resetTransientCounters()
        }
        lastSampleElapsedMs = nowElapsed
        lastObservedEpoch = conn.connectionEpoch

        if (!reading.relayOn) {
            resetTransientCounters()
            return
        }

        val safety = latestState.safety

        // 1. Overload protection with grace window
        if (safety.overloadEnabled && reading.calibratedWatts > safety.overloadLimitWatts) {
            val start = overloadStartElapsedMs ?: nowElapsed.also { overloadStartElapsedMs = it }
            val elapsedSec = ((nowElapsed - start) / 1000L).toInt().coerceAtLeast(0)
            if (nowElapsed - start >= safety.overloadGraceSeconds * 1000L) {
                val confirmedOff = triggerShutoff(
                    eventType = "OVERLOAD_TRIP",
                    title = "Overload Auto-Shutoff",
                    message = "Cut OFF at ${reading.calibratedWatts.toInt()} W (limit ${safety.overloadLimitWatts.toInt()} W).",
                )
                if (confirmedOff) {
                    overloadStartElapsedMs = null
                }
                return
            }
            _runtimeState.value = _runtimeState.value.copy(overloadDurationSeconds = elapsedSec)
        } else {
            overloadStartElapsedMs = null
            if (_runtimeState.value.overloadDurationSeconds != 0) {
                _runtimeState.value = _runtimeState.value.copy(overloadDurationSeconds = 0)
            }
        }

        // 2. Idle / full-charge cutoff (enforce below < arm threshold)
        var idleRemainingSec: Long? = null
        if (safety.idleCutoffEnabled && safety.idleBelowWatts < safety.idleArmAboveWatts) {
            if (!idleArmed && reading.calibratedWatts > safety.idleArmAboveWatts) {
                idleArmed = true
            }
            if (idleArmed) {
                if (reading.calibratedWatts < safety.idleBelowWatts) {
                    val lowStart = idleLowSinceElapsedMs ?: nowElapsed.also { idleLowSinceElapsedMs = it }
                    val targetMs = safety.idleDurationMinutes * 60_000L
                    val elapsed = nowElapsed - lowStart
                    if (elapsed >= targetMs) {
                        val completed = if (safety.idleNotifyOnly) {
                            notifyOnlyAlert(
                                eventType = "CYCLE_DONE",
                                title = "Cycle Completed",
                                message = "Load dropped below ${safety.idleBelowWatts.toInt()} W for ${safety.idleDurationMinutes}m (power kept ON).",
                            )
                        } else {
                            triggerShutoff(
                                eventType = "IDLE_TRIP",
                                title = "Idle Cutoff Triggered",
                                message = "Switched OFF after ${safety.idleDurationMinutes}m below ${safety.idleBelowWatts.toInt()} W.",
                            )
                        }
                        if (completed) {
                            idleArmed = false
                            idleLowSinceElapsedMs = null
                        }
                        return
                    } else {
                        idleRemainingSec = ((targetMs - elapsed) / 1000L).coerceAtLeast(0L)
                    }
                } else {
                    idleLowSinceElapsedMs = null
                }
            }
        } else {
            idleArmed = false
            idleLowSinceElapsedMs = null
        }

        // 3. Daily kWh / INR cap
        val todayKey = todayKeyProvider()
        if (lastCapTripDayKey != todayKey) {
            val kwhExceeded = safety.dailyKwhCap?.let { todayKwh >= it } == true
            val inrExceeded = safety.dailyInrCap?.let { todayCostInr >= it } == true
            if (kwhExceeded || inrExceeded) {
                val reason = if (kwhExceeded) {
                    "Daily kWh cap (${safety.dailyKwhCap} kWh) reached."
                } else {
                    "Daily INR cap (Rs ${safety.dailyInrCap}) reached."
                }
                val confirmedOff = triggerShutoff(
                    eventType = "CAP_TRIP",
                    title = "Daily Usage Cap Reached",
                    message = reason,
                )
                if (confirmedOff) {
                    lastCapTripDayKey = todayKey
                }
                return
            }
        }

        _runtimeState.value = _runtimeState.value.copy(
            idleArmed = idleArmed,
            idleCountdownSecondsRemaining = idleRemainingSec,
        )
    }

    private fun resetTransientCounters() {
        overloadStartElapsedMs = null
        idleArmed = false
        idleLowSinceElapsedMs = null
        lastSampleElapsedMs = null
        _runtimeState.value = _runtimeState.value.copy(
            idleArmed = false,
            idleCountdownSecondsRemaining = null,
            overloadDurationSeconds = 0,
        )
    }

    private suspend fun triggerShutoff(
        eventType: String,
        title: String,
        message: String,
    ): Boolean {
        val nowElapsed = elapsedMs()
        val prevAttempt = lastShutoffAttemptElapsedMs
        if (prevAttempt != null && nowElapsed - prevAttempt < SHUTOFF_THROTTLE_MS) {
            return false
        }
        lastShutoffAttemptElapsedMs = nowElapsed

        var result = transport.setRelay(false)
        if (result !is RelayCommandResult.Confirmed || result.relayOn) {
            delay(RETRY_SHUTOFF_DELAY_MS)
            result = transport.setRelay(false)
        }

        val wallNow = clockMs()
        return when (result) {
            is RelayCommandResult.Confirmed -> if (!result.relayOn) {
                telemetrySource.recordEvent(eventType, message, wallNow)
                _runtimeState.value = _runtimeState.value.copy(
                    lastTripMessage = "$title: $message",
                    lastShutoffFailed = false,
                    idleArmed = false,
                    idleCountdownSecondsRemaining = null,
                    overloadDurationSeconds = 0,
                )
                alertNotifier.notifyAlert(title, message)
                true
            } else {
                val failMsg = "CRITICAL: $title requested OFF, but physical relay remained ON."
                telemetrySource.recordEvent("SHUTOFF_FAILED", "$eventType: $failMsg", wallNow)
                _runtimeState.value = _runtimeState.value.copy(
                    lastTripMessage = failMsg,
                    lastShutoffFailed = true,
                )
                alertNotifier.notifyAlert("Shutoff FAILED (Plug Still ON)", failMsg)
                false
            }

            is RelayCommandResult.StateMismatch -> {
                val observedLabel = when (result.observedRelayOn) {
                    true -> "ON"
                    false -> "OFF"
                    null -> "unknown"
                }
                val failMsg = "CRITICAL: $title relay mismatch (observed $observedLabel)."
                telemetrySource.recordEvent("SHUTOFF_FAILED", "$eventType: $failMsg", wallNow)
                _runtimeState.value = _runtimeState.value.copy(
                    lastTripMessage = failMsg,
                    lastShutoffFailed = true,
                )
                alertNotifier.notifyAlert("Shutoff FAILED", failMsg)
                false
            }

            is RelayCommandResult.Failed -> {
                val failMsg = "ALERT: $title command failed (${result.message}). Physical relay state unknown."
                telemetrySource.recordEvent("SHUTOFF_FAILED", "$eventType: $failMsg", wallNow)
                _runtimeState.value = _runtimeState.value.copy(
                    lastTripMessage = failMsg,
                    lastShutoffFailed = true,
                )
                alertNotifier.notifyAlert("Shutoff Command Failed", failMsg)
                false
            }
        }
    }

    private suspend fun notifyOnlyAlert(
        eventType: String,
        title: String,
        message: String,
    ): Boolean {
        val nowElapsed = elapsedMs()
        val prevAlert = lastNotifyAlertElapsedMs
        if (prevAlert != null && nowElapsed - prevAlert < NOTIFY_THROTTLE_MS) {
            return false
        }
        lastNotifyAlertElapsedMs = nowElapsed
        telemetrySource.recordEvent(eventType, message, clockMs())
        _runtimeState.value = _runtimeState.value.copy(
            lastTripMessage = "$title: $message",
            lastShutoffFailed = false,
            idleArmed = false,
            idleCountdownSecondsRemaining = null,
        )
        alertNotifier.notifyAlert(title, message)
        return true
    }

    companion object {
        const val SHUTOFF_THROTTLE_MS = 5_000L
        const val NOTIFY_THROTTLE_MS = 5_000L
        const val RETRY_SHUTOFF_DELAY_MS = 600L
        const val STALE_READING_MAX_AGE_MS = 10_000L
        const val MAX_CONTINUITY_GAP_MS = 4_500L
        const val TIMER_GRACE_WINDOW_MS = 120_000L
    }
}

private class AndroidSafetyStateSource(
    private val store: SecurePlugStore,
) : SafetyStateSource {
    override val state: Flow<SecurePlugState> = store.state

    override suspend fun clearCountdownEnd() {
        store.updateSafety { it.copy(countdownEndUtcMs = null) }
    }
}

private class AndroidSafetyTelemetrySource(
    private val repository: TelemetryRepository,
) : SafetyTelemetrySource {
    override fun observeTodayStat(): Flow<DailyStatEntity?> = repository.observeTodayStat()

    override suspend fun recordEvent(type: String, details: String, timestampMs: Long) {
        repository.recordEvent(type, details, timestampMs)
    }
}

private class AndroidSafetyAlertNotifier(
    private val appContext: Context,
) : SafetyAlertNotifier {
    override fun notifyAlert(title: String, body: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val mgr = appContext.getSystemService(NotificationManager::class.java) ?: return
        if (mgr.getNotificationChannel(ALERT_CHANNEL_ID) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(
                    ALERT_CHANNEL_ID,
                    "Safety Shutoff Alerts",
                    NotificationManager.IMPORTANCE_HIGH,
                )
            )
        }
        val openIntent = PendingIntent.getActivity(
            appContext,
            1,
            Intent(appContext, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(appContext, ALERT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openIntent)
            .build()
        runCatching { mgr.notify(ALERT_NOTIFICATION_ID, notification) }
    }

    private companion object {
        const val ALERT_CHANNEL_ID = "qometer_safety_alerts"
        const val ALERT_NOTIFICATION_ID = 2001
    }
}
