package dev.bilby.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset

/**
 * 动效的唯一来源。
 *
 * **分工是规范自己划的**,不是我们拟的。easing-and-duration 页顶上那条注写着:
 *
 * > In the expressive update, components and motion now use the motion physics system, which uses
 * > springs. Products should migrate to the new system. **The easing and duration system is still
 * > used for transitions** and can be used by teams that haven't yet updated to GM3 Expressive.
 *
 * 于是:
 * - **转场**(整屏级:压栈、返回、切根目的地)用这里的缓动 + 时长;
 * - **组件动效**(控件显隐、提示浮层)用 `MaterialTheme.motionScheme` 的 spring。
 *
 * 两边不要互串。spring 取不到 duration,拿它做转场就没法表达"退出比进入短";而组件用 tween
 * 会失去 expressive 那套物理感,规范明确要求组件迁过去。
 */
object Motion {

    /**
     * 缓动。数值逐条抄自 easing-and-duration 的 token 表(Android 那一列的 `PathInterpolator`
     * 参数),没有改动。
     */
    object Easing {
        /** `md.sys.motion.easing.emphasized.decelerate` —— 进入用。 */
        val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

        /** `md.sys.motion.easing.emphasized.accelerate` —— 退出用。 */
        val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

        /** `md.sys.motion.easing.standard` —— 简单、小幅、功能性的那些。 */
        val Standard = CubicBezierEasing(0.2f, 0f, 0f, 1f)

        /** `md.sys.motion.easing.standard.decelerate`。 */
        val StandardDecelerate = CubicBezierEasing(0f, 0f, 0f, 1f)

        /** `md.sys.motion.easing.standard.accelerate`。 */
        val StandardAccelerate = CubicBezierEasing(0.3f, 0f, 1f, 1f)
    }

    /**
     * 时长。token 名与数值同样照抄。**挑哪一档由两件事决定**,规范写得很直白:
     * "Transitions that cover small areas of the screen have short durations. Those that traverse
     * large areas have long durations",以及 "Transitions that exit, dismiss, or collapse an element
     * use shorter durations"。
     */
    object Duration {
        /** `md.sys.motion.duration.short3`。 */
        const val Short3 = 150

        /** 桌面端压栈进入时长(180–220ms 干脆区间)。 */
        const val DesktopEnter = 220

        /** `md.sys.motion.duration.medium1`。 */
        const val Medium1 = 250

        /** `md.sys.motion.duration.medium4`。 */
        const val Medium4 = 400
    }

    /**
     * Forward and backward(压栈 / 返回)。
     *
     * 形态取 **Android 平台默认**,规范原文:"**Android** uses a fade as screens slide. This reduces
     * the amount of motion, since the screens don't have to slide the full width of the device.";
     * 选型那一节又补了一句 "Both Android and iOS should use platform defaults for forward and
     * backward navigation."
     *
     * 所以是**滑动 + 淡入淡出**,而且两页都只走一小段(五分之一屏),不是让一页走满整屏 ——
     * 走满是 lateral 的做法,规范明确说别拿 lateral 做层级导航("Sliding content the full width
     * of the screen is excessive for a high frequency transition")。
     *
     * 触控端时长取 medium4(400ms);桌面指针端收紧为 220ms 进入 / 150ms 退出。
     */
    private val enterMs: Int get() = if (platformUsesStandardMotion) Duration.DesktopEnter else Duration.Medium4
    private val exitMs: Int get() = if (platformUsesStandardMotion) Duration.Short3 else Duration.Medium4

    val ForwardEnterSlide: FiniteAnimationSpec<IntOffset> =
        tween(enterMs, easing = Easing.EmphasizedDecelerate)
    val ForwardExitSlide: FiniteAnimationSpec<IntOffset> =
        tween(exitMs, easing = Easing.EmphasizedAccelerate)
    val ForwardEnterFade: FiniteAnimationSpec<Float> =
        tween(enterMs, easing = Easing.EmphasizedDecelerate)
    val ForwardExitFade: FiniteAnimationSpec<Float> =
        tween(exitMs, easing = Easing.EmphasizedAccelerate)

    /** 滑动幅度:屏宽的五分之一。"don't have to slide the full width" 落到一个具体的数。 */
    const val ForwardSlideFraction = 5

    /**
     * Top level(点底栏 / rail 换根目的地)。
     *
     * 规范:"The exiting screen **quickly fades out and then** the entering screen fades in. Since
     * the content of top level destinations isn't necessarily related, the motion intentionally
     * does not use grouping or persistent elements";applying-transitions 的 clean fades 又要求
     * "Fully fade out content before fading new content in."
     *
     * 所以进入那一档要**延后一个退出时长**,不是两条同时跑。退出 short3、进入 medium1,
     * 合起来 400ms 以内 —— 规范管这叫 "a quick fade"。
     */
    val TopLevelExitFade: FiniteAnimationSpec<Float> =
        tween(Duration.Short3, easing = Easing.StandardAccelerate)
    val TopLevelEnterFade: FiniteAnimationSpec<Float> =
        tween(
            durationMillis = if (platformUsesStandardMotion) Duration.DesktopEnter else Duration.Medium1,
            delayMillis = Duration.Short3,
            easing = Easing.StandardDecelerate,
        )

