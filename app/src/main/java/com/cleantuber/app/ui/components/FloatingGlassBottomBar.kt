package com.cleantuber.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.pager.PagerState
import androidx.compose.ui.platform.LocalDensity
import com.cleantuber.app.ui.theme.LocalIsDarkTheme
import com.cleantuber.app.ui.theme.liquidGlass
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

data class GlassNavTabItem<T>(val tab: T, val label: String, val icon: ImageVector)

@Composable
@OptIn(ExperimentalFoundationApi::class)
fun <T> FloatingGlassBottomBar(
    tabs: List<GlassNavTabItem<T>>,
    pagerState: PagerState,
    selectedTab: T?,
    hazeState: HazeState?,
    onSelectTab: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    if (tabs.isEmpty()) return
    val lastPage = (tabs.size - 1).coerceAtLeast(0)
    val scope = rememberCoroutineScope()
    var isDragging by remember { mutableStateOf(false) }
    var dragProgress by remember { mutableFloatStateOf(0f) }
    var snapProgress by remember { mutableFloatStateOf(Float.NaN) }
    val pagerProgress = (pagerState.currentPage + pagerState.currentPageOffsetFraction)
        .coerceIn(0f, lastPage.toFloat())
    val progress = when {
        isDragging -> dragProgress
        snapProgress.isFinite() -> snapProgress
        else -> pagerProgress
    }
    val activeIndex = progress.roundToInt().coerceIn(0, lastPage)
    val isDark = LocalIsDarkTheme.current
    val activeColor = if (isDark) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSecondaryContainer

    Box(
        modifier = modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .liquidGlass(
                    hazeState = hazeState,
                    shape = RoundedCornerShape(28.dp),
                    containerAlpha = if (isDark) .84f else .88f,
                    borderWidth = 1.dp
                )
                .padding(horizontal = 8.dp)
        ) {
            val cellWidth = maxWidth / tabs.size.toFloat()
            val density = LocalDensity.current
            val cellWidthPx = with(density) { cellWidth.toPx() }.coerceAtLeast(1f)
            val indicatorOffset = cellWidth * progress

            Box(
                Modifier
                    .graphicsLayer {
                        translationX = with(density) { indicatorOffset.toPx() }
                        scaleX = if (isDragging || pagerState.isScrollInProgress) 1.06f else 1f
                    }
                    .padding(horizontal = 3.dp, vertical = 3.dp)
                    .size(width = (cellWidth - 6.dp).coerceAtLeast(0.dp), height = 58.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(if (isDark) Color.White.copy(alpha = .22f) else MaterialTheme.colorScheme.secondaryContainer.copy(alpha = .96f))
                    .border(
                        1.dp,
                        if (isDark) Color.White.copy(alpha = .35f) else MaterialTheme.colorScheme.outline.copy(alpha = .24f),
                        RoundedCornerShape(24.dp)
                    )
                    .liquidGlass(
                        hazeState = hazeState,
                        shape = RoundedCornerShape(24.dp),
                        containerAlpha = .08f,
                        borderWidth = 0.dp
                    )
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .pointerInput(tabs.size, cellWidthPx, pagerState) {
                        detectHorizontalDragGestures(
                            onDragStart = {
                                isDragging = true
                                dragProgress = (pagerState.currentPage + pagerState.currentPageOffsetFraction).coerceIn(0f, lastPage.toFloat())
                                snapProgress = Float.NaN
                            },
                            onDragEnd = {
                                val target = dragProgress.roundToInt().coerceIn(0, lastPage)
                                val start = dragProgress
                                isDragging = false
                                snapProgress = start
                                val item = tabs[target]
                                onSelectTab(item.tab)
                                scope.launch {
                                    val indicator = Animatable(start)
                                    val pageAnimation = launch { pagerState.animateScrollToPage(target) }
                                    indicator.animateTo(target.toFloat(), spring(dampingRatio = .72f, stiffness = 430f)) {
                                        snapProgress = value
                                    }
                                    pageAnimation.join()
                                    snapProgress = Float.NaN
                                }
                            },
                            onDragCancel = {
                                val target = dragProgress.roundToInt().coerceIn(0, lastPage)
                                isDragging = false
                                snapProgress = dragProgress
                                onSelectTab(tabs[target].tab)
                                scope.launch {
                                    val indicator = Animatable(snapProgress)
                                    val pageAnimation = launch { pagerState.animateScrollToPage(target) }
                                    indicator.animateTo(target.toFloat(), spring(dampingRatio = .72f, stiffness = 430f)) {
                                        snapProgress = value
                                    }
                                    pageAnimation.join()
                                    snapProgress = Float.NaN
                                }
                            },
                            onHorizontalDrag = { _, amount ->
                                dragProgress = (dragProgress + amount / cellWidthPx).coerceIn(0f, lastPage.toFloat())
                            }
                        )
                    },
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabs.forEachIndexed { index, item ->
                    val isSelected = index == activeIndex || (selectedTab == item.tab && !pagerState.isScrollInProgress && !isDragging)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(20.dp))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                onSelectTab(item.tab)
                                scope.launch { pagerState.animateScrollToPage(index) }
                            }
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
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = item.label,
                            fontSize = 11.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isSelected) activeColor else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
