package dev.bilby.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.FlacStreamMetadata
import androidx.media3.extractor.TrackOutput
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import dev.bilby.api.BiliConstants
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 播放链路上"实际用了什么"的一手信息:解码器名、倍速算法。设置页显示这一节,出问题时它是
 * 第一手材料——"卡/烫"看解码器,"倍速音质不对"看算法和回退原因。
 */
data class PlaybackTechInfo(
    /** 如 `c2.qti.avc.decoder`(硬解)或 `c2.android.avc.decoder`(软解)。 */
    val videoDecoder: String? = null,
    val audioDecoder: String? = null,
    /** 此刻真正在做时间伸缩的算法,不是配置值——回退发生后这里会变成 Sonic。 */
    val speedAlgorithm: SpeedAlgorithm = SpeedAlgorithm.Wsola,
    /** 非 null 表示倍速回退过,内容是具体原因。UI 可以只在非 null 时显示这一行。 */
    val speedFallbackReason: String? = null,
) {
    /**
     * 硬解判定按名字前缀:`c2.android.*` 与 `OMX.google.*` 是 AOSP 的软解实现,其余是厂商的。
     * 这只用于展示——真正的硬解保证来自选流阶段(见 [DeviceCodecs]),不是这里的字符串判断。
     */
    val videoIsHardware: Boolean?
        get() = videoDecoder?.let {
            !it.startsWith("c2.android.") && !it.startsWith("OMX.google.")
        }
}

/**
 * B 站的 playurl 返回的不是标准 MPD,而是自家 JSON 里两条独立的直链(video 一条、audio 一条)。
 * PiliPlus 用 libmpv 的 `edl://` 伪协议把两者拼起来,Media3 没有对应机制,所以这里各建一条
 * ProgressiveMediaSource 再用 MergingMediaSource 合并 —— 播放器把它们当作同一条时间线的
 * 两个轨道对待,seek 与播放控制自动同步。
 *
 * 请求头挂在 DataSource 工厂上而不是逐条流设置:防盗链对两条流一视同仁,漏掉音频那条会
 * 表现为"有画面没声音",而不是明显的报错。
 */
@UnstableApi
object PlayerFactory {

    private val _techInfo = MutableStateFlow(PlaybackTechInfo())

    /** UI 观察这个。解码器名在开始解码后才有值,倍速算法在音频格式确定后才准。 */
    val techInfo: StateFlow<PlaybackTechInfo> = _techInfo.asStateFlow()

    /**
     * **只有 [AudioPlaybackService] 该调它**。全 app 一个播放器(DESIGN 2.4b),UI 要播放器就
     * 连 MediaController;再调一次这里就又有了两个会同时发声的播放器。
     */
    fun createPlayer(
        context: Context,
        mediaSourceFactory: MediaSource.Factory,
        enhanceProcessor: AudioEnhanceProcessor = AudioEnhanceProcessor(),
    ): ExoPlayer {
        DeviceCodecs.logOnce()
        val forced = SpeedAlgorithmSelector.forcedAlgorithm(context)
        if (forced != null) PlayerLog.d("倍速算法被强制为 $forced(debug 开关)")
        return ExoPlayer.Builder(context, renderersFactory(context, forced, enhanceProcessor))
            // 队列项没有 URI,能把它变成流的只有这一个工厂(见 [BilbyMediaSourceFactory])。
            .setMediaSourceFactory(mediaSourceFactory)
            .build()
            .apply { addAnalyticsListener(DecoderLogger()) }
    }

