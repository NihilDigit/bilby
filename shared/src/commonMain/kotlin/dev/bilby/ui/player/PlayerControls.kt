package dev.bilby.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredWidthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.ripple
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import dev.bilby.data.CenterClusterConfig
import dev.bilby.data.CenterSlotAction
import dev.bilby.data.CenterSlotConfig
import dev.bilby.data.CenterSlotPosition
import dev.bilby.data.PlayerLayoutPrefs
import dev.bilby.formatDurationMillis
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.bilby.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import dev.bilby.resources.*
import dev.bilby.ui.LocalPlaybackHost
import dev.bilby.ui.components.BilbyIcons
import dev.bilby.ui.components.BilbyTooltip
import dev.bilby.ui.components.LocalPointerSource
import dev.bilby.ui.barsAndCutout
import dev.bilby.ui.theme.Dimens
import dev.bilby.ui.theme.FixedColors
import dev.bilby.ui.theme.PlayerTheme
import dev.bilby.ui.theme.Spacing
import dev.bilby.ui.theme.rememberClockFont
import dev.bilby.ui.theme.tabular

/**
 * 控制条上的通用件。**视频与直播共用** —— 它们长在同一个 [PlayerShell] 的控制条 slot 里,
 * 各写一份的话两条控制条会慢慢长得不一样,而用户看到的是同一个播放器。
 */

@Composable
internal fun Modifier.playerControlBar(
    isFullscreen: Boolean,
    compact: Boolean = false,
): Modifier =
    fillMaxWidth()
        .background(
            Brush.verticalGradient(
                listOf(Color.Transparent, FixedColors.PlayerControlScrim, ControlScrimBottom),
            ),
        )
        .windowInsetsPadding(
            if (isFullscreen) WindowInsets.barsAndCutout.union(WindowInsets.ime) else WindowInsets.barsAndCutout,
        )
        .padding(
            start = if (isFullscreen) Spacing.Comfortable else Spacing.Tight,
            end = if (isFullscreen) Spacing.Comfortable else Spacing.Tight,
            top = if (compact) Spacing.Tight else Spacing.Comfortable,
            bottom = if (compact) Spacing.Hair else Spacing.Tight,
        )

@Composable
internal fun FullscreenButton(
    isFullscreen: Boolean,
    onClick: () -> Unit,
    showBackground: Boolean = true,
) {
    val description = stringResource(
        if (isFullscreen) Res.string.player_exit_fullscreen else Res.string.player_fullscreen,
    )
    PlayerTooltip(description, shortcut = "F") {
        PlayerIconButton(
            onClick = onClick,
            icon = if (isFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
            contentDescription = description,
            showBackground = showBackground,
        )
    }
}

/**
 * 弹幕开关。开着时图标染主色,这是"当前状态"而不是"点了会怎样"。
 *
 * 字形与标签行那个开关共用([BilbyIcons.Danmaku]):同一个开关在两处出现,长得不一样就成了
 * 两个东西。不借用气泡或字幕框的理由见 [BilbyIcons]。
 */
@Composable
internal fun DanmakuButton(
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    isFullscreen: Boolean,
    showBackground: Boolean = true,
) {
    val description = stringResource(if (enabled) Res.string.danmaku_hide else Res.string.danmaku_show)
    PlayerTooltip(description, shortcut = "D") {
        ControlButton(
            expanded = enabled,
            onClick = { onEnabledChange(!enabled) },
            label = null,
            showBackground = showBackground,
            icon = { tint ->
                Icon(
                    if (enabled) BilbyIcons.Danmaku else BilbyIcons.DanmakuOff,
                    description,
                    tint = tint,
                    modifier = Modifier.size(if (isFullscreen) 22.dp else 18.dp),
                )
            },
        )
    }
}

/**
 * 内嵌播放画面左上角的返回。**视频页和直播间共用一份**。
 *
 * 内嵌时 [PlayerShell] 只在全屏态给顶栏,而画面往往是这一页的第一屏内容,从动态或搜索点进来
 * 的人只剩系统返回可用。渐变是必需的而不是装饰:封面是 UP 主上传的任意图片,纯白封面上一个
 * 白箭头看不见 —— 同一条理由见风格指南 §1.2 的 `ScrimOnMedia`。
 *
 * 它**不跟控件一起自动隐藏**:自动隐藏的是"播放器现在在做什么"那一类控件,而离开这一页是
 * 页面级动作,藏起来就等于没有。
 *
 * @param scrim 自己画那条渐变。**画面里有弹幕时要传 false**,改由 [PlayerShell] 在弹幕
 *   下面画([MediaTopScrim])—— 这两个按钮是画在壳外面的,渐变跟着它们就压在弹幕之上,
 *   顶上那一两条弹幕会被这层黑纱洗掉一档对比度。没有壳的场合(直播下播后的封面页)
 *   保持 true,那时渐变只能自己带。
 */
@Composable
internal fun BoxScope.MediaBackButton(
    onBack: () -> Unit,
    onShare: (() -> Unit)? = null,
    scrim: Boolean = true,
) {
    if (scrim) MediaTopScrim()
    // 画面在横屏两栏下是全出血的,状态栏和刘海就压在这两个按钮上。竖排时页面那一层已经
    // 躲过并消费掉这份 inset,这里量到 0。
    val safeInsets = WindowInsets.barsAndCutout
    val box = this
    // **和控制条上的按钮同一种样子**:半透明容器(见 [mediaControlContainer])。它们画在
    // PlayerShell 外面,拿不到壳里那层深色主题,这里自己套一层 —— 不套的话容器取的是页面的
    // 浅色配色,画面上浮着两颗浅灰的圆。
    PlayerTheme {
        with(box) {
            val backLabel = stringResource(Res.string.action_back)
            BilbyTooltip(
                text = backLabel,
                shortcut = "Alt+←",
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .windowInsetsPadding(safeInsets)
                    .padding(Spacing.Tight),
            ) {
                PlayerIconButton(
                    onClick = onBack,
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = backLabel,
                )
            }
            // 分享和返回一样是页面级动作,所以对称地摆在另一端,而不是塞进四格动作栏
            // —— 那一行是「对这条视频表态」(赞/币/藏/稍后再看),分享不是表态,而且 M3 也说
            // 一处按钮不超过三个。
            if (onShare != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .windowInsetsPadding(safeInsets)
                        .padding(Spacing.Tight),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val shareLabel = stringResource(Res.string.action_share)
                    BilbyTooltip(text = shareLabel) {
                        PlayerIconButton(
                            onClick = onShare,
                            icon = Icons.Filled.Share,
                            contentDescription = shareLabel,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 画面顶部那条渐变,托着左上角的返回和右上角的分享。
 *
 * **单独拿出来是为了让它落在弹幕下面。** 按钮本身画在壳外面(页面那一层),渐变跟着它们的话
 * 整条黑纱就压在弹幕之上,顶上那一两条弹幕被洗淡一档;而这条渐变要垫的只是那两个图标。
 * 现在它由 [PlayerShell] 在 overlay 之前画,z 序成了 画面 → 渐变 → 弹幕 → 按钮:
 * 按钮照旧有底,弹幕落在渐变上反而比落在原画面上更清楚。
 */
@Composable
internal fun BoxScope.MediaTopScrim() {
    Box(
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .height(MediaScrimHeight)
            .background(Brush.verticalGradient(listOf(FixedColors.ScrimOnMedia, Color.Transparent))),
    )
}

/** 够盖住一个 48dp 触摸目标再加一段渐隐,不到画面高度的四分之一。 */
private val MediaScrimHeight = 72.dp

/**
 * 手势连续调整时的读数模型:
 *
 * - **横划进退**([Seek])留在画面正中([PlayerHudOverlay]),展示目标时刻、位移秒数与进度条。
 * - **音量与亮度**([Level])贴画面侧边([PlayerLevelEdgeBar]),用极窄竖条避开画面主体与手指。
 * - **双击进退**落在点下去的那一侧([DoubleTapSeekHint])。
 *
 * **摆位归调用方**,所以不是 `BoxScope` 扩展:它们套在 `AnimatedVisibility` 里进出
 * (见 [PlayerShell]),而那一层的 content scope 不是 `BoxScope`,`align` 得挂在外面那个
 * `AnimatedVisibility` 上。
 */
internal sealed interface PlayerHud {
    /** 横划进退。[cancelArmed] 为真时松手就取消,那时只说这一句。 */
    data class Seek(
        val targetMillis: Long,
        val durationMillis: Long,
        val deltaMillis: Long,
        val cancelArmed: Boolean,
    ) : PlayerHud

    /** 音量或亮度。亮度 [maxValue] 为 1，音量支持至 2（200%）。 */
    data class Level(
        val icon: ImageVector,
        val label: String,
        val value: Float,
        val maxValue: Float = 1f,
    ) : PlayerHud
}

/**
 * 横划进退时的中央胶囊指示器：与音量/亮度边栏、长按倍速胶囊统一走 `CircleShape` + `ScrimOnMedia` +
 * 高光微描边体系，底部进度轨也采用相同的 `4dp` 圆形胶囊轨与 `primary` 强调色。
 */
@Composable
internal fun PlayerHudOverlay(hud: PlayerHud.Seek, modifier: Modifier = Modifier) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.Tight),
        modifier = modifier
            .clip(CircleShape)
            .background(FixedColors.ScrimOnMedia)
            .border(HudSpecularBorderWidth, HudSpecularBorderColor, CircleShape)
            .padding(horizontal = Spacing.Comfortable, vertical = Spacing.Cozy),
    ) {
        if (hud.cancelArmed) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.Tight),
            ) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = null,
                    tint = FixedColors.OnMedia,
                    modifier = Modifier.size(HintIconSize),
                )
                Text(
                    stringResource(Res.string.player_seek_release_to_cancel),
                    style = MaterialTheme.typography.labelLarge,
                    color = FixedColors.OnMedia,
                )
            }
        } else {
            val readoutFont = rememberClockFont()
            val seconds = kotlin.math.abs(hud.deltaMillis) / 1000
            val progress = if (hud.durationMillis > 0) {
                (hud.targetMillis.toFloat() / hud.durationMillis).coerceIn(0f, 1f)
            } else {
                0f
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.Tight),
            ) {
                Icon(
                    imageVector = if (hud.deltaMillis >= 0) Icons.Filled.FastForward else Icons.Filled.FastRewind,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(LevelEdgeIconSize),
                )
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        formatDurationMillis(hud.targetMillis),
                        style = MaterialTheme.typography.titleLarge.copy(fontFamily = readoutFont).tabular,
                        color = FixedColors.OnMedia,
                    )
                    Text(
                        " / ${formatDurationMillis(hud.durationMillis)}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = readoutFont).tabular,
                        color = FixedColors.OnMedia.copy(alpha = SecondaryTextAlpha),
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                }
                if (seconds > 0) {
                    val sign = if (hud.deltaMillis > 0) "+" else "−"
                    Text(
                        "$sign${seconds}s",
                        style = MaterialTheme.typography.labelMedium.tabular,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier
                    .width(SeekBarHudWidth)
                    .height(LevelEdgeTrackWidth)
                    .clip(CircleShape)
                    .background(FixedColors.OnMedia.copy(alpha = LevelEdgeTrackBgAlpha)),
            ) {
                if (progress > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(progress)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }
        }
    }
}

