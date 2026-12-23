package dev.bilby.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.awt.ComposeWindow
import dev.bilby.BiliLog
import dev.bilby.player.AudioPlaybackUiState
import dev.bilby.player.DesktopPlaybackHost
import kotlinx.coroutines.delay
import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_CHAR
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED
import java.lang.foreign.ValueLayout.JAVA_SHORT
import java.lang.foreign.ValueLayout.JAVA_SHORT_UNALIGNED
import java.lang.invoke.MethodHandle
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities

/**
 * Windows 任务栏缩略图悬停媒体控制工具栏(`ITaskbarList3` Thumbnail Toolbar)。
 *
 * 鼠标悬停在任务栏 Bilby 图标预览缩略图上时,底部展示「上一条 / 播放或暂停 / 下一条」三个原生控制按钮:
 * - 未加载媒体时自动隐藏(`THBF_HIDDEN`),不占用预览空间;
 * - 队列首尾自动置灰对应切换键(`THBF_DISABLED`);
 * - 监听 `TaskbarButtonCreated` 消息,Explorer 重启后自动重建按钮并恢复状态。
 *
 * 全程经 JDK FFM 调 `ole32`/`user32`/`gdi32` 与 COM vtable,在单条 STA 守护线程上串行执行。
 */
@Composable
internal fun WindowsTaskbarControlsEffect(
    window: ComposeWindow,
    playback: DesktopPlaybackHost,
) {
    if (!isWindowsTaskbarOs) return
    val bridge = remember(playback) { WindowsTaskbarBridge(playback) }
    LaunchedEffect(window, bridge) {
        while (window.windowHandle == 0L) delay(16)
        bridge.attach(window.windowHandle)
    }
    LaunchedEffect(playback, bridge) {
        playback.state.collect { state ->
            bridge.sync(state)
        }
    }
    DisposableEffect(bridge) {
        onDispose { bridge.close() }
    }
}

/** 供 [WindowsCaption] 的 `frameProc` 转发 `WM_COMMAND (THBN_CLICKED)` 与 `TaskbarButtonCreated`。 */
internal object WindowsTaskbarControls {
    private val bridges = ConcurrentHashMap<Long, WindowsTaskbarBridge>()

    val taskbarButtonCreatedMessage: Int by lazy {
        if (!isWindowsTaskbarOs) return@lazy 0
        val native = TaskbarNative ?: return@lazy 0
        runCatching {
            Arena.ofConfined().use { arena ->
                val name = arena.allocateWideString("TaskbarButtonCreated")
                native.registerWindowMessage.invokeExact(name) as Int
            }
        }.getOrDefault(0)
    }

    internal fun register(hwnd: Long, bridge: WindowsTaskbarBridge) {
        if (hwnd != 0L) bridges[hwnd] = bridge
    }

    internal fun unregister(hwnd: Long, bridge: WindowsTaskbarBridge) {
        if (hwnd != 0L) bridges.remove(hwnd, bridge)
    }

    fun onTaskbarButtonCreated(hwnd: Long) {
        bridges[hwnd]?.onTaskbarButtonCreated()
    }

    fun onThumbButtonClicked(hwnd: Long, buttonId: Int): Boolean {
        val bridge = bridges[hwnd] ?: return false
        return bridge.onButtonClicked(buttonId)
    }
}

