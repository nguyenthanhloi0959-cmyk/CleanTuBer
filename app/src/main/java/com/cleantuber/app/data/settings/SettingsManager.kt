package com.cleantuber.app.data.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
    val themeMode: AppThemeMode = AppThemeMode.DARK,
    val mobileVideoQuality: VideoQualityPreference = VideoQualityPreference.AUTO,
    val wifiVideoQuality: VideoQualityPreference = VideoQualityPreference.HIGHER_PICTURE_QUALITY,
    val audioQuality: AudioQualityPreference = AudioQualityPreference.NORMAL
)

/**
 * Persists user preferences for theme (Light/Dark/System), mobile/Wi-Fi video quality,
 * and audio quality, exposing them reactively via StateFlow.
 */
class SettingsManager(context: Context) {

    private val prefs: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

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

    private fun loadSettings(): AppSettings {
        val theme = prefs.getString(KEY_THEME_MODE, AppThemeMode.DARK.name)
            ?.let { runCatching { AppThemeMode.valueOf(it) }.getOrNull() }
            ?: AppThemeMode.DARK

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
            audioQuality = audio
        )
    }

    companion object {
        private const val PREFS_NAME = "cleantuber_settings"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_MOBILE_VIDEO_QUALITY = "mobile_video_quality"
        private const val KEY_WIFI_VIDEO_QUALITY = "wifi_video_quality"
        private const val KEY_AUDIO_QUALITY = "audio_quality"
    }
}
