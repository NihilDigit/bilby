package dev.bilby.player

import dev.bilby.data.AudioNormalizationMode
import kotlin.math.abs

/**
 * 决定当前是否开启 Media3 Audio Offload（将压缩音轨交由 DSP 硬解直通输出）。
 *
 * 仅在**听视频模式**（视频轨关闭）且 **1.0x 原速原调 + 全部音频增强关闭** 时启用：
 * - 看视频时保持关闭，避免 offload 模式下位置更新粒度影响弹幕/字幕帧级对齐；
 * - 开倍速或任意音频增强（降噪、响度规格化、音量增益）时关闭，回落到
 *   [SpeedAudioProcessorChain] + [AudioEnhanceProcessor]。
 */
internal fun shouldEnableAudioOffload(
    videoDisabled: Boolean,
    speed: Float,
    pitch: Float,
    normalization: AudioNormalizationMode,
    denoise: Boolean,
    volumeBoost: Float,
): Boolean =
    videoDisabled &&
        abs(speed - 1f) < 1e-4f &&
        abs(pitch - 1f) < 1e-4f &&
        normalization == AudioNormalizationMode.Off &&
        !denoise &&
        volumeBoost <= 1f + 1e-4f
