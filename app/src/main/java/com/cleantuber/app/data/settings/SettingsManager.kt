package com.cleantuber.app.data.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class AppThemeMode {
    DARK,
    LIGHT,
    SYSTEM
}

enum class VideoQualityPreference {
    AUTO,
    HIGHER_PICTURE_QUALITY,
    DATA_SAVER
}

enum class AudioQualityPreference {
    HIGHER,
    NORMAL
}

data class AppSettings(
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val mobileVideoQuality: VideoQualityPreference = VideoQualityPreference.AUTO,
    val wifiVideoQuality: VideoQualityPreference = VideoQualityPreference.HIGHER_PICTURE_QUALITY,
    val audioQuality: AudioQualityPreference = AudioQualityPreference.NORMAL,
    // Mặc định tắt để chỉ vào PiP khi người dùng chủ động bấm nút cửa sổ nổi.
    val autoPipOnLeave: Boolean = false,
    // Mặc định tắt để Auto ưu tiên SDR, tránh làm chói toàn giao diện app.
    val enableHdr: Boolean = false,
    // Mặc định bật: tự chuyển tạm sang SDR khi vào cửa sổ nổi (PiP) để tránh đổi màu app ngoài.
    val autoSwitchSdrInPip: Boolean = true,
    // Chỉ có hiệu lực ở BuildConfig.DEBUG; mặc định tắt để không nổi đè lên video.
    val showDebugStatsOverlay: Boolean = false
)

data class UserProfile(val customName: String = "", val avatar: String = "default:01") {
    fun displayName(): String = customName.ifBlank { "Bạn" }
}

data class SavedChannel(val id: String, val title: String, val thumbnailUrl: String = "")

/**
 * Persists user preferences for theme (Light/Dark/System), mobile/Wi-Fi video quality,
 * and audio quality, exposing them reactively via StateFlow.
 */
class SettingsManager(context: Context) {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences by lazy {
        val legacy = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        runCatching {
            val key = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            val encrypted = EncryptedSharedPreferences.create(
                appContext,
                ENCRYPTED_PREFS_NAME,
                key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            if (encrypted.all.isEmpty()) {
                encrypted.edit().apply {
                    legacy.all.forEach { (name, value) ->
                        if (value is String) putString(name, value)
                        else if (value is Set<*>) putStringSet(name, value.filterIsInstance<String>().toSet())
                    }
                }.apply()
            }
            encrypted
        }.getOrElse { legacy }
    }

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()
    private val _profile = MutableStateFlow(loadProfile())
    val profile: StateFlow<UserProfile> = _profile.asStateFlow()
    private val _subscribedChannelIds = MutableStateFlow(
        prefs.getStringSet(KEY_SUBSCRIBED_CHANNELS, emptySet()).orEmpty().toSet()
    )
    val subscribedChannelIds: StateFlow<Set<String>> = _subscribedChannelIds.asStateFlow()
    private val _subscribedChannels = MutableStateFlow(loadSavedChannels())
    val subscribedChannels: StateFlow<List<SavedChannel>> = _subscribedChannels.asStateFlow()
    private val _pendingChannelSyncIds = MutableStateFlow(
        prefs.getStringSet(KEY_PENDING_CHANNEL_SYNC, emptySet()).orEmpty().toSet()
    )
    val pendingChannelSyncIds: StateFlow<Set<String>> = _pendingChannelSyncIds.asStateFlow()

    fun setChannelSubscribed(channelId: String, subscribed: Boolean, title: String = "", thumbnailUrl: String = "") {
        if (channelId.isBlank()) return
        val updated = _subscribedChannelIds.value.toMutableSet().apply {
            if (subscribed) add(channelId) else remove(channelId)
        }
        prefs.edit().putStringSet(KEY_SUBSCRIBED_CHANNELS, updated).apply()
        _subscribedChannelIds.value = updated
        val channels = _subscribedChannels.value.associateBy { it.id }.toMutableMap()
        if (subscribed) {
            val previous = channels[channelId]
            channels[channelId] = SavedChannel(
                id = channelId,
                title = title.ifBlank { previous?.title ?: channelId },
                thumbnailUrl = thumbnailUrl.ifBlank { previous?.thumbnailUrl.orEmpty() }
            )
        } else channels.remove(channelId)
        persistChannels(channels.values.toList())
        val pending = _pendingChannelSyncIds.value + channelId
        prefs.edit().putStringSet(KEY_PENDING_CHANNEL_SYNC, pending).apply()
        _pendingChannelSyncIds.value = pending
    }

