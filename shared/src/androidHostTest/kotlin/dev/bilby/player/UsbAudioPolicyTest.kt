package dev.bilby.player

import android.media.AudioFormat
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import dev.bilby.data.AudioNormalizationMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class UsbAudioPolicyTest {

    @Test
    fun usbMixerGuard_caps384kDacAt96kForHiResTrack() {
        val quark2Candidates = listOf(
            UsbMixerCandidate(48_000, AudioFormat.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_STEREO, false),
            UsbMixerCandidate(48_000, AudioFormat.ENCODING_PCM_32BIT, AudioFormat.CHANNEL_OUT_STEREO, false),
            UsbMixerCandidate(96_000, AudioFormat.ENCODING_PCM_24BIT_PACKED, AudioFormat.CHANNEL_OUT_STEREO, false),
            UsbMixerCandidate(96_000, AudioFormat.ENCODING_PCM_32BIT, AudioFormat.CHANNEL_OUT_STEREO, false),
            UsbMixerCandidate(192_000, AudioFormat.ENCODING_PCM_32BIT, AudioFormat.CHANNEL_OUT_STEREO, false),
            UsbMixerCandidate(384_000, AudioFormat.ENCODING_PCM_32BIT, AudioFormat.CHANNEL_OUT_STEREO, false),
            UsbMixerCandidate(96_000, AudioFormat.ENCODING_PCM_32BIT, AudioFormat.CHANNEL_OUT_STEREO, true),
        )

        val for96k = selectPreferredUsbMixerCandidate(quark2Candidates, trackSampleRateHz = 96_000)
        assertEquals(96_000, for96k?.sampleRate)
        assertEquals(AudioFormat.ENCODING_PCM_32BIT, for96k?.encoding)
        assertFalse(for96k?.isBitPerfect ?: true)

        val for192k = selectPreferredUsbMixerCandidate(quark2Candidates, trackSampleRateHz = 192_000)
        assertEquals(96_000, for192k?.sampleRate)

        val forUnknown = selectPreferredUsbMixerCandidate(quark2Candidates, trackSampleRateHz = 0)
        assertEquals(48_000, forUnknown?.sampleRate)
        assertEquals(AudioFormat.ENCODING_PCM_32BIT, forUnknown?.encoding)
    }

    @Test
    fun usbMixerGuard_returnsNullWhenOnlyOverCapOrBitPerfectAvailable() {
        val overCapOnly = listOf(
            UsbMixerCandidate(192_000, AudioFormat.ENCODING_PCM_32BIT, AudioFormat.CHANNEL_OUT_STEREO, false),
            UsbMixerCandidate(384_000, AudioFormat.ENCODING_PCM_32BIT, AudioFormat.CHANNEL_OUT_STEREO, false),
        )
        assertNull(selectPreferredUsbMixerCandidate(overCapOnly, trackSampleRateHz = 96_000))

        val bitPerfectOnly = listOf(
            UsbMixerCandidate(96_000, AudioFormat.ENCODING_PCM_32BIT, AudioFormat.CHANNEL_OUT_STEREO, true),
        )
        assertNull(selectPreferredUsbMixerCandidate(bitPerfectOnly, trackSampleRateHz = 96_000, preferBitPerfect = false))
    }

    @Test
    fun offloadPolicy_enabledOnlyInListenModeAtUnitySpeedWithoutEnhancements() {
        assertTrue(
            shouldEnableAudioOffload(
                videoDisabled = true,
                speed = 1f,
                pitch = 1f,
                normalization = AudioNormalizationMode.Off,
                denoise = false,
                volumeBoost = 1f,
            )
        )
        assertFalse(
            shouldEnableAudioOffload(
                videoDisabled = false,
                speed = 1f,
                pitch = 1f,
                normalization = AudioNormalizationMode.Off,
                denoise = false,
                volumeBoost = 1f,
            )
        )
        assertFalse(
            shouldEnableAudioOffload(
                videoDisabled = true,
                speed = 1.25f,
                pitch = 1f,
                normalization = AudioNormalizationMode.Off,
                denoise = false,
                volumeBoost = 1f,
            )
        )
        assertFalse(
            shouldEnableAudioOffload(
                videoDisabled = true,
                speed = 1f,
                pitch = 1f,
                normalization = AudioNormalizationMode.Standard,
                denoise = false,
                volumeBoost = 1f,
            )
        )
        assertFalse(
            shouldEnableAudioOffload(
                videoDisabled = true,
                speed = 1f,
                pitch = 1f,
                normalization = AudioNormalizationMode.Off,
                denoise = true,
                volumeBoost = 1f,
            )
        )
        assertFalse(
            shouldEnableAudioOffload(
                videoDisabled = true,
                speed = 1f,
                pitch = 1f,
                normalization = AudioNormalizationMode.Off,
                denoise = false,
                volumeBoost = 1.2f,
            )
        )
    }

    @Test
    fun patchFlacFormatFromStreamInfo_fillsMissingSampleRateChannelsAndMaxInputSize() {
        val csd = buildFlacCsd(sampleRate = 96_000, channels = 2, bitsPerSample = 24, maxFrameSize = 33_000)
        val broken = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_FLAC)
            .setSampleRate(0)
            .setChannelCount(0)
            .setInitializationData(listOf(csd))
            .build()

        val patched = patchFlacFormatFromStreamInfo(broken)
        assertEquals(96_000, patched.sampleRate)
        assertEquals(2, patched.channelCount)
        assertEquals(33_000, patched.maxInputSize)

        val aac = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setSampleRate(48_000)
            .setChannelCount(2)
            .build()
        assertEquals(aac, patchFlacFormatFromStreamInfo(aac))
    }

    private fun buildFlacCsd(
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        maxFrameSize: Int,
    ): ByteArray {
        val out = ByteArray(8 + 34)
        // "fLaC" + STREAMINFO metadata block header (last=1, type=0, length=34)
        out[0] = 'f'.code.toByte()
        out[1] = 'L'.code.toByte()
        out[2] = 'a'.code.toByte()
        out[3] = 'C'.code.toByte()
        out[4] = 0x80.toByte()
        out[7] = 34
        // min/max block size = 4096
        out[8] = 0x10
        out[10] = 0x10
        // maxFrameSize (24-bit big-endian at offset 8 + 7..9)
        out[15] = ((maxFrameSize ushr 16) and 0xFF).toByte()
        out[16] = ((maxFrameSize ushr 8) and 0xFF).toByte()
        out[17] = (maxFrameSize and 0xFF).toByte()
        // sampleRate (20 bits) | (channels - 1) (3 bits) | (bitsPerSample - 1) (5 bits) | totalSamples upper 4 bits
        val packed = ((sampleRate.toLong() and 0xFFFFFL) shl 12) or
            (((channels - 1).toLong() and 0x7L) shl 9) or
            (((bitsPerSample - 1).toLong() and 0x1FL) shl 4)
        out[18] = ((packed ushr 24) and 0xFF).toByte()
        out[19] = ((packed ushr 16) and 0xFF).toByte()
        out[20] = ((packed ushr 8) and 0xFF).toByte()
        out[21] = (packed and 0xFF).toByte()
        return out
    }
}
