package app.parutracker.core.network

import okhttp3.Interceptor
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.GzipSink
import okio.buffer

class BearerAuthInterceptor(
    private val token: String,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request().newBuilder()
            .header("Authorization", "Bearer $token")
            .build()
        return chain.proceed(request)
    }
}

class GzipRequestInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val body = original.body
        if (body == null || original.header("Content-Encoding") != "gzip") {
            return chain.proceed(original)
        }
        val compressed = object : RequestBody() {
            override fun contentType() = body.contentType()
            override fun contentLength(): Long = -1
            override fun writeTo(sink: BufferedSink) {
                GzipSink(sink).buffer().use(body::writeTo)
            }
        }
        return chain.proceed(
            original.newBuilder()
                .removeHeader("Content-Length")
                .method(original.method, compressed)
                .build(),
        )
    }
}
