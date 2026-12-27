package dev.bilby.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.bilby.data.AppearancePrefs
import dev.bilby.ui.theme.Breakpoints
import dev.bilby.ui.theme.Spacing
import kotlin.math.ceil

/**
 * 桌面拖拉窗口边框期间,[LocalWindowInfo] 的 `containerSize` 会暂冻在起拖前的尺寸,防止连续跨越断点时
 * 整树反复拆装(列表与详情并排、视频双栏、侧栏开关)。少数真要按实时外框响应的地方读 [LocalLiveWindowInfo]。
 */
val LocalLiveWindowInfo = compositionLocalOf<WindowInfo?> { null }

/** 桌面窗口此刻是否正在拖拉边框或标题栏移动(`WM_ENTERSIZEMOVE`..`WM_EXITSIZEMOVE`)。 */
val LocalWindowResizing = compositionLocalOf { false }

/** M3 的五档窗口断点,按可用窗口宽度而不是设备型号判断。 */
enum class BilbyWindowSize {
    Compact,
    Medium,
    Expanded,
    Large,
    ExtraLarge,
}

/**
 * 读的是**窗口**宽度(`LocalWindowInfo.containerSize`),不是 `Configuration.screenWidthDp`。
 * 后者的语义在 API 35 全面 edge-to-edge 之后变过(开始把系统栏占的那一条算进去),而这里要
 * 回答的是"内容能铺多宽";分屏和自由窗口下也是 containerSize 才跟着窗口走。
 */
@Composable
fun rememberBilbyWindowSize(): BilbyWindowSize {
    val widthPx = LocalWindowInfo.current.containerSize.width
    val widthDp = with(LocalDensity.current) { widthPx.toDp() }
    return bilbyWindowSize(widthDp)
}

private fun bilbyWindowSize(width: Dp): BilbyWindowSize = when {
    width < Breakpoints.Medium -> BilbyWindowSize.Compact
    width < Breakpoints.Expanded -> BilbyWindowSize.Medium
    width < Breakpoints.Large -> BilbyWindowSize.Expanded
    width < Breakpoints.ExtraLarge -> BilbyWindowSize.Large
    else -> BilbyWindowSize.ExtraLarge
}

fun BilbyWindowSize.isAtLeast(other: BilbyWindowSize): Boolean = ordinal >= other.ordinal

val BilbyWindowSize.isMedium: Boolean get() = this == BilbyWindowSize.Medium

val BilbyWindowSize.isExpanded: Boolean get() = isAtLeast(BilbyWindowSize.Expanded)

private val CompactHeightBreakpoint = 480.dp

/** 窗口高度是否属于紧凑横屏（`< 480dp`）：典型手机横屏（如 `720x360dp`）下，竖排播放器会把下方页签压扁，需要切换为双栏媒体布局。 */
@Composable
fun rememberIsHeightCompact(): Boolean {
    val heightPx = LocalWindowInfo.current.containerSize.height
    val heightDp = with(LocalDensity.current) { heightPx.toDp() }
    return heightDp < CompactHeightBreakpoint
}

@get:Composable
val BilbyWindowSize.isHeightCompact: Boolean
    get() = rememberIsHeightCompact()

fun BilbyWindowSize.useTwoPaneMediaLayout(isHeightCompact: Boolean): Boolean =
    isExpanded || (isMedium && isHeightCompact)

@get:Composable
val BilbyWindowSize.useTwoPaneMediaLayout: Boolean
    get() = isExpanded || (isMedium && isHeightCompact)

/**
 * 每列不超过 [maxCellWidth],列数取满足这一点的最小值,余宽均分。
 *
 * `GridCells.Adaptive` 反过来规定的是最小列宽,列数向下取整,于是一格可以宽到接近两倍 ——
 * 横排视频行宽到那个程度,右半格只剩一行拉长的标题。这里向上取整,照 PiliPlus 的
 * `SliverGridDelegateWithMaxCrossAxisExtent`。
 */
