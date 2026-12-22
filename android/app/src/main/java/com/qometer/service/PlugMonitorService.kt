package com.qometer.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.qometer.MainActivity
import com.qometer.QOmeterApp
import com.qometer.R
import com.qometer.ble.TransportConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Android 14/15 (`targetSdk 35`) `connectedDevice` Foreground Service for optional
 * continuous home monitoring when the screen is off.
 */
class PlugMonitorService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitorJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        _isRunning.value = true
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || !hasRequiredBlePermissions(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        ensureNotificationChannel()
        val notification = buildNotification("Monitoring HSP02 plug over Bluetooth")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val app = application as QOmeterApp
        monitorJob?.cancel()
        monitorJob = serviceScope.launch {
            val state = app.securePlugStore.state.first()
            val mac = state.plugMac
            val key = state.securityKey
            if (!state.safety.backgroundMonitoringEnabled || mac.isNullOrBlank() || key.isNullOrBlank()) {
                stopSelf()
                return@launch
            }
            app.bleTransport.startMonitoring(mac, key)

            val nm = getSystemService(NotificationManager::class.java)
            var lastText = ""
            var lastNotifyMs = 0L
            var lastRelay: Boolean? = null

            combine(
                app.bleTransport.connectionState,
                app.bleTransport.liveReading,
                app.securePlugStore.state,
            ) { conn, reading, cfg ->
                Triple(conn, reading, cfg.plugLabel.ifBlank { "QOmeter" })
            }.collect { (conn, reading, plugLabel) ->
                val text = when (conn) {
                    is TransportConnectionState.Connected -> if (reading != null) {
                        val relayWord = if (reading.relayOn) "Relay ON" else "Relay OFF"
                        val vText = reading.voltageVolts?.let {
                            String.format(Locale.US, " • %.0f V", it)
                        } ?: ""
                        String.format(Locale.US, "%.1f W • %s%s", reading.calibratedWatts, relayWord, vText)
                    } else {
                        "Connected • Waiting telemetry..."
                    }
                    is TransportConnectionState.Switching ->
                        if (conn.targetRelayOn) "Switching relay ON..." else "Switching relay OFF..."
                    is TransportConnectionState.Connecting ->
                        "Connecting over Bluetooth..."
                    is TransportConnectionState.Disconnected, TransportConnectionState.Idle ->
                        "Waiting for plug in Bluetooth range..."
                }

                val relayChanged = reading?.relayOn != lastRelay
                val now = System.currentTimeMillis()
                if (text != lastText && (relayChanged || now - lastNotifyMs >= 4_000L)) {
                    lastText = text
                    lastNotifyMs = now
                    lastRelay = reading?.relayOn
                    runCatching {
                        nm?.notify(NOTIFICATION_ID, buildNotification(text, plugLabel))
                    }
                    QOQuickTileService.requestSync(applicationContext)
                }
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        _isRunning.value = false
        monitorJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Plug Live Monitoring",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Keeps direct Bluetooth plug polling active while at home"
                }
            )
        }
    }

    private fun buildNotification(text: String, title: String = "QOmeter Active"): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_qs_tile)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "qometer_monitor"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_STOP = "com.qometer.action.STOP_MONITOR"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun hasRequiredBlePermissions(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                    PackageManager.PERMISSION_GRANTED &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED
            }
        }

        fun start(context: Context) {
            if (!hasRequiredBlePermissions(context)) return
            val intent = Intent(context, PlugMonitorService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PlugMonitorService::class.java))
        }
    }
}
