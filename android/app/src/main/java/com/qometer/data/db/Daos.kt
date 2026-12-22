package com.qometer.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface PowerSampleDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(samples: List<PowerSampleEntity>)

    @Query("SELECT * FROM power_samples ORDER BY timestampUtcMs DESC LIMIT :limit")
    suspend fun getRecentOnce(limit: Int): List<PowerSampleEntity>

    @Query("SELECT * FROM power_samples WHERE id > :afterId ORDER BY id ASC LIMIT :limit")
    suspend fun getPageAfter(afterId: Long, limit: Int): List<PowerSampleEntity>

    @Query("DELETE FROM power_samples WHERE timestampUtcMs < :olderThanUtcMs")
    suspend fun pruneOlderThan(olderThanUtcMs: Long)

    @Query("DELETE FROM power_samples")
    suspend fun deleteAllSamples()
}

@Dao
interface StatsDao {
    @Query("SELECT * FROM daily_stats WHERE dayKey = :dayKey LIMIT 1")
    fun observeDay(dayKey: String): Flow<DailyStatEntity?>

    @Query("SELECT * FROM daily_stats WHERE dayKey = :dayKey LIMIT 1")
    suspend fun getDay(dayKey: String): DailyStatEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDay(stat: DailyStatEntity)

    @Query("SELECT * FROM daily_stats WHERE dayKey >= :startDayKey ORDER BY dayKey ASC")
    fun observeDaysSince(startDayKey: String): Flow<List<DailyStatEntity>>

    @Query("SELECT COALESCE(SUM(totalWh), 0.0) FROM daily_stats WHERE dayKey >= :startDayKey")
    fun observeCycleWhSince(startDayKey: String): Flow<Double>

    @Query("SELECT COALESCE(SUM(totalWh), 0.0) FROM daily_stats WHERE dayKey >= :startDayKey AND dayKey < :beforeDayKey")
    suspend fun getPriorCycleWh(startDayKey: String, beforeDayKey: String): Double

    @Query("SELECT COALESCE(MAX(maxWatts), 0.0) FROM daily_stats")
    fun observeAllTimePeakWatts(): Flow<Double>

    @Query("SELECT * FROM daily_stats WHERE monitoredSeconds > 0 ORDER BY dayKey DESC")
    fun observeLoggedDaysDesc(): Flow<List<DailyStatEntity>>

    @Query("SELECT * FROM hourly_stats WHERE hourStartUtcMs >= :startHourMs ORDER BY hourStartUtcMs ASC")
    fun observeHoursSince(startHourMs: Long): Flow<List<HourlyStatEntity>>

    @Query("SELECT * FROM hourly_stats WHERE hourStartUtcMs = :hourStartMs LIMIT 1")
    suspend fun getHour(hourStartMs: Long): HourlyStatEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHour(stat: HourlyStatEntity)

    @Query("DELETE FROM daily_stats")
    suspend fun deleteAllDays()

    @Query("DELETE FROM hourly_stats")
    suspend fun deleteAllHours()
}

@Dao
interface PlugEventDao {
    @Insert
    suspend fun insert(event: PlugEventEntity)

    @Query("SELECT * FROM plug_events ORDER BY timestampUtcMs DESC LIMIT :limit")
    fun observeRecentEvents(limit: Int): Flow<List<PlugEventEntity>>

    @Query("DELETE FROM plug_events")
    suspend fun deleteAllEvents()
}

@Dao
interface TelemetryTransactionDao {
    @Transaction
    suspend fun flushBatch(
        sampleDao: PowerSampleDao,
        statsDao: StatsDao,
        samples: List<PowerSampleEntity>,
        updatedHour: HourlyStatEntity?,
        updatedDay: DailyStatEntity?,
    ) {
        if (samples.isNotEmpty()) {
            sampleDao.insertAll(samples)
        }
        if (updatedHour != null) {
            statsDao.upsertHour(updatedHour)
        }
        if (updatedDay != null) {
            statsDao.upsertDay(updatedDay)
        }
    }

    @Transaction
    suspend fun clearAllHistory(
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