    /**
     * 预测式返回。**和普通返回是同一套形状(五分之一屏的滑动加淡出),只是时间轴归手指管。**
     *
     * `NavDisplay` 把系统给的手势进度喂进 `SeekableTransitionState.seekTo(progress)`
     * (反编译 navigation3-ui 1.1.5 核实过),于是规格在这里的作用变了:它不再决定"放多久",
     * 而是把进度映射成动画取值 —— 时长是那把比例尺,缓动就是映射曲线。
     *
     * **不能用 `snap()`。** 零时长在 seek 之下意味着进度一大于 0 就已经走到终点:画面在手势的
     * 第一帧整段跳完,之后再不跟手,而松手时也没有可播的东西。这里原先正是 `snap()`,理由写着
     * "进度由手指给,配 tween 会让动画和手势各走各的" —— 那句话把 seek 和普通播放搞混了。
     *
     * 缓动取 [Easing.StandardDecelerate](0, 0, 0, 1),这正是预测式返回指南要求"把 progress 先
     * 过一遍"的那条曲线。旧注释说它拿不到,是因为当时把它当成要在进度上另做一步 —— 在 seek
     * 之下它就是规格自己的缓动。
     *
     * 时长仍然有意义:手势取消或松手完成时,`NavDisplay` 用同一条规格把剩下那段播完。
     */
    val PredictivePopSlide: FiniteAnimationSpec<IntOffset> =
        tween(Duration.Medium4, easing = Easing.StandardDecelerate)
    val PredictivePopFade: FiniteAnimationSpec<Float> =
        tween(Duration.Medium4, easing = Easing.StandardDecelerate)
}

private const val InteractiveCardPressScale = 0.985f

/**
 * 交互式卡片容器:保留卡片圆角裁切与静止底色([baseColor]),主按键或触屏按下时给
 * `0.985f` 的空间弹簧微缩反馈(开启系统"减弱动效"或 [enableScale] 为 false 时关闭缩放)。
 *
 * 桌面端不对大面积卡片做悬停底色染色:指针划过或停驻阅读时容器保持静止,
 * 仅在真正按压或悬浮到内部按钮上时给出反馈。
 *
 * 在 [PointerEventPass.Final] 被动观察指针状态、**绝不消费任何按下或抬起事件**,保证外层
 * `ContextMenuBox` 以及内层 `clickable` / `combinedClickable` / 子按钮全部按原样响应。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Modifier.interactiveCard(
    shape: Shape = MaterialTheme.shapes.large,
    baseColor: Color = Color.Transparent,
    enableScale: Boolean = true,
): Modifier {
    val reducedMotion = rememberReducedMotion()
    val motion = MaterialTheme.motionScheme
    var pressed by remember { mutableStateOf(false) }

    val scale by animateFloatAsState(
        targetValue = if (enableScale && !reducedMotion && pressed) InteractiveCardPressScale else 1f,
        animationSpec = motion.fastSpatialSpec(),
        label = "interactiveCardScale",
    )

    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clip(shape)
        .then(if (baseColor.alpha > 0f) Modifier.background(baseColor, shape) else Modifier)
        .pointerInput(Unit) {
            try {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        when (event.type) {
                            PointerEventType.Exit -> pressed = false
                            PointerEventType.Move -> {
                                if (pressed && event.changes.any { !it.pressed || it.isConsumed }) {
                                    pressed = false
                                }
                            }
                            else -> Unit
                        }
                        val anyPrimaryPressed =
                            event.changes.any { it.pressed } && !event.buttons.isSecondaryPressed
                        if (!anyPrimaryPressed) {
                            pressed = false
                        } else if (event.type == PointerEventType.Press) {
                            pressed = true
                        }
                    }
                }
            } finally {
                pressed = false
            }
        }
}

/**
 * 大面积卡片或阅读流条目的单击修饰符:使用 [NoHoverRipple] 保留点击水波纹与焦点态、
 * 消除鼠标悬停灰蒙层,并在可点态下提供手型光标。
 */
@Composable
fun Modifier.noHoverClickable(
    enabled: Boolean = true,
    onClickLabel: String? = null,
    role: Role? = null,
    interactionSource: MutableInteractionSource? = null,
    onClick: () -> Unit,
): Modifier {
    val resolvedSource = interactionSource ?: remember { MutableInteractionSource() }
    return this
        .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
        .clickable(
            interactionSource = resolvedSource,
            indication = NoHoverRipple,
            enabled = enabled,
            onClickLabel = onClickLabel,
            role = role,
            onClick = onClick,
        )
}

/**
 * 大面积卡片或阅读流条目的单击/长按修饰符:使用 [NoHoverRipple] 保留点击水波纹与焦点态、
 * 消除鼠标悬停灰蒙层,并在可点态下提供手型光标。
 */
@Composable
fun Modifier.noHoverCombinedClickable(
    enabled: Boolean = true,
    onClickLabel: String? = null,
    role: Role? = null,
    onLongClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    onDoubleClick: (() -> Unit)? = null,
    interactionSource: MutableInteractionSource? = null,
    onClick: () -> Unit,
): Modifier {
    val resolvedSource = interactionSource ?: remember { MutableInteractionSource() }
    return this
        .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
        .combinedClickable(
            interactionSource = resolvedSource,
            indication = NoHoverRipple,
            enabled = enabled,
            onClickLabel = onClickLabel,
            role = role,
            onLongClickLabel = onLongClickLabel,
            onLongClick = onLongClick,
            onDoubleClick = onDoubleClick,
            onClick = onClick,
        )
}
