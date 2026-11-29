package dev.bilby.player

import dev.bilby.BiliLog
import dev.bilby.data.AudioNormalizationMode
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_FLOAT_UNALIGNED
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.foreign.ValueLayout.JAVA_LONG_UNALIGNED
import java.lang.foreign.ValueLayout.JAVA_SHORT_UNALIGNED
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 桌面端实时音频增强配置快照，由 [DesktopPlaybackHost] 发布并在 WASAPI 渲染回调线程上无锁读取。
 */
internal data class DesktopAudioEnhanceConfig(
    val volumeBoost: Float = 1f,
    val normalization: AudioNormalizationMode = AudioNormalizationMode.Off,
    val loudnessGainDb: Double = 0.0,
    val denoise: Boolean = false,
)

internal enum class WasapiSampleEncoding {
    FLOAT32,
    PCM16,
    PCM24,
    PCM32,
    UNSUPPORTED,
}

internal data class WasapiAudioFormat(
    val sampleRate: Int,
    val channelCount: Int,
    val bitsPerSample: Int,
    val blockAlign: Int,
    val encoding: WasapiSampleEncoding,
) {
    val isProcessable: Boolean
        get() = encoding != WasapiSampleEncoding.UNSUPPORTED &&
            sampleRate >= 8_000 &&
            channelCount in 1..8 &&
            blockAlign == channelCount * (bitsPerSample / 8)
}

/**
 * 桌面端 WASAPI 音频后处理挂接层（纯文档化 Win32 COM + JDK 25 FFM，零二进制补丁、零 `mediamp` 修改）。
 *
 * `mediamp 0.5.3` 自带的 FFmpeg `avfilter-11.dll` 仅启用 `aresample`/`anull` 等 8 个基础滤镜，
 * 不含 `afftdn`/`dynaudnorm`/`alimiter`；同时 `libmpv` 的 `ao=pcm` 硬编码 `ao->untimed = true` 且
 * `reset`/`set_pause` 为空操作，无法用于音画同步回放。
 *
 * 本类在首次创建 `DesktopPlayer` 前通过标准进程内 COM 注册（`ole32!CoRegisterClassObject` 注册
 * `CLSID_MMDeviceEnumerator` + `MMDevApi!DllGetClassObject` 获取系统原厂工厂），以透明代理链
 * `IMMDeviceEnumerator -> IMMDevice -> IAudioClient -> IAudioRenderClient` 保留 `libmpv` 原生
 * `ao=wasapi` 事件驱动时钟、倍速（`scaletempo2`）、低延迟暂停/seek、默认输出设备热切换与
 * `ISimpleAudioVolume`（0..100% 音量），并在 `IAudioRenderClient::ReleaseBuffer` 提交硬件缓冲前的
 * 原地窗口直接驱动跨平台 [AudioEnhanceEngine]（80 Hz HPF + 1024 点 $\sqrt{\text{Hann}}$ OLA STFT 降噪与
 * 窄带哨声/齿音抑制 + EBU R128 + 后置包络 DRC + 100%~200% 平滑斜坡增益 + C1 软限幅）。
 *
 * 线程与内存纪律：
 * - 单条轻量 MTA 守护线程持有进程 MTA 引用计数并完成 `CoRegisterClassObject`，确保跨所有 `ao_wasapi`
 *   MTA 线程直接进程内虚表直调（零跨套间封送）；
 * - 各 COM 接口的 FFM upcall 桩与虚表在进程生命周期内仅分配一次；每个活动 `IAudioRenderClient`
 *   在构造时缓存原厂 `GetBuffer`/`ReleaseBuffer` downcall 句柄并独占自己的 [AudioEnhanceEngine]
 *   与复用草稿数组，音频渲染热路径零堆分配、零锁竞争。
 */
internal object WasapiAudioEnhanceHook {
    private val isWindowsOs: Boolean =
        System.getProperty("os.name").orEmpty().contains("Windows", ignoreCase = true)

    @Volatile
    private var config: DesktopAudioEnhanceConfig = DesktopAudioEnhanceConfig()

    private val trackResetGeneration = AtomicLong(0L)
    private val processedBuffersCount = AtomicLong(0L)
    private val observedBuffersCount = AtomicLong(0L)
    private val clientResetCount = AtomicLong(0L)

    @Volatile
    private var installed = false

    @Volatile
    private var stopLatch: CountDownLatch? = null

    @Volatile
    private var anchorThread: Thread? = null

    private val shutdownHookRegistered = AtomicBoolean(false)
    private val installLock = Any()
    private val loggedAudioError = AtomicBoolean(false)

    val isInstalled: Boolean
        get() = installed

    /** 测试观测指标：被挂接的 `IAudioRenderClient::ReleaseBuffer` 总次数。 */
    internal val observedBuffers: Long
        get() = observedBuffersCount.get()

    /** 测试观测指标：实际经过 [AudioEnhanceEngine] 非直通处理的缓冲次数。 */
    internal val processedBuffers: Long
        get() = processedBuffersCount.get()

    /** 测试观测指标：`IAudioClient::Reset` 被调用的总次数（用于验证 seek/flush 重置）。 */
    internal val clientResets: Long
        get() = clientResetCount.get()

    internal fun resetDiagnosticsForTest() {
        observedBuffersCount.set(0L)
        processedBuffersCount.set(0L)
        clientResetCount.set(0L)
    }

    fun updateConfig(next: DesktopAudioEnhanceConfig) {
        config = next
    }

    /** 切歌/卸载流时请求音频线程在下一次回调前清零 HPF/STFT/DRC 状态。 */
    fun requestEngineReset() {
        trackResetGeneration.incrementAndGet()
    }

