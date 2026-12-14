package com.example.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.data.model.DownloadSegmentEntity
import com.example.data.model.DownloadTaskEntity
import com.example.data.model.HostLimitEntity

@Database(
    entities = [
        DownloadTaskEntity::class,
        DownloadSegmentEntity::class,
        HostLimitEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class SlipstreamDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao

    companion object {
        @Volatile
        private var INSTANCE: SlipstreamDatabase? = null

        fun getInstance(context: Context): SlipstreamDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    SlipstreamDatabase::class.java,
                    "slipstream_downloads.db"
                ).fallbackToDestructiveMigration(true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
