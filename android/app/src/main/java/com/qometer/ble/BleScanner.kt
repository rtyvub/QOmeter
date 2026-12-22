package com.qometer.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

class BleScanner(context: Context) {
    private val bluetoothManager =
        context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager

    /**
     * Scans nearby BLE advertisements matching `QBO_P_` (including `*QBO_P_`)
     * or `QUBO_P_` name prefixes. Never filters by hardcoded MAC OUI.
     */
    @SuppressLint("MissingPermission")
    fun scanQuboPlugs(timeoutMs: Long = DEFAULT_SCAN_TIMEOUT_MS): Flow<List<DiscoveredPlug>> = callbackFlow {
        val adapter = bluetoothManager.adapter
        val scanner = adapter?.bluetoothLeScanner
        if (adapter == null || !adapter.isEnabled || scanner == null) {
            trySend(emptyList())
            close(IllegalStateException("Bluetooth adapter is disabled or unavailable."))
            return@callbackFlow
        }

        val found = ConcurrentHashMap<String, DiscoveredPlug>()

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val advName = result.scanRecord?.deviceName ?: result.device.name ?: return
                if (!isQuboPlugName(advName)) return
                val plug = DiscoveredPlug(
                    address = result.device.address.uppercase(),
                    name = advName,
                    rssi = result.rssi,
                    isInPairingMode = advName.contains("QUBO_P_"),
                )
                found[plug.address] = plug
                trySend(found.values.sortedByDescending { it.rssi })
            }

            override fun onScanFailed(errorCode: Int) {
                close(IllegalStateException("BLE scan failed with errorCode=$errorCode"))
            }
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        scanner.startScan(null, settings, callback)

        val timeoutJob = if (timeoutMs > 0L) {
            launch {
                delay(timeoutMs)
                close()
            }
        } else {
            null
        }

        awaitClose {
            timeoutJob?.cancel()
            runCatching { scanner.stopScan(callback) }
        }
    }

    companion object {
        const val DEFAULT_SCAN_TIMEOUT_MS = 30_000L

        fun isQuboPlugName(name: String?): Boolean {
            if (name.isNullOrBlank()) return false
            return name.contains("QBO_P_") || name.contains("QUBO_P_")
        }
    }
}