    /** Merge YouTube's current subscription list while retaining local changes awaiting upload. */
    fun mergeRemoteSubscribedChannels(remoteChannels: List<SavedChannel>) {
        val pending = _pendingChannelSyncIds.value
        val merged = remoteChannels.associateBy { it.id }.toMutableMap()
        val localById = _subscribedChannels.value.associateBy { it.id }
        pending.forEach { id ->
            if (id in _subscribedChannelIds.value) {
                merged[id] = localById[id] ?: merged[id] ?: SavedChannel(id, id)
            } else merged.remove(id)
        }
        val channels = merged.values.toList()
        val ids = channels.mapTo(linkedSetOf()) { it.id }
        prefs.edit().putStringSet(KEY_SUBSCRIBED_CHANNELS, ids).apply()
        _subscribedChannelIds.value = ids
        persistChannels(channels)
    }

    private fun loadSavedChannels(): List<SavedChannel> {
        val parsed = runCatching {
            val array = JSONArray(prefs.getString(KEY_SUBSCRIBED_CHANNEL_DATA, "[]"))
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optString("id")
                if (id.isBlank()) null else SavedChannel(id, item.optString("title").ifBlank { id }, item.optString("thumbnail"))
            }
        }.getOrDefault(emptyList())
        val ids = prefs.getStringSet(KEY_SUBSCRIBED_CHANNELS, emptySet()).orEmpty()
        val parsedById = parsed.associateBy { it.id }
        return ids.map { id -> parsedById[id] ?: SavedChannel(id, id) }
    }

    private fun persistChannels(channels: List<SavedChannel>) {
        val array = JSONArray()
        channels.forEach { channel ->
            array.put(JSONObject().put("id", channel.id).put("title", channel.title).put("thumbnail", channel.thumbnailUrl))
        }
        prefs.edit().putString(KEY_SUBSCRIBED_CHANNEL_DATA, array.toString()).apply()
        _subscribedChannels.value = channels.distinctBy { it.id }
    }

    fun markChannelSynced(channelId: String) {
        val pending = _pendingChannelSyncIds.value - channelId
        prefs.edit().putStringSet(KEY_PENDING_CHANNEL_SYNC, pending).apply()
        _pendingChannelSyncIds.value = pending
    }

    fun setProfileName(name: String) {
        val value = cleanProfileName(name).take(40)
        prefs.edit().putString(KEY_PROFILE_NAME, value).apply()
        _profile.value = _profile.value.copy(customName = value)
    }

    fun setProfileAvatar(avatar: String) {
        prefs.edit().putString(KEY_PROFILE_AVATAR, avatar).apply()
        _profile.value = _profile.value.copy(avatar = avatar)
    }

    fun setThemeMode(mode: AppThemeMode) {
        prefs.edit().putString(KEY_THEME_MODE, mode.name).apply()
        _settings.value = _settings.value.copy(themeMode = mode)
    }

    fun setMobileVideoQuality(pref: VideoQualityPreference) {
        prefs.edit().putString(KEY_MOBILE_VIDEO_QUALITY, pref.name).apply()
        _settings.value = _settings.value.copy(mobileVideoQuality = pref)
    }

    fun setWifiVideoQuality(pref: VideoQualityPreference) {
        prefs.edit().putString(KEY_WIFI_VIDEO_QUALITY, pref.name).apply()
        _settings.value = _settings.value.copy(wifiVideoQuality = pref)
    }

    fun setAudioQuality(pref: AudioQualityPreference) {
        prefs.edit().putString(KEY_AUDIO_QUALITY, pref.name).apply()
        _settings.value = _settings.value.copy(audioQuality = pref)
    }

