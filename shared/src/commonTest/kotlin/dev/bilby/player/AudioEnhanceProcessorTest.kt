package dev.bilby.player

import dev.bilby.data.AudioNormalizationMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class AudioEnhanceProcessorTest {

    @Test
    fun `unanalyzed sentinel 0_001 is rejected and yields 0 dB`() {
        val unanalyzed = PlayVolumeInfo(
            measuredI = 0.001,
            measuredLra = 0.001,
            measuredTp = 0.001,
            measuredThreshold = 0.001,
            targetOffset = 0.001,
            targetI = -14.0,
            targetTp = -1.0,
        )
        assertFalse(unanalyzed.isMeasured)
        assertEquals(0.0, computeLoudnessGainDb(unanalyzed, peakLimit = true), 1e-6)
        assertEquals(0.0, computeLoudnessGainDb(unanalyzed, peakLimit = false), 1e-6)

        val zeroed = PlayVolumeInfo(measuredI = 0.0)
        assertFalse(zeroed.isMeasured)
        assertEquals(0.0, computeLoudnessGainDb(zeroed), 1e-6)

        val tooQuiet = PlayVolumeInfo(measuredI = -80.0)
        assertFalse(tooQuiet.isMeasured)
        assertEquals(0.0, computeLoudnessGainDb(tooQuiet), 1e-6)
    }

    @Test
    fun `ebu r128 gain respects target loudness, peak protection, and +-12 dB bounds`() {
        // Real Bilibili sample BV1GJ411x7h7: measured_i=-13.5, measured_tp=+1.1, target_i=-14, target_tp=-1
        val mv = PlayVolumeInfo(
            measuredI = -13.5,
            measuredTp = 1.1,
            targetI = -14.0,
            targetTp = -1.0,
        )
        assertTrue(mv.isMeasured)
        // Without peakLimit: -14 - (-13.5) = -0.5 dB
        assertEquals(-0.5, computeLoudnessGainDb(mv, peakLimit = false), 1e-6)
        // With peakLimit: min(-0.5, -1.0 - 1.1) = -2.1 dB
        assertEquals(-2.1, computeLoudnessGainDb(mv, peakLimit = true), 1e-6)

        // Quiet speech video: measured_i=-26, measured_tp=-8 -> raw +12, peak headroom +7
        val quiet = PlayVolumeInfo(
            measuredI = -26.0,
            measuredTp = -8.0,
            targetI = -14.0,
            targetTp = -1.0,
        )
        assertEquals(7.0, computeLoudnessGainDb(quiet, peakLimit = true), 1e-6)
        assertEquals(12.0, computeLoudnessGainDb(quiet, peakLimit = false), 1e-6)

        // Extreme quiet video clamped at +12 dB
        val ultraQuiet = PlayVolumeInfo(measuredI = -40.0, measuredTp = -25.0, targetI = -14.0, targetTp = -1.0)
        assertEquals(12.0, computeLoudnessGainDb(ultraQuiet, peakLimit = true), 1e-6)

        // Extreme loud video clamped at -12 dB
        val ultraLoud = PlayVolumeInfo(measuredI = -1.0, measuredTp = 2.0, targetI = -14.0, targetTp = -1.0)
        assertEquals(-12.0, computeLoudnessGainDb(ultraLoud, peakLimit = true), 1e-6)
    }

    @Test
    fun `200 percent volume boost converts to +6_02 dB linear amplitude`() {
        assertEquals(0.0, volumeBoostDb(0f), 1e-6)
        assertEquals(0.0, volumeBoostDb(0.5f), 1e-6)
        assertEquals(0.0, volumeBoostDb(1f), 1e-6)
        assertEquals(6.0206, volumeBoostDb(2f), 1e-3)
        // Clamped above MAX_VOLUME_SCALE
        assertEquals(6.0206, volumeBoostDb(3f), 1e-3)
    }

    @Test
    fun `soft limiter is linear below knee and bounded for extreme inputs`() {
        assertEquals(0f, softLimitSample(0f), 1e-6f)
        assertEquals(0.5f, softLimitSample(0.5f), 1e-6f)
        assertEquals(-0.84f, softLimitSample(-0.84f), 1e-6f)
        assertTrue(softLimitSample(2.0f) in 0.85f..0.999f)
        assertTrue(softLimitSample(-10.0f) in -0.999f..-0.85f)
        assertEquals(0f, softLimitSample(Float.NaN), 1e-6f)
        assertEquals(0f, softLimitSample(Float.POSITIVE_INFINITY), 1e-6f)
    }

    @Test
    fun `desktop filter chain composes requested stages cleanly`() {
        assertEquals(
            "",
            buildDesktopAudioFilterChain(AudioNormalizationMode.Off, denoise = false, needsLimiter = false),
        )
        assertEquals(
            "lavfi=[alimiter=limit=0.95:attack=5:release=50:level=disabled]",
            buildDesktopAudioFilterChain(AudioNormalizationMode.Off, denoise = false, needsLimiter = true),
        )
        assertEquals(
            "lavfi=[highpass=f=85,afftdn=nf=-25:tn=1],lavfi=[dynaudnorm=f=150:g=15:p=0.9:m=10:s=12],lavfi=[alimiter=limit=0.95:attack=5:release=50:level=disabled]",
            buildDesktopAudioFilterChain(AudioNormalizationMode.Dynamic, denoise = true, needsLimiter = true),
        )
    }

    @Test
    fun `engine reports bypass when inactive and boosts 200 percent without overflow`() {
        val engine = AudioEnhanceEngine()
        engine.configure(sampleRate = 48_000, channelCount = 2)
        assertTrue(engine.isBypass(1f, AudioNormalizationMode.Off, 0.0, denoise = false))
        assertFalse(engine.isBypass(1.5f, AudioNormalizationMode.Off, 0.0, denoise = false))
        assertFalse(engine.isBypass(1f, AudioNormalizationMode.Dynamic, 0.0, denoise = false))
        assertFalse(engine.isBypass(1f, AudioNormalizationMode.Off, 0.0, denoise = true))

        // Hot sine wave at 0.7 amplitude boosted 200% -> must be louder yet strictly within Short bounds
        val frames = 4800 // 100ms
        val input = ShortArray(frames * 2) { i ->
            val frame = i / 2
            (0.7 * 32767.0 * sin(2.0 * PI * 440.0 * frame / 48_000.0)).toInt().toShort()
        }
        val boosted = input.copyOf()
        engine.processInterleaved16Bit(
            samples = boosted,
            frameCount = frames,
            volumeBoost = 2f,
            normalization = AudioNormalizationMode.Off,
            loudnessGainDb = 0.0,
            denoise = false,
        )
        val inRms = rmsOf(input, startFrame = 2400, channels = 2)
        val outRms = rmsOf(boosted, startFrame = 2400, channels = 2)
        assertTrue("200% boost should increase RMS (in=$inRms out=$outRms)", outRms > inRms * 1.2)
        assertTrue("Peak must stay bounded without wraparound", boosted.maxOf { abs(it.toInt()) } <= 32767)
    }

    @Test
    fun `engine handles silence, dynamic drc, and stft denoising on sine plus white noise cleanly`() {
        val engine = AudioEnhanceEngine()
        engine.configure(sampleRate = 48_000, channelCount = 1)

        // 1. Pure silence stays silent under Dynamic DRC + Denoise + 200% boost
        val silence = ShortArray(4800)
        engine.processInterleaved16Bit(
            samples = silence,
            frameCount = silence.size,
            volumeBoost = 2f,
            normalization = AudioNormalizationMode.Dynamic,
            loudnessGainDb = 6.0,
            denoise = true,
        )
        assertEquals(0, silence.maxOf { abs(it.toInt()) })

        // 2. Quiet speech-like sine (-30 dBFS) gets lifted by Dynamic DRC
        engine.resetState()
        val quietFrames = 24_000 // 500ms
        val quietSine = ShortArray(quietFrames) { i ->
            (0.03 * 32767.0 * sin(2.0 * PI * 600.0 * i / 48_000.0)).toInt().toShort()
        }
        val drcOut = quietSine.copyOf()
        engine.processInterleaved16Bit(
            samples = drcOut,
            frameCount = quietFrames,
            volumeBoost = 1f,
            normalization = AudioNormalizationMode.Dynamic,
            loudnessGainDb = 0.0,
            denoise = false,
        )
        val quietInRms = rmsOf(quietSine, startFrame = 12_000, channels = 1)
        val drcOutRms = rmsOf(drcOut, startFrame = 12_000, channels = 1)
        assertTrue("Dynamic DRC should lift quiet signal (in=$quietInRms out=$drcOutRms)", drcOutRms > quietInRms * 1.3)

        // 3. Sine + white noise + 50Hz hum under denoise: stays finite, reduces noise floor during noise-only tail
        engine.resetState()
        val rng = Random(42)
        val totalFrames = 24_000 // 500ms: first 250ms noise+50Hz hum, next 250ms 1kHz tone + noise
        val noisy = ShortArray(totalFrames) { i ->
            val hum = 0.08 * sin(2.0 * PI * 50.0 * i / 48_000.0)
            val white = (rng.nextDouble() * 2.0 - 1.0) * 0.05
            val tone = if (i >= 12_000) 0.35 * sin(2.0 * PI * 1000.0 * i / 48_000.0) else 0.0
            ((hum + white + tone) * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
        }
        val denoised = noisy.copyOf()
        engine.processInterleaved16Bit(
            samples = denoised,
            frameCount = totalFrames,
            volumeBoost = 1f,
            normalization = AudioNormalizationMode.Off,
            loudnessGainDb = 0.0,
            denoise = true,
        )
        val rawNoiseRms = rmsOf(noisy, startFrame = 4_800, endFrame = 11_000, channels = 1)
        val cleanNoiseRms = rmsOf(denoised, startFrame = 4_800, endFrame = 11_000, channels = 1)
        val toneOutRms = rmsOf(denoised, startFrame = 14_000, endFrame = 23_000, channels = 1)
        assertTrue(
            "Denoise should noticeably attenuate 50Hz hum + stationary white noise (raw=$rawNoiseRms clean=$cleanNoiseRms)",
            cleanNoiseRms < rawNoiseRms * 0.6,
        )
        assertTrue(
            "1kHz voice-band tone should be preserved above attenuated noise (tone=$toneOutRms noise=$cleanNoiseRms)",
            toneOutRms > cleanNoiseRms * 2.5,
        )
    }

    @Test
    fun `float32 engine path matches boost soft-limiting drc denoise and sanitizes non-finite input`() {
        val engine = AudioEnhanceEngine()
        engine.configure(sampleRate = 48_000, channelCount = 2)

        val frames = 4800
        val input = FloatArray(frames * 2) { i ->
            val frame = i / 2
            (0.7 * sin(2.0 * PI * 440.0 * frame / 48_000.0)).toFloat()
        }
        val boosted = input.copyOf()
        boosted[0] = Float.NaN
        boosted[1] = Float.POSITIVE_INFINITY
        engine.processInterleavedFloat32(
            samples = boosted,
            frameCount = frames,
            volumeBoost = 2f,
            normalization = AudioNormalizationMode.Off,
            loudnessGainDb = 0.0,
            denoise = false,
        )
        assertTrue("All float32 outputs must remain finite", boosted.all { it.isFinite() })
        assertTrue("Soft limiter must cap float32 peak below 1.0", boosted.maxOf { abs(it) } <= 0.9995f)
        val inRms = rmsOfFloat(input, startFrame = 2400, channels = 2)
        val outRms = rmsOfFloat(boosted, startFrame = 2400, channels = 2)
        assertTrue("200% float32 boost should increase RMS (in=$inRms out=$outRms)", outRms > inRms * 1.2)

        // Quiet speech-like sine lifted by Dynamic DRC + 50Hz hum & white noise attenuated by denoise
        engine.configure(sampleRate = 48_000, channelCount = 1)
        val rng = Random(7)
        val totalFrames = 24_000
        val noisy = FloatArray(totalFrames) { i ->
            val hum = 0.08 * sin(2.0 * PI * 50.0 * i / 48_000.0)
            val white = (rng.nextDouble() * 2.0 - 1.0) * 0.05
            val tone = if (i >= 12_000) 0.35 * sin(2.0 * PI * 1000.0 * i / 48_000.0) else 0.0
            (hum + white + tone).toFloat()
        }
        val denoised = noisy.copyOf()
        engine.processInterleavedFloat32(
            samples = denoised,
            frameCount = totalFrames,
            volumeBoost = 1f,
            normalization = AudioNormalizationMode.Dynamic,
            loudnessGainDb = 0.0,
            denoise = true,
        )
        val rawNoiseRms = rmsOfFloat(noisy, startFrame = 4_800, endFrame = 11_000, channels = 1)
        val cleanNoiseRms = rmsOfFloat(denoised, startFrame = 4_800, endFrame = 11_000, channels = 1)
        val toneOutRms = rmsOfFloat(denoised, startFrame = 14_000, endFrame = 23_000, channels = 1)
        assertTrue("Float32 outputs must be bounded", denoised.maxOf { abs(it) } <= 0.9995f)
        assertTrue(
            "Float32 denoise should attenuate 50Hz hum + white noise (raw=$rawNoiseRms clean=$cleanNoiseRms)",
            cleanNoiseRms < rawNoiseRms * 0.65,
        )
        assertTrue(
            "Float32 1kHz tone should remain well above noise floor (tone=$toneOutRms noise=$cleanNoiseRms)",
            toneOutRms > cleanNoiseRms * 2.5,
        )
    }

    @Test
    fun `whistle suppressor attenuates 4kHz high-Q spike while preserving broadband vowel body`() {
        val sr = 48_000
        val frames = sr // 1.0s
        val engine = AudioEnhanceEngine().apply { configure(sr, channelCount = 2) }

        // Speech-like vowel formant cluster (broadband ~100Hz formant around 500Hz) + piercing narrowband 4050Hz whistle
        val input = FloatArray(frames * 2)
        for (i in 0 until frames) {
            val t = i.toDouble() / sr
            val vowel = 0.12 * sin(2.0 * PI * 250.0 * t) +
                0.08 * sin(2.0 * PI * 455.0 * t) +
                0.12 * sin(2.0 * PI * 500.0 * t) +
                0.08 * sin(2.0 * PI * 545.0 * t) +
                0.07 * sin(2.0 * PI * 750.0 * t)
            val whistle = if (i in (sr / 4) until (3 * sr / 4)) {
                0.18 * sin(2.0 * PI * 4050.0 * t)
            } else {
                0.0
            }
            val s = (vowel + whistle).toFloat()
            input[i * 2] = s
            input[i * 2 + 1] = s
        }

        val out = input.copyOf()
        engine.processInterleavedFloat32(
            samples = out,
            frameCount = frames,
            volumeBoost = 1f,
            normalization = AudioNormalizationMode.Off,
            loudnessGainDb = 0.0,
            denoise = true,
        )

        // Measure 4050Hz whistle tone vs 500Hz vowel tone via Goertzel/DFT projection in [0.35s, 0.65s]
        val start = (sr * 0.35).toInt()
        val end = (sr * 0.65).toInt()
        val inWhistle = toneAmplitude(input, sr, 4050.0, start, end, channels = 2)
        val outWhistle = toneAmplitude(out, sr, 4050.0, start, end, channels = 2)
        val inVowel = toneAmplitude(input, sr, 500.0, start, end, channels = 2)
        val outVowel = toneAmplitude(out, sr, 500.0, start, end, channels = 2)

        assertTrue(
            "4050Hz high-Q whistle should be strongly attenuated (in=$inWhistle out=$outWhistle)",
            outWhistle < inWhistle * 0.35,
        )
        assertTrue(
            "500Hz vowel fundamental must remain intact (in=$inVowel out=$outVowel)",
            outVowel > inVowel * 0.85,
        )
    }

    @Test
    fun `hot video with EBU R128 and dynamic drc avoids double attenuation and pause noise pumping`() {
        val sr = 48_000
        val engine = AudioEnhanceEngine().apply { configure(sr, channelCount = 2) }

        // Mimic BV1caW46zEVq (-8.5 LUFS speech -> -5.4 dB static EBU R128 gain) with speech + noisy pause
        // 0.0..0.8s hot speech (~-9 dBFS RMS), 0.8..1.6s pause with -40 dBFS room noise
        val frames = (sr * 1.6).toInt()
        val rng = Random(123)
        val input = FloatArray(frames * 2)
        for (i in 0 until frames) {
            val t = i.toDouble() / sr
            val noise = (rng.nextDouble() * 2.0 - 1.0) * 0.014 // ~-42 dBFS RMS
            val speech = if (i < (sr * 0.8).toInt()) {
                0.35 * sin(2.0 * PI * 320.0 * t) + 0.25 * sin(2.0 * PI * 640.0 * t)
            } else {
                0.0
            }
            val s = (speech + noise).toFloat()
            input[i * 2] = s
            input[i * 2 + 1] = s
        }

        val dynamicOut = input.copyOf()
        engine.processInterleavedFloat32(
            samples = dynamicOut,
            frameCount = frames,
            volumeBoost = 1f,
            normalization = AudioNormalizationMode.Dynamic,
            loudnessGainDb = -5.4,
            denoise = false,
        )

        val speechInRms = rmsOfFloat(input, startFrame = sr / 4, endFrame = (sr * 0.75).toInt(), channels = 2)
        val speechOutRms = rmsOfFloat(dynamicOut, startFrame = sr / 4, endFrame = (sr * 0.75).toInt(), channels = 2)
        // Expected static -5.4 dB gain is ~0.537; post-norm RMS (~0.16) sits in DRC deadband -> no extra -6 dB crush
        val speechRatio = speechOutRms / speechInRms
        assertTrue(
            "Hot video speech should not suffer double attenuation (ratio=$speechRatio, expected ~0.48..0.65)",
            speechRatio in 0.45..0.70,
        )

        val pauseInRms = rmsOfFloat(input, startFrame = sr, endFrame = (sr * 1.55).toInt(), channels = 2)
        val pauseOutRms = rmsOfFloat(dynamicOut, startFrame = sr, endFrame = (sr * 1.55).toInt(), channels = 2)
        val pauseRatio = pauseOutRms / pauseInRms
        assertTrue(
            "Pause noise floor must not be pumped above static norm gain (pauseRatio=$pauseRatio speechRatio=$speechRatio)",
            pauseRatio <= speechRatio * 1.15,
        )
    }

    @Test
    fun `cold start with immediate speech at t=0 preserves opening voice and handles 44_1kHz and 96kHz`() {
        // Immediate speech at t=0 (no silent intro): voice must not be absorbed into noise floor
        val sr48 = 48_000
        val engine = AudioEnhanceEngine().apply { configure(sr48, channelCount = 2) }
        val frames = sr48 / 2 // 500ms
        val speech = FloatArray(frames * 2) { idx ->
            val f = idx / 2
            val t = f.toDouble() / sr48
            (0.28 * sin(2.0 * PI * 300.0 * t) + 0.18 * sin(2.0 * PI * 700.0 * t)).toFloat()
        }
        val out = speech.copyOf()
        engine.processInterleavedFloat32(
            samples = out,
            frameCount = frames,
            volumeBoost = 1f,
            normalization = AudioNormalizationMode.Off,
            loudnessGainDb = 0.0,
            denoise = true,
        )
        // Skip 512-sample STFT algorithmic latency (~10.7ms) and check opening 50ms..450ms preservation
        val inOpeningRms = rmsOfFloat(speech, startFrame = 2400, endFrame = 21_600, channels = 2)
        val outOpeningRms = rmsOfFloat(out, startFrame = 2400, endFrame = 21_600, channels = 2)
        assertTrue(
            "Cold-start speech at t=0 must not be swallowed (in=$inOpeningRms out=$outOpeningRms)",
            outOpeningRms > inOpeningRms * 0.85,
        )

        // Multi-sample-rate safety: 8kHz, 44.1kHz, 96kHz must stay finite, bounded, and preserve speech
        for (sr in intArrayOf(8_000, 44_100, 96_000)) {
            val srEngine = AudioEnhanceEngine().apply { configure(sr, channelCount = 2) }
            val n = (sr * 0.25).toInt()
            val buf = FloatArray(n * 2) { idx ->
                val f = idx / 2
                val t = f.toDouble() / sr
                (0.25 * sin(2.0 * PI * 440.0 * t) + 0.15 * sin(2.0 * PI * 3800.0 * t)).toFloat()
            }
            srEngine.processInterleavedFloat32(
                samples = buf,
                frameCount = n,
                volumeBoost = 1.5f,
                normalization = AudioNormalizationMode.Dynamic,
                loudnessGainDb = -3.0,
                denoise = true,
            )
            assertTrue("Output at ${sr}Hz must remain finite", buf.all { it.isFinite() })
            assertTrue("Output at ${sr}Hz must stay bounded", buf.maxOf { abs(it) } <= 0.9995f)
            val rms = rmsOfFloat(buf, startFrame = n / 3, endFrame = n - 64, channels = 2)
            assertTrue("Output at ${sr}Hz must remain audible (rms=$rms)", rms > 0.05)
        }
    }

    @Test
    fun `mid-speech denoise toggle converges quickly and suppresses broadband hiss by over 12 dB`() {
        val sr = 48_000
        // 0.0..0.4s: active speech + -26 dBFS hiss (cold start lands directly on speech)
        // 0.4..1.4s: pause with -26 dBFS hiss
        // 1.4..1.9s: speech + -26 dBFS hiss
        val frames = (sr * 1.9).toInt()
        val rng = Random(2026)
        val input = FloatArray(frames * 2)
        for (i in 0 until frames) {
            val t = i.toDouble() / sr
            val hiss = (rng.nextDouble() * 2.0 - 1.0) * 0.085 // ~-26 dBFS RMS broadband hiss
            val talking = i < (sr * 0.4).toInt() || i >= (sr * 1.4).toInt()
            val speech = if (talking) {
                0.24 * sin(2.0 * PI * 320.0 * t) + 0.16 * sin(2.0 * PI * 680.0 * t)
            } else {
                0.0
            }
            val s = (speech + hiss).toFloat()
            input[i * 2] = s
            input[i * 2 + 1] = s
        }

        val out = input.copyOf()
        val engine = AudioEnhanceEngine().apply { configure(sr, channelCount = 2) }
        engine.processInterleavedFloat32(
            samples = out,
            frameCount = frames,
            volumeBoost = 1f,
            normalization = AudioNormalizationMode.Off,
            loudnessGainDb = 0.0,
            denoise = true,
        )

        val rawHissRms = rmsOfFloat(input, startFrame = (sr * 0.9).toInt(), endFrame = (sr * 1.35).toInt(), channels = 2)
        val cleanHissRms = rmsOfFloat(out, startFrame = (sr * 0.9).toInt(), endFrame = (sr * 1.35).toInt(), channels = 2)
        assertTrue(
            "Mid-speech toggle should suppress -26 dBFS pause hiss by >12 dB within 1s (raw=$rawHissRms clean=$cleanHissRms)",
            cleanHissRms < rawHissRms * 0.25,
        )

        val rawSpeechRms = rmsOfFloat(input, startFrame = (sr * 1.5).toInt(), endFrame = (sr * 1.85).toInt(), channels = 2)
        val cleanSpeechRms = rmsOfFloat(out, startFrame = (sr * 1.5).toInt(), endFrame = (sr * 1.85).toInt(), channels = 2)
        assertTrue(
            "Speech after noise convergence must stay clear (raw=$rawSpeechRms clean=$cleanSpeechRms)",
            cleanSpeechRms > rawSpeechRms * 0.72,
        )
    }

    private fun toneAmplitude(
        samples: FloatArray,
        sampleRate: Int,
        freqHz: Double,
        startFrame: Int,
        endFrame: Int,
        channels: Int,
    ): Double {
        var cosSum = 0.0
        var sinSum = 0.0
        val count = (endFrame - startFrame).coerceAtLeast(1)
        for (f in startFrame until endFrame) {
            val v = samples[f * channels].toDouble()
            val phase = 2.0 * PI * freqHz * f / sampleRate
            cosSum += v * kotlin.math.cos(phase)
            sinSum += v * sin(phase)
        }
        return 2.0 * sqrt(cosSum * cosSum + sinSum * sinSum) / count
    }

    private fun rmsOfFloat(
        samples: FloatArray,
        startFrame: Int,
        endFrame: Int = samples.size,
        channels: Int,
    ): Double {
        val start = startFrame * channels
        val end = minOf(endFrame * channels, samples.size)
        var sum = 0.0
        for (i in start until end) {
            val v = samples[i].toDouble()
            sum += v * v
        }
        val n = (end - start).coerceAtLeast(1)
        return sqrt(sum / n)
    }

    private fun rmsOf(
        samples: ShortArray,
        startFrame: Int,
        endFrame: Int = samples.size,
        channels: Int,
    ): Double {
        val start = startFrame * channels
        val end = minOf(endFrame * channels, samples.size)
        var sum = 0.0
        for (i in start until end) {
            val v = samples[i].toDouble() / 32768.0
            sum += v * v
        }
        val n = (end - start).coerceAtLeast(1)
        return sqrt(sum / n)
    }
}
