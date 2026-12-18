package com.qometer.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "power_samples",
    indices = [
        Index(value = ["timestampUtcMs"]),
        Index(value = ["syncedToBridge"]),
    ],
)
data class PowerSampleEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val timestampUtcMs: Long,
    val rawWatts: Double,
    val calibratedWatts: Double,
    val voltageVolts: Double?,
    val currentAmps: Double,
    val relayOn: Boolean,
    val syncedToBridge: Boolean = false,
)

@Entity(tableName = "hourly_stats")
data class HourlyStatEntity(
    @PrimaryKey
    val hourStartUtcMs: Long,
    val totalWh: Double,
    val avgWatts: Double,
    val maxWatts: Double,
    val minWatts: Double,
    val onSeconds: Long,
    val monitoredSeconds: Long,
    val costInr: Double,
    val syncedToBridge: Boolean = false,
)

@Entity(tableName = "daily_stats")
data class DailyStatEntity(
    @PrimaryKey
    val dayKey: String, // YYYY-MM-DD in local timezone
    val totalWh: Double,
    val avgWatts: Double,
    val maxWatts: Double,
    val onSeconds: Long,
    val monitoredSeconds: Long,
    val costInr: Double,
    val syncedToBridge: Boolean = false,
    val minVoltageVolts: Double? = null,
    val maxVoltageVolts: Double? = null,
)

@Entity(
    tableName = "plug_events",
    indices = [Index(value = ["timestampUtcMs"])],
)
data class PlugEventEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val timestampUtcMs: Long,
    val eventType: String,
    val details: String,
)
