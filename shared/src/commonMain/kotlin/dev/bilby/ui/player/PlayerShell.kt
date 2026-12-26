package dev.bilby.ui.player

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clipToBounds

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.BrightnessLow
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Opacity
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.SignalCellularAlt
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import dev.bilby.data.CenterClusterConfig
import dev.bilby.data.CenterSlotAction
import dev.bilby.data.CenterSlotConfig
import dev.bilby.data.DEFAULT_DOUBLE_TAP_SEEK_SECONDS
import dev.bilby.data.DEFAULT_DOUBLE_TAP_ZONE_FRACTION
import dev.bilby.data.DEFAULT_VERTICAL_ZONE_FRACTION
import dev.bilby.data.MAX_DOUBLE_TAP_ZONE_FRACTION
import dev.bilby.data.MAX_SEEK_SECONDS
import dev.bilby.data.MAX_VERTICAL_ZONE_FRACTION
import dev.bilby.data.MIN_DOUBLE_TAP_ZONE_FRACTION
import dev.bilby.data.MIN_SEEK_SECONDS
import dev.bilby.data.MIN_VERTICAL_ZONE_FRACTION
import dev.bilby.data.PlayerControlId
import dev.bilby.data.PlayerLayoutPrefs
import dev.bilby.data.PlayerPanelItem
import dev.bilby.data.SwipeSeekSensitivity
import dev.bilby.data.VerticalSwipeAction
import dev.bilby.elapsedRealtimeMillis
import dev.bilby.player.PlayerHandle
import dev.bilby.ui.components.LocalEditableFocusTracker
import dev.bilby.ui.components.LocalPointerSource
import dev.bilby.player.PlayerListener
import dev.bilby.player.PlayerPhase
import dev.bilby.ui.LocalPlaybackHost
import dev.bilby.ui.rememberBilbyWindowSize
import dev.bilby.ui.useTwoPaneMediaLayout
import dev.bilby.resources.*
import dev.bilby.stringResource
import dev.bilby.ui.barsAndCutout
import dev.bilby.ui.components.BiliAsyncImage
import dev.bilby.ui.components.rememberLoadingVisible
import dev.bilby.ui.theme.FixedColors
import dev.bilby.ui.theme.PlayerTheme
import dev.bilby.ui.theme.Spacing
import dev.bilby.ui.theme.tabular
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 播放器外壳能提供哪些手势。**直播把 [seek] 关掉** —— 直播那条时间轴上没有"往回拖"这回事,
 * 而手势层本身(方向锁定、浮层、长按快进)两边一模一样,没有理由各写一份。
 */
data class PlayerGestureOptions(
    /** 内容流本身是否允许跳转进度;直播关闭。 */
    val seek: Boolean = true,
    /** 画面横划调整进度。关闭它不影响进度条与键盘左右方向键。 */
    val swipeSeek: Boolean = true,
    /** 两侧双击进退。关闭后整屏双击播放/暂停,不影响横划进度。 */
    val doubleTapSeek: Boolean = true,
    /** 两侧双击单次步进秒数（1..300）。 */
    val doubleTapSeekSeconds: Int = DEFAULT_DOUBLE_TAP_SEEK_SECONDS,
    /** 纵向滑动手势总开关（默认左亮右音，可自定义为亮度/音量/切换剧集/无）。 */
    val brightnessAndVolume: Boolean = true,
    /** 长按选择临时倍速。 */
    val fastForward: Boolean = true,
    /** 长按时展开倍速选档条并允许滑动切换或锁定倍速;关闭后仅按默认倍速临时加速并在画面顶部显示提示。 */
    val fastForwardDial: Boolean = true,
    /** 左侧纵向滑动动作。 */
    val leftVerticalSwipe: VerticalSwipeAction = VerticalSwipeAction.Brightness,
    /** 右侧纵向滑动动作。 */
    val rightVerticalSwipe: VerticalSwipeAction = VerticalSwipeAction.Volume,
    /** 两侧纵向滑动热区宽度占比（0.20..0.50）。 */
    val verticalZoneFraction: Float = DEFAULT_VERTICAL_ZONE_FRACTION,
    /** 横划进度灵敏度。 */
    val swipeSeekSensitivity: SwipeSeekSensitivity = SwipeSeekSensitivity.Standard,
    /** 横划进度时顶部两角松手取消区开关。 */
    val swipeSeekCancelZone: Boolean = true,
    /** 两侧双击快进/快退热区宽度占比（0.15..0.40）。 */
    val doubleTapZoneFraction: Float = DEFAULT_DOUBLE_TAP_ZONE_FRACTION,
)

/**
 * 隔离播放器高频时间刻度([positionMillis]、[bufferedPositionMillis]、[durationMillis])与拖拽目标，
 * 避免 200ms 轮询与 60fps 拖拽触发外层 [PlayerShell] 全树重组。
 */
@Stable
class PlayerProgressState {
    var positionMillis by mutableLongStateOf(0L)
    var bufferedPositionMillis by mutableLongStateOf(0L)
    var durationMillis by mutableLongStateOf(0L)
    var dragPositionMillis by mutableStateOf<Long?>(null)
    val displayPositionMillis: Long get() = dragPositionMillis ?: positionMillis

    /**
     * 最近一次已提交 seek 的目标位置与锁定期截止时刻(单调时钟)。
     * 播放器异步完成 seek 前,200ms/500ms 轮询读到的仍是旧位置;锁定期内跳过旧位置避免进度条回弹。
     */
    internal var pendingSeekTargetMillis: Long? = null
        private set
    internal var pendingSeekUntilMillis: Long = 0L
        private set

    internal fun markPendingSeek(targetMillis: Long, nowMillis: Long = elapsedRealtimeMillis()) {
        positionMillis = targetMillis
        pendingSeekTargetMillis = targetMillis
        pendingSeekUntilMillis = nowMillis + PENDING_SEEK_LOCK_MILLIS
    }

    internal fun clearPendingSeek() {
        pendingSeekTargetMillis = null
        pendingSeekUntilMillis = 0L
    }

    internal fun activePendingTarget(nowMillis: Long = elapsedRealtimeMillis()): Long? {
        val target = pendingSeekTargetMillis ?: return null
        if (nowMillis >= pendingSeekUntilMillis) {
            clearPendingSeek()
            return null
        }
        return target
    }

    internal fun syncPolledPosition(polledMillis: Long, nowMillis: Long = elapsedRealtimeMillis()) {
        val target = pendingSeekTargetMillis
        if (target != null) {
            val expired = nowMillis >= pendingSeekUntilMillis
            val reached = abs(polledMillis - target) <= PENDING_SEEK_SETTLE_TOLERANCE_MILLIS
            if (!expired && !reached) return
            clearPendingSeek()
        }
        positionMillis = polledMillis
    }

    internal fun onSeekDiscontinuity(newPositionMillis: Long) {
        val clamped = newPositionMillis.coerceAtLeast(0L)
        val target = pendingSeekTargetMillis
        if (target != null && abs(clamped - target) > PENDING_SEEK_SETTLE_TOLERANCE_MILLIS) {
            // 连续快进/快退时前一次 seek 的迟到回调,保留更新的 pending 目标。
            return
        }
        clearPendingSeek()
        if (dragPositionMillis == null) {
            positionMillis = clamped
        }
    }
}

/**
 * 外壳交给内容层的东西:壳知道、而 slot 又必须知道的那些。
 *
 * 它同时是 [BoxScope],所以 slot 里可以直接用 `align()` 摆位置。
 */
@Stable
class PlayerShellScope internal constructor(
    private val box: BoxScope,
    val isPlaying: Boolean,
    val playWhenReady: Boolean,
    val isFullscreen: Boolean,
    val locked: Boolean,
    val controlsVisible: Boolean,
    val canPrevious: Boolean,
    val canNext: Boolean,
    val progressState: PlayerProgressState,
    /**
     * 底部控制条实测的高度。overlay 层要让开控制条的东西(字幕)按它抬,不再猜档位 ——
     * 一行与两行排法差着五十来 dp,常量只按得了一种。收起着时保留上一次的高度。
     */
    val controlBarHeight: Dp,
    /** 播放器外层容器实测宽高，供浮层（如互动投票）按真实画幅尺寸自适配；未量到前为 [Dp.Unspecified]。 */
    val containerWidth: Dp,
    val containerHeight: Dp,
    val speed: Float,
    internal val actions: PlayerShellActions,
) : BoxScope by box {

    /** 显示用位置:拖拽中是拖到的目标,否则是播放器当前位置。 */
    val positionMillis: Long get() = progressState.displayPositionMillis

    /** 已缓冲到哪儿,画在进度条上。拖拽中不跟着拖走 —— 它说的是流,不是手指。 */
    val bufferedPositionMillis: Long get() = progressState.bufferedPositionMillis

    val durationMillis: Long get() = progressState.durationMillis

    /** 有交互发生,自动隐藏重新计时。控制条里每个按钮都该调它。 */
    fun keepControlsAwake() = actions.keepAwake()

    /** 菜单展开期间不自动隐藏控件 —— 菜单是浮在控件上的,控件收了菜单就没了依托。 */
    fun setMenuOpen(open: Boolean) = actions.setMenuOpen(open)

    fun togglePlayPause() = actions.togglePlayPause()

    fun seekToPrevious() = actions.seekToPrevious()

    fun seekToNext() = actions.seekToNext()

    fun seekByMillis(deltaMillis: Long) = actions.seekByMillis(deltaMillis)

    /** 进度条按下:先暂停,松手时按 [onSeekFinished] 决定要不要恢复。 */
    fun onSeekStart() = actions.seekStart()

    /** 拖拽中只更新本地位置,不真 seek —— 每帧 seek 会让播放器不停丢缓冲重新起播。 */
    fun onSeekTo(positionMillis: Long) = actions.seekTo(positionMillis)

    fun onSeekFinished() = actions.seekFinished()

    /** 单击进度条直接 seek,不走暂停/恢复周期。 */
    fun onTapSeek(positionMillis: Long) = actions.tapSeek(positionMillis)

    fun toggleFullscreen() = actions.toggleFullscreen()
}

internal class PlayerShellActions(
    val keepAwake: () -> Unit,
    val setMenuOpen: (Boolean) -> Unit,
    val togglePlayPause: () -> Unit,
    val seekToPrevious: () -> Unit,
    val seekToNext: () -> Unit,
    val seekByMillis: (Long) -> Unit,
    val seekStart: () -> Unit,
    val seekTo: (Long) -> Unit,
    val seekFinished: () -> Unit,
    val tapSeek: (Long) -> Unit,
    val toggleFullscreen: () -> Unit,
)

