package com.cleantuber.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.painterResource
import com.cleantuber.app.R
import com.cleantuber.app.ui.theme.liquidGlass
import com.cleantuber.app.ui.screens.ProfileAvatar
import dev.chrisbanes.haze.HazeState

@Composable
fun CleanTuberTopBar(
    isLoggedIn: Boolean,
    profileAvatar: String,
    hazeState: HazeState?,
    onSearchClick: () -> Unit,
    onAccountClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .liquidGlass(
                    hazeState = hazeState,
                    shape = RoundedCornerShape(24.dp)
                )
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    painter = painterResource(R.drawable.ic_cleantuber_mark),
                    contentDescription = "CleanTuber",
                    modifier = Modifier.size(28.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "CleanTuber",
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.5).sp,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onSearchClick) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Tìm kiếm",
                        tint = MaterialTheme.colorScheme.onBackground
                    )
                }
                IconButton(onClick = onAccountClick) {
                    Box(contentAlignment = Alignment.BottomEnd) {
                        if (profileAvatar.isBlank()) {
                            Icon(
                                imageVector = Icons.Default.AccountCircle,
                                contentDescription = "Tài khoản",
                                modifier = Modifier.size(28.dp),
                                tint = if (isLoggedIn) Color(0xFF4CA6FF) else MaterialTheme.colorScheme.onBackground
                            )
                        } else {
                            ProfileAvatar(profileAvatar, Modifier.size(30.dp))
                        }
                        if (isLoggedIn) {
                            Box(
                                modifier = Modifier
                                    .padding(1.dp)
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF2BA640))
                            )
                        }
                    }
                }
            }
        }
    }
}