    /**
     * 在 `DesktopPlayer` 初始化 `libmpv` 前调用。成功返回 `true`，非 Windows 或 COM 初始化失败返回 `false`
     * （调用方自动退回 mpv `volume-gain` 峰值保护路径）。
     */
    fun ensureInstalled(): Boolean {
        if (!isWindowsOs) return false
        if (installed) return true
        synchronized(installLock) {
            if (installed) return true
            registerJvmShutdownHookOnce()
            val ready = CountDownLatch(1)
            val stop = CountDownLatch(1)
            val success = AtomicBoolean(false)
            val thread = Thread(
                {
                    var comInitialized = false
                    var cookie = 0
                    var createdFactoryId = 0L
                    try {
                        val native = ComNative.load()
                        val hrInit = native.coInitializeEx.invokeExact(MemorySegment.NULL, COINIT_MULTITHREADED) as Int
                        // S_OK (0) or S_FALSE (1) both increment COM apartment refcount and require matching CoUninitialize.
                        if (hrInit == S_OK || hrInit == S_FALSE) {
                            comInitialized = true
                        } else if (hrInit != RPC_E_CHANGED_MODE) {
                            BiliLog.w("WasapiAudioEnhanceHook: CoInitializeEx failed hr=0x%08X".format(hrInit))
                            ready.countDown()
                            return@Thread
                        }

                        val realFactory = obtainRealDeviceEnumeratorFactory(native)
                        if (realFactory == MemorySegment.NULL) {
                            ready.countDown()
                            return@Thread
                        }

                        val created = ComProxies.createClassFactory(realFactory, native)
                        if (created == null) {
                            releaseCom(realFactory)
                            ready.countDown()
                            return@Thread
                        }
                        createdFactoryId = created.first
                        val factoryPtr = created.second
                        val cookieSeg = Arena.ofConfined().use { arena ->
                            val outCookie = arena.allocate(JAVA_INT)
                            val hrReg = native.coRegisterClassObject.invokeExact(
                                ComGuids.CLSID_MMDEVICE_ENUMERATOR,
                                factoryPtr,
                                CLSCTX_INPROC_SERVER,
                                REGCLS_MULTIPLEUSE or REGCLS_AGILE,
                                outCookie,
                            ) as Int
                            if (hrReg < 0) {
                                BiliLog.w("WasapiAudioEnhanceHook: CoRegisterClassObject failed hr=0x%08X".format(hrReg))
                                return@use null
                            }
                            outCookie.get(JAVA_INT, 0L)
                        }
                        if (cookieSeg == null) {
                            ComProxies.disposeFactory(createdFactoryId)
                            createdFactoryId = 0L
                            ready.countDown()
                            return@Thread
                        }

                        cookie = cookieSeg
                        stopLatch = stop
                        installed = true
                        success.set(true)
                        BiliLog.d("WasapiAudioEnhanceHook installed (cookie=$cookie)")
                        ready.countDown()

                        // Keep the process MTA alive until uninstall() / JVM shutdown hook revokes the class object
                        // BEFORE Win32 ExitProcess (otherwise combase.dll DLL_PROCESS_DETACH invokes FFM Release stubs
                        // after HotSpot threads have terminated, deadlocking process exit on Windows 11 ARM64).
                        try {
                            stop.await()
                        } catch (_: InterruptedException) {
                            // Shutdown requested
                        }
                    } catch (t: Throwable) {
                        BiliLog.w("WasapiAudioEnhanceHook installation failed, falling back to mpv volume-gain", t)
                        ready.countDown()
                    } finally {
                        installed = false
                        if (cookie != 0) {
                            runCatching {
                                ComNative.load().coRevokeClassObject.invokeExact(cookie) as Int
                            }
                        }
                        if (createdFactoryId != 0L) {
                            runCatching {
                                ComProxies.disposeFactory(createdFactoryId)
                            }
                        }
                        if (comInitialized) {
                            runCatching {
                                ComNative.load().coUninitialize.invokeExact()
                            }
                        }
                    }
                },
                "bilby-wasapi-com-anchor",
            ).apply {
                isDaemon = true
            }
            anchorThread = thread
            thread.start()
            if (!ready.await(INIT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                BiliLog.w("WasapiAudioEnhanceHook: timed out waiting for COM anchor thread")
            }
            return success.get()
        }
    }

    /**
     * 在 JVM 仍在运行时主动撤销 `CoRegisterClassObject` 并平衡 MTA `CoUninitialize`，
     * 防止进程退出阶段 `combase.dll` 在 Loader Lock 内回调已停止的 JVM FFM upcall 桩导致进程挂死。
     */
    fun uninstall() {
        val threadToJoin: Thread?
        synchronized(installLock) {
            val stop = stopLatch
            threadToJoin = anchorThread
            stopLatch = null
            anchorThread = null
            installed = false
            stop?.countDown()
        }
        if (threadToJoin != null && Thread.currentThread() !== threadToJoin) {
            runCatching {
                threadToJoin.join(SHUTDOWN_JOIN_MILLIS)
            }
        }
    }

    private fun registerJvmShutdownHookOnce() {
        if (!shutdownHookRegistered.compareAndSet(false, true)) return
        runCatching {
            Runtime.getRuntime().addShutdownHook(
                Thread(
                    { uninstall() },
                    "bilby-wasapi-com-shutdown",
                ),
            )
        }
    }

    private fun obtainRealDeviceEnumeratorFactory(native: ComNative): MemorySegment {
        Arena.ofConfined().use { arena ->
            val outFactory = arena.allocate(ADDRESS)
            val hr = native.mmdevDllGetClassObject.invokeExact(
                ComGuids.CLSID_MMDEVICE_ENUMERATOR,
                ComGuids.IID_ICLASS_FACTORY,
                outFactory,
            ) as Int
            if (hr < 0) {
                BiliLog.w("WasapiAudioEnhanceHook: MMDevApi!DllGetClassObject failed hr=0x%08X".format(hr))
                return MemorySegment.NULL
            }
            return outFactory.get(ADDRESS, 0L)
        }
    }

    internal fun currentConfig(): DesktopAudioEnhanceConfig = config

    internal fun currentTrackResetGeneration(): Long = trackResetGeneration.get()

    internal fun recordObservedBuffer() {
        observedBuffersCount.incrementAndGet()
    }

    internal fun recordProcessedBuffer() {
        processedBuffersCount.incrementAndGet()
    }

    internal fun recordClientReset() {
        clientResetCount.incrementAndGet()
    }

    internal fun logAudioErrorOnce(message: String, throwable: Throwable) {
        if (loggedAudioError.compareAndSet(false, true)) {
            BiliLog.w("WasapiAudioEnhanceHook: $message", throwable)
        }
    }

    /**
     * 解析 Windows `WAVEFORMATEX` / `WAVEFORMATEXTENSIBLE` 内存结构（packed 字节对齐，参见 `mmreg.h`）。
     */
    internal fun parseWaveFormat(pFormat: MemorySegment): WasapiAudioFormat? {
        if (pFormat == MemorySegment.NULL || pFormat.address() == 0L) return null
        val header = pFormat.reinterpret(WAVEFORMATEX_SIZE)
        val formatTag = header.get(JAVA_SHORT_UNALIGNED, 0L).toInt() and 0xFFFF
        val channels = header.get(JAVA_SHORT_UNALIGNED, 2L).toInt() and 0xFFFF
        val sampleRate = header.get(JAVA_INT_UNALIGNED, 4L)
        val blockAlign = header.get(JAVA_SHORT_UNALIGNED, 12L).toInt() and 0xFFFF
        val bitsPerSample = header.get(JAVA_SHORT_UNALIGNED, 14L).toInt() and 0xFFFF
        val cbSize = header.get(JAVA_SHORT_UNALIGNED, 16L).toInt() and 0xFFFF

        val encoding = when (formatTag) {
            WAVE_FORMAT_IEEE_FLOAT -> if (bitsPerSample == 32) WasapiSampleEncoding.FLOAT32 else WasapiSampleEncoding.UNSUPPORTED
            WAVE_FORMAT_PCM -> pcmEncodingForBits(bitsPerSample)
            WAVE_FORMAT_EXTENSIBLE -> {
                if (cbSize < WAVEFORMATEXTENSIBLE_EXTRA_SIZE) {
                    WasapiSampleEncoding.UNSUPPORTED
                } else {
                    val ext = pFormat.reinterpret(WAVEFORMATEXTENSIBLE_SIZE)
                    val subFormat = ext.asSlice(24L, 16L)
                    when {
                        guidEquals(subFormat, ComGuids.KSDATAFORMAT_SUBTYPE_IEEE_FLOAT) && bitsPerSample == 32 ->
                            WasapiSampleEncoding.FLOAT32
                        guidEquals(subFormat, ComGuids.KSDATAFORMAT_SUBTYPE_PCM) ->
                            pcmEncodingForBits(bitsPerSample)
                        else -> WasapiSampleEncoding.UNSUPPORTED
                    }
                }
            }
            else -> WasapiSampleEncoding.UNSUPPORTED
        }
        return WasapiAudioFormat(
            sampleRate = sampleRate,
            channelCount = channels,
            bitsPerSample = bitsPerSample,
            blockAlign = blockAlign,
            encoding = encoding,
        )
    }

    private fun pcmEncodingForBits(bitsPerSample: Int): WasapiSampleEncoding = when (bitsPerSample) {
        16 -> WasapiSampleEncoding.PCM16
        24 -> WasapiSampleEncoding.PCM24
        32 -> WasapiSampleEncoding.PCM32
        else -> WasapiSampleEncoding.UNSUPPORTED
    }

    /**
     * 对给定的离堆 WASAPI 渲染缓冲原地执行 [AudioEnhanceEngine] 处理。
     * 返回 `true` 表示已应用增强处理，返回 `false` 表示处于直通模式或不支持格式（零写入）。
     */
    internal fun processWasapiBuffer(
        buffer: MemorySegment,
        frameCount: Int,
        format: WasapiAudioFormat,
        engine: AudioEnhanceEngine,
        config: DesktopAudioEnhanceConfig,
        scratch: AudioRenderScratch,
    ): Boolean {
        if (frameCount <= 0 || !format.isProcessable) return false
        if (
            engine.isBypass(
                volumeBoost = config.volumeBoost,
                normalization = config.normalization,
                loudnessGainDb = config.loudnessGainDb,
                denoise = config.denoise,
            )
        ) {
            return false
        }
        val sampleCount = frameCount * format.channelCount
        when (format.encoding) {
            WasapiSampleEncoding.FLOAT32 -> {
                val floats = scratch.ensureFloats(sampleCount)
                MemorySegment.copy(buffer, JAVA_FLOAT_UNALIGNED, 0L, floats, 0, sampleCount)
                engine.processInterleavedFloat32(
                    samples = floats,
                    frameCount = frameCount,
                    volumeBoost = config.volumeBoost,
                    normalization = config.normalization,
                    loudnessGainDb = config.loudnessGainDb,
                    denoise = config.denoise,
                )
                MemorySegment.copy(floats, 0, buffer, JAVA_FLOAT_UNALIGNED, 0L, sampleCount)
                return true
            }

            WasapiSampleEncoding.PCM16 -> {
                val shorts = scratch.ensureShorts(sampleCount)
                MemorySegment.copy(buffer, JAVA_SHORT_UNALIGNED, 0L, shorts, 0, sampleCount)
                engine.processInterleaved16Bit(
                    samples = shorts,
                    frameCount = frameCount,
                    volumeBoost = config.volumeBoost,
                    normalization = config.normalization,
                    loudnessGainDb = config.loudnessGainDb,
                    denoise = config.denoise,
                )
                MemorySegment.copy(shorts, 0, buffer, JAVA_SHORT_UNALIGNED, 0L, sampleCount)
                return true
            }

            WasapiSampleEncoding.PCM32 -> {
                val ints = scratch.ensureInts(sampleCount)
                val floats = scratch.ensureFloats(sampleCount)
                MemorySegment.copy(buffer, JAVA_INT_UNALIGNED, 0L, ints, 0, sampleCount)
                val invInt32 = 1f / 2147483648f
                for (i in 0 until sampleCount) {
                    floats[i] = ints[i].toFloat() * invInt32
                }
                engine.processInterleavedFloat32(
                    samples = floats,
                    frameCount = frameCount,
                    volumeBoost = config.volumeBoost,
                    normalization = config.normalization,
                    loudnessGainDb = config.loudnessGainDb,
                    denoise = config.denoise,
                )
                for (i in 0 until sampleCount) {
                    val v = floats[i].toDouble().coerceIn(-1.0, 1.0)
                    ints[i] = (v * 2147483647.0).toLong().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
                }
                MemorySegment.copy(ints, 0, buffer, JAVA_INT_UNALIGNED, 0L, sampleCount)
                return true
            }

            WasapiSampleEncoding.PCM24 -> {
                val byteCount = sampleCount * 3
                val bytes = scratch.ensureBytes(byteCount)
                val floats = scratch.ensureFloats(sampleCount)
                MemorySegment.copy(buffer, JAVA_BYTE, 0L, bytes, 0, byteCount)
                val invInt24 = 1f / 8388608f
                var bi = 0
                for (i in 0 until sampleCount) {
                    val b0 = bytes[bi].toInt() and 0xFF
                    val b1 = bytes[bi + 1].toInt() and 0xFF
                    val b2 = bytes[bi + 2].toInt() // signed high byte for sign extension
                    val sample24 = (b2 shl 16) or (b1 shl 8) or b0
                    floats[i] = sample24.toFloat() * invInt24
                    bi += 3
                }
                engine.processInterleavedFloat32(
                    samples = floats,
                    frameCount = frameCount,
                    volumeBoost = config.volumeBoost,
                    normalization = config.normalization,
                    loudnessGainDb = config.loudnessGainDb,
                    denoise = config.denoise,
                )
                bi = 0
                for (i in 0 until sampleCount) {
                    val out24 = (floats[i] * 8388607f).roundToInt().coerceIn(-8388608, 8388607)
                    bytes[bi] = (out24 and 0xFF).toByte()
                    bytes[bi + 1] = ((out24 ushr 8) and 0xFF).toByte()
                    bytes[bi + 2] = ((out24 ushr 16) and 0xFF).toByte()
                    bi += 3
                }
                MemorySegment.copy(bytes, 0, buffer, JAVA_BYTE, 0L, byteCount)
                return true
            }

            WasapiSampleEncoding.UNSUPPORTED -> return false
        }
    }

    private const val COINIT_MULTITHREADED = 0
    private const val CLSCTX_INPROC_SERVER = 1
    private const val REGCLS_MULTIPLEUSE = 1
    private const val REGCLS_AGILE = 0x10
    private const val INIT_TIMEOUT_MILLIS = 3_000L
    private const val SHUTDOWN_JOIN_MILLIS = 2_000L

    private const val WAVE_FORMAT_PCM = 1
    private const val WAVE_FORMAT_IEEE_FLOAT = 3
    private const val WAVE_FORMAT_EXTENSIBLE = 0xFFFE
    private const val WAVEFORMATEX_SIZE = 18L
    private const val WAVEFORMATEXTENSIBLE_EXTRA_SIZE = 22
    private const val WAVEFORMATEXTENSIBLE_SIZE = 40L
}

internal class AudioRenderScratch {
    private var floats = FloatArray(0)
    private var shorts = ShortArray(0)
    private var ints = IntArray(0)
    private var bytes = ByteArray(0)