/**
 * 音量与亮度的贴边极窄竖条指示器:取代早先压在画面正中的宽横条,不遮挡画面主体。
 * 触屏纵划时停靠在对侧边缘以避开手指与手掌,滚轮与键盘触发时停靠在右侧边缘。
 */
@Composable
internal fun PlayerLevelEdgeBar(
    hud: PlayerHud.Level,
    large: Boolean,
    modifier: Modifier = Modifier,
) {
    val maxVal = hud.maxValue.coerceAtLeast(1f)
    val clamped = hud.value.coerceIn(0f, maxVal)
    val fillFraction = (clamped / maxVal).coerceIn(0f, 1f)
    val trackHeight = if (large) LevelEdgeTrackHeightLarge else LevelEdgeTrackHeightCompact
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .width(LevelEdgePillWidth)
            .clip(CircleShape)
            .background(FixedColors.ScrimOnMedia)
            .border(HudSpecularBorderWidth, HudSpecularBorderColor, CircleShape)
            .padding(horizontal = 6.dp, vertical = 10.dp)
            .semantics(mergeDescendants = true) { contentDescription = hud.label },
    ) {
        Text(
            text = "${(clamped * 100).roundToInt()}",
            style = MaterialTheme.typography.labelSmall.tabular,
            color = FixedColors.OnMedia,
            maxLines = 1,
            softWrap = false,
        )
        Box(
            contentAlignment = Alignment.BottomCenter,
            modifier = Modifier
                .width(LevelEdgeTrackWidth)
                .height(trackHeight)
                .clip(CircleShape)
                .background(FixedColors.OnMedia.copy(alpha = LevelEdgeTrackBgAlpha)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(fillFraction)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
        Icon(
            imageVector = hud.icon,
            contentDescription = null,
            tint = FixedColors.OnMedia,
            modifier = Modifier.size(LevelEdgeIconSize),
        )
    }
}

/**
 * 双击与键盘方向键快进/快退胶囊提示：与音量/亮度条、长按倍速胶囊使用同一套深色玻璃胶囊语言，
 * 贴合触发那一侧边缘轻量浮出，不再铺满 30% 画面半圆。
 */
@Composable
internal fun DoubleTapSeekHint(deltaMillis: Long, modifier: Modifier = Modifier) {
    val forward = deltaMillis >= 0
    val seconds = kotlin.math.abs(deltaMillis) / 1000
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.Hair),
        modifier = modifier
            .clip(CircleShape)
            .background(FixedColors.ScrimOnMedia)
            .border(HudSpecularBorderWidth, HudSpecularBorderColor, CircleShape)
            .padding(horizontal = Spacing.Cozy, vertical = Spacing.Tight),
    ) {
        Icon(
            imageVector = if (forward) Icons.Filled.FastForward else Icons.Filled.FastRewind,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(LevelEdgeIconSize),
        )
        Text(
            text = stringResource(
                if (forward) Res.string.player_seek_forward else Res.string.player_seek_backward,
                seconds,
            ),
            style = MaterialTheme.typography.labelLarge.tabular,
            color = FixedColors.OnMedia,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** 比正文大一档,和 titleMedium 的行高对得上。 */
internal val HintIconSize = 22.dp

private val SeekBarHudWidth = 172.dp
private val LevelEdgePillWidth = 36.dp
private val LevelEdgeTrackWidth = 4.dp
private val LevelEdgeTrackHeightCompact = 72.dp
private val LevelEdgeTrackHeightLarge = 104.dp
private val LevelEdgeIconSize = 18.dp
private const val LevelEdgeTrackBgAlpha = 0.24f

private const val SecondaryTextAlpha = 0.7f

/**
 * 控制条上那几个纯图标按钮的 tooltip。**长按说出这个按钮叫什么**——倍速、清晰度、字幕、
 * 弹幕、全屏、锁,六个图标挨着排在画面右下角,而它们的字形没有一个是约定俗成到不必解释的
 * (M3 的 icon buttons 页对纯图标按钮给的办法就是挂 tooltip)。
 *
 * [text] 直接复用按钮自己的 `contentDescription`,不另写一条:读屏念的和长按看到的是同一句,
 * 分成两条迟早各自漂移。
 *
 * 包一层函数而不是在六处各写一遍 `TooltipBox`:那三行样板里有两行(位置提供者、state)在
 * 每一处都一模一样,而抄六遍的东西改一处就会漏五处。
 */
@Composable
internal fun PlayerTooltip(
    text: String,
    shortcut: String? = null,
    anchorAbove: Boolean = true,
    content: @Composable () -> Unit,
) {
    BilbyTooltip(
        text = text,
        shortcut = shortcut,
        anchorAbove = anchorAbove,
        content = content,
    )
}

/**
 * 浮在画面上的控件的容器色:深色主题(见 PlayerTheme)的最高一档 surface 容器,72% 不透明。
 *
 * **浮在视频上的按钮要有容器。** 裸图标的对比度全看底下那一帧:白衣服、雪地、亮色封面上
 * 白色线框就没了,以前只能靠一整条渐变压暗去兜。有了容器,对比度是按钮自己带的,渐变可以淡。
 * 留 28% 透出画面,是为了不在画面上开一个实心的洞。
 */
@Composable
internal fun mediaControlContainer(): Color =
    MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = MediaControlContainerAlpha)

private const val MediaControlContainerAlpha = 0.72f

/** 深色半透明浮层的高光细描边,保证在雪景/纯白视频帧上仍能勾出控件边界。 */
val HudSpecularBorderWidth = 1.dp
val HudSpecularBorderColor = Color.White.copy(alpha = 0.08f)

/**
 * 一颗浮在画面上的图标按钮(全屏、设置、弹幕开关这类),带半透明容器,理由见
 * [mediaControlContainer]。M3E 的按压形变由 `shapes` 给。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PlayerIconButton(
    onClick: () -> Unit,
    icon: ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    enabled: Boolean = true,
    /** 图标尺寸。听视频的上一条/下一条要大一档。 */
    iconSize: Dp = Dimens.IconInline,
    /** 是否显示半透明圆形底色容器；关闭时保留 48dp 触控热区与涟漪，减少画面遮挡。 */
    showBackground: Boolean = true,
    /** 桌面小窗等紧凑形态使用 30dp 容器与 16dp 图标，避免大按钮遮挡小画面。 */
    compact: Boolean = false,
) {
    if (compact) {
        val interactionSource = remember { MutableInteractionSource() }
        val pressed by interactionSource.collectIsPressedAsState()
        val hovered by interactionSource.collectIsHoveredAsState()
        val corner by animateDpAsState(
            targetValue = if (pressed && enabled) CompactIconButtonPressedCorner else CompactIconButtonSize / 2,
            animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
            label = "compact-icon-btn-corner",
        )
        val baseContainer = when {
            selected -> MaterialTheme.colorScheme.primaryContainer
            !enabled && showBackground -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
            showBackground -> mediaControlContainer()
            else -> Color.Transparent
        }
        val targetContainer = if (hovered && enabled && (!selected || !showBackground)) {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f).compositeOver(baseContainer)
        } else {
            baseContainer
        }
        val containerColor by animateColorAsState(
            targetValue = targetContainer,
            animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
            label = "compact-icon-btn-bg",
        )
        val contentColor = when {
            selected -> MaterialTheme.colorScheme.onPrimaryContainer
            !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            else -> MaterialTheme.colorScheme.onSurface
        }
        val shape = RoundedCornerShape(corner)
        val resolvedIconSize = if (iconSize == Dimens.IconInline) CompactIconButtonIconSize else iconSize
        Box(
            contentAlignment = Alignment.Center,
            modifier = modifier
                .size(CompactIconButtonSize)
                .clip(shape)
                .background(containerColor)
                .hoverable(interactionSource = interactionSource, enabled = enabled)
                .clickable(
                    enabled = enabled,
                    interactionSource = interactionSource,
                    indication = ripple(),
                    role = Role.Button,
                    onClick = onClick,
                )
                .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                .semantics { this.contentDescription = contentDescription },
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(resolvedIconSize),
            )
        }
        return
    }
    FilledTonalIconButton(
        onClick = onClick,
        enabled = enabled,
        shapes = IconButtonDefaults.shapes(),
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = when {
                selected -> MaterialTheme.colorScheme.primaryContainer
                showBackground -> mediaControlContainer()
                else -> Color.Transparent
            },
            disabledContainerColor = if (showBackground) {
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
            } else {
                Color.Transparent
            },
            contentColor = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        ),
        modifier = modifier
            .requiredWidthIn(min = 40.dp)
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier),
    ) {
        Icon(icon, contentDescription = contentDescription, modifier = Modifier.size(iconSize))
    }
}