fun maxWidthGridCells(maxCellWidth: Dp): GridCells = MaxWidthGridCells(maxCellWidth)

private class MaxWidthGridCells(private val maxCellWidth: Dp) : GridCells {
    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val stride = maxCellWidth.roundToPx() + spacing
        // 每列连同它右边那道间距占一个 stride,末列没有间距,所以可用宽度补上一道再除。
        val count = ceil((availableSize + spacing).toFloat() / stride).toInt().coerceAtLeast(1)
        val usable = (availableSize - spacing * (count - 1)).coerceAtLeast(0)
        val base = usable / count
        val remainder = usable % count
        return List(count) { index -> base + if (index < remainder) 1 else 0 }
    }

    override fun equals(other: Any?): Boolean = other is MaxWidthGridCells && other.maxCellWidth == maxCellWidth

    override fun hashCode(): Int = maxCellWidth.hashCode()
}

/**
 * 在宽屏上限制内容行长,compact 下仍是全宽。具体页面自己决定一栏、两栏还是沉浸式播放器,
 * 这个容器只把多出来的宽度转成两边的留白。
 *
 * **内层不能写 `fillMaxWidth().widthIn(max)`**,那样上限完全不生效:`fillMaxWidth` 先把子约束
 * 定成 `min = max = 父宽`,而 `widthIn` 是 `constraints.constrain(...)`,它要把 max 夹进
 * `[父宽, 父宽]` 这个区间里,夹完还是父宽。顺序反过来才对:先夹上限,再让内容填满被夹过的
 * 那份宽度。
 */
/**
 * [AdaptiveContent] 的修饰符写法,给本身就是一个 Column、不想再包一层 Box 的页面用。
 * 先放开最小宽度并居中,再夹上限,最后填满被夹过的宽度 —— 顺序的理由同 [AdaptiveContent]。
 */
fun Modifier.readableWidth(maxWidth: Dp = Breakpoints.ReadableWidth): Modifier =
    fillMaxWidth()
        .wrapContentWidth(Alignment.CenterHorizontally)
        .widthIn(max = maxWidth)
        .fillMaxWidth()

/**
 * 列表页的宽度策略,订阅页与 UP 空间的做法收成一处。expanded 起不再限宽,交给 [content] 一份
 * 每格不超过 [maxCellWidth] 的网格列数,窗口多宽就排几列;更窄时同 [AdaptiveContent],限宽一列。
 *
 * 单列时整列限宽是为了行长;多列时每格已经限了宽,外层再限一次只会把列数压死在两列,
 * 两边仍是大片留白。
 *
 * **两档的布局树同形,只换修饰符与列数。** 曾经是 if 两支各包一层,跨过 expanded(转屏、拖窗口)
 * 时 [content] 换了组合位置,列表整个重建,滚动位置回到顶上。
 */
@Composable
fun AdaptiveListContent(
    modifier: Modifier = Modifier,
    maxCellWidth: Dp = Breakpoints.VideoRowMaxWidth,
    content: @Composable BoxScope.(columns: GridCells) -> Unit,
) {
    val expanded = rememberBilbyWindowSize().isAtLeast(BilbyWindowSize.Expanded)
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Box(
            modifier = Modifier
                .then(if (expanded) Modifier else Modifier.widthIn(max = Breakpoints.ReadableWidth))
                .fillMaxSize(),
        ) {
            content(if (expanded) maxWidthGridCells(maxCellWidth) else GridCells.Fixed(1))
        }
    }
}

@Composable
fun AdaptiveContent(
    modifier: Modifier = Modifier,
    maxWidth: Dp = Breakpoints.ReadableWidth,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            modifier = Modifier.widthIn(max = maxWidth).fillMaxSize(),
            content = content,
        )
    }
}

/** 当前设备/显示器全宽（dp），供多列视频网格按全屏列数比例折算。 */
@Composable
expect fun rememberDisplayWidthDp(): Dp

/** 全局设定的「全屏每行视频数」（3–7，默认 5），由 [BilbyRoot] 从设置注入。 */
val LocalVideoGridColumns = compositionLocalOf { AppearancePrefs.DEFAULT_VIDEO_GRID_COLUMNS }

