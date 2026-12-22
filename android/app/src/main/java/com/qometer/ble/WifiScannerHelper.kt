package com.qometer.ble

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat

data class WifiSsidCandidate(
    val ssid: String,
    val rssi: Int,
    val isConnected: Boolean = false,
)

sealed interface WifiScanOutcome {
    data class Ready(val candidates: List<WifiSsidCandidate>) : WifiScanOutcome
    data object PermissionRequired : WifiScanOutcome
    data object LocationDisabled : WifiScanOutcome
    data object WifiDisabled : WifiScanOutcome
}

/**
 * Reads local 2.4 GHz Wi-Fi SSIDs only when explicitly triggered from Setup so
 * users with complex router names do not have to type them manually.
 * Never opens network sockets or leaves the device.
 */
object WifiScannerHelper {

    fun hasWifiDetectPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun scanNearby24Ghz(context: Context): WifiScanOutcome {
        if (!hasWifiDetectPermission(context)) {
            return WifiScanOutcome.PermissionRequired
        }
        val wifiMgr = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return WifiScanOutcome.WifiDisabled
        if (!wifiMgr.isWifiEnabled) {
            return WifiScanOutcome.WifiDisabled
        }

        val locMgr = context.applicationContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val locationEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            locMgr?.isLocationEnabled == true
        } else {
            true
        }
        if (!locationEnabled) {
            return WifiScanOutcome.LocationDisabled
        }

        val connectedRaw = runCatching { wifiMgr.connectionInfo?.ssid }.getOrNull()
        val connectedSsid = cleanSsid(connectedRaw)
        val connectedIs24Ghz = runCatching {
            val freq = wifiMgr.connectionInfo?.frequency ?: 0
            freq in 2400..2500
        }.getOrDefault(false)

        // Trigger a fresh OS scan if allowed; Android still returns cached scanResults if throttled.
        runCatching { wifiMgr.startScan() }

        val bySsid = linkedMapOf<String, WifiSsidCandidate>()
        if (connectedSsid != null && connectedIs24Ghz) {
            val rssi = runCatching { wifiMgr.connectionInfo?.rssi ?: -50 }.getOrDefault(-50)
            bySsid[connectedSsid] = WifiSsidCandidate(
                ssid = connectedSsid,
                rssi = rssi,
                isConnected = true,
            )
        }

        val results = runCatching { wifiMgr.scanResults }.getOrNull().orEmpty()
        for (sr in results) {
            if (sr.frequency !in 2400..2500) continue
            val ssid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                sr.wifiSsid?.toString()?.let { cleanSsid(it) }
            } else {
                cleanSsid(sr.SSID)
            } ?: continue

            val existing = bySsid[ssid]
            if (existing == null || sr.level > existing.rssi) {
                bySsid[ssid] = WifiSsidCandidate(
                    ssid = ssid,
                    rssi = sr.level,
                    isConnected = existing?.isConnected == true || ssid == connectedSsid,
                )
            }
        }

        val sorted = bySsid.values.sortedWith(
            compareByDescending<WifiSsidCandidate> { it.isConnected }
                .thenByDescending { it.rssi }
        )
        return WifiScanOutcome.Ready(sorted)
    }

    internal fun cleanSsid(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val unquoted = raw.trim().removePrefix("\"").removeSuffix("\"")
        if (unquoted.isBlank() || unquoted.equals("<unknown ssid>", ignoreCase = true)) {
            return null
        }
        return unquoted
    }
}
