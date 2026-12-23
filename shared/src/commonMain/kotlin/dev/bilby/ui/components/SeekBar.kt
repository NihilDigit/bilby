package dev.bilby.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import dev.bilby.elapsedRealtimeMillis
import dev.bilby.formatDurationMillis
import dev.bilby.ui.LocalWindowVisible
import dev.bilby.ui.theme.Spacing
import dev.bilby.ui.theme.rememberClockFont
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import dev.bilby.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import dev.bilby.resources.*
import dev.bilby.ui.theme.Dimens
import dev.bilby.ui.theme.rememberReducedMotion

/** 进度条的槽高与滑块半径。默认 4dp,悬停或拖动时因果加粗至 6dp。 */
private val TrackHeight = 4.dp
private val TrackHeightHover = 6.dp
private val TrackHeightDragging = 6.dp
private val StopDotRadius = 2.dp
private val ThumbRadius = 5.dp
private val ThumbRadiusDragging = 8.dp

/** 时间气泡与滑块顶端之间的距离。 */
private val BubbleGap = 8.dp

/**
 * 触摸高度和视觉高度是分开的:槽只有 3dp,3dp 高的东西在手机上根本按不中。
 *
 * 取 [Dimens.MinTouchTarget] 而不是原来的 24dp:这一条是播放器上最主要的操作,而 24dp 只有
 * 无障碍下限的一半。代价是控制条整体高出 24dp、画面被多盖住一条,换掉的是拖不中。
 */
private val TouchHeight = Dimens.MinTouchTarget
private val CompactTouchHeight = 32.dp