private val CompactIconButtonSize = 30.dp
private val CompactIconButtonIconSize = 16.dp
private val CompactIconButtonPressedCorner = 8.dp

/**
 * 控制条上的一枚 chip:图标,可选地跟一段文字(当前倍速、当前清晰度)。容器是 M3E 的 XS 按钮
 * 那一档高(32dp),触控仍撑到 48dp。选中(菜单开着、开关打开)时换成 primaryContainer。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ControlButton(
    expanded: Boolean,
    onClick: () -> Unit,
    label: String?,
    modifier: Modifier = Modifier,
    showBackground: Boolean = true,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    icon: @Composable (Color) -> Unit,
) {
    val pressed by interactionSource.collectIsPressedAsState()
    val hovered by interactionSource.collectIsHoveredAsState()
    val corner by animateDpAsState(
        targetValue = if (pressed) 10.dp else ControlChipHeight / 2,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "control-btn-corner",
    )
    val baseContainer = when {
        expanded && showBackground -> MaterialTheme.colorScheme.primaryContainer
        showBackground -> mediaControlContainer()
        else -> Color.Transparent
    }
    val targetContainer = if (hovered && (!expanded || !showBackground)) {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f).compositeOver(baseContainer)
    } else {
        baseContainer
    }
    val container by animateColorAsState(
        targetValue = targetContainer,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "control-btn-bg",
    )
    val tint = when {
        expanded && showBackground -> MaterialTheme.colorScheme.onPrimaryContainer
        expanded -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurface
    }
    val chipShape = RoundedCornerShape(corner)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(chipShape)
            .hoverable(interactionSource)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .pointerHoverIcon(PointerIcon.Hand)
            // 宽度也吃触控下限:没有文字的那几个只有图标宽,挨着排时按下去经常是隔壁那个。
            .sizeIn(minWidth = Dimens.MinTouchTarget, minHeight = Dimens.MinTouchTarget),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.Hair),
            modifier = Modifier
                .height(ControlChipHeight)
                .clip(chipShape)
                .background(container)
                .then(
                    if (!expanded && showBackground) {
                        Modifier.border(HudSpecularBorderWidth, HudSpecularBorderColor, chipShape)
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = if (label != null) Spacing.Cozy else Spacing.Tight - Spacing.Hair / 2),
        ) {
            icon(tint)
            if (label != null) {
                Text(
                    label,
                    style = if (showBackground) {
                        MaterialTheme.typography.labelMedium.tabular
                    } else {
                        MaterialTheme.typography.labelMedium.tabular.copy(
                            shadow = MediaBorderlessTextShadow,
                        )
                    },
                    color = tint,
                    maxLines = 1,
                    // **不设宽度上限,也不截断**:这里的标签是画质档名("1080P60"、"1080P 高码率"),
                    // 截断之后两个档看起来一模一样,那正是这个标签唯一要回答的问题。
                )
            }
        }
    }
}

/** 无底色浮层文字的轻量阴影，确保亮色视频帧与渐变底上清晰可读。 */
internal val MediaBorderlessTextShadow = Shadow(
    color = Color.Black.copy(alpha = 0.6f),
    offset = Offset(0f, 1f),
    blurRadius = 3f,
)

