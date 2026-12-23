package dev.bilby.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.awt.ComposeWindow
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinDef.RECT
import com.sun.jna.platform.win32.WinUser
import dev.bilby.ui.player.DesktopPip
import dev.bilby.ui.player.PipEdge
import java.awt.Dimension
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_SHORT
import java.lang.invoke.MethodHandle
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import javax.swing.SwingUtilities
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 画中画:主窗口本身缩成屏幕右下角的一块小画面,去掉标题栏,默认置顶。
 *
 * **缩的是主窗口,不另开一个。** mpv 的画面经 mediamp 共用 Skiko 的 D3D 设备,画面挪到第二个
 * 窗口就要换一块 surface、重建交换链;无边框全屏那边已经见过交换链重建时 Skiko 崩溃(见
 * [WindowsFullscreen])。而且 Android 的画中画也是整个 Activity 缩成小窗,页面层只看"在不在
 * 小窗里"一个状态,两边共用同一套布局。
 *
 * 换样式的手法同 [WindowsFullscreen]:窗口一直是普通窗口,只改样式、位置与大小。标题栏与边框
 * 一并去掉,窗口矩形就是画面;移动靠拖画面,改大小靠 Compose 画的拖边(PipResizeHandles)。
 *
 * **系统边框(WS_THICKFRAME)不留。** 只去标题栏、留边框的话,Windows 10 起顶上会画出一条白边
 * (那是边框的上沿),左右两圈边框又让客户区比例偏离画面,画面两侧出黑条。要留系统边框就得
 * 在 WM_NCCALCSIZE 里把四边都收进客户区,而标题栏的窗口过程([WindowsCaption])只收顶边,
 * 并且见到 WS_CAPTION 被去掉就整个让开;自己画拖边还能锁定比例,系统边框做不到。
 *
 * @param isMaximized 进小窗那一刻窗口是不是最大化的,退出时还原成最大化。
 * @param normalMinimumSize 平时的最小尺寸。小窗要比它小得多,进出时切换。
 */
