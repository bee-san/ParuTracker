package app.parutracker.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import app.parutracker.core.database.entity.ObservationEntity
import kotlinx.coroutines.flow.Flow

data class RejectedObservation(
    val id: String,
    val code: String,
    val message: String,
)

@Dao
interface ObservationDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(observation: ObservationEntity)

    @Query(
        """
        SELECT COALESCE(MAX(sequence_number), -1)
        FROM observations
        WHERE server_scope = :serverScope AND client_instance_id = :clientInstanceId
        """,
    )
    suspend fun maxSequence(serverScope: String, clientInstanceId: String): Long

    @Query(
        """
        SELECT * FROM observations
        WHERE server_scope = :serverScope
          AND upload_state = 'pending'
          AND next_attempt_at_ms <= :nowMs
        ORDER BY sequence_number ASC, captured_at_ms ASC, id ASC
        LIMIT :limit
        """,
    )
    suspend fun queryPendingBatch(
        serverScope: String,
        nowMs: Long,
        limit: Int,
    ): List<ObservationEntity>

    @Transaction
    suspend fun pendingBatch(
        serverScope: String,
        nowMs: Long,
        limit: Int = MAX_BATCH_SIZE,
    ): List<ObservationEntity> =
        queryPendingBatch(serverScope, nowMs, limit.coerceIn(1, MAX_BATCH_SIZE))

    @Query(
        """
        SELECT COUNT(*) FROM observations
        WHERE server_scope = :serverScope AND upload_state = 'pending'
        """,
    )
    fun observePendingCount(serverScope: String): Flow<Int>

    @Query(
        """
        UPDATE observations
        SET attempt_count = attempt_count + 1,
            last_attempt_at_ms = :attemptedAtMs,
            next_attempt_at_ms = :nextAttemptAtMs,
            last_error_code = :errorCode,
            last_error_message = :errorMessage
        WHERE server_scope = :serverScope AND id IN (:ids) AND upload_state = 'pending'
        """,
    )
    suspend fun recordAttempt(
        serverScope: String,
        ids: List<String>,
        attemptedAtMs: Long,
        nextAttemptAtMs: Long,
        errorCode: String?,
        errorMessage: String?,
    ): Int

    @Query(
        """
        UPDATE observations
        SET last_error_code = :errorCode,
            last_error_message = :errorMessage
        WHERE server_scope = :serverScope AND id IN (:ids) AND upload_state = 'pending'
        """,
    )
    suspend fun recordFailure(
        serverScope: String,
        ids: List<String>,
        errorCode: String,
        errorMessage: String?,
    ): Int

    @Query(
        """
        SELECT COUNT(*) FROM observations
        WHERE server_scope = :serverScope AND upload_state = 'pending'
        """,
    )
    suspend fun pendingCount(serverScope: String): Int

    @Query(
        """
        UPDATE observations
        SET upload_state = 'rejected',
            next_attempt_at_ms = 9223372036854775807,
            last_error_code = :code,
            last_error_message = :message
        WHERE server_scope = :serverScope AND id = :id AND upload_state = 'pending'
        """,
    )
    suspend fun markRejected(serverScope: String, id: String, code: String, message: String): Int

    @Query("DELETE FROM observations WHERE server_scope = :serverScope AND id IN (:ids)")
    suspend fun deleteAcknowledged(serverScope: String, ids: List<String>): Int

    @Query("SELECT id FROM observations WHERE server_scope = :serverScope AND id IN (:ids)")
    suspend fun existingIds(serverScope: String, ids: List<String>): List<String>

    @Query("SELECT * FROM observations WHERE server_scope = :serverScope AND id = :id")
    suspend fun findById(serverScope: String, id: String): ObservationEntity?

    @Transaction
    suspend fun applyServerResponse(
        serverScope: String,
        requestedIds: Set<String>,
        acknowledgedIds: Set<String>,
        rejected: List<RejectedObservation>,
    ) {
        require(acknowledgedIds.all(requestedIds::contains)) {
            "Server acknowledged an observation outside the uploaded batch"
        }
        require(rejected.all { it.id in requestedIds }) {
            "Server rejected an observation outside the uploaded batch"
        }
        require(acknowledgedIds.intersect(rejected.mapTo(mutableSetOf()) { it.id }).isEmpty()) {
            "An observation cannot be acknowledged and rejected"
        }
        val responseIds = acknowledgedIds + rejected.map { it.id }
        require(responseIds == requestedIds) {
            "Server response did not account for every uploaded observation"
        }
        require(existingIds(serverScope, requestedIds.toList()).toSet() == requestedIds) {
            "Uploaded observations changed before acknowledgement"
        }

        rejected.forEach {
            check(markRejected(serverScope, it.id, it.code, it.message) == 1)
        }
        if (acknowledgedIds.isNotEmpty()) {
            check(deleteAcknowledged(serverScope, acknowledgedIds.toList()) == acknowledgedIds.size)
        }
    }

    companion object {
        const val MAX_BATCH_SIZE = 500
    }
}