/**
 * 播放器外壳:画面、手势、控件显隐、全屏、锁。**视频与直播共用这一份。**
 *
 * 壳只持有"看得见的瞬时状态"——控件显不显示、手势进行到哪、画面比例。
 * [locked] 与 [isFullscreen] **由页面持有并传进来**,不在壳里:决定它们的是返回键的语义
 * (先解锁、再退全屏、再退页面),那是页面的事,壳没有资格替它排序。
 *
 * 内容通过两个 slot 挂上来:[overlay] 压在画面之上、控制条之下(弹幕、字幕),
 * [controlBar] 是底部控制条的全部内容。两者都能从 [PlayerShellScope] 读到壳的状态。
 *
 * @param attached 播放器此刻装的是不是这一页要的东西。为 false 时不挂 [PlayerSurface],
 *   改画 [placeholderCoverUrl] —— 播放器全 app 共用一份、跨页面存活,点开新内容到它真正
 *   切过去之间有一段取流窗口,这段时间里画面上还是上一条的最后几帧。
 *   **不去暂停或销毁播放器**,那会打断后台连续播放,也违反"播放器归服务所有"。
 *
 *   它同时是屏幕常亮的判据:没有画面就没有理由拦着屏幕息。直播的纯音频模式据此传 false。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PlayerShell(
    player: PlayerHandle,
    attached: Boolean,
    placeholderCoverUrl: String,
    isFullscreen: Boolean,
    onFullscreenChange: (Boolean) -> Unit,
    /** 平板/宽屏双栏左列等大尺寸内嵌画面：复用全屏形态的控件排布，全屏专属壳层仍由 [isFullscreen] 控制。 */
    spaciousEmbedded: Boolean = false,
    locked: Boolean,
    onLockedChange: (Boolean) -> Unit,
    /** 只在全屏时显示。竖屏下标题就在播放器正下方,再印一遍是多余的。 */
    title: String,
    /**
     * 画面虽然没全屏,但已经铺到屏幕边缘、压在状态栏底下了。
     *
     * 这时状态栏的图标要转白(它落在画面的黑边或封面上),窗口也要允许铺进刘海那一条。
     */
    fullBleed: Boolean = false,
    /**
     * 再进一步:把状态栏整条收起来。
     *
     * 只有横屏两栏用得上 —— 那时状态栏一半压在黑画面上、一半压在浅色的简介栏上,而图标明暗
     * 是整条一起设的,必然有一半看不见。竖排不需要,状态栏整条都落在画面上,转白就够了。
     * 导航栏两种情况都留着。
     */
    hideStatusBar: Boolean = false,
    /**
     * 画面顶部画一条渐变。**页面在画面左上角挂了返回/分享时传 true** —— 那两个按钮画在壳
     * 外面,渐变若跟着它们走就会压在弹幕上，把顶上一两条洗淡;交给壳画,它就落在弹幕下面
     * (见 [MediaTopScrim])。
     */
    topScrim: Boolean = false,
    /**
     * 播放器状态之外的等待:取流协程在飞、失败后的重试退避。这些窗口里播放器停在 IDLE,
     * 光看 BUFFERING 盖不住,由页面把服务报的 loading 传进来,和缓冲共用同一个指示器。
     */
    externalLoading: Boolean = false,
    modifier: Modifier = Modifier,
    gestures: PlayerGestureOptions = PlayerGestureOptions(),
    speedController: PlaybackSpeedController? = null,
    /** 是否在壳内渲染长按倍速层;竖屏单栏内嵌时由外层画在画面正下方,此处传 false。 */
    showSpeedOverlay: Boolean = true,
    /** 全屏顶栏右端的东西。只在全屏、控件可见且未锁定时组合(顶栏本身就这样)。 */
    topBarActions: @Composable RowScope.() -> Unit = {},
    /**
     * 内嵌时右上角的东西(视频页的分享)。**跟控件一起显隐**:画面上常驻一颗按钮,看视频时它
     * 一直压在画面的右上角。左上角的返回不走这里,见 [MediaBackButton] 为什么它常驻。
     */
    embeddedTopActions: @Composable RowScope.() -> Unit = {},
    overlay: @Composable PlayerShellScope.() -> Unit = {},
    controlBar: @Composable PlayerShellScope.() -> Unit = {},
    /**
     * 盖在一切之上的面板(播放设置)。**单独一个槽,不放进 [controlBar]**:控制条整条随显隐进出,
     * 面板放在里面就被它一起收走;也不放进 [overlay]:那一层在控制条下面,面板会被控制条压住。
     */
    panel: @Composable PlayerShellScope.() -> Unit = {},
    /**
     * 窗口此刻在画中画里。全屏顶栏、锁、内嵌右上角都不画;overlay 照画,小窗里弹幕画不画由
     * 调用方按设置决定(见 BilbyPlayer),控制条由调用方换成精简的一行。
     *
     * 两个平台不一样的只有"触摸归谁"。Android 的小窗触摸不交给应用,点它出来的是系统那一层
     * (播放、暂停由 MediaSession 给),控件整个收起就行。桌面的小窗是自己缩出来的窗口
     * ([rememberPipWindow] 非 null):中央播放键、加载、控件显隐与平时同一套,右上角换成
     * 置顶、回到窗口、关闭;双击回到窗口,拖动挪窗口。
     */
    pip: Boolean = false,
    /** 画面上的滚轮是否调节音量(全屏与宽屏双栏左列不参与页面纵向滚动,滚轮调音量;窄屏内嵌留给页面滚动)。 */
    wheelAdjustsVolume: Boolean = isFullscreen,
    /** 键盘 `D` 切换弹幕开关。 */
    onToggleDanmaku: (() -> Unit)? = null,
    /** 键盘 `Enter` 唤起并聚焦弹幕输入框。 */
    onRequestDanmakuInput: (() -> Unit)? = null,
    /** 播放器面板与中央簇自定义配置。 */
    layoutPrefs: PlayerLayoutPrefs = LocalPlayerLayoutPrefs.current,
    /** 顶栏自定义面板项的业务控件渲染器；null 时走兼容的 [topBarActions]。 */
    topBarControlRenderer: (@Composable RowScope.(PlayerPanelItem.Control) -> Unit)? = null,
    /** 当前页已开启且有有效字幕正文:控件隐藏播放期间将位置轮询提高到 150ms,避免字幕延迟半秒或漏句。 */
    activeSubtitles: Boolean = false,
    /** 当前会话内的画面比例模式，默认保持原始比例。 */
    scaleMode: VideoScaleMode = VideoScaleMode.Original,
) {
    val pipWindow = rememberPipWindow().takeIf { pip }
    val pipClickThrough = pipWindow?.clickThrough == true
    val effectiveLocked = locked || pipClickThrough
    var pipOpacityOpen by remember(pipWindow) { mutableStateOf(false) }
    var pipLockNoticeNonce by remember(pipWindow) { mutableIntStateOf(0) }
    var pipLockNoticeVisible by remember(pipWindow) { mutableStateOf(false) }
    LaunchedEffect(pipLockNoticeNonce, pipClickThrough) {
        if (pipLockNoticeNonce == 0 || !pipClickThrough) {
            pipLockNoticeVisible = false
            return@LaunchedEffect
        }
        pipLockNoticeVisible = true
        delay(2600)
        pipLockNoticeVisible = false
    }
    // 在小窗里离开了这一页(键盘返回、队列播完退页)时,窗口不能留在右下角那一小块里。
    // 正常出小窗时 key 变成 null,这里对旧的那个再调一次 exit,它已经不在小窗里,什么也不做。
    // 退出小窗时同步解除小窗锁,避免回到主窗口后界面仍处于锁定态。
    DisposableEffect(pipWindow) {
        onDispose {
            pipWindow?.setClickThrough(false)
            pipWindow?.exit()
            if (pipWindow != null && locked) onLockedChange(false)
        }
    }
    // 组件动效走 spring,不走转场那套 tween。easing-and-duration 页的注:"In the expressive
    // update, components and motion now use the motion physics system, which uses springs.
    // Products should migrate to the new system." 位移用 spatial,透明度用 effects ——
    // effects 那组是无回弹的,透明度回弹既没有物理意义也看得出来。
    //
    // 取 standard 那一套,不取外层主题的 expressive:理由同 [PlayerTheme]。这几个规格在壳的
    // 主题层外面就算好了,读 MaterialTheme 拿到的还是外层那一套,所以直接点名。
    val motion = PlayerMotion
    val spatialSpec = motion.fastSpatialSpec<IntSize>()
    // scaleIn/scaleOut 动的是 Float,和展开收起不是同一个类型参数。
    val scaleSpec = motion.fastSpatialSpec<Float>()
    val spatialOffsetSpec = motion.fastSpatialSpec<IntOffset>()
    val effectsSpec = motion.fastEffectsSpec<Float>()

    // 尺寸属于播放器,不属于详情页。重新挂画面时同步读当前值,不能等下一条尺寸变化事件:
    // Media3 对相同尺寸去重,连播的两条竖屏视频可能根本没有新的尺寸事件。
    var videoAspect by remember(player, attached) { mutableStateOf(player.videoSize.displayAspect()) }
    // 全屏方向记住最近一次已知的横竖结果:换条途中尺寸短暂为 UNKNOWN 时只遮住画面,
    // 不把正在竖屏全屏连播的窗口拧回横屏再拧回来。
    var lastKnownPortrait by remember(player) { mutableStateOf(videoAspect?.let { it < 1f } == true) }
    videoAspect?.let { lastKnownPortrait = it < 1f }
    var isPlaying by remember { mutableStateOf(player.isPlaying) }
    /**
     * "要不要放",不是"此刻在不在出声"。中央播放键的形态看它:缓冲中、取流中 [isPlaying] 都是
     * false,拿它画的话,起播那几百毫秒里加载的空档会闪出一帧"停着"的正圆播放键,紧接着又变回
     * 加载、再变成暂停。
     */
    var playWhenReady by remember { mutableStateOf(player.playWhenReady) }
    var buffering by remember { mutableStateOf(player.playbackState == PlayerPhase.BUFFERING) }
    /**
     * 这个壳挂上以来播放器到过 READY 没有。**起播那一段等待和播放途中的缓冲分开对待**,
     * 见下面 loadingVisible 的说明。
     */
    var everReady by remember { mutableStateOf(player.playbackState == PlayerPhase.READY) }
    val progress = remember { PlayerProgressState() }

    DisposableEffect(player, attached) {
        progress.clearPendingSeek()
        val listener = object : PlayerListener {
            @Suppress("PARAMETER_NAME_CHANGED_ON_OVERRIDE")
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            @Suppress("PARAMETER_NAME_CHANGED_ON_OVERRIDE")
            override fun onPlayWhenReadyChanged(ready: Boolean) {
                playWhenReady = ready
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                buffering = playbackState == PlayerPhase.BUFFERING
                if (playbackState == PlayerPhase.READY) everReady = true
            }

            override fun onPositionDiscontinuity(oldPositionMillis: Long, newPositionMillis: Long, isSeek: Boolean) {
                if (isSeek) {
                    progress.onSeekDiscontinuity(newPositionMillis)
                } else {
                    videoAspect = player.videoSize.displayAspect()
                }
            }

            // 每批事件读取当前快照。UNKNOWN 也要接收:换流期间不能沿用上一条的比例。
            override fun onEvents() {
                videoAspect = player.videoSize.displayAspect()
            }
        }
        player.addListener(listener)
        // 已连接的 controller 初始快照可直接读取,不依赖重放过去的事件。
        videoAspect = player.videoSize.displayAspect()
        isPlaying = player.isPlaying
        buffering = player.playbackState == PlayerPhase.BUFFERING
        playWhenReady = player.playWhenReady
        onDispose {
            progress.clearPendingSeek()
            player.removeListener(listener)
        }
    }

    // 常亮的条件是**此刻真的挂着画面**,不只是在出声,更不是"页面在前台"。有画面才有理由
    // 不让屏幕息:人正在看。
    //
    // [attached] 就是这个判据,不必另开一条通道:它已经决定了挂 PlayerSurface 还是画占位封面。
    // 直播的纯音频模式因此自然落在不常亮那一侧——画面位置是一张封面,而声音本来就该能息屏
    // 接着听。听视频不受影响:那条分支上这个壳根本不会被组合。
    KeepScreenOn(isPlaying && attached)

    val isSeeking by remember { derivedStateOf { progress.dragPositionMillis != null } }
    var resumeAfterDrag by remember { mutableStateOf(false) }
    var controlBarHeight by remember(isFullscreen, pip) { mutableStateOf(0.dp) }
    var containerWidth by remember { mutableStateOf(Dp.Unspecified) }
    var containerHeight by remember { mutableStateOf(Dp.Unspecified) }
    val density = LocalDensity.current

    val userSpeed = speedController?.speed ?: player.playbackSpeed

    var controlsVisible by remember { mutableStateOf(true) }
    var menuOpen by remember { mutableStateOf(false) }
    // 每次操作控件都让自动隐藏重新计时:记下最近一次交互的时刻供自动隐藏循环检查,不走 Compose
    // 状态,否则鼠标在画面上移动时(500~1000Hz)每帧都会触发整棵 PlayerShell 重组并重启协程。
    val lastInteractionMillis = remember { longArrayOf(elapsedRealtimeMillis()) }
    val keepAwake = { lastInteractionMillis[0] = elapsedRealtimeMillis() }
    // 光标停在控件上(顶栏、控制条、中央键、锁)时不自动隐藏。只看移动的话,光标停在进度条上
    // 不动,3 秒后控制条就在光标底下收走了。几块控件共用一个 source:hoverable 在控件退场
    // 被移除时会补发 Exit,悬停状态不会卡在 true。
    val controlsHover = remember { MutableInteractionSource() }
    val hoveringControls by controlsHover.collectIsHoveredAsState()

    // 手势的反馈只有画面正中那个浮层,而横屏时手指往往正压在它上面。触感补的是"这一下认了"
    // 这件事:长按真的进了加速、锁真的合上了、拖到取消区了。
    val haptics = LocalHapticFeedback.current
    val focusManager = LocalFocusManager.current
    val latestMenuOpen by rememberUpdatedState(menuOpen)
    val playback = LocalPlaybackHost.current
    val playbackState by playback.state.collectAsStateWithLifecycle()
    val brightness = rememberWindowBrightness()
    val volume = rememberMediaVolume()
    val systemStatus = rememberPlayerSystemStatus(enabled = isFullscreen && !pip)

    /** 正在进行的手势;横划与纵划在第一段位移里定死,见下面的 onDrag。 */
    var gesture by remember { mutableStateOf<PlayerGesture?>(null) }
    var dragging by remember { mutableStateOf(false) }
    var dragAxisLocked by remember { mutableStateOf(false) }
    var dragStartX by remember { mutableFloatStateOf(0f) }
    val dragAccumulated = remember { object { var value = Offset.Zero } }
    /** 纵向滑动切集状态：direction 1 = 上滑下一集，-1 = 下滑上一集，0 = 未定方向。 */
    var episodeSwipeActive by remember { mutableStateOf(false) }
    var episodeSwipeDirection by remember { mutableIntStateOf(0) }
    var episodeSwipeArmed by remember { mutableStateOf(false) }
    val episodeSwipeMinPx = with(density) { 48.dp.toPx() }
    val latestCanPrevious by rememberUpdatedState(playbackState.queue?.canPrevious == true)
    val latestCanNext by rememberUpdatedState(playbackState.queue?.canNext == true)

    /** 纵划时浮层要显示的百分比。 */
    var adjustValue by remember { mutableFloatStateOf(0f) }

    /**
     * 双击进退的短暂提示,非 null 时显示;正负决定贴哪一边。**提示还在时同方向再双击就累加**
     * (见 [accumulateNudge]),换方向从头算。每次双击照旧只往前后挪 10 秒,累加的只是读数。
     */
    var seekNudgeMillis by remember { mutableStateOf<Long?>(null) }

    /**
     * 双击画面中间切了播放/暂停。**让中央播放键亮一下**,它从一种形态变到另一种的那一下就是
     * 反馈;不把整套控件都唤出来 —— 人只是想停一下,不是要调什么。
     *
     * 计数器而不是布尔:连着双击两次要各亮一次,布尔第二次没有变化。
     */
    var playToggleFlash by remember { mutableIntStateOf(0) }
    var flashVisible by remember { mutableStateOf(false) }
    LaunchedEffect(playToggleFlash) {
        if (playToggleFlash == 0) return@LaunchedEffect
        flashVisible = true
        delay(PLAY_TOGGLE_FLASH_MILLIS)
        flashVisible = false
    }

    /**
     * 横划 seek 时手指是不是落在了取消区(顶部两角)。非 null 表示"松手就取消"。
     * null 表示这次拖拽压根不允许取消 —— 见 [SeekCancelZoneFraction] 上的说明。
     */
    var seekCancelArmed by remember { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(seekNudgeMillis) {
        if (seekNudgeMillis == null) return@LaunchedEffect
        delay(HINT_VISIBLE_MILLIS)
        seekNudgeMillis = null
    }

    /**
     * 鼠标还是手指,决定点按手势按哪套约定解释,见 [PointerSource]。**鼠标**:单击播放/暂停,
     * 双击全屏,移动鼠标唤出控件 —— 桌面播放器的通行约定,鼠标没有"点一下看看控件"的必要,
     * 光标一动控件就出来了。**手指**:单击切换控件,双击按落点进退或暂停,和原来一样。
     */
    val pointerSource = LocalPointerSource.current

    /** 滚轮与方向键调音量时,音量浮层停留多久;每调一下重新计时。 */
    var levelHintNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(levelHintNonce) {
        if (levelHintNonce == 0) return@LaunchedEffect
        delay(HINT_VISIBLE_MILLIS)
        // 这段时间里开始了拖拽的话,浮层归拖拽管,不在这里收。
        if (!dragging && (gesture as? PlayerGesture.Adjust)?.kind == VerticalAdjust.Volume) gesture = null
    }

    /** 音量加减一档:滚轮一格、方向键一下都是这一步,浮层用纵划那一个。 */
    val nudgeVolume: (Float) -> Unit = nudge@{ step ->
        val control = volume ?: return@nudge
        val value = (control.current() + step).coerceIn(0f, control.maxValue)
        control.set(value)
        adjustValue = value
        gesture = PlayerGesture.Adjust(VerticalAdjust.Volume, value)
        levelHintNonce++
    }

    val focusRequester = remember { FocusRequester() }
    val editableFocus = LocalEditableFocusTracker.current
    LaunchedEffect(Unit) {
        if (!editableFocus.isEditableFocused) {
            runCatching { focusRequester.requestFocus() }
        }
    }
    var speedWasActive by remember { mutableStateOf(false) }
    LaunchedEffect(speedController?.active) {
        if (speedController?.active == true) {
            controlsVisible = false
            speedWasActive = true
        } else if (speedWasActive) {
            focusRequester.requestFocus()
            speedWasActive = false
        }
    }

    /** 定下这一次拖拽在做什么。返回 null 表示这次不做事(或由纵划切集接管)。 */
    val startGesture: (Boolean, Long) -> PlayerGesture? = start@{ horizontal, playerPosition ->
        if (horizontal) {
            return@start if (gestures.seek && gestures.swipeSeek) PlayerGesture.Seek(playerPosition) else null
        }
        if (!gestures.brightnessAndVolume) return@start null
        val zoneFraction = gestures.verticalZoneFraction.coerceIn(
            MIN_VERTICAL_ZONE_FRACTION,
            MAX_VERTICAL_ZONE_FRACTION,
        )
        val verticalAction = when {
            dragStartX < zoneFraction -> gestures.leftVerticalSwipe
            dragStartX > 1f - zoneFraction -> gestures.rightVerticalSwipe
            else -> VerticalSwipeAction.None
        }
        when (verticalAction) {
            VerticalSwipeAction.Brightness ->
                brightness?.let { PlayerGesture.Adjust(VerticalAdjust.Brightness, it.current()) }
            VerticalSwipeAction.Volume ->
                volume?.let { PlayerGesture.Adjust(VerticalAdjust.Volume, it.current()) }
            VerticalSwipeAction.Episode -> {
                if (latestCanPrevious || latestCanNext) {
                    episodeSwipeActive = true
                    episodeSwipeDirection = 0
                    episodeSwipeArmed = false
                }
                null
            }
            VerticalSwipeAction.None -> null
        }
    }

    // **有人在看这个读数的时候查得勤一些。** 控件收起时进度条和时间都不在屏上,500ms 只是
    // 为了让下次唤出控件时数字已经是对的;控件展开或正在拖动时这个数就是屏幕上一直在动的
    // 东西,500ms 的量化让秒数看起来一顿一顿,而拖完松手那一下的回弹也要等最多半秒。
    //
    // 不一律用快的那一档:控件收起是这一页最常见的状态(还包括息屏只出声),而轮询本身要
    // 跨 binder 问一次 session。
    LaunchedEffect(attached) {
        videoAspect = if (!attached) null else player.videoSize.displayAspect()
    }

    val pollInterval = when {
        controlsVisible || isSeeking -> POSITION_POLL_ACTIVE_MILLIS
        activeSubtitles && isPlaying -> POSITION_POLL_SUBTITLE_MILLIS
        else -> POSITION_POLL_IDLE_MILLIS
    }
    LaunchedEffect(player, pollInterval) {
        while (true) {
            if (progress.dragPositionMillis == null) progress.syncPolledPosition(player.currentPosition)
            progress.bufferedPositionMillis = player.bufferedPosition
            progress.durationMillis = player.duration.coerceAtLeast(0)
            if (attached) videoAspect = player.videoSize.displayAspect()
            delay(pollInterval)
        }
    }

    // 自动隐藏的时长按系统无障碍设置放宽。设置里「操作时长」调长了的人,就是来不及在 3 秒里
    // 找到按钮的人;控件里有图标、有文字、有可点的东西,三样都报上去,系统按最宽的那条给。
    val accessibilityManager = LocalAccessibilityManager.current
    val hideDelayMillis = remember(accessibilityManager) {
        accessibilityManager?.calculateRecommendedTimeoutMillis(
            CONTROLS_HIDE_DELAY_MILLIS,
            containsIcons = true,
            containsText = true,
            containsControls = true,
        ) ?: CONTROLS_HIDE_DELAY_MILLIS
    }
    // 进画中画那一刻把控件收起;出来之后照常点一下再唤出。
    LaunchedEffect(pip) { if (pip) controlsVisible = false }
    LaunchedEffect(controlsVisible, isPlaying, isSeeking, menuOpen, hoveringControls) {
        // 暂停时控件常驻:此时用户多半正要点什么,把它藏掉只会逼人再点一次。
        if (controlsVisible && isPlaying && !isSeeking && !menuOpen && !hoveringControls) {
            lastInteractionMillis[0] = elapsedRealtimeMillis()
            while (true) {
                val elapsed = (elapsedRealtimeMillis() - lastInteractionMillis[0]).coerceAtLeast(0L)
                val remaining = hideDelayMillis - elapsed
                if (remaining <= 0L) {
                    controlsVisible = false
                    break
                }
                delay(remaining)
            }
        }
    }

    // 传布尔而不是比例本身:比例是浮点,解码过程里会有细微抖动,直接当 DisposableEffect
    // 的 key 会让全屏反复重设方向。
    FullscreenEffect(
        isFullscreen,
        isPortraitVideo = lastKnownPortrait,
        fullBleed = fullBleed,
        hideStatusBar = hideStatusBar,
    )

    val togglePlayPause = {
        // 看 playWhenReady,和中央播放键画出来的形态同一个判据:缓冲中键上画的是"暂停",
        // 按下去就该是暂停,而不是因为此刻还没出声就再发一次播放。
        when {
            player.playWhenReady -> player.pause()
            else -> player.playOrReplay(playback)
        }
        keepAwake()
    }

    val actions = PlayerShellActions(
        keepAwake = keepAwake,
        setMenuOpen = { menuOpen = it },
        togglePlayPause = togglePlayPause,
        seekToPrevious = {
            player.seekToPrevious()
            keepAwake()
        },
        seekToNext = {
            player.seekToNext()
            keepAwake()
        },
        seekByMillis = { deltaMillis ->
            if (gestures.seek) {
                nudgeSeek(player, progress, deltaMillis)
                seekNudgeMillis = accumulateNudge(seekNudgeMillis, deltaMillis)
            }
            keepAwake()
        },
        seekStart = {
            resumeAfterDrag = player.isPlaying
            player.pause()
        },
        seekTo = { progress.dragPositionMillis = it },
        seekFinished = {
            val shouldResume = resumeAfterDrag
            resumeAfterDrag = false
            progress.dragPositionMillis?.let { target ->
                commitSeek(player, progress, target)
                progress.dragPositionMillis = null
                if (shouldResume) player.play()
            }
            keepAwake()
        },
        tapSeek = { target ->
            progress.dragPositionMillis = null
            commitSeek(player, progress, target)
            keepAwake()
        },
        toggleFullscreen = {
            onFullscreenChange(!isFullscreen)
            keepAwake()
        },
    )

    var wereControlsVisible by remember { mutableStateOf(controlsVisible) }
    var wasMenuOpen by remember { mutableStateOf(menuOpen) }
    LaunchedEffect(controlsVisible, menuOpen) {
        val hidControls = wereControlsVisible && !controlsVisible
        val closedMenu = wasMenuOpen && !menuOpen
        wereControlsVisible = controlsVisible
        wasMenuOpen = menuOpen
        if ((hidControls || closedMenu) && !editableFocus.isEditableFocused && speedController?.active != true) {
            focusRequester.requestFocus()
        }
    }

    // 壳里的一切(控件、菜单、手势提示,以及调用方塞进来的 overlay 与控制条)都按深色主题取色,
    // 见 [PlayerTheme]。
    PlayerTheme {
    Box(
        modifier = modifier
            .background(Color.Black)
            .onSizeChanged { size ->
                containerWidth = with(density) { size.width.toDp() }
                containerHeight = with(density) { size.height.toDp() }
            }
            // 鼠标:在播放器范围内移动就唤出控件并重新计时,按下时把键盘焦点拿到播放器上(快捷键
            // 要它)。挂在最外层、在 Initial 阶段只看不吃:挂在画面那一层的话,光标停在控制条上
            // 时移动事件被控制条接走,控件会在光标底下收起。焦点只在按下时拿,不在移动时拿:
            // 光标路过就抢焦点,别处输入框里正在打的字会落到播放器上。
            //
            // 光标离开播放器就立即收起,不等计时:两栏布局里光标移去右栏读评论时,控件没有理由
            // 在画面上再挂 3 秒。暂停时照旧常驻,理由同自动隐藏。菜单开着时不收:菜单是弹出层,
            // 光标移进菜单对这个 Box 来说也是一次离开。
            .pointerInput(effectiveLocked, speedController) {
                awaitPointerEventScope {
                    var lastMousePos: Offset? = null
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val firstChange = event.changes.firstOrNull()
                        if (effectiveLocked || speedController?.active == true || firstChange?.type != PointerType.Mouse) continue
                        when (event.type) {
                            PointerEventType.Move -> {
                                if (firstChange.position == lastMousePos) continue
                                lastMousePos = firstChange.position
                                if (!controlsVisible) controlsVisible = true
                                keepAwake()
                            }
                            PointerEventType.Exit -> {
                                lastMousePos = null
                                if (!pointerSource.isTouchLike && isPlaying && !menuOpen && progress.dragPositionMillis == null) {
                                    controlsVisible = false
                                }
                            }
                            PointerEventType.Press -> {
                                lastMousePos = firstChange.position
                                focusRequester.requestFocus()
                            }
                        }
                    }
                }
            },
    ) {
        val scope = PlayerShellScope(
            box = this,
            isPlaying = isPlaying,
            playWhenReady = playWhenReady,
            isFullscreen = isFullscreen,
            locked = locked,
            controlsVisible = controlsVisible,
            canPrevious = playbackState.queue?.canPrevious == true,
            canNext = playbackState.queue?.canNext == true,
            progressState = progress,
            controlBarHeight = controlBarHeight,
            containerWidth = containerWidth,
            containerHeight = containerHeight,
            speed = userSpeed,
            actions = actions,
        )

        // 播放器装的是不是这一页要的东西,决定挂画面还是画占位——不判断的话,点开新内容到
        // 播放器真正切过去之间那段取流 + prepare 的窗口里,这里会一直显示上一条的残留帧。
        // 占位保持容器比例,不跳布局;切回真画面**不做转场**——它和取流、prepare、codec
        // 初始化撞在同一瞬间,加动效只会让"卡"更明显。
        if (attached) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds(),
                contentAlignment = Alignment.Center,
            ) {
                VideoSurface(
                    player = player,
                    modifier = Modifier.videoScaleLayout(videoAspect, scaleMode),
                )
            }
            // 未知不等于没有帧。Surface 必须先挂载(mpv 的输出初始化依赖它),但不能让未知
            // 比例的画面可见。只按尺寸揭开,不等可能早已发生的 onRenderedFirstFrame。
            if (videoAspect == null) Box(Modifier.fillMaxSize().background(Color.Black))
        } else if (placeholderCoverUrl.isNotEmpty()) {
            BiliAsyncImage(
                url = placeholderCoverUrl,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        }
        // 封面也拿不到时退化成纯黑——Box 本身的背景已经是黑的,不用再多画一层。

        // 取流在轮到这一条时才发生(LazyMediaSource),那段时间加上 prepare 画面全黑,
        // 没有指示的话和死机分不出来。BUFFERING 盖住取流、prepare 和播放途中的再缓冲;
        // externalLoading 补上播放器停在 IDLE 的等待(重试退避)。对观看的人全是同一件事:
        // 声音画面停了,但马上会回来 —— 所以是同一个指示器,不是几个各画各的。
        //
        // **短于 200ms 的缓冲不给指示器**([rememberLoadingVisible])。拖动进度、切清晰度、
        // 每次 seek 之后播放器都会进 BUFFERING 一两帧,画面正中闪一下圈比不闪更像出了问题。
        // 计时器嵌在条件内侧:那样每一次缓冲窗口都重新开始数,而不是整页只宽限开头那一次。
        //
        // 指示器本身画在中央播放键里(见下面的 [CenterPlayButton]),这里只算要不要显示。
        //
        // **起播那一段不走 200ms 的门槛。** 门槛是给播放途中的短暂缓冲的;起播之前页面已经在
        // 画面正中摆着同一颗键的加载形态(见 VideoScreen 的占位),壳接上来之后再等 200ms 才亮,
        // 中间就闪出一帧"暂停"的方块。所以第一次 READY 之前,在等就立刻显示。
        val waiting = buffering || externalLoading
        val loadingNow = when {
            !waiting -> false
            !everReady -> true
            else -> rememberLoadingVisible()
        }
        // **退场留一段宽限。** 起播是两段等待接力:先是取流(externalLoading),再是播放器缓冲
        // (BUFFERING),交接处常有一两帧、有时一两百毫秒两者都是 false。没有宽限的话指示器在
        // 空档里撤掉又回来,播放键跟着闪一下原形。起播那一段空档更长,宽限也给得更长。
        //
        // 初值取这一刻的读数:壳挂上时已经在等,键就直接以加载形态出现,不从别的形态变过去。
        var loadingVisible by remember { mutableStateOf(loadingNow) }
        LaunchedEffect(loadingNow) {
            if (loadingNow) {
                loadingVisible = true
            } else {
                delay(if (everReady) LOADING_EXIT_GRACE_MILLIS else STARTUP_EXIT_GRACE_MILLIS)
                loadingVisible = false
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                // 键盘快捷键(输入框聚焦时一律放行):
                // 空格播放/暂停,←→ ±10 秒(Shift+←→ ±60 秒),0–9 跳百分比,[/] 上下条,
                // ↑↓ 音量,M 静音,F 全屏,D 弹幕,Enter 输入弹幕。Esc 退全屏走 BackHandler。
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown || locked || editableFocus.isEditableFocused) return@onKeyEvent false
                    if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) return@onKeyEvent false
                    val digit = event.key.digitIndex()
                    if (digit != null) {
                        val dur = progress.durationMillis
                        if (event.isShiftPressed || !gestures.seek || dur <= 0L) return@onKeyEvent false
                        val target = (dur * digit / 10L).coerceIn(0L, dur)
                        commitSeek(player, progress, target)
                        keepAwake()
                        return@onKeyEvent true
                    }
                    when (event.key) {
                        Key.Spacebar -> {
                            togglePlayPause()
                            playToggleFlash++
                        }
                        Key.DirectionLeft, Key.DirectionRight -> {
                            if (!gestures.seek) return@onKeyEvent false
                            val step = if (event.isShiftPressed) LONG_SEEK_MILLIS else DOUBLE_TAP_SEEK_MILLIS
                            val delta = if (event.key == Key.DirectionLeft) -step else step
                            nudgeSeek(player, progress, delta)
                            seekNudgeMillis = accumulateNudge(seekNudgeMillis, delta)
                        }
                        Key.DirectionUp -> nudgeVolume(VOLUME_STEP)
                        Key.DirectionDown -> nudgeVolume(-VOLUME_STEP)
                        Key.M -> {
                            if (!playback.hasSoftwareVolume) return@onKeyEvent false
                            playback.toggleSoftwareMute()
                            val shown = if (playback.softwareMuted.value) 0f else playback.softwareVolume.value
                            adjustValue = shown
                            gesture = PlayerGesture.Adjust(VerticalAdjust.Volume, shown)
                            levelHintNonce++
                        }
                        Key.F -> onFullscreenChange(!isFullscreen)
                        Key.D -> {
                            val toggle = onToggleDanmaku ?: return@onKeyEvent false
                            toggle()
                            keepAwake()
                        }
                        Key.LeftBracket -> {
                            if (!gestures.seek) return@onKeyEvent false
                            player.seekToPrevious()
                            keepAwake()
                        }
                        Key.RightBracket -> {
                            if (!gestures.seek) return@onKeyEvent false
                            player.seekToNext()
                            keepAwake()
                        }
                        Key.Enter, Key.NumPadEnter -> {
                            val openInput = onRequestDanmakuInput ?: return@onKeyEvent false
                            controlsVisible = true
                            keepAwake()
                            openInput()
                        }
                        else -> return@onKeyEvent false
                    }
                    true
                }
                .focusRequester(focusRequester)
                .focusable()
                // 全屏与双栏左列的大画面上滚轮调音量。单栏内嵌时画面在可滚动的页面顶上,滚轮留给翻页。
                .pointerInput(locked, wheelAdjustsVolume) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type != PointerEventType.Scroll || !wheelAdjustsVolume || locked) continue
                            val change = event.changes.firstOrNull() ?: continue
                            val dy = change.scrollDelta.y
                            if (dy != 0f) {
                                nudgeVolume(if (dy < 0f) VOLUME_STEP else -VOLUME_STEP)
                                change.consume()
                            }
                        }
                    }
                }
                // 用鼠标看、控件收起且在播放时,光标跟着藏起来,不留一个箭头钉在画面上。
                .playerCursor(hidden = !pointerSource.isTouchLike && !controlsVisible && isPlaying && speedController?.active != true)
                .pointerInput(player, effectiveLocked, gestures, pipWindow, speedController) {
                    if (effectiveLocked) {
                        // 锁上时只留"点一下把解锁按钮唤出来",其余手势一概不接。
                        detectTapGestures(onTap = { controlsVisible = !controlsVisible })
                        return@pointerInput
                    }
                    detectTapGestures(
                        onTap = {
                            if (speedController?.active == true) return@detectTapGestures
                            if (latestMenuOpen) {
                                focusManager.clearFocus()
                                keepAwake()
                                return@detectTapGestures
                            }
                            if (pointerSource.isTouchLike) {
                                controlsVisible = !controlsVisible
                            } else {
                                togglePlayPause()
                                playToggleFlash++
                            }
                            keepAwake()
                        },
                        // 双击按落点分四段:两侧各四分之一是 ±10 秒,中间仍是播放/暂停,
                        // 对齐 PiliPlus 的左右边缘手势区域。
                        //
                        // 中间保留下来是因为双击暂停本来就在,直接换掉等于拿走一个已有的常用
                        // 操作;而三分法是 YouTube 立起来的惯例,两侧那两块也正是横屏握持时
                        // 拇指自然落到的位置。关掉 seek 的场景(直播)下四段退化成整屏播放/暂停。
                        onDoubleTap = double@{ offset ->
                            if (speedController?.active == true) return@double
                            // 窗口里双击进全屏,小窗里双击回窗口:同一个手势,放大一档。
                            if (pipWindow != null) {
                                pipWindow.exit()
                                return@double
                            }
                            if (!pointerSource.isTouchLike) {
                                onFullscreenChange(!isFullscreen)
                                return@double
                            }
                            val zoneFraction = gestures.doubleTapZoneFraction.coerceIn(
                                MIN_DOUBLE_TAP_ZONE_FRACTION,
                                MAX_DOUBLE_TAP_ZONE_FRACTION,
                            )
                            val edgeWidth = size.width * zoneFraction
                            val doubleTapSeekMillis = gestures.doubleTapSeekSeconds
                                .coerceIn(MIN_SEEK_SECONDS, MAX_SEEK_SECONDS) * 1_000L
                            when {
                                gestures.seek && gestures.doubleTapSeek && offset.x < edgeWidth ->
                                    nudgeSeek(player, progress, -doubleTapSeekMillis)
                                        .also { seekNudgeMillis = accumulateNudge(seekNudgeMillis, -doubleTapSeekMillis) }

                                gestures.seek && gestures.doubleTapSeek && offset.x > size.width - edgeWidth ->
                                    nudgeSeek(player, progress, doubleTapSeekMillis)
                                        .also { seekNudgeMillis = accumulateNudge(seekNudgeMillis, doubleTapSeekMillis) }

                                else -> {
                                    togglePlayPause()
                                    playToggleFlash++
                                }
                            }
                            keepAwake()
                        },
                    )
                }
                // 统一互斥的拖拽(横划 seek / 纵划亮度音量 / 小窗拖动)与长按倍速选档状态机。
                // PointerEventPass.Main 为自内向外(链尾优先)分发,放在 detectTapGestures 之后确保
                // 先拿到未消费的 down,且一旦认领拖拽或长按便先消费后续事件(含抬手)不漏给点按检测。
                .playerSurfaceGestures(
                    key1 = player,
                    locked = locked,
                    pipWindow = pipWindow,
                    speedController = speedController,
                    speedEnabled = gestures.fastForward && !locked && !pip,
                    dialEnabled = gestures.fastForwardDial,
                    forceHorizontalBelow = !showSpeedOverlay && gestures.fastForwardDial,
                    onSpeedStart = {
                        controlsVisible = false
                        gesture = null
                        episodeSwipeActive = false
                        episodeSwipeDirection = 0
                        episodeSwipeArmed = false
                        progress.dragPositionMillis = null
                        keepAwake()
                    },
                    onDragStart = { start, width, height ->
                        dragging = true
                        dragAxisLocked = false
                        gesture = null
                        episodeSwipeActive = false
                        episodeSwipeDirection = 0
                        episodeSwipeArmed = false
                        dragAccumulated.value = Offset.Zero
                        dragStartX = start.x / width
                        // **起手就在取消区里的话,这次拖拽不给取消。** 顶部两角本来就是
                        // 横屏握持时拇指容易搭上去的地方;不排除的话,从那儿起手的 seek
                        // 一动就被判成"要取消",而用户根本没往哪儿拖。
                        seekCancelArmed =
                            if (!gestures.swipeSeekCancelZone || inSeekCancelZone(start, width, height)) null else false
                    },
                    onDrag = drag@{ position, delta, width, height ->
                        dragAccumulated.value += delta
                        if (seekCancelArmed != null) {
                            val inZone = inSeekCancelZone(position, width, height)
                            // 进区的那一下给触感,出区不给:取消区没有边框,手指还压在画面上,
                            // 浮层上那行字改成"松手取消"是唯一的提示,而手指正挡在它附近。
                            // 只报"越过了门槛"这一次,所以判的是 false → true 那一次跳变。
                            if (inZone && seekCancelArmed == false) {
                                haptics.performHapticFeedback(
                                    HapticFeedbackType.GestureThresholdActivate,
                                )
                            }
                            seekCancelArmed = inZone
                        }

                        // 方向在第一段位移里定下,之后不再改判:不锁轴的话,横划途中手指
                        // 稍微飘一点就会跳去改音量。
                        val accumulated = dragAccumulated.value
                        if (!dragAxisLocked) {
                            dragAxisLocked = true
                            gesture = startGesture(
                                abs(accumulated.x) >= abs(accumulated.y),
                                progress.activePendingTarget() ?: player.currentPosition,
                            )
                        }

                        if (episodeSwipeActive) {
                            val thresholdPx = (height * EPISODE_SWIPE_THRESHOLD_FRACTION)
                                .coerceAtLeast(episodeSwipeMinPx)
                            val dy = accumulated.y
                            val dir = when {
                                dy < -8f -> 1
                                dy > 8f -> -1
                                else -> 0
                            }
                            val canTrigger = when (dir) {
                                1 -> latestCanNext
                                -1 -> latestCanPrevious
                                else -> false
                            }
                            val armed = canTrigger && abs(dy) >= thresholdPx
                            if (armed && !episodeSwipeArmed) {
                                haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                            }
                            episodeSwipeDirection = dir
                            episodeSwipeArmed = armed
                            return@drag
                        }

                        val current = gesture ?: return@drag

                        when (current) {
                            is PlayerGesture.Seek -> {
                                // 整屏宽对应多长:不超过 1 分钟的短视频按全长映射,避免半屏划到头;
                                // 更长视频按时长的四分之一取,夹在 1 到 5 分钟之间,再乘以灵敏度系数。
                                val dur = progress.durationMillis
                                val baseSpan = if (dur <= 60_000L) {
                                    dur.coerceAtLeast(1L)
                                } else {
                                    (dur / 4).coerceIn(60_000L, 300_000L)
                                }
                                val span = (baseSpan * gestures.swipeSeekSensitivity.spanMultiplier)
                                    .toLong()
                                    .coerceAtLeast(1L)
                                val target = current.startPositionMillis +
                                    (accumulated.x / width * span).toLong()
                                progress.dragPositionMillis = target.coerceIn(0L, dur.coerceAtLeast(0L))
                            }

                            is PlayerGesture.Adjust -> {
                                // 向上是变大,所以减去 y 的位移(屏幕坐标向下为正)。
                                val max = when (current.kind) {
                                    VerticalAdjust.Brightness -> brightness?.maxValue ?: 1f
                                    VerticalAdjust.Volume -> volume?.maxValue ?: 1f
                                }
                                val value = (current.startValue - accumulated.y / height)
                                    .coerceIn(0f, max)
                                adjustValue = value
                                when (current.kind) {
                                    VerticalAdjust.Brightness -> brightness?.set(value)
                                    VerticalAdjust.Volume -> volume?.set(value)
                                }
                            }
                        }
                    },
                    onDragEnd = {
                        dragging = false
                        dragAxisLocked = false
                        // 拖拽期间只动本地位置,松手才真 seek:每帧 seek 会让播放器不停丢
                        // 缓冲重新起播,表现为拖不动。和进度条的处理是同一套。
                        if (gesture is PlayerGesture.Seek && seekCancelArmed != true) {
                            progress.dragPositionMillis?.let { target ->
                                commitSeek(player, progress, target)
                            }
                        } else if (episodeSwipeActive && episodeSwipeArmed) {
                            when (episodeSwipeDirection) {
                                1 -> player.seekToNext()
                                -1 -> player.seekToPrevious()
                            }
                        }
                        gesture = null
                        episodeSwipeActive = false
                        episodeSwipeDirection = 0
                        episodeSwipeArmed = false
                        progress.dragPositionMillis = null
                        seekCancelArmed = null
                        keepAwake()
                    },
                    onDragCancel = {
                        dragging = false
                        dragAxisLocked = false
                        gesture = null
                        episodeSwipeActive = false
                        episodeSwipeDirection = 0
                        episodeSwipeArmed = false
                        progress.dragPositionMillis = null
                        seekCancelArmed = null
                    },
                ),
        )

        // 顶部渐变在 overlay **之前**,于是弹幕落在它上面而不是底下。托的是页面画在壳外面的
        // 那两个按钮(返回、分享),见 [MediaTopScrim]。
        //
        // **跟控件一起显隐,不常驻。** 常驻时看视频的大部分时间里画面顶上都压着一截黑,而常驻的
        // 返回键自带半透明容器(mediaControlContainer),不靠这条渐变也看得清。控件出来时它托住
        // 右上角的分享与控件那一层,同全屏顶栏。
        androidx.compose.animation.AnimatedVisibility(
            visible = topScrim && controlsVisible && !locked,
            enter = fadeIn(effectsSpec),
            exit = fadeOut(effectsSpec),
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
        ) {
            Box(modifier = Modifier.fillMaxWidth()) { MediaTopScrim() }
        }

        // 内容层:压在画面与手势层之上、控制条之下——声明顺序即 z 序。没有 pointerInput,
        // 不拦截手势,底下的双击/拖拽照常命中。
        scope.overlay()

        // 手势反馈按形态分三处(见 [PlayerHud] 的说明):横划进退在正中、音量与亮度用极窄竖条贴侧边、
        // 双击在落点那一侧;倍速提示归贴边或画面下方的选档覆盖层显示。
        val twoPane = rememberBilbyWindowSize().useTwoPaneMediaLayout
        val largePlayer = rememberLargePlayer(isFullscreen) || twoPane || spaciousEmbedded
        val currentGesture = gesture
        SeekHudLayer(
            gesture = currentGesture,
            progress = progress,
            seekCancelArmed = seekCancelArmed,
            effectsSpec = effectsSpec,
            modifier = Modifier.align(Alignment.Center),
        )

        var shownEpisodeDir by remember { mutableIntStateOf(1) }
        var shownEpisodeArmed by remember { mutableStateOf(false) }
        if (episodeSwipeActive && episodeSwipeDirection != 0) {
            shownEpisodeDir = episodeSwipeDirection
            shownEpisodeArmed = episodeSwipeArmed
        }
        AnimatedVisibility(
            visible = episodeSwipeActive && episodeSwipeDirection != 0,
            enter = fadeIn(effectsSpec),
            exit = fadeOut(effectsSpec),
            modifier = Modifier.align(Alignment.Center),
        ) {
            val isNext = shownEpisodeDir > 0
            val available = if (isNext) scope.canNext else scope.canPrevious
            val tint = if (shownEpisodeArmed) MaterialTheme.colorScheme.primary else FixedColors.OnMedia
            val labelRes = when {
                isNext && !available -> Res.string.player_gesture_episode_no_next
                isNext && shownEpisodeArmed -> Res.string.player_gesture_episode_release_next
                isNext -> Res.string.player_gesture_episode_swipe_up
                !available -> Res.string.player_gesture_episode_no_previous
                shownEpisodeArmed -> Res.string.player_gesture_episode_release_previous
                else -> Res.string.player_gesture_episode_swipe_down
            }
            Overlay {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.Tight),
                ) {
                    Icon(
                        imageVector = if (isNext) Icons.Filled.SkipNext else Icons.Filled.SkipPrevious,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = stringResource(labelRes),
                        style = MaterialTheme.typography.labelLarge,
                        color = tint,
                        maxLines = 1,
                    )
                }
            }
        }

        val levelHud: PlayerHud.Level? = when ((currentGesture as? PlayerGesture.Adjust)?.kind) {
            VerticalAdjust.Brightness -> {
                val percent = (adjustValue * 100).roundToInt()
                PlayerHud.Level(
                    icon = if (adjustValue >= 0.5f) Icons.Filled.BrightnessHigh else Icons.Filled.BrightnessLow,
                    label = stringResource(Res.string.player_brightness, percent),
                    value = adjustValue,
                )
            }

            VerticalAdjust.Volume -> {
                val percent = (adjustValue * 100).roundToInt()
                PlayerHud.Level(
                    icon = when {
                        adjustValue <= 0f -> Icons.AutoMirrored.Filled.VolumeOff
                        adjustValue < 0.5f -> Icons.AutoMirrored.Filled.VolumeDown
                        else -> Icons.AutoMirrored.Filled.VolumeUp
                    },
                    label = stringResource(Res.string.player_volume, percent),
                    value = adjustValue,
                    maxValue = volume?.maxValue ?: 1f,
                )
            }

            null -> null
        }
        var shownLevelHud by remember { mutableStateOf<PlayerHud.Level?>(null) }
        var shownLevelDockEnd by remember { mutableStateOf(true) }
        if (levelHud != null) {
            shownLevelHud = levelHud
            // 触屏纵划时停靠在对侧边缘(左半屏调亮度贴右,右半屏调音量贴左),避开手指与手掌;
            // 滚轮与方向键触发时无手指遮挡,固定停靠在右侧边缘。
            shownLevelDockEnd = if (dragging) dragStartX < 0.5f else true
        }
        val levelInsetSide = if (shownLevelDockEnd) WindowInsetsSides.End else WindowInsetsSides.Start
        AnimatedVisibility(
            visible = levelHud != null,
            enter = slideInHorizontally(spatialOffsetSpec) { if (shownLevelDockEnd) it / 2 else -it / 2 } + fadeIn(effectsSpec),
            exit = slideOutHorizontally(spatialOffsetSpec) { if (shownLevelDockEnd) it / 2 else -it / 2 } + fadeOut(effectsSpec),
            modifier = Modifier
                .align(if (shownLevelDockEnd) Alignment.CenterEnd else Alignment.CenterStart)
                .then(
                    if (isFullscreen) {
                        Modifier.windowInsetsPadding(WindowInsets.barsAndCutout.only(levelInsetSide))
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = Spacing.Comfortable),
        ) {
            shownLevelHud?.let { PlayerLevelEdgeBar(hud = it, large = largePlayer && !pip) }
        }

        // 双击与方向键快进/快退胶囊：与音量/亮度边栏同样按方向贴靠左右两侧边缘，进出滑移节奏一致。
        var shownNudge by remember { mutableStateOf(0L) }
        seekNudgeMillis?.let { shownNudge = it }
        val nudgeForward = shownNudge >= 0
        val nudgeInsetSide = if (nudgeForward) WindowInsetsSides.End else WindowInsetsSides.Start
        AnimatedVisibility(
            visible = seekNudgeMillis != null,
            enter = slideInHorizontally(spatialOffsetSpec) { if (nudgeForward) it / 2 else -it / 2 } + fadeIn(effectsSpec),
            exit = slideOutHorizontally(spatialOffsetSpec) { if (nudgeForward) it / 2 else -it / 2 } + fadeOut(effectsSpec),
            modifier = Modifier
                .align(if (nudgeForward) Alignment.CenterEnd else Alignment.CenterStart)
                .then(
                    if (isFullscreen) {
                        Modifier.windowInsetsPadding(WindowInsets.barsAndCutout.only(nudgeInsetSide))
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = Spacing.Comfortable),
        ) {
            DoubleTapSeekHint(shownNudge)
        }

        // 全屏顶栏。全屏下没有别的东西说明"在看什么"和"怎么退出":系统栏是隐藏的,
        // 返回手势在锁屏态下也被吃掉了。竖屏不显示,那里标题就在播放器下面第一行。
        //
        // **进出方向由它贴着哪条边决定**,规范原文:"The direction a component enters is informed
        // by their location on screen, expanding away from the device edge. A menu at the top of
        // the screen expands downwards";Android 那一档还要求
        // "components expand and collapse along the x or y axis as they slide on and off screen"。
        // 所以顶栏从上边缘进出,而不是原地淡入。
        //
        // **滑半个栏高加淡入,不是展开。** 展开(expandVertically)是把整块裁着长出来,渐变底和
        // 按钮一起被切着露出,读起来像一块幕布在拉;整栏滑进来又动得太多,一轻触就是半屏在动。
        // 滑一半、透明度补上另一半,方向还在,幅度小了。
        // 小窗里页面的全屏状态可能还是 true(全屏里进的小窗),顶栏、锁、内嵌右上角都另看 pip。
        val activeLayout = layoutPrefs.layoutFor(isLargeOrFullscreen = largePlayer && !pip)
        val centerControlsActive = layoutPrefs.isCenterControlsActive(pointerSource.isTouchLike)
        val transportInCenter = centerControlsActive && activeLayout.center.showCenterPlay
        val transportInAnyBar = !transportInCenter &&
            (activeLayout.hasInBottomBar(PlayerControlId.PlayPause) || activeLayout.hasInTopBar(PlayerControlId.PlayPause))

        AnimatedVisibility(
            visible = isFullscreen && !pip && controlsVisible && !locked,
            enter = slideInVertically(spatialOffsetSpec) { -it / 2 } + fadeIn(effectsSpec),
            exit = slideOutVertically(spatialOffsetSpec) { -it / 2 } + fadeOut(effectsSpec),
            modifier = Modifier.align(Alignment.TopCenter).hoverable(controlsHover),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(listOf(ControlScrimBottom, Color.Transparent)),
                    )
                    .windowInsetsPadding(WindowInsets.barsAndCutout)
                    .padding(end = Spacing.Tight, bottom = Spacing.Comfortable),
            ) {
                val titleIndex = activeLayout.topBar.indexOfFirst {
                    it is PlayerPanelItem.Control && it.id == PlayerControlId.Title
                }
                // Title 与紧邻其后的 Spacer 合并为单一 weight(1f)：若两者同时带 weight（哪怕 Title 用 fill=false），
                // Row 会按权重平分剩余空间，Title 未用完的那一半不会分给 Spacer，导致右侧按钮停在 75% 处而非贴右沿。
                val absorbedSpacerIndex = if (
                    titleIndex >= 0 && activeLayout.topBar.getOrNull(titleIndex + 1) == PlayerPanelItem.Spacer
                ) {
                    titleIndex + 1
                } else {
                    -1
                }
                val hasRemainingTopSpacer = activeLayout.topBar.withIndex().any { (idx, item) ->
                    item == PlayerPanelItem.Spacer && idx != absorbedSpacerIndex
                }
                var renderedLegacyActions = false
                for ((index, item) in activeLayout.topBar.withIndex()) {
                    when (item) {
                        PlayerPanelItem.Spacer -> if (index != absorbedSpacerIndex) {
                            Spacer(Modifier.weight(1f))
                        }
                        is PlayerPanelItem.Control -> {
                            val hiddenByTransport = if (item.id == PlayerControlId.PlayPause) {
                                transportInCenter
                            } else {
                                (transportInCenter || transportInAnyBar) && activeLayout.center.hasControl(item.id)
                            }
                            if (hiddenByTransport) continue
                            when (item.id) {
                                PlayerControlId.Back -> {
                                    val exitFullscreenLabel = stringResource(Res.string.player_exit_fullscreen)
                                    PlayerTooltip(exitFullscreenLabel, shortcut = "Esc", anchorAbove = false) {
                                        PlayerIconButton(
                                            onClick = { onFullscreenChange(false) },
                                            icon = Icons.AutoMirrored.Filled.ArrowBack,
                                            contentDescription = exitFullscreenLabel,
                                            showBackground = item.showBackground,
                                        )
                                    }
                                }
                                PlayerControlId.Title -> Text(
                                    text = title,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = FixedColors.OnMedia,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = if (hasRemainingTopSpacer) {
                                        Modifier.widthIn(max = 360.dp)
                                    } else {
                                        Modifier.weight(1f)
                                    },
                                )
                                PlayerControlId.SystemStatus -> PlayerStatusCluster(
                                    status = systemStatus,
                                    showBackground = item.showBackground,
                                    modifier = Modifier.padding(horizontal = Spacing.Tight),
                                )
                                PlayerControlId.PlayPause -> ControlBarTransportCluster(
                                    config = activeLayout.center,
                                    isPlaying = playWhenReady,
                                    canPrevious = scope.canPrevious,
                                    canNext = scope.canNext,
                                    allowSeek = gestures.seek,
                                    onTogglePlayPause = togglePlayPause,
                                    onPrevious = actions.seekToPrevious,
                                    onNext = actions.seekToNext,
                                    onSeekDeltaMillis = actions.seekByMillis,
                                    tooltipAnchorAbove = false,
                                )
                                PlayerControlId.Previous -> if (scope.canPrevious || scope.canNext) {
                                    val prevLabel = stringResource(Res.string.player_previous)
                                    PlayerTooltip(prevLabel, anchorAbove = false) {
                                        PlayerIconButton(
                                            onClick = actions.seekToPrevious,
                                            enabled = scope.canPrevious,
                                            icon = Icons.Filled.SkipPrevious,
                                            contentDescription = prevLabel,
                                            showBackground = item.showBackground,
                                        )
                                    }
                                }
                                PlayerControlId.Next -> if (scope.canPrevious || scope.canNext) {
                                    val nextLabel = stringResource(Res.string.player_next)
                                    PlayerTooltip(nextLabel, anchorAbove = false) {
                                        PlayerIconButton(
                                            onClick = actions.seekToNext,
                                            enabled = scope.canNext,
                                            icon = Icons.Filled.SkipNext,
                                            contentDescription = nextLabel,
                                            showBackground = item.showBackground,
                                        )
                                    }
                                }
                                PlayerControlId.SeekBackward -> if (gestures.seek) {
                                    val sec = layoutPrefs.seekButtonSeconds
                                    val label = stringResource(Res.string.player_seek_backward_seconds, sec)
                                    PlayerTooltip(label, anchorAbove = false) {
                                        PlayerIconButton(
                                            onClick = { actions.seekByMillis(-sec * 1_000L) },
                                            icon = Icons.Filled.FastRewind,
                                            contentDescription = label,
                                            showBackground = item.showBackground,
                                        )
                                    }
                                }
                                PlayerControlId.SeekForward -> if (gestures.seek) {
                                    val sec = layoutPrefs.seekButtonSeconds
                                    val label = stringResource(Res.string.player_seek_forward_seconds, sec)
                                    PlayerTooltip(label, anchorAbove = false) {
                                        PlayerIconButton(
                                            onClick = { actions.seekByMillis(sec * 1_000L) },
                                            icon = Icons.Filled.FastForward,
                                            contentDescription = label,
                                            showBackground = item.showBackground,
                                        )
                                    }
                                }
                                PlayerControlId.Lock -> {
                                    val lockDescription = stringResource(if (locked) Res.string.player_unlock else Res.string.player_lock)
                                    PlayerTooltip(lockDescription, anchorAbove = false) {
                                        PlayerIconButton(
                                            onClick = {
                                                haptics.performHapticFeedback(
                                                    if (locked) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn,
                                                )
                                                onLockedChange(!locked)
                                            },
                                            icon = if (locked) Icons.Filled.Lock else Icons.Filled.LockOpen,
                                            contentDescription = lockDescription,
                                            selected = locked,
                                            showBackground = item.showBackground,
                                        )
                                    }
                                }
                                PlayerControlId.Settings -> {
                                    if (!renderedLegacyActions) {
                                        topBarActions()
                                        renderedLegacyActions = true
                                    }
                                    topBarControlRenderer?.invoke(this, item)
                                }
                                else -> topBarControlRenderer?.invoke(this, item)
                            }
                        }
                    }
                }
                if (!renderedLegacyActions) {
                    topBarActions()
                }
            }
        }

        // 内嵌时的右上角。和全屏顶栏同一套进出,只是没有那条渐变底:内嵌态的渐变是上面那条
        // [topScrim],画在弹幕之下,同样跟控件走。
        AnimatedVisibility(
            visible = !isFullscreen && !pip && controlsVisible && !locked,
            enter = slideInVertically(spatialOffsetSpec) { -it / 2 } + fadeIn(effectsSpec),
            exit = slideOutVertically(spatialOffsetSpec) { -it / 2 } + fadeOut(effectsSpec),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .windowInsetsPadding(WindowInsets.barsAndCutout)
                .padding(Spacing.Tight)
                .hoverable(controlsHover),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) { embeddedTopActions() }
        }

        // 桌面小窗的右上角:透明度调节、穿透锁定、置顶、回到窗口、关闭。
        // 开启穿透后鼠标点击与滚轮全部穿透给底层应用;按住 Alt 临时恢复交互或点击任务栏自动解锁。
        if (pipWindow != null) {
            LaunchedEffect(controlsVisible, effectiveLocked) {
                if (!controlsVisible || effectiveLocked) pipOpacityOpen = false
            }
            AnimatedVisibility(
                visible = controlsVisible && !effectiveLocked,
                enter = slideInVertically(spatialOffsetSpec) { -it / 2 } + fadeIn(effectsSpec),
                exit = slideOutVertically(spatialOffsetSpec) { -it / 2 } + fadeOut(effectsSpec),
                modifier = Modifier.align(Alignment.TopEnd).padding(Spacing.Tight).hoverable(controlsHover),
            ) {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(Spacing.Hair),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.Hair),
                    ) {
                        val opacityPercent = (pipWindow.opacity * 100f).toInt()
                        val opacityLabel = "透明度 $opacityPercent%"
                        PlayerTooltip(opacityLabel, anchorAbove = false) {
                            PlayerIconButton(
                                onClick = {
                                    pipOpacityOpen = !pipOpacityOpen
                                    keepAwake()
                                },
                                icon = Icons.Filled.Opacity,
                                contentDescription = opacityLabel,
                                selected = pipOpacityOpen || pipWindow.opacity < 0.99f,
                                compact = true,
                            )
                        }
                        val lockLabel = "穿透锁定（点击任务栏或按住 Alt 解锁）"
                        PlayerTooltip(lockLabel, anchorAbove = false) {
                            PlayerIconButton(
                                onClick = {
                                    pipOpacityOpen = false
                                    controlsVisible = false
                                    pipWindow.setClickThrough(true)
                                    pipLockNoticeNonce++
                                },
                                icon = Icons.Filled.LockOpen,
                                contentDescription = lockLabel,
                                compact = true,
                            )
                        }
                        val pinLabel = stringResource(Res.string.player_pip_pin)
                        PlayerTooltip(pinLabel, anchorAbove = false) {
                            PlayerIconButton(
                                onClick = { pipWindow.setPinned(!pipWindow.pinned) },
                                icon = Icons.Filled.PushPin,
                                contentDescription = pinLabel,
                                selected = pipWindow.pinned,
                                compact = true,
                            )
                        }
                        val exitLabel = stringResource(Res.string.player_pip_exit)
                        PlayerTooltip(exitLabel, anchorAbove = false) {
                            PlayerIconButton(
                                onClick = pipWindow::exit,
                                icon = Icons.Filled.OpenInFull,
                                contentDescription = exitLabel,
                                compact = true,
                            )
                        }
                        val closeLabel = stringResource(Res.string.player_pip_close)
                        PlayerTooltip(closeLabel, anchorAbove = false) {
                            PlayerIconButton(
                                onClick = {
                                    player.pause()
                                    pipWindow.exit()
                                },
                                icon = Icons.Filled.Close,
                                contentDescription = closeLabel,
                                compact = true,
                            )
                        }
                    }
                    AnimatedVisibility(
                        visible = pipOpacityOpen,
                        enter = fadeIn(effectsSpec),
                        exit = fadeOut(effectsSpec),
                    ) {
                        Overlay(modifier = Modifier.padding(top = 2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Spacing.Tight),
                                modifier = Modifier.padding(horizontal = Spacing.Cozy, vertical = 2.dp),
                            ) {
                                Text(
                                    text = "${(pipWindow.opacity * 100f).toInt()}%",
                                    style = MaterialTheme.typography.labelSmall.tabular,
                                    color = FixedColors.OnMedia,
                                )
                                Slider(
                                    value = pipWindow.opacity,
                                    onValueChange = {
                                        pipWindow.setOpacity(it)
                                        keepAwake()
                                    },
                                    valueRange = 0.25f..1f,
                                    colors = SliderDefaults.colors(
                                        thumbColor = FixedColors.OnMedia,
                                        activeTrackColor = FixedColors.OnMedia,
                                        inactiveTrackColor = FixedColors.OnMedia.copy(alpha = 0.3f),
                                    ),
                                    modifier = Modifier.width(120.dp).height(28.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 锁按钮:锁上后它是唯一还能点的东西。只在全屏显示。
        //
        // **放在右侧,不是 PiliPlus 那样的左侧。** 全屏时画面铺进短边(SHORT_EDGES),挖孔就在
        // 横屏的左边缘 —— 左侧那个位置整个压在挖孔底下,而它恰恰是锁上之后唯一还能点的控件。
        // 挖孔只占一条边,右侧永远是干净的;`barsAndCutout` 那句是为了两种旋转都成立,横屏
        // 反过来持时挖孔会换到右边。
        //
        // 锁按钮浮在画面中间,不贴任何一条边,所以它走的是 enter/exit 里"在主界面语境中
        // 出现的组件"那一支:缩放加淡入,没有方向可言。
        // 鼠标模式下隐藏防误触锁:锁按钮专为横屏握持手指防误触设立,鼠标不存在误触;但若此前触屏已锁上,
        // 仍保留显示以便鼠标也能解锁。
        AnimatedVisibility(
            visible = controlsVisible && (
                (isFullscreen && !pip &&
                    (locked || (pointerSource.isTouchLike && !activeLayout.hasControl(PlayerControlId.Lock))) &&
                    !(levelHud != null && shownLevelDockEnd)) ||
                    (pipWindow != null && pipClickThrough)
                ),
            enter = scaleIn(scaleSpec) + fadeIn(effectsSpec),
            exit = scaleOut(scaleSpec) + fadeOut(effectsSpec),
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .windowInsetsPadding(WindowInsets.barsAndCutout)
                .padding(end = Spacing.Cozy)
                .hoverable(controlsHover),
        ) {
            val isUnlockedNow = if (pipWindow != null) !pipClickThrough else !locked
            val lockDescription =
                stringResource(if (isUnlockedNow) Res.string.player_lock else Res.string.player_unlock)
            PlayerTooltip(lockDescription) {
                PlayerIconButton(
                    onClick = {
                        // 锁上之后整块画面都不响应,而这件事在画面上只表现为"控件没了"——
                        // 和自动隐藏长得一模一样。两种触感分开:合上和打开是相反的动作。
                        haptics.performHapticFeedback(
                            if (isUnlockedNow) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff,
                        )
                        if (pipWindow != null) {
                            pipWindow.setClickThrough(false)
                        } else {
                            onLockedChange(!locked)
                        }
                    },
                    icon = if (isUnlockedNow) Icons.Filled.LockOpen else Icons.Filled.Lock,
                    contentDescription = lockDescription,
                    // 锁着时用选中态的底色:这时它是画面上唯一的东西,得一眼认出"现在是锁着的"。
                    selected = !isUnlockedNow,
                    compact = pipWindow != null,
                )
            }
        }

        // 中央播放键。**控件在时它在;控件收起而仍在加载时,只留它一个,承载加载指示。**
        //
        // 播放键原先是控制条左端一个和倍速、清晰度同样大小的裸图标,整排六七个白色线框挤在
        // 右下角,分不出哪个是主的。它是这个播放器最常按的东西,放大、放到正中。
        //
        // 锁上时不出现:锁上之后唯一能点的是解锁按钮。
        //
        // **横划进退读数在屏时让开。** 两者都在正中,播放键画在读数之后,控件还没收起时开始横划,
        // 暂停那个方块就压在进退读数上。手势进行中没有人要去点播放键,松手后读数淡出、它再回来。
        // 触屏模式保留正中播放键；键鼠模式下播放键已移至底部控制条最左端，不再遮挡视频正中，
        // 仅在加载缓冲时于正中保留轻量化指示器。
        val showCenterCluster = transportInCenter && controlsVisible && !locked && !pip
        val showCenterPlayInPip = transportInCenter && controlsVisible && !locked && pipWindow != null
        val centerConfig = if (transportInCenter) activeLayout.center else EmptyCenterCluster

        AnimatedVisibility(
            // Android 小窗里不画:那里的播放键是系统给的。桌面小窗在触屏模式下照画，键鼠模式走底栏左端播放键。
            visible = (!pip || pipWindow != null) && currentGesture !is PlayerGesture.Seek &&
                !episodeSwipeActive &&
                speedController?.active != true &&
                (showCenterCluster || showCenterPlayInPip || loadingVisible || (transportInCenter && flashVisible)),
            enter = scaleIn(scaleSpec, initialScale = CenterButtonEnterScale) + fadeIn(effectsSpec),
            exit = scaleOut(scaleSpec, targetScale = CenterButtonEnterScale) + fadeOut(effectsSpec),
            modifier = Modifier.align(Alignment.Center).hoverable(controlsHover),
        ) {
            CenterControlCluster(
                config = centerConfig,
                isPlaying = playWhenReady,
                loading = loadingVisible,
                large = largePlayer && !pip,
                compact = pipWindow != null,
                showSideButtons = showCenterCluster,
                canPrevious = scope.canPrevious,
                canNext = scope.canNext,
                allowSeek = gestures.seek,
                onTogglePlayPause = togglePlayPause,
                onPrevious = actions.seekToPrevious,
                onNext = actions.seekToNext,
                onSeekDeltaMillis = actions.seekByMillis,
            )
        }

        // 控制条贴着下边缘,所以从下边缘进出,幅度同顶栏:滑半个栏高加淡入。
        AnimatedVisibility(
            visible = controlsVisible && !locked,
            enter = slideInVertically(spatialOffsetSpec) { it / 2 } + fadeIn(effectsSpec),
            exit = slideOutVertically(spatialOffsetSpec) { it / 2 } + fadeOut(effectsSpec),
            modifier = Modifier.align(Alignment.BottomCenter).hoverable(controlsHover),
        ) {
            Box(Modifier.onSizeChanged { controlBarHeight = with(density) { it.height.toDp() } }) {
                scope.controlBar()
            }
        }

        if ((showSpeedOverlay || !gestures.fastForwardDial) && speedController != null && !pip) {
            SpeedSelectionOverlay(
                controller = speedController,
                isFullscreen = isFullscreen,
                showDial = gestures.fastForwardDial,
                modifier = Modifier.matchParentSize(),
            )
        }

        scope.panel()

        // 桌面小窗开启穿透锁定时的 2.6s 轻量 HUD 提示，告知用户如何解锁。
        if (pipWindow != null) {
            AnimatedVisibility(
                visible = pipLockNoticeVisible,
                enter = fadeIn(effectsSpec),
                exit = fadeOut(effectsSpec),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = Spacing.Cozy, vertical = Spacing.Cozy),
            ) {
                Overlay {
                    Text(
                        text = "已开启穿透锁定，点击任务栏或按住 Alt 解锁",
                        style = MaterialTheme.typography.labelMedium,
                        color = FixedColors.OnMedia,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = Spacing.Cozy, vertical = Spacing.Tight),
                    )
                }
            }
        }

        // 桌面小窗没有系统边框,四边四角的拖动区盖在最上层,见 [PipResizeHandles]。
        if (pipWindow != null) PipResizeHandles(pipWindow)
    }
    }
}

