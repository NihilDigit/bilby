package dev.bilby.player

import dev.bilby.data.AudioNormalizationMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/** 统一音量倍率上限：200%（2.0f）。 */
const val MAX_VOLUME_SCALE = 2f

/**
 * B 站 `/x/player/wbi/playurl?voice_balance=1` 返回的 EBU R128 响度元数据（notes/playurl-volume.md）。
 */
data class PlayVolumeInfo(
    val measuredI: Double,
    val measuredLra: Double = 0.0,
    val measuredTp: Double = 0.0,
    val measuredThreshold: Double = 0.0,
    val targetOffset: Double = 0.0,
    val targetI: Double = DEFAULT_TARGET_LUFS,
    val targetTp: Double = DEFAULT_TARGET_TP,
) {
    /**
     * 服务端对未分析稿件返回哨兵 `0.001`（正值）。真实 EBU R128 综合响度恒为负值，
     * 仅接受 `(-70.0, -0.1)` 区间，避免未分析视频被误衰减 `-14 dB`。
     */
    val isMeasured: Boolean
        get() = measuredI.isFinite() && measuredI < -0.1 && measuredI > -70.0
}

private const val DEFAULT_TARGET_LUFS = -14.0
private const val DEFAULT_TARGET_TP = -1.0
private const val UNANALYZED_SENTINEL = 0.001
private const val MIN_LOUDNESS_GAIN_DB = -12.0
private const val MAX_LOUDNESS_GAIN_DB = 12.0
private const val SOFT_KNEE_START = 0.85f
private const val SOFT_KNEE_SPAN = 0.15f
private const val SOFT_KNEE_HEADROOM = 0.149f

/**
 * 基于 EBU R128 测量值计算跨视频静态响度补偿（单位 dB）。
 *
 * - 未分析稿件（含 `0.001` 哨兵）或无元数据时返回 `0.0`。
 * - [peakLimit] 为真时按 `targetTp - measuredTp` 约束正增益上限，确保在没有末端限幅器时也不削波。
 * - 结果统一钳位在 `[-12.0, +12.0] dB`。
 */
fun computeLoudnessGainDb(
    volume: PlayVolumeInfo?,
    peakLimit: Boolean = true,
): Double {
    if (volume == null || !volume.isMeasured) return 0.0
    val targetI = volume.targetI.takeIf { it.isFinite() && it in -40.0..-1.0 } ?: DEFAULT_TARGET_LUFS
    val targetTp = volume.targetTp.takeIf { it.isFinite() && it in -12.0..0.0 } ?: DEFAULT_TARGET_TP
    var gainDb = targetI - volume.measuredI
    if (
        peakLimit &&
        volume.measuredTp.isFinite() &&
        volume.measuredTp in -70.0..12.0 &&
        abs(volume.measuredTp - UNANALYZED_SENTINEL) > 1e-6
    ) {
        gainDb = min(gainDb, targetTp - volume.measuredTp)
    }
    return gainDb.coerceIn(MIN_LOUDNESS_GAIN_DB, MAX_LOUDNESS_GAIN_DB)
}

/**
 * 将 `1.0..2.0` 的超额音量倍率折算为精确线性振幅分贝增益（`2.0 -> +6.02 dB`）。
 *
 * 桌面端 mpv 的 `volume` 属性采用立方曲线（`volume=200` 等价于 8 倍 / `+18 dB` 振幅），
 * 因此超过 100% 的部分固定让 mpv `volume=100` 并通过 `volume-gain` 施加本函数算出的 dB 增益。
 */
fun volumeBoostDb(volumeScale: Float): Double {
    val clamped = volumeScale.coerceIn(0f, MAX_VOLUME_SCALE)
    if (clamped <= 1f) return 0.0
    return 20.0 * log10(clamped.toDouble())
}

fun dbToLinearGain(db: Double): Float {
    if (!db.isFinite() || abs(db) < 1e-4) return 1f
    return 10.0.pow(db / 20.0).toFloat()
}

/**
 * C1 连续软限幅：`|x| <= 0.85` 保持 100% 线性无失真，超过 `0.85` 用 `tanh` 平滑压进 `(-0.999, 0.999)`，
 * 避免 200% 音量增益或动态抬升后产生刺耳硬削波，同时拦截 NaN/Infinity。
 */
fun softLimitSample(x: Float): Float {
    if (!x.isFinite()) return 0f
    val absX = abs(x)
    if (absX <= SOFT_KNEE_START) return x
    val excess = (absX - SOFT_KNEE_START) / SOFT_KNEE_SPAN
    val limited = SOFT_KNEE_START + SOFT_KNEE_HEADROOM * tanh(excess.toDouble()).toFloat()
    return if (x >= 0f) limited else -limited
}

/**
 * 拼装桌面端 mpv 的 `af` 滤镜链（依赖 mediamp FFmpeg `avfilter` 内置滤镜；缺失时调用方需安全回退）。
 */
fun buildDesktopAudioFilterChain(
    normalization: AudioNormalizationMode,
    denoise: Boolean,
    needsLimiter: Boolean,
): String = buildList {
    if (denoise) {
        add("lavfi=[highpass=f=85,afftdn=nf=-25:tn=1]")
    }
    if (normalization == AudioNormalizationMode.Dynamic) {
        add("lavfi=[dynaudnorm=f=150:g=15:p=0.9:m=10:s=12]")
    }
    if (needsLimiter) {
        add("lavfi=[alimiter=limit=0.95:attack=5:release=50:level=disabled]")
    }
}.joinToString(",")