    fun ensureFloats(size: Int): FloatArray {
        if (floats.size < size) floats = FloatArray(size)
        return floats
    }

    fun ensureShorts(size: Int): ShortArray {
        if (shorts.size < size) shorts = ShortArray(size)
        return shorts
    }

    fun ensureInts(size: Int): IntArray {
        if (ints.size < size) ints = IntArray(size)
        return ints
    }

    fun ensureBytes(size: Int): ByteArray {
        if (bytes.size < size) bytes = ByteArray(size)
        return bytes
    }
}

private class ComNative(
    val coInitializeEx: MethodHandle,
    val coUninitialize: MethodHandle,
    val coRegisterClassObject: MethodHandle,
    val coRevokeClassObject: MethodHandle,
    val coCreateFreeThreadedMarshaler: MethodHandle,
    val mmdevDllGetClassObject: MethodHandle,
) {
    companion object {
        @Volatile
        private var cached: ComNative? = null

        fun load(): ComNative {
            cached?.let { return it }
            synchronized(this) {
                cached?.let { return it }
                val linker = Linker.nativeLinker()
                val ole32 = SymbolLookup.libraryLookup("ole32", Arena.global())
                val mmdev = SymbolLookup.libraryLookup("MMDevApi", Arena.global())
                return ComNative(
                    coInitializeEx = linker.downcallHandle(
                        ole32.find("CoInitializeEx").orElseThrow(),
                        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT),
                    ),
                    coUninitialize = linker.downcallHandle(
                        ole32.find("CoUninitialize").orElseThrow(),
                        FunctionDescriptor.ofVoid(),
                    ),
                    coRegisterClassObject = linker.downcallHandle(
                        ole32.find("CoRegisterClassObject").orElseThrow(),
                        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS),
                    ),
                    coRevokeClassObject = linker.downcallHandle(
                        ole32.find("CoRevokeClassObject").orElseThrow(),
                        FunctionDescriptor.of(JAVA_INT, JAVA_INT),
                    ),
                    coCreateFreeThreadedMarshaler = linker.downcallHandle(
                        ole32.find("CoCreateFreeThreadedMarshaler").orElseThrow(),
                        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS),
                    ),
                    mmdevDllGetClassObject = linker.downcallHandle(
                        mmdev.find("DllGetClassObject").orElseThrow(),
                        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS),
                    ),
                ).also { cached = it }
            }
        }
    }
}

private object ComGuids {
    private val arena = Arena.global()

    val IID_IUNKNOWN: MemorySegment = arena.guid("00000000-0000-0000-c000-000000000046")
    val IID_IAGILE_OBJECT: MemorySegment = arena.guid("94ea2b94-e9cc-49e0-c0ff-ee64ca8f5b90")
    val IID_ICLASS_FACTORY: MemorySegment = arena.guid("00000001-0000-0000-c000-000000000046")
    val IID_IMARSHAL: MemorySegment = arena.guid("00000003-0000-0000-c000-000000000046")

