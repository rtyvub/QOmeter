package com.qometer.service

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.qometer.MainActivity
import com.qometer.QOmeterApp
import com.qometer.R
import com.qometer.ble.TransportConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

class QOQuickTileService : TileService() {

    private var listenScope: CoroutineScope? = null
    private var syncJob: Job? = null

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
                val isConnected = conn is TransportConnectionState.Connected
                val relayOn = when (conn) {
                    is TransportConnectionState.Switching -> conn.targetRelayOn
                    else -> reading?.relayOn ?: false
                }
                val plugName = cfg.plugLabel.ifBlank { "QOmeter" }

                tile.state = when {
                    isSwitching || (isConnected && relayOn) -> Tile.STATE_ACTIVE
                    else -> Tile.STATE_INACTIVE
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.label = plugName
                    tile.subtitle = when {
                        isSwitching -> if (relayOn) "Turning ON..." else "Turning OFF..."
                        isConnected && reading != null -> String.format(
                            Locale.US,
                            "%.1f W • %s",
                            reading.calibratedWatts,
                            if (relayOn) "ON" else "OFF",
                        )
                        conn is TransportConnectionState.Connecting || conn is TransportConnectionState.Scanning ->
                            "Connecting..."
                        else -> "Tap to toggle"
                    }
                } else {
                    tile.label = when {
                        isSwitching -> "Switching..."
                        isConnected && reading != null -> String.format(
                            Locale.US,
                            "%s • %.0fW",
                            if (relayOn) "ON" else "OFF",
                            reading.calibratedWatts,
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
            val cfg = app.securePlugStore.state.first()
            if (!PlugMonitorService.hasRequiredBlePermissions(this@QOQuickTileService) || !cfg.isConfigured) {
                openMainApp()
                return@launch
            }

            val mac = cfg.plugMac ?: return@launch
            val key = cfg.securityKey ?: return@launch

            if (app.bleTransport.connectionState.value !is TransportConnectionState.Connected) {
                if (cfg.safety.backgroundMonitoringEnabled) {
                    PlugMonitorService.start(this@QOQuickTileService)
                }
                app.bleTransport.startMonitoring(mac, key)
                val ready = withTimeoutOrNull(8_000L) {
                    app.bleTransport.connectionState.first { it is TransportConnectionState.Connected }
                }
                if (ready == null) {
                    requestSync(this@QOQuickTileService)
                    return@launch
                }
            }

            val curOn = app.bleTransport.liveReading.value?.relayOn ?: false
            app.bleTransport.setRelay(!curOn)
            requestSync(this@QOQuickTileService)
        }
    }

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
