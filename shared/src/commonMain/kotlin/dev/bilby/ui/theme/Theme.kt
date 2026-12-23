package dev.bilby.ui.theme

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Surface
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.node.DelegatableNode
import dev.bilby.data.AppearancePrefs
import dev.bilby.data.MotionStyle
import dev.bilby.data.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNot

/**
 * 评论正文里 @提及 和链接的颜色。它不在 [androidx.compose.material3.ColorScheme] 的角色表里
 * (那张表没有"链接"这个角色),但又必须随深浅色换值,所以单独走一个 CompositionLocal,
 * 而不是让每个用到的地方自己 `if (isSystemInDarkTheme())`。取值理由见 [FixedColors]。
 */
val LocalMentionColor = staticCompositionLocalOf { FixedColors.MentionLight }

/** 主题根缓存的系统级「减弱动效」状态，避免嵌套主题或列表卡片重复注册监听。 */
private val LocalPlatformReducedMotion = compositionLocalOf<Boolean?> { null }

/** 主题根提供的最终「减弱动效」开关（系统无障碍减弱动效或应用内选为减弱时均为真）。 */
internal val LocalReducedMotion = compositionLocalOf<Boolean?> { null }

/**
 * 主题入口走 [MaterialExpressiveTheme]。
 *
 * 这一条随依赖变过一次,值得记下来:在 material3 **1.4.0**(BOM 2026.06.01)上
 * `MaterialExpressiveTheme`、`MotionScheme`、`expressiveLightColorScheme` 全是 `internal`,
 * ButtonGroup / ToggleButton / MaterialShapes 这些类根本不存在,所以当时只能用 `MaterialTheme`
 * 自己拼四件套。换到 **1.5.0-alpha25**(compose-bom-alpha 2026.07.01)之后它们都公开了,
 * 探针在 `app/src/test/kotlin/dev/bilby/ui/M3ApiProbe.kt`,升级依赖时重跑那个文件。
 *
 * 用 expressive 入口而不是 `MaterialTheme` 的实际收益有两条,都不是"更好看":
 *
 * 1. 它会置上 `LocalUsingExpressiveTheme`,组件据此选 expressive 形态的默认值
 *    (按钮的形变、导航项的指示器),不用每个调用点自己传一堆 `shapes = ...`。
 * 2. 它要求给出 [MotionScheme] 并挂进 CompositionLocal,动效因此有了唯一的来源 ——
 *    以前是各处手写 `tween(300)` / `spring()`,同一个展开动作在两个页面上快慢不一样。
 *
 * 配色仍然是自己的那几套(见 [ThemePalette]),不用 `expressiveLightColorScheme()`:
 * 后者是另一套更高彩度的基线,和应用图标、启动窗口对不上(见 Color.kt 里种子的来历)。
 *
 * @param appearance 设置页「外观」那几项,见 [AppearancePrefs]。配色默认按壁纸取色
 *   (Android 12+):单用户自用的应用,系统色就是用户已经选过的审美。系统不支持时退回
 *   [ThemePalette.Default]。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun BilbyTheme(
    appearance: AppearancePrefs = AppearancePrefs(),
    content: @Composable () -> Unit,
) {
    val darkTheme = when (appearance.mode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    val schemes = resolveSchemes(appearance)
    val colorScheme = if (darkTheme) schemes.dark else schemes.light
    val platformReduced = LocalPlatformReducedMotion.current ?: rememberPlatformReducedMotion()
    val reducedMotion = platformReduced || appearance.motionStyle == MotionStyle.Reduced
    val motionScheme = when (appearance.motionStyle) {
        MotionStyle.Expressive -> MotionScheme.expressive()
        MotionStyle.Standard, MotionStyle.Reduced -> MotionScheme.standard()
    }

    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = motionScheme,
        typography = BilbyTypography,
        shapes = BilbyShapes,
    ) {
        val themeLocals = buildList<ProvidedValue<*>> {
            add(LocalMentionColor provides if (darkTheme) FixedColors.MentionDark else FixedColors.MentionLight)
            add(LocalPlayerColorScheme provides schemes.dark)
            add(LocalIsDarkTheme provides darkTheme)
            add(LocalPlatformReducedMotion provides platformReduced)
            add(LocalReducedMotion provides reducedMotion)
            if (platformUsesStandardMotion) {
                add(LocalRippleConfiguration provides DesktopRippleConfiguration)
            }
        }.toTypedArray()
        CompositionLocalProvider(*themeLocals) {
            // MaterialTheme 只给配色方案,不设 LocalContentColor —— 它的默认值是纯黑,
            // 真正把内容色设成 onSurface 的是 Surface。没有这层的话,任何没被 Scaffold
            // 包住的界面都会在深色背景上写黑字。这个坑踩过一次。
            Surface(color = MaterialTheme.colorScheme.background, content = content)
        }
    }
}

/**
 * 这一次该用的一对配色:按壁纸取色(可用且选了它时),否则是选中的内置配色;深色那一套
 * 按需压成纯黑。
 */
