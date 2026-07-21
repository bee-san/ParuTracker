package app.parutracker.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

@Entity(
    tableName = "response_cache",
    primaryKeys = ["server_scope", "cache_key"],
)
data class ResponseCacheEntity(
    @ColumnInfo(name = "server_scope") val serverScope: String,
    @ColumnInfo(name = "cache_key") val cacheKey: String,
    @ColumnInfo(name = "etag") val etag: String?,
    @ColumnInfo(name = "payload_json") val payloadJson: String,
    @ColumnInfo(name = "cached_at_ms") val cachedAtMs: Long,
)