internal class WindowsTaskbarBridge(private val playback: DesktopPlaybackHost) {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "bilby-taskbar").apply { isDaemon = true }
    }

    private var hwnd: Long = 0L
    private var taskbarList: MemorySegment = MemorySegment.NULL
    private var icons: TaskbarIcons? = null
    private var initialized = false
    private var buttonsAdded = false
    private var closed = false

    private var pendingState: AudioPlaybackUiState? = null
    private var lastSnapshot: ButtonSnapshot? = null

    fun attach(windowHandle: Long) {
        if (windowHandle == 0L) return
        executor.execute {
            if (closed || initialized) return@execute
            hwnd = windowHandle
            WindowsTaskbarControls.register(windowHandle, this)
            runCatching { initOnWorker() }
                .onFailure { BiliLog.w("任务栏缩略图工具栏初始化失败", it) }
            pendingState?.let { latest ->
                runCatching { applyStateOnWorker(latest, force = true) }
                    .onFailure { BiliLog.w("任务栏缩略图工具栏初始状态同步失败", it) }
            }
        }
    }

    fun sync(state: AudioPlaybackUiState) {
        executor.execute {
            if (closed) return@execute
            pendingState = state
            if (!initialized || taskbarList == MemorySegment.NULL) return@execute
            runCatching { applyStateOnWorker(state, force = false) }
                .onFailure { BiliLog.w("任务栏缩略图工具栏状态同步失败", it) }
        }
    }

    fun onTaskbarButtonCreated() {
        executor.execute {
            if (closed || !initialized || taskbarList == MemorySegment.NULL) return@execute
            buttonsAdded = false
            lastSnapshot = null
            val state = pendingState ?: AudioPlaybackUiState()
            runCatching { applyStateOnWorker(state, force = true) }
                .onFailure { BiliLog.w("任务栏重建后恢复缩略图工具栏失败", it) }
        }
    }

    fun onButtonClicked(buttonId: Int): Boolean {
        if (closed) return false
        when (buttonId) {
            BTN_PREV -> SwingUtilities.invokeLater { playback.seekToPrevious() }
            BTN_PLAY_PAUSE -> SwingUtilities.invokeLater {
                if (playback.state.value.isPlaying) playback.pause() else playback.play()
            }
            BTN_NEXT -> SwingUtilities.invokeLater { playback.seekToNext() }
            else -> return false
        }
        return true
    }

    fun close() {
        val latch = CountDownLatch(1)
        runCatching {
            executor.execute {
                try {
                    if (!closed) {
                        closed = true
                        if (hwnd != 0L) {
                            WindowsTaskbarControls.unregister(hwnd, this)
                        }
                        runCatching { releaseOnWorker() }
                            .onFailure { BiliLog.w("任务栏缩略图工具栏释放失败", it) }
                    }
                } finally {
                    latch.countDown()
                }
            }
        }.onFailure { latch.countDown() }
        runCatching { latch.await(2, TimeUnit.SECONDS) }
        executor.shutdown()
    }

    private fun initOnWorker() {
        val native = TaskbarNative ?: return
        val hrInit = native.coInitializeEx.invokeExact(MemorySegment.NULL, COINIT_APARTMENTTHREADED) as Int
        if (hrInit < 0 && hrInit != RPC_E_CHANGED_MODE) return

        Arena.ofConfined().use { local ->
            val clsid = local.taskbarGuid(CLSID_TASKBAR_LIST)
            val iid = local.taskbarGuid(IID_ITASKBAR_LIST_3)
            val outPtr = local.allocate(ADDRESS)
            val hrCreate = native.coCreateInstance.invokeExact(
                clsid,
                MemorySegment.NULL,
                CLSCTX_INPROC_SERVER,
                iid,
                outPtr,
            ) as Int
            if (hrCreate < 0) return
            val ptr = outPtr.get(ADDRESS, 0L)
            if (ptr == MemorySegment.NULL) return

            val hrInitList = taskbarVtableCall(
                ptr,
                SLOT_TASKBAR_HR_INIT,
                FunctionDescriptor.of(JAVA_INT, ADDRESS),
            ).invokeExact(ptr) as Int
            if (hrInitList < 0) {
                releaseTaskbarCom(ptr)
                return
            }

            taskbarList = ptr
            icons = TaskbarIcons.create(native)
            initialized = true
        }
    }

    private fun applyStateOnWorker(state: AudioPlaybackUiState, force: Boolean) {
        val iconSet = icons ?: return
        if (hwnd == 0L || taskbarList == MemorySegment.NULL) return

        val active = state.nowPlaying != null
        val snapshot = ButtonSnapshot(
            active = active,
            isPlaying = state.isPlaying,
            canPrev = active && state.queue?.canPrevious == true,
            canNext = active && state.queue?.canNext == true,
        )
        if (!force && snapshot == lastSnapshot && buttonsAdded) return

        Arena.ofConfined().use { local ->
            val buttons = local.allocate(THUMBBUTTON_SIZE * BUTTON_COUNT, 8L)
            writeButton(
                buffer = buttons,
                index = 0,
                id = BTN_PREV,
                icon = iconSet.prev,
                tooltip = "上一条",
                flags = when {
                    !snapshot.active -> THBF_HIDDEN
                    snapshot.canPrev -> THBF_ENABLED
                    else -> THBF_DISABLED
                },
            )
            writeButton(
                buffer = buttons,
                index = 1,
                id = BTN_PLAY_PAUSE,
                icon = if (snapshot.isPlaying) iconSet.pause else iconSet.play,
                tooltip = if (snapshot.isPlaying) "暂停" else "播放",
                flags = if (snapshot.active) THBF_ENABLED else THBF_HIDDEN,
            )
            writeButton(
                buffer = buttons,
                index = 2,
                id = BTN_NEXT,
                icon = iconSet.next,
                tooltip = "下一条",
                flags = when {
                    !snapshot.active -> THBF_HIDDEN
                    snapshot.canNext -> THBF_ENABLED
                    else -> THBF_DISABLED
                },
            )

            val hwndSeg = MemorySegment.ofAddress(hwnd)
            val descriptor = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS)
            if (!buttonsAdded) {
                val add = taskbarVtableCall(taskbarList, SLOT_TASKBAR_THUMB_BAR_ADD_BUTTONS, descriptor)
                val hr = add.invokeExact(taskbarList, hwndSeg, BUTTON_COUNT, buttons) as Int
                if (hr >= 0) {
                    buttonsAdded = true
                    lastSnapshot = snapshot
                }
            } else {
                val update = taskbarVtableCall(taskbarList, SLOT_TASKBAR_THUMB_BAR_UPDATE_BUTTONS, descriptor)
                val hr = update.invokeExact(taskbarList, hwndSeg, BUTTON_COUNT, buttons) as Int
                if (hr >= 0) {
                    lastSnapshot = snapshot
                }
            }
        }
    }

    private fun writeButton(
        buffer: MemorySegment,
        index: Int,
        id: Int,
        icon: MemorySegment,
        tooltip: String,
        flags: Int,
    ) {
        val base = index.toLong() * THUMBBUTTON_SIZE
        buffer.set(JAVA_INT, base + OFFSET_DW_MASK, THB_ICON or THB_TOOLTIP or THB_FLAGS)
        buffer.set(JAVA_INT, base + OFFSET_I_ID, id)
        buffer.set(JAVA_INT, base + OFFSET_I_BITMAP, 0)
        buffer.set(ADDRESS, base + OFFSET_H_ICON, icon)
        val len = tooltip.length.coerceAtMost(TIP_MAX_CHARS - 1)
        for (i in 0 until len) {
            buffer.set(JAVA_CHAR, base + OFFSET_SZ_TIP + i.toLong() * 2L, tooltip[i])
        }
        buffer.set(JAVA_CHAR, base + OFFSET_SZ_TIP + len.toLong() * 2L, '\u0000')
        buffer.set(JAVA_INT, base + OFFSET_DW_FLAGS, flags)
    }

    private fun releaseOnWorker() {
        val native = TaskbarNative
        icons?.dispose(native)
        icons = null
        if (taskbarList != MemorySegment.NULL) {
            releaseTaskbarCom(taskbarList)
            taskbarList = MemorySegment.NULL
        }
        if (initialized && native != null) {
            native.coUninitialize.invokeExact()
        }
        initialized = false
        buttonsAdded = false
    }

    private data class ButtonSnapshot(
        val active: Boolean,
        val isPlaying: Boolean,
        val canPrev: Boolean,
        val canNext: Boolean,
    )
}