    val CLSID_MMDEVICE_ENUMERATOR: MemorySegment = arena.guid("bcde0395-e52f-467c-8e3d-c4579291692e")
    val IID_IMMDEVICE_ENUMERATOR: MemorySegment = arena.guid("a95664d2-9614-4f35-a746-de8db63617e6")
    val IID_IMMDEVICE_COLLECTION: MemorySegment = arena.guid("0bd7a1be-7a1a-44db-8397-cc5392387b5e")
    val IID_IMMDEVICE: MemorySegment = arena.guid("d666063f-1587-4e43-81f1-b948e807363f")
    val IID_IAUDIO_CLIENT: MemorySegment = arena.guid("1cb9ad4c-dbfa-4c32-b178-c2f568a703b2")
    val IID_IAUDIO_RENDER_CLIENT: MemorySegment = arena.guid("f294acfc-3146-4483-a7bf-addca7c260e2")

    val KSDATAFORMAT_SUBTYPE_PCM: MemorySegment = arena.guid("00000001-0000-0010-8000-00aa00389b71")
    val KSDATAFORMAT_SUBTYPE_IEEE_FLOAT: MemorySegment = arena.guid("00000003-0000-0010-8000-00aa00389b71")

    private fun Arena.guid(spec: String): MemorySegment {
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
}

private fun guidEquals(a: MemorySegment, b: MemorySegment): Boolean {
    if (a == MemorySegment.NULL || b == MemorySegment.NULL) return false
    val a16 = if (a.byteSize() >= 16L) a else a.reinterpret(16L)
    val b16 = if (b.byteSize() >= 16L) b else b.reinterpret(16L)
    return a16.get(JAVA_LONG_UNALIGNED, 0L) == b16.get(JAVA_LONG_UNALIGNED, 0L) &&
        a16.get(JAVA_LONG_UNALIGNED, 8L) == b16.get(JAVA_LONG_UNALIGNED, 8L)
}

private fun vtableCall(instance: MemorySegment, slot: Int, descriptor: FunctionDescriptor): MethodHandle {
    val obj = instance.reinterpret(ADDRESS.byteSize())
    val vtbl = obj.get(ADDRESS, 0L).reinterpret(ADDRESS.byteSize() * (slot + 1).toLong())
    val fnPtr = vtbl.getAtIndex(ADDRESS, slot.toLong())
    return Linker.nativeLinker().downcallHandle(fnPtr, descriptor)
}

private fun releaseCom(instance: MemorySegment) {
    if (instance == MemorySegment.NULL || instance.address() == 0L) return
    val release = vtableCall(instance, SLOT_IUNKNOWN_RELEASE, DESC_IUNKNOWN_RELEASE)
    release.invokeExact(instance) as Int
}

private fun writeOutPointer(ppv: MemorySegment, value: MemorySegment) {
    ppv.reinterpret(ADDRESS.byteSize()).set(ADDRESS, 0L, value)
}

private fun readOutPointer(ppv: MemorySegment): MemorySegment =
    ppv.reinterpret(ADDRESS.byteSize()).get(ADDRESS, 0L)

/**
 * 进程内 COM 透明代理对象注册表与静态虚表集合。
 *
 * 每个 COM 代理对象布局为 16 字节：`[+0x00: vtable*, +0x08: proxyId]`。
 * 所有 FFM upcall 桩只创建一次并绑定在静态方法上，实例释放时只需释放 16 字节 [objectArena]，无桩泄漏。
 */
private object ComProxies {
    private val permanentArena = Arena.global()
    private val linker = Linker.nativeLinker()
    private val lookup = MethodHandles.lookup()

    private val nextId = AtomicLong(1L)
    private val registry = ConcurrentHashMap<Long, ComProxy>()

    private fun register(proxy: ComProxy, vtable: MemorySegment): MemorySegment {
        val id = nextId.getAndIncrement()
        val arena = Arena.ofShared()
        val obj = arena.allocate(16L)
        obj.set(ADDRESS, 0L, vtable)
        obj.set(JAVA_LONG, 8L, id)
        proxy.bind(id, arena, obj)
        registry[id] = proxy
        return obj
    }

    private fun lookupProxy(self: MemorySegment): ComProxy? {
        if (self == MemorySegment.NULL || self.address() == 0L) return null
        val id = self.reinterpret(16L).get(JAVA_LONG, 8L)
        return registry[id]
    }

    private fun upcall(methodName: String, returnType: Class<*>, vararg paramTypes: Class<*>, descriptor: FunctionDescriptor): MemorySegment {
        val mh = lookup.findStatic(ComProxies::class.java, methodName, MethodType.methodType(returnType, paramTypes))
        return linker.upcallStub(mh, descriptor, permanentArena)
    }

    private fun allocateVtable(vararg slots: MemorySegment): MemorySegment {
        val table = permanentArena.allocate(ADDRESS, slots.size.toLong())
        for (i in slots.indices) {
            table.setAtIndex(ADDRESS, i.toLong(), slots[i])
        }
        return table
    }

    // ---- Shared IUnknown stubs ----

    private val stubQueryInterface = upcall(
        "onQueryInterface",
        Int::class.javaPrimitiveType!!,
        MemorySegment::class.java,
        MemorySegment::class.java,
        MemorySegment::class.java,
        descriptor = DESC_IUNKNOWN_QI,
    )
    private val stubAddRef = upcall(
        "onAddRef",
        Int::class.javaPrimitiveType!!,
        MemorySegment::class.java,
        descriptor = DESC_IUNKNOWN_ADDREF,
    )
    private val stubRelease = upcall(
        "onRelease",
        Int::class.javaPrimitiveType!!,
        MemorySegment::class.java,
        descriptor = DESC_IUNKNOWN_RELEASE,
    )

    // ---- IClassFactory vtable (5 slots) ----

    private val classFactoryVtable: MemorySegment by lazy {
        allocateVtable(
            stubQueryInterface,
            stubAddRef,
            stubRelease,
            upcall(
                "onClassFactoryCreateInstance",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                MemorySegment::class.java,
                MemorySegment::class.java,
                MemorySegment::class.java,
                descriptor = DESC_CF_CREATE_INSTANCE,
            ),
            upcall(
                "onClassFactoryLockServer",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                Int::class.javaPrimitiveType!!,
                descriptor = DESC_CF_LOCK_SERVER,
            ),
        )
    }

    // ---- IMMDeviceEnumerator vtable (8 slots) ----

    private val deviceEnumeratorVtable: MemorySegment by lazy {
        allocateVtable(
            stubQueryInterface,
            stubAddRef,
            stubRelease,
            upcall(
                "onEnumAudioEndpoints",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                descriptor = DESC_ENUM_ENDPOINTS,
            ),
            upcall(
                "onGetDefaultAudioEndpoint",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                descriptor = DESC_GET_DEFAULT_ENDPOINT,
            ),
            upcall(
                "onGetDevice",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                MemorySegment::class.java,
                MemorySegment::class.java,
                descriptor = DESC_GET_DEVICE,
            ),
            upcall(
                "onRegisterNotification",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                MemorySegment::class.java,
                descriptor = DESC_REG_NOTIFY,
            ),
            upcall(
                "onUnregisterNotification",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                MemorySegment::class.java,
                descriptor = DESC_UNREG_NOTIFY,
            ),
        )
    }

    // ---- IMMDeviceCollection vtable (5 slots) ----

    private val deviceCollectionVtable: MemorySegment by lazy {
        allocateVtable(
            stubQueryInterface,
            stubAddRef,
            stubRelease,
            upcall(
                "onCollectionGetCount",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                MemorySegment::class.java,
                descriptor = DESC_COLL_GET_COUNT,
            ),
            upcall(
                "onCollectionItem",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                descriptor = DESC_COLL_ITEM,
            ),
        )
    }

    // ---- IMMDevice vtable (7 slots) ----

    private val deviceVtable: MemorySegment by lazy {
        allocateVtable(
            stubQueryInterface,
            stubAddRef,
            stubRelease,
            upcall(
                "onDeviceActivate",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                MemorySegment::class.java,
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                MemorySegment::class.java,
                descriptor = DESC_DEV_ACTIVATE,
            ),
            upcall(
                "onDeviceOpenPropertyStore",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                descriptor = DESC_DEV_OPEN_PROPS,
            ),
            upcall(
                "onDeviceGetId",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                MemorySegment::class.java,
                descriptor = DESC_DEV_GET_ID,
            ),
            upcall(
                "onDeviceGetState",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                MemorySegment::class.java,
                descriptor = DESC_DEV_GET_STATE,
            ),
        )
    }

