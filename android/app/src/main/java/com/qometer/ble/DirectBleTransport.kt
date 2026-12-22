package com.qometer.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.qometer.domain.CalibrationConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.nio.charset.StandardCharsets
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.math.min

/**
 * Unbonded BLE client implementing a single-writer GATT actor (`Channel<GattOp>`),
 * 20-byte sequential Write-With-Response chunking, API 33+ overloads with legacy fallbacks,
 * and a 4.5s post-toggle reconnect grace window for `dd02` relay switches.
 */
class DirectBleTransport(
    context: Context,
    private val appScope: CoroutineScope,
    private val calibrationProvider: () -> CalibrationConfig,
    private val onSampleObserved: suspend (LiveTelemetryReading) -> Unit,
    private val onGapAccountingReset: suspend () -> Unit,
    private val onGapEvent: suspend (type: String, details: String, timestampMs: Long) -> Unit,
) : PlugTransport {

    private val appContext = context.applicationContext
    private val bluetoothManager =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager

    private val _connectionState =
        MutableStateFlow<TransportConnectionState>(TransportConnectionState.Idle)
    override val connectionState: StateFlow<TransportConnectionState> =
        _connectionState.asStateFlow()

    private val _liveReading = MutableStateFlow<LiveTelemetryReading?>(null)
    override val liveReading: StateFlow<LiveTelemetryReading?> = _liveReading.asStateFlow()

    private val _lastDiagnosticError = MutableStateFlow<String?>(null)
    override val lastDiagnosticError: StateFlow<String?> = _lastDiagnosticError.asStateFlow()

    private val transportScope = CoroutineScope(appScope.coroutineContext + SupervisorJob() + Dispatchers.IO)
    private val gattQueue = Channel<GattOp>(Channel.UNLIMITED)

    private val voltageFilter = VoltageCarryFilter()

    @Volatile
    private var activeGatt: BluetoothGatt? = null

    @Volatile
    private var activeDeviceName: String? = null

    @Volatile
    private var activeModel: String? = null

    @Volatile
    private var pendingConnect: CompletableDeferred<Unit>? = null

    @Volatile
    private var pendingRead: CompletableDeferred<ByteArray>? = null

    @Volatile
    private var pendingWrite: CompletableDeferred<Unit>? = null

    @Volatile
    private var switchingUntilMs: Long = 0L

    @Volatile
    private var switchingTargetRelay: Boolean = false

    @Volatile
    private var wasConnectedForGapTracking: Boolean = false

    @Volatile
    private var activeGapStartMs: Long? = null

    @Volatile
    private var activeGapReason: String? = null

    @Volatile
    private var gapLoggedToEvents: Boolean = false

    @Volatile
    private var lastKnownStatusCode: String? = null

    private val relayCommandMutex = Mutex()

    @Volatile
    private var currentConnectionEpoch: Long = 0L

    @Volatile
    private var relayCommandActive: Boolean = false

    @Volatile
    private var targetMac: String? = null

    @Volatile
    private var targetKey: String? = null

    private var monitorJob: Job? = null

    private sealed interface GattOp {
        data class Connect(
            val macAddress: String,
            val ack: CompletableDeferred<Unit>,
        ) : GattOp

        data class ReadChar(
            val uuid: UUID,
            val ack: CompletableDeferred<ByteArray>,
        ) : GattOp

        data class WriteChunked(
            val uuid: UUID,
            val payload: ByteArray,
            val chunkSize: Int = DEFAULT_CHUNK_BYTES,
            val ack: CompletableDeferred<Unit>,
        ) : GattOp

        data class CloseGatt(val ack: CompletableDeferred<Unit>) : GattOp
    }

    init {
        startGattActor()
    }

    private fun startGattActor() {
        transportScope.launch {
            for (op in gattQueue) {
                when (op) {
                    is GattOp.Connect -> handleConnect(op.macAddress, op.ack)
                    is GattOp.ReadChar -> handleRead(op.uuid, op.ack)
                    is GattOp.WriteChunked -> handleWriteChunked(op.uuid, op.payload, op.chunkSize, op.ack)
                    is GattOp.CloseGatt -> {
                        closeGattInternal()
                        op.ack.complete(Unit)
                    }
                }
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (gatt !== activeGatt) {
                if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    runCatching { gatt.close() }
                }
                return
            }
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                val reason = if (status == 133) "BLE status=133" else "Disconnected (status=$status)"
                pendingConnect?.completeExceptionally(IllegalStateException(reason))
                pendingConnect = null
                pendingRead?.completeExceptionally(IllegalStateException(reason))
                pendingRead = null
                pendingWrite?.completeExceptionally(IllegalStateException(reason))
                pendingWrite = null

                transportScope.launch {
                    closeGattInternal()
                    val inGrace = System.currentTimeMillis() < switchingUntilMs
                    if (!inGrace && monitorJob?.isActive == true) {
                        currentConnectionEpoch++
                        recordDiagnostic(reason)
                        _connectionState.value = TransportConnectionState.Disconnected(reason)
                    }
                }
                return
            }

            if (newState == BluetoothProfile.STATE_CONNECTED) {
                if (!gatt.discoverServices()) {
                    pendingConnect?.completeExceptionally(IllegalStateException("discoverServices() returned false"))
                    pendingConnect = null
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (gatt !== activeGatt) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                pendingConnect?.complete(Unit)
            } else {
                pendingConnect?.completeExceptionally(IllegalStateException("Service discovery failed: status=$status"))
            }
            pendingConnect = null
        }

        // API 33+ read callback
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            if (gatt !== activeGatt) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                pendingRead?.complete(value)
            } else {
                pendingRead?.completeExceptionally(IllegalStateException("Read ${characteristic.uuid} failed: status=$status"))
            }
            pendingRead = null
        }

        // Legacy API < 33 read callback
        @Suppress("DEPRECATION")
        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU || gatt !== activeGatt) return
            val value = characteristic.value ?: ByteArray(0)
            if (status == BluetoothGatt.GATT_SUCCESS) {
                pendingRead?.complete(value)
            } else {
                pendingRead?.completeExceptionally(IllegalStateException("Read ${characteristic.uuid} failed: status=$status"))
            }
            pendingRead = null
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (gatt !== activeGatt) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                pendingWrite?.complete(Unit)
            } else {
                pendingWrite?.completeExceptionally(IllegalStateException("Write ${characteristic.uuid} failed: status=$status"))
            }
            pendingWrite = null
        }

        // API 33+ notify callback (kept wired cleanly even though dd04 uses polling)
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            // No-op: HSP02 relies on dd04 read polling.
        }

        @Suppress("DEPRECATION")
        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            // Legacy overload stub.
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun handleConnect(macAddress: String, ack: CompletableDeferred<Unit>) {
        try {
            closeGattInternal()
            val adapter = bluetoothManager.adapter
                ?: throw IllegalStateException("Bluetooth adapter unavailable")
            if (!adapter.isEnabled) {
                throw IllegalStateException("Bluetooth is turned off")
            }

            // Always ensure fresh LE device resolution / stop scanning before connectGatt.
            val device = resolveDeviceUnbonded(macAddress)
            if (device.bondState == BluetoothDevice.BOND_BONDED) {
                throw IllegalStateException(
                    "Plug is bonded in Android Bluetooth Settings; unpair it there for stable unbonded connects."
                )
            }
            activeDeviceName = device.name

            val connectDeferred = CompletableDeferred<Unit>()
            pendingConnect = connectDeferred

            // Never call createBond(). Always pass TRANSPORT_LE and autoConnect = false.
            val gatt = device.connectGatt(
                appContext,
                false,
                gattCallback,
                BluetoothDevice.TRANSPORT_LE,
            ) ?: throw IllegalStateException("connectGatt returned null")

            activeGatt = gatt
            withTimeout(CONNECT_TIMEOUT_MS) {
                connectDeferred.await()
            }
            if (gatt.getService(UUID_SERVICE_DD) == null) {
                throw IllegalStateException("HSP02 service 00dd not found on device")
            }
            ack.complete(Unit)
        } catch (t: Throwable) {
            pendingConnect = null
            closeGattInternal()
            ack.completeExceptionally(t)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun resolveDeviceUnbonded(macAddress: String): BluetoothDevice {
        val adapter = bluetoothManager.adapter
            ?: throw IllegalStateException("Bluetooth adapter unavailable")
        val normalized = macAddress.uppercase()
        val scanner = adapter.bluetoothLeScanner

        if (scanner != null) {
            val foundDevice = CompletableDeferred<BluetoothDevice>()
            val cb = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    if (result.device.address.equals(normalized, ignoreCase = true)) {
                        foundDevice.complete(result.device)
                    }
                }

                override fun onScanFailed(errorCode: Int) {
                    foundDevice.completeExceptionally(
                        IllegalStateException("Pre-connect scan failed ($errorCode)")
                    )
                }
            }
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            scanner.startScan(null, settings, cb)
            try {
                return withTimeout(SCAN_BEFORE_CONNECT_MS) {
                    foundDevice.await()
                }
            } catch (_: Throwable) {
                // Fall through to adapter.getRemoteDevice if already cached by stack
            } finally {
                runCatching { scanner.stopScan(cb) }
            }
        }
        return adapter.getRemoteDevice(normalized)
    }

    @SuppressLint("MissingPermission")
    private suspend fun handleRead(uuid: UUID, ack: CompletableDeferred<ByteArray>) {
        try {
            val gatt = activeGatt ?: throw IllegalStateException("Not connected")
            val ch = findCharacteristic(gatt, uuid)
                ?: throw IllegalStateException("Characteristic $uuid missing")
            val deferred = CompletableDeferred<ByteArray>()
            pendingRead = deferred
            if (!gatt.readCharacteristic(ch)) {
                pendingRead = null
                throw IllegalStateException("readCharacteristic($uuid) rejected")
            }
            val result = withTimeout(GATT_OP_TIMEOUT_MS) { deferred.await() }
            ack.complete(result)
        } catch (t: Throwable) {
            pendingRead = null
            ack.completeExceptionally(t)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun handleWriteChunked(
        uuid: UUID,
        payload: ByteArray,
        chunkSize: Int,
        ack: CompletableDeferred<Unit>,
    ) {
        try {
            val gatt = activeGatt ?: throw IllegalStateException("Not connected")
            val ch = findCharacteristic(gatt, uuid)
                ?: throw IllegalStateException("Characteristic $uuid missing")

            var offset = 0
            while (offset < payload.size) {
                val end = min(offset + chunkSize, payload.size)
                val piece = payload.copyOfRange(offset, end)
                val deferred = CompletableDeferred<Unit>()
                pendingWrite = deferred

                val started = writeCharacteristicCompat(gatt, ch, piece)
                if (!started) {
                    pendingWrite = null
                    throw IllegalStateException("writeCharacteristic($uuid) failed at offset=$offset")
                }
                withTimeout(GATT_OP_TIMEOUT_MS) { deferred.await() }
                offset = end
                if (offset < payload.size) {
                    delay(15L)
                }
            }
            ack.complete(Unit)
        } catch (t: Throwable) {
            pendingWrite = null
            ack.completeExceptionally(t)
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun writeCharacteristicCompat(
        gatt: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        data: ByteArray,
    ): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(
                ch,
                data,
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
            ) == android.bluetooth.BluetoothStatusCodes.SUCCESS
        } else {
            ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            ch.value = data
            gatt.writeCharacteristic(ch)
        }
    }

    private fun findCharacteristic(gatt: BluetoothGatt, uuid: UUID): BluetoothGattCharacteristic? {
        for (service in gatt.services) {
            val ch = service.getCharacteristic(uuid)
            if (ch != null) return ch
        }
        return null
    }

    @SuppressLint("MissingPermission")
    private fun closeGattInternal() {
        val gatt = activeGatt
        activeGatt = null
        if (gatt != null) {
            runCatching { gatt.disconnect() }
            runCatching { gatt.close() }
        }
    }

    private suspend fun enqueueConnect(mac: String) {
        val ack = CompletableDeferred<Unit>()
        gattQueue.send(GattOp.Connect(mac, ack))
        ack.await()
    }

    private suspend fun enqueueReadAscii(uuid: UUID): String {
        val ack = CompletableDeferred<ByteArray>()
        gattQueue.send(GattOp.ReadChar(uuid, ack))
        return ack.await().toString(StandardCharsets.US_ASCII)
    }

    private suspend fun enqueueReadAsciiWithRetry(uuid: UUID): String {
        return try {
            enqueueReadAscii(uuid)
        } catch (firstErr: Throwable) {
            if (activeGatt == null) throw firstErr
            recordDiagnostic("Retry ${uuid.toString().substring(4, 8)}: ${firstErr.message}")
            delay(READ_RETRY_DELAY_MS)
            enqueueReadAscii(uuid)
        }
    }

    private fun recordDiagnostic(message: String) {
        val stamp = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))
        _lastDiagnosticError.value = "$stamp • $message"
    }

    private suspend fun enqueueWrite(uuid: UUID, payload: ByteArray) {
        val ack = CompletableDeferred<Unit>()
        gattQueue.send(GattOp.WriteChunked(uuid, payload, DEFAULT_CHUNK_BYTES, ack))
        ack.await()
    }

    private suspend fun enqueueClose() {
        val ack = CompletableDeferred<Unit>()
        gattQueue.send(GattOp.CloseGatt(ack))
        ack.await()
    }

    override fun startMonitoring(macAddress: String, securityKey: String) {
        val normalizedMac = macAddress.uppercase()
        if (monitorJob?.isActive == true && targetMac == normalizedMac && targetKey == securityKey) {
            return
        }
        targetMac = normalizedMac
        targetKey = securityKey
        monitorJob?.cancel()
        voltageFilter.reset()

        monitorJob = transportScope.launch {
            var backoffMs = INITIAL_BACKOFF_MS
            var pollCount = 0
            var awaitInitialSample = false
            while (isActive) {
                if (relayCommandActive) {
                    delay(200L)
                    continue
                }
                try {
                    if (activeGatt == null) {
                        if (System.currentTimeMillis() >= switchingUntilMs) {
                            _connectionState.value = TransportConnectionState.Connecting
                        }
                        currentConnectionEpoch++
                        enqueueConnect(normalizedMac)
                        activeModel = runCatching { enqueueReadAscii(UUID_DD01).trim() }.getOrNull()
                        val initialStatus = runCatching { enqueueReadAscii(UUID_DD03).trimNulls() }.getOrNull()
                        lastKnownStatusCode = initialStatus

                        val gapStart = activeGapStartMs
                        if (gapStart != null && System.currentTimeMillis() >= switchingUntilMs) {
                            val now = System.currentTimeMillis()
                            val gapDuration = now - gapStart
                            if (gapLoggedToEvents || gapDuration >= GAP_EVENT_DEBOUNCE_MS) {
                                if (!gapLoggedToEvents) {
                                    onGapEvent(
                                        "GAP_START",
                                        activeGapReason ?: "BLE connection lost",
                                        gapStart,
                                    )
                                }
                                onGapEvent(
                                    "GAP_END",
                                    "Reconnected after ${gapDuration / 1000L}s",
                                    now,
                                )
                            }
                            activeGapStartMs = null
                            activeGapReason = null
                            gapLoggedToEvents = false
                        }
                        wasConnectedForGapTracking = true
                        if (!relayCommandActive) {
                            switchingUntilMs = 0L
                        }
                        backoffMs = INITIAL_BACKOFF_MS
                        pollCount = 0
                        awaitInitialSample = true
                    }

                    if (relayCommandActive) {
                        delay(200L)
                        continue
                    }

                    val epoch = currentConnectionEpoch
                    val dd04 = enqueueReadAsciiWithRetry(UUID_DD04)
                    val dd02 = enqueueReadAsciiWithRetry(UUID_DD02).trim()
                    val dd03 = if (pollCount % STATUS_POLL_EVERY_N == 0 || lastKnownStatusCode == null) {
                        runCatching { enqueueReadAsciiWithRetry(UUID_DD03).trimNulls() }
                            .getOrNull()
                            ?.also { lastKnownStatusCode = it }
                            ?: lastKnownStatusCode
                    } else {
                        lastKnownStatusCode
                    }
                    pollCount++

                    val relayOn = when (dd02) {
                        "1" -> true
                        "0" -> false
                        else -> null
                    }
                    val nowMs = System.currentTimeMillis()
                    val parsed = TelemetryParser.parseDd04(
                        rawString = dd04,
                        voltageFilter = voltageFilter,
                        calibration = calibrationProvider(),
                        relayKnownOn = relayOn,
                        nowMs = nowMs,
                    )

                    if (awaitInitialSample && parsed == null && relayOn == null) {
                        throw IllegalStateException("Initial plug telemetry unreadable")
                    }

                    if (parsed != null) {
                        val effectiveRelay = relayOn ?: parsed.relayActiveTelemetry
                        val reading = LiveTelemetryReading(
                            timestampUtcMs = nowMs,
                            relayOn = effectiveRelay,
                            rawWatts = parsed.rawWatts,
                            calibratedWatts = parsed.calibratedWatts,
                            voltageVolts = parsed.voltageVolts,
                            currentAmps = parsed.currentAmps,
                            statusCode = dd03,
                            modelString = activeModel,
                            rawVoltageVolts = parsed.rawVoltageVolts,
                            connectionEpoch = epoch,
                        )
                        _liveReading.value = reading
                        awaitInitialSample = false
                        onSampleObserved(reading)
                    } else if (awaitInitialSample && relayOn != null) {
                        val fallbackReading = LiveTelemetryReading(
                            timestampUtcMs = nowMs,
                            relayOn = relayOn,
                            rawWatts = 0.0,
                            calibratedWatts = 0.0,
                            voltageVolts = null,
                            currentAmps = 0.0,
                            statusCode = dd03,
                            modelString = activeModel,
                            rawVoltageVolts = 0.0,
                            connectionEpoch = epoch,
                        )
                        _liveReading.value = fallbackReading
                        awaitInitialSample = false
                    }

                    if (System.currentTimeMillis() >= switchingUntilMs && !awaitInitialSample) {
                        _connectionState.value = TransportConnectionState.Connected(
                            plugName = activeDeviceName,
                            model = activeModel,
                            statusCode = dd03,
                            connectionEpoch = epoch,
                        )
                    }

                    delay(POLL_INTERVAL_MS)
                } catch (t: Throwable) {
                    if (!isActive) break
                    awaitInitialSample = false
                    val rawMsg = t.message ?: "BLE connection lost"
                    recordDiagnostic(rawMsg)
                    val inGrace = System.currentTimeMillis() < switchingUntilMs
                    enqueueClose()
                    if (inGrace) {
                        _connectionState.value = TransportConnectionState.Switching(switchingTargetRelay)
                        delay(GRACE_RECONNECT_RETRY_MS)
                    } else {
                        currentConnectionEpoch++
                        val now = System.currentTimeMillis()
                        if (wasConnectedForGapTracking) {
                            wasConnectedForGapTracking = false
                            activeGapStartMs = now
                            activeGapReason = rawMsg
                            gapLoggedToEvents = false
                            onGapAccountingReset()
                        } else {
                            val gapStart = activeGapStartMs
                            if (gapStart != null && !gapLoggedToEvents && (now - gapStart) >= GAP_EVENT_DEBOUNCE_MS) {
                                gapLoggedToEvents = true
                                onGapEvent("GAP_START", activeGapReason ?: rawMsg, gapStart)
                            }
                        }
                        _connectionState.value = TransportConnectionState.Disconnected(rawMsg)
                        delay(backoffMs)
                        backoffMs = min(backoffMs * 2, MAX_BACKOFF_MS)
                    }
                }
            }
        }
    }

    override suspend fun stopMonitoring() {
        monitorJob?.cancel()
        monitorJob = null
        wasConnectedForGapTracking = false
        activeGapStartMs = null
        activeGapReason = null
        gapLoggedToEvents = false
        switchingUntilMs = 0L
        currentConnectionEpoch++
        voltageFilter.reset()
        enqueueClose()
        _liveReading.value = null
        _connectionState.value = TransportConnectionState.Idle
    }

    override suspend fun setRelay(on: Boolean): RelayCommandResult = relayCommandMutex.withLock {
        val key = targetKey
            ?: return@withLock RelayCommandResult.Failed("Plug securityKey not configured.")
        val mac = targetMac
            ?: return@withLock RelayCommandResult.Failed("Plug MAC not configured.")

        relayCommandActive = true
        switchingTargetRelay = on
        switchingUntilMs = System.currentTimeMillis() + SWITCH_GRACE_WINDOW_MS
        _connectionState.value = TransportConnectionState.Switching(on)

        return@withLock try {
            val frame = PlugCrypto.buildRelayFrame(on, key)
            runCatching {
                enqueueWrite(UUID_DD02, frame)
            }.onFailure { err ->
                recordDiagnostic("dd02 write drop: ${err.message}")
                enqueueClose()
            }

            delay(900L)
            val dd02 = try {
                if (activeGatt == null) {
                    currentConnectionEpoch++
                    enqueueConnect(mac)
                }
                enqueueReadAscii(UUID_DD02).trim()
            } catch (readErr: Throwable) {
                recordDiagnostic("dd02 confirm retry: ${readErr.message}")
                enqueueClose()
                delay(1_200L)
                currentConnectionEpoch++
                enqueueConnect(mac)
                enqueueReadAscii(UUID_DD02).trim()
            }

            val confirmedOn = when (dd02) {
                "1" -> true
                "0" -> false
                else -> null
            }
            switchingUntilMs = 0L

            if (confirmedOn == null) {
                recordDiagnostic("Unexpected dd02 confirmation='$dd02'")
                RelayCommandResult.Failed(
                    message = "Unexpected relay state response '$dd02'",
                    observedRelayOn = null,
                )
            } else {
                val epoch = currentConnectionEpoch
                val nowMs = System.currentTimeMillis()
                val rawDd04 = runCatching { enqueueReadAsciiWithRetry(UUID_DD04) }.getOrNull()
                val parsed = rawDd04?.let {
                    TelemetryParser.parseDd04(
                        rawString = it,
                        voltageFilter = voltageFilter,
                        calibration = calibrationProvider(),
                        relayKnownOn = confirmedOn,
                        nowMs = nowMs,
                    )
                }
                if (parsed != null) {
                    val refreshed = LiveTelemetryReading(
                        timestampUtcMs = nowMs,
                        relayOn = confirmedOn,
                        rawWatts = parsed.rawWatts,
                        calibratedWatts = parsed.calibratedWatts,
                        voltageVolts = parsed.voltageVolts,
                        currentAmps = parsed.currentAmps,
                        statusCode = lastKnownStatusCode,
                        modelString = activeModel,
                        rawVoltageVolts = parsed.rawVoltageVolts,
                        connectionEpoch = epoch,
                    )
                    _liveReading.value = refreshed
                } else {
                    val prev = _liveReading.value
                    _liveReading.value = LiveTelemetryReading(
                        timestampUtcMs = nowMs,
                        relayOn = confirmedOn,
                        rawWatts = if (confirmedOn) (prev?.rawWatts ?: 0.0) else 0.0,
                        calibratedWatts = if (confirmedOn) (prev?.calibratedWatts ?: 0.0) else 0.0,
                        voltageVolts = prev?.voltageVolts,
                        currentAmps = if (confirmedOn) (prev?.currentAmps ?: 0.0) else 0.0,
                        statusCode = lastKnownStatusCode,
                        modelString = activeModel,
                        rawVoltageVolts = prev?.rawVoltageVolts ?: 0.0,
                        connectionEpoch = epoch,
                    )
                }

                if (activeGatt != null) {
                    _connectionState.value = TransportConnectionState.Connected(
                        plugName = activeDeviceName,
                        model = activeModel,
                        statusCode = lastKnownStatusCode,
                        connectionEpoch = epoch,
                    )
                }
                onGapEvent(
                    if (confirmedOn) "RELAY_ON" else "RELAY_OFF",
                    "Confirmed dd02=$dd02 (requested=${if (on) "1" else "0"})",
                    nowMs,
                )
                if (confirmedOn == on) {
                    RelayCommandResult.Confirmed(confirmedOn)
                } else {
                    recordDiagnostic("Relay mismatch: requested=$on, observed=$confirmedOn")
                    RelayCommandResult.StateMismatch(requestedOn = on, observedRelayOn = confirmedOn)
                }
            }
        } catch (t: Throwable) {
            recordDiagnostic("setRelay failed: ${t.message}")
            switchingUntilMs = 0L
            if (activeGatt == null) {
                currentConnectionEpoch++
                _connectionState.value = TransportConnectionState.Disconnected(t.message)
            }
            RelayCommandResult.Failed(
                message = t.message ?: "Relay command failed",
                timedOut = t is kotlinx.coroutines.TimeoutCancellationException,
                observedRelayOn = null,
                cause = t,
            )
        } finally {
            relayCommandActive = false
        }
    }

    override suspend fun testConnection(macAddress: String): Result<String?> {
        return try {
            val wasMonitoring = monitorJob?.isActive == true
            if (wasMonitoring) stopMonitoring()
            enqueueConnect(macAddress.uppercase())
            val model = enqueueReadAscii(UUID_DD01).trim()
            val status = enqueueReadAscii(UUID_DD03).trimNulls()
            enqueueClose()
            Result.success("$model ($status)")
        } catch (t: Throwable) {
            runCatching { enqueueClose() }
            Result.failure(t)
        }
    }

    override suspend fun provision(
        macAddress: String,
        ssid: String,
        password: String,
        securityKey: String,
        onProgress: (String) -> Unit,
    ): ProvisionResult {
        if (ssid.isBlank()) return ProvisionResult.Failure("2.4 GHz Wi-Fi SSID cannot be blank.")
        if (!PlugCrypto.isValidSecurityKey(securityKey)) {
            return ProvisionResult.Failure("securityKey must be 1..16 UTF-8 bytes.")
        }

        val normalizedMac = macAddress.uppercase()
        stopMonitoring()

        return try {
            onProgress("Connecting to $normalizedMac...")
            enqueueConnect(normalizedMac)
            val model = runCatching { enqueueReadAscii(UUID_DD01).trim() }.getOrNull()
            val statusBefore = enqueueReadAscii(UUID_DD03).trimNulls()

            if (statusBefore != "S_01") {
                enqueueClose()
                return ProvisionResult.Failure(
                    "Plug status is '$statusBefore' (not S_01). Hold the physical button ~10s until the LED blinks rapidly."
                )
            }

            onProgress("Sending Wi-Fi & random securityKey over ee01...")
            val frame = PlugCrypto.buildProvisionFrame(ssid, password, securityKey)
            runCatching { enqueueWrite(UUID_EE01, frame) }
            enqueueClose()

            onProgress("Waiting for plug reboot & 2.4 GHz Wi-Fi join (~15–25s)...")
            delay(10_000L)

            val deadline = System.currentTimeMillis() + 25_000L
            var lastStatus = ""
            while (System.currentTimeMillis() < deadline) {
                try {
                    enqueueConnect(normalizedMac)
                    while (System.currentTimeMillis() < deadline) {
                        val st = enqueueReadAscii(UUID_DD03).trimNulls()
                        lastStatus = st
                        when (st) {
                            "E_05", "S_06" -> {
                                val finalModel = runCatching { enqueueReadAscii(UUID_DD01).trim() }.getOrNull() ?: model
                                enqueueClose()
                                return ProvisionResult.Success(finalStatusCode = st, model = finalModel)
                            }
                            "S_01", "E_02" -> {
                                enqueueClose()
                                return ProvisionResult.Failure(
                                    "Wi-Fi join failed (status=$st). Check that '$ssid' is a 2.4 GHz network and the password is correct."
                                )
                            }
                        }
                        delay(1500L)
                    }
                } catch (_: Throwable) {
                    enqueueClose()
                    delay(2000L)
                }
            }

            enqueueClose()
            ProvisionResult.Failure(
                "Timed out waiting for Wi-Fi join to settle (last status='$lastStatus')."
            )
        } catch (t: Throwable) {
            runCatching { enqueueClose() }
            ProvisionResult.Failure(t.message ?: "Provisioning failed")
        }
    }

    private fun String.trimNulls(): String = trim('\u0000', '\r', '\n', ' ')

    companion object {
        val UUID_SERVICE_DD: UUID = UUID.fromString("000000dd-0000-1000-8000-00805f9b34fb")
        val UUID_DD01: UUID = UUID.fromString("0000dd01-0000-1000-8000-00805f9b34fb")
        val UUID_DD02: UUID = UUID.fromString("0000dd02-0000-1000-8000-00805f9b34fb")
        val UUID_DD03: UUID = UUID.fromString("0000dd03-0000-1000-8000-00805f9b34fb")
        val UUID_DD04: UUID = UUID.fromString("0000dd04-0000-1000-8000-00805f9b34fb")
        val UUID_EE01: UUID = UUID.fromString("0000ee01-0000-1000-8000-00805f9b34fb")

        const val DEFAULT_CHUNK_BYTES = 20
        const val POLL_INTERVAL_MS = 1500L
        const val CONNECT_TIMEOUT_MS = 12_000L
        const val SCAN_BEFORE_CONNECT_MS = 4_000L
        const val GATT_OP_TIMEOUT_MS = 4_000L
        const val READ_RETRY_DELAY_MS = 150L
        const val STATUS_POLL_EVERY_N = 10
        const val GAP_EVENT_DEBOUNCE_MS = 15_000L
        const val SWITCH_GRACE_WINDOW_MS = 4_500L
        const val GRACE_RECONNECT_RETRY_MS = 500L
        const val INITIAL_BACKOFF_MS = 2_000L
        const val MAX_BACKOFF_MS = 15_000L
    }
}
