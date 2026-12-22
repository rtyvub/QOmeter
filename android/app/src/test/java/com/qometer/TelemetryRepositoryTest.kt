package com.qometer

import com.qometer.ble.LiveTelemetryReading
import com.qometer.data.TelemetryRepository
import com.qometer.data.db.DailyStatEntity
import com.qometer.data.db.HourlyStatEntity
import com.qometer.data.db.PlugEventDao
import com.qometer.data.db.PlugEventEntity
import com.qometer.data.db.PowerSampleDao
import com.qometer.data.db.PowerSampleEntity
import com.qometer.data.db.StatsDao
import com.qometer.data.db.TelemetryTransactionDao
import com.qometer.domain.SessionBenchmarkRecord
import com.qometer.domain.TariffCalculator
import com.qometer.domain.TariffConfig
import com.qometer.domain.TariffPresetId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.time.ZoneOffset

private class InMemorySampleDao : PowerSampleDao {
    private var nextId = 1L
    val rows = mutableListOf<PowerSampleEntity>()
    var maxPageLimitRequested = 0

    override suspend fun insertAll(samples: List<PowerSampleEntity>) {
        for (s in samples) {
            val assigned = if (s.id == 0L) s.copy(id = nextId++) else s
            rows += assigned
        }
    }

    override suspend fun getRecentOnce(limit: Int): List<PowerSampleEntity> =
        rows.sortedByDescending { it.timestampUtcMs }.take(limit)

    override suspend fun getPageAfter(afterId: Long, limit: Int): List<PowerSampleEntity> {
        maxPageLimitRequested = maxOf(maxPageLimitRequested, limit)
        return rows.filter { it.id > afterId }.sortedBy { it.id }.take(limit)
    }

    override suspend fun pruneOlderThan(olderThanUtcMs: Long) {
        rows.removeAll { it.timestampUtcMs < olderThanUtcMs }
    }

    override suspend fun deleteAllSamples() {
        rows.clear()
    }
}

private class InMemoryStatsDao : StatsDao {
    val days = linkedMapOf<String, DailyStatEntity>()
    val hours = linkedMapOf<Long, HourlyStatEntity>()

    override fun observeDay(dayKey: String): Flow<DailyStatEntity?> = MutableStateFlow(days[dayKey])
    override suspend fun getDay(dayKey: String): DailyStatEntity? = days[dayKey]
    override suspend fun upsertDay(stat: DailyStatEntity) {
        days[stat.dayKey] = stat
    }

    override fun observeDaysSince(startDayKey: String): Flow<List<DailyStatEntity>> =
        MutableStateFlow(days.values.filter { it.dayKey >= startDayKey }.sortedBy { it.dayKey })

    override fun observeCycleWhSince(startDayKey: String): Flow<Double> =
        MutableStateFlow(days.values.filter { it.dayKey >= startDayKey }.sumOf { it.totalWh })

    override suspend fun getPriorCycleWh(startDayKey: String, beforeDayKey: String): Double =
        days.values.filter { it.dayKey >= startDayKey && it.dayKey < beforeDayKey }.sumOf { it.totalWh }

    override fun observeAllTimePeakWatts(): Flow<Double> =
        MutableStateFlow(days.values.maxOfOrNull { it.maxWatts } ?: 0.0)

    override fun observeLoggedDaysDesc(): Flow<List<DailyStatEntity>> =
        MutableStateFlow(days.values.filter { it.monitoredSeconds > 0 }.sortedByDescending { it.dayKey })

    override fun observeHoursSince(startHourMs: Long): Flow<List<HourlyStatEntity>> =
        MutableStateFlow(hours.values.filter { it.hourStartUtcMs >= startHourMs }.sortedBy { it.hourStartUtcMs })

    override suspend fun getHour(hourStartMs: Long): HourlyStatEntity? = hours[hourStartMs]
    override suspend fun upsertHour(stat: HourlyStatEntity) {
        hours[stat.hourStartUtcMs] = stat
    }

    override suspend fun deleteAllDays() {
        days.clear()
    }

    override suspend fun deleteAllHours() {
        hours.clear()
    }
}

