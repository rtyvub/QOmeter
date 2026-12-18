package com.qometer

import android.app.Application
import com.qometer.ble.BleScanner
import com.qometer.ble.DirectBleTransport
import com.qometer.data.SecurePlugState
import com.qometer.data.SecurePlugStore
import com.qometer.data.TelemetryRepository
import com.qometer.data.db.QometerDatabase
import com.qometer.domain.SafetyMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class QOmeterApp : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var securePlugStore: SecurePlugStore
        private set

    lateinit var database: QometerDatabase
        private set

    lateinit var telemetryRepository: TelemetryRepository
        private set

    lateinit var bleScanner: BleScanner
        private set

    lateinit var bleTransport: DirectBleTransport
        private set

    lateinit var safetyMonitor: SafetyMonitor
        private set

    private val cachedState = MutableStateFlow(SecurePlugState())

    override fun onCreate() {
        super.onCreate()
        securePlugStore = SecurePlugStore(this, appScope)
        database = QometerDatabase.build(this)
        telemetryRepository = TelemetryRepository(database, securePlugStore)
        bleScanner = BleScanner(this)

        appScope.launch {
            securePlugStore.state.collect { latest ->
                cachedState.value = latest
            }
        }

        bleTransport = DirectBleTransport(
            context = this,
            appScope = appScope,
            calibrationProvider = { cachedState.value.calibration },
            onSampleObserved = { reading ->
                telemetryRepository.onLiveSample(reading, cachedState.value.tariff)
            },
            onGapAccountingReset = {
                telemetryRepository.onBleDisconnectReset()
            },
            onGapEvent = { type, details, timestampMs ->
                telemetryRepository.recordEvent(type, details, timestampMs)
            },
        )

        safetyMonitor = SafetyMonitor(
            context = this,
            appScope = appScope,
            transport = bleTransport,
            store = securePlugStore,
            repository = telemetryRepository,
        )
        safetyMonitor.start()
    }
}