/** 控制条 chip 的容器高度,M3E XS 按钮那一档。 */
internal val ControlChipHeight = 32.dp

private val VolumeSliderWidth = 76.dp
private val VolumeSliderWidthCompact = 56.dp
private val VolumeTrackStroke = 4.dp
private val VolumeTrackStrokeCompact = 3.dp
private val VolumeThumbRadius = 6.dp
private val VolumeThumbRadiusCompact = 5.dp
private const val VolumeWheelStep = 0.05f

/**
 * 桌面端软件音量控件:静音切换 + 悬停/拖拽展开的紧凑横向滑杆,且控件上可直接滚轮微调。
 *
 * 只要播放宿主具备应用内软件音量([dev.bilby.player.PlaybackHost.hasSoftwareVolume])就渲染
 * (含 Windows 触屏平板);Android 等无应用内软件音量的宿主由系统硬件音量键与右侧竖滑手势负责。
 *
 * @param surfaceTone 放在普通页面顶栏(如听视频界面)而非深色画面控制条上时传 true,容器取页面的 `surfaceContainerHigh`。
 * @param compact 桌面小窗等紧凑形态使用更小容器高度、图标与滑杆宽度。
 */
@Composable
internal fun PlayerVolumeControl(
    modifier: Modifier = Modifier,
    surfaceTone: Boolean = false,
    showBackground: Boolean = true,
    compact: Boolean = false,
) {
    val playback = LocalPlaybackHost.current
    if (!playback.hasSoftwareVolume) return

    val volume by playback.softwareVolume.collectAsStateWithLifecycle()
    val muted by playback.softwareMuted.collectAsStateWithLifecycle()
    val effective = if (muted) 0f else volume

    val hoverSource = remember { MutableInteractionSource() }
    val hovered by hoverSource.collectIsHoveredAsState()
    var dragging by remember { mutableStateOf(false) }
    val expanded = hovered || dragging
    val chipHeight = if (compact) CompactVolumeChipHeight else ControlChipHeight
    val minSlotWidth = when {
        compact -> CompactIconButtonSize
        surfaceTone -> ControlChipHeight
        else -> 40.dp
    }
    val minSlotHeight = when {
        compact -> CompactVolumeSlotHeight
        surfaceTone -> ControlChipHeight
        else -> Dimens.MinTouchTarget
    }
    val iconSize = if (compact) CompactIconButtonIconSize else 18.dp
    val targetSliderWidth = if (compact) VolumeSliderWidthCompact else VolumeSliderWidth
    val thumbRadiusDp = if (compact) VolumeThumbRadiusCompact else VolumeThumbRadius
    val trackStrokeDp = if (compact) VolumeTrackStrokeCompact else VolumeTrackStroke
    val sliderWidth by animateDpAsState(
        targetValue = if (expanded) targetSliderWidth else 0.dp,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "volume-slider-width",
    )

    val colors = MaterialTheme.colorScheme
    val showContainer = surfaceTone || showBackground || expanded
    val containerColor = when {
        surfaceTone -> colors.surfaceContainerHigh
        showContainer -> mediaControlContainer()
        else -> Color.Transparent
    }
    val contentColor = if (surfaceTone) colors.onSurfaceVariant else colors.onSurface
    val activeTrackColor = colors.primary
    val inactiveTrackColor = colors.onSurfaceVariant.copy(alpha = 0.32f)

    val description = stringResource(if (muted || volume <= 0f) Res.string.player_unmute else Res.string.player_mute)
    val icon = when {
        muted || volume <= 0f -> Icons.AutoMirrored.Filled.VolumeOff
        volume < 0.5f -> Icons.AutoMirrored.Filled.VolumeDown
        else -> Icons.AutoMirrored.Filled.VolumeUp
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .requiredWidthIn(min = minSlotWidth)
            .sizeIn(minHeight = minSlotHeight)
            .hoverable(hoverSource)
            .pointerInput(playback) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type != PointerEventType.Scroll) continue
                        val change = event.changes.firstOrNull() ?: continue
                        val dy = change.scrollDelta.y
                        if (dy != 0f) {
                            val base = if (playback.softwareMuted.value) 0f else playback.softwareVolume.value
                            val delta = if (dy < 0f) VolumeWheelStep else -VolumeWheelStep
                            playback.setSoftwareVolume((base + delta).coerceIn(0f, dev.bilby.player.MAX_VOLUME_SCALE))
                            change.consume()
                        }
                    }
                }
            },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .height(chipHeight)
                .clip(CircleShape)
                .background(containerColor)
                .then(
                    if (!surfaceTone && showContainer) {
                        Modifier.border(HudSpecularBorderWidth, HudSpecularBorderColor, CircleShape)
                    } else {
                        Modifier
                    },
                ),
        ) {
            PlayerTooltip(description, shortcut = "M") {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .widthIn(min = if (surfaceTone || expanded || compact) chipHeight else 40.dp)
                        .height(chipHeight)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) { playback.toggleSoftwareMute() }
                        .pointerHoverIcon(PointerIcon.Hand),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = description,
                        tint = contentColor,
                        modifier = Modifier.size(iconSize),
                    )
                }
            }
            if (sliderWidth > 1.dp) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .width(sliderWidth)
                        .height(chipHeight)
                        .padding(end = if (compact) Spacing.Tight else Spacing.Cozy, start = Spacing.Hair / 2)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .pointerInput(playback) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val span = size.width.toFloat().coerceAtLeast(1f)
                                dragging = true
                                try {
                                    playback.setSoftwareVolume(
                                        (down.position.x / span * dev.bilby.player.MAX_VOLUME_SCALE)
                                            .coerceIn(0f, dev.bilby.player.MAX_VOLUME_SCALE),
                                    )
                                    down.consume()
                                    drag(down.id) { change ->
                                        playback.setSoftwareVolume(
                                            (change.position.x / span * dev.bilby.player.MAX_VOLUME_SCALE)
                                                .coerceIn(0f, dev.bilby.player.MAX_VOLUME_SCALE),
                                        )
                                        change.consume()
                                    }
                                } finally {
                                    dragging = false
                                }
                            }
                        },
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val cy = size.height / 2f
                        val radius = thumbRadiusDp.toPx()
                        val startX = radius
                        val endX = (size.width - radius).coerceAtLeast(startX)
                        val fraction = (effective / dev.bilby.player.MAX_VOLUME_SCALE).coerceIn(0f, 1f)
                        val thumbX = startX + (endX - startX) * fraction
                        val stroke = trackStrokeDp.toPx()
                        drawLine(
                            color = inactiveTrackColor,
                            start = Offset(startX, cy),
                            end = Offset(endX, cy),
                            strokeWidth = stroke,
                            cap = StrokeCap.Round,
                        )
                        if (thumbX > startX) {
                            drawLine(
                                color = activeTrackColor,
                                start = Offset(startX, cy),
                                end = Offset(thumbX, cy),
                                strokeWidth = stroke,
                                cap = StrokeCap.Round,
                            )
                        }
                        drawCircle(
                            color = activeTrackColor,
                            radius = radius,
                            center = Offset(thumbX, cy),
                        )
                    }
                }
                if (!compact) {
                    Text(
                        text = "${(effective * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelSmall.tabular,
                        color = contentColor,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(end = Spacing.Cozy),
                    )
                }
            }
        }
    }
}

