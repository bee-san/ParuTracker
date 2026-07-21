package app.parutracker.core.network.model

import app.parutracker.core.network.dto.EnrollmentExchangeResponseDto
import app.parutracker.core.network.dto.SampleBatchResponseDto
import app.parutracker.core.network.dto.ServerInfoDto
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

data class ServerInfo(
    val version: String,
    val serverTime: Instant,
    val supportsV1: Boolean,
    val allowsInsecureHttp: Boolean,
    val samplesPerBatch: Int,
)

data class EnrolledDevice(
    val token: String,
    val userId: String,
    val deviceId: String,
    val userTimezone: String,
    val server: ServerInfo,
)

data class SampleRejection(
    val id: String,
    val code: String,
    val message: String,
)

data class SampleBatchOutcome(
    val acceptedIds: Set<String>,
    val duplicateIds: Set<String>,
    val rejected: List<SampleRejection>,
    val serverTime: Instant,
)

fun ServerInfoDto.toModel(): ServerInfo {
    require(name == "ParuTracker")
    require(SERVER_VERSION.matches(serverVersion))
    require(supportedApiVersions.isNotEmpty() && supportedApiVersions.distinct().size == supportedApiVersions.size)
    require(samplesAreValid())
    capabilities.mapStyleUrl?.let { require(URI(it).isAbsolute) }
    capabilities.geocoderAttribution?.let { require(it.length <= 512) }
    return ServerInfo(
        version = serverVersion,
        serverTime = Instant.parse(serverTime),
        supportsV1 = "v1" in supportedApiVersions,
        allowsInsecureHttp = capabilities.insecureHttp,
        samplesPerBatch = limits.samplesPerBatch,
    )
}

fun EnrollmentExchangeResponseDto.toModel(): EnrolledDevice {
    require(tokenType == "Bearer")
    require(deviceToken.length in 32..512 && TOKEN.matches(deviceToken))
    requireUuid(user.id)
    requireUuid(device.id)
    require(user.displayName.isNotBlank() && user.displayName.length <= 80)
    ZoneId.of(user.timezone)
    Instant.parse(user.createdAt)
    Instant.parse(device.createdAt)
    device.lastSeenAt?.let(Instant::parse)
    device.revokedAt?.let(Instant::parse)
    require(device.platform == "android" && device.isCurrent)
    return EnrolledDevice(
        token = deviceToken,
        userId = user.id,
        deviceId = device.id,
        userTimezone = user.timezone,
        server = server.toModel(),
    )
}

fun SampleBatchResponseDto.toModel(): SampleBatchOutcome {
    val accepted = acceptedIds.map(::requireUuid).toSet()
    val duplicates = duplicateIds.map(::requireUuid).toSet()
    require(accepted.size == acceptedIds.size)
    require(duplicates.size == duplicateIds.size)
    require(accepted.intersect(duplicates).isEmpty())
    require(rejected.size <= 500)
    val mappedRejected = rejected.map {
        requireUuid(it.id)
        require(it.code in REJECTION_CODES)
        require(it.message.isNotBlank() && it.message.length <= 512)
        SampleRejection(it.id, it.code, it.message)
    }
    require(mappedRejected.map { it.id }.distinct().size == mappedRejected.size)
    return SampleBatchOutcome(
        acceptedIds = accepted,
        duplicateIds = duplicates,
        rejected = mappedRejected,
        serverTime = Instant.parse(serverTime),
    )
}

private fun ServerInfoDto.samplesAreValid(): Boolean =
    limits.samplesPerBatch == 500 &&
        limits.batchCompressedBytes == 2_097_152 &&
        limits.batchDecompressedBytes == 10_485_760 &&
        limits.historyRangeDays in 1..366 &&
        limits.pageSizeMax == 100 &&
        limits.geojsonPointsMax in 2..10_000

private fun requireUuid(value: String): String {
    UUID.fromString(value)
    return value
}

private val SERVER_VERSION = Regex("^[0-9]+\\.[0-9]+\\.[0-9]+(?:[-+][0-9A-Za-z.-]+)?$")
private val TOKEN = Regex("^[A-Za-z0-9._~-]+$")
private val REJECTION_CODES = setOf(
    "invalid_sample",
    "timestamp_out_of_range",
    "duplicate_sequence",
    "coordinate_out_of_range",
    "non_finite_number",
    "metadata_not_allowed",
)