    // ---- IAudioClient vtable (15 slots) ----

    private val audioClientVtable: MemorySegment by lazy {
        allocateVtable(
            stubQueryInterface,
            stubAddRef,
            stubRelease,
            upcall(
                "onAudioClientInitialize",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                Long::class.javaPrimitiveType!!,
                Long::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                MemorySegment::class.java,
                descriptor = DESC_AC_INITIALIZE,
            ),
            upcall(
                "onAudioClientGetBufferSize",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                MemorySegment::class.java,
                descriptor = DESC_AC_PTR_OUT,
            ),
            upcall(
                "onAudioClientGetStreamLatency",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                MemorySegment::class.java,
                descriptor = DESC_AC_PTR_OUT,
            ),
            upcall(
                "onAudioClientGetCurrentPadding",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                MemorySegment::class.java,
                descriptor = DESC_AC_PTR_OUT,
            ),
            upcall(
                "onAudioClientIsFormatSupported",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                MemorySegment::class.java,
                descriptor = DESC_AC_IS_FORMAT_SUPPORTED,
            ),
            upcall(
                "onAudioClientGetMixFormat",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                MemorySegment::class.java,
                descriptor = DESC_AC_PTR_OUT,
            ),
            upcall(
                "onAudioClientGetDevicePeriod",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                MemorySegment::class.java,
                MemorySegment::class.java,
                descriptor = DESC_AC_GET_DEVICE_PERIOD,
            ),
            upcall(
                "onAudioClientStart",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                descriptor = DESC_AC_NO_ARGS,
            ),
            upcall(
                "onAudioClientStop",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                descriptor = DESC_AC_NO_ARGS,
            ),
            upcall(
                "onAudioClientReset",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                descriptor = DESC_AC_NO_ARGS,
            ),
            upcall(
                "onAudioClientSetEventHandle",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                MemorySegment::class.java,
                descriptor = DESC_AC_PTR_OUT,
            ),
            upcall(
                "onAudioClientGetService",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                MemorySegment::class.java,
                MemorySegment::class.java,
                descriptor = DESC_AC_GET_SERVICE,
            ),
        )
    }

    // ---- IAudioRenderClient vtable (5 slots) ----

    private val audioRenderClientVtable: MemorySegment by lazy {
        allocateVtable(
            stubQueryInterface,
            stubAddRef,
            stubRelease,
            upcall(
                "onRenderClientGetBuffer",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                descriptor = DESC_ARC_GET_BUFFER,
            ),
            upcall(
                "onRenderClientReleaseBuffer",
                Int::class.javaPrimitiveType!!,
                MemorySegment::class.java,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                descriptor = DESC_ARC_RELEASE_BUFFER,
            ),
        )
    }

    // ---- Factory helpers ----

    fun createClassFactory(realFactory: MemorySegment, native: ComNative): Pair<Long, MemorySegment>? {
        val proxy = ClassFactoryProxy(realFactory)
        val obj = register(proxy, classFactoryVtable)
        val ftm = Arena.ofConfined().use { arena ->
            val outFtm = arena.allocate(ADDRESS)
            val hr = native.coCreateFreeThreadedMarshaler.invokeExact(obj, outFtm) as Int
            if (hr < 0) {
                BiliLog.w("WasapiAudioEnhanceHook: CoCreateFreeThreadedMarshaler failed hr=0x%08X".format(hr))
                return@use MemorySegment.NULL
            }
            outFtm.get(ADDRESS, 0L)
        }
        if (ftm == MemorySegment.NULL || ftm.address() == 0L) {
            registry.remove(proxy.id)
            proxy.dispose()
            return null
        }
        proxy.attachFreeThreadedMarshaler(ftm)
        return proxy.id to obj
    }

    fun disposeFactory(id: Long) {
        val proxy = registry.remove(id) as? ClassFactoryProxy ?: return
        proxy.disposeMarshalerAndSelf()
    }

    fun wrapDeviceEnumerator(real: MemorySegment): MemorySegment =
        register(DeviceEnumeratorProxy(real), deviceEnumeratorVtable)

    fun wrapDeviceCollection(real: MemorySegment): MemorySegment =
        register(DeviceCollectionProxy(real), deviceCollectionVtable)

    fun wrapDevice(real: MemorySegment): MemorySegment =
        register(DeviceProxy(real), deviceVtable)

    fun wrapAudioClient(real: MemorySegment): MemorySegment =
        register(AudioClientProxy(real), audioClientVtable)

    fun wrapAudioRenderClient(real: MemorySegment, format: WasapiAudioFormat?, clientResetGen: AtomicLong): MemorySegment =
        register(AudioRenderClientProxy(real, format, clientResetGen), audioRenderClientVtable)

    // ---- Static upcall dispatchers ----

    @JvmStatic
    fun onQueryInterface(self: MemorySegment, riid: MemorySegment, ppv: MemorySegment): Int {
        if (ppv == MemorySegment.NULL || ppv.address() == 0L) return E_POINTER
        val proxy = lookupProxy(self) ?: run {
            writeOutPointer(ppv, MemorySegment.NULL)
            return E_NOINTERFACE
        }
        return proxy.queryInterface(self, riid, ppv)
    }

    @JvmStatic
    fun onAddRef(self: MemorySegment): Int =
        lookupProxy(self)?.addRef() ?: 0

    @JvmStatic
    fun onRelease(self: MemorySegment): Int {
        val proxy = lookupProxy(self) ?: return 0
        val remaining = proxy.release()
        if (remaining == 0 && !proxy.immortal) {
            registry.remove(proxy.id)
            proxy.dispose()
        }
        return remaining
    }

    @JvmStatic
    fun onClassFactoryCreateInstance(self: MemorySegment, pUnkOuter: MemorySegment, riid: MemorySegment, ppv: MemorySegment): Int {
        val proxy = lookupProxy(self) as? ClassFactoryProxy ?: return E_UNEXPECTED
        return proxy.createInstance(pUnkOuter, riid, ppv)
    }

    @JvmStatic
    fun onClassFactoryLockServer(self: MemorySegment, fLock: Int): Int {
        val proxy = lookupProxy(self) as? ClassFactoryProxy ?: return E_UNEXPECTED
        return proxy.lockServer(fLock)
    }

    @JvmStatic
    fun onEnumAudioEndpoints(self: MemorySegment, dataFlow: Int, stateMask: Int, ppDevices: MemorySegment): Int {
        val proxy = lookupProxy(self) as? DeviceEnumeratorProxy ?: return E_UNEXPECTED
        return proxy.enumAudioEndpoints(dataFlow, stateMask, ppDevices)
    }

    @JvmStatic
    fun onGetDefaultAudioEndpoint(self: MemorySegment, dataFlow: Int, role: Int, ppEndpoint: MemorySegment): Int {
        val proxy = lookupProxy(self) as? DeviceEnumeratorProxy ?: return E_UNEXPECTED
        return proxy.getDefaultAudioEndpoint(dataFlow, role, ppEndpoint)
    }

    @JvmStatic
    fun onGetDevice(self: MemorySegment, pwstrId: MemorySegment, ppDevice: MemorySegment): Int {
        val proxy = lookupProxy(self) as? DeviceEnumeratorProxy ?: return E_UNEXPECTED
        return proxy.getDevice(pwstrId, ppDevice)
    }

    @JvmStatic
    fun onRegisterNotification(self: MemorySegment, pClient: MemorySegment): Int {
        val proxy = lookupProxy(self) as? DeviceEnumeratorProxy ?: return E_UNEXPECTED
        return proxy.registerNotification(pClient)
    }

    @JvmStatic
    fun onUnregisterNotification(self: MemorySegment, pClient: MemorySegment): Int {
        val proxy = lookupProxy(self) as? DeviceEnumeratorProxy ?: return E_UNEXPECTED
        return proxy.unregisterNotification(pClient)
    }