private val CompactVolumeChipHeight = 28.dp
private val CompactVolumeSlotHeight = 32.dp

/**
 * 画面正中的播放键,**三种形态由同一块容器连续变过去**:
 *
 * - 停着:正圆,primary 实底 —— 这时它是整个画面上唯一要按的东西。
 * - 放着:略宽的圆角方块,半透明容器 —— 退成一个"随时能停"的控件,不该和画面抢。
 * - 加载:变回正圆,primaryContainer 底,里面是 M3E 的 LoadingIndicator。加载指示原先是
 *   另一个叠在正中的圈,和这颗键摞在同一个位置上;并进来之后"在等"和"能按"是同一处。
 *
 * 形状走 spatial 弹簧,颜色走 effects 弹簧(无回弹):颜色回弹没有物理意义也看得出来。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CenterPlayButton(
    isPlaying: Boolean,
    loading: Boolean,
    large: Boolean,
    onClick: () -> Unit,
    compact: Boolean = false,
) {
    val height = when {
        compact -> CenterButtonHeightCompact
        large -> CenterButtonHeightLarge
        else -> CenterButtonHeight
    }
    val playingShape = isPlaying && !loading
    val width by animateDpAsState(
        targetValue = if (playingShape) height * PlayingWidthRatio else height,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "center-width",
    )
    val corner by animateDpAsState(
        targetValue = if (playingShape) height * PlayingCornerRatio else height / 2,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "center-corner",
    )
    val colors = MaterialTheme.colorScheme
    val containerTarget = when {
        loading -> colors.primaryContainer
        isPlaying -> mediaControlContainer()
        else -> colors.primary
    }
    val contentColor = when {
        loading -> colors.onPrimaryContainer
        isPlaying -> colors.onSurface
        else -> colors.onPrimary
    }
    val container by animateColorAsState(
        targetValue = containerTarget,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "center-container",
    )
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(corner),
        color = container,
        contentColor = contentColor,
        modifier = Modifier.size(width = width, height = height),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (loading) {
                LoadingIndicator(color = contentColor, modifier = Modifier.size(height * LoadingRatio))
            } else {
                Icon(
                    imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = stringResource(if (isPlaying) Res.string.player_pause else Res.string.player_play),
                    modifier = Modifier.size(height * IconRatio),
                )
            }
        }
    }
}

/**
 * 键鼠模式下控制条最左端的播放/暂停按钮：不遮挡视频正中，沿用 M3E 形变与强调色语言。
 * 暂停态为圆形主色强调按钮，播放态形变为略宽的圆角方块与 tonal 强调底色。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ControlBarPlayButton(
    isPlaying: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tooltipAnchorAbove: Boolean = true,
    compact: Boolean = false,
) {
    val height = if (compact) ControlBarPlayHeightCompact else ControlBarPlayHeight
    val slotHeight = if (compact) ControlBarPlaySlotHeightCompact else Dimens.MinTouchTarget
    val slotWidth = maxOf(slotHeight, height * ControlBarPlayingWidthRatio)
    val iconSize = if (compact) ControlBarPlayIconSizeCompact else ControlBarPlayIconSize
    val interactionSource = remember { MutableInteractionSource() }
    val width by animateDpAsState(
        targetValue = if (isPlaying) height * ControlBarPlayingWidthRatio else height,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "control-bar-play-width",
    )
    val corner by animateDpAsState(
        targetValue = if (isPlaying) height * ControlBarPlayingCornerRatio else height / 2,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "control-bar-play-corner",
    )
    val colors = MaterialTheme.colorScheme
    val container by animateColorAsState(
        targetValue = if (isPlaying) colors.primaryContainer else colors.primary,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "control-bar-play-container",
    )
    val contentColor by animateColorAsState(
        targetValue = if (isPlaying) colors.onPrimaryContainer else colors.onPrimary,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "control-bar-play-content",
    )
    val label = stringResource(if (isPlaying) Res.string.player_pause else Res.string.player_play)
    val pillShape = RoundedCornerShape(corner)
    val buttonContent: @Composable () -> Unit = {
        Box(
            contentAlignment = Alignment.Center,
            modifier = modifier
                .size(width = slotWidth, height = slotHeight)
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                )
                .semantics { contentDescription = label },
        ) {
            CompositionLocalProvider(LocalContentColor provides contentColor) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(width = width, height = height)
                        .clip(pillShape)
                        .background(container)
                        .indication(interactionSource, ripple()),
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(iconSize),
                    )
                }
            }
        }
    }
    if (LocalPointerSource.current.isTouchLike) {
        buttonContent()
    } else {
        PlayerTooltip(label, shortcut = "Space", anchorAbove = tooltipAnchorAbove) {
            buttonContent()
        }
    }
}

private val ControlBarPlayHeight = 36.dp
private val ControlBarPlayHeightCompact = 28.dp
private val ControlBarPlaySlotHeightCompact = 32.dp
private val ControlBarPlayIconSize = 22.dp
private val ControlBarPlayIconSizeCompact = 16.dp
private const val ControlBarPlayingWidthRatio = 1.24f
private const val ControlBarPlayingCornerRatio = 0.29f
private val ControlBarSideHitWidth = 40.dp
private val ControlBarSideVisualSize = 32.dp
private val ControlBarSideIconSize = 18.dp

/**
 * 控制条中的一体化播放控制簇：当中央簇不激活（键鼠模式、关闭触控中央控件或隐藏中央播放键）时，
 * 将 `[ 外左 ] [ 内左 ] [ 播放/暂停 ] [ 内右 ] [ 外右 ]` 作为单一整体迁至控制条的 `PlayPause` 位置，
 * 以底栏按钮尺寸紧凑排布。
 */
