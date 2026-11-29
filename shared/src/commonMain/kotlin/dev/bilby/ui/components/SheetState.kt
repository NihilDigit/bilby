package dev.bilby.ui.components

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp

/**
 * 只有"收起"和"展开"两档的底部面板状态,不停在半开。
 *
 * 带底部确认栏/输入栏的面板或键鼠交互下必须跳过半开:半开时视口下半截落在屏幕外,
 * 确认按钮与输入区会被裁掉,鼠标滚轮也会把面板拖停在半路。
 *
 * material3 1.5.0 起 `rememberModalBottomSheetState(skipPartiallyExpanded = true)` 弃用,
 * 换成按"允许停在哪几档"给一个集合。收在这里是为了四处调用点不各写一遍那个集合。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberExpandedSheetState(): SheetState =
    rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))

/** 底部面板上拉靠近顶部时开始融入顶栏的过渡行程，对齐标准单行 TopAppBar 高度。 */
internal val SheetMergeZoneHeight = 64.dp

/** 底部面板未贴顶时的默认顶角圆角，对齐 `MaterialTheme.shapes.extraLarge`。 */
internal val SheetTopCornerRadius = 28.dp

/**
 * 计算底部面板贴顶融入顶栏的连续进度（`0f` 为独立圆角卡片，`1f` 为完全融入顶栏）。
 *
 * 仅在面板顶边进入 `[anchorTopPx, anchorTopPx + mergeZonePx]` 区间时线性插值，
 * 内容高度不足以贴顶的短面板将自然保持 `0f` 完整圆角。
 */
internal fun computeSheetMergeFraction(
    offsetPx: Float,
    mergeZonePx: Float,
    anchorTopPx: Float = 0f,
): Float {
    if (offsetPx.isNaN() || mergeZonePx <= 0f) return 0f
    val distanceToTop = offsetPx - anchorTopPx
    if (distanceToTop <= 0f) return 1f
    if (distanceToTop >= mergeZonePx) return 0f
    return (1f - distanceToTop / mergeZonePx).coerceIn(0f, 1f)
}

/** 安全读取 [SheetState.requireOffset]：首次布局锚点尚未写入时返回 null。 */
@OptIn(ExperimentalMaterial3Api::class)
internal fun SheetState.safeOffsetOrNull(): Float? =
    runCatching { requireOffset() }.getOrNull()?.takeUnless { it.isNaN() }

/**
 * 随 [mergeFraction] 连续收敛顶角圆角（`baseTopCorner -> 0.dp`）的顶部圆角形状。
 *
 * 在 `createOutline` 绘制阶段读取进度 lambda，拖拽过程中不重建 Shape 对象，避免整棵子树重组。
 */
internal class MergingSheetTopShape(
    private val baseTopCorner: Dp = SheetTopCornerRadius,
    private val mergeFraction: () -> Float,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val fraction = mergeFraction().coerceIn(0f, 1f)
        val radiusPx = with(density) { lerp(baseTopCorner, 0.dp, fraction).toPx() }.coerceAtLeast(0f)
        val rect = size.toRect()
        if (radiusPx <= 0.5f) return Outline.Rectangle(rect)
        val corner = CornerRadius(radiusPx, radiusPx)
        return Outline.Rounded(
            RoundRect(
                rect = rect,
                topLeft = corner,
                topRight = corner,
                bottomRight = CornerRadius.Zero,
                bottomLeft = CornerRadius.Zero,
            ),
        )
    }
}
