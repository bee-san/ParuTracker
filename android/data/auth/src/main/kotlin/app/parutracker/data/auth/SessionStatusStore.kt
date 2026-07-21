package app.parutracker.data.auth

import android.annotation.SuppressLint
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

data class ScopedSessionStatus(
    val serverVersion: String? = null,
    val mapStyleUrl: String? = null,
    val geocoderAttribution: String? = null,
    val lastSuccessfulSync: Instant? = null,
)

interface ScopedSessionStatusStore {
    fun get(serverScope: String): ScopedSessionStatus
    fun recordServerInfo(
        serverScope: String,
        version: String,
        mapStyleUrl: String?,
        geocoderAttribution: String?,
    )
    fun recordServerVersion(serverScope: String, version: String)
    fun recordSuccessfulSync(serverScope: String, completedAt: Instant)
    fun remove(serverScope: String)
}

@Singleton
@SuppressLint("ApplySharedPref", "UseKtx")
class PreferencesScopedSessionStatusStore @Inject constructor(
    @ApplicationContext context: Context,
) : ScopedSessionStatusStore {
    private val preferences = context.getSharedPreferences(
        STATUS_PREFERENCES,
        Context.MODE_PRIVATE,
    )

    override fun get(serverScope: String): ScopedSessionStatus {
        val prefix = preferencePrefix(serverScope)
        return ScopedSessionStatus(
            serverVersion = preferences.getString(prefix + VERSION_SUFFIX, null),
            mapStyleUrl = preferences.getString(prefix + MAP_STYLE_URL_SUFFIX, null),
            geocoderAttribution = preferences.getString(
                prefix + GEOCODER_ATTRIBUTION_SUFFIX,
                null,
            ),
            lastSuccessfulSync = preferences.getLong(prefix + LAST_SYNC_SUFFIX, NO_TIMESTAMP)
                .takeIf { it != NO_TIMESTAMP }
                ?.let(Instant::ofEpochMilli),
        )
    }

    override fun recordServerInfo(
        serverScope: String,
        version: String,
        mapStyleUrl: String?,
        geocoderAttribution: String?,
    ) {
        validateServerInfo(version, mapStyleUrl, geocoderAttribution)
        val prefix = preferencePrefix(serverScope)
        val editor = preferences.edit()
            .putString(prefix + VERSION_SUFFIX, version)
        if (mapStyleUrl == null) {
            editor.remove(prefix + MAP_STYLE_URL_SUFFIX)
        } else {
            editor.putString(prefix + MAP_STYLE_URL_SUFFIX, mapStyleUrl)
        }
        if (geocoderAttribution == null) {
            editor.remove(prefix + GEOCODER_ATTRIBUTION_SUFFIX)
        } else {
            editor.putString(prefix + GEOCODER_ATTRIBUTION_SUFFIX, geocoderAttribution)
        }
        check(editor.commit()) { "Unable to persist server configuration" }
    }

    override fun recordServerVersion(serverScope: String, version: String) {
        validateServerInfo(version, null, null)
        check(
            preferences.edit()
                .putString(preferencePrefix(serverScope) + VERSION_SUFFIX, version)
                .commit(),
        ) { "Unable to persist server version" }
    }

    override fun recordSuccessfulSync(serverScope: String, completedAt: Instant) {
        check(
            preferences.edit()
                .putLong(preferencePrefix(serverScope) + LAST_SYNC_SUFFIX, completedAt.toEpochMilli())
                .commit(),
        ) { "Unable to persist last successful sync" }
    }

    override fun remove(serverScope: String) {
        val prefix = preferencePrefix(serverScope)
        check(
            preferences.edit()
                .remove(prefix + VERSION_SUFFIX)
                .remove(prefix + MAP_STYLE_URL_SUFFIX)
                .remove(prefix + GEOCODER_ATTRIBUTION_SUFFIX)
                .remove(prefix + LAST_SYNC_SUFFIX)
                .commit(),
        ) { "Unable to clear scoped session status" }
    }

    private fun preferencePrefix(serverScope: String): String {
        require(serverScope.isNotBlank())
        return MessageDigest.getInstance("SHA-256")
            .digest(serverScope.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) } + "_"
    }

    private fun validateServerInfo(
        version: String,
        mapStyleUrl: String?,
        geocoderAttribution: String?,
    ) {
        require(version.isNotBlank() && version.length <= MAX_VERSION_LENGTH)
        require(mapStyleUrl == null || mapStyleUrl.isNotBlank() && mapStyleUrl.length <= MAX_URL_LENGTH)
        require(
            geocoderAttribution == null ||
                geocoderAttribution.isNotBlank() &&
                geocoderAttribution.length <= MAX_ATTRIBUTION_LENGTH,
        )
    }

    private companion object {
        const val STATUS_PREFERENCES = "scoped_session_status"
        const val VERSION_SUFFIX = "server_version"
        const val MAP_STYLE_URL_SUFFIX = "map_style_url"
        const val GEOCODER_ATTRIBUTION_SUFFIX = "geocoder_attribution"
        const val LAST_SYNC_SUFFIX = "last_successful_sync"
        const val MAX_VERSION_LENGTH = 64
        const val MAX_URL_LENGTH = 2_048
        const val MAX_ATTRIBUTION_LENGTH = 512
        const val NO_TIMESTAMP = Long.MIN_VALUE
    }
}