    /**
     * 显式建 [DefaultRenderersFactory] 而不是用 `ExoPlayer.Builder(context)` 的隐式默认值。
     * 三项设置里只有一项改变了行为,另外两项是把默认值写出来当契约——不写的话,以后有人
     * 顺手改成 `PREFER_SOFTWARE` 排查问题、忘了改回来,是查不出来的耗电回归。
     *
     * - **[MediaCodecSelector.DEFAULT]**:等于 `MediaCodecUtil.getDecoderInfos`,返回的是
     *   `MediaCodecList` 的原始顺序,而框架保证"好的解码器在前",Android 10 起厂商硬解
     *   (`c2.qti.*`)排在 AOSP 软解(`c2.android.*`)之前。renderer 之后只按"格式是否被支持"
     *   再稳定排一次,不改变硬/软的相对次序。**所以硬解优先是 Media3 的既有行为,不需要打开
     *   什么开关**;需要防的是被人换成 `PREFER_SOFTWARE`。
     * - **[DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF]**:默认值。扩展 renderer
     *   (libav1/ffmpeg/opus)是纯软解,而且我们的依赖里根本没有这些 aar,它们是靠反射
     *   `Class.forName` 加载的,写成 OFF 是防止将来引入某个 aar 后无声地多出一条软解路径。
     * - **`enableDecoderFallback = true`**:这一项**改变了默认行为**(默认 false)。硬解器
     *   偶尔会在 configure 阶段抛异常(厂商实现对某些分辨率/profile 的边界情况),默认行为是
     *   直接抛 `DecoderInitializationException`,在我们这儿会被 `onPlayerError` 当成取流失败
     *   跳到下一条——一条本可以软解播出来的视频被静默跳过。打开后先试下一个解码器,实在不行才报错。
     */
    private fun renderersFactory(
        context: Context,
        forced: SpeedAlgorithm?,
        enhanceProcessor: AudioEnhanceProcessor,
    ): RenderersFactory =
        object : DefaultRenderersFactory(context) {
            /**
             * 只放一个 [FlacInputSizeAudioRenderer],不调 super。
             *
             * super 在这个方法里做的另一件事是按 [EXTENSION_RENDERER_MODE] 反射加载扩展
             * renderer,而下面把它设成了 OFF —— 那段代码在这个工厂里本来就是空转。
             */
            override fun buildAudioRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                audioSink: AudioSink,
                eventHandler: Handler,
                eventListener: AudioRendererEventListener,
                out: ArrayList<Renderer>,
            ) {
                out.add(
                    FlacInputSizeAudioRenderer(
                        context,
                        codecAdapterFactory,
                        mediaCodecSelector,
                        enableDecoderFallback,
                        eventHandler,
                        eventListener,
                        audioSink,
                    )
                )
            }

            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink {
                val chain = SpeedAudioProcessorChain(forced, enhanceProcessor)
                chain.speedProcessor.onStateChanged = { state ->
                    // 音频线程回调。只在算法真的变化时到达,不是每个缓冲区。
                    _techInfo.value = _techInfo.value.copy(
                        speedAlgorithm = state.algorithm,
                        speedFallbackReason = state.fallbackReason,
                    )
                }
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    // 保持 false(默认):true 会把倍速交给平台 AudioTrack 的
                    // PlaybackParams,那条路的时间伸缩由 AudioFlinger 实现,厂商之间音质
                    // 差异很大且无法审计,还会绕过整条 AudioProcessor 链(连同我们的回退)。
                    .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
                    .setAudioProcessorChain(chain)
                    .build()
            }
        }
            .setMediaCodecSelector(MediaCodecSelector.DEFAULT)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            .setEnableDecoderFallback(true)

    fun createMediaSource(videoUrl: String, audioUrl: String?): MediaSource =
        mergedSource(
            ProgressiveMediaSource.Factory(httpDataSourceFactory(), flacSampleRateExtractorsFactory()),
            videoUrl,
            audioUrl,
        )

    /**
     * 离线缓存的本地文件。**结构和网络那条完全一样** —— 同样是两条分离的流靠
     * [MergingMediaSource] 合成一条时间线,只是数据源换成了 [FileDataSource]。
     *
     * 这正是这个功能没有用 Media3 `DownloadManager` + `CacheDataSource` 的收益所在
     * (理由见 `offline/OfflineDownloader`):落成普通文件之后,离线播放不需要缓存层,
     * 也不需要一份"这条流的 cache key 是什么"的约定。
     */
    fun createLocalMediaSource(videoPath: String, audioPath: String?): MediaSource =
        mergedSource(
            ProgressiveMediaSource.Factory(FileDataSource.Factory(), flacSampleRateExtractorsFactory()),
            Uri.fromFile(java.io.File(videoPath)).toString(),
            audioPath?.let { Uri.fromFile(java.io.File(it)).toString() },
        )

    private fun mergedSource(
        factory: ProgressiveMediaSource.Factory,
        videoUri: String,
        audioUri: String?,
    ): MediaSource {
        val video = factory.createMediaSource(MediaItem.fromUri(videoUri))
        val audio = audioUri?.let { factory.createMediaSource(MediaItem.fromUri(it)) }
        return if (audio == null) video else MergingMediaSource(video, audio)
    }

    /**
     * 直播流。HLS 走 [HlsMediaSource],其余(FLV)退回 progressive —— Media3 内建的
     * `FlvExtractor` 能把它当无限流播。**判据是 URL 而不是接口给的 protocol 名**:
     * 拼出来的地址才是真正要喂给播放器的东西,而 `LiveRepository` 挑流时已经把两者对上了。
     *
     * Referer 指到直播站点而不是主站:直播 CDN 的防盗链认的是前者。
     */
    fun createLiveMediaSource(url: String): MediaSource {
        val factory = liveHttpDataSourceFactory()
        val item = MediaItem.fromUri(url)
        return if (url.substringBefore('?').endsWith(".m3u8")) {
            HlsMediaSource.Factory(factory).createMediaSource(item)
        } else {
            ProgressiveMediaSource.Factory(factory).createMediaSource(item)
        }
    }

    private fun liveHttpDataSourceFactory() = DefaultHttpDataSource.Factory()
        .setUserAgent(BiliConstants.USER_AGENT)
        .setDefaultRequestProperties(mapOf("Referer" to BiliConstants.LIVE_REFERER))
        .setAllowCrossProtocolRedirects(true)

    private fun httpDataSourceFactory() = DefaultHttpDataSource.Factory()
        .setUserAgent(BiliConstants.USER_AGENT)
        // CDN 取流只认 Referer 和 UA。这里曾经还发 Origin,和其余请求一起去掉了:
        // 真实浏览器的同源请求不带 Origin,带了反而是个可观测的伪装破绽。
        // 已真机验证去掉后取流正常(state=PLAYING),CDN 不校验它。
        .setDefaultRequestProperties(mapOf("Referer" to BiliConstants.REFERER))
        .setAllowCrossProtocolRedirects(true)

    /**
     * 记下实际选中的解码器。这是"到底走没走硬解"唯一可靠的证据来源:选流阶段能保证
     * "这个编码本机有硬解器",但真正用了哪一个只有 MediaCodec 知道。
     */
    private class DecoderLogger : AnalyticsListener {
        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            PlayerLog.d("视频解码器: $decoderName")
            _techInfo.value = _techInfo.value.copy(videoDecoder = decoderName)
        }

        override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            PlayerLog.d("音频解码器: $decoderName")
            _techInfo.value = _techInfo.value.copy(audioDecoder = decoderName)
        }
    }
}