private class TaskbarIcons(
    val prev: MemorySegment,
    val play: MemorySegment,
    val pause: MemorySegment,
    val next: MemorySegment,
) {
    fun dispose(native: TaskbarWin32?) {
        if (native == null) return
        listOf(prev, play, pause, next).forEach { hicon ->
            if (hicon != MemorySegment.NULL) {
                runCatching { native.destroyIcon.invokeExact(hicon) as Int }
            }
        }
    }

    companion object {
        private const val ICON_SIZE = 32

        fun create(native: TaskbarWin32): TaskbarIcons? {
            val prev = buildIcon(native, drawPrevious())
            val play = buildIcon(native, drawPlay())
            val pause = buildIcon(native, drawPause())
            val next = buildIcon(native, drawNext())
            if (prev == MemorySegment.NULL || play == MemorySegment.NULL || pause == MemorySegment.NULL || next == MemorySegment.NULL) {
                listOf(prev, play, pause, next).forEach {
                    if (it != MemorySegment.NULL) runCatching { native.destroyIcon.invokeExact(it) as Int }
                }
                return null
            }
            return TaskbarIcons(prev = prev, play = play, pause = pause, next = next)
        }

        private fun newCanvas(): Pair<BufferedImage, java.awt.Graphics2D> {
            val img = BufferedImage(ICON_SIZE, ICON_SIZE, BufferedImage.TYPE_INT_ARGB)
            val g = img.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            return img to g
        }

        private fun fillWithContrastStroke(g: java.awt.Graphics2D, shape: java.awt.Shape) {
            // 极轻暗轮廓保证在浅色与深色 Windows 任务栏预览上均有清晰辨识度。
            g.color = Color(0, 0, 0, 115)
            g.stroke = BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.draw(shape)
            g.color = Color(255, 255, 255, 245)
            g.fill(shape)
        }

        private fun drawPrevious(): BufferedImage {
            val (img, g) = newCanvas()
            val bar = RoundRectangle2D.Float(7.5f, 8.0f, 3.0f, 16.0f, 1.4f, 1.4f)
            val tri = Path2D.Float().apply {
                moveTo(23.5f, 8.2f)
                lineTo(12.2f, 16.0f)
                lineTo(23.5f, 23.8f)
                closePath()
            }
            fillWithContrastStroke(g, bar)
            fillWithContrastStroke(g, tri)
            g.dispose()
            return img
        }

        private fun drawPlay(): BufferedImage {
            val (img, g) = newCanvas()
            val tri = Path2D.Float().apply {
                moveTo(10.5f, 7.5f)
                lineTo(24.5f, 16.0f)
                lineTo(10.5f, 24.5f)
                closePath()
            }
            fillWithContrastStroke(g, tri)
            g.dispose()
            return img
        }

        private fun drawPause(): BufferedImage {
            val (img, g) = newCanvas()
            val left = RoundRectangle2D.Float(9.0f, 7.8f, 4.4f, 16.4f, 1.8f, 1.8f)
            val right = RoundRectangle2D.Float(18.6f, 7.8f, 4.4f, 16.4f, 1.8f, 1.8f)
            fillWithContrastStroke(g, left)
            fillWithContrastStroke(g, right)
            g.dispose()
            return img
        }

        private fun drawNext(): BufferedImage {
            val (img, g) = newCanvas()
            val tri = Path2D.Float().apply {
                moveTo(8.5f, 8.2f)
                lineTo(19.8f, 16.0f)
                lineTo(8.5f, 23.8f)
                closePath()
            }
            val bar = RoundRectangle2D.Float(21.5f, 8.0f, 3.0f, 16.0f, 1.4f, 1.4f)
            fillWithContrastStroke(g, tri)
            fillWithContrastStroke(g, bar)
            g.dispose()
            return img
        }

        private fun buildIcon(native: TaskbarWin32, image: BufferedImage): MemorySegment {
            val w = image.width
            val h = image.height
            val pixels = IntArray(w * h)
            image.getRGB(0, 0, w, h, pixels, 0, w)

            return Arena.ofConfined().use { local ->
                // BITMAPINFOHEADER (40 bytes), top-down 32-bit BGRA
                val bmi = local.allocate(40L, 4L)
                bmi.set(JAVA_INT, 0L, 40)
                bmi.set(JAVA_INT, 4L, w)
                bmi.set(JAVA_INT, 8L, -h)
                bmi.set(JAVA_SHORT, 12L, 1.toShort())
                bmi.set(JAVA_SHORT, 14L, 32.toShort())
                bmi.set(JAVA_INT, 16L, 0) // BI_RGB

                val outBits = local.allocate(ADDRESS)
                val hbmColor = native.createDibSection.invokeExact(
                    MemorySegment.NULL,
                    bmi,
                    0,
                    outBits,
                    MemorySegment.NULL,
                    0,
                ) as MemorySegment
                if (hbmColor == MemorySegment.NULL) return@use MemorySegment.NULL

                var hbmMask = MemorySegment.NULL
                try {
                    val bitsPtr = outBits.get(ADDRESS, 0L)
                    if (bitsPtr == MemorySegment.NULL) return@use MemorySegment.NULL
                    MemorySegment.copy(pixels, 0, bitsPtr.reinterpret(pixels.size.toLong() * 4L), JAVA_INT, 0L, pixels.size)

                    hbmMask = native.createBitmap.invokeExact(w, h, 1, 1, MemorySegment.NULL) as MemorySegment
                    if (hbmMask == MemorySegment.NULL) return@use MemorySegment.NULL

                    // ICONINFO (32 bytes on 64-bit Windows)
                    val iconInfo = local.allocate(32L, 8L)
                    iconInfo.set(JAVA_INT, 0L, 1) // fIcon = TRUE
                    iconInfo.set(JAVA_INT, 4L, 0)
                    iconInfo.set(JAVA_INT, 8L, 0)
                    iconInfo.set(ADDRESS, 16L, hbmMask)
                    iconInfo.set(ADDRESS, 24L, hbmColor)

                    native.createIconIndirect.invokeExact(iconInfo) as MemorySegment
                } finally {
                    if (hbmMask != MemorySegment.NULL) native.deleteObject.invokeExact(hbmMask) as Int
                    native.deleteObject.invokeExact(hbmColor) as Int
                }
            }
        }
    }
}

