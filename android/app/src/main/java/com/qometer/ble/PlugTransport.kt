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
    data object Connecting : TransportConnectionState
    data class Connected(
        val plugName: String?,
        val model: String?,
        val statusCode: String?,
        val connectionEpoch: Long = 0L,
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
    val connectionEpoch: Long = 0L,
)

sealed interface RelayCommandResult {
    val observedRelayOn: Boolean?

    data class Confirmed(val relayOn: Boolean) : RelayCommandResult {
        override val observedRelayOn: Boolean = relayOn
    }

    data class StateMismatch(
        val requestedOn: Boolean,
        override val observedRelayOn: Boolean?,
    ) : RelayCommandResult

    data class Failed(
        val message: String,
        val timedOut: Boolean = false,
        override val observedRelayOn: Boolean? = null,
        val cause: Throwable? = null,
    ) : RelayCommandResult
}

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
    suspend fun setRelay(on: Boolean): RelayCommandResult
    suspend fun testConnection(macAddress: String): Result<String?>
    suspend fun provision(
        macAddress: String,
        ssid: String,
        password: String,
        securityKey: String,
        onProgress: (String) -> Unit = {},
    ): ProvisionResult
}
