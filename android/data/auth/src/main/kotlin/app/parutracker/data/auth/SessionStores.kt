package app.parutracker.data.auth

import android.annotation.SuppressLint
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

interface ScopedTokenStore {
    fun put(serverScope: String, token: String)
    fun get(serverScope: String): String?
    fun remove(serverScope: String)
}

data class ActiveServerSession(
    val serverScope: String,
    val baseUrl: String,
    val allowInsecureHttp: Boolean,
    val userId: String,
    val deviceId: String,
    val clientInstanceId: String,
    val authFailed: Boolean,
)

interface ActiveSessionStore {
    fun current(): ActiveServerSession?
    fun clientInstanceId(): String
    fun activate(session: ActiveServerSession)
    fun markAuthFailed(serverScope: String)
    fun clear()
}

@Singleton
@SuppressLint("ApplySharedPref", "UseKtx")
class KeystoreScopedTokenStore @Inject constructor(
    @ApplicationContext context: Context,
) : ScopedTokenStore {
    private val preferences = context.getSharedPreferences(TOKEN_PREFERENCES, Context.MODE_PRIVATE)

    override fun put(serverScope: String, token: String) {
        require(token.isNotBlank())
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val ciphertext = cipher.doFinal(token.toByteArray(StandardCharsets.UTF_8))
        val encoded = Base64.encodeToString(cipher.iv + ciphertext, Base64.NO_WRAP)
        check(preferences.edit().putString(preferenceKey(serverScope), encoded).commit()) {
            "Unable to persist encrypted device token"
        }
    }

    override fun get(serverScope: String): String? {
        val encoded = preferences.getString(preferenceKey(serverScope), null) ?: return null
        return runCatching {
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            require(payload.size > IV_BYTES)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateKey(),
                GCMParameterSpec(GCM_TAG_BITS, payload.copyOfRange(0, IV_BYTES)),
            )
            String(cipher.doFinal(payload.copyOfRange(IV_BYTES, payload.size)), StandardCharsets.UTF_8)
        }.getOrElse {
            preferences.edit().remove(preferenceKey(serverScope)).commit()
            null
        }
    }

    override fun remove(serverScope: String) {
        preferences.edit().remove(preferenceKey(serverScope)).commit()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private fun preferenceKey(serverScope: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(serverScope.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private companion object {
        const val TOKEN_PREFERENCES = "scoped_device_tokens"
        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "parutracker_device_tokens_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val GCM_TAG_BITS = 128
    }
}

@Singleton
@SuppressLint("ApplySharedPref", "UseKtx")
class PreferencesActiveSessionStore @Inject constructor(
    @ApplicationContext context: Context,
) : ActiveSessionStore {
    private val preferences = context.getSharedPreferences(SESSION_PREFERENCES, Context.MODE_PRIVATE)

    override fun current(): ActiveServerSession? {
        val scope = preferences.getString(KEY_SCOPE, null) ?: return null
        return ActiveServerSession(
            serverScope = scope,
            baseUrl = preferences.getString(KEY_URL, null) ?: return null,
            allowInsecureHttp = preferences.getBoolean(KEY_INSECURE, false),
            userId = preferences.getString(KEY_USER, null) ?: return null,
            deviceId = preferences.getString(KEY_DEVICE, null) ?: return null,
            clientInstanceId = clientInstanceId(),
            authFailed = preferences.getBoolean(KEY_AUTH_FAILED, false),
        )
    }

    override fun activate(session: ActiveServerSession) {
        check(
            preferences.edit()
                .putString(KEY_SCOPE, session.serverScope)
                .putString(KEY_URL, session.baseUrl)
                .putBoolean(KEY_INSECURE, session.allowInsecureHttp)
                .putString(KEY_USER, session.userId)
                .putString(KEY_DEVICE, session.deviceId)
                .putBoolean(KEY_AUTH_FAILED, false)
                .putString(KEY_CLIENT_INSTANCE, session.clientInstanceId)
                .commit(),
        )
    }

    override fun markAuthFailed(serverScope: String) {
        if (preferences.getString(KEY_SCOPE, null) == serverScope) {
            preferences.edit().putBoolean(KEY_AUTH_FAILED, true).commit()
        }
    }

    override fun clear() {
        val clientId = clientInstanceId()
        preferences.edit().clear().putString(KEY_CLIENT_INSTANCE, clientId).commit()
    }

    override fun clientInstanceId(): String {
        preferences.getString(KEY_CLIENT_INSTANCE, null)?.let { return it }
        val generated = UUID.randomUUID().toString()
        check(preferences.edit().putString(KEY_CLIENT_INSTANCE, generated).commit())
        return generated
    }

    private companion object {
        const val SESSION_PREFERENCES = "active_server_session"
        const val KEY_SCOPE = "server_scope"
        const val KEY_URL = "base_url"
        const val KEY_INSECURE = "allow_insecure_http"
        const val KEY_USER = "user_id"
        const val KEY_DEVICE = "device_id"
        const val KEY_CLIENT_INSTANCE = "client_instance_id"
        const val KEY_AUTH_FAILED = "auth_failed"
    }
}
