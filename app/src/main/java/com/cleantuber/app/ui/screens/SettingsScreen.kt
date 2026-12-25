package com.cleantuber.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cleantuber.app.BuildConfig
import com.cleantuber.app.data.settings.AppSettings
import com.cleantuber.app.data.settings.AppThemeMode
import com.cleantuber.app.data.settings.AudioQualityPreference
import com.cleantuber.app.data.settings.VideoQualityPreference
import com.cleantuber.app.ui.theme.liquidGlass
import com.cleantuber.app.ui.theme.liquidGlassCard
import dev.chrisbanes.haze.HazeState

@Composable
fun SettingsScreen(
    settings: AppSettings,
    hazeState: HazeState?,
    bottomPadding: Dp,
    onThemeChange: (AppThemeMode) -> Unit,
    onMobileQualityChange: (VideoQualityPreference) -> Unit,
    onWifiQualityChange: (VideoQualityPreference) -> Unit,
    onAudioQualityChange: (AudioQualityPreference) -> Unit,
    onAutoPipOnLeaveChange: (Boolean) -> Unit,
    onEnableHdrChange: (Boolean) -> Unit = {},
    onAutoSwitchSdrInPipChange: (Boolean) -> Unit = {},
    onShowDebugStatsOverlayChange: (Boolean) -> Unit = {},
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        // Floating Liquid Glass Top Bar for Settings
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .height(54.dp)
                .liquidGlass(
                    hazeState = null,
                    shape = RoundedCornerShape(24.dp)
                )
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Quay lại",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Cài đặt",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding + 16.dp)
        ) {
            item {
                Text(
                    text = "Bạn có thể đặt giao diện và chất lượng phát trực tuyến ưu tiên làm chế độ mặc định cho mọi video.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)
                )
            }

            // Section 1: Theme (Light / Dark / System)
            item {
                SettingsSectionHeader("Giao diện")
                Column(modifier = Modifier.liquidGlassCard(RoundedCornerShape(18.dp))) {
                    SettingsRadioRow(
                        title = "Nền tối (Dark Mode)",
                        subtitle = "Giao diện kính lỏng nền tối dịu mắt",
                        selected = settings.themeMode == AppThemeMode.DARK,
                        onClick = { onThemeChange(AppThemeMode.DARK) }
                    )
                    SettingsDivider()
                    SettingsRadioRow(
                        title = "Nền sáng (Light Mode)",
                        subtitle = "Giao diện kính lỏng nền sáng trong trẻo",
                        selected = settings.themeMode == AppThemeMode.LIGHT,
                        onClick = { onThemeChange(AppThemeMode.LIGHT) }
                    )
                    SettingsDivider()
                    SettingsRadioRow(
                        title = "Theo hệ thống",
                        subtitle = "Tự động đổi theo chế độ sáng/tối của máy",
                        selected = settings.themeMode == AppThemeMode.SYSTEM,
                        onClick = { onThemeChange(AppThemeMode.SYSTEM) }
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            // Section 2: Mobile Data Video Quality
            item {
                SettingsSectionHeader("Chất lượng video trên mạng di động")
                Column(modifier = Modifier.liquidGlassCard(RoundedCornerShape(18.dp))) {
                    SettingsRadioRow(
                        title = "Tự động (khuyên dùng)",
                        subtitle = "Điều chỉnh để có trải nghiệm tuyệt vời nhất theo điều kiện của bạn",
                        selected = settings.mobileVideoQuality == VideoQualityPreference.AUTO,
                        onClick = { onMobileQualityChange(VideoQualityPreference.AUTO) }
                    )
                    SettingsDivider()
                    SettingsRadioRow(
                        title = "Chất lượng hình ảnh cao hơn",
                        subtitle = "Dùng nhiều dữ liệu hơn",
                        selected = settings.mobileVideoQuality == VideoQualityPreference.HIGHER_PICTURE_QUALITY,
                        onClick = { onMobileQualityChange(VideoQualityPreference.HIGHER_PICTURE_QUALITY) }
                    )
                    SettingsDivider()
                    SettingsRadioRow(
                        title = "Tiết kiệm dữ liệu",
                        subtitle = "Chất lượng hình ảnh thấp hơn",
                        selected = settings.mobileVideoQuality == VideoQualityPreference.DATA_SAVER,
                        onClick = { onMobileQualityChange(VideoQualityPreference.DATA_SAVER) }
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            // Section 3: Wi-Fi Video Quality
            item {
                SettingsSectionHeader("Chất lượng video trên mạng Wi-Fi")
                Column(modifier = Modifier.liquidGlassCard(RoundedCornerShape(18.dp))) {
                    SettingsRadioRow(
                        title = "Tự động (khuyên dùng)",
                        subtitle = "Điều chỉnh để có trải nghiệm tuyệt vời nhất theo điều kiện của bạn",
                        selected = settings.wifiVideoQuality == VideoQualityPreference.AUTO,
                        onClick = { onWifiQualityChange(VideoQualityPreference.AUTO) }
                    )
                    SettingsDivider()
                    SettingsRadioRow(
                        title = "Chất lượng hình ảnh cao hơn",
                        subtitle = "Dùng nhiều dữ liệu hơn",
                        selected = settings.wifiVideoQuality == VideoQualityPreference.HIGHER_PICTURE_QUALITY,
                        onClick = { onWifiQualityChange(VideoQualityPreference.HIGHER_PICTURE_QUALITY) }
                    )
                    SettingsDivider()
                    SettingsRadioRow(
                        title = "Tiết kiệm dữ liệu",
                        subtitle = "Chất lượng hình ảnh thấp hơn",
                        selected = settings.wifiVideoQuality == VideoQualityPreference.DATA_SAVER,
                        onClick = { onWifiQualityChange(VideoQualityPreference.DATA_SAVER) }
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            // Section 4: Audio Quality
            item {
                SettingsSectionHeader("Trình phát")
                Column(modifier = Modifier.liquidGlassCard(RoundedCornerShape(18.dp))) {
                    SettingsSwitchRow(
                        title = "Tự động bật hình trong hình khi thoát app",
                        subtitle = "Tự thu nhỏ video thành cửa sổ nổi khi bạn vuốt về màn hình chính.",
                        checked = settings.autoPipOnLeave,
                        onCheckedChange = onAutoPipOnLeaveChange
                    )
                    SettingsDivider()
                    SettingsSwitchRow(
                        title = "Bật video HDR (10-bit)",
                        subtitle = "Mặc định tắt để ưu tiên SDR. Chỉ bật trên máy có màn hình và decoder HDR10/HLG phần cứng.",
                        checked = settings.enableHdr,
                        onCheckedChange = onEnableHdrChange
                    )
                    SettingsDivider()
                    SettingsSwitchRow(
                        title = "Tự chuyển sang SDR khi ở cửa sổ nổi (PiP)",
                        subtitle = "Tránh làm đổi màu HDR sang màn hình chính hoặc ứng dụng khác khi thu nhỏ.",
                        checked = settings.autoSwitchSdrInPip,
                        enabled = settings.enableHdr,
                        onCheckedChange = onAutoSwitchSdrInPipChange
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            item {
                SettingsSectionHeader("Chất lượng âm thanh")
                Column(modifier = Modifier.liquidGlassCard(RoundedCornerShape(18.dp))) {
                    SettingsRadioRow(
                        title = "Chất lượng âm thanh cao hơn",
                        subtitle = "Ưu tiên luồng âm thanh bitrate cao nhất. Dùng nhiều dữ liệu hơn.",
                        selected = settings.audioQuality == AudioQualityPreference.HIGHER,
                        onClick = { onAudioQualityChange(AudioQualityPreference.HIGHER) }
                    )
                    SettingsDivider()
                    SettingsRadioRow(
                        title = "Bình thường",
                        subtitle = "Dùng ít dữ liệu hơn",
                        selected = settings.audioQuality == AudioQualityPreference.NORMAL,
                        onClick = { onAudioQualityChange(AudioQualityPreference.NORMAL) }
                    )
                }
            }

            if (BuildConfig.DEBUG) {
                item {
                    Spacer(modifier = Modifier.height(16.dp))
                    SettingsSectionHeader("Nâng cao (Debug)")
                    Column(modifier = Modifier.liquidGlassCard(RoundedCornerShape(18.dp))) {
                        SettingsSwitchRow(
                            title = "Hiện bảng thống kê phát (Stats for nerds)",
                            subtitle = "Chỉ khả dụng ở bản Debug. Mặc định ẩn khỏi giao diện player.",
                            checked = settings.showDebugStatsOverlay,
                            onCheckedChange = onShowDebugStatsOverlayChange
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = if (enabled) 1f else 0.45f)
            )
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.45f)
            )
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingsSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)
    )
}

@Composable
private fun SettingsRadioRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        RadioButton(
            selected = selected,
            onClick = onClick,
            colors = RadioButtonDefaults.colors(
                selectedColor = MaterialTheme.colorScheme.secondary,
                unselectedColor = MaterialTheme.colorScheme.onSurfaceVariant
            )
        )
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
}
