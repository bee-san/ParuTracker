package app.parutracker.core.database

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @After
    fun cleanUp() {
        context.deleteDatabase(DATABASE_NAME)
    }

    @Test
    fun migration1To3_preservesOutboxAndAddsRetryDefaultsTimelineAndResponseCache() = runBlocking {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(DATABASE_NAME)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(1) {
                        override fun onCreate(db: SupportSQLiteDatabase) = createVersionOne(db)
                        override fun onUpgrade(
                            db: SupportSQLiteDatabase,
                            oldVersion: Int,
                            newVersion: Int,
                        ) = Unit
                    },
                )
                .build(),
        )
        helper.writableDatabase.execSQL(
            """
            INSERT INTO observations (
                server_scope, id, client_instance_id, sequence_number, captured_at_ms,
                latitude, longitude, accuracy_m, is_mock, provider, created_at_ms
            ) VALUES (
                'https://tracker.example', '018f5f8c-7f3b-7d1a-9a31-2b9979af1220',
                '018f5f8c-7f3b-7d1a-9a31-2b9979af1201', 9, 10, 1.0, 2.0, 3.0, 0, 'gps', 11
            )
            """.trimIndent(),
        )
        helper.close()

        val database = Room.databaseBuilder(context, ParuTrackerDatabase::class.java, DATABASE_NAME)
            .addMigrations(
                ParuTrackerDatabase.MIGRATION_1_2,
                ParuTrackerDatabase.MIGRATION_2_3,
            )
            .allowMainThreadQueries()
            .build()
        val migrated = database.observationDao()
            .findById("https://tracker.example", "018f5f8c-7f3b-7d1a-9a31-2b9979af1220")

        assertEquals("pending", migrated?.uploadState)
        assertEquals(0, migrated?.attemptCount)
        assertEquals(0L, migrated?.nextAttemptAtMs)
        database.openHelper.writableDatabase.query("SELECT * FROM timeline_days").close()
        database.openHelper.writableDatabase.query("SELECT * FROM response_cache").close()
        database.close()
    }

    private fun createVersionOne(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE observations (
                server_scope TEXT NOT NULL, id TEXT NOT NULL, client_instance_id TEXT NOT NULL,
                sequence_number INTEGER NOT NULL, captured_at_ms INTEGER NOT NULL,
                latitude REAL NOT NULL, longitude REAL NOT NULL, accuracy_m REAL NOT NULL,
                altitude_m REAL, vertical_accuracy_m REAL, speed_mps REAL, bearing_deg REAL,
                bearing_accuracy_deg REAL, activity_type TEXT, activity_confidence REAL,
                activity_source TEXT, battery_percent INTEGER, is_charging INTEGER,
                is_mock INTEGER NOT NULL, provider TEXT NOT NULL, client_timezone TEXT,
                metadata_json TEXT, created_at_ms INTEGER NOT NULL,
                PRIMARY KEY(server_scope, id)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE UNIQUE INDEX index_observations_device_sequence
            ON observations(server_scope, client_instance_id, sequence_number)
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE latest_locations (
                server_scope TEXT NOT NULL, circle_id TEXT NOT NULL, member_id TEXT NOT NULL,
                display_name TEXT NOT NULL, latitude REAL NOT NULL, longitude REAL NOT NULL,
                accuracy_m REAL NOT NULL, captured_at_ms INTEGER NOT NULL,
                activity_type TEXT NOT NULL, activity_confidence REAL, battery_percent INTEGER,
                sharing_enabled INTEGER NOT NULL, cached_at_ms INTEGER NOT NULL,
                PRIMARY KEY(server_scope, circle_id, member_id)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX index_latest_locations_server_scope_circle_id_captured_at_ms
            ON latest_locations(server_scope, circle_id, captured_at_ms)
            """.trimIndent(),
        )
    }

    private companion object {
        const val DATABASE_NAME = "migration-test.db"
    }
}
