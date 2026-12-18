package com.qometer.ble

import kotlinx.coroutines.flow.StateFlow

data class DiscoveredPlug(
    val address: String,
    val name: String,
    val rssi: Int,
    val isInPairingMode: Boolean,
)

sealed interface TransportConnectionState {
    data object Idle : TransportConnectionState
    data object Scanning : TransportConnectionState
    data object Connecting : TransportConnectionState
    data class Connected(
        val plugName: String?,
        val model: String?,
        val statusCode: String?,
    ) : TransportConnectionState

    /**
     * Active 3-5s grace window after a `dd02` relay command where the plug
     * may briefly drop BLE while applying the state change.
     */
    data class Switching(val targetRelayOn: Boolean) : TransportConnectionState

    data class Disconnected(val reason: String? = null) : TransportConnectionState
}

data class LiveTelemetryReading(
    val timestampUtcMs: Long,
    val relayOn: Boolean,
    val rawWatts: Double,
    val calibratedWatts: Double,
    val voltageVolts: Double?,
    val currentAmps: Double,
    val statusCode: String?,
    val modelString: String?,
    val rawVoltageVolts: Double = 0.0,
)

sealed interface ProvisionResult {
    data class Success(val finalStatusCode: String, val model: String?) : ProvisionResult
    data class Failure(val message: String) : ProvisionResult
}

/**
 * Transport boundary for Phase 1 (`DirectBleTransport`) and future Phase 2 (`BridgeApiTransport`).
 */
interface PlugTransport {
    val connectionState: StateFlow<TransportConnectionState>
    val liveReading: StateFlow<LiveTelemetryReading?>
    val lastDiagnosticError: StateFlow<String?>

    fun startMonitoring(macAddress: String, securityKey: String)
    suspend fun stopMonitoring()
    suspend fun setRelay(on: Boolean): Result<Boolean>
    suspend fun testConnection(macAddress: String): Result<String?>
    suspend fun provision(
        macAddress: String,
        ssid: String,
        password: String,
        securityKey: String,
        onProgress: (String) -> Unit = {},
    ): ProvisionResult
}
