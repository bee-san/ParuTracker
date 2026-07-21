package app.parutracker.core.network

import app.parutracker.core.network.dto.ProblemDto
import app.parutracker.core.network.dto.RealtimeLocationEventDto
import app.parutracker.core.network.dto.RealtimeResyncEventDto
import app.parutracker.core.network.dto.RealtimeSharingEventDto
import app.parutracker.core.network.model.ApiProblem
import app.parutracker.core.network.model.RealtimeEvent
import app.parutracker.core.network.model.toModel
import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

object ApiJson {
    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()
    private val mapType = Types.newParameterizedType(
        Map::class.java,
        String::class.java,
        Any::class.java,
    )
    private val mapAdapter: JsonAdapter<Map<String, Any?>> =
        moshi.adapter<Map<String, Any?>>(mapType).serializeNulls()

    fun <T : Any> encode(value: T, type: Class<T>): String =
        moshi.adapter(type).toJson(value)

    fun <T : Any> decode(json: String, type: Class<T>): T =
        moshi.adapter(type).failOnUnknown().fromJson(json)
            ?: throw ProtocolException("Response body was JSON null")

    fun problem(json: String): ApiProblem? = runCatching {
        decode(json, ProblemDto::class.java).toModel()
    }.getOrNull()

    fun realtimeEvent(json: String): RealtimeEvent {
        val probe = mapAdapter.fromJson(json)
            ?: throw ProtocolException("Realtime event was JSON null")
        return when (probe["type"]) {
            "location.updated" -> decode(json, RealtimeLocationEventDto::class.java).toModel()
            "sharing.changed" -> decode(json, RealtimeSharingEventDto::class.java).toModel()
            "resync_required" -> decode(json, RealtimeResyncEventDto::class.java).toModel()
            else -> throw ProtocolException("Unknown realtime event type")
        }
    }

    fun mergePatchBody(fields: Map<String, Any?>): RequestBody {
        require(fields.isNotEmpty())
        return mapAdapter.toJson(fields).toRequestBody(MERGE_PATCH_JSON)
    }

    private val MERGE_PATCH_JSON = "application/merge-patch+json; charset=UTF-8".toMediaType()
}
