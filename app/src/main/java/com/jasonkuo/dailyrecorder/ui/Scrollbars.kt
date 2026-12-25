package com.jasonkuo.dailyrecorder.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.Surface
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
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** 高对比度选中态 Chip 配色，让选中项在浅色/深色主题下都一目了然。 */
@Composable
fun strongFilterChipColors(): SelectableChipColors = FilterChipDefaults.filterChipColors(
    selectedContainerColor = MaterialTheme.colorScheme.primary,
    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
    selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary,
    selectedTrailingIconColor = MaterialTheme.colorScheme.onPrimary,
)

/** 为 verticalScroll(ScrollState) 容器绘制右侧竖向滚动条。 */
fun Modifier.verticalScrollbar(
    state: ScrollState,
    width: Dp = 4.dp,
    endPadding: Dp = 2.dp,
): Modifier = composed {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val alpha by animateFloatAsState(
        targetValue = if (state.isScrollInProgress) 0.72f else 0.34f,
        animationSpec = tween(durationMillis = if (state.isScrollInProgress) 120 else 400),
        label = "scrollStateBarAlpha",
    )
    drawWithContent {
        drawContent()
        val maxScroll = state.maxValue
        if (maxScroll <= 0 || size.height <= 0f) return@drawWithContent
        val totalHeight = size.height + maxScroll
        val minThumb = 28.dp.toPx().coerceAtMost(size.height * 0.4f)
        val thumbHeight = ((size.height / totalHeight) * size.height).coerceIn(minThumb, size.height)
        val scrollFraction = (state.value.toFloat() / maxScroll.toFloat()).coerceIn(0f, 1f)
        val top = scrollFraction * (size.height - thumbHeight)
        val barWidth = width.toPx()
        val x = size.width - barWidth - endPadding.toPx()
        drawRoundRect(
            color = color.copy(alpha = alpha),
            topLeft = Offset(x, top),
            size = Size(barWidth, thumbHeight),
            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
        )
    }
}

/** 为 LazyColumn(LazyListState) 绘制右侧竖向滚动条。 */
fun Modifier.verticalScrollbar(
    state: LazyListState,
    width: Dp = 4.dp,
    endPadding: Dp = 2.dp,
): Modifier = composed {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val alpha by animateFloatAsState(
        targetValue = if (state.isScrollInProgress) 0.72f else 0.34f,
        animationSpec = tween(durationMillis = if (state.isScrollInProgress) 120 else 400),
        label = "lazyListBarAlpha",
    )
    drawWithContent {
        drawContent()
        val layoutInfo = state.layoutInfo
        val totalItems = layoutInfo.totalItemsCount
        val visibleItems = layoutInfo.visibleItemsInfo
        if (totalItems <= 0 || visibleItems.isEmpty() || size.height <= 0f) return@drawWithContent
        val canScroll = state.canScrollForward || state.canScrollBackward
        if (!canScroll) return@drawWithContent

        val avgItemSize = visibleItems.sumOf { it.size }.toFloat() / visibleItems.size
        val estimatedTotal = (avgItemSize * totalItems).coerceAtLeast(size.height + 1f)
        val viewport = layoutInfo.viewportSize.height.toFloat().coerceAtLeast(1f)
        val minThumb = 28.dp.toPx().coerceAtMost(size.height * 0.4f)
        val thumbHeight = ((viewport / estimatedTotal) * size.height).coerceIn(minThumb, size.height)
        val first = visibleItems.first()
        val scrolledPx = (first.index * avgItemSize - first.offset).coerceAtLeast(0f)
        val maxScrollPx = (estimatedTotal - viewport).coerceAtLeast(1f)
        val scrollFraction = (scrolledPx / maxScrollPx).coerceIn(0f, 1f)
        val top = scrollFraction * (size.height - thumbHeight)
        val barWidth = width.toPx()
        val x = size.width - barWidth - endPadding.toPx()
        drawRoundRect(
            color = color.copy(alpha = alpha),
            topLeft = Offset(x, top),
            size = Size(barWidth, thumbHeight),
            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
        )
    }
}

