package dev.bilby.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bilby.ui.BilbyWindowSize
import dev.bilby.ui.barsAndCutout
import dev.bilby.ui.isAtLeast
import dev.bilby.ui.rememberBilbyWindowSize
import dev.bilby.ui.theme.CjkFontFamily
import dev.bilby.BiliLog
import dev.bilby.data.DanmakuPrefs
import dev.bilby.elapsedRealtimeMillis
import dev.bilby.player.PlaybackHost
import dev.bilby.player.PlayerHandle
import dev.bilby.player.PlayerListener
import dev.bilby.player.PositionTick
import dev.bilby.ui.LocalPlaybackHost
import dev.nihildigit.danmaku.Danmaku
import dev.nihildigit.danmaku.DanmakuClock
import dev.nihildigit.danmaku.DanmakuController
import dev.nihildigit.danmaku.DanmakuImageSource
import dev.nihildigit.danmaku.DanmakuLayer
import dev.nihildigit.danmaku.DanmakuOptions
import dev.nihildigit.danmaku.SmoothedDanmakuClock
import dev.nihildigit.danmaku.SpecialDanmaku
import dev.nihildigit.danmaku.rememberDanmakuController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

/** 弹幕从哪来。两种形态的差别只在这里,排布与渲染都一样。 */
sealed interface DanmakuFeed {

    /** 整池已知(点播)。 */
    data class Pool(val danmaku: List<Danmaku>) : DanmakuFeed

    /**
     * 逐条到达(直播)。**`playTimeMillis` 会被忽略并就地重打** —— 服务端时间戳和播放器时间轴
     * 不是同一根,而渲染层手里就有播放器位置。
     */
    data class Stream(val arrivals: Flow<Danmaku>) : DanmakuFeed
}

/**
 * 把播放器接到弹幕引擎上。**这一层只做接线** —— 测量、排布、画布尺寸都在库里,见
 * [DanmakuController]。
 *
 * @param fontSizeSp 由调用方按播放器形态给(见 [DanmakuFontSizeSp]),层自己不认识"全屏"。
 * @param cid 这池弹幕属于谁。换一条要整池重编;直播没有分 P,传房间号。
 */
