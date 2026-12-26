package dev.bilby.ui.player

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import dev.bilby.player.VideoDimensions
import kotlin.math.roundToInt

/**
 * 播放器画面比例模式，仅在当前播放会话内生效。
 */
enum class VideoScaleMode {
    /** 保持视频原始宽高比，完整显示。 */
    Original,

    /** 保持视频原始宽高比，等比放大铺满容器并居中裁剪。 */
    Crop,

    /** 拉伸铺满容器。 */
    Stretch,

    /** 强制按 16:9 比例显示。 */
    Ratio16x9,

    /** 强制按 4:3 比例显示。 */
    Ratio4x3,
}

/**
 * 显示比例包含像素宽高比。Media3 的尺寸已应用旋转,mpv 的 dwidth/dheight 已包含显示比例,
 * 两端不再在这里旋转。未知尺寸返回 null,不能沿用另一条视频的比例。
 */
internal fun VideoDimensions.displayAspect(): Float? {
    if (width <= 0 || height <= 0) return null
    val par = pixelWidthHeightRatio.takeIf { it.isFinite() && it > 0f } ?: 1f
    return (width * par / height).takeIf { it.isFinite() && it > 0f }
}

/**
 * 按容器像素尺寸、视频原始宽高比与 [scaleMode] 计算视频表面目标像素尺寸。
 * 居中裁切由调用方外层 `clipToBounds()` 完成。
 */
internal fun computeVideoSurfaceSize(
    containerWidth: Int,
    containerHeight: Int,
    videoAspect: Float?,
    scaleMode: VideoScaleMode,
): IntSize {
    if (containerWidth <= 0 || containerHeight <= 0) return IntSize(0, 0)
    val containerAspect = containerWidth.toFloat() / containerHeight.toFloat()
    val safeVideoAspect = videoAspect?.takeIf { it.isFinite() && it > 0f }

    return when (scaleMode) {
        VideoScaleMode.Stretch -> IntSize(containerWidth, containerHeight)
        VideoScaleMode.Original -> fitAspect(containerWidth, containerHeight, containerAspect, safeVideoAspect)
        VideoScaleMode.Ratio16x9 -> fitAspect(containerWidth, containerHeight, containerAspect, 16f / 9f)
        VideoScaleMode.Ratio4x3 -> fitAspect(containerWidth, containerHeight, containerAspect, 4f / 3f)
        VideoScaleMode.Crop -> {
            if (safeVideoAspect == null) {
                IntSize(containerWidth, containerHeight)
            } else if (containerAspect > safeVideoAspect) {
                IntSize(containerWidth, (containerWidth / safeVideoAspect).roundToInt().coerceAtLeast(1))
            } else {
                IntSize((containerHeight * safeVideoAspect).roundToInt().coerceAtLeast(1), containerHeight)
            }
        }
    }
}

private fun fitAspect(
    containerWidth: Int,
    containerHeight: Int,
    containerAspect: Float,
    targetAspect: Float?,
): IntSize {
    if (targetAspect == null) return IntSize(containerWidth, containerHeight)
    return if (containerAspect > targetAspect) {
        IntSize((containerHeight * targetAspect).roundToInt().coerceAtLeast(1), containerHeight)
    } else {
        IntSize(containerWidth, (containerWidth / targetAspect).roundToInt().coerceAtLeast(1))
    }
}

internal fun Modifier.videoScaleLayout(
    videoAspect: Float?,
    scaleMode: VideoScaleMode,
): Modifier = layout { measurable, constraints ->
    val containerW = constraints.maxWidth
    val containerH = constraints.maxHeight
    if (containerW == Constraints.Infinity || containerH == Constraints.Infinity) {
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
    } else {
        val target = computeVideoSurfaceSize(containerW, containerH, videoAspect, scaleMode)
        val placeable = measurable.measure(Constraints.fixed(target.width, target.height))
        layout(containerW, containerH) {
            placeable.placeRelative(
                x = (containerW - placeable.width) / 2,
                y = (containerH - placeable.height) / 2,
            )
        }
    }
}
