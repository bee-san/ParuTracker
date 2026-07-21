package app.parutracker.data.tracking

import androidx.sqlite.db.SupportSQLiteDatabase

internal object ObservationSequenceStore {
    fun reserve(
        database: SupportSQLiteDatabase,
        serverScope: String,
        clientInstanceId: String,
        queuedNextSequence: Long,
        nowMs: Long,
    ): Long {
        database.execSQL(CREATE_COUNTER_TABLE)
        val initialSequence = maxOf(queuedNextSequence, nowMs.coerceAtLeast(0))
        database.execSQL(
            """
            INSERT OR IGNORE INTO observation_sequence_counters (
                server_scope,
                client_instance_id,
                next_sequence
            ) VALUES (?, ?, ?)
            """.trimIndent(),
            arrayOf<Any?>(serverScope, clientInstanceId, initialSequence),
        )
        val sequence = database.query(
            """
            SELECT next_sequence
            FROM observation_sequence_counters
            WHERE server_scope = ? AND client_instance_id = ?
            """.trimIndent(),
            arrayOf<Any?>(serverScope, clientInstanceId),
        ).use { cursor ->
            check(cursor.moveToFirst()) { "Observation sequence counter was not created" }
            cursor.getLong(0)
        }
        check(sequence in 0 until Long.MAX_VALUE) { "Observation sequence overflow" }
        database.execSQL(
            """
            UPDATE observation_sequence_counters
            SET next_sequence = ?
            WHERE server_scope = ? AND client_instance_id = ?
            """.trimIndent(),
            arrayOf<Any?>(sequence + 1, serverScope, clientInstanceId),
        )
        return sequence
    }

    private const val CREATE_COUNTER_TABLE = """
        CREATE TABLE IF NOT EXISTS observation_sequence_counters (
            server_scope TEXT NOT NULL,
            client_instance_id TEXT NOT NULL,
            next_sequence INTEGER NOT NULL CHECK (next_sequence >= 0),
            PRIMARY KEY (server_scope, client_instance_id)
        )
    """
}