@Composable
private fun resolveSchemes(appearance: AppearancePrefs): PaletteSchemes {
    val base = if (appearance.palette == AppearancePrefs.DYNAMIC && dynamicColorAvailable) {
        dynamicColorSchemes()
    } else {
        // 存的名字对不上(包括系统不支持时存着的 dynamic)一律退回默认那一套。
        (ThemePalette.entries.firstOrNull { it.name == appearance.palette } ?: ThemePalette.Default).schemes
    }
    return if (appearance.pureBlack) PaletteSchemes(base.light, base.dark.toPureBlack()) else base
}

/**
 * 纯黑:页面底色压到 #000,四档容器色保留原色板的色相倾向并拉开清晰、均匀的明度阶梯。
 *
 * 不能简单按槽位整体顺移一格:M3 深色基线里 `surfaceContainerLowest`(tone 4)几乎贴着纯黑,
 * 而 `surfaceContainerLow`(tone 10)与 `surfaceContainer`(tone 12)只差两档——顺移一格会让
 * `Low` 陷进黑底看不见、`High` 与 `Container` 挤成同一片灰。在 Oklab 空间插值重排后,
 * `#000000 < Low < Container < High < Highest` 每一级都有稳定的可辨跨度。
 */
private fun ColorScheme.toPureBlack(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = lerp(surface, surfaceContainerLow, 0.2f),
    surfaceContainer = lerp(surfaceContainerLow, surfaceContainer, 0.35f),
    surfaceContainerHigh = lerp(surfaceContainer, surfaceContainerHigh, 0.65f),
    surfaceContainerHighest = lerp(surfaceContainerHigh, surfaceContainerHighest, 0.75f),
)

/** 外层主题的深色那一套,[PlayerTheme] 用它:取色来源、纯黑与否都跟外层一致。 */
private val LocalPlayerColorScheme = staticCompositionLocalOf { BilbyDarkColors }

/**
 * 当前是不是深色。**用这个,不用 `isSystemInDarkTheme()`**:用户可以在设置里把明暗定死,
 * 系统是深色而应用是浅色时,后者给的是错的答案(状态栏图标的明暗就吃过这一亏)。
 */
val LocalIsDarkTheme = staticCompositionLocalOf { false }

/**
 * 播放器那一块的主题:**深浅固定取深色,取色来源跟外层一致。**
 *
 * 播放器底下永远是画面或黑底,而浅色主题的配色是给白底定的:primary 是一档深色,压在黑底上
 * 对比不够;菜单、tooltip、进度条的未播段都成了白底或浅灰实线,浮在视频上格外扎眼。这一层
 * 让它们全部按深色主题取值,主题色仍是用户那一套(动态取色时同一张壁纸的深色版)。
 *
 * 换配色与动效(standard,见下),字体、形状沿用外层。内容色设成 onSurface:MaterialTheme 自己不设
 * LocalContentColor(见 [BilbyTheme] 里那段),不设的话继承外层浅色主题的深色字。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PlayerTheme(content: @Composable () -> Unit) {
    val colorScheme = LocalPlayerColorScheme.current
    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        // **动效取 standard,不取外层的 expressive。** expressive 的位移弹簧会过冲回弹,放在列表
        // 展开、选中这类一次性的反馈上是"这一下生效了";放在播放器上,每点一下画面控件就弹一次,
        // 播放键变形也在晃 —— 浮在画面上的东西不该抢画面。
        motionScheme = MotionScheme.standard(),
        typography = MaterialTheme.typography,
        shapes = MaterialTheme.shapes,
    ) {
        val playerLocals = buildList<ProvidedValue<*>> {
            add(LocalMentionColor provides FixedColors.MentionDark)
            add(LocalContentColor provides colorScheme.onSurface)
            if (platformUsesStandardMotion) {
                add(LocalRippleConfiguration provides DesktopRippleConfiguration)
            }
        }.toTypedArray()
        CompositionLocalProvider(*playerLocals, content = content)
    }
}

/**
 * 桌面端小控件（按钮、导航项、菜单、紧凑列表行）的克制悬停透明度：
 * M3 默认 `hoveredAlpha = 0.08f` 在键鼠持续指向时偏重，压低至 `0.04f` 保持轻量可辨。
 */
private val DesktopRippleConfiguration = RippleConfiguration(
    rippleAlpha = RippleAlpha(
        draggedAlpha = 0.16f,
        focusedAlpha = 0.10f,
        hoveredAlpha = 0.04f,
        pressedAlpha = 0.10f,
    ),
)

private class NoHoverInteractionSource(
    private val delegate: InteractionSource,
) : InteractionSource {
    override val interactions: Flow<Interaction> =
        delegate.interactions.filterNot { it is HoverInteraction }
}

/**
 * 与主题 [ripple] 同源、但忽略鼠标悬停态的 [IndicationNodeFactory]。
 * 用于大面积内容卡片与阅读流条目（视频卡片/行、动态卡、评论行、收藏夹/合集/书架卡等）：
 * 点击仍保留按压水波纹与键盘焦点反馈，但鼠标划过或停驻阅读时不产生半透明灰蒙层。
 */
object NoHoverRipple : IndicationNodeFactory {
    private val delegate: IndicationNodeFactory = ripple()

    override fun create(interactionSource: InteractionSource): DelegatableNode =
        delegate.create(NoHoverInteractionSource(interactionSource))

    override fun hashCode(): Int = delegate.hashCode()
    override fun equals(other: Any?): Boolean = other === this
}
