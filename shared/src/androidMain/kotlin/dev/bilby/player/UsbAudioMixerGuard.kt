package dev.bilby.player

import android.content.Context
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import dev.bilby.BiliLog

/**
 * USB 音频混音器的采样率上限。
 *
 * 高通 PAL/AGM 平台的公版 `audio_policy_configuration.xml` 将动态协商的 `hifi_playback`
 * 绑在了 `USB Headset Out` 上：当 96 kHz Hi-Res 音轨送给支持 384 kHz 的 USB 小尾巴时，
 * 系统会自动把混音器拉满到 `384 kHz / 480 frames`（每 1.25 ms / 800 次每秒触发一次
 * `FastMixer -> HAL writer -> AGMIPC` 跨进程 IPC），把音频栈 CPU 打到 100%+。
 *
 * 通过 Android 14+ 的 `AudioManager.setPreferredMixerAttributes` 将 USB 混音器对齐到音轨
 * 实际采样率并封顶在 96 kHz，既完整保留 96 kHz Hi-Res，又避免无意义的 4 倍升频与高频 IPC。
 */
internal const val USB_MIXER_MAX_SAMPLE_RATE_HZ = 96_000
private const val USB_MIXER_DEFAULT_SAMPLE_RATE_HZ = 48_000

internal data class UsbMixerCandidate(
    val sampleRate: Int,
    val encoding: Int,
    val channelMask: Int,
    val isBitPerfect: Boolean,
)

/**
 * 从 USB 设备上报的混音器能力里挑出最合适的一档。纯函数，便于单测。
 *
 * 规则：
 * 1. 过滤掉超过 [USB_MIXER_MAX_SAMPLE_RATE_HZ]（如 192k / 384k）或非法的采样率；
 * 2. 若 [preferBitPerfect] 为 false，只选普通混音模式（避免抢占通知音或影响倍速/增强）；
 * 3. 目标采样率取音轨实际采样率（封顶 96 kHz），未知时默认 48 kHz；
 * 4. 优先精确命中目标采样率，其次选不低于目标的最小采样率，再次选允许范围内的最高采样率；
 * 5. 同采样率下优先更高位深（32-bit > 24-bit > float > 16-bit）。
 */
internal fun selectPreferredUsbMixerCandidate(
    candidates: List<UsbMixerCandidate>,
    trackSampleRateHz: Int,
    preferBitPerfect: Boolean = false,
): UsbMixerCandidate? {
    val withinCap = candidates.filter { it.sampleRate in 1..USB_MIXER_MAX_SAMPLE_RATE_HZ }
    if (withinCap.isEmpty()) return null

    val pool = if (preferBitPerfect) {
        withinCap
    } else {
        withinCap.filterNot { it.isBitPerfect }
    }
    if (pool.isEmpty()) return null

    val targetRate = if (trackSampleRateHz > 0) {
        trackSampleRateHz.coerceAtMost(USB_MIXER_MAX_SAMPLE_RATE_HZ)
    } else {
        USB_MIXER_DEFAULT_SAMPLE_RATE_HZ
    }

    val chosenRate = pool.firstOrNull { it.sampleRate == targetRate }?.sampleRate
        ?: pool.filter { it.sampleRate > targetRate }.minOfOrNull { it.sampleRate }
        ?: pool.maxOf { it.sampleRate }

    return pool
        .filter { it.sampleRate == chosenRate }
        .maxWithOrNull(
            compareBy<UsbMixerCandidate>(
                { if (preferBitPerfect && it.isBitPerfect) 1 else 0 },
                { encodingRank(it.encoding) },
            )
        )
}

private fun encodingRank(encoding: Int): Int = when (encoding) {
    AudioFormat.ENCODING_PCM_32BIT -> 4
    AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
    AudioFormat.ENCODING_PCM_FLOAT -> 2
    AudioFormat.ENCODING_PCM_16BIT -> 1
    else -> 0
}

