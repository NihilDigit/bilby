package dev.bilby.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import dev.bilby.data.AudioNormalizationMode
import java.nio.ByteBuffer

/**
 * Android 端 Media3 音频后处理管线：挂载在 [SpeedAudioProcessorChain] 末端，统一承担
 * 人声降噪、EBU R128 响度规格化、实时动态平稳（DRC）以及 100%..200% 防削波音量增益。
 *
 * 经 `javap` 核实 Media3 `AudioProcessingPipeline.flush` 仅在 flush 时重建活跃处理器列表，
 * 因此本处理器配置成功后恒定返回 `isActive = true`：
 * - 当全部增强项关闭且增益为 1.0 时走零分配直通分支；
 * - 播放期间热切换降噪/均衡/音量增益在下一帧缓冲（约 20ms）无爆音即时生效，不触发 seek/flush。
 */
@UnstableApi
class AudioEnhanceProcessor : BaseAudioProcessor() {

    private val engine = AudioEnhanceEngine()
    private var passthroughFormat = true
    private var channelCount = 0
    private var scratch = ShortArray(0)

    @Volatile
    private var volumeBoost: Float = 1f

    @Volatile
    private var normalizationMode: AudioNormalizationMode = AudioNormalizationMode.Off

    @Volatile
    private var denoiseEnabled: Boolean = false

    @Volatile
    private var trackVolume: PlayVolumeInfo? = null

    fun setVolumeBoost(boost: Float) {
        volumeBoost = boost.coerceIn(1f, MAX_VOLUME_SCALE)
    }

    fun setPreferences(normalization: AudioNormalizationMode, denoise: Boolean) {
        normalizationMode = normalization
        denoiseEnabled = denoise
    }

    fun setTrackVolume(volume: PlayVolumeInfo?) {
        trackVolume = volume
    }

    override fun onConfigure(
        inputAudioFormat: AudioProcessor.AudioFormat,
    ): AudioProcessor.AudioFormat {
        // 非 16-bit 线性 PCM 或异常声道数时静默直通，绝不抛异常导致整条视频被跳过。
        val supported = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT &&
            inputAudioFormat.sampleRate >= 8_000 &&
            inputAudioFormat.channelCount in 1..8
        passthroughFormat = !supported
        channelCount = inputAudioFormat.channelCount.coerceAtLeast(1)
        if (supported) {
            engine.configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        }
        return inputAudioFormat
    }

    override fun isActive(): Boolean = super.isActive()

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val boost = volumeBoost
        val norm = normalizationMode
        val denoise = denoiseEnabled
        val loudnessDb = computeLoudnessGainDb(trackVolume, peakLimit = false)

        if (passthroughFormat || engine.isBypass(boost, norm, loudnessDb, denoise)) {
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }

        val frameBytes = 2 * channelCount
        val frameCount = remaining / frameBytes
        if (frameCount <= 0) {
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }

        val sampleCount = frameCount * channelCount
        if (scratch.size < sampleCount) {
            scratch = ShortArray(sampleCount)
        }
        val shortIn = inputBuffer.asShortBuffer()
        shortIn.get(scratch, 0, sampleCount)
        inputBuffer.position(inputBuffer.position() + sampleCount * 2)

        engine.processInterleaved16Bit(
            samples = scratch,
            frameCount = frameCount,
            volumeBoost = boost,
            normalization = norm,
            loudnessGainDb = loudnessDb,
            denoise = denoise,
        )

        val out = replaceOutputBuffer(sampleCount * 2)
        out.asShortBuffer().put(scratch, 0, sampleCount)
        out.position(sampleCount * 2)
        out.flip()
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        if (!passthroughFormat) {
            engine.resetState()
        }
    }

    override fun onReset() {
        passthroughFormat = true
        channelCount = 0
        scratch = ShortArray(0)
        engine.resetState()
    }
}