private class TaskbarWin32(
    val coInitializeEx: MethodHandle,
    val coUninitialize: MethodHandle,
    val coCreateInstance: MethodHandle,
    val registerWindowMessage: MethodHandle,
    val createIconIndirect: MethodHandle,
    val destroyIcon: MethodHandle,
    val createDibSection: MethodHandle,
    val createBitmap: MethodHandle,
    val deleteObject: MethodHandle,
)

private val TaskbarNative: TaskbarWin32? by lazy {
    runCatching {
        val linker = Linker.nativeLinker()
        val ole32 = SymbolLookup.libraryLookup("ole32", Arena.global())
        val user32 = SymbolLookup.libraryLookup("user32", Arena.global())
        val gdi32 = SymbolLookup.libraryLookup("gdi32", Arena.global())
        TaskbarWin32(
            coInitializeEx = linker.downcallHandle(
                ole32.find("CoInitializeEx").orElseThrow(),
                FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT),
            ),
            coUninitialize = linker.downcallHandle(
                ole32.find("CoUninitialize").orElseThrow(),
                FunctionDescriptor.ofVoid(),
            ),
            coCreateInstance = linker.downcallHandle(
                ole32.find("CoCreateInstance").orElseThrow(),
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS),
            ),
            registerWindowMessage = linker.downcallHandle(
                user32.find("RegisterWindowMessageW").orElseThrow(),
                FunctionDescriptor.of(JAVA_INT, ADDRESS),
            ),
            createIconIndirect = linker.downcallHandle(
                user32.find("CreateIconIndirect").orElseThrow(),
                FunctionDescriptor.of(ADDRESS, ADDRESS),
            ),
            destroyIcon = linker.downcallHandle(
                user32.find("DestroyIcon").orElseThrow(),
                FunctionDescriptor.of(JAVA_INT, ADDRESS),
            ),
            createDibSection = linker.downcallHandle(
                gdi32.find("CreateDIBSection").orElseThrow(),
                FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS, JAVA_INT),
            ),
            createBitmap = linker.downcallHandle(
                gdi32.find("CreateBitmap").orElseThrow(),
                FunctionDescriptor.of(ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS),
            ),
            deleteObject = linker.downcallHandle(
                gdi32.find("DeleteObject").orElseThrow(),
                FunctionDescriptor.of(JAVA_INT, ADDRESS),
            ),
        )
    }.onFailure { BiliLog.w("加载任务栏缩略图原生库失败,任务栏媒体控制已停用", it) }.getOrNull()
}