/** 窄屏下视频列表是否使用双列卡片（默认 false，保持单列横排），由 [BilbyRoot] 从设置注入。 */
val LocalCompactTwoColumnGrid = compositionLocalOf { false }

/** 多列网格卡片的最小可用宽度下限，避免小窗或横屏手机出现过窄卡片。 */
private val MinVideoGridCellWidth = 164.dp

/**
 * 纯函数计算：根据容器可用宽度、当前显示器全宽与「全屏每行视频数」折算列数。
 * 向上取整（`ceil(configured * available / display)`），避免半屏时 5 列硬折半变成 2 张过宽卡片，
 * 并受 [minCellWidth] 上限保护。
 */
internal fun calculateVideoGridColumnCount(
    availableWidth: Dp,
    displayWidth: Dp,
    configuredColumns: Int,
    minCellWidth: Dp = MinVideoGridCellWidth,
    spacing: Dp = Spacing.Tight,
): Int {
    val target = configuredColumns.coerceIn(
        AppearancePrefs.MIN_VIDEO_GRID_COLUMNS,
        AppearancePrefs.MAX_VIDEO_GRID_COLUMNS,
    )
    if (availableWidth <= 0.dp) return 1
    val safeDisplayWidth = displayWidth.coerceAtLeast(availableWidth)
    val proportional = ceil(target * (availableWidth / safeDisplayWidth)).toInt().coerceIn(1, target)
    val maxByMinWidth = ((availableWidth + spacing) / (minCellWidth + spacing)).toInt().coerceAtLeast(1)
    return minOf(proportional, maxByMinWidth)
}

/**
 * 为所有视频网格页提供统一的列数计算：
 * - `Compact`（< 600dp）：默认 1 列横排；开启 [LocalCompactTwoColumnGrid] 且宽度足够容纳双列最小卡宽时为 2 列；
 * - `Medium` 及以上：结合显示器全宽与 [LocalVideoGridColumns] 比例折算列数。
 */
@Composable
fun rememberVideoGridColumnCount(
    availableWidth: Dp,
    configuredColumns: Int = LocalVideoGridColumns.current,
): Int {
    val multiColumnAllowed = rememberBilbyWindowSize().isAtLeast(BilbyWindowSize.Medium)
    if (!multiColumnAllowed) {
        val fitsTwoColumns = availableWidth <= 0.dp || availableWidth >= MinVideoGridCellWidth * 2 + Spacing.Tight
        return if (LocalCompactTwoColumnGrid.current && fitsTwoColumns) 2 else 1
    }
    val displayWidth = rememberDisplayWidthDp()
    return calculateVideoGridColumnCount(
        availableWidth = availableWidth,
        displayWidth = displayWidth,
        configuredColumns = configuredColumns,
    )
}

/**
 * 视频网格列表通用自适应容器：保持单一组合树，向 [content] 传入按当前显示器全宽折算出的列数。
 * 用单遍 [onSizeChanged] 替代 `BoxWithConstraints`，避免弹出菜单/弹层跨越 `SubcomposeLayout`。
 */
@Composable
fun AdaptiveVideoGridContent(
    modifier: Modifier = Modifier,
    configuredColumns: Int = LocalVideoGridColumns.current,
    content: @Composable BoxScope.(columnCount: Int) -> Unit,
) {
    val density = LocalDensity.current
    val fallbackWidthPx = LocalWindowInfo.current.containerSize.width
    var measuredWidthPx by remember { mutableIntStateOf(0) }
    val widthDp = with(density) { (if (measuredWidthPx > 0) measuredWidthPx else fallbackWidthPx).toDp() }
    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { if (measuredWidthPx != it.width) measuredWidthPx = it.width },
    ) {
        val columnCount = rememberVideoGridColumnCount(
            availableWidth = widthDp,
            configuredColumns = configuredColumns,
        )
        content(columnCount)
    }
}
