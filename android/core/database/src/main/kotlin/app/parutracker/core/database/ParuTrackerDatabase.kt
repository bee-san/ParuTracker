package app.parutracker.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import app.parutracker.core.database.dao.LatestLocationDao
import app.parutracker.core.database.dao.ObservationDao
import app.parutracker.core.database.dao.ResponseCacheDao
import app.parutracker.core.database.dao.TimelineDao
import app.parutracker.core.database.entity.LatestLocationEntity
import app.parutracker.core.database.entity.ObservationEntity
import app.parutracker.core.database.entity.ResponseCacheEntity
import app.parutracker.core.database.entity.TimelineDayEntity
import app.parutracker.core.database.entity.TimelineItemEntity

@Database(
    entities = [
        ObservationEntity::class,
        LatestLocationEntity::class,
        TimelineDayEntity::class,
        TimelineItemEntity::class,
        ResponseCacheEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
abstract class ParuTrackerDatabase : RoomDatabase() {
    abstract fun observationDao(): ObservationDao
    abstract fun latestLocationDao(): LatestLocationDao
    abstract fun timelineDao(): TimelineDao
    abstract fun responseCacheDao(): ResponseCacheDao

    suspend fun clearServerCaches(serverScope: String) {
        withTransaction {
            latestLocationDao().clearServer(serverScope)
            timelineDao().clearServer(serverScope)
            responseCacheDao().clearServer(serverScope)
        }
    }

    companion object {
        fun create(context: Context): ParuTrackerDatabase = Room.databaseBuilder(
            context,
            ParuTrackerDatabase::class.java,
            "parutracker.db",
        ).addMigrations(MIGRATION_1_2, MIGRATION_2_3).build()

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE observations ADD COLUMN upload_state TEXT NOT NULL DEFAULT 'pending'",
                )
                db.execSQL(
                    "ALTER TABLE observations ADD COLUMN attempt_count INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL("ALTER TABLE observations ADD COLUMN last_attempt_at_ms INTEGER")
                db.execSQL(
                    "ALTER TABLE observations ADD COLUMN next_attempt_at_ms INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL("ALTER TABLE observations ADD COLUMN last_error_code TEXT")
                db.execSQL("ALTER TABLE observations ADD COLUMN last_error_message TEXT")
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS index_observations_pending_batch
                    ON observations(server_scope, upload_state, next_attempt_at_ms, sequence_number)
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS timeline_days (
                        server_scope TEXT NOT NULL,
                        user_id TEXT NOT NULL,
                        local_date TEXT NOT NULL,
                        timezone TEXT NOT NULL,
                        day_started_at_ms INTEGER NOT NULL,
                        day_ended_at_ms INTEGER NOT NULL,
                        distance_m REAL NOT NULL,
                        moving_duration_s INTEGER NOT NULL,
                        stationary_duration_s INTEGER NOT NULL,
                        confirmed_place_count INTEGER NOT NULL,
                        etag TEXT,
                        cached_at_ms INTEGER NOT NULL,
                        PRIMARY KEY(server_scope, user_id, local_date, timezone)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS timeline_items (
                        server_scope TEXT NOT NULL,
                        user_id TEXT NOT NULL,
                        local_date TEXT NOT NULL,
                        timezone TEXT NOT NULL,
                        item_id TEXT NOT NULL,
                        ordinal INTEGER NOT NULL,
                        item_type TEXT NOT NULL,
                        started_at_ms INTEGER NOT NULL,
                        ended_at_ms INTEGER NOT NULL,
                        title TEXT,
                        activity_type TEXT,
                        distance_m REAL,
                        confidence REAL,
                        latitude REAL,
                        longitude REAL,
                        radius_m REAL,
                        status TEXT,
                        PRIMARY KEY(server_scope, user_id, local_date, timezone, item_id),
                        FOREIGN KEY(server_scope, user_id, local_date, timezone)
                            REFERENCES timeline_days(server_scope, user_id, local_date, timezone)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS index_timeline_items_server_scope_user_id_local_date_timezone
                    ON timeline_items(server_scope, user_id, local_date, timezone)
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE UNIQUE INDEX IF NOT EXISTS index_timeline_items_server_scope_user_id_local_date_timezone_ordinal
                    ON timeline_items(server_scope, user_id, local_date, timezone, ordinal)
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS response_cache (
                        server_scope TEXT NOT NULL,
                        cache_key TEXT NOT NULL,
                        etag TEXT,
                        payload_json TEXT NOT NULL,
                        cached_at_ms INTEGER NOT NULL,
                        PRIMARY KEY(server_scope, cache_key)
                    )
                    """.trimIndent(),
                )
            }
        }
    }
}