/**
 * 纯 Kotlin 浮点音频增强管线（供 Android Media3 `AudioEnhanceProcessor`、桌面端 WASAPI 挂接层及跨端单测共用）。
 *
 * 管线顺序：
 * 1. 可选人声降噪与尖哨抑制：80 Hz 二阶 Butterworth 高通去交流嗡鸣与低频喷麦 + 1024 点 $\sqrt{\text{Hann}}$
 *    分析与合成 50% OLA 立体声联动 STFT（Gerkmann-Hendriks SPP 与双窗最小值底噪追踪、Ephraim-Malah 决策导向
 *    先验 SNR 降噪、O(N) 对数功率前缀和动态窄带哨声压制与分频动态去齿音）。
 * 2. EBU R128 静态响度补偿（标准 / 动态稳定模式，15ms 平滑斜坡）。
 * 3. 可选实时包络 DRC（动态稳定模式：在静态响度补偿之后检测包络，避免与 EBU R128 双重衰减；配合 `-14 LUFS`
 *    死区与自适应底噪冻结门限，消除停顿期底噪抽吸）。
 * 4. 100%..200% 用户音量线性增益（位于 DRC 之后，不被压缩器抵消）。
 * 5. C1 连续软限幅器防破音，最后输出浮点或量化回 16-bit PCM。
 *
 * 所有效果关闭且平滑增益收敛至 1.0 时直接回报 [isBypass]，调用方走零分配直通拷贝。
 */
class AudioEnhanceEngine {
    private var sampleRate: Int = 48_000
    private var channelCount: Int = 2

    // 80 Hz 2nd-order Butterworth high-pass biquad state (per channel)
    private var hpfB0 = 1f
    private var hpfB1 = 0f
    private var hpfB2 = 0f
    private var hpfA1 = 0f
    private var hpfA2 = 0f
    private var hpfX1 = FloatArray(0)
    private var hpfX2 = FloatArray(0)
    private var hpfY1 = FloatArray(0)
    private var hpfY2 = FloatArray(0)

    // Pre-allocated per-frame scratch to keep hot loops allocation-free
    private var frameSamples = FloatArray(0)

    // 1024-point stereo-linked sqrt(Hann) 50% OLA STFT denoiser + whistle/sibilance suppressor
    private val denoiser = StftMultiChannelDenoiser()
    private var wasDenoiseEnabled = false

    // Post-normalization RMS envelope DRC state
    private var drcEnv = DRC_INIT_ENV
    private var drcFloorEnv = DRC_INIT_FLOOR_ENV
    private var drcGain = 1f
    private var drcAttackCoeff = 0.99f
    private var drcReleaseCoeff = 0.999f
    private var drcGainAttackCoeff = 0.99f
    private var drcGainReleaseCoeff = 0.999f
    private var drcFreezeReleaseCoeff = 0.9999f
    private var drcFloorDownCoeff = 0.999f
    private var drcFloorUpCoeff = 0.9999f

    // Separate smooth gain ramps (15ms time constant) so DRC meters post-norm, pre-boost
    private var smoothedNormGain = 1f
    private var smoothedBoostGain = 1f
    private var gainRampCoeff = 0.99f

    fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate.coerceAtLeast(8_000)
        this.channelCount = channelCount.coerceIn(1, 8)
        updateHpfCoeffs(this.sampleRate)
        hpfX1 = FloatArray(this.channelCount)
        hpfX2 = FloatArray(this.channelCount)
        hpfY1 = FloatArray(this.channelCount)
        hpfY2 = FloatArray(this.channelCount)
        frameSamples = FloatArray(this.channelCount)
        denoiser.configure(this.sampleRate, this.channelCount)
        drcAttackCoeff = exp(-1.0 / (0.015 * this.sampleRate)).toFloat()
        drcReleaseCoeff = exp(-1.0 / (0.250 * this.sampleRate)).toFloat()
        drcGainAttackCoeff = exp(-1.0 / (0.025 * this.sampleRate)).toFloat()
        drcGainReleaseCoeff = exp(-1.0 / (0.500 * this.sampleRate)).toFloat()
        drcFreezeReleaseCoeff = exp(-1.0 / (3.000 * this.sampleRate)).toFloat()
        drcFloorDownCoeff = exp(-1.0 / (0.300 * this.sampleRate)).toFloat()
        drcFloorUpCoeff = exp(-1.0 / (10.000 * this.sampleRate)).toFloat()
        gainRampCoeff = exp(-1.0 / (0.015 * this.sampleRate)).toFloat()
        resetState()
    }

    fun resetState() {
        hpfX1.fill(0f)
        hpfX2.fill(0f)
        hpfY1.fill(0f)
        hpfY2.fill(0f)
        frameSamples.fill(0f)
        denoiser.reset()
        wasDenoiseEnabled = false
        drcEnv = DRC_INIT_ENV
        drcFloorEnv = DRC_INIT_FLOOR_ENV
        drcGain = 1f
        smoothedNormGain = 1f
        smoothedBoostGain = 1f
    }

    /** 全部功能关闭且平滑斜坡已归位时可零开销直通。 */
    fun isBypass(
        volumeBoost: Float,
        normalization: AudioNormalizationMode,
        loudnessGainDb: Double,
        denoise: Boolean,
    ): Boolean {
        if (denoise || wasDenoiseEnabled) return false
        if (normalization == AudioNormalizationMode.Dynamic) return false
        val targetNorm = targetNormLinearGain(normalization, loudnessGainDb)
        val targetBoost = volumeBoost.coerceIn(1f, MAX_VOLUME_SCALE)
        return abs(targetNorm - 1f) < 1e-3f &&
            abs(smoothedNormGain - 1f) < 1e-3f &&
            abs(targetBoost - 1f) < 1e-3f &&
            abs(smoothedBoostGain - 1f) < 1e-3f
    }

    private fun targetNormLinearGain(
        normalization: AudioNormalizationMode,
        loudnessGainDb: Double,
    ): Float {
        if (normalization == AudioNormalizationMode.Off) return 1f
        return dbToLinearGain(loudnessGainDb).coerceIn(0.25f, 4f)
    }

    /**
     * 原地处理交错排列的 16-bit PCM 样本（长度 = `frameCount * channelCount`）。
     */
    fun processInterleaved16Bit(
        samples: ShortArray,
        frameCount: Int,
        volumeBoost: Float,
        normalization: AudioNormalizationMode,
        loudnessGainDb: Double,
        denoise: Boolean,
    ) {
        if (frameCount <= 0 || channelCount <= 0) return
        prepareDenoiseTransition(denoise)

        val targetNorm = targetNormLinearGain(normalization, loudnessGainDb)
        val targetBoost = volumeBoost.coerceIn(1f, MAX_VOLUME_SCALE)
        val dynamic = normalization == AudioNormalizationMode.Dynamic
        val chCount = channelCount
        val invShort = 1f / 32768f
        val oneMinusRamp = 1f - gainRampCoeff
        val buf = frameSamples

        var idx = 0
        for (frame in 0 until frameCount) {
            smoothedNormGain += (targetNorm - smoothedNormGain) * oneMinusRamp
            smoothedBoostGain += (targetBoost - smoothedBoostGain) * oneMinusRamp

            for (ch in 0 until chCount) {
                var x = samples[idx + ch].toFloat() * invShort
                if (denoise) x = applyHpf(ch, x)
                buf[ch] = x
            }
            if (denoise) {
                denoiser.processFrameInPlace(buf)
            }

            var frameSqSum = 0f
            val effectiveGain = if (dynamic) {
                smoothedNormGain * drcGain * smoothedBoostGain
            } else {
                smoothedNormGain * smoothedBoostGain
            }
            for (ch in 0 until chCount) {
                val x = buf[ch]
                if (dynamic) frameSqSum += x * x
                val limited = softLimitSample(x * effectiveGain)
                val outInt = (limited * 32767f).roundToInt().coerceIn(-32768, 32767)
                samples[idx + ch] = outInt.toShort()
            }

            updateDrcEnvelope(dynamic, frameSqSum, chCount, smoothedNormGain)
            idx += chCount
        }
    }

    /**
     * 原地处理交错排列的 32-bit 浮点 PCM 样本（范围 `[-1.0, 1.0]`，长度 = `frameCount * channelCount`），
     * 供桌面端 WASAPI 共享模式直通处理，避免 16-bit 往返量化损失。
     */
    fun processInterleavedFloat32(
        samples: FloatArray,
        frameCount: Int,
        volumeBoost: Float,
        normalization: AudioNormalizationMode,
        loudnessGainDb: Double,
        denoise: Boolean,
    ) {
        if (frameCount <= 0 || channelCount <= 0) return
        prepareDenoiseTransition(denoise)

        val targetNorm = targetNormLinearGain(normalization, loudnessGainDb)
        val targetBoost = volumeBoost.coerceIn(1f, MAX_VOLUME_SCALE)
        val dynamic = normalization == AudioNormalizationMode.Dynamic
        val chCount = channelCount
        val oneMinusRamp = 1f - gainRampCoeff
        val buf = frameSamples

        var idx = 0
        for (frame in 0 until frameCount) {
            smoothedNormGain += (targetNorm - smoothedNormGain) * oneMinusRamp
            smoothedBoostGain += (targetBoost - smoothedBoostGain) * oneMinusRamp

            for (ch in 0 until chCount) {
                val raw = samples[idx + ch]
                var x = if (raw.isFinite()) raw else 0f
                if (denoise) x = applyHpf(ch, x)
                buf[ch] = x
            }
            if (denoise) {
                denoiser.processFrameInPlace(buf)
            }

            var frameSqSum = 0f
            val effectiveGain = if (dynamic) {
                smoothedNormGain * drcGain * smoothedBoostGain
            } else {
                smoothedNormGain * smoothedBoostGain
            }
            for (ch in 0 until chCount) {
                val x = buf[ch]
                if (dynamic) frameSqSum += x * x
                samples[idx + ch] = softLimitSample(x * effectiveGain)
            }

            updateDrcEnvelope(dynamic, frameSqSum, chCount, smoothedNormGain)
            idx += chCount
        }
    }

    private fun prepareDenoiseTransition(denoise: Boolean) {
        if (denoise == wasDenoiseEnabled) return
        denoiser.reset()
        hpfX1.fill(0f)
        hpfX2.fill(0f)
        hpfY1.fill(0f)
        hpfY2.fill(0f)
        wasDenoiseEnabled = denoise
    }

    private fun updateDrcEnvelope(
        dynamic: Boolean,
        frameSqSum: Float,
        chCount: Int,
        normGain: Float,
    ) {
        if (!dynamic) {
            drcGain = 1f
            return
        }
        // 在静态 EBU R128 补偿之后计量电平，避免高响度稿件被静态增益与 DRC 双重衰减
        val rmsLeveled = sqrt(frameSqSum / chCount) * normGain
        val envCoeff = if (rmsLeveled > drcEnv) drcAttackCoeff else drcReleaseCoeff
        drcEnv = envCoeff * drcEnv + (1f - envCoeff) * rmsLeveled

        val floorCoeff = if (drcEnv < drcFloorEnv) drcFloorDownCoeff else drcFloorUpCoeff
        drcFloorEnv = (floorCoeff * drcFloorEnv + (1f - floorCoeff) * drcEnv)
            .coerceIn(DRC_MIN_TRACKED_FLOOR, DRC_MAX_TRACKED_FLOOR)

        val effFloor = max(DRC_ABS_NOISE_FLOOR, drcFloorEnv * DRC_FLOOR_MARGIN)
        if (!drcEnv.isFinite() || drcEnv <= effFloor) {
            // 停顿或底噪段冻结增益，绝不向上抬升；若此前处于正向抬升状态则以 3s 时间常数缓慢回落
            if (drcGain > 1f) {
                drcGain = drcFreezeReleaseCoeff * drcGain + (1f - drcFreezeReleaseCoeff) * 1f
            }
            return
        }

        val desired = when {
            drcEnv < DRC_LOW_TARGET_RMS -> {
                val raw = (DRC_LOW_TARGET_RMS / drcEnv).toDouble().pow(0.50).toFloat().coerceAtMost(DRC_MAX_BOOST)
                val blend = ((drcEnv - effFloor) / DRC_GATE_KNEE).coerceIn(0f, 1f)
                1f + (raw - 1f) * blend
            }
            drcEnv > DRC_HIGH_TARGET_RMS -> {
                (DRC_HIGH_TARGET_RMS / drcEnv).toDouble().pow(0.55).toFloat().coerceAtLeast(DRC_MIN_GAIN)
            }
            else -> 1f
        }
        val gainCoeff = if (desired < drcGain) drcGainAttackCoeff else drcGainReleaseCoeff
        drcGain = gainCoeff * drcGain + (1f - gainCoeff) * desired
    }

    private fun applyHpf(ch: Int, x: Float): Float {
        val y = hpfB0 * x + hpfB1 * hpfX1[ch] + hpfB2 * hpfX2[ch] - hpfA1 * hpfY1[ch] - hpfA2 * hpfY2[ch]
        hpfX2[ch] = hpfX1[ch]
        hpfX1[ch] = x
        hpfY2[ch] = hpfY1[ch]
        hpfY1[ch] = if (y.isFinite()) y else 0f
        return hpfY1[ch]
    }

    private fun updateHpfCoeffs(sr: Int) {
        val cutoff = 80.0.coerceAtMost(sr * 0.25)
        val w0 = 2.0 * PI * cutoff / sr
        val cosW0 = cos(w0)
        val alpha = sin(w0) / sqrt(2.0) // Butterworth Q = 1/sqrt(2)
        val a0 = 1.0 + alpha
        hpfB0 = ((1.0 + cosW0) * 0.5 / a0).toFloat()
        hpfB1 = (-(1.0 + cosW0) / a0).toFloat()
        hpfB2 = ((1.0 + cosW0) * 0.5 / a0).toFloat()
        hpfA1 = (-2.0 * cosW0 / a0).toFloat()
        hpfA2 = ((1.0 - alpha) / a0).toFloat()
    }

    private companion object {
        const val DRC_INIT_ENV = 0.12f
        const val DRC_INIT_FLOOR_ENV = 0.004f
        const val DRC_MIN_TRACKED_FLOOR = 0.002f
        const val DRC_MAX_TRACKED_FLOOR = 0.015f
        const val DRC_ABS_NOISE_FLOOR = 0.012f // ~-38.4 dBFS post-norm
        const val DRC_FLOOR_MARGIN = 2.2f // ~+6.8 dB above tracked floor
        const val DRC_GATE_KNEE = 0.015f
        const val DRC_LOW_TARGET_RMS = 0.16f // -15.9 dBFS: lift genuinely quiet speech below this
        const val DRC_HIGH_TARGET_RMS = 0.24f // -12.4 dBFS: deadband upper bound around -14 LUFS active speech
        const val DRC_MAX_BOOST = 2.5f // +8 dB
        const val DRC_MIN_GAIN = 0.45f // -7 dB
    }
}