@Composable
internal fun ControlBarTransportCluster(
    config: CenterClusterConfig,
    isPlaying: Boolean,
    canPrevious: Boolean,
    canNext: Boolean,
    allowSeek: Boolean,
    onTogglePlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeekDeltaMillis: (Long) -> Unit,
    tooltipAnchorAbove: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier,
    ) {
        ControlBarTransportSideButton(
            slot = config.outerLeft,
            canPrevious = canPrevious,
            canNext = canNext,
            allowSeek = allowSeek,
            onPrevious = onPrevious,
            onNext = onNext,
            onSeekDeltaMillis = onSeekDeltaMillis,
            tooltipAnchorAbove = tooltipAnchorAbove,
        )
        ControlBarTransportSideButton(
            slot = config.innerLeft,
            canPrevious = canPrevious,
            canNext = canNext,
            allowSeek = allowSeek,
            onPrevious = onPrevious,
            onNext = onNext,
            onSeekDeltaMillis = onSeekDeltaMillis,
            tooltipAnchorAbove = tooltipAnchorAbove,
        )
        ControlBarPlayButton(
            isPlaying = isPlaying,
            onClick = onTogglePlayPause,
            tooltipAnchorAbove = tooltipAnchorAbove,
        )
        ControlBarTransportSideButton(
            slot = config.innerRight,
            canPrevious = canPrevious,
            canNext = canNext,
            allowSeek = allowSeek,
            onPrevious = onPrevious,
            onNext = onNext,
            onSeekDeltaMillis = onSeekDeltaMillis,
            tooltipAnchorAbove = tooltipAnchorAbove,
        )
        ControlBarTransportSideButton(
            slot = config.outerRight,
            canPrevious = canPrevious,
            canNext = canNext,
            allowSeek = allowSeek,
            onPrevious = onPrevious,
            onNext = onNext,
            onSeekDeltaMillis = onSeekDeltaMillis,
            tooltipAnchorAbove = tooltipAnchorAbove,
        )
    }
}

@Composable
private fun ControlBarTransportSideButton(
    slot: CenterSlotConfig,
    canPrevious: Boolean,
    canNext: Boolean,
    allowSeek: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeekDeltaMillis: (Long) -> Unit,
    tooltipAnchorAbove: Boolean,
) {
    when (val action = slot.action.sanitized()) {
        CenterSlotAction.None -> Unit
        CenterSlotAction.Previous -> if (canPrevious || canNext) {
            val prevLabel = stringResource(Res.string.player_previous)
            PlayerTooltip(prevLabel, anchorAbove = tooltipAnchorAbove) {
                ControlBarSideIconButton(
                    onClick = onPrevious,
                    enabled = canPrevious,
                    icon = Icons.Filled.SkipPrevious,
                    contentDescription = prevLabel,
                    showBackground = slot.showBackground,
                )
            }
        }
        CenterSlotAction.Next -> if (canPrevious || canNext) {
            val nextLabel = stringResource(Res.string.player_next)
            PlayerTooltip(nextLabel, anchorAbove = tooltipAnchorAbove) {
                ControlBarSideIconButton(
                    onClick = onNext,
                    enabled = canNext,
                    icon = Icons.Filled.SkipNext,
                    contentDescription = nextLabel,
                    showBackground = slot.showBackground,
                )
            }
        }
        is CenterSlotAction.SeekBackward -> if (allowSeek) {
            val label = stringResource(Res.string.player_seek_backward_seconds, action.seconds)
            PlayerTooltip(label, anchorAbove = tooltipAnchorAbove) {
                ControlBarSideIconButton(
                    onClick = { onSeekDeltaMillis(-action.seconds * 1_000L) },
                    icon = Icons.Filled.FastRewind,
                    contentDescription = label,
                    showBackground = slot.showBackground,
                )
            }
        }
        is CenterSlotAction.SeekForward -> if (allowSeek) {
            val label = stringResource(Res.string.player_seek_forward_seconds, action.seconds)
            PlayerTooltip(label, anchorAbove = tooltipAnchorAbove) {
                ControlBarSideIconButton(
                    onClick = { onSeekDeltaMillis(action.seconds * 1_000L) },
                    icon = Icons.Filled.FastForward,
                    contentDescription = label,
                    showBackground = slot.showBackground,
                )
            }
        }
    }
}

