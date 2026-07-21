package app.parutracker.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import app.parutracker.core.database.entity.ResponseCacheEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ResponseCacheDao {
    @Query(
        """
        SELECT * FROM response_cache
        WHERE server_scope = :serverScope AND cache_key = :cacheKey
        """,
    )
    suspend fun get(serverScope: String, cacheKey: String): ResponseCacheEntity?

    @Query(
        """
        SELECT * FROM response_cache
        WHERE server_scope = :serverScope AND cache_key = :cacheKey
        """,
    )
    fun observe(serverScope: String, cacheKey: String): Flow<ResponseCacheEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: ResponseCacheEntity)

    @Query(
        """
        DELETE FROM response_cache
        WHERE server_scope = :serverScope AND cache_key = :cacheKey
        """,
    )
    suspend fun delete(serverScope: String, cacheKey: String)

    @Query(
        """
        DELETE FROM response_cache
        WHERE server_scope = :serverScope
          AND substr(cache_key, 1, length(:prefix)) = :prefix
        """,
    )
    suspend fun deletePrefix(serverScope: String, prefix: String)

    @Query("DELETE FROM response_cache WHERE server_scope = :serverScope")
    suspend fun clearServer(serverScope: String)
}