/**
 * 多声道立体声联动 1024 点 50% OLA（$\sqrt{\text{Hann}}$ 分析+合成严格 COLA）频域人声增强器。
 *
 * 在单次 FFT 内完成三段处理，热路径零堆分配，所有频段边界均按实际采样率换算：
 * 1. **稳态底噪压制**：Gerkmann-Hendriks 语音存在概率（SPP）+ 双窗口最小值追踪 + Ephraim-Malah
 *    Decision-Directed 先验 SNR（`α = 0.975`）+ 跨频点 3/5-bin 平滑，消除水波纹音乐噪声并防止冷启动吞字头。
 * 2. **动态窄带哨声/刺耳共振削峰（`2.1–11.5 kHz`）**：基于对数功率前缀和的 O(N) 局部谱突出度检测，
 *    首帧瞬时压回高 Q 哨声尖刺（保留 `±94 Hz` 保护带不被自身污染），不损伤 `<2.1 kHz` 人声基频。
 * 3. **动态分频去齿音（`2.8–9.5 kHz`）**：当高频擦音相对人声主体能量异常飙升时平滑柔化过载齿音。
 */
private class StftMultiChannelDenoiser {
    private var sampleRate = 48_000
    private var channelCount = 2

    private var inRings: Array<FloatArray> = emptyArray()
    private var outOverlaps: Array<FloatArray> = emptyArray()
    private var outReadys: Array<FloatArray> = emptyArray()
    private var specRe: Array<FloatArray> = emptyArray()
    private var specIm: Array<FloatArray> = emptyArray()
    private var hopIndex = 0

    // Sample-rate dependent frequency tables (computed once in configure)
    private val beta = FloatArray(BIN_COUNT) { 1f }
    private val whistleWeight = FloatArray(BIN_COUNT)
    private val deessShape = FloatArray(BIN_COUNT)
    private var hiSmoothBin = 53
    private var whistleLoBin = 45
    private var whistleHiBin = 245
    private var guardIn = 2
    private var winOut = 10
    private var wingCount = 8
    private var bodyLoBin = 4
    private var bodyHiBin = 43
    private var sibLoBin = 60
    private var sibHiBin = 203
    private var minWinFrames = 75