/**
 * 控制条传输簇的次级侧键：视觉直径收至 32dp（图标 18dp）以衬托 36dp 主播放键，
 * 外层保留 40dp 宽 × 48dp 高的完整点击热区。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ControlBarSideIconButton(
    onClick: () -> Unit,
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean = true,
    showBackground: Boolean = true,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val hovered by interactionSource.collectIsHoveredAsState()
    val corner by animateDpAsState(
        targetValue = if (pressed && enabled) 10.dp else ControlBarSideVisualSize / 2,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "control-bar-side-corner",
    )
    val baseContainer = when {
        !showBackground -> Color.Transparent
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
        else -> mediaControlContainer()
    }
    val targetContainer = if (hovered && enabled) {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f).compositeOver(baseContainer)
    } else {
        baseContainer
    }
    val container by animateColorAsState(
        targetValue = targetContainer,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "control-bar-side-bg",
    )
    val contentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f)
    val shape = RoundedCornerShape(corner)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .width(ControlBarSideHitWidth)
            .heightIn(min = Dimens.MinTouchTarget)
            .hoverable(interactionSource = interactionSource, enabled = enabled)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .semantics { this.contentDescription = contentDescription },
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(ControlBarSideVisualSize)
                    .clip(shape)
                    .background(container)
                    .indication(interactionSource, ripple()),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(ControlBarSideIconSize),
                )
            }
        }
    }
}

/**
 * 内嵌时 48dp(贴合最小触控热区):360dp 宽的屏上画面约 202dp 高,留白更从容;全屏 60dp。
 */
private val CenterButtonHeightCompact = 36.dp
private val CenterButtonHeight = 48.dp
private val CenterButtonHeightLarge = 60.dp
private const val PlayingWidthRatio = 1.15f
private const val PlayingCornerRatio = 0.3f
private const val LoadingRatio = 0.72f
private const val IconRatio = 0.5f

val LocalPlayerLayoutPrefs = staticCompositionLocalOf { PlayerLayoutPrefs.Default }