    @JvmStatic
    fun onCollectionGetCount(self: MemorySegment, pcDevices: MemorySegment): Int {
        val proxy = lookupProxy(self) as? DeviceCollectionProxy ?: return E_UNEXPECTED
        return proxy.getCount(pcDevices)
    }

    @JvmStatic
    fun onCollectionItem(self: MemorySegment, nDevice: Int, ppDevice: MemorySegment): Int {
        val proxy = lookupProxy(self) as? DeviceCollectionProxy ?: return E_UNEXPECTED
        return proxy.item(nDevice, ppDevice)
    }

    @JvmStatic
    fun onDeviceActivate(
        self: MemorySegment,
        iid: MemorySegment,
        dwClsCtx: Int,
        pActivationParams: MemorySegment,
        ppInterface: MemorySegment,
    ): Int {
        val proxy = lookupProxy(self) as? DeviceProxy ?: return E_UNEXPECTED
        return proxy.activate(iid, dwClsCtx, pActivationParams, ppInterface)
    }

    @JvmStatic
    fun onDeviceOpenPropertyStore(self: MemorySegment, stgmAccess: Int, ppProperties: MemorySegment): Int {
        val proxy = lookupProxy(self) as? DeviceProxy ?: return E_UNEXPECTED
        return proxy.openPropertyStore(stgmAccess, ppProperties)
    }

    @JvmStatic
    fun onDeviceGetId(self: MemorySegment, ppstrId: MemorySegment): Int {
        val proxy = lookupProxy(self) as? DeviceProxy ?: return E_UNEXPECTED
        return proxy.getId(ppstrId)
    }

    @JvmStatic
    fun onDeviceGetState(self: MemorySegment, pdwState: MemorySegment): Int {
        val proxy = lookupProxy(self) as? DeviceProxy ?: return E_UNEXPECTED
        return proxy.getState(pdwState)
    }

    @JvmStatic
    fun onAudioClientInitialize(
        self: MemorySegment,
        shareMode: Int,
        streamFlags: Int,
        hnsBufferDuration: Long,
        hnsPeriodicity: Long,
        pFormat: MemorySegment,
        audioSessionGuid: MemorySegment,
    ): Int {
        val proxy = lookupProxy(self) as? AudioClientProxy ?: return E_UNEXPECTED
        return proxy.initialize(shareMode, streamFlags, hnsBufferDuration, hnsPeriodicity, pFormat, audioSessionGuid)
    }

    @JvmStatic
    fun onAudioClientGetBufferSize(self: MemorySegment, out: MemorySegment): Int =
        (lookupProxy(self) as? AudioClientProxy)?.getBufferSize(out) ?: E_UNEXPECTED

    @JvmStatic
    fun onAudioClientGetStreamLatency(self: MemorySegment, out: MemorySegment): Int =
        (lookupProxy(self) as? AudioClientProxy)?.getStreamLatency(out) ?: E_UNEXPECTED

    @JvmStatic
    fun onAudioClientGetCurrentPadding(self: MemorySegment, out: MemorySegment): Int =
        (lookupProxy(self) as? AudioClientProxy)?.getCurrentPadding(out) ?: E_UNEXPECTED

    @JvmStatic
    fun onAudioClientIsFormatSupported(self: MemorySegment, shareMode: Int, pFormat: MemorySegment, ppClosest: MemorySegment): Int =
        (lookupProxy(self) as? AudioClientProxy)?.isFormatSupported(shareMode, pFormat, ppClosest) ?: E_UNEXPECTED

    @JvmStatic
    fun onAudioClientGetMixFormat(self: MemorySegment, out: MemorySegment): Int =
        (lookupProxy(self) as? AudioClientProxy)?.getMixFormat(out) ?: E_UNEXPECTED

    @JvmStatic
    fun onAudioClientGetDevicePeriod(self: MemorySegment, outDefault: MemorySegment, outMin: MemorySegment): Int =
        (lookupProxy(self) as? AudioClientProxy)?.getDevicePeriod(outDefault, outMin) ?: E_UNEXPECTED

    @JvmStatic
    fun onAudioClientStart(self: MemorySegment): Int =
        (lookupProxy(self) as? AudioClientProxy)?.start() ?: E_UNEXPECTED

    @JvmStatic
    fun onAudioClientStop(self: MemorySegment): Int =
        (lookupProxy(self) as? AudioClientProxy)?.stop() ?: E_UNEXPECTED

    @JvmStatic
    fun onAudioClientReset(self: MemorySegment): Int =
        (lookupProxy(self) as? AudioClientProxy)?.reset() ?: E_UNEXPECTED

    @JvmStatic
    fun onAudioClientSetEventHandle(self: MemorySegment, handle: MemorySegment): Int =
        (lookupProxy(self) as? AudioClientProxy)?.setEventHandle(handle) ?: E_UNEXPECTED

    @JvmStatic
    fun onAudioClientGetService(self: MemorySegment, riid: MemorySegment, ppv: MemorySegment): Int =
        (lookupProxy(self) as? AudioClientProxy)?.getService(riid, ppv) ?: E_UNEXPECTED

    @JvmStatic
    fun onRenderClientGetBuffer(self: MemorySegment, numFramesRequested: Int, ppData: MemorySegment): Int =
        (lookupProxy(self) as? AudioRenderClientProxy)?.getBuffer(numFramesRequested, ppData) ?: E_UNEXPECTED

    @JvmStatic
    fun onRenderClientReleaseBuffer(self: MemorySegment, numFramesWritten: Int, dwFlags: Int): Int =
        (lookupProxy(self) as? AudioRenderClientProxy)?.releaseBuffer(numFramesWritten, dwFlags) ?: E_UNEXPECTED
}

private abstract class ComProxy(
    protected val real: MemorySegment,
    private val primaryIid: MemorySegment,
    val immortal: Boolean = false,
) {
    private val refCount = AtomicInteger(1)
    var id: Long = 0L
        private set
    private var arena: Arena? = null
    private var nativeSelf: MemorySegment = MemorySegment.NULL

    fun bind(id: Long, arena: Arena, self: MemorySegment) {
        this.id = id
        this.arena = arena
        this.nativeSelf = self
    }

    open fun queryInterface(self: MemorySegment, riid: MemorySegment, ppv: MemorySegment): Int {
        if (
            guidEquals(riid, ComGuids.IID_IUNKNOWN) ||
            guidEquals(riid, primaryIid) ||
            guidEquals(riid, ComGuids.IID_IAGILE_OBJECT)
        ) {
            addRef()
            writeOutPointer(ppv, self)
            return S_OK
        }
        writeOutPointer(ppv, MemorySegment.NULL)
        return E_NOINTERFACE
    }

    fun addRef(): Int = refCount.incrementAndGet()

    fun release(): Int {
        val next = refCount.decrementAndGet()
        return if (next < 0) 0 else next
    }

    fun dispose() {
        runCatching { releaseCom(real) }
        runCatching { arena?.close() }
        arena = null
        nativeSelf = MemorySegment.NULL
    }
}

private class ClassFactoryProxy(real: MemorySegment) : ComProxy(real, ComGuids.IID_ICLASS_FACTORY, immortal = true) {
    private val realCreateInstance = vtableCall(real, 3, DESC_CF_CREATE_INSTANCE)
    private val realLockServer = vtableCall(real, 4, DESC_CF_LOCK_SERVER)

    @Volatile
    private var ftm: MemorySegment = MemorySegment.NULL

    @Volatile
    private var ftmQueryInterface: MethodHandle? = null

    fun attachFreeThreadedMarshaler(marshaler: MemorySegment) {
        ftm = marshaler
        ftmQueryInterface = vtableCall(marshaler, 0, DESC_IUNKNOWN_QI)
    }

    fun disposeMarshalerAndSelf() {
        val marshaler = ftm
        ftm = MemorySegment.NULL
        ftmQueryInterface = null
        if (marshaler != MemorySegment.NULL && marshaler.address() != 0L) {
            runCatching { releaseCom(marshaler) }
        }
        runCatching { releaseCom(real) }
    }