/**
 * 监听 USB 音频输出设备插拔与音轨采样率变化，在 Android 14+ 上动态设置
 * `AudioManager.setPreferredMixerAttributes`。API < 34 时为无操作空壳。
 */
internal class UsbAudioMixerGuard(context: Context) {

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val platformAttributes = PlatformAudioAttributes.Builder()
        .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
        .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    private val appliedDeviceIds = mutableSetOf<Int>()
    private var trackSampleRateHz: Int = 0
    private var started = false

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
            addedDevices.filter(::isUsbOutputDevice).forEach(::applyForDevice)
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
            removedDevices.filter(::isUsbOutputDevice).forEach { device ->
                appliedDeviceIds.remove(device.id)
            }
        }
    }

    fun start() {
        if (started || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val manager = audioManager ?: return
        started = true
        manager.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
        applyForAllConnectedUsbDevices()
    }

    fun updateTrackSampleRate(sampleRateHz: Int) {
        if (sampleRateHz <= 0 || sampleRateHz == trackSampleRateHz) return
        trackSampleRateHz = sampleRateHz
        if (started && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            applyForAllConnectedUsbDevices()
        }
    }

    fun release() {
        if (!started) return
        started = false
        val manager = audioManager ?: return
        manager.unregisterAudioDeviceCallback(deviceCallback)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            clearAllAppliedDevices(manager)
        }
        appliedDeviceIds.clear()
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun applyForAllConnectedUsbDevices() {
        val manager = audioManager ?: return
        manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter(::isUsbOutputDevice)
            .forEach(::applyForDevice)
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun applyForDevice(device: AudioDeviceInfo) {
        val manager = audioManager ?: return
        runCatching {
            val supported = manager.getSupportedMixerAttributes(device)
            if (supported.isEmpty()) return
            val candidates = supported.map { attr ->
                UsbMixerCandidate(
                    sampleRate = attr.format.sampleRate,
                    encoding = attr.format.encoding,
                    channelMask = attr.format.channelMask,
                    isBitPerfect = attr.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT,
                )
            }
            val chosen = selectPreferredUsbMixerCandidate(
                candidates = candidates,
                trackSampleRateHz = trackSampleRateHz,
                preferBitPerfect = false,
            ) ?: return
            val matched = supported.firstOrNull { attr ->
                attr.format.sampleRate == chosen.sampleRate &&
                    attr.format.encoding == chosen.encoding &&
                    attr.format.channelMask == chosen.channelMask &&
                    (attr.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT) == chosen.isBitPerfect
            } ?: return
            val ok = manager.setPreferredMixerAttributes(platformAttributes, device, matched)
            if (ok) {
                appliedDeviceIds.add(device.id)
                PlayerLog.d(
                    "USB 混音器已对齐: device=${device.productName} rate=${chosen.sampleRate}Hz " +
                        "enc=${chosen.encoding} (track=${trackSampleRateHz}Hz)"
                )
            } else {
                BiliLog.w(
                    "UsbAudioMixerGuard setPreferredMixerAttributes 返回 false: " +
                        "device=${device.productName} rate=${chosen.sampleRate}"
                )
            }
        }.onFailure { e ->
            BiliLog.w("UsbAudioMixerGuard 设置 USB 混音器失败: device=${device.productName}", e)
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun clearAllAppliedDevices(manager: AudioManager) {
        if (appliedDeviceIds.isEmpty()) return
        val outputs = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .associateBy { it.id }
        appliedDeviceIds.forEach { id ->
            val device = outputs[id] ?: return@forEach
            runCatching {
                manager.clearPreferredMixerAttributes(platformAttributes, device)
            }.onFailure { e ->
                BiliLog.w("UsbAudioMixerGuard 清理 USB 混音器失败: device=${device.productName}", e)
            }
        }
    }

    private fun isUsbOutputDevice(device: AudioDeviceInfo): Boolean =
        device.isSink && (
            device.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                device.type == AudioDeviceInfo.TYPE_USB_DEVICE
            )
}