private class InMemoryEventDao : PlugEventDao {
    val events = mutableListOf<PlugEventEntity>()
    override suspend fun insert(event: PlugEventEntity) {
        events += event
    }
    override fun observeRecentEvents(limit: Int): Flow<List<PlugEventEntity>> =
        MutableStateFlow(events.takeLast(limit).reversed())
    override suspend fun deleteAllEvents() {
        events.clear()
    }
}

private class FakeTransactionDao : TelemetryTransactionDao {
    var failNextFlush = false

    override suspend fun flushBatch(
        sampleDao: PowerSampleDao,
        statsDao: StatsDao,
        samples: List<PowerSampleEntity>,
        updatedHour: HourlyStatEntity?,
        updatedDay: DailyStatEntity?,
    ) {
        if (failNextFlush) {
            failNextFlush = false
            throw IllegalStateException("Simulated SQLite error")
        }
        if (samples.isNotEmpty()) sampleDao.insertAll(samples)
        if (updatedHour != null) statsDao.upsertHour(updatedHour)
        if (updatedDay != null) statsDao.upsertDay(updatedDay)
    }

    override suspend fun clearAllHistory(
        sampleDao: PowerSampleDao,
        statsDao: StatsDao,
        eventDao: PlugEventDao,
    ) {
        sampleDao.deleteAllSamples()
        statsDao.deleteAllHours()
        statsDao.deleteAllDays()
        eventDao.deleteAllEvents()
    }
}

private class FakeSessionStore : TelemetryRepository.SessionStateStore {
    var active: SessionBenchmarkRecord? = null
    var last: SessionBenchmarkRecord? = null
    override suspend fun readActiveSession(): SessionBenchmarkRecord? = active
    override suspend fun writeSessions(
        transform: (SessionBenchmarkRecord?, SessionBenchmarkRecord?) -> Pair<SessionBenchmarkRecord?, SessionBenchmarkRecord?>,
    ) {
        val next = transform(active, last)
        active = next.first
        last = next.second
    }
}

class TelemetryRepositoryTest {

    @Test
    fun midnightRolloverMidBatch_flushesPreviousHourAndDayBeforeNewAccumulation() = runTest {
        val sampleDao = InMemorySampleDao()
        val statsDao = InMemoryStatsDao()
        val eventDao = InMemoryEventDao()
        val txDao = FakeTransactionDao()
        val repo = TelemetryRepository(
            sampleDao = sampleDao,
            statsDao = statsDao,
            eventDao = eventDao,
            txDao = txDao,
            sessionStore = FakeSessionStore(),
            pollIntervalMs = 1_500L,
            zoneId = ZoneOffset.UTC,
        )
        val tariff = TariffConfig.forPreset(TariffPresetId.FLAT_RATE).copy(flatRateInr = 6.0, electricityDutyPercent = 0.0)

        fun ts(secOffsetFrom235954: Long): Long {
            val base = LocalDateTime.of(2026, 12, 20, 23, 59, 54).toInstant(ZoneOffset.UTC).toEpochMilli()
            return base + secOffsetFrom235954 * 1_000L
        }

        // Feed 4 samples before midnight (1,200W over three 1.5s intervals = 1.5 Wh on Day 1)
        // followed by sample 5 right after midnight (00:00:00 UTC) so batch splits across midnight.
        val timestamps = listOf(0L, 1500L, 3000L, 4500L, 6000L) // ms offset from 23:59:54
        val base = LocalDateTime.of(2026, 12, 20, 23, 59, 54).toInstant(ZoneOffset.UTC).toEpochMilli()
        for (offsetMs in timestamps) {
            repo.onLiveSample(
                LiveTelemetryReading(
                    timestampUtcMs = base + offsetMs,
                    relayOn = true,
                    rawWatts = 1200.0,
                    calibratedWatts = 1200.0,
                    voltageVolts = 240.0,
                    currentAmps = 5.0,
                    statusCode = "E_05",
                    modelString = "HSP02",
                    rawVoltageVolts = 240.0,
                    connectionEpoch = 1L,
                ),
                tariff,
            )
        }
        repo.flushPendingSamples()

        val day1 = statsDao.days["2026-12-20"]!!
        val day2 = statsDao.days["2026-12-21"]!!
        assertEquals(5, sampleDao.rows.size)
        // 3 intervals on Day 1 @ 1.5s * 1200W = 1.5 Wh; 1 interval across midnight attributed to 00:00:00 = 0.5 Wh
        assertEquals(1.5, day1.totalWh, 1e-6)
        assertEquals(0.5, day2.totalWh, 1e-6)
    }