private fun taskbarVtableCall(instance: MemorySegment, slot: Int, descriptor: FunctionDescriptor): MethodHandle {
    val obj = instance.reinterpret(ADDRESS.byteSize())
    val vtbl = obj.get(ADDRESS, 0L).reinterpret(ADDRESS.byteSize() * (slot + 1).toLong())
    val fnPtr = vtbl.getAtIndex(ADDRESS, slot.toLong())
    return Linker.nativeLinker().downcallHandle(fnPtr, descriptor)
}

private fun releaseTaskbarCom(instance: MemorySegment) {
    if (instance == MemorySegment.NULL) return
    val release = taskbarVtableCall(instance, SLOT_TASKBAR_RELEASE, FunctionDescriptor.of(JAVA_INT, ADDRESS))
    release.invokeExact(instance) as Int
}

private fun Arena.allocateWideString(text: String): MemorySegment {
    val seg = allocate(JAVA_CHAR, (text.length + 1).toLong())
    for (i in text.indices) {
        seg.setAtIndex(JAVA_CHAR, i.toLong(), text[i])
    }
    seg.setAtIndex(JAVA_CHAR, text.length.toLong(), '\u0000')
    return seg
}

private fun Arena.taskbarGuid(spec: String): MemorySegment {
    val uuid = UUID.fromString(spec)
    val msb = uuid.mostSignificantBits
    val lsb = uuid.leastSignificantBits
    val seg = allocate(16L)
    seg.set(JAVA_INT_UNALIGNED, 0L, (msb ushr 32).toInt())
    seg.set(JAVA_SHORT_UNALIGNED, 4L, ((msb ushr 16) and 0xFFFF).toShort())
    seg.set(JAVA_SHORT_UNALIGNED, 6L, (msb and 0xFFFF).toShort())
    for (i in 0 until 8) {
        seg.set(JAVA_BYTE, 8L + i, ((lsb ushr (56 - i * 8)) and 0xFF).toByte())
    }
    return seg
}