/** 为 LazyVerticalGrid(LazyGridState) 绘制右侧竖向滚动条。 */
fun Modifier.verticalScrollbar(
    state: LazyGridState,
    width: Dp = 4.dp,
    endPadding: Dp = 2.dp,
): Modifier = composed {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val alpha by animateFloatAsState(
        targetValue = if (state.isScrollInProgress) 0.72f else 0.34f,
        animationSpec = tween(durationMillis = if (state.isScrollInProgress) 120 else 400),
        label = "lazyGridBarAlpha",
    )
    drawWithContent {
        drawContent()
        val layoutInfo = state.layoutInfo
        val totalItems = layoutInfo.totalItemsCount
        val visibleItems = layoutInfo.visibleItemsInfo
        if (totalItems <= 0 || visibleItems.isEmpty() || size.height <= 0f) return@drawWithContent
        val canScroll = state.canScrollForward || state.canScrollBackward
        if (!canScroll) return@drawWithContent

        val distinctRows = visibleItems.map { it.row }.distinct().size.coerceAtLeast(1)
        val cols = (visibleItems.size.toFloat() / distinctRows).coerceAtLeast(1f)
        val totalRows = (totalItems / cols).coerceAtLeast(1f)
        val avgRowHeight = visibleItems.groupBy { it.row }.values
            .map { rowItems -> rowItems.maxOf { it.size.height } }
            .average()
            .toFloat()
            .coerceAtLeast(1f)
        val estimatedTotal = (avgRowHeight * totalRows).coerceAtLeast(size.height + 1f)
        val viewport = layoutInfo.viewportSize.height.toFloat().coerceAtLeast(1f)
        val minThumb = 28.dp.toPx().coerceAtMost(size.height * 0.4f)
        val thumbHeight = ((viewport / estimatedTotal) * size.height).coerceIn(minThumb, size.height)
        val first = visibleItems.first()
        val scrolledPx = (first.row * avgRowHeight - first.offset.y).coerceAtLeast(0f)
        val maxScrollPx = (estimatedTotal - viewport).coerceAtLeast(1f)
        val scrollFraction = (scrolledPx / maxScrollPx).coerceIn(0f, 1f)
        val top = scrollFraction * (size.height - thumbHeight)
        val barWidth = width.toPx()
        val x = size.width - barWidth - endPadding.toPx()
        drawRoundRect(
            color = color.copy(alpha = alpha),
            topLeft = Offset(x, top),
            size = Size(barWidth, thumbHeight),
            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
        )
    }
}

/**
 * 类似 Google Photos 的右侧快速拖动条：
 * - 支持直接按住并上下快速拖动跳转位置（大触控热区，单手好抓）；
 * - 拖动时在滑块左侧浮现当前条目对应的日期气泡。
 */
@Composable
fun FastScrollbarOverlay(
    listState: LazyListState,
    itemCount: Int,
    labelForIndex: (Int) -> String,
    modifier: Modifier = Modifier,
) {
    val canScroll = listState.canScrollForward || listState.canScrollBackward
    if (itemCount <= 1 || !canScroll) return

    val scope = rememberCoroutineScope()
    val layoutInfo = listState.layoutInfo
    val visibleItems = layoutInfo.visibleItemsInfo
    val passiveFraction = if (visibleItems.isNotEmpty() && itemCount > 1) {
        val visibleCount = visibleItems.size
        val maxFirst = (itemCount - visibleCount).coerceAtLeast(1)
        (listState.firstVisibleItemIndex.toFloat() / maxFirst.toFloat()).coerceIn(0f, 1f)
    } else 0f

    FastScrollbarTrack(
        itemCount = itemCount,
        passiveFraction = passiveFraction,
        isScrolling = listState.isScrollInProgress,
        labelForIndex = labelForIndex,
        onScrollToIndex = { idx ->
            scope.launch { listState.scrollToItem(idx) }
        },
        modifier = modifier,
    )
}