/** 双击读数的累加:同方向加上去,换方向从这一下重新算。 */
private fun accumulateNudge(current: Long?, step: Long): Long =
    if (current != null && (current > 0) == (step > 0)) current + step else step

@Composable
internal fun Overlay(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shape = MaterialTheme.shapes.small
    Box(
        modifier = modifier
            .clip(shape)
            .background(FixedColors.ScrimOnMedia)
            .border(HudSpecularBorderWidth, HudSpecularBorderColor, shape)
            .padding(horizontal = Spacing.Cozy, vertical = Spacing.Tight),
    ) {
        content()
    }
}

private val StatusClusterHorizontalPadding = 10.dp
private val StatusClusterHeight = 32.dp
private val StatusNetworkIconSize = 13.dp
private val StatusIconLabelGap = 3.dp
private val BatteryGlyphWidth = 18.dp
private val BatteryGlyphChargingWidth = 25.dp
private val BatteryGlyphHeight = 11.dp
private val BatteryBodyWidth = 15.5.dp
private val BatteryStrokeWidth = 1.15.dp
private val BatteryBodyCorner = 2.4.dp
private val BatteryFillInset = 2.1.dp
private val BatteryFillCorner = 1.dp
private val BatteryCapGap = 0.8.dp
private val BatteryCapWidth = 1.4.dp
private val BatteryCapHeight = 4.2.dp
private val BatteryCapCorner = 0.8.dp
private val BatteryBoltStart = 18.2.dp
private val BatteryBoltWidth = 6.5.dp
private const val LowBatteryThreshold = 15
private const val StatusSecondaryAlpha = 0.88f
private val ChargingAccentColor = Color(0xFF8CE99A)