    fun setAutoPipOnLeave(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_PIP_ON_LEAVE, enabled).apply()
        _settings.value = _settings.value.copy(autoPipOnLeave = enabled)
    }

    fun setEnableHdr(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLE_HDR, enabled).apply()
        _settings.value = _settings.value.copy(enableHdr = enabled)
    }

    fun setAutoSwitchSdrInPip(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_SWITCH_SDR_IN_PIP, enabled).apply()
        _settings.value = _settings.value.copy(autoSwitchSdrInPip = enabled)
    }

    fun setShowDebugStatsOverlay(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_DEBUG_STATS_OVERLAY, enabled).apply()
        _settings.value = _settings.value.copy(showDebugStatsOverlay = enabled)
    }

    private fun loadSettings(): AppSettings {
        val theme = prefs.getString(KEY_THEME_MODE, AppThemeMode.SYSTEM.name)
            ?.let { runCatching { AppThemeMode.valueOf(it) }.getOrNull() }
            ?: AppThemeMode.SYSTEM

        val mobile = prefs.getString(KEY_MOBILE_VIDEO_QUALITY, VideoQualityPreference.AUTO.name)
            ?.let { runCatching { VideoQualityPreference.valueOf(it) }.getOrNull() }
            ?: VideoQualityPreference.AUTO

        val wifi = prefs.getString(KEY_WIFI_VIDEO_QUALITY, VideoQualityPreference.HIGHER_PICTURE_QUALITY.name)
            ?.let { runCatching { VideoQualityPreference.valueOf(it) }.getOrNull() }
            ?: VideoQualityPreference.HIGHER_PICTURE_QUALITY

        val audio = prefs.getString(KEY_AUDIO_QUALITY, AudioQualityPreference.NORMAL.name)
            ?.let { runCatching { AudioQualityPreference.valueOf(it) }.getOrNull() }
            ?: AudioQualityPreference.NORMAL

        return AppSettings(
            themeMode = theme,
            mobileVideoQuality = mobile,
            wifiVideoQuality = wifi,
            audioQuality = audio,
            autoPipOnLeave = prefs.getBoolean(KEY_AUTO_PIP_ON_LEAVE, false),
            enableHdr = prefs.getBoolean(KEY_ENABLE_HDR, false),
            autoSwitchSdrInPip = prefs.getBoolean(KEY_AUTO_SWITCH_SDR_IN_PIP, true),
            showDebugStatsOverlay = prefs.getBoolean(KEY_SHOW_DEBUG_STATS_OVERLAY, false)
        )
    }

    private fun loadProfile(): UserProfile {
        val storedName = prefs.getString(KEY_PROFILE_NAME, "").orEmpty()
        val name = cleanProfileName(storedName).take(40)
        if (storedName != name) prefs.edit().putString(KEY_PROFILE_NAME, name).apply()
        return UserProfile(
            customName = name,
            avatar = prefs.getString(KEY_PROFILE_AVATAR, "default:01").orEmpty().ifBlank { "default:01" }
        )
    }

    private fun cleanProfileName(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith('{')) return trimmed
        return runCatching {
            val json = JSONObject(trimmed)
            json.optString("simpleText").takeIf { it.isNotBlank() }
                ?: json.optJSONArray("runs")?.let { runs ->
                    buildString {
                        for (index in 0 until runs.length()) {
                            append(runs.optJSONObject(index)?.optString("text").orEmpty())
                        }
                    }.takeIf { it.isNotBlank() }
                }
                ?: json.optString("text").takeIf { it.isNotBlank() }
                ?: trimmed
        }.getOrDefault(trimmed).trim()
    }

    companion object {
        private const val PREFS_NAME = "cleantuber_settings"
        private const val ENCRYPTED_PREFS_NAME = "cleantuber_settings_secure"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_MOBILE_VIDEO_QUALITY = "mobile_video_quality"
        private const val KEY_WIFI_VIDEO_QUALITY = "wifi_video_quality"
        private const val KEY_AUDIO_QUALITY = "audio_quality"
        private const val KEY_AUTO_PIP_ON_LEAVE = "auto_pip_on_leave"
        private const val KEY_ENABLE_HDR = "enable_hdr"
        private const val KEY_AUTO_SWITCH_SDR_IN_PIP = "auto_switch_sdr_in_pip"
        private const val KEY_SHOW_DEBUG_STATS_OVERLAY = "show_debug_stats_overlay"
        private const val KEY_PROFILE_NAME = "profile_name"
        private const val KEY_PROFILE_AVATAR = "profile_avatar"
        private const val KEY_SUBSCRIBED_CHANNELS = "subscribed_channels"
        private const val KEY_SUBSCRIBED_CHANNEL_DATA = "subscribed_channel_data"
        private const val KEY_PENDING_CHANNEL_SYNC = "pending_channel_sync"
    }
}
