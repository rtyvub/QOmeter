package com.qometer.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.qometer.QOmeterApp
import com.qometer.ble.DiscoveredPlug
import com.qometer.ble.LiveTelemetryReading
import com.qometer.ble.PlugCrypto
import com.qometer.ble.ProvisionResult
import com.qometer.ble.RelayCommandResult
import com.qometer.ble.TransportConnectionState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import com.qometer.data.SecurePlugState
import com.qometer.data.TelemetryRepository
import com.qometer.data.db.DailyStatEntity
import com.qometer.data.db.HourlyStatEntity
import com.qometer.data.db.PlugEventEntity
import com.qometer.domain.CalibrationConfig
import com.qometer.domain.ElectricalMath
import com.qometer.domain.SafetyConfig
import com.qometer.domain.SafetyRuntimeState
import com.qometer.domain.SessionBenchmarkRecord
import com.qometer.domain.SlabBreakdownRow
import com.qometer.domain.TariffCalculator
import com.qometer.domain.TariffConfig
import com.qometer.domain.TariffPresetId
import com.qometer.service.PlugMonitorService
import com.qometer.ui.theme.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

enum class MainTab(val label: String) {
    LIVE("Live"),
    HISTORY("History"),
    SAFETY("Safety"),
    SETUP("Setup"),
}

enum class LiveWindow(val label: String, val maxSamples: Int, val durationMs: Long) {
    M2("2m", 80, 120_000L),
    M10("10m", 400, 600_000L),
    M30("30m", 1200, 1_800_000L),
}

enum class HistoryRange(val label: String) {
    DAY("Day"),
    WEEK("Week"),
    MONTH("Month"),
}