/**
 * 全屏顶栏操作按钮左侧的系统状态胶囊:当前时间(`HH:mm`)、网络类别、电量与充电闪电。
 *
 * 系统状态栏在全屏下已隐藏,此胶囊随播放器控件一同显隐;各项之间仅用 `8.dp` 间距分隔,不出现中点符号。
 */
@Composable
internal fun PlayerStatusCluster(
    status: PlayerSystemStatus,
    modifier: Modifier = Modifier,
    showBackground: Boolean = true,
) {
    val hasNetwork = status.network != NetworkKind.Unknown
    val battery = status.battery
    val hasTime = status.timeText.isNotEmpty()
    if (!hasNetwork && battery == null && !hasTime) return

    val timeStyle = if (showBackground) {
        MaterialTheme.typography.labelMedium.tabular
    } else {
        MaterialTheme.typography.labelMedium.tabular.copy(shadow = MediaBorderlessTextShadow)
    }
    val detailStyle = if (showBackground) {
        MaterialTheme.typography.labelSmall.tabular
    } else {
        MaterialTheme.typography.labelSmall.tabular.copy(shadow = MediaBorderlessTextShadow)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.Tight),
        modifier = modifier
            .height(StatusClusterHeight)
            .then(
                if (showBackground) {
                    Modifier
                        .clip(CircleShape)
                        .background(mediaControlContainer())
                        .border(HudSpecularBorderWidth, HudSpecularBorderColor, CircleShape)
                        .padding(horizontal = StatusClusterHorizontalPadding)
                } else {
                    Modifier.padding(horizontal = Spacing.Hair)
                },
            ),
    ) {
        if (hasTime) {
            Text(
                text = status.timeText,
                style = timeStyle,
                color = FixedColors.OnMedia,
                maxLines = 1,
                softWrap = false,
            )
        }

        if (hasNetwork) {
            val isOffline = status.network == NetworkKind.Offline
            val netColor = if (isOffline) {
                MaterialTheme.colorScheme.error
            } else {
                FixedColors.OnMedia.copy(alpha = StatusSecondaryAlpha)
            }
            val netIcon = when (status.network) {
                NetworkKind.Wifi -> Icons.Outlined.Wifi
                NetworkKind.Cellular5G,
                NetworkKind.CellularLte,
                NetworkKind.CellularOther -> Icons.Outlined.SignalCellularAlt
                NetworkKind.Ethernet -> Icons.Outlined.Lan
                NetworkKind.Offline -> Icons.Outlined.WifiOff
                NetworkKind.Unknown -> Icons.Outlined.Wifi
            }
            val netLabel = when (status.network) {
                NetworkKind.Wifi -> stringResource(Res.string.player_net_wifi)
                NetworkKind.Cellular5G -> stringResource(Res.string.player_net_5g)
                NetworkKind.CellularLte -> stringResource(Res.string.player_net_lte)
                NetworkKind.CellularOther -> stringResource(Res.string.player_net_cellular)
                NetworkKind.Ethernet -> stringResource(Res.string.player_net_ethernet)
                NetworkKind.Offline -> stringResource(Res.string.player_net_offline)
                NetworkKind.Unknown -> ""
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(StatusIconLabelGap),
            ) {
                Icon(
                    imageVector = netIcon,
                    contentDescription = null,
                    tint = netColor,
                    modifier = Modifier.size(StatusNetworkIconSize),
                )
                Text(
                    text = netLabel,
                    style = detailStyle,
                    color = netColor,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }

        if (battery != null) {
            val isLow = !battery.isCharging && battery.percent <= LowBatteryThreshold
            val textAndOutlineTint = if (isLow) {
                MaterialTheme.colorScheme.error
            } else {
                FixedColors.OnMedia.copy(alpha = StatusSecondaryAlpha)
            }
            val fillTint = when {
                battery.isCharging -> ChargingAccentColor
                isLow -> MaterialTheme.colorScheme.error
                else -> FixedColors.OnMedia.copy(alpha = StatusSecondaryAlpha)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.Hair),
            ) {
                BatteryGlyph(
                    percent = battery.percent,
                    isCharging = battery.isCharging,
                    outlineColor = textAndOutlineTint,
                    fillColor = fillTint,
                )
                Text(
                    text = "${battery.percent}%",
                    style = detailStyle,
                    color = textAndOutlineTint,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun BatteryGlyph(
    percent: Int,
    isCharging: Boolean,
    outlineColor: Color,
    fillColor: Color,
) {
    val boltPath = remember { Path() }
    Canvas(
        modifier = Modifier.size(
            width = if (isCharging) BatteryGlyphChargingWidth else BatteryGlyphWidth,
            height = BatteryGlyphHeight,
        ),
    ) {
        val strokePx = BatteryStrokeWidth.toPx()
        val bodyW = BatteryBodyWidth.toPx()
        val bodyH = size.height
        val cornerPx = BatteryBodyCorner.toPx()

        drawRoundRect(
            color = outlineColor,
            topLeft = Offset(strokePx / 2f, strokePx / 2f),
            size = Size(bodyW - strokePx, bodyH - strokePx),
            cornerRadius = CornerRadius(cornerPx, cornerPx),
            style = Stroke(width = strokePx),
        )

        val capW = BatteryCapWidth.toPx()
        val capH = BatteryCapHeight.toPx()
        val capCorner = BatteryCapCorner.toPx()
        drawRoundRect(
            color = outlineColor.copy(alpha = 0.75f),
            topLeft = Offset(bodyW + BatteryCapGap.toPx(), (bodyH - capH) / 2f),
            size = Size(capW, capH),
            cornerRadius = CornerRadius(capCorner, capCorner),
        )

        val inset = BatteryFillInset.toPx()
        val maxFillW = (bodyW - inset * 2f).coerceAtLeast(0f)
        val fillH = (bodyH - inset * 2f).coerceAtLeast(0f)
        val clamped = percent.coerceIn(0, 100)
        if (clamped > 0 && maxFillW > 0f && fillH > 0f) {
            val minVisiblePx = 1.5.dp.toPx().coerceAtMost(maxFillW)
            val fillW = (maxFillW * (clamped / 100f)).coerceAtLeast(minVisiblePx)
            val fillCorner = BatteryFillCorner.toPx()
            drawRoundRect(
                color = fillColor,
                topLeft = Offset(inset, inset),
                size = Size(fillW, fillH),
                cornerRadius = CornerRadius(fillCorner, fillCorner),
            )
        }

        if (isCharging) {
            val x0 = BatteryBoltStart.toPx()
            val w = BatteryBoltWidth.toPx()
            val h = bodyH
            boltPath.reset()
            boltPath.moveTo(x0 + 0.58f * w, 0.04f * h)
            boltPath.lineTo(x0 + 0.14f * w, 0.56f * h)
            boltPath.lineTo(x0 + 0.46f * w, 0.56f * h)
            boltPath.lineTo(x0 + 0.36f * w, 0.96f * h)
            boltPath.lineTo(x0 + 0.86f * w, 0.42f * h)
            boltPath.lineTo(x0 + 0.54f * w, 0.42f * h)
            boltPath.close()
            drawPath(path = boltPath, color = ChargingAccentColor)
        }
    }
}

/** 提交一次 seek 并锁定本地进度读数,防止异步 seek 落定前被轮询回写旧位置。 */
private fun commitSeek(player: PlayerHandle, progress: PlayerProgressState, targetMillis: Long) {
    val duration = player.duration.coerceAtLeast(progress.durationMillis).coerceAtLeast(0L)
    val clamped = if (duration > 0L) targetMillis.coerceIn(0L, duration) else targetMillis.coerceAtLeast(0L)
    progress.markPendingSeek(clamped)
    player.seekTo(clamped)
}

/** 双击 / 方向键 ±N 秒。基于未落定的 pending 目标累加,连续快按不丢步;夹在 [0, duration] 内。 */
private fun nudgeSeek(player: PlayerHandle, progress: PlayerProgressState, deltaMillis: Long) {
    val base = progress.activePendingTarget() ?: player.currentPosition
    commitSeek(player, progress, base + deltaMillis)
}

private const val PENDING_SEEK_LOCK_MILLIS = 1_200L
private const val PENDING_SEEK_SETTLE_TOLERANCE_MILLIS = 750L

private const val CONTROLS_HIDE_DELAY_MILLIS = 3_000L

/** 加载指示撤掉之前再留多久,见 loadingVisible。比两段等待之间的空档长,又短到看不出拖沓。 */
private const val LOADING_EXIT_GRACE_MILLIS = 300L

/** 双击切播放后中央播放键亮多久。够看清它变了形,又不久到像是控件被唤出来了。 */
private const val PLAY_TOGGLE_FLASH_MILLIS = 700L

/** 起播那一段的宽限:取流落地到 prepare 进 BUFFERING 之间的空档比播放途中长。 */
private const val STARTUP_EXIT_GRACE_MILLIS = 800L

/** 播放器里的动效,见 [PlayerTheme]。 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val PlayerMotion = MotionScheme.standard()

/** 中央播放键进出时从多大缩放起。0.6 而不是 0:从无到有的缩放太猛,读起来像弹出一个对话框。 */
private const val CenterButtonEnterScale = 0.6f
private const val DOUBLE_TAP_SEEK_MILLIS = 10_000L
private const val LONG_SEEK_MILLIS = 60_000L

private fun Key.digitIndex(): Int? = when (this) {
    Key.Zero, Key.NumPad0 -> 0
    Key.One, Key.NumPad1 -> 1
    Key.Two, Key.NumPad2 -> 2
    Key.Three, Key.NumPad3 -> 3
    Key.Four, Key.NumPad4 -> 4
    Key.Five, Key.NumPad5 -> 5
    Key.Six, Key.NumPad6 -> 6
    Key.Seven, Key.NumPad7 -> 7
    Key.Eight, Key.NumPad8 -> 8
    Key.Nine, Key.NumPad9 -> 9
    else -> null
}

/** 滚轮一格、方向键一下的音量步长。 */
private const val VOLUME_STEP = 0.05f
private const val HINT_VISIBLE_MILLIS = 700L

/** 控件在屏上、或者正在拖:这个读数是用户此刻盯着的东西。见取值处的说明。 */
/**
 * 单独的横划 seek 浮层叶子：仅此函数在 60fps 拖拽时读取 [PlayerProgressState]，
 * 外层 [PlayerShell] 与画面/弹幕/控制条不会随拖拽位置重组。
 */
@Composable
private fun SeekHudLayer(
    gesture: PlayerGesture?,
    progress: PlayerProgressState,
    seekCancelArmed: Boolean?,
    effectsSpec: FiniteAnimationSpec<Float>,
    modifier: Modifier = Modifier,
) {
    val dragPos = progress.dragPositionMillis
    val seekHud: PlayerHud.Seek? =
        if (dragPos != null && gesture is PlayerGesture.Seek) {
            PlayerHud.Seek(
                targetMillis = dragPos,
                durationMillis = progress.durationMillis,
                deltaMillis = dragPos - gesture.startPositionMillis,
                cancelArmed = seekCancelArmed == true,
            )
        } else {
            null
        }
    var shownSeekHud by remember { mutableStateOf<PlayerHud.Seek?>(null) }
    if (seekHud != null) shownSeekHud = seekHud

    AnimatedVisibility(
        visible = seekHud != null,
        enter = fadeIn(effectsSpec),
        exit = fadeOut(effectsSpec),
        modifier = modifier,
    ) {
        shownSeekHud?.let { PlayerHudOverlay(it) }
    }
}

private const val POSITION_POLL_ACTIVE_MILLIS = 200L

/** 控件收起但正在显示字幕:150ms 刷新保证字幕与台词同步,同时不触发外层全树重组。 */
private const val POSITION_POLL_SUBTITLE_MILLIS = 150L

/** 控件收起(含息屏只出声):没人看,只要下次唤出时是对的就行。 */
private const val POSITION_POLL_IDLE_MILLIS = 500L

/** 控制条渐变的最暗端。壳的全屏顶栏与视频控制条共用同一个值,两处各写一份就会渐变对不上。 */
internal val ControlScrimBottom = Color(0xB3000000)

internal fun formatSpeed(speed: Float): String =
    "${speedNumber((speed * 100).roundToInt())}x"

/**
 * 手指在不在"松手取消"的角上。左上和右上各取宽高的 15%。
 *
 * 取顶部两角而不是某一侧:横划 seek 的位移是横向的,取消动作必须往**垂直方向**走才不会
 * 和进退本身混淆;而两角都给,是因为左手右手拖的方向不一样,只给一角等于只照顾一只手。
 */
private fun inSeekCancelZone(point: Offset, width: Float, height: Float): Boolean {
    val inTop = point.y <= height * SeekCancelZoneFraction
    val nearSide = point.x <= width * SeekCancelZoneFraction ||
        point.x >= width * (1f - SeekCancelZoneFraction)
    return inTop && nearSide
}

private const val SeekCancelZoneFraction = 0.15f
private const val EPISODE_SWIPE_THRESHOLD_FRACTION = 0.14f

private val EmptyCenterCluster = CenterClusterConfig(
    showCenterPlay = false,
    outerLeft = CenterSlotConfig(CenterSlotAction.None),
    innerLeft = CenterSlotConfig(CenterSlotAction.None),
    innerRight = CenterSlotConfig(CenterSlotAction.None),
    outerRight = CenterSlotConfig(CenterSlotAction.None),
)
