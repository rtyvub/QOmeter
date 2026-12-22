package com.qometer.data

import com.qometer.ble.LiveTelemetryReading
import com.qometer.ble.TelemetryParser
import com.qometer.ble.VoltageCarryFilter
import com.qometer.data.db.DailyStatEntity
import com.qometer.data.db.HourlyStatEntity
import com.qometer.data.db.PlugEventDao
import com.qometer.data.db.PlugEventEntity
import com.qometer.data.db.PowerSampleDao
import com.qometer.data.db.PowerSampleEntity
import com.qometer.data.db.QometerDatabase
import com.qometer.data.db.StatsDao
import com.qometer.data.db.TelemetryTransactionDao
import com.qometer.domain.SessionBenchmarkRecord
import com.qometer.domain.TariffCalculator
import com.qometer.domain.TariffConfig
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

class TelemetryRepository(
    private val sampleDao: PowerSampleDao,
    private val statsDao: StatsDao,
    private val eventDao: PlugEventDao,
    private val txDao: TelemetryTransactionDao,
    private val sessionStore: SessionStateStore,
    private val pollIntervalMs: Long = 1500L,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
) {
    constructor(
        db: QometerDatabase,
        store: SecurePlugStore,
        pollIntervalMs: Long = 1500L,
    ) : this(
        sampleDao = db.powerSampleDao(),
        statsDao = db.statsDao(),
        eventDao = db.plugEventDao(),
        txDao = db.telemetryTransactionDao(),
        sessionStore = object : SessionStateStore {
            override suspend fun readActiveSession(): SessionBenchmarkRecord? =
                store.state.first().activeSession

            override suspend fun writeSessions(
                transform: (active: SessionBenchmarkRecord?, lastCompleted: SessionBenchmarkRecord?) -> Pair<SessionBenchmarkRecord?, SessionBenchmarkRecord?>,
            ) {
                store.updateSessions(transform)
            }
        },
        pollIntervalMs = pollIntervalMs,
    )

    interface SessionStateStore {
        suspend fun readActiveSession(): SessionBenchmarkRecord?
        suspend fun writeSessions(
            transform: (active: SessionBenchmarkRecord?, lastCompleted: SessionBenchmarkRecord?) -> Pair<SessionBenchmarkRecord?, SessionBenchmarkRecord?>,
        )
    }

    private val bufferMutex = Mutex()
    private val sampleBuffer = mutableListOf<PowerSampleEntity>()

    private var lastSampleTimestampMs: Long? = null
    private var monitoredRemainderMs: Long = 0L
    private var onRemainderMs: Long = 0L
    private var lastPruneDayKey: String? = null
    private var cachedCycleBaseKey: String? = null
    private var cachedCycleBaseKwh: Double = 0.0
    private var cachedHour: HourlyStatEntity? = null
    private var cachedDay: DailyStatEntity? = null
    private var sessionLoaded: Boolean = false
    private var sessionDirty: Boolean = false

    private val _liveActiveSession = MutableStateFlow<SessionBenchmarkRecord?>(null)
    val liveActiveSession: StateFlow<SessionBenchmarkRecord?> = _liveActiveSession.asStateFlow()

    private val currentDayKey = MutableStateFlow(todayKey(zoneId))

    fun refreshTodayKeyIfNeeded() {
        val today = todayKey(zoneId)
        if (currentDayKey.value != today) {
            currentDayKey.value = today
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeTodayStat(): Flow<DailyStatEntity?> =
        currentDayKey.flatMapLatest { key -> statsDao.observeDay(key) }

    suspend fun getRecentSamplesOnce(limit: Int = 1200): List<PowerSampleEntity> {
        flushPendingSamples()
        return sampleDao.getRecentOnce(limit)
    }

    fun observeRecentEvents(limit: Int = 20): Flow<List<PlugEventEntity>> =
        eventDao.observeRecentEvents(limit)

    fun observeAllTimePeakWatts(): Flow<Double> = statsDao.observeAllTimePeakWatts()

    fun observeLoggedDaysDesc(): Flow<List<DailyStatEntity>> = statsDao.observeLoggedDaysDesc()

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeDailyHistory(days: Int): Flow<List<DailyStatEntity>> =
        currentDayKey.flatMapLatest { key ->
            val start = LocalDate.parse(key)
                .minusDays((days - 1).coerceAtLeast(0).toLong())
                .format(DateTimeFormatter.ISO_LOCAL_DATE)
            statsDao.observeDaysSince(start)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeTodayHours(): Flow<List<HourlyStatEntity>> =
        currentDayKey.flatMapLatest { key ->
            val startMs = LocalDate.parse(key).atStartOfDay(zoneId).toInstant().toEpochMilli()
            statsDao.observeHoursSince(startMs)
        }

    suspend fun exportSamplesCsvTo(outputStream: OutputStream): Int {
        flushPendingSamples()
        var afterId = 0L
        var count = 0
        BufferedWriter(OutputStreamWriter(outputStream, StandardCharsets.UTF_8)).use { writer ->
            writer.write("timestamp_utc_ms,local_time,relay_on,raw_watts,calibrated_watts,voltage_v,current_a\n")
            while (true) {
                val page = sampleDao.getPageAfter(afterId, EXPORT_PAGE_SIZE)
                if (page.isEmpty()) break
                for (s in page) {
                    val iso = DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(
                        Instant.ofEpochMilli(s.timestampUtcMs).atZone(zoneId)
                    )
                    val vStr = s.voltageVolts?.let { String.format(Locale.US, "%.2f", it) } ?: ""
                    writer.write(s.timestampUtcMs.toString())
                    writer.write(",")
                    writer.write(iso)
                    writer.write(",")
                    writer.write(if (s.relayOn) "1" else "0")
                    writer.write(",")
                    writer.write(String.format(Locale.US, "%.2f", s.rawWatts))
                    writer.write(",")
                    writer.write(String.format(Locale.US, "%.2f", s.calibratedWatts))
                    writer.write(",")
                    writer.write(vStr)
                    writer.write(",")
                    writer.write(String.format(Locale.US, "%.3f", s.currentAmps))
                    writer.write("\n")
                }
                afterId = page.last().id
                count += page.size
                if (page.size < EXPORT_PAGE_SIZE) break
            }
            writer.flush()
        }
        return count
    }

    suspend fun onLiveSample(reading: LiveTelemetryReading, tariff: TariffConfig) {
        bufferMutex.withLock {
            val nowMs = reading.timestampUtcMs
            val zdt = Instant.ofEpochMilli(nowMs).atZone(zoneId)
            val hourStartMs = zdt.truncatedTo(ChronoUnit.HOURS).toInstant().toEpochMilli()
            val sampleDate = zdt.toLocalDate()
            val dayKey = sampleDate.format(DateTimeFormatter.ISO_LOCAL_DATE)

            // Flush accumulated hour/day BEFORE switching aggregate keys across hour/midnight rollover.
            val hourChanged = cachedHour != null && cachedHour!!.hourStartUtcMs != hourStartMs
            val dayChanged = cachedDay != null && cachedDay!!.dayKey != dayKey
            if (hourChanged || dayChanged) {
                flushLocked()
            }

            val prevMs = lastSampleTimestampMs
            val deltaMs = if (prevMs != null) nowMs - prevMs else 0L
            lastSampleTimestampMs = nowMs

            val validDtMs = if (deltaMs in 1L..(pollIntervalMs * 3L)) deltaMs else 0L
            monitoredRemainderMs += validDtMs
            val deltaSeconds = monitoredRemainderMs / 1000L
            monitoredRemainderMs %= 1000L

            if (reading.relayOn) {
                onRemainderMs += validDtMs
            }
            val deltaOnSeconds = onRemainderMs / 1000L
            onRemainderMs %= 1000L

            val deltaWh = TelemetryParser.integrateWhOrZeroOnGap(
                calibratedWatts = reading.calibratedWatts,
                deltaMs = deltaMs,
                pollIntervalMs = pollIntervalMs,
            )

            sampleBuffer += PowerSampleEntity(
                timestampUtcMs = nowMs,
                rawWatts = reading.rawWatts,
                calibratedWatts = reading.calibratedWatts,
                voltageVolts = reading.voltageVolts,
                currentAmps = reading.currentAmps,
                relayOn = reading.relayOn,
                syncedToBridge = false,
            )

            currentDayKey.value = dayKey

            if (lastPruneDayKey != dayKey) {
                lastPruneDayKey = dayKey
                sampleDao.pruneOlderThan(nowMs - RAW_SAMPLE_RETENTION_MS)
            }

            val cycleStartKey = cycleStartDayKey(tariff.billingCycleResetDay, sampleDate)
            val cacheTag = "$dayKey|$cycleStartKey"
            if (cachedCycleBaseKey != cacheTag) {
                cachedCycleBaseKey = cacheTag
                cachedCycleBaseKwh = statsDao.getPriorCycleWh(cycleStartKey, dayKey) / 1000.0
            }

            val prevDay = cachedDay?.takeIf { it.dayKey == dayKey }
                ?: statsDao.getDay(dayKey)
                ?: DailyStatEntity(
                    dayKey = dayKey,
                    totalWh = 0.0,
                    avgWatts = 0.0,
                    maxWatts = 0.0,
                    onSeconds = 0L,
                    monitoredSeconds = 0L,
                    costInr = 0.0,
                )

            val newDayMonitored = prevDay.monitoredSeconds + deltaSeconds
            val newDayWh = prevDay.totalWh + deltaWh
            val newDayAvg = if (newDayMonitored > 0) {
                (newDayWh * 3600.0) / newDayMonitored
            } else {
                reading.calibratedWatts
            }

            val prevHour = cachedHour?.takeIf { it.hourStartUtcMs == hourStartMs }
                ?: statsDao.getHour(hourStartMs)
                ?: HourlyStatEntity(
                    hourStartUtcMs = hourStartMs,
                    totalWh = 0.0,
                    avgWatts = 0.0,
                    maxWatts = 0.0,
                    minWatts = Double.MAX_VALUE,
                    onSeconds = 0L,
                    monitoredSeconds = 0L,
                    costInr = 0.0,
                )

            val newHourMonitored = prevHour.monitoredSeconds + deltaSeconds
            val newHourWh = prevHour.totalWh + deltaWh
            val newHourAvg = if (newHourMonitored > 0) {
                (newHourWh * 3600.0) / newHourMonitored
            } else {
                reading.calibratedWatts
            }
            val marginalRate = TariffCalculator.currentMarginalRateInr(
                cyclePlugKwh = cachedCycleBaseKwh + (newDayWh / 1000.0),
                config = tariff,
            )
            val deltaCostInr = (deltaWh / 1000.0) * marginalRate

            cachedHour = prevHour.copy(
                totalWh = newHourWh,
                avgWatts = newHourAvg,
                maxWatts = max(prevHour.maxWatts, reading.calibratedWatts),
                minWatts = min(prevHour.minWatts, reading.calibratedWatts),
                onSeconds = prevHour.onSeconds + deltaOnSeconds,
                monitoredSeconds = newHourMonitored,
                costInr = prevHour.costInr + deltaCostInr,
                syncedToBridge = false,
            )

            cachedDay = prevDay.copy(
                totalWh = newDayWh,
                avgWatts = newDayAvg,
                maxWatts = max(prevDay.maxWatts, reading.calibratedWatts),
                onSeconds = prevDay.onSeconds + deltaOnSeconds,
                monitoredSeconds = newDayMonitored,
                costInr = prevDay.costInr + deltaCostInr,
                syncedToBridge = false,
                minVoltageVolts = if (reading.relayOn && reading.rawVoltageVolts in VoltageCarryFilter.V_MIN..VoltageCarryFilter.V_MAX) {
                    prevDay.minVoltageVolts?.let { min(it, reading.rawVoltageVolts) } ?: reading.rawVoltageVolts
                } else {
                    prevDay.minVoltageVolts
                },
                maxVoltageVolts = if (reading.relayOn && reading.rawVoltageVolts in VoltageCarryFilter.V_MIN..VoltageCarryFilter.V_MAX) {
                    prevDay.maxVoltageVolts?.let { max(it, reading.rawVoltageVolts) } ?: reading.rawVoltageVolts
                } else {
                    prevDay.maxVoltageVolts
                },
            )

            ensureSessionLoadedLocked()
            val curSession = _liveActiveSession.value
            if (curSession != null) {
                _liveActiveSession.value = curSession.copy(
                    totalWh = curSession.totalWh + deltaWh,
                    peakWatts = max(curSession.peakWatts, reading.calibratedWatts),
                    monitoredSeconds = curSession.monitoredSeconds + deltaSeconds,
                    costInr = curSession.costInr + deltaCostInr,
                )
                sessionDirty = true
            }

            if (sampleBuffer.size >= BATCH_SIZE) {
                flushLocked()
            }
        }
    }

    suspend fun onBleDisconnectReset() {
        flushPendingSamples()
        bufferMutex.withLock {
            lastSampleTimestampMs = null
        }
    }

    suspend fun clearAllHistory() {
        bufferMutex.withLock {
            sampleBuffer.clear()
            cachedHour = null
            cachedDay = null
            lastSampleTimestampMs = null
            monitoredRemainderMs = 0L
            onRemainderMs = 0L
            cachedCycleBaseKey = null
            cachedCycleBaseKwh = 0.0
            _liveActiveSession.value = null
            sessionDirty = false
            txDao.clearAllHistory(sampleDao, statsDao, eventDao)
            sessionStore.writeSessions { _, _ -> null to null }
        }
    }

    suspend fun recordEvent(
        eventType: String,
        details: String,
        timestampUtcMs: Long = System.currentTimeMillis(),
    ) {
        if (eventType == "GAP_START") {
            onBleDisconnectReset()
        } else if (eventType in IMMEDIATE_FLUSH_EVENTS) {
            flushPendingSamples()
        }
        eventDao.insert(
            PlugEventEntity(
                timestampUtcMs = timestampUtcMs,
                eventType = eventType,
                details = details,
            )
        )
    }

    suspend fun startSession(label: String) {
        val cleaned = label.trim().ifEmpty { "Session" }
        bufferMutex.withLock {
            flushLocked()
            val now = System.currentTimeMillis()
            val started = SessionBenchmarkRecord(
                label = cleaned,
                startUtcMs = now,
            )
            sessionLoaded = true
            sessionDirty = false
            _liveActiveSession.value = started
            sessionStore.writeSessions { _, last -> started to last }
        }
    }

    suspend fun stopSession() {
        bufferMutex.withLock {
            ensureSessionLoadedLocked()
            val active = _liveActiveSession.value ?: return
            val completed = active.copy(endUtcMs = System.currentTimeMillis())
            _liveActiveSession.value = null
            sessionDirty = false
            flushLocked()
            sessionStore.writeSessions { _, _ -> null to completed }
        }
    }

    suspend fun clearCompletedSession() {
        bufferMutex.withLock {
            ensureSessionLoadedLocked()
            val active = _liveActiveSession.value
            sessionStore.writeSessions { _, _ -> active to null }
        }
    }

    suspend fun flushPendingSamples() {
        bufferMutex.withLock {
            flushLocked()
        }
    }

    private suspend fun ensureSessionLoadedLocked() {
        if (!sessionLoaded) {
            sessionLoaded = true
            _liveActiveSession.value = sessionStore.readActiveSession()
        }
    }

    private suspend fun flushLocked() {
        if (sampleBuffer.isEmpty() && cachedHour == null && cachedDay == null && !sessionDirty) return
        val copy = sampleBuffer.toList()
        val hour = cachedHour?.let {
            if (it.minWatts == Double.MAX_VALUE) it.copy(minWatts = 0.0) else it
        }
        val day = cachedDay
        if (copy.isNotEmpty() || hour != null || day != null) {
            // Persist atomically first; retain buffers if the transaction throws.
            txDao.flushBatch(
                sampleDao = sampleDao,
                statsDao = statsDao,
                samples = copy,
                updatedHour = hour,
                updatedDay = day,
            )
        }
        sampleBuffer.clear()
        cachedHour = null
        cachedDay = null

        if (sessionDirty && sessionLoaded) {
            val active = _liveActiveSession.value
            sessionStore.writeSessions { _, last -> active to last }
            sessionDirty = false
        }
    }

    companion object {
        private const val BATCH_SIZE = 5
        private const val EXPORT_PAGE_SIZE = 2_000
        private const val RAW_SAMPLE_RETENTION_MS = 14L * 24L * 3600L * 1000L
        private val IMMEDIATE_FLUSH_EVENTS = setOf(
            "RELAY_ON",
            "RELAY_OFF",
            "OVERLOAD_TRIP",
            "IDLE_TRIP",
            "TIMER_OFF",
            "CAP_TRIP",
            "SHUTOFF_FAILED",
        )

        fun todayKey(zoneId: ZoneId = ZoneId.systemDefault()): String =
            LocalDate.now(zoneId).format(DateTimeFormatter.ISO_LOCAL_DATE)

        fun computeStreakDays(
            loggedDayKeysDesc: List<String>,
            today: LocalDate = LocalDate.now(),
        ): Int {
            if (loggedDayKeysDesc.isEmpty()) return 0
            val daySet = loggedDayKeysDesc.toHashSet()
            var cursor = when {
                daySet.contains(today.format(DateTimeFormatter.ISO_LOCAL_DATE)) -> today
                daySet.contains(today.minusDays(1L).format(DateTimeFormatter.ISO_LOCAL_DATE)) -> today.minusDays(1L)
                else -> return 0
            }
            var streak = 0
            while (daySet.contains(cursor.format(DateTimeFormatter.ISO_LOCAL_DATE))) {
                streak++
                cursor = cursor.minusDays(1L)
            }
            return streak
        }

        fun cycleStartDayKey(resetDay: Int, today: LocalDate = LocalDate.now()): String {
            val clampedDay = resetDay.coerceIn(1, 28)
            val start = if (today.dayOfMonth >= clampedDay) {
                today.withDayOfMonth(clampedDay)
            } else {
                today.minusMonths(1).withDayOfMonth(clampedDay)
            }
            return start.format(DateTimeFormatter.ISO_LOCAL_DATE)
        }
    }
}