    // Shared stereo-linked STFT state (zero allocations in hot path)
    private val magSqAvg = FloatArray(BIN_COUNT)
    private val noisePsd = FloatArray(BIN_COUNT) { 1e-8f }
    private val minCurr = FloatArray(BIN_COUNT) { 1e9f }
    private val minPrev = FloatArray(BIN_COUNT) { 1e9f }
    private val smoothPow = FloatArray(BIN_COUNT)
    private val prevCleanPow = FloatArray(BIN_COUNT)
    private val sppAvg = FloatArray(BIN_COUNT) { 0.5f }
    private val xiScratch = FloatArray(BIN_COUNT)
    private val rawGainScratch = FloatArray(BIN_COUNT) { 1f }
    private val prevDenoiseGain = FloatArray(BIN_COUNT) { 1f }

    // Whistle & de-esser buffers
    private val logPow = FloatArray(BIN_COUNT)
    private val prefixLog = DoubleArray(BIN_COUNT + 1)
    private val rawWhistleGain = FloatArray(BIN_COUNT) { 1f }
    private val prevWhistleGain = FloatArray(BIN_COUNT) { 1f }
    private val totalGain = FloatArray(BIN_COUNT) { 1f }
    private var deessGainDb = 0.0
    private var speechBodyRefDb = -10.0

    private var minCounter = 0
    private var frameIdx = 0

    fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate.coerceAtLeast(8_000)
        this.channelCount = channelCount.coerceIn(1, 8)
        inRings = Array(this.channelCount) { FloatArray(FFT_SIZE) }
        outOverlaps = Array(this.channelCount) { FloatArray(HOP_SIZE) }
        outReadys = Array(this.channelCount) { FloatArray(HOP_SIZE) }
        specRe = Array(this.channelCount) { FloatArray(FFT_SIZE) }
        specIm = Array(this.channelCount) { FloatArray(FFT_SIZE) }

        val sr = this.sampleRate.toDouble()
        val nyquistLimit = sr * 0.45
        val whistleEndHz = min(WHISTLE_END_HZ, nyquistLimit)
        for (k in 0 until BIN_COUNT) {
            val f = k * sr / FFT_SIZE
            beta[k] = when {
                f < 600.0 -> LOW_OVER_SUB
                f < 2500.0 -> {
                    val t = ((f - 600.0) / 1900.0).toFloat()
                    LOW_OVER_SUB * (1f - t) + MID_OVER_SUB * t
                }
                else -> {
                    val t = ((f - 2500.0) / 3500.0).coerceIn(0.0, 1.0).toFloat()
                    MID_OVER_SUB * (1f - t) + HIGH_OVER_SUB * t
                }
            }
            whistleWeight[k] = when {
                f < WHISTLE_START_HZ || f > whistleEndHz -> 0f
                f < WHISTLE_FULL_HZ -> ((f - WHISTLE_START_HZ) / (WHISTLE_FULL_HZ - WHISTLE_START_HZ)).toFloat()
                f > whistleEndHz - 1500.0 -> ((whistleEndHz - f) / 1500.0).coerceAtLeast(0.0).toFloat()
                else -> 1f
            }
            deessShape[k] = when {
                f <= 2400.0 || f >= min(10_500.0, nyquistLimit) -> 0f
                f < 3400.0 -> ((f - 2400.0) / 1000.0).toFloat()
                f <= 7800.0 -> 1f
                else -> ((10_500.0 - f) / 2700.0).coerceAtLeast(0.0).toFloat()
            }
        }

        hiSmoothBin = hzToBin(2500.0, sr).coerceIn(2, BIN_COUNT - 3)
        guardIn = (94.0 * FFT_SIZE / sr).roundToInt().coerceIn(1, 4)
        winOut = (469.0 * FFT_SIZE / sr).roundToInt().coerceIn(guardIn + 3, 18)
        wingCount = winOut - guardIn
        whistleLoBin = hzToBin(WHISTLE_START_HZ, sr).coerceAtLeast(winOut)
        whistleHiBin = hzToBin(whistleEndHz, sr).coerceAtMost(BIN_COUNT - 1 - winOut)

        bodyLoBin = hzToBin(180.0, sr).coerceIn(1, BIN_COUNT - 2)
        bodyHiBin = hzToBin(2000.0, sr).coerceIn(bodyLoBin + 1, BIN_COUNT - 1)
        sibLoBin = hzToBin(2800.0, sr).coerceIn(1, BIN_COUNT - 1)
        sibHiBin = hzToBin(min(9500.0, nyquistLimit), sr).coerceIn(sibLoBin, BIN_COUNT - 1)
        minWinFrames = (0.8 * sr / HOP_SIZE).roundToInt().coerceAtLeast(4)