data class SetupUiState(
    val isScanning: Boolean = false,
    val discoveredPlugs: List<DiscoveredPlug> = emptyList(),
    val scanError: String? = null,
    val isWorking: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

data class LiveSamplePoint(
    val timestampUtcMs: Long,
    val watts: Double,
)

data class LiveUiState(
    val plugConfig: SecurePlugState = SecurePlugState(),
    val connectionState: TransportConnectionState = TransportConnectionState.Idle,
    val liveReading: LiveTelemetryReading? = null,
    val powerFactor: Double? = null,
    val todayStat: DailyStatEntity? = null,
    val cycleKwh: Double = 0.0,
    val cycleCostInr: Double = 0.0,
    val projectedMonthlyInr: Double = 0.0,
    val liveInrPerHour: Double = 0.0,
    val marginalRateInr: Double = 5.50,
    val todayCostInr: Double = 0.0,
    val liveWindow: LiveWindow = LiveWindow.M2,
    val recentSamples: List<LiveSamplePoint> = emptyList(),
    val actionError: String? = null,
    val activeSession: SessionBenchmarkRecord? = null,
    val lastCompletedSession: SessionBenchmarkRecord? = null,
)

data class HistoryUiState(
    val range: HistoryRange = HistoryRange.DAY,
    val todayHours: List<HourlyStatEntity> = emptyList(),
    val weekDays: List<DailyStatEntity> = emptyList(),
    val monthDays: List<DailyStatEntity> = emptyList(),
    val cycleKwh: Double = 0.0,
    val tariffConfig: TariffConfig = TariffConfig(),
    val slabBreakdown: List<SlabBreakdownRow> = emptyList(),
    val recentEvents: List<PlugEventEntity> = emptyList(),
    val exportMessage: String? = null,
    val allTimePeakWatts: Double = 0.0,
    val streakDays: Int = 0,
    val todayMinVoltage: Double? = null,
    val todayMaxVoltage: Double? = null,
    val todayCostInr: Double = 0.0,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as QOmeterApp
    private val store = app.securePlugStore
    private val transport = app.bleTransport
    private val scanner = app.bleScanner
    private val repo = app.telemetryRepository
    private val safetyMonitor = app.safetyMonitor

    private var scanJob: Job? = null

    private val _selectedTab = MutableStateFlow(MainTab.SETUP)
    val selectedTab: StateFlow<MainTab> = _selectedTab.asStateFlow()

    private val _setupState = MutableStateFlow(SetupUiState())
    val setupState: StateFlow<SetupUiState> = _setupState.asStateFlow()

    private val _liveWindow = MutableStateFlow(LiveWindow.M2)
    private val _historyRange = MutableStateFlow(HistoryRange.DAY)
    private val _actionError = MutableStateFlow<String?>(null)
    private val _exportMessage = MutableStateFlow<String?>(null)
    private val _liveSeries = MutableStateFlow<List<LiveSamplePoint>>(emptyList())
    private val _relayConfirmedEvent = MutableSharedFlow<Boolean>(extraBufferCapacity = 4)
    val relayConfirmedEvent = _relayConfirmedEvent.asSharedFlow()

    val configState: StateFlow<SecurePlugState> = store.state.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = SecurePlugState(),
    )

    private val _bleReadyAndActive = MutableStateFlow(false)
    val isMonitorServiceRunning: StateFlow<Boolean> = PlugMonitorService.isRunning

    val safetyRuntimeState: StateFlow<SafetyRuntimeState> = safetyMonitor.runtimeState
    val lastDiagnosticError: StateFlow<String?> = transport.lastDiagnosticError

    private var hasResolvedInitialTab = false
    private var lastActionErrorAtMs: Long = 0L

    init {
        viewModelScope.launch {
            val initial = store.state.first()
            if (!hasResolvedInitialTab) {
                hasResolvedInitialTab = true
                _selectedTab.value = if (initial.isConfigured) MainTab.LIVE else MainTab.SETUP
            }
        }

        // Reactive monitoring coordinator: restores BLE polling + background service once DataStore loads.
        viewModelScope.launch {
            combine(
                _bleReadyAndActive,
                store.state.map { cfg ->
                    Triple(cfg.plugMac, cfg.securityKey, cfg.safety.backgroundMonitoringEnabled)
                }.distinctUntilChanged(),
            ) { active, creds ->
                active to creds
            }.collect { (active, creds) ->
                val (mac, key, bgEnabled) = creds
                if (active && !mac.isNullOrBlank() && !key.isNullOrBlank()) {
                    repo.refreshTodayKeyIfNeeded()
                    transport.startMonitoring(mac, key)
                    if (bgEnabled) {
                        PlugMonitorService.start(app)
                    }
                }
            }
        }

        // One-shot seed of rolling chart from Room so samples table is not continuously queried.
        viewModelScope.launch {
            val dbSamples = withContext(Dispatchers.IO) { repo.getRecentSamplesOnce(1200) }
            if (_liveSeries.value.isEmpty() && dbSamples.isNotEmpty()) {
                _liveSeries.value = dbSamples.asReversed().map {
                    LiveSamplePoint(it.timestampUtcMs, it.calibratedWatts)
                }
            }
        }

        viewModelScope.launch {
            transport.liveReading.collect { reading ->
                if (reading != null) {
                    val lastTs = _liveSeries.value.lastOrNull()?.timestampUtcMs
                    if (lastTs == null || reading.timestampUtcMs > lastTs) {
                        _liveSeries.value = (
                            _liveSeries.value + LiveSamplePoint(reading.timestampUtcMs, reading.calibratedWatts)
                        ).takeLast(1200)
                    }
                    if (_actionError.value != null && reading.timestampUtcMs > lastActionErrorAtMs) {
                        _actionError.value = null
                    }
                }
            }
        }
    }

    val liveUiState: StateFlow<LiveUiState> = combine(
        store.state,
        transport.connectionState,
        transport.liveReading,
        repo.observeTodayStat(),
        repo.observeDailyHistory(31),
    ) { cfg, conn, reading, today, monthDays ->
        val tariff = cfg.tariff
        val watts = reading?.calibratedWatts ?: 0.0
        val pf = if (reading != null) {
            // Compute PF from unscaled raw watts so wattage calibration gain does not distort PF.
            ElectricalMath.computePowerFactor(
                watts = reading.rawWatts,
                voltageVolts = reading.voltageVolts,
                currentAmps = reading.currentAmps,
            )
        } else {
            null
        }

        val cycleStartKey = TelemetryRepository.cycleStartDayKey(tariff.billingCycleResetDay)
        val todayKey = TelemetryRepository.todayKey()
        val cycleDays = monthDays.filter { it.dayKey >= cycleStartKey }
        val priorCycleKwh = cycleDays.filter { it.dayKey < todayKey }.sumOf { it.totalWh } / 1000.0
        val todayKwh = (today?.totalWh ?: 0.0) / 1000.0
        val cycleKwh = priorCycleKwh + todayKwh
        val cycleMonitoredSec = cycleDays.sumOf { it.monitoredSeconds }

        val cycleEnergyCost = TariffCalculator.energyCostInr(cycleKwh, tariff)
        val cycleTotalCost = cycleEnergyCost + TariffCalculator.monthlyFixedChargeInr(tariff)
        val todayCost = TariffCalculator.periodEnergyCostInr(priorCycleKwh, todayKwh, tariff)

        val liveRate = TariffCalculator.liveInrPerHour(watts, cycleKwh, tariff)
        val marginal = TariffCalculator.currentMarginalRateInr(cycleKwh, tariff)

        val projectedMonth = when {
            cycleMonitoredSec >= 300L -> {
                val estMonthKwh = cycleKwh * (30.0 * 86_400.0 / cycleMonitoredSec.toDouble())
                TariffCalculator.energyCostInr(estMonthKwh, tariff) +
                    TariffCalculator.monthlyFixedChargeInr(tariff)
            }
            reading != null && reading.calibratedWatts > 0.0 -> {
                val estMonthKwh = (reading.calibratedWatts / 1000.0) * 24.0 * 30.0
                TariffCalculator.energyCostInr(estMonthKwh, tariff) +
                    TariffCalculator.monthlyFixedChargeInr(tariff)
            }
            else -> TariffCalculator.monthlyFixedChargeInr(tariff)
        }

        LiveUiState(
            plugConfig = cfg,
            connectionState = conn,
            liveReading = reading,
            powerFactor = pf,
            todayStat = today,
            cycleKwh = cycleKwh,
            cycleCostInr = cycleTotalCost,
            projectedMonthlyInr = projectedMonth,
            liveInrPerHour = liveRate,
            marginalRateInr = marginal,
            todayCostInr = todayCost,
            lastCompletedSession = cfg.lastCompletedSession,
        )
    }.combine(_liveWindow) { state, window ->
        state.copy(liveWindow = window)
    }.combine(_liveSeries) { state, series ->
        val cutoff = (series.lastOrNull()?.timestampUtcMs ?: System.currentTimeMillis()) - state.liveWindow.durationMs
        state.copy(
            recentSamples = series.filter { it.timestampUtcMs >= cutoff }.takeLast(state.liveWindow.maxSamples)
        )
    }.combine(_actionError) { state, err ->
        state.copy(actionError = err)
    }.combine(repo.liveActiveSession) { state, active ->
        state.copy(activeSession = active ?: state.plugConfig.activeSession)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = LiveUiState(),
    )

    val historyUiState: StateFlow<HistoryUiState> = combine(
        _historyRange,
        repo.observeTodayHours(),
        repo.observeDailyHistory(7),
        repo.observeDailyHistory(31),
        store.state,
    ) { range, hours, week, month, cfg ->
        val cycleStartKey = TelemetryRepository.cycleStartDayKey(cfg.tariff.billingCycleResetDay)
        val todayKey = TelemetryRepository.todayKey()
        val cycleDays = month.filter { it.dayKey >= cycleStartKey }
        val priorCycleKwh = cycleDays.filter { it.dayKey < todayKey }.sumOf { it.totalWh } / 1000.0
        val todayKwh = (cycleDays.firstOrNull { it.dayKey == todayKey }?.totalWh ?: 0.0) / 1000.0
        val cycleKwh = priorCycleKwh + todayKwh
        val todayCostInr = TariffCalculator.periodEnergyCostInr(priorCycleKwh, todayKwh, cfg.tariff)
        HistoryUiState(
            range = range,
            todayHours = hours,
            weekDays = week,
            monthDays = month,
            cycleKwh = cycleKwh,
            tariffConfig = cfg.tariff,
            slabBreakdown = TariffCalculator.slabBreakdown(cycleKwh, cfg.tariff),
            todayCostInr = todayCostInr,
        )
    }.combine(repo.observeRecentEvents(25)) { state, events ->
        state.copy(recentEvents = events)
    }.combine(_exportMessage) { state, msg ->
        state.copy(exportMessage = msg)
    }.combine(repo.observeAllTimePeakWatts()) { state, peak ->
        state.copy(allTimePeakWatts = peak)
    }.combine(repo.observeLoggedDaysDesc()) { state, loggedDays ->
        state.copy(streakDays = TelemetryRepository.computeStreakDays(loggedDays.map { it.dayKey }))
    }.combine(repo.observeTodayStat()) { state, today ->
        state.copy(
            todayMinVoltage = today?.minVoltageVolts,
            todayMaxVoltage = today?.maxVoltageVolts,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = HistoryUiState(),
    )

    fun selectTab(tab: MainTab) {
        _selectedTab.value = tab
    }

    fun selectLiveWindow(window: LiveWindow) {
        _liveWindow.value = window
    }

    fun selectHistoryRange(range: HistoryRange) {
        _historyRange.value = range
    }

    fun onPermissionsReadyAndActive() {
        _bleReadyAndActive.value = true
        repo.refreshTodayKeyIfNeeded()
    }

    fun refreshDayRollover() {
        repo.refreshTodayKeyIfNeeded()
    }

    fun onAppBackgrounded() {
        _bleReadyAndActive.value = false
        viewModelScope.launch {
            repo.flushPendingSamples()
            if (!configState.value.safety.backgroundMonitoringEnabled) {
                transport.stopMonitoring()
            }
        }
    }

    fun startBleScan() {
        scanJob?.cancel()
        _setupState.value = _setupState.value.copy(
            isScanning = true,
            scanError = null,
            discoveredPlugs = emptyList(),
        )
        scanJob = viewModelScope.launch {
            scanner.scanQuboPlugs()
                .catch { err ->
                    _setupState.value = _setupState.value.copy(
                        isScanning = false,
                        scanError = err.message ?: "Scan error",
                    )
                }
                .collect { plugs ->
                    _setupState.value = _setupState.value.copy(discoveredPlugs = plugs)
                }
            _setupState.value = _setupState.value.copy(isScanning = false)
        }
    }

    fun stopBleScan() {
        scanJob?.cancel()
        scanJob = null
        _setupState.value = _setupState.value.copy(isScanning = false)
    }

    fun importExistingPlug(
        macAddress: String,
        plugName: String?,
        securityKey: String,
        clearPreviousHistory: Boolean = false,
    ) {
        val trimmedMac = macAddress.trim().uppercase()
        val trimmedKey = securityKey.trim()
        if (!MAC_REGEX.matches(trimmedMac)) {
            _setupState.value = _setupState.value.copy(
                errorMessage = "Enter a valid MAC address like AA:BB:CC:DD:EE:FF."
            )
            return
        }
        if (!PlugCrypto.isValidSecurityKey(trimmedKey)) {
            _setupState.value = _setupState.value.copy(
                errorMessage = "Security key must be 1–16 characters (UTF-8)."
            )
            return
        }

        stopBleScan()
        viewModelScope.launch {
            _setupState.value = _setupState.value.copy(
                isWorking = true,
                errorMessage = null,
                statusMessage = "Verifying BLE link to $trimmedMac...",
            )
            transport.testConnection(trimmedMac).onSuccess { modelInfo ->
                if (clearPreviousHistory) {
                    repo.clearAllHistory()
                    _liveSeries.value = emptyList()
                }
                store.savePlugCredentials(
                    mac = trimmedMac,
                    name = plugName,
                    securityKey = trimmedKey,
                    model = modelInfo,
                )
                repo.recordEvent("IMPORTED", "Imported $trimmedMac ($modelInfo)")
                _setupState.value = _setupState.value.copy(
                    isWorking = false,
                    statusMessage = "Connected ($modelInfo)",
                )
                _selectedTab.value = MainTab.LIVE
                transport.startMonitoring(trimmedMac, trimmedKey)
            }.onFailure { err ->
                _setupState.value = _setupState.value.copy(
                    isWorking = false,
                    statusMessage = null,
                    errorMessage = err.message ?: "Failed to connect to $trimmedMac",
                )
            }
        }
    }

    fun provisionNewKey(
        macAddress: String,
        plugName: String?,
        ssid: String,
        password: String,
        securityKey: String,
        clearPreviousHistory: Boolean = false,
    ) {
        val trimmedMac = macAddress.trim().uppercase()
        if (!MAC_REGEX.matches(trimmedMac)) {
            _setupState.value = _setupState.value.copy(
                errorMessage = "Enter or select a valid plug MAC address."
            )
            return
        }
        stopBleScan()
        viewModelScope.launch {
            _setupState.value = _setupState.value.copy(
                isWorking = true,
                errorMessage = null,
                statusMessage = "Starting provisioning...",
            )
            when (
                val result = transport.provision(
                    macAddress = trimmedMac,
                    ssid = ssid.trim(),
                    password = password,
                    securityKey = securityKey,
                    onProgress = { msg ->
                        _setupState.value = _setupState.value.copy(statusMessage = msg)
                    },
                )
            ) {
                is ProvisionResult.Success -> {
                    if (clearPreviousHistory) {
                        repo.clearAllHistory()
                        _liveSeries.value = emptyList()
                    }
                    store.savePlugCredentials(
                        mac = trimmedMac,
                        name = plugName,
                        securityKey = securityKey,
                        model = result.model,
                    )
                    repo.recordEvent(
                        "PROVISIONED",
                        "Provisioned $trimmedMac (${result.finalStatusCode})",
                    )
                    _setupState.value = _setupState.value.copy(
                        isWorking = false,
                        statusMessage = "Provisioned cleanly (${result.finalStatusCode})",
                    )
                    _selectedTab.value = MainTab.LIVE
                    transport.startMonitoring(trimmedMac, securityKey)
                }

                is ProvisionResult.Failure -> {
                    _setupState.value = _setupState.value.copy(
                        isWorking = false,
                        statusMessage = null,
                        errorMessage = result.message,
                    )
                }
            }
        }
    }

    fun toggleRelay(targetOn: Boolean) {
        _actionError.value = null
        viewModelScope.launch {
            when (val result = transport.setRelay(targetOn)) {
                is RelayCommandResult.Confirmed -> {
                    if (result.relayOn == targetOn) {
                        _relayConfirmedEvent.tryEmit(result.relayOn)
                    } else {
                        lastActionErrorAtMs = System.currentTimeMillis()
                        _actionError.value = "Relay stayed ${if (result.relayOn) "ON" else "OFF"} instead of switching."
                    }
                }
                is RelayCommandResult.StateMismatch -> {
                    lastActionErrorAtMs = System.currentTimeMillis()
                    val actual = when (result.observedRelayOn) {
                        true -> "ON"
                        false -> "OFF"
                        null -> "unknown"
                    }
                    _actionError.value = "Relay did not switch as requested (observed $actual)."
                }
                is RelayCommandResult.Failed -> {
                    delay(1_200L)
                    lastActionErrorAtMs = System.currentTimeMillis()
                    _actionError.value = humanizeBleError(result.message)
                }
            }
        }
    }

    fun toggleRelayLock(enabled: Boolean) {
        updateSafety { it.copy(toggleLockEnabled = enabled) }
    }

    fun startBenchmarkSession(label: String) {
        viewModelScope.launch {
            repo.startSession(label)
        }
    }

    fun stopBenchmarkSession() {
        viewModelScope.launch {
            repo.stopSession()
        }
    }

    fun clearCompletedSession() {
        viewModelScope.launch {
            repo.clearCompletedSession()
        }
    }

    fun clearActionError() {
        _actionError.value = null
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            store.updateThemeMode(mode)
        }
    }

    fun updatePlugLabel(label: String) {
        viewModelScope.launch {
            store.updatePlugLabel(label)
        }
    }

    fun selectTariffPreset(presetId: TariffPresetId) {
        viewModelScope.launch {
            store.updateTariff { current ->
                TariffConfig.forPreset(presetId).copy(
                    billingCycleResetDay = current.billingCycleResetDay,
                    householdBaselineKwh = current.householdBaselineKwh,
                    includeFixedCharge = current.includeFixedCharge,
                    contractedKw = current.contractedKw,
                )
            }
        }
    }

    fun updateTariffDetails(
        flatRateInr: Double? = null,
        resetDay: Int? = null,
        baselineKwh: Double? = null,
        dutyPercent: Double? = null,
        includeFixed: Boolean? = null,
        contractedKw: Double? = null,
    ) {
        viewModelScope.launch {
            store.updateTariff { cur ->
                cur.copy(
                    flatRateInr = flatRateInr ?: cur.flatRateInr,
                    billingCycleResetDay = (resetDay ?: cur.billingCycleResetDay).coerceIn(1, 28),
                    householdBaselineKwh = (baselineKwh ?: cur.householdBaselineKwh).coerceAtLeast(0.0),
                    electricityDutyPercent = (dutyPercent ?: cur.electricityDutyPercent).coerceIn(0.0, 50.0),
                    includeFixedCharge = includeFixed ?: cur.includeFixedCharge,
                    contractedKw = (contractedKw ?: cur.contractedKw).coerceIn(0.1, 50.0),
                )
            }
        }
    }

    fun previewCalibrationGain(knownWatts: Double): Double? {
        val rawW = transport.liveReading.value?.rawWatts ?: return null
        val zeroOffset = configState.value.calibration.zeroOffsetWatts
        val netRaw = rawW - zeroOffset
        if (knownWatts <= 0.0 || netRaw <= 0.5) return null
        return (knownWatts / netRaw).coerceIn(0.5, 2.0)
    }

    fun captureZeroOffsetFromLive() {
        val rawW = transport.liveReading.value?.rawWatts ?: return
        viewModelScope.launch {
            store.updateCalibration { cur ->
                cur.copy(zeroOffsetWatts = rawW.coerceIn(0.0, 15.0))
            }
        }
    }

    fun calibrateWithKnownLoad(knownWatts: Double, approvedGain: Double? = null) {
        val reading = transport.liveReading.value ?: return
        val readingAgeMs = System.currentTimeMillis() - reading.timestampUtcMs
        if (readingAgeMs > 15_000L) return
        val targetGain = approvedGain ?: run {
            val zeroOffset = configState.value.calibration.zeroOffsetWatts
            val netRaw = reading.rawWatts - zeroOffset
            if (knownWatts <= 0.0 || netRaw <= 0.5) return
            (knownWatts / netRaw).coerceIn(0.5, 2.0)
        }
        viewModelScope.launch {
            store.updateCalibration { cur ->
                cur.copy(gainMultiplier = targetGain.coerceIn(0.5, 2.0))
            }
        }
    }

    fun resetCalibration() {
        viewModelScope.launch {
            store.updateCalibration { CalibrationConfig() }
        }
    }

    fun updateSafety(transform: (SafetyConfig) -> SafetyConfig) {
        viewModelScope.launch {
            store.updateSafety(transform)
        }
    }

    fun startCountdownTimer(minutes: Int) {
        if (minutes <= 0) return
        val endMs = System.currentTimeMillis() + minutes * 60_000L
        updateSafety { it.copy(countdownEndUtcMs = endMs) }
    }

    fun cancelCountdownTimer() {
        updateSafety { it.copy(countdownEndUtcMs = null) }
    }

    fun clearSafetyTripAlert() {
        safetyMonitor.clearLastTrip()
    }

    fun toggleBackgroundMonitoring(enabled: Boolean) {
        viewModelScope.launch {
            store.updateSafety { it.copy(backgroundMonitoringEnabled = enabled) }
            if (enabled) {
                PlugMonitorService.start(app)
            } else {
                PlugMonitorService.stop(app)
            }
        }
    }

    fun exportCsvToUri(uri: Uri) {
        viewModelScope.launch {
            _exportMessage.value = "Exporting CSV..."
            try {
                val rowCount = withContext(Dispatchers.IO) {
                    app.contentResolver.openOutputStream(uri)?.use { out ->
                        repo.exportSamplesCsvTo(out)
                    } ?: throw IOException("Could not open target file")
                }
                _exportMessage.value = "Exported $rowCount samples cleanly."
            } catch (t: Throwable) {
                _exportMessage.value = "Export failed: ${t.message}"
            }
        }
    }

    fun clearExportMessage() {
        _exportMessage.value = null
    }

    fun forgetPlugAndClearHistory() {
        viewModelScope.launch {
            transport.stopMonitoring()
            PlugMonitorService.stop(app)
            repo.clearAllHistory()
            store.clearPlugCredentials()
            _liveSeries.value = emptyList()
            _actionError.value = null
            _selectedTab.value = MainTab.SETUP
        }
    }

    companion object {
        private val MAC_REGEX = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")

        fun humanizeBleError(raw: String?): String {
            val msg = raw.orEmpty()
            return when {
                msg.contains("status=133") || msg.contains("Disconnected") ->
                    "Temporary BLE hiccup, retrying connection..."
                msg.contains("Timed out", ignoreCase = true) ->
                    "Plug response timed out, retrying..."
                msg.contains("Bluetooth is turned off", ignoreCase = true) ->
                    "Phone Bluetooth is turned off."
                msg.contains("not configured", ignoreCase = true) ->
                    "Plug key not configured. Check Setup."
                else -> "Temporary BLE hiccup, retrying..."
            }
        }
    }
}