/**
 * 补上分片 MP4 里 FLAC 轨的 `maxInputSize`,别的一概照旧。
 *
 * B 站的 Hi-Res 无损轨播不了,报 `播放失败(1004)`,链条是这样的:
 *
 * 1. `MediaCodecAudioRenderer.getCodecMaxInputSize` 的全部内容是 `return format.maxInputSize`;
 * 2. 而整个 extractor 里只有 `Mp4Extractor` 会设这个值(从 `stsz` 的最大样本尺寸推),
 *    `FragmentedMp4Extractor` 一次都没设 —— B 站的 `.m4s` 正是分片 MP4(`mvex` + `moof`);
 * 3. 于是 `KEY_MAX_INPUT_SIZE` 不下发,MediaCodec 用默认的 32 KB 输入缓冲,而一帧 96 kHz/24bit
 *    的无损有 33 KB,`DecoderInputBuffer` 抛 `InsufficientCapacityException`;
 * 4. 这一下本身不致命,但它留下半截状态,下一帧撞上 `DefaultAudioSink.handleBuffer` 开头的
 *    `checkArgument`,抛出一个没有 message 的 `IllegalArgumentException`,变成
 *    `ERROR_CODE_FAILED_RUNTIME_CHECK`。界面上只剩那个 1004。
 *
 * AAC 帧一两 KB,所以同一条路上别的音轨从来不出事,只有无损会顶破。
 *
 * **取值不是估的,是 FLAC 头里写着的。** STREAMINFO 有一个 max frame size 字段,Media3 自己在
 * `FlacStreamMetadata.getFormat` 里也正是拿它当 `maxInputSize`(FLAC 走 `FlacExtractor` 进来时
 * 就没这个毛病)。这里只是把同一个决定补到 MP4 这条路上,所以复用它的解析,不自己数字节。
 *
 * 容器里的采样率是 0(`AudioSampleEntry` 那个字段是 16.16 定点,整数部分 16 位,96 kHz 存不下),
 * 这里**不去修它**:`onOutputFormatChanged` 交给 AudioSink 的采样率取自解码器的输出格式,不是
 * 容器,所以那个 0 只会让能力检查多打一行 `NoSupport` 警告,不影响出声。改它等于改解码器选择,
 * 那是另一件事,得另外验。
 */
