package app.parutracker.core.network

import app.parutracker.core.network.dto.LocationSampleDto
import app.parutracker.core.network.dto.SampleBatchRequestDto
import app.parutracker.core.network.model.toModel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream
import javax.net.ssl.SSLHandshakeException

class ServerClientFactoryTest {
    private lateinit var server: MockWebServer
    private val factory = ServerClientFactory()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun strictDecoderRejectsUnknownResponseProperties() {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                serverInfoJson().replace("\"name\":", "\"unknown\":true,\"name\":"),
            ),
        )
        val api = factory.createEnrollmentClient(server.url("/").toString(), true).enrollmentApi

        assertThrows(Exception::class.java) {
            runBlocking { api.serverInfo() }
        }
    }

    @Test
    fun authenticatedUploadAddsBearerAndGzipAndDecodesResponse() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "accepted_ids":["018f5f8c-7f3b-7d1a-9a31-2b9979af1220"],
                  "duplicate_ids":[],
                  "rejected":[],
                  "server_time":"2026-07-21T12:00:08Z",
                  "next_cursor":null
                }
                """.trimIndent(),
            ),
        )
        val api = requireNotNull(
            factory.createAuthenticatedClient(server.url("/").toString(), true, "secret-token")
                .samplesApi,
        )

        val response = api.upload(
            "batch-key-123456",
            SampleBatchRequestDto(
                listOf(
                    LocationSampleDto(
                        id = "018f5f8c-7f3b-7d1a-9a31-2b9979af1220",
                        sequenceNumber = 1,
                        capturedAt = "2026-07-21T12:00:00Z",
                        latitude = 1.0,
                        longitude = 2.0,
                        accuracyMetres = 3.0,
                        altitudeMetres = null,
                        verticalAccuracyMetres = null,
                        speedMetresPerSecond = null,
                        bearingDegrees = null,
                        bearingAccuracyDegrees = null,
                        activity = null,
                        batteryPercent = null,
                        isCharging = null,
                        isMock = false,
                        provider = "gps",
                        clientTimezone = null,
                        metadata = null,
                    ),
                ),
            ),
        )

        assertTrue(response.isSuccessful)
        val request = server.takeRequest()
        assertEquals("Bearer secret-token", request.getHeader("Authorization"))
        assertEquals("gzip", request.getHeader("Content-Encoding"))
        val json = GZIPInputStream(ByteArrayInputStream(request.body.readByteArray()))
            .bufferedReader()
            .use { it.readText() }
        assertTrue(json.contains("\"sequence_number\":1"))
    }

    @Test
    fun insecureHttpRequiresExplicitApproval() {
        assertThrows(InsecureHttpNotAllowedException::class.java) {
            factory.createEnrollmentClient(server.url("/").toString(), false)
        }
        assertEquals(
            ConnectionFailure.CertificateRejected,
            classifyConnectionFailure(SSLHandshakeException("certificate")),
        )
    }

    @Test
    fun authenticatedReadAddsBearerHeader() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "user":{
                    "id":"018f5f8c-7f3b-7d1a-9a31-2b9979af1202",
                    "display_name":"Alex",
                    "timezone":"Europe/Paris",
                    "created_at":"2026-07-21T11:59:58Z"
                  },
                  "device":{
                    "id":"018f5f8c-7f3b-7d1a-9a31-2b9979af1203",
                    "name":"Pixel",
                    "platform":"android",
                    "app_version":"1.0.0",
                    "created_at":"2026-07-21T11:59:58Z",
                    "last_seen_at":null,
                    "revoked_at":null,
                    "is_current":true
                  }
                }
                """.trimIndent(),
            ),
        )
        val api = requireNotNull(
            factory.createAuthenticatedClient(server.url("/").toString(), true, "read-token")
                .authenticatedApi,
        )

        assertTrue(api.me().isSuccessful)

        assertEquals("Bearer read-token", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun converterFailureIsInvalidResponseRatherThanOfflineTransport() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                serverInfoJson().replace("\"name\":", "\"unknown\":true,\"name\":"),
            ),
        )
        val api = factory.createEnrollmentClient(server.url("/").toString(), true).enrollmentApi

        val result = performApiCall({ api.serverInfo() }, { it.toModel() })

        assertTrue(
            result is ApiCallResult.Failure &&
                result.failure is ApiFailure.InvalidResponse,
        )
    }

    private fun serverInfoJson(): String =
        """
        {
          "name":"ParuTracker",
          "server_version":"1.0.0",
          "supported_api_versions":["v1"],
          "server_time":"2026-07-21T12:00:00Z",
          "capabilities":{
            "websocket":true,
            "exports":true,
            "deletion":true,
            "reverse_geocoding":false,
            "map_style_url":null,
            "geocoder_attribution":null,
            "insecure_http":true
          },
          "limits":{
            "samples_per_batch":500,
            "batch_compressed_bytes":2097152,
            "batch_decompressed_bytes":10485760,
            "history_range_days":31,
            "page_size_max":100,
            "geojson_points_max":10000
          }
        }
        """.trimIndent()
}