@Composable
fun FastScrollbarOverlay(
    gridState: LazyGridState,
    itemCount: Int,
    labelForIndex: (Int) -> String,
    modifier: Modifier = Modifier,
) {
    val canScroll = gridState.canScrollForward || gridState.canScrollBackward
    if (itemCount <= 1 || !canScroll) return

    val scope = rememberCoroutineScope()
    val layoutInfo = gridState.layoutInfo
    val visibleItems = layoutInfo.visibleItemsInfo
    val passiveFraction = if (visibleItems.isNotEmpty() && itemCount > 1) {
        val visibleCount = visibleItems.size
        val maxFirst = (itemCount - visibleCount).coerceAtLeast(1)
        (gridState.firstVisibleItemIndex.toFloat() / maxFirst.toFloat()).coerceIn(0f, 1f)
    } else 0f

    FastScrollbarTrack(
        itemCount = itemCount,
        passiveFraction = passiveFraction,
        isScrolling = gridState.isScrollInProgress,
        labelForIndex = labelForIndex,
        onScrollToIndex = { idx ->
            scope.launch { gridState.scrollToItem(idx) }
        },
        modifier = modifier,
    )
}

@Composable
private fun FastScrollbarTrack(
    itemCount: Int,
    passiveFraction: Float,
    isScrolling: Boolean,
    labelForIndex: (Int) -> String,
    onScrollToIndex: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var lastJumpedIndex by remember { mutableStateOf(-1) }

    val fraction = if (dragging) dragFraction else passiveFraction
    val currentIndex = (fraction * (itemCount - 1)).roundToInt().coerceIn(0, itemCount - 1)
    val thumbHeightDp = 48.dp
    val thumbWidthDp by animateDpAsState(
        targetValue = if (dragging) 24.dp else 18.dp,
        animationSpec = tween(150),
        label = "fastThumbWidth",
    )
    val thumbAlpha by animateFloatAsState(
        targetValue = when {
            dragging -> 1f
            isScrolling -> 0.92f
            else -> 0.55f
        },
        animationSpec = tween(if (dragging || isScrolling) 120 else 400),
        label = "fastThumbAlpha",
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .padding(vertical = 8.dp),
    ) {
        val density = LocalDensity.current
        val trackHeightPx = with(density) { maxHeight.toPx() }
        val thumbHeightPx = with(density) { thumbHeightDp.toPx() }
        val usableHeightPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
        val thumbTopPx = (fraction * usableHeightPx).roundToInt()

        // 拖动时在左侧显示当前日期气泡
        AnimatedVisibility(
            visible = dragging,
            enter = fadeIn(tween(100)),
            exit = fadeOut(tween(220)),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(x = with(density) { (-38.dp).roundToPx() }, y = thumbTopPx + with(density) { 4.dp.roundToPx() }) },
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = RoundedCornerShape(20.dp),
                shadowElevation = 4.dp,
            ) {
                Text(
                    text = labelForIndex(currentIndex),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }

        // 右侧大触控热区（40dp 宽），按住即刻响应拖动与点击跳转
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .width(40.dp)
                .fillMaxHeight()
                .pointerInput(itemCount, usableHeightPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        dragging = true
                        fun updateFromY(y: Float) {
                            val f = ((y - thumbHeightPx / 2f) / usableHeightPx).coerceIn(0f, 1f)
                            dragFraction = f
                            val idx = (f * (itemCount - 1)).roundToInt().coerceIn(0, itemCount - 1)
                            if (idx != lastJumpedIndex) {
                                lastJumpedIndex = idx
                                onScrollToIndex(idx)
                            }
                        }
                        updateFromY(down.position.y)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                            updateFromY(change.position.y)
                        }
                        dragging = false
                        lastJumpedIndex = -1
                    }
                },
        ) {
            // 可视滑块（Google Photos 风格圆角胶囊 + 上下箭头）
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset { IntOffset(x = 0, y = thumbTopPx) }
                    .width(thumbWidthDp)
                    .height(thumbHeightDp)
                    .clip(RoundedCornerShape(topStart = 14.dp, bottomStart = 14.dp))
                    .background(
                        if (dragging) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = thumbAlpha)
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.UnfoldMore,
                    contentDescription = null,
                    tint = if (dragging) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = thumbAlpha),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}