    @Test
    fun failedFlush_preservesBufferAndRetriesCleanlyWithoutLosingSamples() = runTest {
        val sampleDao = InMemorySampleDao()
        val statsDao = InMemoryStatsDao()
        val eventDao = InMemoryEventDao()
        val txDao = FakeTransactionDao().apply { failNextFlush = true }
        val repo = TelemetryRepository(
            sampleDao = sampleDao,
            statsDao = statsDao,
            eventDao = eventDao,
            txDao = txDao,
            sessionStore = FakeSessionStore(),
            zoneId = ZoneOffset.UTC,
        )
        val tariff = TariffConfig.forPreset(TariffPresetId.UPPCL_LMV1_URBAN)

        repo.onLiveSample(
            LiveTelemetryReading(1_000L, true, 100.0, 100.0, 230.0, 0.5, "E_05", "HSP02", 230.0, 1L),
            tariff,
        )
        repo.onLiveSample(
            LiveTelemetryReading(2_500L, true, 100.0, 100.0, 230.0, 0.5, "E_05", "HSP02", 230.0, 1L),
            tariff,
        )

        var threw = false
        try {
            repo.flushPendingSamples()
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
        assertEquals(0, sampleDao.rows.size)

        // Second flush succeeds with both original buffered samples intact!
        repo.flushPendingSamples()
        assertEquals(2, sampleDao.rows.size)
    }

    @Test
    fun exportSamplesCsvTo_paginatesLargeDatasetsWithoutLoadingAllRows() = runTest {
        val sampleDao = InMemorySampleDao()
        val repo = TelemetryRepository(
            sampleDao = sampleDao,
            statsDao = InMemoryStatsDao(),
            eventDao = InMemoryEventDao(),
            txDao = FakeTransactionDao(),
            sessionStore = FakeSessionStore(),
            zoneId = ZoneOffset.UTC,
        )
        val batch = (1..4_500).map { idx ->
            PowerSampleEntity(
                timestampUtcMs = idx * 1_500L,
                rawWatts = 50.0,
                calibratedWatts = 50.0,
                voltageVolts = 230.0,
                currentAmps = 0.25,
                relayOn = true,
            )
        }
        sampleDao.insertAll(batch)

        val out = ByteArrayOutputStream()
        val exportedCount = repo.exportSamplesCsvTo(out)
        val lines = out.toString(Charsets.UTF_8.name()).trim().lines()

        assertEquals(4_500, exportedCount)
        assertEquals(4_501, lines.size) // header + 4,500 rows
        assertEquals(2_000, sampleDao.maxPageLimitRequested)
    }

    @Test
    fun periodEnergyCostInr_agreesAcrossSlabsForLiveAndHistory() {
        val urban = TariffConfig.forPreset(TariffPresetId.UPPCL_LMV1_URBAN) // 0-150 @5.50, 151-300 @6.00, 5% duty
        // Audit worked example H-07: priorCycleKwh = 200.0, todayKwh = 10.0 -> 10 * 6.00 * 1.05 = 63.00
        val todayCostAt200 = TariffCalculator.periodEnergyCostInr(200.0, 10.0, urban)
        assertEquals(63.00, todayCostAt200, 1e-6)

        // Crossing slab boundary 145 -> 155 kWh: total(155) == total(145) + period(145, 10)
        val full = TariffCalculator.energyCostInr(155.0, urban)
        val split = TariffCalculator.energyCostInr(145.0, urban) + TariffCalculator.periodEnergyCostInr(145.0, 10.0, urban)
        assertEquals(full, split, 1e-6)
    }
}
