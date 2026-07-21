package app.parutracker.core.network

import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.Moshi
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import retrofit2.Converter
import retrofit2.Retrofit
import java.lang.reflect.Type

class StrictMoshiConverterFactory(
    private val moshi: Moshi,
) : Converter.Factory() {
    override fun responseBodyConverter(
        type: Type,
        annotations: Array<out Annotation>,
        retrofit: Retrofit,
    ): Converter<ResponseBody, *> {
        val adapter = moshi.adapter<Any>(type).failOnUnknown()
        return Converter { body ->
            body.use {
                adapter.fromJson(it.source())
                    ?: throw ProtocolException("Response body was JSON null")
            }
        }
    }

    override fun requestBodyConverter(
        type: Type,
        parameterAnnotations: Array<out Annotation>,
        methodAnnotations: Array<out Annotation>,
        retrofit: Retrofit,
    ): Converter<*, RequestBody> {
        val adapter: JsonAdapter<Any> = moshi.adapter(type)
        return Converter<Any, RequestBody> { value ->
            adapter.toJson(value).toRequestBody(JSON)
        }
    }

    private companion object {
        val JSON = "application/json; charset=UTF-8".toMediaType()
    }
}

class ProtocolException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)
