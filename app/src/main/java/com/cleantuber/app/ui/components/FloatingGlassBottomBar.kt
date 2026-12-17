package com.cleantuber.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cleantuber.app.ui.theme.LiquidGlassColors
import com.cleantuber.app.ui.theme.LocalIsDarkTheme
import com.cleantuber.app.ui.theme.liquidGlass
import dev.chrisbanes.haze.HazeState

data class GlassNavTabItem<T>(
    val tab: T,
    val label: String,
    val icon: ImageVector
)

/**
 * Floating pill-shaped Liquid Glass Bottom Navigation Bar detached from the bottom edge,
 * featuring a glowing Liquid Pill Indicator under the selected tab icon.
 */
@Composable
fun <T> FloatingGlassBottomBar(
    tabs: List<GlassNavTabItem<T>>,
    selectedTab: T?,
    hazeState: HazeState?,
    onSelectTab: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .liquidGlass(
                    hazeState = hazeState,
                    shape = RoundedCornerShape(28.dp)
                )
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val isDark = LocalIsDarkTheme.current
            val indicatorColor = if (isDark) {
                LiquidGlassColors.LiquidIndicatorDark
            } else {
                LiquidGlassColors.LiquidIndicatorLight
            }

            tabs.forEach { item ->
                val isSelected = item.tab == selectedTab
                val interactionSource = remember { MutableInteractionSource() }
                val activeColor = if (isDark) Color.White else MaterialTheme.colorScheme.onBackground

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(20.dp))
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = { onSelectTab(item.tab) }
                        )
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = item.label,
                        tint = if (isSelected) activeColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(23.dp)
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = item.label,
                        fontSize = 11.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isSelected) activeColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    AnimatedVisibility(
                        visible = isSelected,
                        enter = fadeIn() + scaleIn(),
                        exit = fadeOut() + scaleOut()
                    ) {
                        Box(
                            modifier = Modifier
                                .width(22.dp)
                                .height(3.5.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.horizontalGradient(
                                        colors = listOf(
                                            indicatorColor.copy(alpha = 0.7f),
                                            if (isDark) Color.White else indicatorColor,
                                            indicatorColor.copy(alpha = 0.7f)
                                        )
                                    )
                                )
                        )
                    }
                    if (!isSelected) {
                        Spacer(modifier = Modifier.height(3.5.dp))
                    }
                }
            }
        }
    }
}