@UnstableApi
private class FlacInputSizeAudioRenderer(
    context: Context,
    codecAdapterFactory: MediaCodecAdapter.Factory,
    mediaCodecSelector: MediaCodecSelector,
    enableDecoderFallback: Boolean,
    eventHandler: Handler,
    eventListener: AudioRendererEventListener,
    audioSink: AudioSink,
) : MediaCodecAudioRenderer(
    context,
    codecAdapterFactory,
    mediaCodecSelector,
    enableDecoderFallback,
    eventHandler,
    eventListener,
    audioSink,
) {
    override fun getCodecMaxInputSize(
        codecInfo: MediaCodecInfo,
        format: Format,
        streamFormats: Array<out Format>,
    ): Int {
        val inherited = super.getCodecMaxInputSize(codecInfo, format, streamFormats)
        // 容器给得出尺寸就用容器的。只在它答不上来时才去翻 FLAC 头,别的编码一律原样。
        if (inherited != Format.NO_VALUE) return inherited
        return format.flacMaxFrameSize() ?: inherited
    }
}

/**
 * 从 csd 里读 FLAC 的最大帧长,读不出来时为 null。
 *
 * csd 的样子由 `BoxParser` 的 `dfLa` 分支决定:`"fLaC"` 四个字节,接一个 4 字节的元数据块头,
 * 再接 STREAMINFO 本体 —— 所以本体从第 8 个字节开始,而 `FlacStreamMetadata` 要的偏移正是
 * "第一个字节(最小块长)的位置"。
 */
private fun Format.flacMaxFrameSize(): Int? =
    flacStreamMetadata()?.maxFrameSize?.takeIf { it > 0 }

private fun Format.flacStreamMetadata(): FlacStreamMetadata? {
    if (sampleMimeType != MimeTypes.AUDIO_FLAC) return null
    val csd = initializationData.firstOrNull() ?: return null
    if (csd.size < FLAC_STREAM_INFO_OFFSET + FLAC_STREAM_INFO_SIZE) return null
    return FlacStreamMetadata(csd, FLAC_STREAM_INFO_OFFSET)
}

/**
 * 分片 MP4（B 站 `.m4s`）里 `AudioSampleEntry` 的采样率字段是 16.16 定点，96 kHz 存不下会写成 0。
 *
 * 软解路径虽能在 `onOutputFormatChanged` 拿到解码器输出采样率，但 **Audio Offload 能力探测**
 * 和 **USB 混音器采样率对齐（[UsbAudioMixerGuard]）** 都依赖上游 `Format.sampleRate`。
 * 因此在 `TrackOutput.format` 处直接从 `dfLa` 的 `STREAMINFO` 补齐缺失的采样率与声道数，
 * 其余格式原样透传。
 */
internal fun patchFlacFormatFromStreamInfo(format: Format): Format {
    val meta = format.flacStreamMetadata() ?: return format
    val needSampleRate = format.sampleRate <= 0 && meta.sampleRate > 0
    val needChannels = format.channelCount <= 0 && meta.channels > 0
    val needMaxInput = format.maxInputSize == Format.NO_VALUE && meta.maxFrameSize > 0
    if (!needSampleRate && !needChannels && !needMaxInput) return format
    return format.buildUpon().apply {
        if (needSampleRate) setSampleRate(meta.sampleRate)
        if (needChannels) setChannelCount(meta.channels)
        if (needMaxInput) setMaxInputSize(meta.maxFrameSize)
    }.build()
}

@UnstableApi
private fun flacSampleRateExtractorsFactory(): ExtractorsFactory {
    val delegate = DefaultExtractorsFactory()
    return ExtractorsFactory {
        delegate.createExtractors().map { FlacMetadataExtractor(it) }.toTypedArray()
    }
}

@UnstableApi
private class FlacMetadataExtractor(
    private val delegate: Extractor,
) : Extractor by delegate {
    override fun init(output: ExtractorOutput) {
        delegate.init(FlacMetadataExtractorOutput(output))
    }
}

@UnstableApi
private class FlacMetadataExtractorOutput(
    private val delegate: ExtractorOutput,
) : ExtractorOutput by delegate {
    override fun track(id: Int, type: Int): TrackOutput =
        FlacMetadataTrackOutput(delegate.track(id, type))
}

@UnstableApi
private class FlacMetadataTrackOutput(
    private val delegate: TrackOutput,
) : TrackOutput by delegate {
    override fun format(format: Format) {
        delegate.format(patchFlacFormatFromStreamInfo(format))
    }
}

/** `"fLaC"` 魔数 4 字节 + 元数据块头 4 字节。 */
private const val FLAC_STREAM_INFO_OFFSET = 8

/** STREAMINFO 本体固定 34 字节,少于这个数说明 csd 是残的,不去解析。 */
private const val FLAC_STREAM_INFO_SIZE = 34