    override fun queryInterface(self: MemorySegment, riid: MemorySegment, ppv: MemorySegment): Int {
        if (guidEquals(riid, ComGuids.IID_IMARSHAL)) {
            val marshaler = ftm
            val qi = ftmQueryInterface
            if (marshaler != MemorySegment.NULL && qi != null) {
                return qi.invokeExact(marshaler, riid, ppv) as Int
            }
        }
        return super.queryInterface(self, riid, ppv)
    }

    fun createInstance(pUnkOuter: MemorySegment, riid: MemorySegment, ppv: MemorySegment): Int {
        if (ppv == MemorySegment.NULL || ppv.address() == 0L) return E_POINTER
        if (pUnkOuter != MemorySegment.NULL && pUnkOuter.address() != 0L) {
            writeOutPointer(ppv, MemorySegment.NULL)
            return CLASS_E_NOAGGREGATION
        }
        val hr = realCreateInstance.invokeExact(real, MemorySegment.NULL, riid, ppv) as Int
        if (hr < 0) return hr
        val realObj = readOutPointer(ppv)
        if (realObj != MemorySegment.NULL && realObj.address() != 0L && guidEquals(riid, ComGuids.IID_IMMDEVICE_ENUMERATOR)) {
            writeOutPointer(ppv, ComProxies.wrapDeviceEnumerator(realObj))
        }
        return hr
    }

    fun lockServer(fLock: Int): Int =
        realLockServer.invokeExact(real, fLock) as Int
}

private class DeviceEnumeratorProxy(real: MemorySegment) : ComProxy(real, ComGuids.IID_IMMDEVICE_ENUMERATOR) {
    private val realEnumEndpoints = vtableCall(real, 3, DESC_ENUM_ENDPOINTS)
    private val realGetDefault = vtableCall(real, 4, DESC_GET_DEFAULT_ENDPOINT)
    private val realGetDevice = vtableCall(real, 5, DESC_GET_DEVICE)
    private val realRegNotify = vtableCall(real, 6, DESC_REG_NOTIFY)
    private val realUnregNotify = vtableCall(real, 7, DESC_UNREG_NOTIFY)

    fun enumAudioEndpoints(dataFlow: Int, stateMask: Int, ppDevices: MemorySegment): Int {
        val hr = realEnumEndpoints.invokeExact(real, dataFlow, stateMask, ppDevices) as Int
        if (hr >= 0 && ppDevices != MemorySegment.NULL && ppDevices.address() != 0L) {
            val realCollection = readOutPointer(ppDevices)
            if (realCollection != MemorySegment.NULL && realCollection.address() != 0L) {
                writeOutPointer(ppDevices, ComProxies.wrapDeviceCollection(realCollection))
            }
        }
        return hr
    }

    fun getDefaultAudioEndpoint(dataFlow: Int, role: Int, ppEndpoint: MemorySegment): Int {
        val hr = realGetDefault.invokeExact(real, dataFlow, role, ppEndpoint) as Int
        if (hr >= 0 && ppEndpoint != MemorySegment.NULL && ppEndpoint.address() != 0L) {
            val realDevice = readOutPointer(ppEndpoint)
            if (realDevice != MemorySegment.NULL && realDevice.address() != 0L) {
                writeOutPointer(ppEndpoint, ComProxies.wrapDevice(realDevice))
            }
        }
        return hr
    }

    fun getDevice(pwstrId: MemorySegment, ppDevice: MemorySegment): Int {
        val hr = realGetDevice.invokeExact(real, pwstrId, ppDevice) as Int
        if (hr >= 0 && ppDevice != MemorySegment.NULL && ppDevice.address() != 0L) {
            val realDevice = readOutPointer(ppDevice)
            if (realDevice != MemorySegment.NULL && realDevice.address() != 0L) {
                writeOutPointer(ppDevice, ComProxies.wrapDevice(realDevice))
            }
        }
        return hr
    }

    fun registerNotification(pClient: MemorySegment): Int =
        realRegNotify.invokeExact(real, pClient) as Int

    fun unregisterNotification(pClient: MemorySegment): Int =
        realUnregNotify.invokeExact(real, pClient) as Int
}

private class DeviceCollectionProxy(real: MemorySegment) : ComProxy(real, ComGuids.IID_IMMDEVICE_COLLECTION) {
    private val realGetCount = vtableCall(real, 3, DESC_COLL_GET_COUNT)
    private val realItem = vtableCall(real, 4, DESC_COLL_ITEM)

    fun getCount(pcDevices: MemorySegment): Int =
        realGetCount.invokeExact(real, pcDevices) as Int

    fun item(nDevice: Int, ppDevice: MemorySegment): Int {
        val hr = realItem.invokeExact(real, nDevice, ppDevice) as Int
        if (hr >= 0 && ppDevice != MemorySegment.NULL && ppDevice.address() != 0L) {
            val realDevice = readOutPointer(ppDevice)
            if (realDevice != MemorySegment.NULL && realDevice.address() != 0L) {
                writeOutPointer(ppDevice, ComProxies.wrapDevice(realDevice))
            }
        }
        return hr
    }
}

private class DeviceProxy(real: MemorySegment) : ComProxy(real, ComGuids.IID_IMMDEVICE) {
    private val realActivate = vtableCall(real, 3, DESC_DEV_ACTIVATE)
    private val realOpenPropertyStore = vtableCall(real, 4, DESC_DEV_OPEN_PROPS)
    private val realGetId = vtableCall(real, 5, DESC_DEV_GET_ID)
    private val realGetState = vtableCall(real, 6, DESC_DEV_GET_STATE)

    fun activate(
        iid: MemorySegment,
        dwClsCtx: Int,
        pActivationParams: MemorySegment,
        ppInterface: MemorySegment,
    ): Int {
        val hr = realActivate.invokeExact(real, iid, dwClsCtx, pActivationParams, ppInterface) as Int
        if (hr >= 0 && ppInterface != MemorySegment.NULL && ppInterface.address() != 0L && guidEquals(iid, ComGuids.IID_IAUDIO_CLIENT)) {
            val realClient = readOutPointer(ppInterface)
            if (realClient != MemorySegment.NULL && realClient.address() != 0L) {
                writeOutPointer(ppInterface, ComProxies.wrapAudioClient(realClient))
            }
        }
        return hr
    }

    fun openPropertyStore(stgmAccess: Int, ppProperties: MemorySegment): Int =
        realOpenPropertyStore.invokeExact(real, stgmAccess, ppProperties) as Int

    fun getId(ppstrId: MemorySegment): Int =
        realGetId.invokeExact(real, ppstrId) as Int

    fun getState(pdwState: MemorySegment): Int =
        realGetState.invokeExact(real, pdwState) as Int
}

private class AudioClientProxy(real: MemorySegment) : ComProxy(real, ComGuids.IID_IAUDIO_CLIENT) {
    private val realInitialize = vtableCall(real, 3, DESC_AC_INITIALIZE)
    private val realGetBufferSize = vtableCall(real, 4, DESC_AC_PTR_OUT)
    private val realGetStreamLatency = vtableCall(real, 5, DESC_AC_PTR_OUT)
    private val realGetCurrentPadding = vtableCall(real, 6, DESC_AC_PTR_OUT)
    private val realIsFormatSupported = vtableCall(real, 7, DESC_AC_IS_FORMAT_SUPPORTED)
    private val realGetMixFormat = vtableCall(real, 8, DESC_AC_PTR_OUT)
    private val realGetDevicePeriod = vtableCall(real, 9, DESC_AC_GET_DEVICE_PERIOD)
    private val realStart = vtableCall(real, 10, DESC_AC_NO_ARGS)
    private val realStop = vtableCall(real, 11, DESC_AC_NO_ARGS)
    private val realReset = vtableCall(real, 12, DESC_AC_NO_ARGS)
    private val realSetEventHandle = vtableCall(real, 13, DESC_AC_PTR_OUT)
    private val realGetService = vtableCall(real, 14, DESC_AC_GET_SERVICE)

    @Volatile
    private var negotiatedFormat: WasapiAudioFormat? = null
    private val resetGeneration = AtomicLong(0L)

