package com.qometer.domain

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.qometer.MainActivity
import com.qometer.ble.LiveTelemetryReading
import com.qometer.ble.PlugTransport
import com.qometer.ble.TransportConnectionState
import com.qometer.data.SecurePlugState
import com.qometer.data.SecurePlugStore
import com.qometer.data.TelemetryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
)

/**
 * Pure reactive safety evaluator layered on top of [PlugTransport] & [TelemetryRepository]
 * without altering `DirectBleTransport` internals.
 */
class SafetyMonitor(
    context: Context,
    private val appScope: CoroutineScope,
    private val transport: PlugTransport,
    private val store: SecurePlugStore,
    private val repository: TelemetryRepository,
) {
    private val appContext = context.applicationContext

    private val _runtimeState = MutableStateFlow(SafetyRuntimeState())
    val runtimeState: StateFlow<SafetyRuntimeState> = _runtimeState.asStateFlow()

    @Volatile
    private var latestState: SecurePlugState = SecurePlugState()

    @Volatile
    private var todayKwh: Double = 0.0

    @Volatile
    private var todayCostInr: Double = 0.0

    private var overloadStartMs: Long? = null
    private var idleArmed: Boolean = false
    private var idleLowSinceMs: Long? = null
    private var lastCapTripDayKey: String? = null
    private var lastTripSentAtMs: Long = 0L
    private var pendingTimerShutoffExpiresAtMs: Long? = null

    fun start() {
        appScope.launch(Dispatchers.Default) {
            store.state.collect { latestState = it }
        }
        appScope.launch(Dispatchers.Default) {
            repository.observeTodayStat().collect { day ->
                todayKwh = (day?.totalWh ?: 0.0) / 1000.0
                todayCostInr = day?.costInr ?: 0.0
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
        _runtimeState.value = _runtimeState.value.copy(lastTripMessage = null)
    }

    private suspend fun evaluateTimerTick() {
        val now = System.currentTimeMillis()
        val safety = latestState.safety
        val endMs = safety.countdownEndUtcMs
        if (endMs != null && now >= endMs) {
            store.updateSafety(safety.copy(countdownEndUtcMs = null))
            pendingTimerShutoffExpiresAtMs = now + 120_000L
        }

        val pendingExpiry = pendingTimerShutoffExpiresAtMs ?: return
        if (now > pendingExpiry) {
            pendingTimerShutoffExpiresAtMs = null
            return
        }
        if (transport.connectionState.value is TransportConnectionState.Connected) {
            pendingTimerShutoffExpiresAtMs = null
            triggerShutoff(
                eventType = "TIMER_OFF",
                title = "Countdown Timer Completed",
                message = "Plug automatically switched OFF at scheduled timer end.",
            )
        }
    }

    private suspend fun evaluateReading(reading: LiveTelemetryReading) {
        val conn = transport.connectionState.value
        if (conn !is TransportConnectionState.Connected) {
            resetTransientCounters()
            return
        }
        val safety = latestState.safety
        val now = System.currentTimeMillis()

        if (!reading.relayOn) {
            resetTransientCounters()
            return
        }

        // 1. Overload protection with grace window (ignores short motor/SMPS startup spikes)
        if (safety.overloadEnabled && reading.calibratedWatts > safety.overloadLimitWatts) {
            val start = overloadStartMs ?: now.also { overloadStartMs = it }
            val elapsedSec = ((now - start) / 1000L).toInt()
            if (now - start >= safety.overloadGraceSeconds * 1000L) {
                overloadStartMs = null
                triggerShutoff(
                    eventType = "OVERLOAD_TRIP",
                    title = "Overload Auto-Shutoff",
                    message = "Cut OFF at ${reading.calibratedWatts.toInt()} W (limit ${safety.overloadLimitWatts.toInt()} W).",
                )
                return
            }
            _runtimeState.value = _runtimeState.value.copy(overloadDurationSeconds = elapsedSec)
        } else {
            overloadStartMs = null
            if (_runtimeState.value.overloadDurationSeconds != 0) {
                _runtimeState.value = _runtimeState.value.copy(overloadDurationSeconds = 0)
            }
        }

        // 2. Idle / full-charge cutoff with arming threshold
        var idleRemainingSec: Long? = null
        if (safety.idleCutoffEnabled) {
            if (!idleArmed && reading.calibratedWatts > safety.idleArmAboveWatts) {
                idleArmed = true
            }
            if (idleArmed) {
                if (reading.calibratedWatts < safety.idleBelowWatts) {
                    val lowStart = idleLowSinceMs ?: now.also { idleLowSinceMs = it }
                    val targetMs = safety.idleDurationMinutes * 60_000L
                    val elapsed = now - lowStart
                    if (elapsed >= targetMs) {
                        idleArmed = false
                        idleLowSinceMs = null
                        if (safety.idleNotifyOnly) {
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
                        return
                    } else {
                        idleRemainingSec = ((targetMs - elapsed) / 1000L).coerceAtLeast(0L)
                    }
                } else {
                    idleLowSinceMs = null
                }
            }
        } else {
            idleArmed = false
            idleLowSinceMs = null
        }

        // 3. Daily kWh / ₹ cap
        val todayKey = TelemetryRepository.todayKey()
        if (lastCapTripDayKey != todayKey) {
            val kwhExceeded = safety.dailyKwhCap?.let { todayKwh >= it } == true
            val inrExceeded = safety.dailyInrCap?.let { todayCostInr >= it } == true
            if (kwhExceeded || inrExceeded) {
                lastCapTripDayKey = todayKey
                val reason = if (kwhExceeded) {
                    "Daily kWh cap (${safety.dailyKwhCap} kWh) reached."
                } else {
                    "Daily ₹ cap (₹${safety.dailyInrCap}) reached."
                }
                triggerShutoff(
                    eventType = "CAP_TRIP",
                    title = "Daily Usage Cap Reached",
                    message = reason,
                )
                return
            }
        }

        _runtimeState.value = _runtimeState.value.copy(
            idleArmed = idleArmed,
            idleCountdownSecondsRemaining = idleRemainingSec,
        )
    }

    private fun resetTransientCounters() {
        overloadStartMs = null
        idleArmed = false
        idleLowSinceMs = null
        _runtimeState.value = _runtimeState.value.copy(
            idleArmed = false,
            idleCountdownSecondsRemaining = null,
            overloadDurationSeconds = 0,
        )
    }

    private suspend fun triggerShutoff(eventType: String, title: String, message: String) {
        val now = System.currentTimeMillis()
        if (now - lastTripSentAtMs < 5_000L) return
        lastTripSentAtMs = now
        transport.setRelay(false)
        repository.recordEvent(eventType, message)
        _runtimeState.value = _runtimeState.value.copy(
            lastTripMessage = "$title: $message",
            idleArmed = false,
            idleCountdownSecondsRemaining = null,
        )
        postAlertNotification(title, message)
    }

    private suspend fun notifyOnlyAlert(eventType: String, title: String, message: String) {
        val now = System.currentTimeMillis()
        if (now - lastTripSentAtMs < 5_000L) return
        lastTripSentAtMs = now
        repository.recordEvent(eventType, message)
        _runtimeState.value = _runtimeState.value.copy(
            lastTripMessage = "$title: $message",
            idleArmed = false,
            idleCountdownSecondsRemaining = null,
        )
        postAlertNotification(title, message)
    }

    private fun postAlertNotification(title: String, body: String) {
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
        mgr.notify(ALERT_NOTIFICATION_ID, notification)
    }

    companion object {
        private const val ALERT_CHANNEL_ID = "qometer_safety_alerts"
        private const val ALERT_NOTIFICATION_ID = 2001
    }
}
