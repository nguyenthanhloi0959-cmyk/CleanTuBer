package com.cleantuber.app.data.auth

import android.content.Context
import android.content.SharedPreferences
import android.webkit.CookieManager
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest

/**
 * Manages YouTube authentication state, encrypted cookie storage, and InnerTube SAPISIDHASH generation.
 */
class AuthManager(context: Context) {

    private val appContext = context.applicationContext

    private val masterKey: MasterKey by lazy {
        MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
    }

    private val prefs: SharedPreferences by lazy {
        runCatching {
            EncryptedSharedPreferences.create(
                appContext,
                PREFS_FILE_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }.getOrElse {
            appContext.deleteSharedPreferences(PREFS_FILE_NAME)
            runCatching {
                EncryptedSharedPreferences.create(
                    appContext,
                    PREFS_FILE_NAME,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
            }.getOrElse {
                appContext.getSharedPreferences("${PREFS_FILE_NAME}_fallback", Context.MODE_PRIVATE)
            }
        }
    }

    private val _isLoggedIn = MutableStateFlow(hasValidSession())
    val isLoggedIn: StateFlow<Boolean> = _isLoggedIn.asStateFlow()

    /**
     * Parses and persists the YouTube cookie string into EncryptedSharedPreferences.
     * Returns true if a usable SAPISID (or __Secure-3PAPISID) token was found.
     */
    fun saveCookies(rawCookieString: String): Boolean {
        val cleaned = rawCookieString.trim()
        if (cleaned.isEmpty()) return false

        val sapisid = extractSapisid(cleaned) ?: return false

        prefs.edit()
            .putString(KEY_COOKIES, cleaned)
            .putString(KEY_SAPISID, sapisid)
            .putString(KEY_AUTH_USER, DEFAULT_AUTH_USER)
            .apply()

        _isLoggedIn.value = true
        return true
    }

    fun getCookies(): String? = prefs.getString(KEY_COOKIES, null)

    fun getSapisid(): String? = prefs.getString(KEY_SAPISID, null)

    fun getAuthUser(): String = prefs.getString(KEY_AUTH_USER, DEFAULT_AUTH_USER) ?: DEFAULT_AUTH_USER

    fun hasValidSession(): Boolean {
        val cookies = getCookies()
        val sapisid = getSapisid()
        return !cookies.isNullOrBlank() && !sapisid.isNullOrBlank()
    }

    /**
     * Generates the InnerTube SAPISIDHASH Authorization header value:
     * `SAPISIDHASH <timestamp>_<sha1(timestamp + " " + SAPISID + " " + origin)>`
     */
    fun generateSapisidHash(
        origin: String = YOUTUBE_ORIGIN,
        timestampSeconds: Long = System.currentTimeMillis() / 1000L
    ): String? {
        val sapisid = getSapisid() ?: return null
        val payload = "$timestampSeconds $sapisid $origin"
        val digest = MessageDigest.getInstance("SHA-1")
            .digest(payload.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
        return "SAPISIDHASH ${timestampSeconds}_$hex"
    }

    /**
     * Builds the complete set of authentication headers required by YouTube InnerTube API.
     */
    fun buildInnerTubeAuthHeaders(origin: String = YOUTUBE_ORIGIN): Map<String, String> {
        val cookies = getCookies() ?: return emptyMap()
        val sapisidHash = generateSapisidHash(origin = origin) ?: return emptyMap()

        return linkedMapOf(
            "Cookie" to cookies,
            "Origin" to origin,
            "Referer" to "$origin/",
            "X-Goog-AuthUser" to getAuthUser(),
            "Authorization" to sapisidHash
        )
    }

    /**
     * Clears stored credentials and WebView cookies.
     */
    fun logout() {
        prefs.edit().clear().apply()
        runCatching {
            CookieManager.getInstance().apply {
                removeAllCookies(null)
                flush()
            }
        }
        _isLoggedIn.value = false
    }

    companion object {
        const val YOUTUBE_ORIGIN = "https://www.youtube.com"
        const val LOGIN_URL = "https://accounts.google.com/ServiceLogin?service=youtube"
        private const val PREFS_FILE_NAME = "cleantuber_secure_auth"
        private const val KEY_COOKIES = "youtube_cookies"
        private const val KEY_SAPISID = "youtube_sapisid"
        private const val KEY_AUTH_USER = "youtube_auth_user"
        private const val DEFAULT_AUTH_USER = "0"

        /**
         * Extracts SAPISID, falling back to __Secure-3PAPISID or __Secure-1PAPISID if absent.
         */
        fun extractSapisid(cookieHeader: String): String? {
            val cookieMap = cookieHeader.split(";")
                .mapNotNull { part ->
                    val idx = part.indexOf('=')
                    if (idx <= 0) null
                    else part.substring(0, idx).trim() to part.substring(idx + 1).trim()
                }
                .toMap()

            return cookieMap["SAPISID"]?.takeIf { it.isNotBlank() }
                ?: cookieMap["__Secure-3PAPISID"]?.takeIf { it.isNotBlank() }
                ?: cookieMap["__Secure-1PAPISID"]?.takeIf { it.isNotBlank() }
        }
    }
}
