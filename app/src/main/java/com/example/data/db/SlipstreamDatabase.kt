package com.example.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.model.DownloadSegmentEntity
import com.example.data.model.DownloadTaskEntity
import com.example.data.model.HostLimitEntity

@Database(
    entities = [
        DownloadTaskEntity::class,
        DownloadSegmentEntity::class,
        HostLimitEntity::class
    ],
    version = 5,
    exportSchema = false
)
abstract class SlipstreamDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao

    companion object {
        @Volatile
        private var INSTANCE: SlipstreamDatabase? = null

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN laneMode TEXT NOT NULL DEFAULT 'GRADUAL_STEP'")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN safeSwitchEnabled INTEGER NOT NULL DEFAULT 1")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN speedLimitKBps INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN autoExtract INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN isStreamManifest INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN extractedPath TEXT")
            }
        }

        fun getInstance(context: Context): SlipstreamDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    SlipstreamDatabase::class.java,
                    "slipstream_downloads.db"
                ).addMigrations(MIGRATION_3_4, MIGRATION_4_5)
                    .fallbackToDestructiveMigration(true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
