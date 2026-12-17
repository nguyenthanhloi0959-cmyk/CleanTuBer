package com.cleantuber.app.ui.screens

import android.net.Uri
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.cleantuber.app.data.settings.UserProfile
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import com.cleantuber.app.BuildConfig
import com.cleantuber.app.R
import com.cleantuber.app.data.repository.FeedVideoItem
import com.cleantuber.app.ui.components.FeedListContent
import com.cleantuber.app.ui.theme.liquidGlassCard
import com.cleantuber.app.ui.theme.LocalIsDarkTheme
import com.cleantuber.app.ui.viewmodel.TabFeedState

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun LibraryHistoryScreen(
    isLoggedIn: Boolean,
    profile: UserProfile,
    onProfileNameChange: (String) -> Unit,
    onProfileAvatarChange: (String) -> Unit,
    state: TabFeedState,
    topPadding: Dp = 0.dp,
    bottomPadding: Dp,
    updateStatusMessage: String? = null,
    onCheckUpdateClick: () -> Unit = {},
    onOpenSettingsClick: () -> Unit = {},
    onLoginClick: () -> Unit,
    onLogoutClick: () -> Unit,
    onVideoClick: (FeedVideoItem) -> Unit,
    onChannelClick: (FeedVideoItem) -> Unit = {},
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit
) {
    var showProfileEditor by remember { mutableStateOf(false) }
    var editedName by remember(profile.customName) { mutableStateOf(profile.customName) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val avatarPath = withContext(Dispatchers.IO) {
                    runCatching {
                        val directory = java.io.File(context.filesDir, "profile")
                        check((directory.isDirectory || directory.mkdirs()) && directory.isDirectory) {
                            "Không thể tạo thư mục ảnh hồ sơ."
                        }
                        val temporary = java.io.File(directory, "avatar-${System.currentTimeMillis()}.tmp")
                        val image = java.io.File(directory, "avatar-${System.currentTimeMillis()}.jpg")
                        try {
                            val input = context.contentResolver.openInputStream(uri)
                                ?: error("Không thể đọc ảnh đã chọn.")
                            input.use { source ->
                                temporary.outputStream().use { output -> source.copyTo(output) }
                            }
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeFile(temporary.absolutePath, bounds)
                            check(bounds.outWidth > 0 && bounds.outHeight > 0) { "Tệp đã chọn không phải ảnh hợp lệ." }
                            check(temporary.renameTo(image)) { "Không thể lưu ảnh hồ sơ." }
                            image.absolutePath
                        } finally {
                            temporary.delete()
                        }
                    }.getOrNull()
                }
                avatarPath?.let { onProfileAvatarChange("file:$it") }
            }
        }
    }

    PullToRefreshBox(
        isRefreshing = state.isLoading && state.items.isNotEmpty(),
        onRefresh = onRefresh
    ) {
        FeedListContent(
            state = state,
            emptyMessage = if (isLoggedIn) {
                "Chưa tìm thấy video đã xem. Lịch sử tài khoản sẽ xuất hiện nếu tính năng lịch sử xem đang bật; video xem trong CleanTuBer được lưu trên thiết bị."
            } else {
                "Video xem trong CleanTuBer vẫn được lưu trên thiết bị. Đăng nhập CleanTuber để tải thêm lịch sử tài khoản."
            },
            topContentPadding = topPadding,
            bottomContentPadding = bottomPadding,
            onVideoClick = onVideoClick,
            onChannelClick = onChannelClick,
            onLoadMore = onLoadMore,
            onRetry = onRefresh,
            headerContent = {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlassCard(RoundedCornerShape(18.dp))
                            .clickable { showProfileEditor = true }
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ProfileAvatar(profile.avatar, Modifier.size(58.dp))
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text("Xin chào, ${profile.displayName()}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text("Chỉnh sửa hồ sơ", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlassCard(RoundedCornerShape(18.dp))
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isLoggedIn) "Đã đăng nhập CleanTuber" else "Chưa đăng nhập CleanTuber",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = if (isLoggedIn) {
                                    "Lịch sử tài khoản được tải về khi làm mới. Tiến độ xem trong CleanTuBer được lưu riêng trên thiết bị."
                                } else {
                                    "Đăng nhập để đồng bộ video từ kênh đăng ký và lịch sử xem trên tài khoản."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (isLoggedIn) {
                            OutlinedButton(onClick = onLogoutClick) {
                                Text("Đăng xuất")
                            }
                        } else {
                            Button(onClick = onLoginClick) {
                                Text("Đăng nhập CleanTuber")
                            }
                        }
                    }

                    state.error?.takeIf { state.items.isNotEmpty() }?.let { message ->
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Không làm mới được dữ liệu YouTube: $message",
                            modifier = Modifier.padding(horizontal = 4.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlassCard(RoundedCornerShape(16.dp))
                            .clickable(onClick = onOpenSettingsClick)
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Cài đặt",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Giao diện Sáng/Tối, chất lượng video & âm thanh",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Cài đặt",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlassCard(RoundedCornerShape(16.dp))
                            .clickable(onClick = onCheckUpdateClick)
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Kiểm tra cập nhật (v${BuildConfig.VERSION_NAME})",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            if (!updateStatusMessage.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = updateStatusMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Icon(
                            imageVector = Icons.Default.SystemUpdate,
                            contentDescription = "Kiểm tra cập nhật",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Lịch sử xem",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        IconButton(onClick = onRefresh) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Làm mới lịch sử",
                                tint = MaterialTheme.colorScheme.onBackground
                            )
                        }
                    }
                }
            }
        )
    }

    if (showProfileEditor) {
        ModalBottomSheet(
            onDismissRequest = { showProfileEditor = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            val scrollState = rememberScrollState()
            val actionsBringIntoView = remember { BringIntoViewRequester() }
            var isNameFieldFocused by remember { mutableStateOf(false) }
            val isDarkTheme = LocalIsDarkTheme.current
            val profileActionContent = if (isDarkTheme) Color.White else MaterialTheme.colorScheme.onSurface
            val profileActionContainer = if (isDarkTheme) Color.White.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant
            val profileActionBorder = if (isDarkTheme) Color.White.copy(alpha = 0.72f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
            val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
            LaunchedEffect(isNameFieldFocused, imeBottom > 0) {
                if (isNameFieldFocused && imeBottom > 0) {
                    delay(120)
                    scrollState.animateScrollTo(scrollState.maxValue)
                    actionsBringIntoView.bringIntoView()
                }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.92f)
                    .imePadding()
                    .navigationBarsPadding()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                Text("Ảnh đại diện", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                Column {
                    (0..1).forEach { rowIndex ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            (1..3).forEach { columnIndex ->
                                val index = rowIndex * 3 + columnIndex
                                val key = "default:${index.toString().padStart(2, '0')}"
                                ProfileAvatar(
                                    key,
                                    Modifier.padding(8.dp).size(76.dp).clip(CircleShape).clickable {
                                        onProfileAvatarChange(key)
                                    }
                                )
                            }
                        }
                    }
                }
                OutlinedButton(
                    onClick = {
                        photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    shape = RoundedCornerShape(24.dp),
                    border = BorderStroke(1.dp, profileActionBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = profileActionContainer,
                        contentColor = profileActionContent
                    ),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 18.dp, vertical = 13.dp)
                ) {
                    Icon(Icons.Rounded.PhotoLibrary, contentDescription = null)
                    Spacer(Modifier.width(10.dp))
                    Text("Chọn ảnh từ thư viện", fontWeight = FontWeight.SemiBold)
                }
                OutlinedTextField(
                    value = editedName,
                    onValueChange = { editedName = it.take(40) },
                    label = { Text("Tên hiển thị") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp)
                        .onFocusChanged { focusState ->
                            isNameFieldFocused = focusState.isFocused
                        }
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 10.dp).bringIntoViewRequester(actionsBringIntoView),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { editedName = ""; onProfileNameChange("") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(22.dp),
                        border = BorderStroke(1.dp, profileActionBorder),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = profileActionContainer,
                            contentColor = profileActionContent
                        )
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Khôi phục")
                    }
                    Button(
                        onClick = { onProfileNameChange(editedName); showProfileEditor = false },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(22.dp)
                    ) { Text("Lưu") }
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }
}

@Composable
fun ProfileAvatar(avatar: String, modifier: Modifier = Modifier) {
    when {
        avatar.startsWith("file:") -> AsyncImage(
            model = avatar.removePrefix("file:"), contentDescription = "Ảnh đại diện",
            modifier = modifier.clip(CircleShape), contentScale = ContentScale.Crop,
            error = painterResource(R.drawable.default_avatar_01),
            fallback = painterResource(R.drawable.default_avatar_01)
        )
        avatar.startsWith("default:") -> {
            val id = avatar.substringAfter(':').toIntOrNull()?.coerceIn(1, 6) ?: 1
            val resource = when (id) {
                2 -> R.drawable.default_avatar_02
                3 -> R.drawable.default_avatar_03
                4 -> R.drawable.default_avatar_04
                5 -> R.drawable.default_avatar_05
                6 -> R.drawable.default_avatar_06
                else -> R.drawable.default_avatar_01
            }
            Image(painterResource(resource), contentDescription = "Ảnh đại diện", modifier = modifier.clip(CircleShape), contentScale = ContentScale.Crop)
        }
        else -> Icon(Icons.Default.Settings, contentDescription = "Chọn ảnh đại diện", modifier = modifier.padding(14.dp))
    }
}