private val isWindowsTaskbarOs: Boolean =
    System.getProperty("os.name").orEmpty().contains("Windows", ignoreCase = true)

private const val CLSID_TASKBAR_LIST = "56fdf344-fd6d-11d0-958a-006097c9a090"
private const val IID_ITASKBAR_LIST_3 = "ea1afb91-9e28-4b86-90e9-9e9f8a5eefaf"

private const val COINIT_APARTMENTTHREADED = 0x2
private const val CLSCTX_INPROC_SERVER = 0x1
private const val RPC_E_CHANGED_MODE = -0x7ffefefA // 0x80010106

// 槽位对照 Windows SDK 10.0.26100.0 (ShObjIdl_core.h ITaskbarList3) 逐项核对
private const val SLOT_TASKBAR_RELEASE = 2
private const val SLOT_TASKBAR_HR_INIT = 3
private const val SLOT_TASKBAR_THUMB_BAR_ADD_BUTTONS = 15
private const val SLOT_TASKBAR_THUMB_BAR_UPDATE_BUTTONS = 16

private const val BUTTON_COUNT = 3
private const val BTN_PREV = 1001
private const val BTN_PLAY_PAUSE = 1002
private const val BTN_NEXT = 1003

private const val THB_ICON = 0x2
private const val THB_TOOLTIP = 0x4
private const val THB_FLAGS = 0x8

private const val THBF_ENABLED = 0x0
private const val THBF_DISABLED = 0x1
private const val THBF_HIDDEN = 0x8

// THUMBBUTTON (#include <pshpack8.h>, 64-bit Windows): 552 bytes
private const val THUMBBUTTON_SIZE = 552L
private const val OFFSET_DW_MASK = 0L
private const val OFFSET_I_ID = 4L
private const val OFFSET_I_BITMAP = 8L
private const val OFFSET_H_ICON = 16L
private const val OFFSET_SZ_TIP = 24L
private const val TIP_MAX_CHARS = 260
private const val OFFSET_DW_FLAGS = 544L