        reset()
    }

    fun reset() {
        for (ch in 0 until channelCount) {
            inRings[ch].fill(0f)
            outOverlaps[ch].fill(0f)
            outReadys[ch].fill(0f)
        }
        hopIndex = 0
        noisePsd.fill(1e-8f)
        minCurr.fill(1e9f)
        minPrev.fill(1e9f)
        smoothPow.fill(0f)
        prevCleanPow.fill(0f)
        sppAvg.fill(0.5f)
        prevDenoiseGain.fill(1f)
        prevWhistleGain.fill(1f)
        rawWhistleGain.fill(1f)
        totalGain.fill(1f)
        deessGainDb = 0.0
        speechBodyRefDb = -10.0
        minCounter = 0
        frameIdx = 0
    }

    fun processFrameInPlace(frame: FloatArray) {
        val chCount = channelCount
        val h = hopIndex
        for (ch in 0 until chCount) {
            inRings[ch][HOP_SIZE + h] = frame[ch]
            frame[ch] = outReadys[ch][h]
        }
        hopIndex = h + 1
        if (hopIndex == HOP_SIZE) {
            processStftHop()
            for (ch in 0 until chCount) {
                val ring = inRings[ch]
                ring.copyInto(ring, destinationOffset = 0, startIndex = HOP_SIZE, endIndex = FFT_SIZE)
            }
            hopIndex = 0
        }
    }

    private fun processStftHop() {
        val chCount = channelCount
        val invCh = 1f / chCount
        magSqAvg.fill(0f)

        // Forward STFT with sqrt(Hann) analysis window
        for (ch in 0 until chCount) {
            val ring = inRings[ch]
            val re = specRe[ch]
            val im = specIm[ch]
            for (i in 0 until FFT_SIZE) {
                re[i] = ring[i] * SQRT_HANN_WINDOW[i]
                im[i] = 0f
            }
            fftInPlace(re, im, inverse = false)
            for (k in 0 until BIN_COUNT) {
                magSqAvg[k] += (re[k] * re[k] + im[k] * im[k]) * invCh
            }
        }

        // Exact Parseval frame RMS^2 for sqrt(Hann) half-spectrum (sum(w^2) = N/2)
        var sumMagSq = 0.0
        for (k in 0 until BIN_COUNT) sumMagSq += magSqAvg[k]
        val frameRmsSq = (4.0 * sumMagSq) / (FFT_SIZE.toDouble() * FFT_SIZE.toDouble())

        // ---- Stage 1: Stationary noise tracking (SPP + dual-window minimum) + DD Wiener ----
        if (frameIdx == 0) {
            val quietIntro = frameRmsSq < COLD_START_QUIET_RMS_SQ
            val seedScale = if (quietIntro) 1f else (COLD_START_SEED_RMS_SQ / max(frameRmsSq, 1e-12)).toFloat()
            for (k in 0 until BIN_COUNT) {
                val p = magSqAvg[k]
                smoothPow[k] = p
                minCurr[k] = p
                noisePsd[k] = (p * seedScale).coerceIn(MIN_NOISE_PSD, MAX_NOISE_PSD)
            }
        } else {
            for (k in 0 until BIN_COUNT) {
                val sp = 0.72f * smoothPow[k] + 0.28f * magSqAvg[k]
                smoothPow[k] = sp
                if (sp < minCurr[k]) minCurr[k] = sp
            }
        }

        minCounter++
        if (minCounter >= minWinFrames) {
            minCurr.copyInto(minPrev)
            smoothPow.copyInto(minCurr)
            minCounter = 0
        }

        val hasFullMinWin = frameIdx >= minWinFrames
        val earlyColdStart = frameIdx < EARLY_WARMUP_FRAMES
        val earlyQuiet = earlyColdStart && frameRmsSq < EARLY_QUIET_RMS_SQ
        val quietNoiseFrame = frameRmsSq < QUIET_NOISE_ADAPT_RMS_SQ

        for (k in 0 until BIN_COUNT) {
            val p = magSqAvg[k]
            var nPsd = noisePsd[k]

            if (earlyColdStart) {
                val cap = smoothPow[k] * 1.1f
                if (cap < nPsd) nPsd = cap
                if (earlyQuiet) nPsd = 0.80f * nPsd + 0.20f * p
            }

            val gammaPre = (p / (nPsd + EPS)).coerceIn(0f, 1000f)
            val expo = (-gammaPre * XI_RATIO).coerceIn(-50f, 0f)
            var pSpp = 1f / (1f + GLR_FACTOR * exp(expo))
            val avgSpp = 0.90f * sppAvg[k] + 0.10f * pSpp
            sppAvg[k] = avgSpp
            if (avgSpp > 0.99f && pSpp > 0.96f) pSpp = 0.96f

            val expectedNoise = (1f - pSpp) * p + pSpp * nPsd
            val noiseAlpha = when {
                quietNoiseFrame && pSpp < 0.50f -> 0.18f
                quietNoiseFrame -> 0.12f
                pSpp < 0.25f -> 0.12f
                else -> 0.08f
            }
            nPsd = (1f - noiseAlpha) * nPsd + noiseAlpha * expectedNoise

            val runningMin = if (hasFullMinWin) min(minCurr[k], minPrev[k]) else minCurr[k]
            val minAnchor = runningMin * BIAS_MIN
            if (minAnchor < nPsd) {
                nPsd = 0.85f * nPsd + 0.15f * minAnchor
            } else if (quietNoiseFrame && p > nPsd * 1.10f) {
                // 停顿或纯底噪帧（<-22 dBFS）快速向上收敛，确保播放中途打开开关后约 0.5s 内即锁定真实底噪
                nPsd = 0.88f * nPsd + 0.12f * p
            } else if (hasFullMinWin && minAnchor > nPsd * 1.15f) {
                nPsd = 0.992f * nPsd + 0.008f * minAnchor
            }
            nPsd = nPsd.coerceIn(MIN_NOISE_PSD, MAX_NOISE_PSD)
            noisePsd[k] = nPsd

            val gamma = (p / (nPsd + EPS)).coerceIn(0f, 1000f)
            val xiPrev = prevCleanPow[k] / (nPsd + EPS)
            val xiInst = max(gamma - 1f, 0f)
            val xi = (DD_ALPHA * xiPrev + (1f - DD_ALPHA) * xiInst).coerceIn(1e-4f, 1000f)
            xiScratch[k] = xi
            rawGainScratch[k] = (xi / (xi + beta[k])).coerceIn(SPECTRAL_FLOOR, 1f)
        }

        // Cross-frequency smoothing (3-bin below 2.5 kHz speech bins, 5-bin above 2.5 kHz or low-SNR noise bins)
        for (k in 0 until BIN_COUNT) {
            val gFreq = when {
                k in 2 until (BIN_COUNT - 2) && (k >= hiSmoothBin || xiScratch[k] < 1f) -> {
                    0.10f * rawGainScratch[k - 2] +
                        0.20f * rawGainScratch[k - 1] +
                        0.40f * rawGainScratch[k] +
                        0.20f * rawGainScratch[k + 1] +
                        0.10f * rawGainScratch[k + 2]
                }
                k in 1 until (BIN_COUNT - 1) -> {
                    0.20f * rawGainScratch[k - 1] +
                        0.60f * rawGainScratch[k] +
                        0.20f * rawGainScratch[k + 1]
                }
                else -> rawGainScratch[k]
            }
            val prevG = prevDenoiseGain[k]
            val smoothG = if (gFreq > prevG) {
                val attack = if (xiScratch[k] >= 1.5f) GAIN_SPEECH_ATTACK else GAIN_NOISE_ATTACK
                (1f - attack) * prevG + attack * gFreq
            } else {
                (1f - GAIN_RELEASE) * prevG + GAIN_RELEASE * gFreq
            }
            prevDenoiseGain[k] = smoothG
            prevCleanPow[k] = smoothG * smoothG * magSqAvg[k]
            totalGain[k] = smoothG
        }

        // ---- Stage 2: Dynamic narrowband whistle / harsh resonance suppressor (2.1-11.5 kHz) ----
        if (whistleLoBin < whistleHiBin) {
            prefixLog[0] = 0.0
            for (k in 0 until BIN_COUNT) {
                val lp = 10.0 * log10(prevCleanPow[k].toDouble() + 1e-12)
                logPow[k] = lp.toFloat()
                prefixLog[k + 1] = prefixLog[k] + lp
            }

            var bodyPow = 0.0
            for (k in bodyLoBin until bodyHiBin) bodyPow += prevCleanPow[k]
            val bodyDb = 10.0 * log10(bodyPow + 1e-12)
            if (bodyDb > speechBodyRefDb - 12.0) {
                speechBodyRefDb = if (frameIdx < 10) bodyDb else 0.96 * speechBodyRefDb + 0.04 * bodyDb
            }
            val minWhistleBinDb = max(speechBodyRefDb - 42.0, -5.0)

            rawWhistleGain.fill(1f)
            val invWing = 1.0 / wingCount
            for (k in whistleLoBin until whistleHiBin) {
                val binDb = logPow[k].toDouble()
                if (binDb <= minWhistleBinDb) continue
                val noiseBinDb = 10.0 * log10(noisePsd[k].toDouble() + 1e-12)
                if (binDb <= noiseBinDb + WHISTLE_ABOVE_NOISE_DB) continue

                val leftMean = (prefixLog[k - guardIn] - prefixLog[k - winOut]) * invWing
                val rightMean = (prefixLog[k + winOut + 1] - prefixLog[k + guardIn + 1]) * invWing
                val promDb = binDb - 0.5 * (leftMean + rightMean)
                if (promDb > WHISTLE_PROM_THRESH_DB) {
                    val cutDb = min((promDb - WHISTLE_PROM_THRESH_DB) * WHISTLE_RATIO, WHISTLE_MAX_CUT_DB) *
                        whistleWeight[k].toDouble()
                    if (cutDb > 0.0) {
                        rawWhistleGain[k] = 10.0.pow(-cutDb / 20.0).toFloat()
                    }
                }
            }

            for (k in whistleLoBin until whistleHiBin) {
                val center = rawWhistleGain[k]
                val nbMin = min(rawWhistleGain[k - 1], rawWhistleGain[k + 1])
                val shaped = min(center, 0.55f * center + 0.45f * nbMin)
                val prevW = prevWhistleGain[k]
                val smoothW = if (shaped < prevW) {
                    (1f - WHISTLE_ATTACK) * prevW + WHISTLE_ATTACK * shaped
                } else {
                    (1f - WHISTLE_RELEASE) * prevW + WHISTLE_RELEASE * shaped
                }
                prevWhistleGain[k] = smoothW
                totalGain[k] *= smoothW
            }

            // ---- Stage 3: Split-band dynamic de-esser (2.8-9.5 kHz) ----
            if (sibLoBin < sibHiBin) {
                var sibPow = 0.0
                for (k in sibLoBin until sibHiBin) {
                    val g = totalGain[k]
                    sibPow += g * g * magSqAvg[k]
                }
                val sibDb = 10.0 * log10(sibPow + 1e-12)
                val refDb = max(bodyDb, speechBodyRefDb - 10.0)
                val excessSib = sibDb - (refDb + DEESS_REL_THRESH_DB)
                val targetCutDb = if (excessSib > 0.0 && sibDb > speechBodyRefDb - 18.0) {
                    min(excessSib * DEESS_RATIO, DEESS_MAX_CUT_DB)
                } else {
                    0.0
                }
                deessGainDb = if (targetCutDb > deessGainDb) {
                    (1.0 - DEESS_ATTACK) * deessGainDb + DEESS_ATTACK * targetCutDb
                } else {
                    (1.0 - DEESS_RELEASE) * deessGainDb + DEESS_RELEASE * targetCutDb
                }
                if (deessGainDb > 0.05) {
                    for (k in sibLoBin until BIN_COUNT) {
                        val shape = deessShape[k]
                        if (shape > 0f) {
                            totalGain[k] *= 10.0.pow(-(deessGainDb * shape) / 20.0).toFloat()
                        }
                    }
                }
            }
        }

        frameIdx++

        // Apply linked spectral gain & inverse STFT with sqrt(Hann) synthesis window (exact COLA)
        for (ch in 0 until chCount) {
            val re = specRe[ch]
            val im = specIm[ch]
            for (k in 0 until BIN_COUNT) {
                val g = totalGain[k]
                re[k] *= g
                im[k] *= g
                if (k in 1 until FFT_SIZE / 2) {
                    val mirror = FFT_SIZE - k
                    re[mirror] *= g
                    im[mirror] *= g
                }
            }
            fftInPlace(re, im, inverse = true)
            val ready = outReadys[ch]
            val overlap = outOverlaps[ch]
            for (i in 0 until HOP_SIZE) {
                ready[i] = overlap[i] + re[i] * SQRT_HANN_WINDOW[i]
                overlap[i] = re[HOP_SIZE + i] * SQRT_HANN_WINDOW[HOP_SIZE + i]
            }
        }
    }

    private fun hzToBin(hz: Double, sr: Double): Int =
        (hz * FFT_SIZE / sr).roundToInt().coerceIn(0, BIN_COUNT - 1)

    private companion object {
        const val FFT_SIZE = 1024
        const val HOP_SIZE = FFT_SIZE / 2
        const val BIN_COUNT = FFT_SIZE / 2 + 1
        const val EPS = 1e-12f

        const val MIN_NOISE_PSD = 1e-10f
        const val MAX_NOISE_PSD = 1e5f
        const val COLD_START_QUIET_RMS_SQ = 1.6e-3 // -28 dBFS
        const val COLD_START_SEED_RMS_SQ = 1.6e-4 // -38 dBFS
        const val EARLY_WARMUP_FRAMES = 24
        const val EARLY_QUIET_RMS_SQ = 2.0e-3
        const val QUIET_NOISE_ADAPT_RMS_SQ = 6.3e-3 // -22 dBFS: pause / steady background noise ceiling

        const val XI_H1 = 31.622776f // 15 dB
        const val GLR_FACTOR = 1f + XI_H1
        const val XI_RATIO = XI_H1 / (1f + XI_H1)
        const val BIAS_MIN = 1.60f

        const val DD_ALPHA = 0.96f
        const val SPECTRAL_FLOOR = 0.06f
        const val LOW_OVER_SUB = 1.90f
        const val MID_OVER_SUB = 1.70f
        const val HIGH_OVER_SUB = 1.50f
        const val GAIN_SPEECH_ATTACK = 0.78f
        const val GAIN_NOISE_ATTACK = 0.25f
        const val GAIN_RELEASE = 0.32f

        const val WHISTLE_START_HZ = 2100.0
        const val WHISTLE_FULL_HZ = 2500.0
        const val WHISTLE_END_HZ = 11_500.0
        const val WHISTLE_ABOVE_NOISE_DB = 6.0
        const val WHISTLE_PROM_THRESH_DB = 6.5
        const val WHISTLE_RATIO = 0.85
        const val WHISTLE_MAX_CUT_DB = 18.0
        const val WHISTLE_ATTACK = 0.92f
        const val WHISTLE_RELEASE = 0.32f

        const val DEESS_REL_THRESH_DB = -3.0
        const val DEESS_RATIO = 0.55
        const val DEESS_MAX_CUT_DB = 7.0
        const val DEESS_ATTACK = 0.85
        const val DEESS_RELEASE = 0.30

        val SQRT_HANN_WINDOW = FloatArray(FFT_SIZE) { i ->
            sin(PI * i / FFT_SIZE).toFloat()
        }

        val BIT_REV = IntArray(FFT_SIZE).also { table ->
            val bits = 10 // log2(1024)
            for (i in 0 until FFT_SIZE) {
                var x = i
                var r = 0
                for (b in 0 until bits) {
                    r = (r shl 1) or (x and 1)
                    x = x ushr 1
                }
                table[i] = r
            }
        }

        fun fftInPlace(re: FloatArray, im: FloatArray, inverse: Boolean) {
            for (i in 0 until FFT_SIZE) {
                val j = BIT_REV[i]
                if (i < j) {
                    val tr = re[i]; re[i] = re[j]; re[j] = tr
                    val ti = im[i]; im[i] = im[j]; im[j] = ti
                }
            }
            val sign = if (inverse) 1.0 else -1.0
            var len = 2
            while (len <= FFT_SIZE) {
                val half = len ushr 1
                val ang = sign * 2.0 * PI / len
                val wStepRe = cos(ang).toFloat()
                val wStepIm = sin(ang).toFloat()
                var i = 0
                while (i < FFT_SIZE) {
                    var wRe = 1f
                    var wIm = 0f
                    for (j in 0 until half) {
                        val uIdx = i + j
                        val vIdx = uIdx + half
                        val vRe = re[vIdx] * wRe - im[vIdx] * wIm
                        val vIm = re[vIdx] * wIm + im[vIdx] * wRe
                        re[vIdx] = re[uIdx] - vRe
                        im[vIdx] = im[uIdx] - vIm
                        re[uIdx] += vRe
                        im[uIdx] += vIm
                        val nextWRe = wRe * wStepRe - wIm * wStepIm
                        wIm = wRe * wStepIm + wIm * wStepRe
                        wRe = nextWRe
                    }
                    i += len
                }
                len = len shl 1
            }
            if (inverse) {
                val scale = 1f / FFT_SIZE
                for (i in 0 until FFT_SIZE) {
                    re[i] *= scale
                    im[i] *= scale
                }
            }
        }
    }
}
