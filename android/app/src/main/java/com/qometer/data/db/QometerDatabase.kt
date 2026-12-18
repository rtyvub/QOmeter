package com.qometer.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        PowerSampleEntity::class,
        HourlyStatEntity::class,
        DailyStatEntity::class,
        PlugEventEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class QometerDatabase : RoomDatabase() {
    abstract fun powerSampleDao(): PowerSampleDao
    abstract fun statsDao(): StatsDao
    abstract fun plugEventDao(): PlugEventDao
    abstract fun telemetryTransactionDao(): TelemetryTransactionDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE daily_stats ADD COLUMN minVoltageVolts REAL")
                db.execSQL("ALTER TABLE daily_stats ADD COLUMN maxVoltageVolts REAL")
            }
        }

        fun build(context: Context): QometerDatabase = Room.databaseBuilder(
            context.applicationContext,
            QometerDatabase::class.java,
            "qometer.db",
        )
            .addMigrations(MIGRATION_1_2)
            .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
            .build()
    }
}