internal class WindowsPip(
    private val window: ComposeWindow,
    private val fullscreen: WindowsFullscreen,
    private val isMaximized: () -> Boolean,
    private val normalMinimumSize: Dimension,
) : DesktopPip {

    override var active by mutableStateOf(false)
        private set

    // 不写成带 private set 的 var:那个 setter 在 JVM 上就叫 setPinned,和接口的方法撞名。
    private var pinnedState by mutableStateOf(true)
    override val pinned: Boolean get() = pinnedState

    private var opacityState by mutableStateOf(1f)
    override val opacity: Float get() = opacityState

    private var clickThroughState by mutableStateOf(false)
    override val clickThrough: Boolean get() = clickThroughState

    private var saved: Saved? = null
    private var basePipExStyle: Int = 0
    @Volatile
    private var clickThroughArmedAtMs: Long = 0L
    private val altMonitorSession = AtomicLong(0L)

    init {
        // 用户通过任务栏图标或 Alt+Tab 主动激活 Bilby 时,自动解除鼠标穿透,避免无法点回窗口。
        window.addWindowListener(object : WindowAdapter() {
            override fun windowActivated(e: WindowEvent?) {
                if (active && clickThroughState && System.currentTimeMillis() - clickThroughArmedAtMs > 300L) {
                    setClickThrough(false)
                }
            }
        })
    }

    private class Saved(
        val style: Int,
        val exStyle: Int,
        val rect: RECT,
        val maximized: Boolean,
        val fullscreen: Boolean,
    )

    /** 这一次小窗的画面比例(宽 / 高),改大小时锁住它。 */
    private var ratio = DefaultAspect
    private val dragSession = AtomicLong(0L)
    private val dragExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "bilby-pip-drag").apply { isDaemon = true }
    }

    override fun enter(aspect: Float?) {
        if (saved != null) return
        // 全屏里进小窗:先退全屏拿回原来的样式,出小窗时再进回去。页面上的全屏状态一直没变,
        // 回来时窗口和它对得上。
        val wasFullscreen = fullscreen.isFullscreen
        if (wasFullscreen) fullscreen.exit()
        val maximized = isMaximized()
        val hwnd = hwnd()
        val user32 = User32.INSTANCE
        // 先还原再记位置:最大化状态下 GetWindowRect 取到的是铺满工作区的那个矩形。
        if (maximized) user32.ShowWindow(hwnd, WinUser.SW_RESTORE)
        val style = user32.GetWindowLong(hwnd, WinUser.GWL_STYLE)
        val exStyle = user32.GetWindowLong(hwnd, WinUser.GWL_EXSTYLE)
        val rect = RECT().also { user32.GetWindowRect(hwnd, it) }
        saved = Saved(style, exStyle, rect, maximized, wasFullscreen)

        // 尺寸下限由 [resize] 自己按比例管,AWT 这一道只要别比它大。
        window.minimumSize = Dimension(1, 1)
        basePipExStyle = exStyle and EdgeStyles.inv()
        user32.SetWindowLong(hwnd, WinUser.GWL_STYLE, style and (WinUser.WS_CAPTION or WinUser.WS_THICKFRAME).inv())
        user32.SetWindowLong(hwnd, WinUser.GWL_EXSTYLE, basePipExStyle)

        // 长边 480dp,短边按画面比例;比例未知或离谱时按 16:9。放在当前显示器工作区的右下角,
        // 让开任务栏,离边 16dp。
        val scale = window.graphicsConfiguration.defaultTransform.scaleX
        val ratio = aspect?.takeIf { it in MinAspect..MaxAspect } ?: DefaultAspect
        this.ratio = ratio
        val longSide = PipLongSideDp * scale
        val (width, height) = if (ratio >= 1f) {
            longSide to longSide / ratio
        } else {
            longSide * ratio to longSide
        }
        val margin = (PipMarginDp * scale).roundToInt()
        val monitor = WinUser.MONITORINFO()
        user32.GetMonitorInfo(user32.MonitorFromWindow(hwnd, WinUser.MONITOR_DEFAULTTONEAREST), monitor)
        monitor.rcWork.run {
            val w = width.roundToInt()
            val h = height.roundToInt()
            user32.SetWindowPos(hwnd, null, right - margin - w, bottom - margin - h, w, h, RepositionFlags)
        }
        window.isAlwaysOnTop = pinned
        clickThroughState = false
        active = true
        applyWindowEffects(transparentOverride = false)
    }

    override fun exit() {
        dragSession.incrementAndGet()
        altMonitorSession.incrementAndGet()
        clickThroughState = false
        val state = saved ?: return
        saved = null
        active = false
        window.isAlwaysOnTop = false
        val hwnd = hwnd()
        val user32 = User32.INSTANCE
        user32.SetWindowLong(hwnd, WinUser.GWL_STYLE, state.style)
        user32.SetWindowLong(hwnd, WinUser.GWL_EXSTYLE, state.exStyle)
        state.rect.run {
            user32.SetWindowPos(hwnd, null, left, top, right - left, bottom - top, RepositionFlags)
        }
        window.minimumSize = normalMinimumSize
        if (state.maximized) user32.ShowWindow(hwnd, WinUser.SW_MAXIMIZE)
        if (state.fullscreen) fullscreen.enter(maximized = state.maximized)
    }

    /** 置顶这一项在小窗之间记住:关掉置顶的人多半下一次也不要。只记在这次运行里。 */
    override fun setPinned(pinned: Boolean) {
        pinnedState = pinned
        if (active) window.isAlwaysOnTop = pinned
    }

    override fun setOpacity(opacity: Float) {
        opacityState = opacity.coerceIn(MinOpacity, 1f)
        if (active) applyWindowEffects(transparentOverride = clickThroughState)
    }

    override fun setClickThrough(enabled: Boolean) {
        if (!active) {
            clickThroughState = false
            return
        }
        if (clickThroughState == enabled) return
        clickThroughState = enabled
        if (enabled) {
            clickThroughArmedAtMs = System.currentTimeMillis()
            // 穿透模式下保持置顶,避免切去别的窗口后小窗被盖住。
            if (!pinnedState) {
                pinnedState = true
                window.isAlwaysOnTop = true
            }
            applyWindowEffects(transparentOverride = true)
            startAltOverrideMonitor()
        } else {
            altMonitorSession.incrementAndGet()
            applyWindowEffects(transparentOverride = false)
        }
    }

    private fun applyWindowEffects(transparentOverride: Boolean) {
        val handle = window.windowHandle
        if (handle == 0L) return
        val hwnd = hwnd()
        val user32 = User32.INSTANCE
        val needsLayered = transparentOverride || opacityState < 0.999f
        var ex = basePipExStyle
        if (needsLayered) ex = ex or WS_EX_LAYERED
        if (transparentOverride) ex = ex or WS_EX_TRANSPARENT
        user32.SetWindowLong(hwnd, WinUser.GWL_EXSTYLE, ex)
        if (needsLayered) {
            val alpha = (opacityState * 255f).roundToInt().coerceIn(MinAlphaByte, 255).toByte()
            NativePip?.let { native ->
                runCatching {
                    native.setLayeredWindowAttributes.invokeExact(
                        MemorySegment.ofAddress(handle),
                        0,
                        alpha,
                        LWA_ALPHA,
                    ) as Int
                }
            }
        }
    }

    /**
     * 穿透态下轻量监听 Alt 键:按住 Alt 临时暂停鼠标穿透(方便随时拖小窗或点右侧解锁键),
     * 松开 Alt 自动恢复穿透;退出小窗或解锁后立即停止轮询。
     */
    private fun startAltOverrideMonitor() {
        val native = NativePip ?: return
        val session = altMonitorSession.incrementAndGet()
        dragExecutor.execute {
            var altHeld = false
            while (active && clickThroughState && altMonitorSession.get() == session) {
                val nowAlt = isKeyDown(native, VK_MENU)
                if (nowAlt != altHeld) {
                    altHeld = nowAlt
                    SwingUtilities.invokeLater {
                        if (active && clickThroughState && altMonitorSession.get() == session) {
                            applyWindowEffects(transparentOverride = !nowAlt)
                        }
                    }
                }
                Thread.sleep(ALT_POLL_MS)
            }
        }
    }

    /**
     * 拖动与缩放均由原生 Win32 全局指针循环(`GetCursorPos` + `GetAsyncKeyState` + `SetWindowPos`)
     * 直接在物理像素坐标系下驱动:
     * - 完全不依赖 Compose 逐帧事件与 6dp 边缘捕获,鼠标甩出窗口或触发重排也不会断手;
     * - 绕过 AWT 逻辑坐标换算与 Swing 重绘锁,移动与缩放均可高频跟手且零抖动。
     */
    override fun startMove() {
        if (!active) return
        val handle = window.windowHandle
        val native = NativePip ?: return
        if (handle == 0L) return
        val session = dragSession.incrementAndGet()
        val hwnd = MemorySegment.ofAddress(handle)
        val startPos = readCursorPos(native) ?: return
        val startRect = readWindowRect(native, hwnd) ?: return
        val primaryVk = if (isMouseButtonSwapped(native)) VK_RBUTTON else VK_LBUTTON

        dragExecutor.execute {
            var lastX = startRect.left
            var lastY = startRect.top
            while (active && dragSession.get() == session && isKeyDown(native, primaryVk)) {
                val cur = readCursorPos(native) ?: break
                val nextX = startRect.left + (cur.x - startPos.x)
                val nextY = startRect.top + (cur.y - startPos.y)
                if (nextX != lastX || nextY != lastY) {
                    native.setWindowPos.invokeExact(
                        hwnd,
                        MemorySegment.NULL,
                        nextX,
                        nextY,
                        0,
                        0,
                        MoveFlags,
                    ) as Int
                    lastX = nextX
                    lastY = nextY
                }
                Thread.sleep(MOVE_POLL_MS)
            }
        }
    }

    override fun move() = Unit

    override fun startResize(edge: PipEdge) {
        if (!active) return
        val handle = window.windowHandle
        val native = NativePip ?: return
        if (handle == 0L) return
        val session = dragSession.incrementAndGet()
        val hwnd = MemorySegment.ofAddress(handle)
        val startPos = readCursorPos(native) ?: return
        val startRect = readWindowRect(native, hwnd) ?: return
        val primaryVk = if (isMouseButtonSwapped(native)) VK_RBUTTON else VK_LBUTTON
        val scale = window.graphicsConfiguration.defaultTransform.scaleX.toFloat().coerceAtLeast(1f)
        val monitor = WinUser.MONITORINFO()
        User32.INSTANCE.GetMonitorInfo(User32.INSTANCE.MonitorFromWindow(hwnd(), WinUser.MONITOR_DEFAULTTONEAREST), monitor)
        val screenW = (monitor.rcWork.right - monitor.rcWork.left).coerceAtLeast(320).toFloat()
        val screenH = (monitor.rcWork.bottom - monitor.rcWork.top).coerceAtLeast(240).toFloat()
        val currentRatio = ratio
        val minLongSidePx = PipMinLongSide * scale
        val minWidth = if (currentRatio >= 1f) minLongSidePx else minLongSidePx * currentRatio
        val maxWidth = minOf(screenW, screenH * currentRatio).coerceAtLeast(minWidth)
        val fromW = (startRect.right - startRect.left).toFloat()
        val fromH = (startRect.bottom - startRect.top).toFloat()

        dragExecutor.execute {
            var lastX = startRect.left
            var lastY = startRect.top
            var lastW = startRect.right - startRect.left
            var lastH = startRect.bottom - startRect.top
            while (active && dragSession.get() == session && isKeyDown(native, primaryVk)) {
                val cur = readCursorPos(native) ?: break
                val dx = (cur.x - startPos.x).toFloat()
                val dy = (cur.y - startPos.y).toFloat()

                val widthFromX = fromW + edge.horizontal * dx
                val widthFromY = (fromH + edge.vertical * dy) * currentRatio
                val wanted = when {
                    edge.vertical == 0 -> widthFromX
                    edge.horizontal == 0 -> widthFromY
                    abs(widthFromX - fromW) >= abs(widthFromY - fromW) -> widthFromX
                    else -> widthFromY
                }
                val w = wanted.coerceIn(minWidth, maxWidth)
                val h = w / currentRatio

                val x = when (edge.horizontal) {
                    -1 -> startRect.right - w
                    0 -> startRect.left + (fromW - w) / 2f
                    else -> startRect.left.toFloat()
                }.roundToInt()
                val y = when (edge.vertical) {
                    -1 -> startRect.bottom - h
                    0 -> startRect.top + (fromH - h) / 2f
                    else -> startRect.top.toFloat()
                }.roundToInt()
                val iw = w.roundToInt()
                val ih = h.roundToInt()

                if (x != lastX || y != lastY || iw != lastW || ih != lastH) {
                    native.setWindowPos.invokeExact(
                        hwnd,
                        MemorySegment.NULL,
                        x,
                        y,
                        iw,
                        ih,
                        ResizeFlags,
                    ) as Int
                    lastX = x
                    lastY = y
                    lastW = iw
                    lastH = ih
                }
                Thread.sleep(RESIZE_POLL_MS)
            }
        }
    }

    override fun resize() = Unit

    private fun hwnd() = HWND(Pointer(window.windowHandle))

    private companion object {
        const val PipLongSideDp = 480f
        const val PipMarginDp = 16f
        const val PipMinLongSide = 240f
        const val DefaultAspect = 16f / 9f
        const val MinAspect = 1f / 2.39f
        const val MaxAspect = 2.39f

        const val RepositionFlags = WinUser.SWP_NOZORDER or WinUser.SWP_NOACTIVATE or WinUser.SWP_FRAMECHANGED
        const val MoveFlags = WinUser.SWP_NOSIZE or WinUser.SWP_NOZORDER or WinUser.SWP_NOACTIVATE
        const val ResizeFlags = WinUser.SWP_NOZORDER or WinUser.SWP_NOACTIVATE
        const val WS_EX_TRANSPARENT = 0x00000020
        const val WS_EX_LAYERED = 0x00080000
        const val LWA_ALPHA = 0x00000002
        const val MinOpacity = 0.25f
        const val MinAlphaByte = 64
        const val VK_LBUTTON = 0x01
        const val VK_RBUTTON = 0x02
        const val VK_MENU = 0x12
        const val SM_SWAPBUTTON = 23
        const val MOVE_POLL_MS = 4L
        const val RESIZE_POLL_MS = 6L
        const val ALT_POLL_MS = 40L

        private data class IntPoint(val x: Int, val y: Int)
        private data class IntRect(val left: Int, val top: Int, val right: Int, val bottom: Int)

        private class NativePipHandles(
            val getCursorPos: MethodHandle,
            val getWindowRect: MethodHandle,
            val setWindowPos: MethodHandle,
            val getAsyncKeyState: MethodHandle,
            val getSystemMetrics: MethodHandle,
            val setLayeredWindowAttributes: MethodHandle,
        )

        private val NativePip: NativePipHandles? by lazy {
            runCatching {
                val linker = Linker.nativeLinker()
                val user32 = SymbolLookup.libraryLookup("user32", Arena.global())
                NativePipHandles(
                    getCursorPos = linker.downcallHandle(
                        user32.find("GetCursorPos").orElseThrow(),
                        FunctionDescriptor.of(JAVA_INT, ADDRESS),
                    ),
                    getWindowRect = linker.downcallHandle(
                        user32.find("GetWindowRect").orElseThrow(),
                        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS),
                    ),
                    setWindowPos = linker.downcallHandle(
                        user32.find("SetWindowPos").orElseThrow(),
                        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT),
                    ),
                    getAsyncKeyState = linker.downcallHandle(
                        user32.find("GetAsyncKeyState").orElseThrow(),
                        FunctionDescriptor.of(JAVA_SHORT, JAVA_INT),
                    ),
                    getSystemMetrics = linker.downcallHandle(
                        user32.find("GetSystemMetrics").orElseThrow(),
                        FunctionDescriptor.of(JAVA_INT, JAVA_INT),
                    ),
                    setLayeredWindowAttributes = linker.downcallHandle(
                        user32.find("SetLayeredWindowAttributes").orElseThrow(),
                        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_BYTE, JAVA_INT),
                    ),
                )
            }.getOrNull()
        }

        private fun readCursorPos(native: NativePipHandles): IntPoint? = Arena.ofConfined().use { local ->
            val pt = local.allocate(8L, 4L)
            if ((native.getCursorPos.invokeExact(pt) as Int) == 0) return null
            IntPoint(pt.get(JAVA_INT, 0L), pt.get(JAVA_INT, 4L))
        }

        private fun readWindowRect(native: NativePipHandles, hwnd: MemorySegment): IntRect? = Arena.ofConfined().use { local ->
            val rc = local.allocate(16L, 4L)
            if ((native.getWindowRect.invokeExact(hwnd, rc) as Int) == 0) return null
            IntRect(
                left = rc.get(JAVA_INT, 0L),
                top = rc.get(JAVA_INT, 4L),
                right = rc.get(JAVA_INT, 8L),
                bottom = rc.get(JAVA_INT, 12L),
            )
        }

        private fun isKeyDown(native: NativePipHandles, vk: Int): Boolean =
            ((native.getAsyncKeyState.invokeExact(vk) as Short).toInt() and 0x8000) != 0

        private fun isMouseButtonSwapped(native: NativePipHandles): Boolean =
            (native.getSystemMetrics.invokeExact(SM_SWAPBUTTON) as Int) != 0
    }
}
