package com.jasonkuo.dailyrecorder.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableChipColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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