@Composable
fun PlayerDanmakuLayer(
    player: PlayerHandle,
    prefs: DanmakuPrefs,
    feed: DanmakuFeed,
    specialPool: List<SpecialDanmaku>,
    cid: Long,
    fontSizeSp: Float,
    /**
     * 自己刚发出去的弹幕。**与 [feed] 的形态无关**,两种都可能有 —— 所以它不是
     * [DanmakuFeed.Stream] 的一个变体,而是单独一条。
     */
    selfDanmaku: Flow<Danmaku> = emptyFlow(),
    /** 弹幕里的表情图从这里取,见 [Danmaku.images]。点播弹幕不带图。 */
    imageSource: DanmakuImageSource = DanmakuImageSource.None,
    /**
     * 让开顶部状态栏与挖孔范围(画中画小窗除外)。
     *
     * 单栏内嵌时外层 `playerPane` 已经垫过黑边并 `consumeWindowInsets`,这里量到 0 不会重复叠加;
     * 竖屏全屏或双栏下播放器顶到屏幕上边缘,这里负责把弹幕画布往下让出状态栏/前摄挖孔高度。
     */
    avoidSystemBars: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val isLive = feed is DanmakuFeed.Stream
    val playback = LocalPlaybackHost.current
    val clock = remember(player, isLive) {
        // 直播时钟是单调墙钟,本来就连续;点播读的是播放器每 10ms 一格的位置,要抹平。
        if (isLive) LiveDanmakuClock() else SmoothedDanmakuClock(PlayerDanmakuClock(playback))
    }
    val options = remember(prefs, fontSizeSp) {
        DanmakuOptions(
            fontSizeSp = fontSizeSp,
            opacity = prefs.opacity,
            density = prefs.density,
            frameRateCap = prefs.frameRateCap,
            scrollShowArea = prefs.scrollShowArea,
        )
    }
    val controller = rememberDanmakuController(
        clock,
        options,
        baseTextStyle = DanmakuTextStyle,
        contentKey = cid,
        imageSource = imageSource,
    )

    // 高级弹幕整池可能达数千条且跨分段无序到达:脱离组合体并在后台排好序后再交给状态持有者,
    // 避免重组期间在 UI 主线程同步跑 TimSort。
    LaunchedEffect(controller, specialPool) {
        val sorted = if (specialPool.isSortedByStartTime()) {
            specialPool
        } else {
            withContext(Dispatchers.Default) {
                specialPool.sortedBy { it.startTimeMillis }
            }
        }
        controller.setSpecial(sorted)
    }

    // **只监听弹幕要的信号。** 播放状态归播放器壳监听(它管常亮和播放按钮);两者曾经挤在同一个
    // listener 里,于是"谁该关心什么"看不出来,弹幕这一层也就搬不走。
    var selfPlaying by remember(player, isLive) { mutableStateOf(clock.isPlaying) }
    var selfDiscontinuityNonce by remember(player, isLive) { mutableIntStateOf(0) }
    DisposableEffect(player, controller, isLive) {
        val listener = object : PlayerListener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                selfPlaying = if (isLive) true else isPlaying
                controller.notifyDiscontinuity()
            }

            // 覆盖 seek(拖拽松手、双击 ±10 秒、播完重播)。帧循环空闲挂起时只认这一条和兜底
            // 轮询,不接的话 seek 之后弹幕要等最坏 500ms 才跟上;同时通知平滑时钟立即对齐新位置。
            override fun onPositionDiscontinuity(oldPositionMillis: Long, newPositionMillis: Long, isSeek: Boolean) {
                selfDiscontinuityNonce++
                controller.notifyDiscontinuity()
            }

            override fun onPlaybackSpeedChanged(speed: Float) = controller.notifyChanged()
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    when (feed) {
        is DanmakuFeed.Pool -> LaunchedEffect(controller, feed.danmaku) {
            controller.setPool(feed.danmaku)
            logDanmakuReport(controller)
        }

        is DanmakuFeed.Stream -> {
            LaunchedEffect(controller, feed.arrivals) {
                feed.arrivals.collect { controller.appendNow(it) }
            }
            // 直播的时间轴只增不减,定期把已经离场的丢掉。点播不做:回退 seek 要用到过去那一段。
            LaunchedEffect(controller) {
                while (true) {
                    delay(LIVE_TRIM_INTERVAL_MILLIS)
                    controller.trimBefore(clock.positionMillis - LIVE_TRIM_KEEP_MILLIS)
                }
            }
        }
    }

    // 点播下 `tdanmaku 0.2.2` 的 `appendNow` 要求时间戳不早于池末，整段池内会被静默拒绝且不画外框；
    // 点播自发弹幕改为由叠层直接按播放时钟绘制官方样式细外框并滚动。直播仍走 `appendNow`。
    val selfEntries = remember(cid) { mutableStateListOf<ActiveSelfDanmaku>() }
    LaunchedEffect(prefs.enabled) {
        if (!prefs.enabled) selfEntries.clear()
    }
    LaunchedEffect(controller, selfDanmaku, isLive, cid, prefs.enabled) {
        selfDanmaku.collect { dm ->
            if (isLive) {
                controller.appendNow(dm)
            } else if (prefs.enabled) {
                val now = clock.positionMillis
                val occupied = selfEntries.mapTo(mutableSetOf()) { it.lane }
                var lane = 0
                while (lane in occupied && lane < SELF_DANMAKU_MAX_LANES - 1) lane++
                val initialElapsed = if (clock.isPlaying) 0f else SELF_DANMAKU_PAUSED_ENTRY_MILLIS
                selfEntries.add(
                    ActiveSelfDanmaku(
                        key = "${dm.id}:${now}:${selfEntries.size}",
                        text = dm.text,
                        color = Color(dm.color or 0xFF000000.toInt()),
                        startTimeMillis = now - initialElapsed.toLong(),
                        lane = lane,
                        elapsedMillis = initialElapsed,
                    ),
                )
            }
        }
    }

    // **关掉时整个不进组合**,不是画了个空 —— 帧循环由组合驱动,不进组合就没有那条协程。
    if (!prefs.enabled) return
    val insetModifier = if (avoidSystemBars) {
        modifier.windowInsetsPadding(
            WindowInsets.barsAndCutout.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        )
    } else {
        modifier
    }
    Box(insetModifier.clipToBounds()) {
        DanmakuLayer(controller, Modifier.fillMaxSize())
        if (!isLive && selfEntries.isNotEmpty()) {
            SelfDanmakuOverlay(
                entries = selfEntries,
                clock = clock,
                playing = selfPlaying,
                discontinuityNonce = selfDiscontinuityNonce,
                fontSizeSp = fontSizeSp,
                opacity = prefs.opacity,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private class ActiveSelfDanmaku(
    val key: String,
    val text: String,
    val color: Color,
    val startTimeMillis: Long,
    val lane: Int,
    var elapsedMillis: Float = 0f,
)

@Composable
private fun SelfDanmakuOverlay(
    entries: MutableList<ActiveSelfDanmaku>,
    clock: DanmakuClock,
    playing: Boolean,
    discontinuityNonce: Int,
    fontSizeSp: Float,
    opacity: Float,
    modifier: Modifier = Modifier,
) {
    // 仅在 Canvas 绘制阶段读取 frameTick，跳过每帧组合，并按 withFrameNanos 真实帧间隔推进；
    // 暂停态下直接退出帧循环不空转，由 playing / discontinuityNonce 变化重新唤醒。
    var frameTick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(entries.isNotEmpty(), clock, playing, discontinuityNonce) {
        if (entries.isEmpty()) return@LaunchedEffect
        val clockPosNow = clock.positionMillis
        var idx = entries.lastIndex
        while (idx >= 0) {
            val entry = entries[idx]
            val expectedClock = entry.startTimeMillis + entry.elapsedMillis.toLong()
            if (kotlin.math.abs(clockPosNow - expectedClock) > SELF_DANMAKU_SEEK_TOLERANCE_MILLIS) {
                entries.removeAt(idx)
            }
            idx--
        }
        frameTick++
        if (!playing) return@LaunchedEffect

        var lastFrameNanos = 0L
        while (entries.isNotEmpty() && clock.isPlaying) {
            withFrameNanos { frameNanos ->
                val dtMillis = if (lastFrameNanos == 0L) {
                    0f
                } else {
                    ((frameNanos - lastFrameNanos).coerceIn(0L, 100_000_000L)) / 1_000_000f
                }
                lastFrameNanos = frameNanos

                val speed = clock.playbackSpeed.takeIf { it.isFinite() && it > 0f } ?: 1f
                val clockPos = clock.positionMillis

                var i = entries.lastIndex
                while (i >= 0) {
                    val entry = entries[i]
                    if (dtMillis > 0f) {
                        entry.elapsedMillis += dtMillis * speed
                    }
                    val expectedClock = entry.startTimeMillis + entry.elapsedMillis.toLong()
                    val jumped = kotlin.math.abs(clockPos - expectedClock) > SELF_DANMAKU_SEEK_TOLERANCE_MILLIS
                    if (entry.elapsedMillis > SELF_DANMAKU_DURATION_MILLIS || jumped) {
                        entries.removeAt(i)
                    }
                    i--
                }
                frameTick = frameNanos
            }
        }
    }

    val textMeasurer = rememberTextMeasurer()
    val alpha = opacity.coerceIn(0.1f, 1f)
    val style = remember(fontSizeSp, alpha) {
        DanmakuTextStyle.copy(
            fontSize = fontSizeSp.sp,
            shadow = Shadow(
                color = Color.Black.copy(alpha = 0.85f * alpha),
                offset = Offset(1.5f, 1.5f),
                blurRadius = 2.5f,
            ),
        )
    }
    val measuredLayouts = remember(entries.toList(), style, alpha) {
        entries.associate { entry ->
            entry.key to textMeasurer.measure(
                text = entry.text,
                style = style.copy(color = entry.color.copy(alpha = alpha)),
                maxLines = 1,
            )
        }
    }

    Canvas(modifier = modifier) {
        // 读取 frameTick 建立绘制失效订阅，仅重绘不重组。
        @Suppress("UNUSED_VARIABLE")
        val tick = frameTick
        val padH = 6.dp.toPx()
        val padV = 2.dp.toPx()
        val topMargin = 8.dp.toPx()
        val laneGap = 6.dp.toPx()
        val strokeWidth = 1.dp.toPx()
        val corner = CornerRadius(2.dp.toPx(), 2.dp.toPx())
        val borderColor = Color.White.copy(alpha = 0.9f * alpha)

        for (i in 0 until entries.size) {
            val entry = entries[i]
            val layout = measuredLayouts[entry.key] ?: continue
            val progress = (entry.elapsedMillis / SELF_DANMAKU_DURATION_MILLIS.toFloat()).coerceAtLeast(0f)
            if (progress > 1f) continue

            val boxWidth = layout.size.width + padH * 2f
            val boxHeight = layout.size.height + padV * 2f
            val x = size.width - progress * (size.width + boxWidth)
            val y = topMargin + entry.lane * (boxHeight + laneGap)
            if (y + boxHeight > size.height) continue

            drawRoundRect(
                color = borderColor,
                topLeft = Offset(x, y),
                size = Size(boxWidth, boxHeight),
                cornerRadius = corner,
                style = Stroke(width = strokeWidth),
            )
            drawText(
                textLayoutResult = layout,
                topLeft = Offset(x + padH, y + padV),
            )
        }
    }
}

private const val SELF_DANMAKU_DURATION_MILLIS = 6_500L
private const val SELF_DANMAKU_PAUSED_ENTRY_MILLIS = 1_100f
private const val SELF_DANMAKU_SEEK_TOLERANCE_MILLIS = 1_500L
private const val SELF_DANMAKU_MAX_LANES = 4

/**
 * 弹幕的字体,同界面正文(见 [CjkFontFamily])。不给的话引擎用 `TextStyle.Default`,桌面上
 * 汉字走 Skia 的回退,英文系统里同一行字粗细不一。是个顶层常量:它是控制器的 remember 键,
 * 每次组合新建一个会让整池弹幕重编。
 */
private val DanmakuTextStyle = TextStyle(fontFamily = CjkFontFamily)

/**
 * 播放器形态对应的弹幕字号。大画面上观看距离没变,字可以略大,**不是必须大**。
 * 对齐 PiliPlus `danmaku_options.dart` 的默认档:15sp 基准,大画面 ×1.2 = 18sp。
 *
 * **分档看画面有多大,不看是不是全屏。** 两栏布局里内嵌画面占整窗高度,和全屏差不多大,
 * 按「非全屏」给小一档的话,同样大的画面上字忽大忽小。横着的窗口不到两栏宽时(手机横屏、拉窄
 * 的桌面窗口)画面按宽度排,高度同样顶满窗口,也归大档(见 [rememberLargePlayer])。只有竖排
 * 单栏那块十几行高的画面用小档。大画面各形态同档还有一个好处:进出全屏字号不变,弹幕引擎不必
 * 整池重编。
 *
 * 用户设的倍数([dev.bilby.data.DanmakuPrefs.fontScale])乘在档上,档与档之间的大小关系不变。
 *
 * **反过来"轨道数定死、拿画布高度反推字号"是错的**:内嵌播放器只有几百像素高,除以一个固定
 * 轨道数会算出偏大的字号 —— 那正是内嵌详情页字明显偏大过的原因。所以只分两档。
 */
object DanmakuFontSizeSp {
    const val Compact = 15f
    const val Large = 18f

    /**
     * 画中画小窗只有屏宽的三分之一上下,而 sp 不随窗口缩:按内嵌那一档画,一行弹幕就占掉小窗
     * 一半宽,几条就把画面盖满。
     */
    const val Pip = 11f

    /**
     * @param largePlayer 画面撑满窗口高度,见 [rememberLargePlayer]。
     * @param scale 用户设的倍数。
     */
    fun of(largePlayer: Boolean, pip: Boolean, scale: Float): Float = scale * when {
        pip -> Pip
        largePlayer -> Large
        else -> Compact
    }
}

/** 画面有没有撑满窗口的高度:全屏、两栏布局,或者窗口是横着的。 */
@Composable
fun rememberLargePlayer(isFullscreen: Boolean): Boolean {
    val twoPane = rememberBilbyWindowSize().isAtLeast(BilbyWindowSize.Expanded)
    val window = LocalWindowInfo.current.containerSize
    return isFullscreen || twoPane || window.width > window.height
}

/**
 * 点播的弹幕时钟,位置读服务发的刻度(见 [PositionTick])。
 *
 * **不读 MediaController 的 `getCurrentPosition()`。** 它在本地做"锚点位置 + 经过时间 × 倍速"
 * 外推,而 `setPlaybackSpeed()` 立刻 masking 新倍速却不同步刷新那个锚点,于是新倍速被追认到
 * 已经过去的那段时间上,读数跳过头,session 回包落地后再纠正回来。长按加速每次都经过这个
 * 窗口,表现是松手瞬间弹幕集体跳一下。锚点是 controller 的私有状态,那一侧无解。
 *
 * 服务自己发刻度是唯一的修法:刻度带着自己的锚点,倍速一变服务立刻发新的一条。**这不是绕过
 * MediaController** —— 控制动作(播放、暂停、跳转、倍速)照旧全走 controller,这条流上只有
 * 状态,和播放页读 [PlaybackHost.state] 是同一个方向。
 */
private class PlayerDanmakuClock(private val playback: PlaybackHost) : DanmakuClock {

    private val tick get() = playback.positionTicks.value

    /**
     * **每帧当场问播放器,不外推。**
     *
     * 弹幕的横坐标是播放位置的直接函数(`x = viewport.right - (t - emitTime) * 每毫秒像素`,
     * 见 [DanmakuHost] 的类注释),排布本身跟倍速无关。所以位置读数抖多少,弹幕就跳多少 ——
     * 这一层唯一要保证的事,就是 [DanmakuClock] 契约里那句"逐帧连续"。
     *
     * 半秒一条的刻度([PlaybackHost.positionTicks])不满足这一条,消费方必须自己外推,
     * 而外推需要一个速率,能拿到的只有 `playbackParameters.speed` —— **那是请求的倍速,不是
     * 位置正在遵守的倍速**。长按加速的那一刻它立刻变成 3×,而位置还要按 1× 走完已经写进
     * AudioTrack 的那几百毫秒(media3 用一队 checkpoint 记着新参数从哪个输出位置起算,见
     * `DefaultAudioSink.applyMediaPositionParameters`)。外推于是跑到真实位置前面,等下一条
     * 刻度落地再被拽回来 —— 按下和松开各跳一次,方向相反。
     *
     * 那个差来自拿请求倍速去外推:请求倍速和实际倍速在过渡期里本来就不是同一个数。**所以这里
     * 不外推**:服务与界面同进程,直接问播放器([PlaybackHost.currentPositionMillis])。
     * 这个读数每 10ms 才更新一格,逐帧的平滑在外面那层 [SmoothedDanmakuClock] 里做,它的速率
     * 是从读数本身估出来的。
     *
     * **这不是"改用 MediaController 的 getCurrentPosition"** —— 那一侧才是要避开的东西:
     * 它在自己进程里按"锚点 + 经过时间 × 倍速"外推,锚点是它的私有状态,变速时同样对不齐,
     * 而且外部既读不到也刷不了(见 [PositionTick])。这里问的是播放器本人。
     *
     * 服务还没起来时退回刻度:那时播放器根本不存在,读数只能是最后一次已知的位置。
     */
    override val positionMillis: Long
        get() = playback.currentPositionMillis()
            ?: tick.positionAt(elapsedRealtimeMillis())

    override val isPlaying: Boolean get() = tick.isPlaying

    override val playbackSpeed: Float get() = tick.speed
}

/**
 * 直播的弹幕时钟:**一条自己的单调时间轴**,和媒体时间轴无关。
 *
 * 不能用播放器的位置。直播 HLS 的 `currentPosition` 是相对于**滑动窗口**的,旧分片被丢弃、
 * 窗口起点前移时读数会往回跳,而编排器把"位置回退"理解成 seek:清空时间轴,同时开始拒收
 * 新的追加。表现是弹幕出现几秒后集体消失,周期性复现。
 *
 * 直播也不需要跟媒体时间轴对齐:弹幕是"此刻到达、此刻显示",没有 seek 也没有回看,唯一的
 * 要求是单调地按 1 倍速往前走。
 *
 * **[isPlaying] 恒为 true,不委托给播放器。** 这条时间轴是自己的,暂停时它照走 —— 委托出去
 * 的话两者对不上:帧循环在暂停时挂起,而每来一条弹幕又会触发一帧重排,画面于是按已经走掉的
 * 那段时间跳一格再冻住,一卡一卡地往前挪。暂停的是画面,弹幕照流。
 */
private class LiveDanmakuClock : DanmakuClock {
    private val start = TimeSource.Monotonic.markNow()
    override val positionMillis: Long get() = start.elapsedNow().inWholeMilliseconds
    override val isPlaying: Boolean get() = true
    override val playbackSpeed: Float get() = 1f
}

/**
 * 编排统计走日志,不进界面。它是"为什么这段弹幕比网页里少"的唯一解释。
 *
 * 条数是**当前窗口**的,不是整池的。窗口推进每秒都在发生,那条路径不打日志 —— 只有换池子
 * 才打,否则 logcat 里全是它。
 */
private fun logDanmakuReport(controller: DanmakuController) {
    val report = controller.report
    if (report.inputCount == 0) return
    // 峰值同屏要单独走一次全表扫描,只有真要打这行日志时才值得。
    BiliLog.d(
        "弹幕编排 窗口内 ${report.inputCount} 条,上屏 ${report.scheduledCount},布局丢弃 " +
            "${report.droppedByLayoutCount},峰值同屏 ${controller.peakConcurrency()}," +
            "耗时 ${report.compileDurationMillis}ms",
    )
}

/** 裁剪间隔。这一步是 O(丢掉的条数),不必频繁。 */
private const val LIVE_TRIM_INTERVAL_MILLIS = 30_000L

/** 裁剪时在播放位置之前保留多久。留一个穿屏时长的余量,免得把还在屏上的裁掉。 */
private const val LIVE_TRIM_KEEP_MILLIS = 15_000L

private fun List<SpecialDanmaku>.isSortedByStartTime(): Boolean {
    for (i in 1 until size) {
        if (this[i - 1].startTimeMillis > this[i].startTimeMillis) return false
    }
    return true
}