/**
 * 播放进度条。手写而不是用 material3 的 `Slider`:`Slider` 的滑块是 20dp 见方的实心块,
 * 压在画面上像个跑进视频里的表单控件,而这一条要的是"贴着画面底边的一道细线"
 * (B 站与 PiliPlus 的播放器都是这个形态)。听视频页用同一个组件,只是换掉两个颜色 ——
 * 两处的拖拽语义完全一样,分成两份写迟早会各自漂移。
 *
 * 拖拽中只回调 [onSeekTo] 不真 seek,由调用方在 [onSeekFinished] 时一次完成:
 * 每帧 seek 会让播放器不停丢缓冲重新起播,表现为拖不动。
 *
 * **拖动是相对位移,不是绝对落点。** 手指落在哪儿,滑块不跳过去 —— 它按手指挪了多少走多少,
 * 起点是按下那一刻的当前位置。触控区有 48dp 高而槽只有 3dp,落在离滑块几毫米的地方并不
 * 是想"跳到那儿",只是想"攥住这条"。想直接跳就点(不挪动的那种,走 tap)。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SeekBar(
    position: Long,
    duration: Long,
    onSeekStart: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekFinished: () -> Unit,
    modifier: Modifier = Modifier,
    activeColor: Color = MaterialTheme.colorScheme.primary,
    inactiveColor: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = InactiveAlpha),
    bufferedPosition: Long = 0L,
    bufferedColor: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = BufferedAlpha),
    timeBubble: Boolean = true,
    wavy: Boolean = false,
    playing: Boolean = false,
    speed: Float = 1f,
    segments: List<SeekBarSegment> = emptyList(),
    onTapSeek: ((Long) -> Unit)? = null,
    compact: Boolean = false,
) {
    SeekBar(
        positionProvider = { position },
        duration = duration,
        onSeekStart = onSeekStart,
        onSeekTo = onSeekTo,
        onSeekFinished = onSeekFinished,
        modifier = modifier,
        activeColor = activeColor,
        inactiveColor = inactiveColor,
        bufferedPositionProvider = { bufferedPosition },
        bufferedColor = bufferedColor,
        timeBubble = timeBubble,
        wavy = wavy,
        playing = playing,
        speed = speed,
        segments = segments,
        onTapSeek = onTapSeek,
        compact = compact,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SeekBar(
    positionProvider: () -> Long,
    duration: Long,
    onSeekStart: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekFinished: () -> Unit,
    modifier: Modifier = Modifier,
    activeColor: Color = MaterialTheme.colorScheme.primary,
    /**
     * 未播段。**半透明的 onSurface,不是一个实色容器角色**:这条线压在画面上,实色的浅灰
     * 在亮画面上几乎看不见、在暗画面上又是一道硬线;半透明让它随画面明暗走,始终比画面
     * 亮(或暗)一档。播放器里配色是深色主题(见 PlayerTheme),onSurface 是浅色。
     */
    inactiveColor: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = InactiveAlpha),
    /**
     * 已缓冲到哪儿。0 表示不画 —— 直播和还没起播的时候这个数没有意义。
     *
     * 它回答的是"往前拖到哪里不用等"。没有这一段时,网络慢和播放器卡死在画面上是同一个样子:
     * 进度不动、转圈在转,而缓冲条还在往前爬就说明流在进来。
     */
    bufferedPositionProvider: () -> Long = { 0L },
    /**
     * 缓冲段的颜色。**落在底色与已播之间**:缓冲是"比底色确定、比已播次要"的第三档,而三条
     * 线挤在槽里,只能靠明度分开。和未播段同一种半透明,只是更实一档。
     */
    bufferedColor: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = BufferedAlpha),
    /**
     * 拖动时在手指上方显示目标时间。**默认开**:手指压在进度条上,能读到时间的地方只剩手指
     * 上面。页面另有大号读数的(听视频页的时间就在进度条正下方)可以关掉。
     */
    timeBubble: Boolean = true,
    /**
     * 已播段画成一条流动的波浪(M3 Expressive 的 wavy progress 那种)。**只在放着的时候起伏**:
     * 暂停、拖动或减弱动效开启时振幅收到 0,拉平成直线 —— 波浪说的是"声音正在往前走",停着时
     * 还在波动就是在撒谎,拖的时候晃着也对不准。
     *
     * 听视频页用:那一页没有画面,进度条是整屏唯一在动的东西。视频播放器不用,画面本身就在动。
     */
    wavy: Boolean = false,
    /** [wavy] 时决定起不起伏。 */
    playing: Boolean = false,
    /** 播放倍速。[wavy] 时波浪流动的速度跟着它:2x 下声音走得快一倍,波也该快一倍。 */
    speed: Float = 1f,
    /**
     * 会被自动跳过的片段(SponsorBlock)。**只染色,不可交互。**
     */
    segments: List<SeekBarSegment> = emptyList(),
    /**
     * 单击进度条直接跳转。不走 [onSeekStart] 暂停再恢复的拖拽周期,避免点击进度条时出现一次短暂卡顿;
     * 未提供时也直接调用 [onSeekTo] + [onSeekFinished] 而不触发 [onSeekStart]。
     */
    onTapSeek: ((Long) -> Unit)? = null,
    /** 桌面小窗等极窄容器使用的紧凑触摸高度(32dp),普通内嵌与全屏维持 48dp。 */
    compact: Boolean = false,
) {
    val reducedMotion = rememberReducedMotion()
    val windowVisible = LocalWindowVisible.current
    var dragging by remember { mutableStateOf(false) }
    var hoverX by remember { mutableStateOf<Float?>(null) }
    // 两个量走同一个 spatial 弹簧:它们是"按住了"这一个反馈的两面,节奏对不上会看出来。
    val thumbRadius by animateDpAsState(
        targetValue = if (dragging) ThumbRadiusDragging else ThumbRadius,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "seek-thumb",
    )
    val trackHeight by animateDpAsState(
        targetValue = when {
            dragging -> TrackHeightDragging
            hoverX != null && duration > 0 -> TrackHeightHover
            else -> TrackHeight
        },
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "seek-track",
    )
    val waveAmplitude by animateDpAsState(
        targetValue = if (wavy && playing && !dragging && !reducedMotion) WaveAmplitude else 0.dp,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "seek-wave",
    )
    // 相位以 ~30fps 节流推进（按真实耗时差步进，保证任意帧率下波速准确且平滑），窗口不可见、暂停、
    // 拖动或减弱动效开启时立即停住，不在 120-240Hz 屏上每 vsync 唤醒渲染管线。
    // **只在画的时候读**（下面 Canvas 里），读在这里的话整条进度条每一帧都要重组一遍。
    val wavePhase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(wavy, playing, dragging, reducedMotion, speed, windowVisible) {
        if (!wavy || !playing || dragging || reducedMotion || !windowVisible) return@LaunchedEffect
        val periodMillis = WavePeriodMillis / speed.coerceAtLeast(MinWaveSpeed)
        val radiansPerMillis = TwoPi / periodMillis
        var lastMillis = elapsedRealtimeMillis()
        while (true) {
            delay(WaveFrameDelayMillis)
            val now = elapsedRealtimeMillis()
            val delta = (now - lastMillis).coerceIn(0L, MaxWaveFrameDeltaMillis)
            lastMillis = now
            wavePhase.floatValue = (wavePhase.floatValue + delta * radiansPerMillis) % TwoPi
        }
    }
    var widthPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    // **两端各内缩一个(放大后的)滑块半径。** 不缩的话拖到 0 或末尾时滑块有一半画在条外,
    // 贴着屏幕边缘的那半截被切掉,读起来像没拖到头。触点换算用同一个内缩,手指和滑块才对得上。
    val insetPx = with(density) { ThumbRadiusDragging.toPx() }
    fun Float.toFraction(): Float {
        val usable = widthPx - insetPx * 2
        return if (usable <= 0f) 0f else ((this - insetPx) / usable).coerceIn(0f, 1f)
    }
    val latestPositionProvider by rememberUpdatedState(positionProvider)
    val latestBufferedProvider by rememberUpdatedState(bufferedPositionProvider)
    val latestOnSeekStart by rememberUpdatedState(onSeekStart)
    val latestOnSeekTo by rememberUpdatedState(onSeekTo)
    val latestOnSeekFinished by rememberUpdatedState(onSeekFinished)
    val latestOnTapSeek by rememberUpdatedState(onTapSeek)
    fun currentFraction(): Float =
        if (duration > 0) (latestPositionProvider().toFloat() / duration).coerceIn(0f, 1f) else 0f
    fun currentBufferedFraction(): Float =
        if (duration > 0) (latestBufferedProvider().toFloat() / duration).coerceIn(0f, 1f) else 0f
    fun commitTapSeek(targetMillis: Long) {
        val tapSeek = latestOnTapSeek
        if (tapSeek != null) {
            tapSeek(targetMillis)
        } else {
            latestOnSeekTo(targetMillis)
            latestOnSeekFinished()
        }
    }

    val isTouchLike by rememberUpdatedState(LocalPointerSource.current.isTouchLike)
    val label = stringResource(Res.string.player_progress)
    val wavePath = remember { Path() }

    Box(
        modifier = modifier
            .heightIn(min = if (compact) CompactTouchHeight else TouchHeight)
            .onSizeChanged { widthPx = it.width }
            .then(if (duration > 0) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .pointerInput(duration) {
                if (duration <= 0) {
                    hoverX = null
                    return@pointerInput
                }
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull() ?: continue
                        when (event.type) {
                            PointerEventType.Enter, PointerEventType.Move -> {
                                if (change.type == PointerType.Mouse) {
                                    hoverX = change.position.x
                                }
                            }
                            PointerEventType.Exit -> hoverX = null
                            else -> Unit
                        }
                    }
                }
            }
            // 手写的进度轨没有任何自带语义:读屏在这里既读不出播到哪了,也没有可用的动作。
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(current = currentFraction(), range = 0f..1f)
                setProgress { target ->
                    if (duration <= 0) {
                        false
                    } else {
                        commitTapSeek(target.coerceIn(0f, 1f).toPosition(duration))
                        true
                    }
                }
            }
            .pointerInput(duration) {
                if (duration <= 0) return@pointerInput
                var dragFraction = 0f
                var relativeMode = true
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        dragging = true
                        relativeMode = isTouchLike
                        latestOnSeekStart()
                        if (relativeMode) {
                            dragFraction = currentFraction()
                        } else {
                            latestOnSeekTo(offset.x.toFraction().toPosition(duration))
                        }
                    },
                    onDragEnd = {
                        dragging = false
                        latestOnSeekFinished()
                    },
                    onDragCancel = {
                        dragging = false
                        latestOnSeekFinished()
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        if (relativeMode) {
                            val usable = widthPx - insetPx * 2
                            if (usable > 0f) {
                                dragFraction = (dragFraction + dragAmount / usable).coerceIn(0f, 1f)
                                latestOnSeekTo(dragFraction.toPosition(duration))
                            }
                        } else {
                            latestOnSeekTo(change.position.x.toFraction().toPosition(duration))
                        }
                    },
                )
            }
            // 点一下直接跳过去。和拖拽分成两个 pointerInput:合在一起就得自己区分
            // "按下没动"和"按下拖了",而这正是两个手势检测器各自已经做过的事。
            .pointerInput(duration) {
                if (duration <= 0) return@pointerInput
                detectTapGestures { offset ->
                    commitTapSeek(offset.x.toFraction().toPosition(duration))
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(ThumbRadiusDragging * 2)) {
            val fraction = currentFraction()
            val bufferedFraction = currentBufferedFraction()
            val trackY = size.height / 2
            val trackPx = trackHeight.toPx()
            val start = insetPx
            val span = (size.width - insetPx * 2).coerceAtLeast(0f)
            fun x(f: Float) = start + span * f
            // **波浪模式下未播段从已播段末端隔一道缝才开始**,不从头铺到尾:铺满的话波浪是叠在
            // 一条直线上画的,像一根线上缠着另一根。M3E 的 wavy indicator 就是这样断开的。
            val restStart = if (wavy && fraction > 0f) {
                (x(fraction) + WaveGap.toPx() + trackPx).coerceAtMost(x(1f))
            } else {
                x(0f)
            }
            if (restStart < x(1f)) {
                drawLine(
                    color = inactiveColor,
                    start = Offset(restStart, trackY),
                    end = Offset(x(1f), trackY),
                    strokeWidth = trackPx,
                    cap = StrokeCap.Round,
                )
            }
            // 缓冲段压在底色上、片段与已播之下。**在片段底下**是因为缓冲通常已经跑到画面之外
            // 那么远,盖在上面的话整条 SponsorBlock 染色都会被它遮掉,而那个染色要回答的
            // "前面哪儿有段"比"那一段缓冲了没有"有用。
            if (bufferedFraction > fraction && x(bufferedFraction) > restStart) {
                drawLine(
                    color = bufferedColor,
                    start = Offset(restStart, trackY),
                    end = Offset(x(bufferedFraction), trackY),
                    strokeWidth = trackPx,
                    cap = StrokeCap.Round,
                )
            }
            // 片段画在底色之上、已播进度之下:进度条的首要信息是"播到哪了",
            // 片段是背景标注,盖住进度会本末倒置。
            if (duration > 0) {
                segments.forEach { segment ->
                    val from = (segment.startMillis.toFloat() / duration).coerceIn(0f, 1f)
                    val to = (segment.endMillis.toFloat() / duration).coerceIn(0f, 1f)
                    if (to <= from) return@forEach
                    val segStart = if (wavy && fraction > 0f) maxOf(x(from), restStart) else x(from)
                    val segEnd = x(to)
                    if (segEnd <= segStart) return@forEach
                    drawLine(
                        color = segment.color,
                        start = Offset(segStart, trackY),
                        end = Offset(segEnd, trackY),
                        strokeWidth = trackPx,
                        // 方头:圆头会让相邻的两段之间露出一道底色,看着像有缝隙。
                        cap = StrokeCap.Butt,
                    )
                }
            }
            if (fraction > 0f) {
                val amp = waveAmplitude.toPx()
                if (amp > 0.1f) {
                    // 正弦波,波长固定、随相位平移。起点振幅从 0 渐起:左端贴着槽的起点,不从
                    // 半空里冒出来。复用 Remembered Path 避免 60fps 帧分配。
                    val wavelength = WaveLength.toPx()
                    val endX = x(fraction)
                    wavePath.rewind()
                    wavePath.moveTo(x(0f), trackY)
                    var px = x(0f)
                    while (px < endX) {
                        px = (px + WaveStepPx).coerceAtMost(endX)
                        val ramp = ((px - x(0f)) / wavelength).coerceIn(0f, 1f)
                        val y = trackY + amp * ramp *
                            sin((px / wavelength) * TwoPi - wavePhase.floatValue)
                        wavePath.lineTo(px, y)
                    }
                    drawPath(wavePath, activeColor, style = Stroke(width = trackPx, cap = StrokeCap.Round))
                } else {
                    drawLine(
                        color = activeColor,
                        start = Offset(x(0f), trackY),
                        end = Offset(x(fraction), trackY),
                        strokeWidth = trackPx,
                        cap = StrokeCap.Round,
                    )
                }
            }
            // M3E 轨道末端 4dp 止点，提示进度终点边界。
            if (duration > 0 && fraction < 0.995f) {
                drawCircle(
                    color = activeColor,
                    radius = StopDotRadius.toPx(),
                    center = Offset(x(1f), trackY),
                )
            }
            drawCircle(
                color = activeColor,
                radius = thumbRadius.toPx(),
                center = Offset(x(fraction), trackY),
            )
        }

        // 时间气泡。**不占布局高度**:它上报 0×0,画在进度条上方的界外 —— 占了高度的话,一按
        // 下去整条控制条就往上长一截,手指下的东西跟着挪。水平方向跟着滑块,贴边时收在条内。
        // 鼠标悬停但未按住时预览光标处时间(及所在跳过段落名称),用 inverseSurface 与按住态主色区分。
        val currentHoverX = hoverX
        if (timeBubble && duration > 0 && (dragging || currentHoverX != null)) {
            val fraction = currentFraction()
            val gapPx = with(density) { (BubbleGap + ThumbRadiusDragging).roundToPx() }
            val previewing = !dragging && currentHoverX != null
            val targetFraction = if (dragging) fraction else currentHoverX!!.toFraction()
            val targetMillis = if (dragging) latestPositionProvider() else targetFraction.toPosition(duration)
            val segmentLabel = if (previewing) {
                segments.firstOrNull { targetMillis in it.startMillis..it.endMillis }
                    ?.label
                    ?.takeIf { it.isNotBlank() }
            } else {
                null
            }
            val bubbleContainer = if (dragging) activeColor else MaterialTheme.colorScheme.inverseSurface
            val bubbleContent = if (dragging) contentColorFor(activeColor) else MaterialTheme.colorScheme.inverseOnSurface
            Surface(
                color = bubbleContainer,
                contentColor = bubbleContent,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .layout { measurable, constraints ->
                        val bubble = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                        layout(0, 0) {
                            val center = insetPx + (widthPx - insetPx * 2) * targetFraction
                            val x = (center - bubble.width / 2f).roundToInt()
                                .coerceIn(0, (widthPx - bubble.width).coerceAtLeast(0))
                            bubble.place(x, -bubble.height - gapPx)
                        }
                    },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = Spacing.Tight, vertical = Spacing.Hair),
                ) {
                    // 字形同横划读数与定时倒计时(ClockAxes);等宽,拖动与悬停扫动时不左右抖。
                    Text(
                        text = formatDurationMillis(targetMillis),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontFamily = rememberClockFont(),
                            fontFeatureSettings = "tnum",
                        ),
                    )
                    if (segmentLabel != null) {
                        Text(
                            text = MetaSeparator + segmentLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = bubbleContent.copy(alpha = 0.8f),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** 波浪的振幅与波长,取 M3E wavy progress indicator 的量级;周期是相位走完一圈的时长。 */
private val WaveAmplitude = 3.dp
private val WaveLength = 28.dp
/** 1x 下波浪平移一个波长的时长。更短的话静静听着时它像在抖。 */
private const val WavePeriodMillis = 3_200

/** 已播波浪与未播直线之间的缝。 */
private val WaveGap = 4.dp

/** 倍速的下限,只为算波浪周期时不除以 0。 */
private const val MinWaveSpeed = 0.1f

/** 波浪相位节流间隔（~30fps）与单帧最大耗时钳制，避免 120-240Hz 屏高频提交 GPU 帧。 */
private const val WaveFrameDelayMillis = 33L
private const val MaxWaveFrameDeltaMillis = 100L
private val TwoPi = (2.0 * PI).toFloat()

/** 画波浪时每一小段的步长。2px 在任何密度下都看不出折线。 */
private const val WaveStepPx = 2f

/** 未播段与缓冲段在 onSurface 上的透明度,见 [SeekBar] 的 inactiveColor。 */
private const val InactiveAlpha = 0.28f
private const val BufferedAlpha = 0.55f

/** 进度条上要染色的一段。颜色与名称由调用方给 —— 类别到颜色和文案的映射是 SponsorBlock 的领域知识。 */
data class SeekBarSegment(
    val startMillis: Long,
    val endMillis: Long,
    val color: Color,
    val label: String? = null,
)

private fun Float.toPosition(duration: Long): Long = (this * duration).toLong()