    fun initialize(
        shareMode: Int,
        streamFlags: Int,
        hnsBufferDuration: Long,
        hnsPeriodicity: Long,
        pFormat: MemorySegment,
        audioSessionGuid: MemorySegment,
    ): Int {
        val hr = realInitialize.invokeExact(
            real,
            shareMode,
            streamFlags,
            hnsBufferDuration,
            hnsPeriodicity,
            pFormat,
            audioSessionGuid,
        ) as Int
        if (hr >= 0) {
            negotiatedFormat = runCatching { WasapiAudioEnhanceHook.parseWaveFormat(pFormat) }.getOrNull()
        }
        return hr
    }

    fun getBufferSize(out: MemorySegment): Int = realGetBufferSize.invokeExact(real, out) as Int
    fun getStreamLatency(out: MemorySegment): Int = realGetStreamLatency.invokeExact(real, out) as Int
    fun getCurrentPadding(out: MemorySegment): Int = realGetCurrentPadding.invokeExact(real, out) as Int

    fun isFormatSupported(shareMode: Int, pFormat: MemorySegment, ppClosest: MemorySegment): Int =
        realIsFormatSupported.invokeExact(real, shareMode, pFormat, ppClosest) as Int

    fun getMixFormat(out: MemorySegment): Int = realGetMixFormat.invokeExact(real, out) as Int

    fun getDevicePeriod(outDefault: MemorySegment, outMin: MemorySegment): Int =
        realGetDevicePeriod.invokeExact(real, outDefault, outMin) as Int

    fun start(): Int = realStart.invokeExact(real) as Int
    fun stop(): Int = realStop.invokeExact(real) as Int

    fun reset(): Int {
        resetGeneration.incrementAndGet()
        WasapiAudioEnhanceHook.recordClientReset()
        return realReset.invokeExact(real) as Int
    }

    fun setEventHandle(handle: MemorySegment): Int = realSetEventHandle.invokeExact(real, handle) as Int

    fun getService(riid: MemorySegment, ppv: MemorySegment): Int {
        val hr = realGetService.invokeExact(real, riid, ppv) as Int
        if (hr >= 0 && ppv != MemorySegment.NULL && ppv.address() != 0L && guidEquals(riid, ComGuids.IID_IAUDIO_RENDER_CLIENT)) {
            val realRender = readOutPointer(ppv)
            if (realRender != MemorySegment.NULL && realRender.address() != 0L) {
                writeOutPointer(ppv, ComProxies.wrapAudioRenderClient(realRender, negotiatedFormat, resetGeneration))
            }
        }
        return hr
    }
}

private class AudioRenderClientProxy(
    real: MemorySegment,
    private val format: WasapiAudioFormat?,
    private val clientResetGeneration: AtomicLong,
) : ComProxy(real, ComGuids.IID_IAUDIO_RENDER_CLIENT) {
    private val realGetBuffer = vtableCall(real, 3, DESC_ARC_GET_BUFFER)
    private val realReleaseBuffer = vtableCall(real, 4, DESC_ARC_RELEASE_BUFFER)

    private val engine = AudioEnhanceEngine().apply {
        if (format != null && format.isProcessable) {
            configure(format.sampleRate, format.channelCount)
        }
    }
    private val scratch = AudioRenderScratch()

    private var lastBufferPtr: Long = 0L
    private var lastRequestedFrames: Int = 0
    private var observedClientResetGen: Long = clientResetGeneration.get()
    private var observedTrackResetGen: Long = WasapiAudioEnhanceHook.currentTrackResetGeneration()

    fun getBuffer(numFramesRequested: Int, ppData: MemorySegment): Int {
        val hr = realGetBuffer.invokeExact(real, numFramesRequested, ppData) as Int
        if (hr >= 0 && ppData != MemorySegment.NULL && ppData.address() != 0L) {
            lastBufferPtr = readOutPointer(ppData).address()
            lastRequestedFrames = numFramesRequested
        } else {
            lastBufferPtr = 0L
            lastRequestedFrames = 0
        }
        return hr
    }

    fun releaseBuffer(numFramesWritten: Int, dwFlags: Int): Int {
        val bufAddr = lastBufferPtr
        val requested = lastRequestedFrames
        lastBufferPtr = 0L
        lastRequestedFrames = 0

        WasapiAudioEnhanceHook.recordObservedBuffer()
        val fmt = format
        val silent = (dwFlags and AUDCLNT_BUFFERFLAGS_SILENT) != 0
        if (fmt != null && fmt.isProcessable) {
            val curClientGen = clientResetGeneration.get()
            val curTrackGen = WasapiAudioEnhanceHook.currentTrackResetGeneration()
            if (curClientGen != observedClientResetGen || curTrackGen != observedTrackResetGen) {
                engine.resetState()
                observedClientResetGen = curClientGen
                observedTrackResetGen = curTrackGen
            }

            val frames = min(numFramesWritten, requested)
            if (!silent && bufAddr != 0L && frames in 1..MAX_SAFE_FRAMES) {
                try {
                    val byteLength = frames.toLong() * fmt.blockAlign.toLong()
                    val buf = MemorySegment.ofAddress(bufAddr).reinterpret(byteLength)
                    val processed = WasapiAudioEnhanceHook.processWasapiBuffer(
                        buffer = buf,
                        frameCount = frames,
                        format = fmt,
                        engine = engine,
                        config = WasapiAudioEnhanceHook.currentConfig(),
                        scratch = scratch,
                    )
                    if (processed) {
                        WasapiAudioEnhanceHook.recordProcessedBuffer()
                    }
                } catch (t: Throwable) {
                    WasapiAudioEnhanceHook.logAudioErrorOnce("AudioEnhanceEngine processing failed", t)
                }
            }
        }
        return realReleaseBuffer.invokeExact(real, numFramesWritten, dwFlags) as Int
    }

    private companion object {
        const val AUDCLNT_BUFFERFLAGS_SILENT = 0x2
        const val MAX_SAFE_FRAMES = 1_000_000
    }
}

private const val S_OK = 0
private const val S_FALSE = 1
private const val E_NOINTERFACE = -0x7fffbffe // 0x80004002
private const val E_POINTER = -0x7fffbffd // 0x80004003
private const val E_UNEXPECTED = -0x7fff0001 // 0x8000FFFF
private const val CLASS_E_NOAGGREGATION = -0x7ffbfef0 // 0x80040110
private const val RPC_E_CHANGED_MODE = -0x7ffefefa // 0x80010106
private const val SLOT_IUNKNOWN_RELEASE = 2

private val DESC_IUNKNOWN_QI = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS)
private val DESC_IUNKNOWN_ADDREF = FunctionDescriptor.of(JAVA_INT, ADDRESS)
private val DESC_IUNKNOWN_RELEASE = FunctionDescriptor.of(JAVA_INT, ADDRESS)

private val DESC_CF_CREATE_INSTANCE = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS)
private val DESC_CF_LOCK_SERVER = FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT)

private val DESC_ENUM_ENDPOINTS = FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS)
private val DESC_GET_DEFAULT_ENDPOINT = FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS)
private val DESC_GET_DEVICE = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS)
private val DESC_REG_NOTIFY = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS)
private val DESC_UNREG_NOTIFY = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS)

private val DESC_COLL_GET_COUNT = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS)
private val DESC_COLL_ITEM = FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS)

private val DESC_DEV_ACTIVATE = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS)
private val DESC_DEV_OPEN_PROPS = FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS)
private val DESC_DEV_GET_ID = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS)
private val DESC_DEV_GET_STATE = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS)

private val DESC_AC_INITIALIZE = FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, JAVA_LONG, JAVA_LONG, ADDRESS, ADDRESS)
private val DESC_AC_PTR_OUT = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS)
private val DESC_AC_IS_FORMAT_SUPPORTED = FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, ADDRESS)
private val DESC_AC_GET_DEVICE_PERIOD = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS)
private val DESC_AC_NO_ARGS = FunctionDescriptor.of(JAVA_INT, ADDRESS)
private val DESC_AC_GET_SERVICE = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS)

private val DESC_ARC_GET_BUFFER = FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS)
private val DESC_ARC_RELEASE_BUFFER = FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT)
