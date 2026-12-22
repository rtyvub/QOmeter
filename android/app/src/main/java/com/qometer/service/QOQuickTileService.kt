package com.qometer.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.SystemClock
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.qometer.MainActivity
import com.qometer.QOmeterApp
import com.qometer.R
import com.qometer.ble.RelayCommandResult
import com.qometer.ble.TransportConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

class QOQuickTileService : TileService() {

    private var listenScope: CoroutineScope? = null
    private var syncJob: Job? = null
    private val clickMutex = Mutex()

    @Volatile
    private var pendingOffConfirmUntilElapsedMs: Long = 0L

    @Volatile
    private var transientStatusUntilElapsedMs: Long = 0L

    @Volatile
    private var transientStatusText: String? = null

    override fun onStartListening() {
        super.onStartListening()
        val app = application as QOmeterApp
        listenScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        listenScope = scope

        syncJob = scope.launch {
            combine(
                app.securePlugStore.state,
                app.bleTransport.connectionState,
                app.bleTransport.liveReading,
            ) { cfg, conn, reading ->
                Triple(cfg, conn, reading)
            }.collect { (cfg, conn, reading) ->
                val tile = qsTile ?: return@collect
                tile.icon = Icon.createWithResource(this@QOQuickTileService, R.drawable.ic_qs_tile)

                if (!PlugMonitorService.hasRequiredBlePermissions(this@QOQuickTileService) || !cfg.isConfigured) {
                    tile.state = Tile.STATE_INACTIVE
                    tile.label = "Setup Plug"
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        tile.subtitle = "Open QOmeter"
                    }
                    tile.updateTile()
                    return@collect
                }

                val isSwitching = conn is TransportConnectionState.Switching
                val connectedConn = conn as? TransportConnectionState.Connected
                val isConnectedWithFreshReading =
                    connectedConn != null && reading != null && reading.connectionEpoch == connectedConn.connectionEpoch
                val relayOn = when (conn) {
                    is TransportConnectionState.Switching -> conn.targetRelayOn
                    else -> if (isConnectedWithFreshReading) reading!!.relayOn else false
                }
                val plugName = cfg.plugLabel.ifBlank { "QOmeter" }
                val nowElapsed = SystemClock.elapsedRealtime()
                val confirmPending = nowElapsed < pendingOffConfirmUntilElapsedMs &&
                    cfg.safety.toggleLockEnabled && isConnectedWithFreshReading && relayOn
                val transientStatus = if (nowElapsed < transientStatusUntilElapsedMs) transientStatusText else null

                tile.state = when {
                    isSwitching || (isConnectedWithFreshReading && relayOn) -> Tile.STATE_ACTIVE
                    else -> Tile.STATE_INACTIVE
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.label = plugName
                    tile.subtitle = when {
                        transientStatus != null -> transientStatus
                        confirmPending -> "Tap again to cut OFF"
                        isSwitching -> if (relayOn) "Turning ON..." else "Turning OFF..."
                        isConnectedWithFreshReading -> String.format(
                            Locale.US,
                            "%.1f W • %s",
                            reading!!.calibratedWatts,
                            if (relayOn) "ON" else "OFF",
                        )
                        conn is TransportConnectionState.Connecting || connectedConn != null ->
                            "Connecting..."
                        else -> "Tap to sync"
                    }
                } else {
                    tile.label = when {
                        transientStatus != null -> transientStatus
                        confirmPending -> "Confirm OFF?"
                        isSwitching -> "Switching..."
                        isConnectedWithFreshReading -> String.format(
                            Locale.US,
                            "%s • %.0fW",
                            if (relayOn) "ON" else "OFF",
                            reading!!.calibratedWatts,
                        )
                        else -> plugName
                    }
                }

                tile.updateTile()
            }
        }
    }

    override fun onStopListening() {
        syncJob?.cancel()
        syncJob = null
        listenScope?.cancel()
        listenScope = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val app = application as QOmeterApp
        app.appScope.launch {
            clickMutex.withLock {
                val cfg = app.securePlugStore.state.first()
                if (!PlugMonitorService.hasRequiredBlePermissions(this@QOQuickTileService) || !cfg.isConfigured) {
                    openMainApp()
                    return@withLock
                }

                val mac = cfg.plugMac ?: return@withLock
                val key = cfg.securityKey ?: return@withLock

                val curConn = app.bleTransport.connectionState.value as? TransportConnectionState.Connected
                val curReading = app.bleTransport.liveReading.value
                val freshPair = if (curConn != null && curReading != null && curReading.connectionEpoch == curConn.connectionEpoch) {
                    curConn to curReading
                } else {
                    if (cfg.safety.backgroundMonitoringEnabled) {
                        PlugMonitorService.start(this@QOQuickTileService)
                    }
                    app.bleTransport.startMonitoring(mac, key)
                    withTimeoutOrNull(9_000L) {
                        combine(app.bleTransport.connectionState, app.bleTransport.liveReading) { conn, reading ->
                            val c = conn as? TransportConnectionState.Connected
                            if (c != null && reading != null && reading.connectionEpoch == c.connectionEpoch) {
                                c to reading
                            } else {
                                null
                            }
                        }.first { it != null }
                    }
                }

                if (freshPair == null) {
                    transientStatusText = "Unable to read plug"
                    transientStatusUntilElapsedMs = SystemClock.elapsedRealtime() + 3_500L
                    requestSync(this@QOQuickTileService)
                    return@withLock
                }

                val curOn = freshPair.second.relayOn
                val targetOn = !curOn
                if (!targetOn && cfg.safety.toggleLockEnabled) {
                    val nowElapsed = SystemClock.elapsedRealtime()
                    if (nowElapsed >= pendingOffConfirmUntilElapsedMs) {
                        pendingOffConfirmUntilElapsedMs = nowElapsed + 4_000L
                        requestSync(this@QOQuickTileService)
                        return@withLock
                    }
                }
                pendingOffConfirmUntilElapsedMs = 0L

                when (val result = app.bleTransport.setRelay(targetOn)) {
                    is RelayCommandResult.Confirmed -> {
                        if (result.relayOn != targetOn) {
                            transientStatusText = "Relay stayed ${if (result.relayOn) "ON" else "OFF"}"
                            transientStatusUntilElapsedMs = SystemClock.elapsedRealtime() + 4_000L
                        }
                    }
                    is RelayCommandResult.StateMismatch -> {
                        transientStatusText = "Relay mismatch"
                        transientStatusUntilElapsedMs = SystemClock.elapsedRealtime() + 4_000L
                    }
                    is RelayCommandResult.Failed -> {
                        transientStatusText = if (result.timedOut) "Plug timed out" else "Toggle failed"
                        transientStatusUntilElapsedMs = SystemClock.elapsedRealtime() + 4_000L
                    }
                }
                requestSync(this@QOQuickTileService)
            }
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openMainApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                10,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        fun requestSync(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, QOQuickTileService::class.java),
                )
            }
        }
    }
}
