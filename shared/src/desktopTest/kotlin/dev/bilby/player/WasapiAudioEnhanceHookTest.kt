package dev.bilby.player

import dev.bilby.data.AudioNormalizationMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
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
import java.lang.foreign.ValueLayout.JAVA_SHORT_UNALIGNED
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class WasapiAudioEnhanceHookTest {

    @Test
    fun `parses WAVEFORMATEX and WAVEFORMATEXTENSIBLE accurately`() {
        Arena.ofConfined().use { arena ->
            // 1. WAVE_FORMAT_IEEE_FLOAT 48kHz stereo
            val floatFmt = arena.allocate(18L)
            floatFmt.set(JAVA_SHORT_UNALIGNED, 0L, 3.toShort()) // WAVE_FORMAT_IEEE_FLOAT
            floatFmt.set(JAVA_SHORT_UNALIGNED, 2L, 2.toShort()) // stereo
            floatFmt.set(JAVA_INT_UNALIGNED, 4L, 48_000)
            floatFmt.set(JAVA_SHORT_UNALIGNED, 12L, 8.toShort())
            floatFmt.set(JAVA_SHORT_UNALIGNED, 14L, 32.toShort())
            floatFmt.set(JAVA_SHORT_UNALIGNED, 16L, 0.toShort())
            val parsedFloat = WasapiAudioEnhanceHook.parseWaveFormat(floatFmt)
            assertEquals(
                WasapiAudioFormat(48_000, 2, 32, 8, WasapiSampleEncoding.FLOAT32),
                parsedFloat,
            )
            assertTrue(parsedFloat!!.isProcessable)

            // 2. WAVE_FORMAT_EXTENSIBLE with KSDATAFORMAT_SUBTYPE_IEEE_FLOAT (standard Windows shared mix format)
            val extFloat = arena.allocate(40L)
            extFloat.set(JAVA_SHORT_UNALIGNED, 0L, 0xFFFE.toShort())
            extFloat.set(JAVA_SHORT_UNALIGNED, 2L, 2.toShort())
            extFloat.set(JAVA_INT_UNALIGNED, 4L, 48_000)
            extFloat.set(JAVA_SHORT_UNALIGNED, 12L, 8.toShort())
            extFloat.set(JAVA_SHORT_UNALIGNED, 14L, 32.toShort())
            extFloat.set(JAVA_SHORT_UNALIGNED, 16L, 22.toShort())
            writeGuid(extFloat.asSlice(24L, 16L), "00000003-0000-0010-8000-00aa00389b71")
            val parsedExtFloat = WasapiAudioEnhanceHook.parseWaveFormat(extFloat)
            assertEquals(WasapiSampleEncoding.FLOAT32, parsedExtFloat?.encoding)
            assertTrue(parsedExtFloat!!.isProcessable)

            // 3. WAVE_FORMAT_EXTENSIBLE with KSDATAFORMAT_SUBTYPE_PCM 24-bit
            val extPcm24 = arena.allocate(40L)
            extPcm24.set(JAVA_SHORT_UNALIGNED, 0L, 0xFFFE.toShort())
            extPcm24.set(JAVA_SHORT_UNALIGNED, 2L, 2.toShort())
            extPcm24.set(JAVA_INT_UNALIGNED, 4L, 44_100)
            extPcm24.set(JAVA_SHORT_UNALIGNED, 12L, 6.toShort())
            extPcm24.set(JAVA_SHORT_UNALIGNED, 14L, 24.toShort())
            extPcm24.set(JAVA_SHORT_UNALIGNED, 16L, 22.toShort())
            writeGuid(extPcm24.asSlice(24L, 16L), "00000001-0000-0010-8000-00aa00389b71")
            val parsedPcm24 = WasapiAudioEnhanceHook.parseWaveFormat(extPcm24)
            assertEquals(WasapiSampleEncoding.PCM24, parsedPcm24?.encoding)
            assertTrue(parsedPcm24!!.isProcessable)

            // 4. S/PDIF / unknown bitstream tag -> UNSUPPORTED (passthrough)
            val spdif = arena.allocate(18L)
            spdif.set(JAVA_SHORT_UNALIGNED, 0L, 0x0092.toShort())
            spdif.set(JAVA_SHORT_UNALIGNED, 2L, 2.toShort())
            spdif.set(JAVA_INT_UNALIGNED, 4L, 48_000)
            spdif.set(JAVA_SHORT_UNALIGNED, 12L, 4.toShort())
            spdif.set(JAVA_SHORT_UNALIGNED, 14L, 16.toShort())
            val parsedSpdif = WasapiAudioEnhanceHook.parseWaveFormat(spdif)
            assertEquals(WasapiSampleEncoding.UNSUPPORTED, parsedSpdif?.encoding)
            assertFalse(parsedSpdif!!.isProcessable)
        }
    }

    @Test
    fun `processWasapiBuffer processes float32 pcm16 pcm24 pcm32 in-place and skips bypass`() {
        val scratch = AudioRenderScratch()
        val frames = 2400 // 50ms @ 48kHz
        val activeConfig = DesktopAudioEnhanceConfig(
            volumeBoost = 2f,
            normalization = AudioNormalizationMode.Off,
            loudnessGainDb = 0.0,
            denoise = false,
        )
        val bypassConfig = DesktopAudioEnhanceConfig()

        Arena.ofConfined().use { arena ->
            // Bypass: zero writes, returns false
            val engine = AudioEnhanceEngine().apply { configure(48_000, 2) }
            val floatFmt = WasapiAudioFormat(48_000, 2, 32, 8, WasapiSampleEncoding.FLOAT32)
            val floatBuf = arena.allocate(frames.toLong() * 8L)
            for (i in 0 until frames * 2) {
                floatBuf.setAtIndex(JAVA_FLOAT_UNALIGNED, i.toLong(), 0.25f)
            }
            assertFalse(WasapiAudioEnhanceHook.processWasapiBuffer(floatBuf, frames, floatFmt, engine, bypassConfig, scratch))
            assertEquals(0.25f, floatBuf.getAtIndex(JAVA_FLOAT_UNALIGNED, 0L), 1e-6f)

            // Active FLOAT32 200% boost + soft limit on hot 0.7 sine
            for (f in 0 until frames) {
                val v = (0.7 * sin(2.0 * PI * 440.0 * f / 48_000.0)).toFloat()
                floatBuf.setAtIndex(JAVA_FLOAT_UNALIGNED, (f * 2).toLong(), v)
                floatBuf.setAtIndex(JAVA_FLOAT_UNALIGNED, (f * 2 + 1).toLong(), v)
            }
            assertTrue(WasapiAudioEnhanceHook.processWasapiBuffer(floatBuf, frames, floatFmt, engine, activeConfig, scratch))
            var maxAbs = 0f
            for (i in frames until frames * 2) {
                val v = abs(floatBuf.getAtIndex(JAVA_FLOAT_UNALIGNED, i.toLong()))
                if (v > maxAbs) maxAbs = v
            }
            assertTrue("Boosted float32 peak should exceed 0.85 and stay < 1.0 (got $maxAbs)", maxAbs in 0.85f..0.9995f)

            // Active PCM16
            val pcm16Engine = AudioEnhanceEngine().apply { configure(48_000, 1) }
            val pcm16Fmt = WasapiAudioFormat(48_000, 1, 16, 2, WasapiSampleEncoding.PCM16)
            val pcm16Buf = arena.allocate(frames.toLong() * 2L)
            for (f in 0 until frames) {
                val s = (0.25 * 32767.0 * sin(2.0 * PI * 440.0 * f / 48_000.0)).toInt().toShort()
                pcm16Buf.setAtIndex(JAVA_SHORT_UNALIGNED, f.toLong(), s)
            }
            assertTrue(WasapiAudioEnhanceHook.processWasapiBuffer(pcm16Buf, frames, pcm16Fmt, pcm16Engine, activeConfig, scratch))
            val tailPeak16 = (frames / 2 until frames).maxOf { abs(pcm16Buf.getAtIndex(JAVA_SHORT_UNALIGNED, it.toLong()).toInt()) }
            assertTrue("Boosted PCM16 tail peak should be boosted above 11000 (got $tailPeak16)", tailPeak16 > 11_000)

            // Active PCM24
            val pcm24Engine = AudioEnhanceEngine().apply { configure(48_000, 1) }
            val pcm24Fmt = WasapiAudioFormat(48_000, 1, 24, 3, WasapiSampleEncoding.PCM24)
            val pcm24Buf = arena.allocate(frames.toLong() * 3L)
            for (f in 0 until frames) {
                val v = (0.25 * 8388607.0 * sin(2.0 * PI * 440.0 * f / 48_000.0)).toInt()
                pcm24Buf.set(JAVA_BYTE, f * 3L, (v and 0xFF).toByte())
                pcm24Buf.set(JAVA_BYTE, f * 3L + 1L, ((v ushr 8) and 0xFF).toByte())
                pcm24Buf.set(JAVA_BYTE, f * 3L + 2L, ((v ushr 16) and 0xFF).toByte())
            }
            assertTrue(WasapiAudioEnhanceHook.processWasapiBuffer(pcm24Buf, frames, pcm24Fmt, pcm24Engine, activeConfig, scratch))
            val tailPeak24 = (frames / 2 until frames).maxOf { f ->
                val b0 = pcm24Buf.get(JAVA_BYTE, f * 3L).toInt() and 0xFF
                val b1 = pcm24Buf.get(JAVA_BYTE, f * 3L + 1L).toInt() and 0xFF
                val b2 = pcm24Buf.get(JAVA_BYTE, f * 3L + 2L).toInt()
                abs((b2 shl 16) or (b1 shl 8) or b0)
            }
            assertTrue("Boosted PCM24 tail peak should exceed 3_000_000 (got $tailPeak24)", tailPeak24 > 3_000_000)

            // Active PCM32
            val pcm32Engine = AudioEnhanceEngine().apply { configure(48_000, 1) }
            val pcm32Fmt = WasapiAudioFormat(48_000, 1, 32, 4, WasapiSampleEncoding.PCM32)
            val pcm32Buf = arena.allocate(frames.toLong() * 4L)
            for (f in 0 until frames) {
                val v = (0.25 * 2147483647.0 * sin(2.0 * PI * 440.0 * f / 48_000.0)).toInt()
                pcm32Buf.setAtIndex(JAVA_INT_UNALIGNED, f.toLong(), v)
            }
            assertTrue(WasapiAudioEnhanceHook.processWasapiBuffer(pcm32Buf, frames, pcm32Fmt, pcm32Engine, activeConfig, scratch))
            val tailPeak32 = (frames / 2 until frames).maxOf { abs(pcm32Buf.getAtIndex(JAVA_INT_UNALIGNED, it.toLong()).toLong()) }
            assertTrue("Boosted PCM32 tail peak should exceed 800_000_000 (got $tailPeak32)", tailPeak32 > 800_000_000L)
        }
    }

    @Test
    fun `live Windows COM CoRegisterClassObject intercepts WASAPI render client across STA threads`() {
        assumeTrue(System.getProperty("os.name").orEmpty().contains("Windows", ignoreCase = true))
        assertTrue("WasapiAudioEnhanceHook should install cleanly on Windows", WasapiAudioEnhanceHook.ensureInstalled())

        WasapiAudioEnhanceHook.resetDiagnosticsForTest()
        WasapiAudioEnhanceHook.updateConfig(
            DesktopAudioEnhanceConfig(
                volumeBoost = 1.8f,
                normalization = AudioNormalizationMode.Dynamic,
                loudnessGainDb = 0.0,
                denoise = true,
            ),
        )

        val failure = AtomicReference<Throwable?>()
        val skippedNoEndpoint = AtomicReference(false)
        val done = CountDownLatch(1)

        // Mimic libmpv's AudioThread: fresh STA thread (COINIT_APARTMENTTHREADED = 2) creating CLSID_MMDeviceEnumerator -> IAudioClient -> IAudioRenderClient
        Thread({
            var comInit = false
            try {
                val linker = Linker.nativeLinker()
                val ole32 = SymbolLookup.libraryLookup("ole32", Arena.global())
                val coInit = linker.downcallHandle(ole32.find("CoInitializeEx").orElseThrow(), FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT))
                val coUninit = linker.downcallHandle(ole32.find("CoUninitialize").orElseThrow(), FunctionDescriptor.ofVoid())
                val coCreate = linker.downcallHandle(
                    ole32.find("CoCreateInstance").orElseThrow(),
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS),
                )
                val coTaskMemFree = linker.downcallHandle(ole32.find("CoTaskMemFree").orElseThrow(), FunctionDescriptor.ofVoid(ADDRESS))

                val hrInit = coInit.invokeExact(MemorySegment.NULL, 2) as Int // COINIT_APARTMENTTHREADED (STA)
                if (hrInit == 0 || hrInit == 1) comInit = true

                Arena.ofConfined().use { arena ->
                    val clsidEnum = allocGuid(arena, "bcde0395-e52f-467c-8e3d-c4579291692e")
                    val iidEnum = allocGuid(arena, "a95664d2-9614-4f35-a746-de8db63617e6")
                    val iidAudioClient = allocGuid(arena, "1cb9ad4c-dbfa-4c32-b178-c2f568a703b2")
                    val iidRenderClient = allocGuid(arena, "f294acfc-3146-4483-a7bf-addca7c260e2")

                    val outEnum = arena.allocate(ADDRESS)
                    val hrEnum = coCreate.invokeExact(clsidEnum, MemorySegment.NULL, 1, iidEnum, outEnum) as Int
                    assertEquals("CoCreateInstance(CLSID_MMDeviceEnumerator) must succeed", 0, hrEnum)
                    val enumerator = outEnum.get(ADDRESS, 0L)
                    assertTrue(enumerator != MemorySegment.NULL)

                    try {
                        val outDev = arena.allocate(ADDRESS)
                        val getDefault = vtable(enumerator, 4, FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS))
                        val hrDev = getDefault.invokeExact(enumerator, 0, 0, outDev) as Int // eRender=0, eConsole=0
                        if (hrDev < 0) {
                            // Headless Windows runner without an audio endpoint
                            skippedNoEndpoint.set(true)
                            return@use
                        }
                        val device = outDev.get(ADDRESS, 0L)
                        try {
                            val outClient = arena.allocate(ADDRESS)
                            val activate = vtable(device, 3, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS))
                            val hrClient = activate.invokeExact(device, iidAudioClient, 1, MemorySegment.NULL, outClient) as Int
                            assertEquals("IMMDevice::Activate(IID_IAudioClient) must succeed", 0, hrClient)
                            val audioClient = outClient.get(ADDRESS, 0L)
                            try {
                                val outMixFmt = arena.allocate(ADDRESS)
                                val getMixFormat = vtable(audioClient, 8, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS))
                                val hrMix = getMixFormat.invokeExact(audioClient, outMixFmt) as Int
                                assertEquals("IAudioClient::GetMixFormat must succeed", 0, hrMix)
                                val mixFmt = outMixFmt.get(ADDRESS, 0L)
                                try {
                                    val parsed = WasapiAudioEnhanceHook.parseWaveFormat(mixFmt)
                                    assertNotNull("Windows mix format should parse cleanly", parsed)
                                    assertTrue("Windows mix format should be processable ($parsed)", parsed!!.isProcessable)

                                    val initialize = vtable(
                                        audioClient,
                                        3,
                                        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, JAVA_LONG, JAVA_LONG, ADDRESS, ADDRESS),
                                    )
                                    val hrAcInit = initialize.invokeExact(
                                        audioClient,
                                        0, // AUDCLNT_SHAREMODE_SHARED
                                        0,
                                        200_000L, // 20ms
                                        0L,
                                        mixFmt,
                                        MemorySegment.NULL,
                                    ) as Int
                                    assertEquals("IAudioClient::Initialize must succeed", 0, hrAcInit)

                                    val outRender = arena.allocate(ADDRESS)
                                    val getService = vtable(audioClient, 14, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS))
                                    val hrRender = getService.invokeExact(audioClient, iidRenderClient, outRender) as Int
                                    assertEquals("IAudioClient::GetService(IAudioRenderClient) must succeed", 0, hrRender)
                                    val renderClient = outRender.get(ADDRESS, 0L)
                                    try {
                                        val outData = arena.allocate(ADDRESS)
                                        val getBuffer = vtable(renderClient, 3, FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS))
                                        val releaseBuffer = vtable(renderClient, 4, FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT))
                                        val reset = vtable(audioClient, 12, FunctionDescriptor.of(JAVA_INT, ADDRESS))

                                        val framesToWrite = 256
                                        val hrBuf = getBuffer.invokeExact(renderClient, framesToWrite, outData) as Int
                                        assertEquals("IAudioRenderClient::GetBuffer must succeed", 0, hrBuf)
                                        val dataPtr = outData.get(ADDRESS, 0L).reinterpret(framesToWrite.toLong() * parsed.blockAlign.toLong())
                                        // Fill silent zeros (non-silent flag 0 so AudioEnhanceEngine runs without producing audible sound!)
                                        dataPtr.fill(0.toByte())
                                        val hrRel = releaseBuffer.invokeExact(renderClient, framesToWrite, 0) as Int
                                        assertEquals("IAudioRenderClient::ReleaseBuffer must succeed", 0, hrRel)

                                        val hrReset = reset.invokeExact(audioClient) as Int
                                        assertEquals("IAudioClient::Reset must succeed", 0, hrReset)
                                    } finally {
                                        release(renderClient)
                                    }
                                } finally {
                                    coTaskMemFree.invokeExact(mixFmt)
                                }
                            } finally {
                                release(audioClient)
                            }
                        } finally {
                            release(device)
                        }
                    } finally {
                        release(enumerator)
                    }
                }
            } catch (t: Throwable) {
                failure.set(t)
            } finally {
                if (comInit) {
                    runCatching {
                        val ole32 = SymbolLookup.libraryLookup("ole32", Arena.global())
                        Linker.nativeLinker().downcallHandle(ole32.find("CoUninitialize").orElseThrow(), FunctionDescriptor.ofVoid()).invokeExact()
                    }
                }
                WasapiAudioEnhanceHook.updateConfig(DesktopAudioEnhanceConfig())
                done.countDown()
            }
        }, "test-wasapi-mta-client").start()

        try {
            assertTrue("WASAPI MTA client test timed out", done.await(10, TimeUnit.SECONDS))
            failure.get()?.let { throw it }
            assumeTrue("No active Windows audio endpoint on this host", !skippedNoEndpoint.get())
            assertTrue("Hook should observe ReleaseBuffer (got ${WasapiAudioEnhanceHook.observedBuffers})", WasapiAudioEnhanceHook.observedBuffers >= 1)
            assertTrue("Hook should process buffer via AudioEnhanceEngine (got ${WasapiAudioEnhanceHook.processedBuffers})", WasapiAudioEnhanceHook.processedBuffers >= 1)
            assertTrue("Hook should observe IAudioClient::Reset (got ${WasapiAudioEnhanceHook.clientResets})", WasapiAudioEnhanceHook.clientResets >= 1)
        } finally {
            WasapiAudioEnhanceHook.uninstall()
            assertFalse("WasapiAudioEnhanceHook should revoke COM class object cleanly", WasapiAudioEnhanceHook.isInstalled)
        }
    }

    private fun vtable(instance: MemorySegment, slot: Int, desc: FunctionDescriptor) =
        Linker.nativeLinker().downcallHandle(
            instance.reinterpret(ADDRESS.byteSize())
                .get(ADDRESS, 0L)
                .reinterpret(ADDRESS.byteSize() * (slot + 1).toLong())
                .getAtIndex(ADDRESS, slot.toLong()),
            desc,
        )

    private fun release(instance: MemorySegment) {
        if (instance == MemorySegment.NULL || instance.address() == 0L) return
        vtable(instance, 2, FunctionDescriptor.of(JAVA_INT, ADDRESS)).invokeExact(instance) as Int
    }

    private fun allocGuid(arena: Arena, spec: String): MemorySegment {
        val seg = arena.allocate(16L)
        writeGuid(seg, spec)
        return seg
    }

    private fun writeGuid(seg: MemorySegment, spec: String) {
        val uuid = UUID.fromString(spec)
        val msb = uuid.mostSignificantBits
        val lsb = uuid.leastSignificantBits
        seg.set(JAVA_INT_UNALIGNED, 0L, (msb ushr 32).toInt())
        seg.set(JAVA_SHORT_UNALIGNED, 4L, ((msb ushr 16) and 0xFFFF).toShort())
        seg.set(JAVA_SHORT_UNALIGNED, 6L, (msb and 0xFFFF).toShort())
        for (i in 0 until 8) {
            seg.set(JAVA_BYTE, 8L + i, ((lsb ushr (56 - i * 8)) and 0xFF).toByte())
        }
    }
}