/**
 * 播放器中央控件簇：最多 5 键 `[ 外左 ] [ 内左 ] [ 播放/暂停 ] [ 内右 ] [ 外右 ]`。
 *
 * - 真实播放态：空槽位与不可用切集槽位不渲染交互热区，仅在成对可见时以对称占位宽度保持中央播放键绝对居中。
 * - 所见即所得预览态（[previewMode] = true）：空槽位显示虚线圆框与微弱 `+`，点选任意槽位即可编辑。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CenterControlCluster(
    config: CenterClusterConfig,
    isPlaying: Boolean,
    loading: Boolean,
    large: Boolean,
    showSideButtons: Boolean,
    canPrevious: Boolean,
    canNext: Boolean,
    allowSeek: Boolean,
    onTogglePlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeekDeltaMillis: (Long) -> Unit,
    previewMode: Boolean = false,
    selectedSlot: CenterSlotPosition? = null,
    onSelectSlot: ((CenterSlotPosition) -> Unit)? = null,
    scaleMultiplier: Float = 1f,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val baseHeight = (when {
        compact -> CenterButtonHeightCompact
        large -> CenterButtonHeightLarge
        else -> CenterButtonHeight
    }) * scaleMultiplier

    fun isSlotVisible(slot: CenterSlotConfig): Boolean {
        if (previewMode) return true
        if (!showSideButtons || !config.showCenterPlay) return false
        return when (slot.action) {
            CenterSlotAction.None -> false
            CenterSlotAction.Previous, CenterSlotAction.Next -> canPrevious || canNext
            is CenterSlotAction.SeekBackward, is CenterSlotAction.SeekForward -> allowSeek
        }
    }

    val outerLeftVisible = isSlotVisible(config.outerLeft)
    val innerLeftVisible = isSlotVisible(config.innerLeft)
    val innerRightVisible = isSlotVisible(config.innerRight)
    val outerRightVisible = isSlotVisible(config.outerRight)
    val showOuterPair = previewMode || outerLeftVisible || outerRightVisible
    val showInnerPair = previewMode || innerLeftVisible || innerRightVisible

    val outerVisualSize = maxOf(
        (baseHeight * config.outerLeft.scale.ratio),
        (baseHeight * config.outerRight.scale.ratio),
    ).coerceAtLeast(24.dp)
    val innerVisualSize = maxOf(
        (baseHeight * config.innerLeft.scale.ratio),
        (baseHeight * config.innerRight.scale.ratio),
    ).coerceAtLeast(28.dp)
    val outerSlotWidth = if (previewMode) outerVisualSize else maxOf(outerVisualSize, Dimens.MinTouchTarget)
    val innerSlotWidth = if (previewMode) innerVisualSize else maxOf(innerVisualSize, Dimens.MinTouchTarget)
    val gap = when {
        previewMode -> Spacing.Tight
        showOuterPair && !large -> Spacing.Tight
        large -> Spacing.Loose
        else -> Spacing.Comfortable
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(gap),
        modifier = modifier,
    ) {
        if (showOuterPair) {
            CenterSideSlotContainer(
                slot = config.outerLeft,
                visible = outerLeftVisible,
                baseHeight = baseHeight,
                slotWidth = outerSlotWidth,
                canPrevious = canPrevious,
                canNext = canNext,
                onPrevious = onPrevious,
                onNext = onNext,
                onSeekDeltaMillis = onSeekDeltaMillis,
                previewMode = previewMode,
                selected = selectedSlot == CenterSlotPosition.OuterLeft,
                onSelect = { onSelectSlot?.invoke(CenterSlotPosition.OuterLeft) },
            )
        }
        if (showInnerPair) {
            CenterSideSlotContainer(
                slot = config.innerLeft,
                visible = innerLeftVisible,
                baseHeight = baseHeight,
                slotWidth = innerSlotWidth,
                canPrevious = canPrevious,
                canNext = canNext,
                onPrevious = onPrevious,
                onNext = onNext,
                onSeekDeltaMillis = onSeekDeltaMillis,
                previewMode = previewMode,
                selected = selectedSlot == CenterSlotPosition.InnerLeft,
                onSelect = { onSelectSlot?.invoke(CenterSlotPosition.InnerLeft) },
            )
        }

        // 中央播放键槽位
        val centerSelected = previewMode && selectedSlot == CenterSlotPosition.Center
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .then(
                    if (centerSelected) {
                        Modifier
                            .border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
                            .padding(3.dp)
                    } else {
                        Modifier
                    },
                ),
        ) {
            when {
                config.showCenterPlay -> CenterPlayButton(
                    isPlaying = isPlaying,
                    loading = loading,
                    large = large && scaleMultiplier >= 0.9f,
                    compact = compact,
                    onClick = {
                        if (previewMode) {
                            onSelectSlot?.invoke(CenterSlotPosition.Center)
                        } else {
                            onTogglePlayPause()
                        }
                    },
                )
                previewMode -> DashedCenterSlotPlaceholder(
                    diameter = baseHeight.coerceAtLeast(40.dp),
                    selected = centerSelected,
                    onClick = { onSelectSlot?.invoke(CenterSlotPosition.Center) },
                )
                loading -> Surface(
                    shape = CircleShape,
                    color = mediaControlContainer(),
                    contentColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(
                        when {
                            compact -> 36.dp
                            large -> 56.dp
                            else -> 44.dp
                        },
                    ),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        LoadingIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(
                                when {
                                    compact -> 24.dp
                                    large -> 40.dp
                                    else -> 32.dp
                                },
                            ),
                        )
                    }
                }
            }
        }

        if (showInnerPair) {
            CenterSideSlotContainer(
                slot = config.innerRight,
                visible = innerRightVisible,
                baseHeight = baseHeight,
                slotWidth = innerSlotWidth,
                canPrevious = canPrevious,
                canNext = canNext,
                onPrevious = onPrevious,
                onNext = onNext,
                onSeekDeltaMillis = onSeekDeltaMillis,
                previewMode = previewMode,
                selected = selectedSlot == CenterSlotPosition.InnerRight,
                onSelect = { onSelectSlot?.invoke(CenterSlotPosition.InnerRight) },
            )
        }
        if (showOuterPair) {
            CenterSideSlotContainer(
                slot = config.outerRight,
                visible = outerRightVisible,
                baseHeight = baseHeight,
                slotWidth = outerSlotWidth,
                canPrevious = canPrevious,
                canNext = canNext,
                onPrevious = onPrevious,
                onNext = onNext,
                onSeekDeltaMillis = onSeekDeltaMillis,
                previewMode = previewMode,
                selected = selectedSlot == CenterSlotPosition.OuterRight,
                onSelect = { onSelectSlot?.invoke(CenterSlotPosition.OuterRight) },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CenterSideSlotContainer(
    slot: CenterSlotConfig,
    visible: Boolean,
    baseHeight: Dp,
    slotWidth: Dp,
    canPrevious: Boolean,
    canNext: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeekDeltaMillis: (Long) -> Unit,
    previewMode: Boolean,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    val visualDiameter = (baseHeight * slot.scale.ratio).coerceAtLeast(24.dp)
    if (!visible) {
        Box(modifier = Modifier.width(slotWidth))
        return
    }
    if (slot.action == CenterSlotAction.None) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .width(slotWidth)
                .then(
                    if (previewMode) Modifier else Modifier.sizeIn(minWidth = Dimens.MinTouchTarget, minHeight = Dimens.MinTouchTarget),
                ),
        ) {
            if (previewMode) {
                DashedCenterSlotPlaceholder(
                    diameter = visualDiameter,
                    selected = selected,
                    onClick = onSelect,
                )
            }
        }
        return
    }

    val enabled = previewMode || when (slot.action) {
        CenterSlotAction.Previous -> canPrevious
        CenterSlotAction.Next -> canNext
        is CenterSlotAction.SeekBackward, is CenterSlotAction.SeekForward -> true
        CenterSlotAction.None -> false
    }
    val contentAlpha = if (enabled) 1f else 0.38f
    val icon = when (slot.action) {
        CenterSlotAction.Previous -> Icons.Filled.SkipPrevious
        CenterSlotAction.Next -> Icons.Filled.SkipNext
        is CenterSlotAction.SeekBackward -> Icons.Filled.FastRewind
        is CenterSlotAction.SeekForward -> Icons.Filled.FastForward
        CenterSlotAction.None -> Icons.Filled.Add
    }
    val contentDesc = when (val a = slot.action) {
        CenterSlotAction.Previous -> stringResource(Res.string.player_previous)
        CenterSlotAction.Next -> stringResource(Res.string.player_next)
        is CenterSlotAction.SeekBackward -> stringResource(Res.string.player_seek_backward_seconds, a.seconds)
        is CenterSlotAction.SeekForward -> stringResource(Res.string.player_seek_forward_seconds, a.seconds)
        CenterSlotAction.None -> null
    }
    val secondsBadge = slot.action.seekSecondsOrNull()
    val iconSize = (visualDiameter * (if (secondsBadge != null) 0.42f else 0.54f)).coerceIn(12.dp, 26.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val baseContainer = if (slot.showBackground) mediaControlContainer() else Color.Transparent
    val containerColor = if (hovered && enabled) {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f).compositeOver(baseContainer)
    } else {
        baseContainer
    }
    val onActivate: () -> Unit = {
        if (previewMode) {
            onSelect()
        } else {
            when (val a = slot.action) {
                CenterSlotAction.Previous -> onPrevious()
                CenterSlotAction.Next -> onNext()
                is CenterSlotAction.SeekBackward -> onSeekDeltaMillis(-a.seconds * 1_000L)
                is CenterSlotAction.SeekForward -> onSeekDeltaMillis(a.seconds * 1_000L)
                CenterSlotAction.None -> Unit
            }
        }
    }

    // 外层 48dp 触控热区整块接管点击，内层视觉圆保持精致小直径以突出中央播放键。
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .width(slotWidth)
            .then(
                if (previewMode) Modifier else Modifier.sizeIn(minWidth = Dimens.MinTouchTarget, minHeight = Dimens.MinTouchTarget),
            )
            .hoverable(interactionSource = interactionSource, enabled = enabled)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onActivate,
            )
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .then(
                if (contentDesc != null) Modifier.semantics { contentDescription = contentDesc } else Modifier,
            ),
    ) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha)) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(visualDiameter)
                    .clip(CircleShape)
                    .background(containerColor)
                    .indication(interactionSource, ripple())
                    .then(
                        if (previewMode && selected) {
                            Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
                        } else {
                            Modifier
                        },
                    ),
            ) {
                if (secondsBadge != null) {
                    val baseBadgeStyle = if (visualDiameter < 34.dp) {
                        MaterialTheme.typography.labelSmall.tabular.copy(fontSize = 8.sp, lineHeight = 9.sp)
                    } else {
                        MaterialTheme.typography.labelSmall.tabular.copy(fontSize = 10.sp, lineHeight = 11.sp)
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            modifier = Modifier.size(iconSize),
                        )
                        Text(
                            text = "${secondsBadge}s",
                            style = if (slot.showBackground) {
                                baseBadgeStyle
                            } else {
                                baseBadgeStyle.copy(shadow = MediaBorderlessTextShadow)
                            },
                            maxLines = 1,
                        )
                    }
                } else {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(iconSize),
                    )
                }
            }
        }
    }
}

/** 预览画布中未配置中央槽位的虚线圆框占位。 */
@Composable
private fun DashedCenterSlotPlaceholder(
    diameter: Dp,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val strokeColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        FixedColors.OnMedia.copy(alpha = 0.42f)
    }
    val strokeWidth = if (selected) 2.dp else 1.5.dp
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(diameter)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = strokeWidth.toPx()
            drawCircle(
                color = strokeColor,
                radius = (size.minDimension - strokePx) / 2f,
                style = Stroke(
                    width = strokePx,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f),
                ),
            )
        }
        Icon(
            imageVector = Icons.Filled.Add,
            contentDescription = stringResource(Res.string.player_custom_add_slot),
            tint = strokeColor,
            modifier = Modifier.size((diameter * 0.42f).coerceIn(14.dp, 22.dp)),
        )
    }
}
