package dev.bilby.player

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.bilby.AppContainerOwner
import dev.bilby.BiliLog
import dev.bilby.BvidCodec
import dev.bilby.PerfTrace
import dev.bilby.getString
import dev.bilby.getStringBlocking
import dev.bilby.resources.*
import dev.bilby.api.BiliResult
import dev.bilby.data.AudioNormalizationMode
import dev.bilby.data.CollectionKey
import dev.bilby.data.CollectionPlaybackTarget
import dev.bilby.data.CollectionProgressStore
import dev.bilby.data.HeartbeatReporter
import dev.bilby.data.HistoryRepository
import dev.bilby.data.LiveRepository
import dev.bilby.data.PlayEndMode
import dev.bilby.data.PlayInfo
import dev.bilby.data.QueueContext
import dev.bilby.data.QueueFeed
import dev.bilby.data.QueueOrder
import dev.bilby.data.OpenedQueue
import dev.bilby.data.decodeQueueContext
import dev.bilby.data.QueueSource
import dev.bilby.data.QueueSourceRepository
import dev.bilby.data.SettingsStore
import dev.bilby.data.SubtitleRepository
import dev.bilby.data.VideoRepository
import dev.bilby.data.resolveCollectionTargets
import dev.bilby.data.resolveEffectiveResumeMillis
import dev.bilby.data.resumeAtMillisFor
import dev.bilby.offline.OfflineItem
import dev.bilby.offline.OfflineStatus
import dev.bilby.offline.OfflineStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * 取流路上的失败,message 是写给用户看的整句。
 *
 * [AudioPlaybackService.PlayerListener.onPlayerError] 只把这一种的 message 原样亮出来。取流路上
 * 还会漏出别的异常(OkHttp 直接抛的 `UnknownHostException`、数据源的 `HttpDataSourceException`),
 * 它们的 message 是系统原文:英文、带主机名。原先那里取的是任意 cause 的 message,断网时画面上
 * 就是一句 `Unable to resolve host "api.bilibili.com"`。
 */
internal open class StreamFailure(message: String) : IOException(message)

/**
 * 直播已经下播了。**和"暂时取不到流"是两回事**:后者退避重试还有意义,这一种等多久都不会好,
 * 所以它一路抛到 [AudioPlaybackService.PlayerListener.onPlayerError] 只为了在那里停下来。
 */
internal class LiveEndedException(message: String) : StreamFailure(message)

/**
 * 这次失败是不是网络不通。错误码只覆盖数据源那一段(CDN 拉流),取流路上 OkHttp 直接抛出的
 * 异常到这里是 `ERROR_CODE_IO_UNSPECIFIED`,只能看 cause 的类型。
 */
private fun PlaybackException.isNetworkFailure(): Boolean =
    errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
        generateSequence(cause) { it.cause }.any {
            it is UnknownHostException || it is SocketException || it is SocketTimeoutException
        }

/**
 * 播放器与播放队列的唯一持有者(DESIGN 2.4b)。
 *
 * **一个播放器,一份队列,三个壳。** 内嵌播放、全屏、听视频都只是 UI 形态:它们读
 * [state]、发命令,不持有"现在在放什么",也不自己取流。听视频比另外两个多做的只有
 * 一件事——把视频轨关掉。于是"两个播放器同时发声""切模式要交接进度""页面和播放器
 * 指着两条不同的视频"这几类问题不是被解决,而是不存在。
 *
 * **方向是单向的:队列变,界面跟。** 界面永远不反过来推播放器。通知栏按下一条、耳机线控
 * 双击、听视频里点队列中的一条,走的都是同一条路——改队列,然后由界面跟到 [state] 上来。
 *
 * **打开界面是幂等的。** 视频页报的是自己的帧([ACTION_ACTIVATE_FRAME]),不是 bvid 也不是
 * 流地址:这一帧已经是活帧时这条命令只管续播。转屏、退出全屏、从听视频退回、通知栏切过一条
 * 之后再回到界面,全都落在这条分支上。
 *
 * **队列就是播放器的 playlist。** 服务不另存一份列表:两份列表意味着"队列现在是什么"有两个
 * 答案,而它们只在没人动过队列时相等。于是上/下一条、随机、跳到某一条都是标准 Player 命令,
 * 通知栏、车机和 app 内的按钮走同一条路,`onXxxChanged` 也照常发得出去。
 *
 * **播完即停**:队列走完就停在那里,不循环、不从任何地方续接下一条。
 * 允许连播的前提是集合有限且由用户显式选定,续接推荐池就等于恢复了被禁的自动连播。
 * 关掉自动连播则由 `pauseAtEndOfMediaItems` 表达,见 [applyStopAtEndOfItem]。
 *
 * **逐条取流**:播到某条时才调 [VideoRepository.getPlayUrl],由 [LazyMediaSource] 在播放器
 * 要放这一条的那一刻调起 [resolveStream]。playurl 给的是带时效的 CDN 直链,一次性把整个队列的
 * 地址取好,排在后面的那些等轮到时早就过期了,表现为播到某条突然 403 而前面几条都正常——这种
 * 失败很难归因。这里也不做预取,理由同上:预取越早,过期风险越大。
 */
@UnstableApi
class AudioPlaybackService : MediaSessionService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var player: ExoPlayer
    private val audioEnhanceProcessor = AudioEnhanceProcessor()
    private lateinit var usbAudioMixerGuard: UsbAudioMixerGuard
    private var audioNormalization: AudioNormalizationMode = AudioNormalizationMode.Off
    private var audioDenoise: Boolean = false
    private lateinit var videoRepository: VideoRepository

    /** 只为了问"上次播到哪一 P" —— 那个字段只有 `x/player/wbi/v2` 有,而它归这个仓库。 */
    private lateinit var subtitleRepository: SubtitleRepository

    /** 直播那条取流路径,见 [resolveLiveStream]。 */
    private lateinit var liveRepository: LiveRepository
    private lateinit var queueSourceRepository: QueueSourceRepository

    /** 只为了在取流之前问一句"这一条缓存过没有",见 [resolveStream]。 */
    private lateinit var offlineStore: OfflineStore
    private lateinit var settings: SettingsStore

    /** 不随服务的 [scope] 取消的落盘,见 [dev.bilby.AppContainer.persistScope]。 */
    private lateinit var persistScope: CoroutineScope

    /** 缓存列表点某一行时留下的指名,见 [PartRequest]。 */
    private lateinit var partRequest: PartRequest

    /** 进度会话的上报出口,见 [ProgressSession]。 */
    private lateinit var heartbeatReporter: HeartbeatReporter
    private lateinit var collectionProgressStore: CollectionProgressStore
    private lateinit var historyRepository: HistoryRepository
    private var historyPauseProbeStarted = false

    /** 这次装载放哪一 P、从哪儿起播,一次解析。见 [LoadResolver]。 */
    private lateinit var loadResolver: LoadResolver

    private lateinit var sleepTimer: SleepTimer
    private var session: MediaSession? = null

    /**
     * 每装载一次 +1,写进条目的 [loadNonce]。见那里:重试和切清晰度靠它跟"只补个标题"区分开。
     */
    private var loadCounter = 0

    /**
     * 队列栈(docs/queue-redesign.md 决定 3)。每个视频页是一帧,**活帧就是 playlist**,别的帧存着
     * 离开时的快照。按帧 id 存,不记先后:先后由导航栈决定,找相关替换栈顶、同一页被挪到栈顶都会
     * 重排它,服务再记一份顺序就是第二份真相。帧的去留由 [retainFrames] 按导航栈对齐。
     */
    private val frames = mutableMapOf<String, Frame>()
    private var liveFrame: Frame? = null

    /** 正在解析流的那一条(mediaId),解析完(成功或失败)置回 null。 */
    private var resolvingMediaId: String? = null

    /**
     * 队列补全。**和取流那条完全分开**:起播不等它,它失败也只是队列短一格,不影响正在播的
     * 这一条。取流那条现在归 [LazyMediaSource] 自己管,两者连生命周期都不在一处了。
     */
    private var enrichJob: Job? = null

    /** 每补全一次 +1。迟到的补全结果靠它作废,见 [enrichFrame]。 */
    private var openGeneration = 0

    /** 两头各自的续取,见 [extendQueue]。活帧退到栈里时一并取消。 */
    private var extendBeforeJob: Job? = null
    private var extendAfterJob: Job? = null
    private var extendBeforeToken = 0L
    private var extendAfterToken = 0L

    /** 顺序加载整份队列全部前后页,见 [loadAllQueue]。 */
    private var loadAllJob: Job? = null
    private var loadAllToken = 0L

    private fun cancelQueueJobs() {
        extendBeforeToken++
        extendAfterToken++
        loadAllToken++
        extendBeforeJob?.cancel()
        extendAfterJob?.cancel()
        loadAllJob?.cancel()
    }

    /** 起播链路的测量。只在 [openFrame] 起头,只在 [finishOpenChain] 收尾。 */
    private var openChain: PerfTrace.Chain? = null

    /** 当前这一条已经连续失败了几次。见 [retryAfterFailure]。真的播出声(STATE_READY)时清零。 */
    private var failedAttempts = 0
    private var retryJob: Job? = null

    /**
     * 最近一次失败的原因,给界面看。重试期间保留 —— 退避的那几秒是静默的,不给解释就和
     * "卡住了"没有区别。真的播出声或换到别的内容时清掉。
     */
    private var lastError: String? = null

    /**
     * 当前装进播放器的是哪一条(mediaId)、哪一 P。**分 P 的真相只有这一份** —— 条目上那个
     * [MediaItem.cidHint] 是这一次装载的指名,解析出来的那一个不回写。上报、弹幕、字幕认的
     * 都是这里。直播没有分 P,[loadedCid] 恒为 0。
     */
    private var loadedMediaId: String? = null
    private var loadedCid: Long = 0

    /**
     * 装着的这条视频按顺序的全部分 P,上一条/下一条与自动连播据此先在 P 之间走。随
     * [loadedCid] 一起落、一起清。放本地副本时只含已缓存完成的 P:此时队列是缓存库,
     * 人多半离线,切到没缓存的 P 就停在取流失败上。
     */
    private var loadedParts: List<Long> = emptyList()

    /**
     * 这一次播到末尾已经收过尾。队列末条上两道回调(`END_OF_MEDIA_ITEM` 与 `STATE_ENDED`)
     * 会先后到达,见 [onReachedEnd]。重新放起来、或位置挪动(拖动、换条)时清掉。
     * 同时就是 [AudioPlaybackUiState.stoppedAtEnd]。
     */
    private var endHandled = false
    private var nightStopAtEnd = false

    /**
     * 解析完了但播放器还没走到那一条。
     *
     * **取流不是在切条那一刻发生的。** ExoPlayer 开着 lazy preparation,`MaskingMediaSource`
     * 在**装载周期**被建出来时就 prepare 内层源(1.10.1 的 `MaskingMediaSource.createPeriod`
     * → `prepareChildSource`,javap 验证),而装载周期跑在播放周期前面:当前这条缓冲满了就
     * 轮到下一条,短视频上可能提前几十秒。于是 [resolveStream] 会在还在播上一条的时候就
     * 解析好下一条。
     *
     * 解析结果直接写成"现在放的是什么"因此是错的:cid、画质清单会提前几十秒跳到下一条,
     * 播放页据 [AudioPlaybackUiState.loadKey] 判身份,画面当场换成占位封面,而
     * [adoptResolved] 里那句起播 seek 会落在**正在播的这一条**上。结果先存这里,等播放器
     * 真的走到那一条再落。
     *
     * **落地之后不删,只把起播位置清零**(见 [adoptResolved])。在队列里退回一条已经放过的
     * 视频不会重新 prepare 它的源,也就不会有第二份解析结果 —— 删掉的话那一条再也没有东西
     * 可采纳,播放页会一直停在纯黑加转圈上。
     */
    private val resolvedItems = mutableMapOf<String, LoadedItem>()

    /**
     * 正在播的这条内容的全部进度上报,见 [ProgressSession]。直播没有会话 —— "直播不上报"
     * 由"没有会话"表达,不写成分支。
     */
    private var progressSession: ProgressSession? = null

    /** 位置刻度的循环。只在放着的时候跑,见 [emitPositionTick]。 */
    private var tickJob: Job? = null

    /**
     * 这次装载是不是没走网络的本地副本(没网,或在线失败退下来的)。写本地进度、起播后按本地
     * 那份核对云端只在这种时候有意义。
     *
     * **有网时放本地文件不算**:那一次 playurl 照取、起播位置已经和云端合并过,除了字节从哪儿
     * 读之外它就是一次在线装载(见 [resolveOnlineStream])。
     */
    private var loadedLocalCopy = false

    private var playInfo: PlayInfo? = null

    /** 当前这一条实际在放的那一档(选流的结果,不是请求的偏好)。换条清掉。 */
    private var currentQuality: Int = 0

    /**
     * 这次播放里用户在画质菜单里手动点的那一档,0 表示没点过。
     *
     * **范围是"这次播放",不是这一条,也不是全局。** 队列自动往下连播时沿用 —— 连着听一串
     * 视频是同一段过程,每条都要重新切一次是折磨;换一份队列(从别处点开另一条视频)就清掉,
     * 回到设置里的默认档。它**不写进设置**:在一条 1080P+ 的视频上切了一下,不该连带把以后
     * 所有视频的默认档改掉,默认值只在设置页改。
     *
     * 非 0 时本地副本顶替在线流的判据收紧成"正好是那一档",见 [prefersLocalFiles]。
     */
    private var sessionQuality: Int = 0

    /** 这次播放里手动选的音质,0 表示没选过。范围同 [sessionQuality]。 */
    private var sessionAudio: Int = 0

    /** 见 [AudioPlaybackUiState.cloudResumeMillis]。装载任何新东西时清掉。 */
    private var cloudResumeMillis: Long? = null

    /** 见 [AudioPlaybackUiState.cloudResumeCid]。跟着 [cloudResumeMillis] 一起写、一起清。 */
    private var cloudResumeCid: Long = 0

    /**
     * 一条播完了怎么办。见 [dev.bilby.data.PlaybackPrefs.endMode]。
     *
     * 在这里存一份镜像而不是每次现读:判断点在 `onPlaybackStateChanged` 里,那是个同步回调,
     * 而读设置是挂起的。启动一个协程去读、读完再决定,中间那一小段里播放器已经停在片尾了。
     */
    private var endMode = PlayEndMode.Continue
    private var queueOrder = QueueOrder.Forward
    private var defaultQueueOrder = QueueOrder.Forward
    private var playbackPrefsLoaded = false
    private var frameOrderTouched = false

    override fun onCreate() {
        super.onCreate()
        runningService = this
        val container = (application as AppContainerOwner).container
        videoRepository = container.videoRepository
        subtitleRepository = container.subtitleRepository
        liveRepository = container.liveRepository
        queueSourceRepository = container.queueSourceRepository
        offlineStore = container.offlineStore
        settings = container.settings
        persistScope = container.persistScope
        partRequest = container.partRequest
        heartbeatReporter = container.heartbeatReporter
        collectionProgressStore = container.collectionProgressStore
        historyRepository = container.historyRepository
        loadResolver = LoadResolver(
            localCopy = offlineStore::completedFor,
            parts = { bvid ->
                (videoRepository.getVideoDetail(bvid) as? BiliResult.Ok)?.value?.let { detail ->
                    VideoParts(detail.cid, detail.pages.map { it.cid })
                }
            },
            // 问的是 `x/player/wbi/v2`:它和 playurl 都带着服务端记的那一对,但不返回流地址 ——
            // 为读一个数字去取一整份带时效的 CDN 地址再丢掉,是在风控额度上白花钱(notes §8.2.1)。
            serverPart = subtitleRepository::lastPlayedCid,
            networkAvailable = { hasInternetNetwork() },
            networkResponsive = { probeApi(container.biliClient) },
        )

        audioEnhanceProcessor.setVolumeBoost(_volumeBoost.value)
        usbAudioMixerGuard = UsbAudioMixerGuard(this).also { it.start() }
        player = PlayerFactory.createPlayer(
            this,
            BilbyMediaSourceFactory(scope, ::resolveStream),
            audioEnhanceProcessor,
        ).apply {
            // 声明成音乐用途并交给播放器处理音频焦点:来电、别的 app 出声时自动暂停/避让。
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            // 拔耳机/断蓝牙时暂停,不然声音会突然从外放出来。
            setHandleAudioBecomingNoisy(true)
            // 息屏后 CPU 会休眠,不持锁的话播到一半就断流。WAKE_MODE_NETWORK 连 WifiLock 一起管。
            setWakeMode(C.WAKE_MODE_NETWORK)
            addListener(PlayerListener())
            addAnalyticsListener(object : AnalyticsListener {
                override fun onAudioInputFormatChanged(
                    eventTime: AnalyticsListener.EventTime,
                    format: Format,
                    decoderReuseEvaluation: DecoderReuseEvaluation?,
                ) {
                    if (format.sampleRate > 0) {
                        usbAudioMixerGuard.updateTrackSampleRate(format.sampleRate)
                    }
                }
            })
        }

        sleepTimer = SleepTimer(scope) { player.pause() }
        scope.launch {
            sleepTimer.state.collect {
                _sleepTimerState.value = it
                applyStopAtEndOfItem()
            }
        }
        scope.launch {
            settings.playbackPrefs.collect {
                val firstLoad = !playbackPrefsLoaded
                playbackPrefsLoaded = true
                endMode = it.endMode
                defaultQueueOrder = it.order
                if (firstLoad && liveFrame != null && !frameOrderTouched) {
                    applyQueueOrder(it.order)
                }
                applyStopAtEndOfItem()
                publishState()
            }
        }
        scope.launch {
            settings.audioEnhancePrefs.collect { prefs ->
                audioNormalization = prefs.normalization
                audioDenoise = prefs.denoise
                audioEnhanceProcessor.setPreferences(prefs.normalization, prefs.denoise)
                applyAudioOffloadPolicy()
            }
        }

        session = MediaSession.Builder(this, QueuePlayer(player))
            .setCallback(SessionCallback())
            .build()
    }

    /**
     * 这一条播完之后要不要由我们接手。**队列前进归播放器,所以"不前进"也得由播放器表达。**
     *
     * 三种情况要在末尾停下:关掉自动连播、定时器设成"播完这条"、这条视频还有下一 P
     * (该接的是下一 P,不是队列里的下一条)。`pauseAtEndOfMediaItems` 停在末尾时回调
     * `onPlayWhenReadyChanged(END_OF_MEDIA_ITEM)`,接手在 [onReachedEnd]。
     *
     * **非末条停下时不进 STATE_ENDED。** 1.10.1 的 `ExoPlayerImplInternal.doSomeWork` 先以
     * END_OF_MEDIA_ITEM 把 playWhenReady 置 false,只有 period 是 final 时才再 setState(ENDED)
     * (javap 验证)。收尾曾只挂在 ENDED 上,于是非末条的完播上报与定时器的"播完这条"都没有
     * 发生。
     *
     * 自己在 ENDED 里判"要不要 seekToNext"是走不通的:自动连播开着时播放器根本不经过 ENDED,
     * 它直接换条。
     */
    private fun applyStopAtEndOfItem() {
        player.pauseAtEndOfMediaItems =
            endMode != PlayEndMode.Continue ||
            sleepTimer.state.value.mode == SleepTimerMode.EndOfItem ||
            nightStopAtEnd ||
            neighbourPart(1) != null
    }

    /**
     * 按当前是否处于听视频（关视频轨）、原速原调且无音频增强，动态切换 Media3 Audio Offload。
     * 仅在目标模式与当前值不同时写回 `trackSelectionParameters`，避免与
     * [PlayerListener.onTrackSelectionParametersChanged] 相互递归。
     */
    private fun applyAudioOffloadPolicy() {
        if (!::player.isInitialized) return
        val params = player.trackSelectionParameters
        val videoDisabled = C.TRACK_TYPE_VIDEO in params.disabledTrackTypes
        val playbackParams = player.playbackParameters
        val enableOffload = shouldEnableAudioOffload(
            videoDisabled = videoDisabled,
            speed = playbackParams.speed,
            pitch = playbackParams.pitch,
            normalization = audioNormalization,
            denoise = audioDenoise,
            volumeBoost = _volumeBoost.value,
        )
        val desiredMode = if (enableOffload) {
            TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
        } else {
            TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
        }
        if (params.audioOffloadPreferences.audioOffloadMode == desiredMode) return
        player.trackSelectionParameters = params.buildUpon()
            .setAudioOffloadPreferences(
                TrackSelectionParameters.AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(desiredMode)
                    .setIsGaplessSupportRequired(false)
                    .setIsSpeedChangeSupportRequired(false)
                    .build()
            )
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /**
     * 划掉任务卡片。**只保留听视频**:普通视频没有理由在没界面的情况下继续放。
     *
     * 该停的那一支不能用 `stopSelf()`。播放暂停、停止、失败或结束之后,`isPlaybackOngoing()`
     * 仍会在 foreground service timeout 那段时间里为真,而只有它为假时 `stopSelf()` 才终止得了
     * 服务。[pauseAllPlayersAndStopSelf] 就是为这一步准备的:先把各 session 的播放器停掉,
     * 再收前台状态和服务本身。这个回调里没能把服务终止掉的话,系统会把它崩掉再重启。
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (player.playWhenReady && backgroundPlaybackAllowed) return
        pauseAllPlayersAndStopSelf()
    }

    private fun pauseForAppBackground() {
        if (!backgroundPlaybackAllowed && player.playWhenReady) player.pause()
    }

    override fun onDestroy() {
        // 本地副本的位置先落盘。这里曾经只有下面那句定格上报:断网时它报不出去,而本地进度只在
        // 暂停、换条时写,服务就这样停掉的话,下次打开退回上一次暂停的地方。写盘跑在
        // persistScope 上,不受下面 scope.cancel() 影响。
        persistCachedProgress()
        // 定格补发这次观看的最终位置。**排在 scope.cancel() 前面不是为了赶上它** —— 心跳跑在
        // 应用级 scope 上(见 [HeartbeatReporter]),这里只是把"内容离开了"这件事说出来。
        closeProgressSession()
        tickJob?.cancel()
        retryJob?.cancel()
        // 下面的 scope.cancel() 本来就会带走它,列在这里是为了和上面两个 Job 一起读:
        // 服务没了之后没有任何一个还在飞的请求值得跑完。
        enrichJob?.cancel()
        cancelQueueJobs()
        scope.cancel()
        // 先放播放器,再放 session:指南示例给的就是这个顺序(background-playback
        // 「实现服务生命周期」),而 session 手上握着的正是这个播放器。
        if (::usbAudioMixerGuard.isInitialized) usbAudioMixerGuard.release()
        player.release()
        session?.release()
        session = null
        if (runningService === this) runningService = null
        // 服务都没了，“允许后台播”这个策略也跟着作废，否则下一次开普通视频会继承到上一次听视频的设置。
        backgroundPlaybackAllowed = false
        _volumeBoost.value = 1f
        _state.value = AudioPlaybackUiState()
        _positionTicks.value = PositionTick()
        _sleepTimerState.value = SleepTimerState()
        super.onDestroy()
    }

    /**
     * 打开一个直播间。
     *
     * **直播就是队列里的一条**(设计文档「决定 5」):条目带着房间号、档位和"只要声音",
     * 取流由 [resolveLiveStream] 在轮到它时做。于是重试、切档、元数据回填走的都是视频那几条
     * 路,服务这边没有第二套状态要清。
     *
     * 和 [activateFrame] 一样是幂等的,报的是房间号而不是流地址 —— 页面拿到房间详情后会再发一遍
     * 带标题的命令,那一趟只该更新元数据,不该把刚起好的流掐掉重来。**只有装载参数变了才
     * 重来**:切清晰度和开关纯音频都落在这条分支上,它们要的正是重新取一次流。
     *
     * 队列因此只有这一条:直播是单条无限流,上/下一条按不动,通知栏和车机由 Timeline 自己
     * 得出这个结论,不必再有一个"直播时队列为 null"的特判。
     */
    private fun playLive(args: Bundle) {
        val roomId = args.getLong(EXTRA_ROOM_ID)
        if (roomId == 0L) {
            BiliLog.w("OPEN_LIVE 没带 roomId,忽略")
            return
        }
        val qn = args.getInt(EXTRA_LIVE_QN)
        val onlyAudio = args.getBoolean(EXTRA_LIVE_ONLY_AUDIO)
        val display = QueueItem(
            bvid = liveMediaId(roomId),
            title = args.getString(EXTRA_TITLE).orEmpty(),
            upName = args.getString(EXTRA_UP_NAME).orEmpty(),
            coverUrl = args.getString(EXTRA_COVER_URL).orEmpty(),
            durationSeconds = 0,
        )

        val current = player.currentMediaItem
        if (current?.liveRoomId == roomId && player.playbackState != Player.STATE_IDLE) {
            if (current.liveQn != qn || current.liveOnlyAudio != onlyAudio) {
                failedAttempts = 0
                lastError = null
                reloadCurrent { item, nonce ->
                    item.withLoadParams(nonce, liveQn = qn, onlyAudio = onlyAudio)
                }
                return
            }
            fillItemDisplay(display.bvid, display.title, display.upName, display.coverUrl)
            publishState()
            return
        }

        // 直播不是帧。盖在视频页上面时先把那一帧存下来,返回时它换回自己的队列。
        suspendLiveFrame()
        audioEnhanceProcessor.setTrackVolume(null)
        setQueue(
            listOf(
                liveMediaItem(
                    display = display,
                    roomId = roomId,
                    qn = qn,
                    onlyAudio = onlyAudio,
                    loadNonce = nextLoadNonce(),
                )
            ),
            startIndex = 0,
        )
        applyQueueOrder(QueueOrder.Forward)
    }

    /**
     * 队列栈的一帧:一个视频页,以及它的队列。活帧的队列就是 playlist,只有退到栈里时才有
     * [snapshot]。
     */
    private class Frame(val id: String, val context: QueueContext) {
        var label = ""
        var source: QueueSource? = null

        /** 队列背后的来源,续取靠它。补全成功之前为 null。 */
        var feed: QueueFeed? = null

        val pagination = QueuePagination()

        /** 补全在飞/补全失败,两者都表示当前停在只有一条的临时队列上。 */
        var enriching = false
        var incomplete = false
        var detached = false
        var anchorBvid = ""
        var pendingReset = false
        var snapshot: FrameSnapshot? = null
    }

    /**
     * 帧离开时的样子。分 P 与位置一并存下:返回到这一页,要的是停在离开时看到的地方,而云端
     * 进度有 5 秒心跳的滞后,换回来时再问它会落到几秒之前。
     */
    private class FrameSnapshot(
        val items: List<QueueItem>,
        val index: Int,
        val cid: Long,
        val positionMillis: Long,
        val order: QueueOrder,
        val detached: Boolean = false,
    )

    /**
     * 视频页到了前台,报出自己的帧(docs/queue-redesign.md 决定 3)。页面进入组合、重连控制器、
     * 关掉弹幕输入层时都发这一条。
     *
     * **按帧判断,不按 bvid。** 原先的 OPEN_VIDEO 按 bvid 判,而页面手上的 bvid 可能已经过期:
     * 离开期间队列往前走了,重发一遍就把播放器拽回旧的那条;别的视频页换过队列,重发一遍就
     * 按旧那条的归属重建队列。帧 id 只回答"这一页是不是活帧",页面没有可以覆盖的东西。
     *
     * 三种情况:
     * - 已是活帧:回到了这一页,见 [resumeFrame]。
     * - 有快照:返回到了栈里更早的一页,换回它离开时的队列、当前条与位置。
     * - 都没有:新压的一页,或者进程被杀后重建。按帧的入口上下文打开,[EXTRA_BVID] 是页面此刻
     *   显示的那一条。
     */
    private fun activateFrame(args: Bundle) {
        val frameId = args.getString(EXTRA_FRAME_ID).orEmpty()
        val bvid = args.getString(EXTRA_BVID).orEmpty()
        if (frameId.isEmpty() || bvid.isEmpty()) {
            BiliLog.w("ACTIVATE_FRAME 缺 frameId 或 bvid,忽略")
            return
        }
        // **指名在入口取走。** 它是一次性的:没被取走就一直挂着,等这条视频某次冷装载时再把
        // 播放位置推到用户几分钟前点的那一 P(见 [PartRequest])。
        val startHint = partRequest.consumeHint(bvid)
        val requestedCid = startHint.cid
        val fallbackStartMillis = startHint.fallbackPositionMillis.takeIf { it > 0L }

        val live = liveFrame
        if (live?.id == frameId) {
            resumeFrame(live, bvid, requestedCid, fallbackStartMillis)
            return
        }
        val context = args.getString(EXTRA_QUEUE_CONTEXT)?.let(::decodeQueueContext) ?: QueueContext.Affiliation
        suspendLiveFrame()
        val frame = frames.getOrPut(frameId) { Frame(frameId, context) }
        val snapshot = frame.snapshot
        if (snapshot != null) restoreFrame(frame, snapshot) else openFrame(frame, bvid, requestedCid, fallbackStartMillis)
    }

    /**
     * 回到了活帧那一页(从 UP 主页返回、重连控制器)。
     *
     * **不续播。** 离开页面时暂停了,回来就停着,由用户按播放。这里曾经靠一个"用户还想听"的
     * 标志自动续播,而页面叠页面(播放中进 UP 主页、再从那里打开另一条视频)之后,哪一次停下
     * 算用户本意已经判不准,而它换来的只是回到播放页时省一次点击。
     *
     * 云端进度在这里核对。装载解析只发生在冷装载,播放器常驻、跨页面存活,回到同一条视频一次
     * 解析都不发生:在网页上看到后面某一 P,回到 Bilby 还停在旧位置。核对只摆一条提示,跳不跳由
     * 用户点(仓库主人定的,直接落位这个方案被否决过)。
     */
    private fun resumeFrame(frame: Frame, bvid: String, requestedCid: Long, fallbackStartMillis: Long?) {
        val current = currentItem()?.bvid
        if (current != null) {
            // 指名兑现成一次真正的切 P。已经在放的就是那一 P 时什么都不做:重来一遍只会把画面
            // 打回这一 P 的开头。
            if (current == bvid) {
                if (requestedCid != 0L && requestedCid != loadedCid) {
                    playPart(requestedCid, fallbackStartMillis ?: 0L)
                } else if (fallbackStartMillis != null && player.currentPosition < 1_000L) {
                    player.seekTo(fallbackStartMillis)
                }
            }
            reconcileIfLocalCopy(current)
            reconcileCloudProgress(current)
        }
        publishState()
        // 上一次补全失败就停在了单条队列上,回到页面时顺手再试一次。
        if (frame.incomplete && current != null) enrichFrame(frame, current)
    }

    /**
     * 活帧退到栈里:存下它此刻的队列、当前条、分 P 与位置,等它回到栈顶时换回来。
     *
     * 补全与续取一并取消。续取在请求返回之前被取消不改动来源的游标,返回之后到插入 playlist
     * 之间没有挂起点,取消插不进去,所以来源与快照不会错开一段。
     */
    private fun suspendLiveFrame() {
        sleepTimer.cancel()
        val frame = liveFrame ?: return
        liveFrame = null
        enrichJob?.cancel()
        cancelQueueJobs()
        frame.pagination.cancelExtend()
        frame.pagination.finishLoadAll()
        // 补全被打断时快照里是临时队列,换回来时再补一次。
        if (frame.enriching) {
            frame.enriching = false
            frame.incomplete = true
        }
        val current = player.currentMediaItem ?: return
        if (current.isLive) return
        val items = queueItems
        val index = items.indexOfFirst { it.bvid == current.mediaId }
        if (index < 0) return
        frame.snapshot = FrameSnapshot(
            items = items,
            index = index,
            cid = if (loadedMediaId == current.mediaId) loadedCid else 0,
            positionMillis = player.currentPosition,
            order = queueOrder,
            detached = frame.detached,
        )
    }

    /** 换回一帧离开时的样子。停在离开时的位置,不起播,理由同 [resumeFrame]。 */
    private fun restoreFrame(frame: Frame, snapshot: FrameSnapshot) {
        frame.snapshot = null
        frame.detached = snapshot.detached
        val current = snapshot.items[snapshot.index]
        val items = snapshot.items.mapIndexed { index, item ->
            if (index == snapshot.index) {
                item.toMediaItem(
                    requestedCid = snapshot.cid,
                    startPositionMillis = snapshot.positionMillis,
                    loadNonce = nextLoadNonce(),
                )
            } else {
                item.toMediaItem()
            }
        }
        replaceQueue(items, snapshot.index, playWhenReady = false)
        applyQueueOrder(snapshot.order)
        // 帧在 playlist 换完之后才认领:[setQueue] 途中会发布一次状态,那时 playlist 里还是
        // 上一帧的内容,先认领的话这一页会跟着那一刻的当前条换一次详情。
        liveFrame = frame
        publishQueueChange()
        if (frame.incomplete) enrichFrame(frame, current.bvid)
    }

    /**
     * 新的一帧。**先装一份只有这条的临时队列并立刻起播**,真正的来源由 [enrichFrame] 在后台补上。
     *
     * 起播曾经压在建队列后面。建队列要拉详情、翻来源,这些都是"这条视频属于哪个集合"的元数据,
     * 和"这条视频怎么放出声"没有关系 —— 每一次点开都要先等完一轮它们。
     *
     * 临时条目只有 bvid:标题与封面由取流时的详情补上(见 [fillDisplayFromDetail]),放哪一 P 由
     * [LoadResolver] 在装载时解析。
     */
    private fun openFrame(frame: Frame, bvid: String, requestedCid: Long, fallbackStartMillis: Long?) {
        if (frame.anchorBvid.isEmpty()) frame.anchorBvid = bvid
        finishOpenChain("superseded")
        openChain = PerfTrace.chain("openVideo").also { it.mark("command") }
        frameOrderTouched = false
        val temporary = QueueItem(bvid = bvid, title = "", upName = "", coverUrl = "", durationSeconds = 0)
            .toMediaItem(
                requestedCid = requestedCid,
                fallbackStartPositionMillis = fallbackStartMillis,
                loadNonce = nextLoadNonce(),
            )
        val kept = replaceQueue(listOf(temporary), 0, playWhenReady = true)
        applyQueueOrder(defaultQueueOrder)
        openChain?.mark("tempQueue")
        liveFrame = frame
        if (kept) {
            if (requestedCid != 0L && requestedCid != loadedCid) {
                playPart(requestedCid, fallbackStartMillis ?: 0L)
            } else if (fallbackStartMillis != null && player.currentPosition < 1_000L) {
                player.seekTo(fallbackStartMillis)
            }
        }
        enrichFrame(frame, bvid)
    }

    /**
     * 换一份队列,从第 [index] 条起。**播放器正在放的就是那一条时留着它**,只换两边:它的流已经
     * 解析好、正在出声,换成等价的新条目就是重新取一次流、画面从头开始。从 UP 主页点开正在放的
     * 这条视频、返回到放着同一条视频的上一页,都落在这里。
     *
     * @return 是否留下了正在放的那一条。
     */
    private fun replaceQueue(items: List<MediaItem>, index: Int, playWhenReady: Boolean): Boolean {
        val current = player.currentMediaItem
        if (current == null || current.isLive || current.mediaId != items[index].mediaId) {
            setQueue(items, index, playWhenReady)
            return false
        }
        val here = player.currentMediaItemIndex
        player.removeMediaItems(here + 1, player.mediaItemCount)
        player.removeMediaItems(0, here)
        player.addMediaItems(1, items.drop(index + 1))
        player.addMediaItems(0, items.take(index))
        player.playWhenReady = playWhenReady
        return true
    }

    /**
     * 按帧的入口上下文建队列,补到正在播的这一条前后。与起播并行,失败只是队列短一格。
     *
     * **结果要过两道校验才敢用**,各挡一件事:
     * - generation 与活帧挡"补全期间用户又打开了别的视频"。那一次已经装了自己的临时队列,这份
     *   结果属于上一帧,写进去就是把队列换成另一条视频的集合。
     * - 当前 bvid 再挡一次,因为队列还会被通知栏的上/下一条移动,那些路径不碰 generation。
     */
    private fun enrichFrame(frame: Frame, bvid: String, allowReplace: Boolean = frame.pendingReset) {
        enrichJob?.cancel()
        frame.incomplete = false
        frame.enriching = true
        val generation = ++openGeneration
        val chain = PerfTrace.chain("queueEnrich")
        enrichJob = scope.launch {
            val opened = if (allowReplace && frame.context !is QueueContext.Offline) {
                if (frame.context is QueueContext.Affiliation && frame.anchorBvid.isNotEmpty()) {
                    queueSourceRepository.open(frame.context, frame.anchorBvid)
                        ?: queueSourceRepository.open(frame.context, bvid)
                        ?: openQueue(frame.context, bvid)
                } else {
                    queueSourceRepository.open(frame.context, bvid)
                        ?: frame.anchorBvid.takeIf { it.isNotEmpty() && it != bvid }
                            ?.let { queueSourceRepository.open(frame.context, it) }
                        ?: openQueue(frame.context, bvid)
                }
            } else {
                openQueue(frame.context, bvid)
            }
            chain.mark("built")
            if (generation != openGeneration || liveFrame !== frame || currentItem()?.bvid != bvid) {
                // 不动 enriching:此刻它属于顶掉这次的那一轮补全。
                chain.mark("stale")
                chain.end()
                return@launch
            }
            frame.enriching = false
            val unique = opened?.items?.distinctBy { it.bvid }.orEmpty()
            if (opened != null && fillQueueAround(bvid, unique)) {
                frame.pendingReset = false
                frame.label = opened.label
                frame.source = opened.source
                frame.feed = opened.feed
                frame.pagination.bindFeedMeta(
                    feedOffsetOfFirst = opened.feed.offsetOfFirst,
                    feedTotal = opened.feed.total,
                    feedHasBefore = opened.feed.hasBefore,
                    feedHasAfter = opened.feed.hasAfter,
                    playlistSize = player.mediaItemCount,
                )
                chain.count("items", player.mediaItemCount.toLong())
                chain.end()
                publishQueueChange()
                return@launch
            }
            if (allowReplace && opened != null && unique.isNotEmpty()) {
                val replacement = unique.mapIndexed { idx, item ->
                    if (idx == 0) item.toMediaItem(loadNonce = nextLoadNonce()) else item.toMediaItem()
                }
                replaceQueue(replacement, 0, playWhenReady = player.playWhenReady)
                frame.pendingReset = false
                frame.label = opened.label
                frame.source = opened.source
                frame.feed = opened.feed
                frame.pagination.bindFeedMeta(
                    feedOffsetOfFirst = opened.feed.offsetOfFirst,
                    feedTotal = opened.feed.total,
                    feedHasBefore = opened.feed.hasBefore,
                    feedHasAfter = opened.feed.hasAfter,
                    playlistSize = player.mediaItemCount,
                )
                chain.count("items", player.mediaItemCount.toLong())
                chain.end()
                publishQueueChange()
                return@launch
            }
            // 宁可只有一条,也不能换上一份不含这条视频的队列:正在播的那一条会从队列里
            // 消失,而队列界面高亮的是别人。
            BiliLog.w("队列补全失败或来源里没有当前视频,留在单条队列 bvid=$bvid")
            frame.incomplete = true
            chain.mark("failed")
            chain.end()
            publishQueueChange()
        }
        // 补全在飞这件事本身要发出去:此刻队列还只有一条。
        publishQueueChange()
    }

    /**
     * 入口上下文打不开时(多半是离线),本地有这条视频的完整副本就退到缓存库:缓存库不联网,
     * 而放着本地副本的人此刻多半正好没网,队列里其余条目全要联网的话下一条就停在取流失败上。
     */
    private suspend fun openQueue(context: QueueContext, bvid: String): OpenedQueue? {
        if (context is QueueContext.Offline) return queueSourceRepository.offline(bvid, context)
        return queueSourceRepository.open(context, bvid)
            ?: queueSourceRepository.offline(bvid)?.also {
                BiliLog.w("队列:入口来源打不开,本地有副本,退到缓存库 bvid=$bvid")
            }
    }

    /**
     * 把来源里当前这条的前后两段插进队列。
     *
     * **正在播的那一条原样留着,不换掉。** 它的源已经解析好、正在出声,换成一个等价的新条目
     * 就是重新取一次流、画面从头开始 —— 而这次补全跟"正在放什么"没有关系。
     *
     * 先插后面那段再插前面那段:先插前面会把当前下标推走,后面那段就落错位置。
     */
    private fun fillQueueAround(bvid: String, items: List<QueueItem>): Boolean {
        // 一个 bvid 在队列里最多一条:两个队列面板都拿 bvid 当 LazyColumn key,来源列表
        // 里的重复条目(转发动态、系列收录两次)不挡在这里就会走到那边崩掉。
        val unique = items.distinctBy { it.bvid }
        val here = unique.indexOfFirst { it.bvid == bvid }
        if (here < 0) return false
        val current = player.currentMediaItemIndex
        player.addMediaItems(current + 1, unique.drop(here + 1).map { it.toMediaItem() })
        player.addMediaItems(current, unique.take(here).map { it.toMediaItem() })
        return true
    }

    /** 仅在正序距队尾不足 2 条或倒序距队首不足 2 条、且上次续取未失败时按需续取下一页。 */
    private fun extendNearEdges() {
        val frame = liveFrame ?: return
        if (frame.feed == null || frame.detached || frame.context is QueueContext.Custom) return
        val count = player.mediaItemCount
        if (count == 0) return
        val index = player.currentMediaItemIndex
        if (index !in 0 until count) return
        val p = frame.pagination
        if (p.loadingAll) return
        when (queueOrder) {
            QueueOrder.Forward -> {
                if (index >= count - 2 && p.hasAfter && !p.errorAfter && !p.loadingAfter) {
                    extendQueue(before = false)
                }
            }
            QueueOrder.Reverse -> {
                if (index <= 1 && p.hasBefore && !p.errorBefore && !p.loadingBefore) {
                    extendQueue(before = true)
                }
            }
            QueueOrder.Shuffle -> Unit
        }
    }

    /**
     * 往队列的一头续一段(docs/queue-redesign.md 决定 4)。两个调用方:播放走到当前方向边界
     * ([extendNearEdges]),以及队列面板触发续取/重试(页面发 [ACTION_EXTEND_QUEUE])。
     * 同一头同时只有一个请求在飞。
     *
     * 续回来的条目按 bvid 去掉 playlist 里已有的:来源在两次请求之间会挪(新投稿把旧的往后推),
     * 同一条可能在相邻两页各出现一次。整段都是重复时接着往下续,失败时锁存错误态等待手动重试。
     */
    private fun extendQueue(before: Boolean) {
        val frame = liveFrame ?: return
        val feed = frame.feed ?: return
        if (frame.detached) return
        if (!frame.pagination.beginExtend(before)) return
        val token = if (before) ++extendBeforeToken else ++extendAfterToken
        val prevLoadAll = loadAllJob
        fun isOwner(): Boolean = liveFrame === frame &&
            frame.feed === feed &&
            !frame.detached &&
            (if (before) extendBeforeToken else extendAfterToken) == token
        publishQueueChange()
        val job = scope.launch {
            try {
                prevLoadAll?.cancelAndJoin()
                if (loadAllJob === prevLoadAll) loadAllJob = null
                if (!isOwner()) return@launch
                val loaded = try {
                    if (before) feed.loadBefore() else feed.loadAfter()
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    BiliLog.w("队列续取异常 before=$before", t)
                    null
                }
                if (!isOwner()) return@launch
                if (loaded == null) {
                    BiliLog.w("队列续取失败 before=$before,暂停自动续取等待手动重试")
                    frame.pagination.failExtend(before)
                    publishQueueChange()
                    return@launch
                }
                val present = (0 until player.mediaItemCount).mapTo(HashSet()) { player.getMediaItemAt(it).mediaId }
                val fresh = loaded.distinctBy { it.bvid }.filter { it.bvid !in present }.map { it.toMediaItem() }
                if (before) player.addMediaItems(0, fresh) else player.addMediaItems(player.mediaItemCount, fresh)
                frame.pagination.completeExtend(
                    before = before,
                    addedCount = fresh.size,
                    feedHasBefore = feed.hasBefore,
                    feedHasAfter = feed.hasAfter,
                    feedTotal = feed.total,
                    newPlaylistSize = player.mediaItemCount,
                )
                publishQueueChange()
                val moreInDirection = if (before) frame.pagination.hasBefore else frame.pagination.hasAfter
                if (fresh.isEmpty() && loaded.isNotEmpty() && moreInDirection) extendQueue(before)
            } catch (t: CancellationException) {
                if (isOwner()) frame.pagination.cancelExtend(before)
                throw t
            }
        }
        if (before) extendBeforeJob = job else extendAfterJob = job
    }

    /** 顺序加载当前队列来源尚未读取的全部前后页；先取消单头续取避免并发访问非线程安全的 QueueFeed。 */
    private fun loadAllQueue() {
        val frame = liveFrame ?: return
        val feed = frame.feed ?: return
        if (frame.detached) return
        if (!frame.pagination.beginLoadAll()) return
        val prevBefore = extendBeforeJob
        val prevAfter = extendAfterJob
        val prevLoadAll = loadAllJob
        extendBeforeToken++
        extendAfterToken++
        val token = ++loadAllToken
        extendBeforeJob = null
        extendAfterJob = null
        prevBefore?.cancel()
        prevAfter?.cancel()
        prevLoadAll?.cancel()
        val isOwner = {
            liveFrame === frame &&
                frame.feed === feed &&
                !frame.detached &&
                loadAllToken == token
        }
        publishQueueChange()
        loadAllJob = scope.launch {
            try {
                prevLoadAll?.cancelAndJoin()
                prevBefore?.cancelAndJoin()
                prevAfter?.cancelAndJoin()
                if (!isOwner()) return@launch
                loadAllQueuePages(
                    feed = feed,
                    pagination = frame.pagination,
                    order = queueOrder,
                    isStillValid = isOwner,
                    applyItems = { before, loaded ->
                        val present = (0 until player.mediaItemCount).mapTo(HashSet()) { player.getMediaItemAt(it).mediaId }
                        val fresh = loaded.distinctBy { it.bvid }.filter { it.bvid !in present }.map { it.toMediaItem() }
                        if (before) player.addMediaItems(0, fresh) else player.addMediaItems(player.mediaItemCount, fresh)
                        fresh.size
                    },
                    playlistSize = { player.mediaItemCount },
                    onProgress = { publishQueueChange() },
                )
            } finally {
                if (loadAllToken == token) loadAllJob = null
                if (isOwner() && frame.pagination.loadingAll) {
                    frame.pagination.finishLoadAll()
                    publishQueueChange()
                }
            }
        }
    }

    private fun cancelLoadAllQueue() {
        val frame = liveFrame ?: return
        if (!frame.pagination.loadingAll && loadAllJob?.isActive != true) return
        loadAllToken++
        // 保留 loadAllJob 引用至其真正退出，确保后续 extendQueue / loadAllQueue 先 cancelAndJoin() 再访问 QueueFeed。
        loadAllJob?.cancel()
        frame.pagination.finishLoadAll()
        publishQueueChange()
    }

    /** 队列经用户手工编辑后与原分页/合集来源脱钩，不再续取、不再由补全覆盖。 */
    private fun detachToCustomQueue(frame: Frame) {
        if (liveFrame === frame) {
            enrichJob?.cancel()
            cancelQueueJobs()
            openGeneration++
        }
        frame.enriching = false
        frame.incomplete = false
        frame.detached = true
        frame.pendingReset = false
        frame.feed = null
        frame.source = null
        frame.label = getStringBlocking(Res.string.queue_source_custom)
        val size = if (liveFrame === frame) player.mediaItemCount else frame.snapshot?.items?.size ?: 0
        frame.pagination.detachToCustom(size)
    }

    private fun enqueueItem(args: Bundle) {
        val frameId = args.getString(EXTRA_FRAME_ID).orEmpty()
        val bvid = args.getString(EXTRA_BVID).orEmpty()
        if (frameId.isEmpty() || bvid.isBlank()) return
        val item = QueueItem(
            bvid = bvid,
            title = args.getString(EXTRA_TITLE).orEmpty(),
            upName = args.getString(EXTRA_UP_NAME).orEmpty(),
            coverUrl = args.getString(EXTRA_COVER_URL).orEmpty(),
            durationSeconds = args.getLong(EXTRA_DURATION_SECONDS, 0L),
        )
        val playNext = args.getBoolean(EXTRA_PLAY_NEXT, false)

        val live = liveFrame
        if (live?.id == frameId) {
            if (player.currentMediaItem?.isLive == true) return
            val count = player.mediaItemCount
            if (count == 0) {
                detachToCustomQueue(live)
                player.setMediaItems(listOf(item.toMediaItem()))
                live.pagination.detachToCustom(player.mediaItemCount)
                publishQueueChange()
                return
            }
            val cur = player.currentMediaItemIndex
            val existing = indexOfMediaId(bvid)
            if (existing == cur) return
            detachToCustomQueue(live)
            if (!playNext) {
                if (existing >= 0) {
                    if (existing != count - 1) player.moveMediaItem(existing, count - 1)
                } else {
                    player.addMediaItem(count, item.toMediaItem())
                }
                live.pagination.detachToCustom(player.mediaItemCount)
                publishQueueChange()
                return
            }
            if (existing >= 0) {
                val curAfterRemove = if (existing < cur) cur - 1 else cur
                val insertPos = (if (queueOrder == QueueOrder.Reverse) curAfterRemove else curAfterRemove + 1)
                    .coerceIn(0, count - 1)
                if (existing != insertPos) player.moveMediaItem(existing, insertPos)
            } else {
                val insertPos = if (queueOrder == QueueOrder.Reverse) {
                    cur.coerceAtLeast(0)
                } else {
                    (cur + 1).coerceIn(0, count)
                }
                player.addMediaItem(insertPos, item.toMediaItem())
            }
            if (queueOrder == QueueOrder.Shuffle) {
                val newCur = player.currentMediaItemIndex
                val nextIndex = indexOfMediaId(bvid)
                if (newCur >= 0 && nextIndex >= 0 && nextIndex != newCur) {
                    player.currentTimeline.shuffledOrderWithNextAfter(newCur, nextIndex)
                        ?.let { player.setShuffleOrder(it) }
                }
            }
            live.pagination.detachToCustom(player.mediaItemCount)
            publishQueueChange()
            return
        }

        val frame = frames[frameId] ?: return
        val snap = frame.snapshot ?: return
        val curItem = snap.items.getOrNull(snap.index) ?: return
        val existing = snap.items.indexOfFirst { it.bvid == bvid }
        if (existing == snap.index) return
        val mutable = snap.items.toMutableList()
        if (existing >= 0) mutable.removeAt(existing)
        val curAfterRemove = mutable.indexOfFirst { it.bvid == curItem.bvid }.coerceAtLeast(0)
        val insertPos = when {
            !playNext -> mutable.size
            snap.order == QueueOrder.Reverse -> curAfterRemove
            else -> (curAfterRemove + 1).coerceIn(0, mutable.size)
        }
        mutable.add(insertPos, item)
        val newIndex = mutable.indexOfFirst { it.bvid == curItem.bvid }.coerceAtLeast(0)
        detachToCustomQueue(frame)
        frame.snapshot = FrameSnapshot(
            items = mutable,
            index = newIndex,
            cid = snap.cid,
            positionMillis = snap.positionMillis,
            order = snap.order,
            detached = frame.detached,
        )
        frame.pagination.detachToCustom(mutable.size)
    }

    private fun moveQueueItem(args: Bundle) {
        val live = liveFrame ?: return
        if (player.currentMediaItem?.isLive == true) return
        val bvid = args.getString(EXTRA_BVID).orEmpty()
        val count = player.mediaItemCount
        if (bvid.isEmpty() || count <= 1) return
        val from = indexOfMediaId(bvid)
        if (from < 0) return
        val target = args.getInt(EXTRA_TO_INDEX, from).coerceIn(0, count - 1)
        if (from == target) return
        detachToCustomQueue(live)
        player.moveMediaItem(from, target)
        live.pagination.detachToCustom(player.mediaItemCount)
        publishQueueChange()
    }

    private fun removeQueueItem(args: Bundle) {
        val live = liveFrame ?: return
        if (player.currentMediaItem?.isLive == true) return
        val bvid = args.getString(EXTRA_BVID).orEmpty()
        val count = player.mediaItemCount
        if (bvid.isEmpty() || count <= 1) return
        val idx = indexOfMediaId(bvid)
        if (idx < 0) return
        detachToCustomQueue(live)
        val currentIdx = player.currentMediaItemIndex
        if (idx == currentIdx) {
            val timelineNext = player.currentTimeline.takeIf { !it.isEmpty }
                ?.getNextWindowIndex(idx, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
                ?.takeIf { it != C.INDEX_UNSET && it in 0 until count && it != idx }
            val successor = timelineNext ?: if (idx + 1 < count) idx + 1 else idx - 1
            val wasPlaying = player.playWhenReady
            retryJob?.cancel()
            failedAttempts = 0
            lastError = null
            resolvingMediaId = player.getMediaItemAt(successor).mediaId
            player.seekToDefaultPosition(successor)
            player.playWhenReady = wasPlaying
        }
        player.removeMediaItem(idx)
        live.pagination.detachToCustom(player.mediaItemCount)
        publishQueueChange()
    }

    private fun clearQueueExceptCurrent() {
        val live = liveFrame ?: return
        if (player.currentMediaItem?.isLive == true) return
        val count = player.mediaItemCount
        val currentIdx = player.currentMediaItemIndex
        if (count <= 1 || currentIdx !in 0 until count) return
        detachToCustomQueue(live)
        if (currentIdx + 1 < count) {
            player.removeMediaItems(currentIdx + 1, count)
        }
        if (currentIdx > 0) {
            player.removeMediaItems(0, currentIdx)
        }
        live.pagination.detachToCustom(player.mediaItemCount)
        publishQueueChange()
    }

    private fun resetLiveQueue() {
        val live = liveFrame ?: return
        val current = player.currentMediaItem ?: return
        if (current.isLive) return
        val count = player.mediaItemCount
        val curIdx = player.currentMediaItemIndex
        if (count == 0 || curIdx !in 0 until count) return

        enrichJob?.cancel()
        cancelQueueJobs()
        live.pagination.reset()
        live.detached = false
        live.pendingReset = true
        live.feed = null
        live.source = null
        live.label = ""

        if (curIdx > 0) {
            player.removeMediaItems(0, curIdx)
        }
        if (player.mediaItemCount > 1) {
            player.removeMediaItems(1, player.mediaItemCount)
        }

        enrichFrame(live, current.mediaId, allowReplace = true)
    }

    /**
     * 导航栈上不再有的帧丢掉。活帧的页面出栈时,一并落盘进度并暂停 —— `retainFrames` 在出栈当帧
     * 立刻跑,早于页面退场动画结束时的 `onDispose`,不在这里停的话 `onDispose` 看到 `liveFrame`
     * 已空就会跳过暂停。
     */
    private fun retainFrames(ids: Set<String>) {
        frames.keys.retainAll(ids)
        val live = liveFrame ?: return
        if (live.id in ids) return
        liveFrame = null
        enrichJob?.cancel()
        cancelQueueJobs()
        live.pagination.cancelExtend()
        live.pagination.finishLoadAll()
        sleepTimer.cancel()
        persistCachedProgress()
        progressSession?.flush()
        player.pause()
        publishQueueChange()
    }

    private fun leaveFrame(frameId: String) {
        if (frameId.isNotEmpty() && liveFrame?.id != frameId) return
        sleepTimer.cancel()
        persistCachedProgress()
        progressSession?.flush()
        player.pause()
    }

    /**
     * 队列变了,但播放没变。**不重新装载**:当前项、cid 和播放位置都没动,播放器不知道这件事
     * 发生过。loading 沿用上一次发布的值 —— 换队列的时刻取流可能还在飞,顺手清成 false 就是
     * 在别人的进度上关掉了转圈。
     */
    private fun publishQueueChange() = publishState(loading = _state.value.loading)

    /** 队列就是 playlist,面板要的东西全从这里读。**服务不另存一份列表。** */
    private val queueItems: List<QueueItem>
        get() {
            val items = List(player.mediaItemCount) { player.getMediaItemAt(it).toQueueItem() }
            val unique = items.distinctBy { it.bvid }
            if (unique.size != items.size) {
                // 面板拿 bvid 当 LazyColumn key,重复条目到那边是崩溃。发布口去重只是兜底,
                // 出现这行日志说明又有生产者把同一 bvid 塞进了 playlist,要去查它。
                BiliLog.w(
                    "playlist 出现重复 bvid: " +
                        items.groupingBy { it.bvid }.eachCount().filterValues { it > 1 }.keys,
                )
            }
            return unique
        }

    /** 队列当前这一条。直播也是队列里的一条(设计文档「决定 5」),所以这里不分情况。 */
    private fun currentItem(): QueueItem? = player.currentMediaItem?.toQueueItem()

    private fun indexOfMediaId(mediaId: String): Int =
        (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == mediaId }
            ?: -1

    /**
     * 换一份队列,从第 [startIndex] 条起。
     *
     * `setMediaItems` 之外不另发起播命令:每一条的取流由它自己的源在轮到时做
     * (见 [LazyMediaSource]),所以这里交出去的是一整份队列,不是一条流。
     *
     * 上一条留下的装载状态在这里一并作废。画质清单尤其不能留:直播的档位和视频不同源,
     * 留着上一条视频的会给出一个点了没用的菜单。
     */
    private fun setQueue(items: List<MediaItem>, startIndex: Int, playWhenReady: Boolean = true) {
        persistCachedProgress()
        // 上一条内容到此为止:定格补发它的最终位置。整份队列被换掉时不会有 transition 事件,
        // 会话自己缓存的那个位置就是唯一的来源。
        closeProgressSession()
        resolvedItems.clear()
        retryJob?.cancel()
        failedAttempts = 0
        lastError = null
        resolvingMediaId = items.getOrNull(startIndex)?.mediaId
        loadedMediaId = null
        loadedCid = 0
        loadedParts = emptyList()
        loadedLocalCopy = false
        playInfo = null
        currentQuality = 0
        // 换了一份队列就是另一次播放,手动选的那一档到此为止。
        sessionQuality = 0
        sessionAudio = 0
        setCloudResume(null)
        publishState(loading = true)
        player.setMediaItems(items, startIndex, C.TIME_UNSET)
        player.prepare()
        player.playWhenReady = playWhenReady
    }

    /** 见 [loadNonce]:每一次"要重新取流"的装载都要一个新的。 */
    private fun nextLoadNonce(): Int = ++loadCounter

    /**
     * 跳到队列里的第 [index] 条:点队列中的一项、合集里换一集。
     *
     * 上一条的进度不在这里写:跨条目的 seek 会走 [PlayerListener.onPositionDiscontinuity],
     * 那里已经是所有"换了一条"的唯一收尾处 —— 通知栏的上/下一条压根不经过这个函数。
     */
    private fun seekToQueueIndex(index: Int) {
        if (index !in 0 until player.mediaItemCount) return
        retryJob?.cancel()
        failedAttempts = 0
        lastError = null
        resolvingMediaId = player.getMediaItemAt(index).mediaId
        player.seekToDefaultPosition(index)
        player.playWhenReady = true
        publishState(loading = true)
    }

    /**
     * 当前这一条按新的装载参数重来一遍:换 P、重试、切清晰度、直播换档与切纯音频都走这里。
     * [rebuild] 拿到现在这一条和一个新的 [loadNonce],给出新参数下的那一条。
     *
     * 换掉的参数让 [LazyMediaSource.canUpdateMediaItem] 判假,播放器于是重建这一条的源、
     * 重新取一次流 —— 这正是重试要的:直链过期是最常见的那种失败,拿同一条地址再 prepare
     * 一次必然还是同样的错。**直播因此不需要自己的重试路径**:它的地址同样是重新解析出来的。
     *
     * **顺序是插入 → seek → 删除,不用 `replaceMediaItem`。** replace 的实现同样是先插后删,
     * 但删除正在播的条目时落点由 `resolveSubsequentPeriod` 解析,而它认随机顺序:顺序播放时
     * 落到替换条目,随机模式下落到乱序表里随机一条。真机上出过(随机下切 P 跳去队列里
     * 不知道哪条)。显式 seek 不经过这层解析,先 seek 过去再删旧条,落点就钉死了。
     */
    private fun reloadCurrent(
        playWhenReady: Boolean = true,
        rebuild: (MediaItem, Int) -> MediaItem,
    ) {
        val index = player.currentMediaItemIndex
        val existing = player.currentMediaItem ?: return
        persistCachedProgress()
        resolvingMediaId = existing.mediaId
        publishState(loading = true)
        player.addMediaItem(index + 1, rebuild(existing, nextLoadNonce()))
        player.seekToDefaultPosition(index + 1)
        player.removeMediaItem(index)
        player.prepare()
        player.playWhenReady = playWhenReady
        // 上面那句 seek 会**同步**跑 onPositionDiscontinuity(ListenerSet.flushEvents 在调用
        // 线程上直接 run),那次 publishState 读到的是删掉旧条之前的 playlist,同 bvid 两条。
        // 这里必须再发布一次,否则带重复的快照就是本条消息的最终状态,队列面板下一帧按
        // bvid 当 key 直接崩。真机上崩过。
        publishQueueChange()
    }

    /**
     * 把一个队列项解析成能播的源。**全 app 唯一一处取流**,由播放器在要放这一条时调起
     * (见 [LazyMediaSource]),于是它跑在"马上要出声"的那一刻,而不是建队列的那一刻 ——
     * playurl 给的 CDN 直链带时效,提前取好的那些等轮到时早过期了。
     *
     * **失败一律抛出去。** 播放器会把它变成 `onPlayerError`,退避重试在那里收口(见
     * [retryAfterFailure])。在这里吞掉的话播放器会永远停在 BUFFERING:界面转圈转到天荒地老,
     * 日志里一个字都没有。
     */
    private suspend fun resolveStream(mediaItem: MediaItem): MediaSource {
        if (mediaItem.isLive) return resolveLiveStream(mediaItem)
        val bvid = mediaItem.mediaId
        val positionOverrideMillis = mediaItem.startPositionHint
        val fallbackStartMillis = mediaItem.fallbackStartPositionHint
        // 指名的那一 P,全部来自条目自己。页内切 P、切清晰度、重试带着上一次解析出来的那个;
        // 缓存列表点某行写进 [PartRequest] 的那份,由 [activateFrame] 在入口取走并放进 cidHint。
        //
        // **这里曾经是 PartRequest 的读点**,而它只在冷装载时跑到,于是另外两条打开路径上的
        // 指名无人认领(见 [activateFrame])。读点收到入口之后这里只认条目。
        val requestedCid = mediaItem.cidHint

        // 从缓存列表进来的直接放盘上那份,见 [LoadResolver]。判的是活帧的入口:队列补全、续取、
        // 自动连播都不改它,于是缓存库队列里的每一条都走本地。
        val preferLocal = liveFrame?.context is QueueContext.Offline
        when (val plan = loadResolver.resolve(bvid, requestedCid, preferLocal)) {
            is LoadPlan.LocalCopy -> return localCopySource(mediaItem, plan, positionOverrideMillis, fallbackStartMillis)

            LoadPlan.Unresolved -> {
                BiliLog.w("解析不出要放哪一 P bvid=$bvid")
                throw StreamFailure(getString(Res.string.playback_error_detail))
            }

            is LoadPlan.Online -> return try {
                resolveOnlineStream(
                    bvid,
                    plan.cid,
                    positionOverrideMillis,
                    fallbackStartMillis,
                    mediaItem.loadNonce,
                )
            } catch (failure: IOException) {
                // 在线取不到而盘上有这一 P:放盘上的,不停在错误面板上。没有就把原来的错误抛出去,
                // 它比"本地也没有"更接近原因。
                val fallback = loadResolver.localFallback(bvid, plan.cid) ?: throw failure
                BiliLog.w("在线取流失败,退到本地副本 bvid=$bvid cid=${plan.cid}")
                localCopySource(mediaItem, fallback, positionOverrideMillis, fallbackStartMillis)
            }
        }
    }

    /** [resolveStream] 的本地副本那一支。 */
    private fun localCopySource(
        mediaItem: MediaItem,
        plan: LoadPlan.LocalCopy,
        positionOverrideMillis: Long?,
        fallbackStartMillis: Long?,
    ): MediaSource {
        val cached = plan.item
        // 标题/UP/封面从索引里填。离线时这是元数据唯一的来源。
        fillItemDisplay(cached.bvid, cached.title, cached.upName, cached.coverUrl)
        val audio = offlineStore.audioFile(cached.bvid, cached.cid).takeIf { it.isFile }
        onResolved(
            LoadedItem(
                mediaId = cached.bvid,
                loadNonce = mediaItem.loadNonce,
                cid = cached.cid,
                startPositionMillis = resolveEffectiveResumeMillis(
                    explicitOverrideMillis = positionOverrideMillis,
                    cloudOrLocalStartMillis = plan.startPositionMillis,
                    fallbackResumeMillis = fallbackStartMillis,
                    durationMillis = cached.durationSeconds * 1000L,
                ),
                localCopy = true,
                // 画质菜单留空:本地只有下载时选的那一档,摆一个点了没用的菜单不如不摆。
                playInfo = null,
                quality = cached.qualityId,
            )
        )
        return PlayerFactory.createLocalMediaSource(
            offlineStore.videoFile(cached.bvid, cached.cid).path,
            audio?.path,
        )
    }

    /** 见 [loadedParts]。在线时详情多半还在缓存里(装载解析刚问过)。 */
    private suspend fun partsOf(bvid: String, localOnly: Boolean): List<Long> {
        if (localOnly) return cachedPartsOf(bvid)
        return when (val detail = videoRepository.getVideoDetail(bvid)) {
            is BiliResult.Ok -> detail.value.pages.map { it.cid }
            else -> {
                BiliLog.w("取不到分 P 清单,切换只在视频之间 bvid=$bvid")
                emptyList()
            }
        }
    }

    /**
     * 放本地副本时的分 P 清单:盘上下完了的那几 P,按分 P 序号排。
     *
     * **从缓存索引出,不从详情出。** 放本地副本的人多半没网,分 P 清单曾经只从详情来,于是离线
     * 时一个都拿不到,上一 P、下一 P 与自动连播全都只在视频之间走。序号在下载时记进了索引
     * ([OfflineItem.partIndex]);旧索引没有序号,有网就按详情排,没网只能按 cid 排 ——
     * 那是在猜,但猜错的只是先后,不猜就连切都切不了。
     */
    private suspend fun cachedPartsOf(bvid: String): List<Long> {
        val cached = offlineStore.list().filter { it.bvid == bvid && it.status == OfflineStatus.Completed }
        if (cached.isEmpty()) return emptyList()
        if (cached.all { it.partIndex > 0 }) return cached.sortedBy { it.partIndex }.map { it.cid }
        if (hasInternetNetwork()) {
            val detail = (videoRepository.getVideoDetail(bvid) as? BiliResult.Ok)?.value
            if (detail != null) {
                val cachedCids = cached.mapTo(HashSet()) { it.cid }
                return detail.pages.map { it.cid }.filter { it in cachedCids }
            }
        }
        BiliLog.w("旧缓存索引没有分 P 序号且取不到详情,按 cid 排 bvid=$bvid")
        return cached
            .sortedWith(compareBy<OfflineItem>({ if (it.partIndex > 0) it.partIndex else Int.MAX_VALUE }, { it.cid }))
            .map { it.cid }
    }

    /**
     * 与 [loadedCid] 相隔 [offset] 的那一 P,没有则为 null。
     *
     * 先认播放器此刻装的还是不是那一条:换条之后、新一条落地之前,[loadedCid] 仍是上一条的,
     * 拿它去切 P 就是把上一条视频的 cid 装到这一条上。
     */
    private fun neighbourPart(offset: Int): Long? {
        if (player.currentMediaItem?.mediaId != loadedMediaId) return null
        val here = loadedParts.indexOf(loadedCid)
        if (here < 0) return null
        return loadedParts.getOrNull(here + offset)
    }

    /** [resolveStream] 的在线那一支。分出来只是因为解析与取流是两件事,读起来不该缠在一起。 */
    private suspend fun resolveOnlineStream(
        bvid: String,
        cid: Long,
        positionOverrideMillis: Long?,
        fallbackStartMillis: Long?,
        loadNonce: Int,
    ): MediaSource {
        fillDisplayFromDetail(bvid)
        val prefs = settings.playerPrefs.first()
        // 依次:这一条正在放的那一档(换 P、重试时沿用)、这次播放里手动选的那一档、设置里按
        // 此刻计不计费取的默认档。默认档每次取流现算,所以出门断了 WiFi 之后**下一条**自然就
        // 降下来了,当前这条不动。
        val metered = isOnMeteredNetwork()
        val quality = currentQuality.takeIf { it != 0 }
            ?: sessionQuality.takeIf { it != 0 }
            ?: prefs.defaultQualityOn(metered)
        val audio = sessionAudio.takeIf { it != 0 } ?: prefs.defaultAudioOn(metered)
        openChain?.mark("playurlStart")
        val result = videoRepository.getPlayUrl(
            bvid,
            cid,
            preferredQuality = quality,
            preferredCodecs = prefs.codec.codecIds,
            preferredAudioQuality = audio,
            pbpOutroCompletion = prefs.pbpOutroCompletion,
        )
        val playUrl = when (result) {
            is BiliResult.Ok -> result.value
            is BiliResult.ApiError -> {
                BiliLog.w("取流失败 bvid=$bvid code=${result.code} ${result.message}")
                throw StreamFailure(getString(Res.string.playback_error_stream, result.message))
            }
            is BiliResult.Failure -> {
                BiliLog.w("取流失败 bvid=$bvid", result.cause)
                throw StreamFailure(getString(Res.string.playback_error_network))
            }
        }
        openChain?.mark("playurlEnd")
        // 盘上这一 P 不输在线这一档,就只换媒体源(见 [prefersLocalFiles])。playurl 照取,
        // 画质菜单、心跳、弹幕、字幕都和在线一样,变的只是字节从哪儿读。
        val local = offlineStore.completed(bvid, cid)
            ?.takeIf { prefersLocalFiles(it.qualityId, playUrl.streams.qualityId, sessionQuality != 0) }
        if (local != null) {
            val localDuration = playUrl.durationMillis.takeIf { it > 0L } ?: local.durationSeconds * 1000L
            onResolved(
                LoadedItem(
                    mediaId = bvid,
                    loadNonce = loadNonce,
                    cid = cid,
                    startPositionMillis = resolveEffectiveResumeMillis(
                        explicitOverrideMillis = positionOverrideMillis,
                        cloudOrLocalStartMillis = localCopyResumeMillis(local, playUrl, cid),
                        fallbackResumeMillis = fallbackStartMillis,
                        durationMillis = localDuration,
                        finishedThresholdMillis = playUrl.finishedThresholdMillis,
                    ),
                    // 这一次是在线装载:云端核对走会话那条(见 [reconcileCloudProgress]),不走
                    // 本地副本那条,起播位置已经在上面和云端合并过。
                    localCopy = false,
                    playInfo = playUrl,
                    // 菜单上勾的是正在放的那一档,不是请求的那一档。
                    quality = local.qualityId,
                )
            )
            return PlayerFactory.createLocalMediaSource(
                offlineStore.videoFile(local.bvid, local.cid).path,
                offlineStore.audioFile(local.bvid, local.cid).takeIf { it.isFile }?.path,
            )
        }
        // **秒数一定属于问的这一 P。** playurl 的 `last_play_cid` 是填的,语义是"你问的这一 P
        // 有记录吗":对得上给记录,对不上给 0(实测,notes §8.2.1)。[dev.bilby.data.resumeAtMillisFor]
        // 就是照这条判的,所以解析出哪一 P 就拿哪一 P 的秒数,这里不需要再核一遍。
        onResolved(
            LoadedItem(
                mediaId = bvid,
                loadNonce = loadNonce,
                cid = cid,
                startPositionMillis = resolveEffectiveResumeMillis(
                    explicitOverrideMillis = positionOverrideMillis,
                    cloudOrLocalStartMillis = playUrl.resumeAtMillisFor(cid),
                    fallbackResumeMillis = fallbackStartMillis,
                    durationMillis = playUrl.durationMillis,
                    finishedThresholdMillis = playUrl.finishedThresholdMillis,
                ),
                localCopy = false,
                playInfo = playUrl,
                // **实际选中的那一档,不是请求的那一档。** 请求的是偏好(比如 1080P60),这条
                // 视频没有那一档时选流会落到它下面最近的一档;记偏好的话画质菜单里一格都对不上,
                // 当前画质就不显示了。
                quality = playUrl.streams.qualityId,
            )
        )
        return PlayerFactory.createMediaSource(
            playUrl.streams.videoUrl,
            playUrl.streams.audioUrl,
        )
    }

    /**
     * 有网时放本地文件的起播位置。云端这一次是问到了的(playurl 带着),所以不像没网那条要等
     * 起播之后再核对:当场按 [mergeCachedProgress] 合并。只认云端不行 —— 断网看过的那一段
     * 可能还在待补发表里,云端还停在下载那一刻;只认本地也不行,别处看过的会被盖掉。
     */
    private fun localCopyResumeMillis(local: OfflineItem, playUrl: PlayInfo, cid: Long): Long {
        val serverMillis = if (playUrl.lastPlayCid == cid) playUrl.lastPlayTimeMillis else 0L
        val merged = mergeCachedProgress(
            localMillis = local.watchedPositionMillis,
            base = local.serverProgressBaseMillis,
            serverMillis = serverMillis,
        )
        val durationMillis = playUrl.durationMillis.takeIf { it > 0 } ?: local.durationSeconds * 1000
        return resumePositionMillis(merged, durationMillis, playUrl.finishedThresholdMillis)
    }

    /**
     * [resolveStream] 的直播那一支。
     *
     * **每次都重新要一次地址,不重用手上那条。** 直播直链和 playurl 一样带时效,而这一支被
     * 调起的时刻正是"马上要出声"。断流重试因此不需要自己的路径:重来一遍就是重新解析一遍,
     * 和视频那边同一条。
     *
     * 页面也问一次同一个接口(它要开播状态和档位清单),这一趟是第二次。没有让页面把地址
     * 递进来省掉它:递进来的是页面拿到时的那条地址,重试、切档、切纯音频都会把它变成一条
     * 对不上的旧地址,而那正是"直播是普通 MediaItem"要消掉的东西。
     */
    private suspend fun resolveLiveStream(item: MediaItem): MediaSource {
        val roomId = item.liveRoomId
        // qn=0 是"页面还没拿到档位就发了命令",按默认档要,别把 0 原样传出去。
        val qn = item.liveQn.takeIf { it > 0 } ?: LiveRepository.DEFAULT_QN
        val playback = liveRepository.loadPlayback(roomId, qn, onlyAudio = item.liveOnlyAudio)
        when (playback) {
            is BiliResult.Ok -> Unit
            is BiliResult.ApiError -> {
                BiliLog.w("直播取流失败 roomId=$roomId code=${playback.code} ${playback.message}")
                throw StreamFailure(getString(Res.string.playback_error_live_stream))
            }
            is BiliResult.Failure -> {
                BiliLog.w("直播取流失败 roomId=$roomId", playback.cause)
                throw StreamFailure(getString(Res.string.playback_error_live_stream))
            }
        }
        val url = playback.value.stream?.url?.takeIf { playback.value.isLive }
            ?: throw LiveEndedException(getString(Res.string.playback_error_live_ended))
        onResolved(
            LoadedItem(
                mediaId = item.mediaId,
                loadNonce = item.loadNonce,
                // 直播没有分 P,于是也没有进度会话,见 [startProgressSession]。
                cid = 0,
                startPositionMillis = 0,
                localCopy = false,
                // 档位清单归页面(它问的是同一个接口),视频那套画质菜单在直播上点不出东西。
                playInfo = null,
                quality = 0,
            )
        )
        return PlayerFactory.createLiveMediaSource(url)
    }

    /**
     * 把解析途中拿到的标题、UP 名、封面补到队列项上。
     *
     * **推迟一拍再改。** 这一刻还在解析协程里,而这一条的源正处在自己的 prepare 中途;
     * 改动只碰 `mediaMetadata`,[LazyMediaSource.canUpdateMediaItem] 因此判真、播放器只换条目
     * 不重建源 —— 但让一次 playlist 改动落在源的 prepare 中途,是一条没必要留着的路。
     *
     * 空值不覆盖:空间投稿来源的条目 upName 恒为空,而从队列面板点进来的那条本来就带着完整
     * 信息,一次空参数不该把它擦掉。
     */
    private fun fillItemDisplay(bvid: String, title: String, upName: String, coverUrl: String) {
        scope.launch(Dispatchers.Main) {
            val index = indexOfMediaId(bvid)
            if (index < 0) return@launch
            val existing = player.getMediaItemAt(index)
            val merged = existing.toQueueItem().let {
                it.copy(
                    title = title.ifEmpty { it.title },
                    upName = upName.ifEmpty { it.upName },
                    coverUrl = coverUrl.ifEmpty { it.coverUrl },
                )
            }
            if (merged == existing.toQueueItem()) return@launch
            player.replaceMediaItem(index, existing.withDisplay(merged))
            publishQueueChange()
        }
    }

    /**
     * 条目还没有标题时才去问详情。空间投稿来源的列表不返回标题和 UP 名,而别处进来的条目
     * 本来就带着完整信息 —— 每次装载都问一遍,是给切 P、重试、切清晰度各预约一次请求。
     */
    private suspend fun fillDisplayFromDetail(bvid: String) {
        val index = indexOfMediaId(bvid)
        if (index >= 0 && !player.getMediaItemAt(index).mediaMetadata.title.isNullOrEmpty()) return
        val detail = videoRepository.getVideoDetail(bvid) as? BiliResult.Ok ?: return
        fillItemDisplay(bvid, detail.value.title, detail.value.up.name, detail.value.coverUrl)
    }

    /**
     * 一次装载解析出来的全部结果。**在被 [adoptResolved] 采纳之前,它不代表"现在放的是什么"**
     * ——解析可能跑在播放器还没走到这一条的时候,见 [resolvedItems]。
     */
    private data class LoadedItem(
        val mediaId: String,
        /**
         * 解析的是这一条的第几次装载,见 [MediaItem.loadNonce]。**mediaId 认不出换 P**:
         * 换 P、切清晰度、重试换的都是同一条内容的装载参数,新旧两个条目的 mediaId 一模一样。
         */
        val loadNonce: Int,
        val cid: Long,
        val startPositionMillis: Long,
        val localCopy: Boolean,
        val playInfo: PlayInfo?,
        val quality: Int,
    )

    /**
     * 解析成功。轮到它了就当场落地,没轮到就先存着。
     *
     * **迟到的旧解析不许覆盖已经存下的新解析。** 这张表只按 mediaId 索引,而同一条视频可以
     * 有好几轮解析在飞(快速连点两集:第二次装载的 nonce 更大,但第一次那轮已经拿到 playurl、
     * 只差落结果,取消赶不上它)。没有这道判断的话,后到的旧结果会把新记录盖成一份 nonce 过期
     * 的东西:[adoptResolved] 的 nonce 守卫挡着它不采纳,所以**不会切错 P**,但表里从此留着
     * 一条永远采纳不了的脏记录,而它正是"退回这条视频时唯一能采纳的东西"。届时
     * `onPositionDiscontinuity` 已经把 [playInfo] 清空,页面落到纯黑加转圈,且那个状态没有出口。
     *
     * nonce 是单调递增的,所以比大小就够判新旧,不需要另记时间戳。
     */
    private fun onResolved(loaded: LoadedItem) {
        val known = resolvedItems[loaded.mediaId]
        if (known != null && loaded.loadNonce < known.loadNonce) {
            BiliLog.d("迟到的旧解析,不覆盖 id=${loaded.mediaId} nonce=${loaded.loadNonce}<${known.loadNonce}")
            return
        }
        resolvedItems[loaded.mediaId] = loaded
        adoptResolved(loaded.mediaId)
    }

    /**
     * 解析结果落到"播放器正装着的那一条"上。**分 P 的真相从这一刻起是 [loadedCid]。**
     *
     * [AudioPlaybackUiState.loadKey] 认的就是它,页面据此决定挂画面还是画占位 —— 所以不能在
     * 发出装载命令的那一刻就置上:那中间还隔着一整趟取流,画面上还是上一条的最后几帧。
     *
     * seek 得起作用,是因为播放器允许对还没拿到时间线的条目定位:内层源此刻刚造好、时间线还
     * 没发出来,位置先记在 masking 周期上,真时间线到了再落(`MaskingMediaSource` 的
     * `onChildSourceInfoRefreshed`,非零的准备位置优先于窗口默认位置)。
     */
    private fun adoptResolved(mediaId: String?) {
        if (mediaId == null) return
        val current = player.currentMediaItem ?: return
        if (current.mediaId != mediaId) return
        val loaded = resolvedItems[mediaId] ?: run {
            BiliLog.d("还没有这一条的解析结果,等它落地 id=$mediaId")
            return
        }
        // **身份要连 [MediaItem.loadNonce] 一起认。** 连着切两次 P 时,第一次那条的源在第二次
        // 被删掉、解析随之取消,但取消是有延迟的:解析协程已经走过取流、正要落结果的那一段
        // 不会被打断,而结果按 mediaId 存,两次装载的 mediaId 又完全相同。于是中间那一 P 的
        // cid、画质清单会落到用户真正点的那一 P 上,连带一次 seek 落在它记的位置上——新的解析
        // 随后再盖一遍,弹幕和字幕因此闪一次上一次点的那一 P。对不上就留在原处等它自己被盖掉。
        if (loaded.loadNonce != current.loadNonce) {
            BiliLog.d("解析结果属于上一次装载,不采纳 id=$mediaId")
            return
        }
        // **留着,只把起播位置消费掉。**
        //
        // 这条记录里混着两种东西:一种是这次装载的描述(cid、本地副本、画质清单),播放器
        // 每次落到这一条上都要用;另一种是一次性的意图([LoadedItem.startPositionMillis],
        // 起播定位)。原先整条取走即弃,理由写着"回到这一条时它会重新 prepare、重新解析" ——
        // 那句不成立:播放器保留着已经准备好的 period,在队列里退回一条已经放过的视频不会
        // 重新调 `prepareSourceInternal`,于是没有第二次解析,这里也就没有第二份记录。
        //
        // 结果是 [loadedMediaId] 停在上一条上,而 [playInfo] 已被换条那一步清空 —— 播放页
        // 据这两个值判断"播放器装的是不是本页这一条",两个都对不上就落到那个纯黑加转圈的
        // 分支,声音却照常在放。更糟的是重开这一页只落到 [resumeFrame],装载路径一步都不走,
        // 这个状态没有出口。
        //
        // 描述留下来可以重复采纳,起播位置置零则保证不会把人拽回上次的续播点:退回一条
        // 已经放过的视频,要的是停在它本来的位置。
        resolvedItems[mediaId] = loaded.copy(startPositionMillis = 0)
        // 同一条视频内换 P 时清单不变,留着它,上一条/下一条在重新取回之前也不会暂时失灵。
        if (loaded.mediaId != loadedMediaId) loadedParts = emptyList()
        loadedMediaId = loaded.mediaId
        loadedCid = loaded.cid
        loadPartsOf(loaded)
        loadedLocalCopy = loaded.localCopy
        playInfo = loaded.playInfo
        audioEnhanceProcessor.setTrackVolume(loaded.playInfo?.volume)
        currentQuality = loaded.quality
        resolvingMediaId = null
        setCloudResume(null)
        openChain?.mark("prepare")
        // **起播定位排在建会话之前**,于是那一次 seek 落在"还没有会话"的窗口里,不会被当成
        // 用户跳到了这里而立刻上报。缓存条目的云端核对(下面那句)要赶在本地位置被报上去之前
        // 问到服务端的值,否则比对的对象就是我们自己刚写进去的那个。
        closeProgressSession()
        if (loaded.startPositionMillis > 0) player.seekTo(loaded.startPositionMillis)
        startProgressSession(loaded.mediaId, loaded.cid)
        startTicking()
        publishState()
        emitPositionTick()
        // 起播之后才去核对云端进度。**它不再是装载协程的子协程** —— 装载协程现在归
        // MediaSource,换一条时这份核对靠自己开头那句"播放器装的还是这一条吗"作废。
        if (loaded.localCopy) {
            scope.launch {
                offlineStore.completedFor(loaded.mediaId, loaded.cid)?.let { reconcileCachedProgress(it) }
            }
        }
    }

    /**
     * 分 P 清单不随装载一起等:放本地副本时人多半离线,弱网下取详情要等到超时,起播不该陪着等。
     * 回来时装着的已经不是这一次装载就作废。
     */
    private fun loadPartsOf(loaded: LoadedItem) {
        scope.launch {
            val parts = partsOf(loaded.mediaId, localOnly = loaded.localCopy)
            val current = player.currentMediaItem ?: return@launch
            if (current.mediaId != loaded.mediaId || current.loadNonce != loaded.loadNonce) return@launch
            loadedParts = parts
            applyStopAtEndOfItem()
            publishQueueChange()
        }
    }

    /**
     * 换一个进度会话。旧的先 close(定格补发),新的从这一刻起拥有这条内容的全部上报。
     *
     * aid 由 bvid 换算([BvidCodec]),不为它去取一次详情:心跳接口 aid/bvid 二选一,而队列项
     * 身上只有 bvid。换不出来(理论上只有 bvid 本身是脏的)就不建会话——宁可这一条不上报,
     * 也不能拿一个编出来的号往服务端写,那是把进度记到别人的稿件上。
     *
     * **直播落在同一条判断上**:它没有 cid,也换不出 aid。"直播不上报"因此是没有会话,
     * 不是某处写着一个 if。
     */
    private fun startProgressSession(bvid: String, cid: Long) {
        closeProgressSession()
        // 没有 cid 的只有直播,那不是异常,只是这条内容没有进度可报;换不出 aid 才是。
        if (cid == 0L) return
        val aid = BvidCodec.toAid(bvid)
        if (aid <= 0) {
            BiliLog.w("建不了进度会话 bvid=$bvid cid=$cid")
            return
        }
        if (historyRepository.lastKnownPaused == null && !historyPauseProbeStarted) {
            historyPauseProbeStarted = true
            scope.launch { historyRepository.isPaused() }
        }
        fun resolveTargets(): List<CollectionPlaybackTarget> {
            val frame = liveFrame
            val count = player.mediaItemCount
            val currentIdx = player.currentMediaItemIndex
            val currentTitle = currentItem()?.takeIf { it.bvid == bvid }?.title.orEmpty()
            val detached = frame?.detached == true
            val pos = if (frame != null && !detached && count > 0 && currentIdx in 0 until count) {
                frame.pagination.sourcePositionFor(currentIdx, count)
            } else {
                null
            }
            val total = if (frame != null && !detached) frame.pagination.sourceTotal else null
            return resolveCollectionTargets(
                bvid = bvid,
                cachedDetail = videoRepository.cachedVideoDetail(bvid),
                frameContext = frame?.context,
                frameSource = frame?.source,
                sourcePosition = pos,
                sourceTotal = total,
                detached = detached,
                fallbackTitle = currentTitle,
            )
        }
        var cachedTargets = resolveTargets()
        val fallbackDurationMillis = playInfo?.durationMillis?.takeIf { it > 0L }
            ?: currentItem()?.takeIf { it.bvid == bvid }?.durationSeconds?.takeIf { it > 0L }?.times(1000L)
            ?: 0L
        val session = ProgressSession(
            aid = aid,
            cid = cid,
            onProgressRecorded = { positionMillis, durationMillis, completed ->
                val latest = resolveTargets()
                if (latest.isNotEmpty()) {
                    val merged = LinkedHashMap<CollectionKey, CollectionPlaybackTarget>()
                    cachedTargets.forEach { merged[CollectionKey(it.isSeason, it.id)] = it }
                    latest.forEach { target ->
                        val key = CollectionKey(target.isSeason, target.id)
                        val prev = merged[key]
                        merged[key] = target.copy(
                            defaultOrderIndex = target.defaultOrderIndex ?: prev?.defaultOrderIndex,
                            totalCount = target.totalCount.takeIf { it > 0 } ?: prev?.totalCount ?: 0,
                            title = target.title.ifBlank { prev?.title.orEmpty() },
                        )
                    }
                    cachedTargets = merged.values.toList()
                }
                val targets = cachedTargets
                if (targets.isEmpty()) return@ProgressSession
                val effectiveDuration = durationMillis.takeIf { it > 0L }
                    ?: playInfo?.durationMillis?.takeIf { it > 0L }
                    ?: fallbackDurationMillis
                persistScope.launch {
                    targets.forEach { target ->
                        collectionProgressStore.recordProgress(
                            isSeason = target.isSeason,
                            id = target.id,
                            bvid = bvid,
                            cid = cid,
                            title = target.title,
                            positionMillis = positionMillis,
                            durationMillis = effectiveDuration,
                            completed = completed,
                            defaultOrderIndex = target.defaultOrderIndex,
                            totalCount = target.totalCount,
                        )
                    }
                }
            },
        ) { playedTimeSeconds, finished, onConfirmed ->
            // 缓存条目的进度与 base 由上报方随结果一起记(成功推两者,没发出去只记本地),
            // 见 [HeartbeatReporter.report]。这里只把确认送回会话。
            heartbeatReporter.report(aid, cid, bvid, playedTimeSeconds, finished) {
                // 回到会话所在的线程再动它的状态:这个回调跑在心跳自己的 IO scope 上。
                withContext(Dispatchers.Main.immediate) { onConfirmed() }
            }
        }
        progressSession = session
        val currentPlayInfo = playInfo ?: return
        val durationMillis = currentPlayInfo.durationMillis
        if (durationMillis <= 0) return
        val baseThreshold = finishedThresholdMillis(durationMillis)
        if (currentPlayInfo.finishedThresholdMillis > baseThreshold) {
            session.completedThresholdMillis = currentPlayInfo.finishedThresholdMillis
            return
        }
        // 起播之后异步查一次热度曲线:若识别出片尾(如 ERB 的 Casting),把会话的完播阈值推高到
        // 片尾起点,用户在片尾退出时直接报 `played_time=-1`。关闭设置时完全不出网。
        scope.launch {
            if (!settings.playerPrefs.first().pbpOutroCompletion) return@launch
            val threshold = videoRepository.resolveFinishedThresholdMillis(bvid, cid, durationMillis)
            if (progressSession !== session || loadedMediaId != bvid || loadedCid != cid) return@launch
            if (threshold > baseThreshold) {
                session.completedThresholdMillis = threshold
                playInfo?.let { info ->
                    if (info.finishedThresholdMillis != threshold) {
                        playInfo = info.copy(finishedThresholdMillis = threshold)
                    }
                }
            }
        }
    }

    /** 见 [ProgressSession.close]:幂等,任何退出路径只管调,不必关心顺序和重复。 */
    private fun closeProgressSession(atMillis: Long? = null, completed: Boolean = false) {
        progressSession?.close(atMillis, completed)
        progressSession = null
    }

    /**
     * 本地副本起播之后,到云端核对一次进度。
     *
     * **不挡起播,失败什么也不中止。** "缓存了却播不动"那个 bug 的根因是补 cid 那次网络调用排在
     * 本地检查前面、失败即 return,判据是"阻塞且失败会中止",不是"有网络调用" —— 所以这一句放在
     * 起播之后是安全的,把它挪到前面就不是了。
     *
     * **云端赢了也不 seek**,只把位置摆上界面等用户点(见 [AudioPlaybackUiState.cloudResumeMillis])。
     *
     * 走 `x/player/wbi/v2` 而不是 playurl:两者都带这一对续播位置,但前者不返回流地址。为了读一个
     * 数字去取一整份带时效的 CDN 地址再丢掉,是在风控额度上白花钱。
     *
     * **服务端记的那一对属于哪一 P 必须核** —— v2 回的是整条视频当前那一对,问 P1 也会回 P7 的值
     * (实测,见 [dev.bilby.api.dto.PlayerV2Dto])。对不上就当"这一 P 服务端没有记录",本地那份直接
     * 说了算:全站每条视频只存一对,分 P 各自的进度它不存,所以这不是"去别处取"的问题,那份根本
     * 不存在。
     *
     * 顺带把 base 校准到云端此刻的值:这一次我们确实问到了它。用户不点、继续在本地看下去时,停止
     * 时写下的本地位置配上这个 base,下次打开就是"云端没再动过,本地说了算" —— 他刚做的那个选择
     * 被记住了。
     */
    /**
     * 播放器已经装着这一条时,重新去云端核对一次进度。
     *
     * **不是装载路径的一部分,而是"又进了一次这条视频"。** 核对本来只发生在装载那一刻,
     * 而播放器是单例、离开播放页也不卸载 —— 从缓存目录点进来看一会儿、退出去、再点回来,
     * 走的是 [resumeFrame],装载路径一步都不走,于是这中间别处产生的
     * 新进度一次也问不到。表现是只有重启 app 那条提示才弹得出来。
     *
     * 时间上赶得及:心跳按位置每 5 秒才报一次([ProgressSession.HEARTBEAT_INTERVAL_SECONDS]),
     * 而这一趟只是一次请求。不赶在它前面的话,云端那份记录会先被本地进度盖掉,提示就再也没有
     * 可比的对象了。装载路径上那次核对更靠前——起播定位排在建会话之前,见 [adoptResolved]。
     *
     * 只对本地副本做:在线播放的进度本来就以服务端那份为准,没有第二份可比。
     */
    private fun reconcileIfLocalCopy(bvid: String) {
        if (!loadedLocalCopy || bvid != loadedMediaId) return
        val cid = loadedCid
        scope.launch {
            offlineStore.completedFor(bvid, cid)?.let { reconcileCachedProgress(it) }
        }
    }

    /**
     * 页面重开时,问一次云端在这期间有没有被别处写过。
     *
     * 只在放网络流时做:本地副本走 [reconcileIfLocalCopy],那条路的基线是盘上记的本地进度,
     * 两者的比对对象不同,合成一条就得在里面判"现在放的是哪种",而那正是要避免的形状。
     *
     * **基线是会话报上去的那一对,不是播放器当前位置**,理由见
     * [cloudProgressWrittenElsewhere]。会话一次都没报过时那个函数返回 null,所以这里不必先判。
     *
     * 单 P 视频同样要问:这条路上比的是位置,不只是分 P —— 别处把同一 P 看到了更后面,是这个
     * 功能最常见的那种情形。
     *
     * 回来时先对一遍身份:这一趟是异步的,期间用户可能已经切到别的视频、切了 P,或者会话被
     * 换掉了(重试、切清晰度都会重建它)。会话对象本身也要比,`===` 比 cid 更严——同一 P 重新
     * 装载一次,cid 一样而基线已经清零。
     */
    private fun reconcileCloudProgress(bvid: String) {
        if (loadedLocalCopy || bvid != loadedMediaId) return
        val session = progressSession ?: return
        val cid = loadedCid
        scope.launch {
            val server = subtitleRepository.lastPlayed(bvid, cid)
            if (bvid != loadedMediaId || cid != loadedCid || progressSession !== session) return@launch
            val elsewhere = cloudProgressWrittenElsewhere(server, session.reported)
            // 没有比出别处的位置时把上一次的结果清掉,不是直接 return:回到这一页会重新组合
            // 一次,[CloudResumeHint] 的 visible 从 false 起步,状态里留着的旧值会让它再弹
            // 一遍——而这一次核对刚刚说了"云端没有别处写的位置"。
            if (elsewhere == null && cloudResumeMillis == null) return@launch
            setCloudResume(elsewhere, cid = server?.cid ?: 0)
            publishState()
        }
    }

    /**
     * 提示的位置和它属于哪一 P 一起写、一起清。
     *
     * 两个字段分开赋值的话,总有一条路径只改了一个,而那时提示会带着上一次的分 P——点下去就是
     * 切到一个和这条提示无关的 P 上。
     */
    private fun setCloudResume(positionMillis: Long?, cid: Long = 0) {
        cloudResumeMillis = positionMillis
        cloudResumeCid = if (positionMillis == null) 0 else cid
    }

    private suspend fun reconcileCachedProgress(cached: OfflineItem) {
        // **问不到就什么都不做。** 离线时这一句必然失败,而那正是这个功能存在的场景 ——
        // 把失败当成"服务端说 0"会把基线抹成 0,于是"云端没动过、本地说了算"这一支再也成立
        // 不了,而下次联网时 0 又必然不等于云端真值,弹一条用户根本没做过的"别处已看到"。
        val lastPlayed = subtitleRepository.lastPlayed(cached.bvid, cached.cid) ?: return
        // 回来时播放器可能已经换到别的东西上了(手快点了下一条)。
        if (loadedMediaId != cached.bvid || loadedCid != cached.cid) return

        val serverMillis = if (lastPlayed.cid == cached.cid) lastPlayed.positionMillis else 0L
        offlineStore.recordServerBase(cached.bvid, cached.cid, serverMillis)

        val merged = mergeCachedProgress(
            localMillis = cached.watchedPositionMillis,
            base = cached.serverProgressBaseMillis,
            serverMillis = serverMillis,
        )
        // 没冲突就把上一次的结果清掉,不是直接 return。**回到这一页会重新组合一次**,
        // 那时 [CloudResumeHint] 的 visible 从 false 起步,状态里留着的旧值会让它再弹一遍 ——
        // 而这一次核对刚刚说了"云端没有更新的位置"。
        if (merged == cached.watchedPositionMillis) {
            if (cloudResumeMillis != null) {
                setCloudResume(null)
                publishState()
            }
            return
        }
        // 本地副本这条路上分 P 不会变:比对的两份进度都属于盘上这一 P。
        setCloudResume(
            resumePositionMillis(merged, cached.durationSeconds * 1000).takeIf { it > 0 },
            cid = cached.cid,
        )
        publishState()
    }

    /**
     * 把本地副本播到哪儿了写进它的 meta.json。
     *
     * 只在放本地副本时有意义:装在线流时服务端那份才是真相,本地不掺和(见
     * [dev.bilby.data.resumeAtMillisFor])。[loadedLocalCopy] 正是"此刻放的是本地副本"。
     *
     * 走 [persistScope]:调用点都在"正要停下来"的时刻(暂停、播完、换一条),而那些时刻紧挨着
     * scope 被取消 —— 写盘是这次观看留下的唯一痕迹,不能跟着一起没。
     */
    private fun persistCachedProgress(positionMillis: Long = player.currentPosition) {
        val bvid = loadedMediaId?.takeIf { loadedLocalCopy } ?: return
        val cid = loadedCid
        val position = positionMillis.coerceAtLeast(0)
        if (position <= 0) return
        persistScope.launch { offlineStore.recordProgress(bvid, cid, position) }
    }

    /** 换分 P。**分 P 是这条视频内部的结构,不是队列里的另一条**(CLAUDE.md),所以不动队列位置。 */
    private fun playPart(cid: Long, positionMillis: Long = 0) {
        failedAttempts = 0
        lastError = null
        reloadCurrent { item, nonce ->
            item.withLoadParams(
                nonce,
                requestedCid = cid,
                // 位置只有云端续播提示会带:那条提示说的是"别处看到这一 P 的第几秒",
                // 切过去落在开头就等于把提示里那个数字丢了。页内切 P 不带,那一 P 从
                // 解析器给的位置起播。
                startPositionMillis = positionMillis.takeIf { it > 0 },
            )
        }
        // **从这一刻起哪一 P 是没有答案的。** 旧的那一 P 已经不放了,新的还隔着一趟取流,
        // [loadedCid] 说的是"装载层确认过的那一个",此刻它一个都确认不了。
        //
        // 清在这里而不是在换条那道回调里:那道回调认的是下标变没变,而换 P、切清晰度、重试
        // 走的都是同一段插入 + seek + 删除(见 [reloadCurrent]),它区分不出来。真在那里清的话
        // 切一次清晰度就把弹幕池整个作废、从头再拉一遍,而那一下用户换的只是码率。
        //
        // 排在 [reloadCurrent] 后面也是被依赖的:它那句 seek 会同步跑完换条收尾,本地进度
        // 与定格上报都要拿旧的那一 P 才写得对,清早了它们记下的就是"没有分 P"。
        loadedCid = 0
        // 弹幕、字幕、分 P 高亮都跟着这个值走(见 [AudioPlaybackUiState.currentCid]),
        // 所以要当场发出去 —— 上一 P 的弹幕不该在新的一 P 装载期间接着飘。
        publishState(loading = true)
    }

    /**
     * 切清晰度。**默认只管这次播放**,范围见 [sessionQuality];设置里打开了
     * [dev.bilby.data.PlayerPrefs.playerPickUpdatesDefault] 时顺带写进当前网络那一档的默认值。
     *
     * 曾经无条件写默认值:在一条恰好有 1080P+ 的视频上切了一下,之后所有视频的默认档都跟着
     * 变了,而用户以为自己只是在调这一条。
     */
    private fun setQuality(quality: Int) {
        currentQuality = quality
        sessionQuality = quality
        persistPickIfEnabled { metered -> settings.saveDefaultQuality(quality, metered) }
        reloadAtCurrentPosition()
    }

    /** 切音质。范围与落盘规则同 [setQuality],见 [sessionAudio]。 */
    private fun setAudioQuality(quality: Int) {
        sessionAudio = quality
        persistPickIfEnabled { metered -> settings.saveDefaultAudio(quality, metered) }
        reloadAtCurrentPosition()
    }

    /**
     * 开关打开时,把播放页里这一下选择写进设置里当下所在网络的那一格。走 [persistScope]:切完
     * 就退出页面是常见操作,而 DataStore 的 edit 是挂起函数。
     */
    private fun persistPickIfEnabled(save: suspend (metered: Boolean) -> Unit) {
        val metered = isOnMeteredNetwork()
        persistScope.launch {
            if (settings.playerPrefs.first().playerPickUpdatesDefault) save(metered)
        }
    }

    /** 原地重新取流:同一条、同一 P、同一个位置,换的是画质或音质。 */
    private fun reloadAtCurrentPosition() {
        val position = player.currentPosition.coerceAtLeast(0)
        reloadCurrent { item, nonce ->
            item.withLoadParams(
                nonce,
                requestedCid = currentItemCid(),
                startPositionMillis = position,
            )
        }
    }

    /**
     * 当前这一条播不了:**退避重试它,不往下跳**。
     *
     * 往下跳是错的。失败里没有哪一位能区分"这条视频没了"和"网络/解码器整体坏了" ——
     * 取流的 ApiError 和播放器的 4003 在两种情形下长得一样。而后者每一条都会失败,
     * "跳下一条"以毫秒为单位推进:线上见过一次 SSL 握手失败连跳 42 条、停在队尾,
     * 用户看到的只是"忽然不放了",队列位置也回不去了。
     *
     * 退避是因为失败大多是瞬时的:握手失败、直链过期、解码器被别的进程占着。立刻重试
     * 只会连着撞上同一个原因,而每档翻倍的等待让重试落在原因可能已经消失的时刻。
     *
     * 退到 [MAX_ATTEMPTS] 次仍然失败就停在这一条,把原因摆到界面上,跳还是再试由用户决定。
     * 这和"播完即停、不从推荐池续接"是同一条约束:决策点不替用户取消。
     */
    private fun retryAfterFailure(reason: String, playWhenReady: Boolean) {
        finishOpenChain("failed")
        failedAttempts++
        lastError = reason
        if (failedAttempts >= MAX_ATTEMPTS) {
            BiliLog.w("放弃重试(已失败 $failedAttempts 次): $reason")
            stopPlayback()
            return
        }
        val delayMillis = RETRY_BASE_DELAY_MILLIS shl (failedAttempts - 1)
        BiliLog.w("第 $failedAttempts 次失败,${delayMillis}ms 后重试: $reason")
        publishState(loading = true)
        retryJob = scope.launch {
            delay(delayMillis)
            reloadThisItem(playWhenReady && player.playWhenReady)
        }
    }

    /** 界面上"重试"按下。手动重试是一份新的额度,退避从头算起。 */
    private fun retryNow() {
        failedAttempts = 0
        lastError = null
        retryJob?.cancel()
        reloadThisItem(playWhenReady = true)
    }

    /**
     * 当前这一条原地重来。装载参数一个不换,只换 [loadNonce] —— 要的就是"同样的东西再取一次
     * 流",视频沿用它那一 P,直播沿用它的档位和纯音频开关。
     *
     * 这一条以前分成两支(直播走一段自己的取流),而 `ACTION_RETRY` 只走视频那支:在直播间
     * 按重试等于把直播当成一条视频重建。直播 MediaItem 化之后两支合成一支,那个 bug 随之消失。
     */
    private fun reloadThisItem(playWhenReady: Boolean) {
        val cid = currentItemCid()
        reloadCurrent(playWhenReady) { item, nonce -> item.withLoadParams(nonce, requestedCid = cid) }
    }

    /**
     * 重来一遍(重试、切清晰度)该沿用哪一 P,**答不上来时为 0**(交回 [LoadResolver] 重新解析)。
     *
     * 先认条目自己带的指名:那是这一次装载要放的那一 P,而"这一次装载"可能还没解析完 ——
     * 切 P 之后紧接着的一次重试或切清晰度落在这个窗口里,此刻 [loadedCid] 记的还是切走前
     * 那一 P。拿它去重来,用户点的那一 P 会在一次失败之后悄悄变回上一 P。
     *
     * 条目没有指名(自动连播、点队列里的一条)才回到 [loadedCid],那是上次解析确认的结果,
     * 否则多 P 视频一按重试就回到第一 P。但**装的不是这一条时它作废**:连播到下一条、下一条
     * 取流就失败是最常出现的一次,那时 [loadedCid] 还停在上一条视频上,拿它去取流是问另一条
     * 视频的分 P,服务端回 -404,而重试从此每次都失败。
     */
    private fun currentItemCid(): Long {
        val current = player.currentMediaItem ?: return 0L
        current.cidHint.takeIf { it != 0L }?.let { return it }
        return loadedCid.takeIf { loadedMediaId != null && loadedMediaId == current.mediaId } ?: 0L
    }

    /**
     * 把三态队列顺序落到 ExoPlayer:正序关掉 `shuffleModeEnabled`;倒序装上 [ReverseShuffleOrder]
     * 并打开 `shuffleModeEnabled`;随机则装上 `DefaultShuffleOrder` 并打开 `shuffleModeEnabled`
     * (从倒序切到随机时 `shuffleModeEnabled` 本来就是 true,必须显式换回随机排列,且不会触发
     * `onShuffleModeEnabledChanged`,调用方自己发布状态)。
     */
    private fun applyQueueOrder(order: QueueOrder) {
        val previous = queueOrder
        queueOrder = order
        when (order) {
            QueueOrder.Forward -> {
                player.shuffleModeEnabled = false
            }
            QueueOrder.Reverse -> {
                player.setShuffleOrder(ReverseShuffleOrder(player.mediaItemCount))
                player.shuffleModeEnabled = true
            }
            QueueOrder.Shuffle -> {
                if (previous != QueueOrder.Shuffle || !player.shuffleModeEnabled) {
                    player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(player.mediaItemCount))
                }
                player.shuffleModeEnabled = true
            }
        }
    }

    /**
     * 设定队列顺序(「正序 → 倒序 → 随机」或车机/通知栏切换随机),并在从「播完暂停」或「洗脑循环」
     * 切入倒序/随机时自动升到「连播」,免得切完之后播完第一条就停在原地。
     */
    private fun setQueueOrder(order: QueueOrder, fromUser: Boolean = true) {
        if (fromUser) frameOrderTouched = true
        val orderChanged = queueOrder != order
        applyQueueOrder(order)
        defaultQueueOrder = order
        val promote = fromUser && orderChanged && order != QueueOrder.Forward && endMode != PlayEndMode.Continue
        val promotedMode = if (promote) PlayEndMode.Continue else endMode
        if (promotedMode != endMode) {
            endMode = promotedMode
            applyStopAtEndOfItem()
        }
        persistScope.launch {
            val prefs = settings.playbackPrefs.first()
            settings.savePlaybackPrefs(prefs.copy(endMode = promotedMode, order = order))
        }
        if (orderChanged) extendNearEdges()
        publishState()
    }

    private fun setEndMode(mode: PlayEndMode) {
        if (endMode == mode) return
        endMode = mode
        applyStopAtEndOfItem()
        persistScope.launch {
            val prefs = settings.playbackPrefs.first()
            settings.savePlaybackPrefs(prefs.copy(endMode = mode))
        }
        publishState()
    }

    /**
     * 停下来,而且是**结束意义上的停**:队列走完、睡眠定时器到点、队列空了。只暂停不停服务,
     * 用户可能想按上一条回去重听。
     */
    private fun stopPlayback() {
        player.playWhenReady = false
        publishState()
    }

    /**
     * 位置刻度的循环。**只在放着的时候跑** —— 停着的时候位置不动,刻度也就没有新内容,而这是
     * 个每半秒醒一次的循环,停不下来就是一直醒着。
     *
     * 半秒一次是给弹幕时钟的:心跳按位置节流(≥5 秒),再密也不会多发。弹幕时钟在两次刻度之间
     * 自己外推(见 [PositionTick]),所以这个间隔决定的不是弹幕的平滑度,而是外推最多偏多久。
     */
    private fun startTicking() {
        if (!player.isPlaying || tickJob?.isActive == true) return
        tickJob = scope.launch {
            // 这个协程的寿命就是一段连续播放:isPlaying 转 false 时被取消(见
            // onIsPlayingChanged),再放是新的一轮。所以局部变量就够表达"连续放了多久",
            // 不需要一个要记得清的字段。
            val playingSince = SystemClock.elapsedRealtime()
            while (true) {
                delay(POSITION_TICK_INTERVAL_MILLIS)
                emitPositionTick()
                progressSession?.onPosition(player.currentPosition, playerDurationMillis())
                if (failedAttempts > 0 &&
                    SystemClock.elapsedRealtime() - playingSince >= RETRY_RESET_AFTER_PLAYING_MILLIS
                ) {
                    failedAttempts = 0
                }
            }
        }
    }

    private fun emitPositionTick() {
        _positionTicks.value = PositionTick(
            positionMillis = player.currentPosition.coerceAtLeast(0),
            durationMillis = playerDurationMillis(),
            isPlaying = player.isPlaying,
            speed = player.playbackParameters.speed,
            anchorMillis = SystemClock.elapsedRealtime(),
        )
    }

    /** 时间线还没到、或者放的是直播时为 0。完播判定据此按"不知道时长"处理。 */
    private fun playerDurationMillis(): Long =
        player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0

    private fun publishState(loading: Boolean = false) {
        val frame = liveFrame
        val pagination = frame?.pagination
        val detached = frame?.detached == true
        val count = player.mediaItemCount
        val currentIdx = player.currentMediaItemIndex
        val effectivePos = if (detached) {
            (currentIdx + 1).takeIf { count > 0 && currentIdx in 0 until count }
        } else {
            pagination?.sourcePositionFor(currentIdx, count)
        }
        val effectiveTotal = if (detached) {
            count.takeIf { it > 0 }
        } else {
            pagination?.sourceTotal
        }
        _state.value = AudioPlaybackUiState(
            nowPlaying = nowPlaying(),
            loadKey = loadedMediaId,
            currentCid = loadedCid,
            isPlaying = player.isPlaying,
            loading = loading,
            error = lastError,
            playInfo = playInfo,
            currentQuality = currentQuality,
            cloudResumeMillis = cloudResumeMillis,
            cloudResumeCid = cloudResumeCid,
            stoppedAtEnd = endHandled,
            queue = QueueState(
                current = currentItem(),
                items = queueItems,
                size = count,
                // **倒序或随机播放下这个数字仍是"列表里的第几条",不是"播放顺序里的第几个"。**
                // 列表本身不重排(倒序与随机只改播放顺序),高亮跟着滚动 —— 那么这一格跟着列表走才
                // 对得上眼睛看到的位置,而且切换顺序时它不会平白跳一下。
                sourcePosition = effectivePos,
                sourceTotal = effectiveTotal,
                order = queueOrder,
                endMode = endMode,
                canPrevious = player.hasPreviousMediaItem() || neighbourPart(-1) != null,
                canNext = player.hasNextMediaItem() || neighbourPart(1) != null,
                frameId = frame?.id,
                sourceLabel = frame?.label.orEmpty(),
                source = frame?.source,
                enriching = frame?.enriching == true,
                incomplete = frame?.incomplete == true,
                detached = detached,
                canExtendBefore = !detached && pagination?.hasBefore == true,
                canExtendAfter = !detached && pagination?.hasAfter == true,
                extendingBefore = !detached && pagination?.loadingBefore == true,
                extendingAfter = !detached && pagination?.loadingAfter == true,
                errorBefore = !detached && pagination?.errorBefore == true,
                errorAfter = !detached && pagination?.errorAfter == true,
                loadingAll = !detached && pagination?.loadingAll == true,
            ),
        )
    }

    /**
     * 起播链路只在这一处收尾,收完就把引用清掉 —— 同一条链路 end 两次会打出两行,而这些行
     * 是拿来互相对比的。
     *
     * 首帧是这条链路真正的终点,但**听视频关掉视频轨之后不会有首帧**,起播失败和被下一次
     * 打开顶掉也走不到那里。所以那几处各自带着自己的终点事件来收,免得链路永远不落地。
     */
    private fun finishOpenChain(event: String) {
        val chain = openChain ?: return
        openChain = null
        chain.mark(event)
        chain.end()
    }

    /**
     * 正在放什么,给界面用。
     *
     * **通知栏不走这里**:队列项自己带着 `mediaMetadata`(见 [toMediaItem]),MediaSession
     * 直接从 playlist 读得到 —— 服务不再需要覆写 `getMediaMetadata` 往里喂。直播的那一份
     * 同样挂在它自己的条目上。
     */
    private fun nowPlaying(): NowPlaying? = currentItem()?.let {
        NowPlaying(title = it.title, subtitle = it.upName, coverUrl = it.coverUrl)
    }

    /**
     * 播到了这一条的末尾:队列走完(STATE_ENDED),或被 [applyStopAtEndOfItem] 拦在末尾。
     * 队列末条上两者先后都到,[endHandled] 让第二次成为空操作。
     */
    private fun onReachedEnd() {
        if (endHandled) return
        endHandled = true
        // 位置此刻就是时长,写下去之后 [isWatchedToEnd] 认得出它 —— 不需要为"看完"单独存
        // 一个标记,也就不会出现标记和位置各说各话。
        persistCachedProgress()
        // 完播上报,**但不关会话**:这一条还装在播放器里,用户按下播放或者拖回去还能接着
        // 看,而关掉的会话是死的,那之后的位置一个字都报不出去。会话在内容离开时才关。
        progressSession?.onCompleted()
        val forceStop = nightStopAtEnd
        if (forceStop) {
            nightStopAtEnd = false
            applyStopAtEndOfItem()
        }
        // "播完这条"按 P 计:人听到的一段就是一 P,定时器到这里为止。
        if (sleepTimer.state.value.mode != SleepTimerMode.EndOfItem && !forceStop) {
            if (endMode == PlayEndMode.RepeatOne && player.currentMediaItem?.isLive != true) {
                player.seekTo(0)
                player.play()
                return
            }
            val nextPart = neighbourPart(1)
            if (nextPart != null && endMode == PlayEndMode.Continue) {
                playPart(nextPart)
                return
            }
        }
        // **手动的下一条不受影响** —— 那走 `seekToNext`,是用户当场表达的意思。
        sleepTimer.onItemFinished()
        stopPlayback()
    }

    private inner class PlayerListener : Player.Listener {

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = publishState()

        override fun onPlaybackStateChanged(playbackState: Int) {
            // **到了 READY 只清错误提示,不清重试计数。** 清零放在 load() 里曾经不够:装载成功、
            // 解码失败的组合会让每一条都先清零再失败,退避的档位永远停在第一级。挪到这里之后
            // 同一个洞换了个位置——READY 只说明缓冲够了,音频轨要到 render() 真去喂帧时才可能
            // 炸,于是 READY→崩→重试→READY 一样把计数按回 0,每秒重来一遍,MAX_ATTEMPTS 永远
            // 够不着。真机上的 Hi-Res 无损轨就是这么无限循环的。
            // 计数改由 [startTicking] 在连续播够一段之后清,那才是"这条链路确实是好的"。
            if (playbackState == Player.STATE_READY) {
                openChain?.mark("ready")
                lastError = null
            }
            emitPositionTick()
            if (playbackState != Player.STATE_ENDED || player.playbackState != Player.STATE_ENDED) {
                publishState()
                return
            }
            onReachedEnd()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && !player.playWhenReady) {
                onReachedEnd()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // 真停下来了就把本地副本的进度写下去。**缓冲造成的 isPlaying=false 不写** ——
            // 那时 playWhenReady 还立着,而缓冲一分钟能有好几次,每次写下的位置和上一次没区别。
            if (!isPlaying && !player.playWhenReady) persistCachedProgress()
            emitPositionTick()
            // 暂停本身不发,恢复才补一条(设计文档「决定 3」的表)。
            if (isPlaying) {
                endHandled = false
                progressSession?.onResumed(player.currentPosition, playerDurationMillis())
                startTicking()
            } else {
                tickJob?.cancel()
            }
            publishState()
        }

        /**
         * 倍速变了。刻度自己带锚点(见 [PositionTick]),所以这一条要立刻发出去 —— 弹幕时钟
         * 正是靠新锚点才不会把新倍速追认到已经过去的那段时间上。
         */
        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            emitPositionTick()
            applyAudioOffloadPolicy()
        }

        override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) {
            applyAudioOffloadPolicy()
        }

        /**
         * 队列换到了另一条。
         *
         * **判据是下标变了,不是变化的原因。** 自动连播、通知栏按下一条、点队列里的某一条,
         * 三条路给出的 reason 不同(AUTO_TRANSITION 与 SEEK)而要做的事完全一样;照原因分支
         * 就得把同一段收尾写两遍,漏掉一条的表现是"从通知栏切走的那一条进度没记上"。
         *
         * 上一条的最终位置要用 [oldPosition] 里那个,不能现问播放器 —— 这一刻
         * `currentPosition` 已经属于下一条了,写下去就是把新的一条的 0 秒记成上一条的进度。
         *
         * **原因只在一处用得上**:`AUTO_TRANSITION` 是播放器自己走到了下一条,也就是上一条
         * 播完了,那一次定格上报要发 `played_time=-1`。收尾本身两种原因完全一样。
         */
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            emitPositionTick()
            // 停在末尾之后拖回去,就不再是"播完了":播放键该接着放,而不是从头来。
            val leftEnd = endHandled
            endHandled = false
            if (oldPosition.mediaItemIndex == newPosition.mediaItemIndex) {
                // 同一条里的跳转:落点已经确认,立刻上报并把节流基准挪到这里。
                progressSession?.onSeeked(newPosition.positionMs, playerDurationMillis())
                if (leftEnd) publishState()
                return
            }
            persistCachedProgress(oldPosition.positionMs)
            closeProgressSession(
                atMillis = oldPosition.positionMs,
                completed = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
            )
            // 换条了,上一条的画质清单和续播提示都不再属于现在这一条。
            playInfo = null
            loadedLocalCopy = false
            setCloudResume(null)
            // 上一条的"还有下一 P"不能拦在这一条的末尾;这一条的清单落地后会再算一次。
            applyStopAtEndOfItem()
            // **同一条内容重来一遍不算换条。** 换 P、切清晰度、重试走的也是插入 + seek + 删除
            // (见 [reloadCurrent]),下标同样变了,而这一层只看得见下标。这一条实际在放的那一档
            // 因此不能一并清掉:清了的话切一次 P 画质就悄悄退回偏好档。手动选的那一档
            // ([sessionQuality])换条也不清,见它的说明。
            if (newPosition.mediaItem?.mediaId != oldPosition.mediaItem?.mediaId) {
                currentQuality = 0
            }
            resolvingMediaId = newPosition.mediaItem?.mediaId
            publishState(loading = true)
            // 下一条多半在这之前几十秒就解析好了(见 [resolvedItems]),现在才轮到它落地。
            adoptResolved(newPosition.mediaItem?.mediaId)
            if (oldPosition.mediaItem != null &&
                newPosition.mediaItem != null &&
                newPosition.mediaItem?.mediaId != oldPosition.mediaItem?.mediaId &&
                liveFrame?.feed != null
            ) {
                extendNearEdges()
            }
        }

        /** 画面出来了才算这次打开走完。音频先出声,但用户等的是这一帧。 */
        override fun onRenderedFirstFrame() = finishOpenChain("firstFrame")

        override fun onPlayerError(error: PlaybackException) {
            // 直链可能在播放途中过期(403),这属于"被吞掉的失败":不留日志的话表现只是
            // 忽然不动了。
            BiliLog.w("播放出错 id=$loadedMediaId code=${error.errorCode}", error)
            resolvingMediaId = null
            // 直播落后于滑动窗口:旧分片被 CDN 丢掉,播放头指着的位置已经不在流里了。文档给的
            // 处理就是跳回窗口默认位置再 prepare,不必重新取流,也不该记进失败次数——这是直播
            // 正常运行的一部分。**只有 HLS 会走到这里**,FLV 是 progressive 流,没有窗口。
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                BiliLog.w("落后于直播窗口,跳回最前沿")
                player.seekToDefaultPosition()
                player.prepare()
                return
            }
            // 下播了就停:退避重试解决的是"暂时不通",而这一种等多久都不会好。
            val ended = generateSequence(error.cause) { it.cause }.any { it is LiveEndedException }
            if (ended) {
                lastError = getStringBlocking(Res.string.playback_error_live_ended)
                stopPlayback()
                return
            }
            // 取流失败现在也走这条路(见 [resolveStream]),写给用户看的原因只认 [StreamFailure]。
            // 别的网络失败报成同一句网络错误;剩下的按错误码报 —— 解码器初始化失败一类本来就
            // 没有更好的说法。
            val causes = generateSequence(error.cause) { it.cause }
            val reason = causes.filterIsInstance<StreamFailure>().firstOrNull()?.message
                ?: if (error.isNetworkFailure()) {
                    getStringBlocking(Res.string.playback_error_network)
                } else {
                    getStringBlocking(Res.string.playback_error_decode, error.errorCode)
                }
            retryAfterFailure(reason, playWhenReady = player.playWhenReady)
        }
    }

    /**
     * **三件事:记住"用户想不想听"、上一条/下一条先在分 P 之间走、挡住循环。**
     *
     * 上/下一条、随机、元数据原先都在这里被接管,因为队列不在播放器里 —— 播放器只装当前
     * 这一条,timeline 答不上"有没有下一条"。队列住进 playlist 之后这些问题播放器自己就能答,
     * 而且答完会发对应的 `onXxxChanged`,MediaController 那份命令缓存于是跟得上,
     * 通知栏和 app 内的按钮走同一条标准命令。
     *
     * 基类是 `ForwardingSimpleBasePlayer` 而不是 `ForwardingPlayer`:后者的覆写会打破 Player
     * 的接口契约(Media3 因此不推荐),前者把每个操作收成一个 `handleXxx`,状态仍从被包的
     * 播放器现读。
     */
    private inner class QueuePlayer(player: Player) : ForwardingSimpleBasePlayer(player) {

        /**
         * 外部媒体控制器(车机、蓝牙)只认布尔随机开关,映射为随机与正序。
         *
         * 倒序态不在 `getState()` 里把 `shuffleModeEnabled` 改成 false:Media3 1.10.1 的
         * `Timeline.toBundle` 只跨进程传 `shuffledWindowIndices`,`MediaControllerImplBase`
         * 靠 `shuffleModeEnabled` 决定 `hasNextMediaItem` 与乐观跳转方向(javap 验证);
         * 强压成 false 会让控制器端按正序算上下条。应用内 UI 一律读 [QueueState.order]。
         */
        override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
            setQueueOrder(if (shuffleModeEnabled) QueueOrder.Shuffle else QueueOrder.Forward, fromUser = true)
            return Futures.immediateVoidFuture()
        }

        /**
         * 播完即停是产品约束(DESIGN 2.4b),循环不接受外部设置。
         *
         * **只留空实现,不从命令集里撤掉这一条。** 撤命令那一版换来的是通知栏不画一个按下去
         * 没反应的循环键;代价是整个应用的暂停键失效、媒体通知不出现 —— 命令集是所有控制器
         * 共用的一份契约,而 `MediaController` 在命令不可用时是**静默返回**,一行日志都没有。
         * 一个多余的循环按钮换不来这个风险。
         */
        override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
            if (repeatMode != Player.REPEAT_MODE_OFF) {
                BiliLog.w("不支持循环(DESIGN 2.4b),忽略 repeatMode=$repeatMode")
            }
            return Futures.immediateVoidFuture()
        }

        /**
         * 上一条/下一条**先在分 P 之间走**。分 P 不是队列项(见 [QueueItem]),播放器不知道它们,
         * 所以只能在命令这一层接住。通知栏、耳机线控与 app 内按钮都发 `seekToNext/Previous`,
         * 在这里一处兑现。
         *
         * 队列末条上 `BasePlayer.seekToNext` 走 `ignoreSeek`,仍以 INDEX_UNSET 调到这里
         * (1.10.1 javap 验证),末条视频的下一 P 因此可达。
         *
         * 上一条沿用标准语义的前半截:播过 `maxSeekToPreviousPosition` 先回本 P 开头,
         * 那一段交给基类。`*_MEDIA_ITEM` 两条命令不在此列,它们是"跳到队列里另一条"。
         */
        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            val part = when (seekCommand) {
                Player.COMMAND_SEEK_TO_NEXT -> neighbourPart(1)
                Player.COMMAND_SEEK_TO_PREVIOUS ->
                    if (player.currentPosition <= player.maxSeekToPreviousPosition) neighbourPart(-1) else null
                else -> null
            }
            if (part == null) return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
            playPart(part)
            return Futures.immediateVoidFuture()
        }
    }

    private inner class SessionCallback : MediaSession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult =
            MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                        .add(SessionCommand(ACTION_ACTIVATE_FRAME, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_RETRY_QUEUE, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_EXTEND_QUEUE, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_LOAD_ALL_QUEUE, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_CANCEL_LOAD_ALL_QUEUE, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_OPEN_LIVE, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_PLAY_PART, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_SET_QUALITY, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_SET_AUDIO_QUALITY, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_RETRY, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_FLUSH_PROGRESS, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_SLEEP_TIMER, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_CYCLE_QUEUE_ORDER, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_SET_QUEUE_ORDER, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_CYCLE_END_MODE, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_SET_END_MODE, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_ENQUEUE_ITEM, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_MOVE_QUEUE_ITEM, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_REMOVE_QUEUE_ITEM, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_CLEAR_QUEUE_EXCEPT_CURRENT, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_RESET_QUEUE, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_NIGHT_HOLD_END, Bundle.EMPTY))
                        .add(SessionCommand(ACTION_STOP_SERVICE, Bundle.EMPTY))
                        .build()
                )
                .build()

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                ACTION_ACTIVATE_FRAME -> activateFrame(args)
                ACTION_RETRY_QUEUE -> liveFrame?.let { frame -> currentItem()?.let { enrichFrame(frame, it.bvid) } }
                ACTION_EXTEND_QUEUE -> extendQueue(before = args.getBoolean(EXTRA_BEFORE))
                ACTION_LOAD_ALL_QUEUE -> loadAllQueue()
                ACTION_CANCEL_LOAD_ALL_QUEUE -> cancelLoadAllQueue()
                ACTION_OPEN_LIVE -> playLive(args)
                ACTION_PLAY_PART -> playPart(
                    args.getLong(EXTRA_CID),
                    args.getLong(EXTRA_POSITION_MILLIS),
                )
                ACTION_SET_QUALITY -> setQuality(args.getInt(EXTRA_QUALITY))
                ACTION_SET_AUDIO_QUALITY -> setAudioQuality(args.getInt(EXTRA_QUALITY))
                ACTION_RETRY -> retryNow()
                ACTION_FLUSH_PROGRESS -> leaveFrame(args.getString(EXTRA_FRAME_ID).orEmpty())
                ACTION_CYCLE_QUEUE_ORDER -> setQueueOrder(queueOrder.next())
                ACTION_SET_QUEUE_ORDER -> setQueueOrder(QueueOrder.fromPrefs(args.getString(EXTRA_QUEUE_ORDER)))
                ACTION_CYCLE_END_MODE -> setEndMode(endMode.next())
                ACTION_SET_END_MODE -> setEndMode(PlayEndMode.fromPrefs(args.getString(EXTRA_END_MODE)))
                ACTION_ENQUEUE_ITEM -> enqueueItem(args)
                ACTION_MOVE_QUEUE_ITEM -> moveQueueItem(args)
                ACTION_REMOVE_QUEUE_ITEM -> removeQueueItem(args)
                ACTION_CLEAR_QUEUE_EXCEPT_CURRENT -> clearQueueExceptCurrent()
                ACTION_RESET_QUEUE -> resetLiveQueue()
                ACTION_NIGHT_HOLD_END -> {
                    nightStopAtEnd = args.getBoolean(EXTRA_NIGHT_HOLD_END, false)
                    applyStopAtEndOfItem()
                }
                // 播放器的生命周期到此为止,见 [ACTION_STOP_SERVICE]。
                ACTION_STOP_SERVICE -> pauseAllPlayersAndStopSelf()
                // 分钟数是三态里唯一带参数的那个:大于 0 即定时,[SLEEP_END_OF_ITEM] 即播完这条,
                // 其余(含缺省)即取消。用一个 Int 表达而不是再加一个布尔 extra —— 模式互斥之后
                // 两个字段能拼出的组合比模式还多,又要在这里判一次哪个说了算。
                //
                // 带着 [EXTRA_SLEEP_DELTA_MINUTES] 时是在正在走的倒计时上加减,不是重设:重设会把
                // 秒数抹成整分钟,23:41 加一分钟变成 25:00。
                ACTION_SLEEP_TIMER -> if (args.containsKey(EXTRA_SLEEP_DELTA_MINUTES)) {
                    sleepTimer.extend(args.getInt(EXTRA_SLEEP_DELTA_MINUTES) * 60_000L)
                } else {
                    sleepTimer.start(
                        when (val minutes = args.getInt(EXTRA_SLEEP_MINUTES, SLEEP_TIMER_OFF)) {
                            SLEEP_END_OF_ITEM -> SleepTimerMode.EndOfItem
                            in 1..Int.MAX_VALUE -> SleepTimerMode.After(minutes)
                            else -> SleepTimerMode.Off
                        },
                    )
                }

                else -> return super.onCustomCommand(session, controller, customCommand, args)
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    companion object {
        /** 视频页到了前台,报出自己的帧。幂等,见 [activateFrame]。 */
        const val ACTION_ACTIVATE_FRAME = "dev.bilby.ACTIVATE_FRAME"

        /** 队列没建成,再建一次。见 [QueueState.incomplete]。 */
        const val ACTION_RETRY_QUEUE = "dev.bilby.RETRY_QUEUE"

        /** 往队列的一头续取,[EXTRA_BEFORE] 指明哪头。见 [extendQueue]。 */
        const val ACTION_EXTEND_QUEUE = "dev.bilby.EXTEND_QUEUE"

        /** 顺序加载当前队列来源的全部前后页。见 [loadAllQueue]。 */
        const val ACTION_LOAD_ALL_QUEUE = "dev.bilby.LOAD_ALL_QUEUE"

        /** 取消正在进行的整队列加载。见 [cancelLoadAllQueue]。 */
        const val ACTION_CANCEL_LOAD_ALL_QUEUE = "dev.bilby.CANCEL_LOAD_ALL_QUEUE"

        const val EXTRA_FRAME_ID = "frameId"

        /** [QueueContext] 的 JSON,见 [dev.bilby.data.encodeQueueContext]。 */
        const val EXTRA_QUEUE_CONTEXT = "queueContext"

        const val EXTRA_BEFORE = "before"

        /** 打开一个直播间。幂等,见 [playLive]。 */
        const val ACTION_OPEN_LIVE = "dev.bilby.OPEN_LIVE"

        /** 换分 P。 */
        const val ACTION_PLAY_PART = "dev.bilby.PLAY_PART"

        /** 切清晰度。服务重取并停在原位置。 */
        const val ACTION_SET_QUALITY = "dev.bilby.SET_QUALITY"

        /** 切音质,参数同样是 [EXTRA_QUALITY](音质 id)。 */
        const val ACTION_SET_AUDIO_QUALITY = "dev.bilby.SET_AUDIO_QUALITY"

        /** 见 [retryNow]。 */
        const val ACTION_RETRY = "dev.bilby.RETRY"

        /**
         * 这次观看多半到此为止:本地副本的进度落盘,当前位置立刻报上去(见 [ProgressSession.flush])。
         * 播放页离开时发。
         *
         * 落盘不能指望随后那次暂停:缓冲中离开时 isPlaying 早已是 false,暂停不再触发
         * onIsPlayingChanged,那里的落盘就走不到。
         *
         * 命令里不带位置:位置归播放器,而播放器归服务。页面能提供的只有时机。
         */
        const val ACTION_FLUSH_PROGRESS = "dev.bilby.FLUSH_PROGRESS"

        const val ACTION_SLEEP_TIMER = "dev.bilby.SLEEP_TIMER"

        const val ACTION_CYCLE_QUEUE_ORDER = "dev.bilby.CYCLE_QUEUE_ORDER"
        const val ACTION_SET_QUEUE_ORDER = "dev.bilby.SET_QUEUE_ORDER"
        const val EXTRA_QUEUE_ORDER = "queueOrder"
        const val ACTION_CYCLE_END_MODE = "dev.bilby.CYCLE_END_MODE"
        const val ACTION_SET_END_MODE = "dev.bilby.SET_END_MODE"
        const val EXTRA_END_MODE = "endMode"
        const val ACTION_ENQUEUE_ITEM = "dev.bilby.ENQUEUE_ITEM"
        const val ACTION_MOVE_QUEUE_ITEM = "dev.bilby.MOVE_QUEUE_ITEM"
        const val ACTION_REMOVE_QUEUE_ITEM = "dev.bilby.REMOVE_QUEUE_ITEM"
        const val ACTION_CLEAR_QUEUE_EXCEPT_CURRENT = "dev.bilby.CLEAR_QUEUE_EXCEPT_CURRENT"
        const val ACTION_RESET_QUEUE = "dev.bilby.action.RESET_QUEUE"
        const val ACTION_NIGHT_HOLD_END = "dev.bilby.NIGHT_HOLD_END"
        const val EXTRA_NIGHT_HOLD_END = "nightHoldEnd"
        const val EXTRA_DURATION_SECONDS = "durationSeconds"
        const val EXTRA_PLAY_NEXT = "playNext"
        const val EXTRA_TO_INDEX = "toIndex"

        /**
         * 播放器的生命周期到此为止,见 [stop]。
         *
         * 收到之后走的是 `pauseAllPlayersAndStopSelf()`,而不是把服务 `stopService` 掉:
         * 播放停下之后 `isPlaybackOngoing()` 还会在 foreground service timeout 那段时间里为真,
         * 那期间服务停不掉(同 [onTaskRemoved])。
         */
        const val ACTION_STOP_SERVICE = "dev.bilby.STOP_SERVICE"

        /** 分钟数,或下面两个哨兵之一。三种定时模式互斥,所以只需要这一个字段。 */
        const val EXTRA_SLEEP_MINUTES = "minutes"

        /** 播完当前这条就停,不设时长。 */
        const val SLEEP_END_OF_ITEM = -2

        /** 取消定时,也是 [EXTRA_SLEEP_MINUTES] 缺省时的取值。 */
        const val SLEEP_TIMER_OFF = -1

        /** 在正在走的定时上加减几分钟,可为负。没在按时长计时时什么都不做。 */
        const val EXTRA_SLEEP_DELTA_MINUTES = "deltaMinutes"

        const val EXTRA_BVID = "bvid"

        /** 要换到哪一 P,只属于 [ACTION_PLAY_PART]。**报帧的那条命令不带它**,见 [activateFrame]。 */
        const val EXTRA_CID = "cid"

        /**
         * 切过去之后从第几毫秒起播,只属于 [ACTION_PLAY_PART],缺省(0)表示按解析器给的位置。
         *
         * 唯一的发送方是云端续播提示:它说的是"别处看到这一 P 的第几秒",不带位置切过去就
         * 落在开头,提示里那个数字白读了。页内切 P 不带。
         */
        const val EXTRA_POSITION_MILLIS = "positionMillis"
        const val EXTRA_QUALITY = "quality"
        const val EXTRA_TITLE = "title"
        const val EXTRA_UP_NAME = "upName"
        const val EXTRA_COVER_URL = "coverUrl"
        const val EXTRA_ROOM_ID = "roomId"

        /** 要哪一档。0 表示页面还没拿到档位清单,由服务按默认档要。见 [MediaItem.liveQn]。 */
        const val EXTRA_LIVE_QN = "liveQn"

        /**
         * 这个直播间只要声音。**它和 [EXTRA_LIVE_QN] 一样是装载参数**:值变了就重新取一次流,
         * 没变的那些趟只更新元数据(见 [playLive])。
         */
        const val EXTRA_LIVE_ONLY_AUDIO = "liveOnlyAudio"

        /**
         * 同一条最多试几次(含第一次)。3 次意味着最坏等 1 + 2 = 3 秒后放弃 —— 再多几档,
         * 一条已经删掉的视频要让人干等十几秒才等来那句"播不了"。
         */
        private const val MAX_ATTEMPTS = 3

        /** 退避的第一档,之后每次翻倍:1s、2s。 */
        private const val RETRY_BASE_DELAY_MILLIS = 1_000L

        /** 见 [startTicking]。 */
        private const val POSITION_TICK_INTERVAL_MILLIS = 500L

        /**
         * 连续播够这么久才认为这条内容是好的,把重试计数清零(见 [startTicking])。
         *
         * 取 5 秒是对着 `PlaybackFailure` 那边的宽限期定的:界面也要等错误稳定 5 秒才显示。
         * 两处用同一个时长,于是"界面开始报错"和"重试额度不再续"说的是同一件事。
         */
        private const val RETRY_RESET_AFTER_PLAYING_MILLIS = 5_000L

        @Volatile
        private var runningService: AudioPlaybackService? = null

        /**
         * 允不允许离开应用后继续播。**只有听视频算数**,看视频退到后台就该停。
         *
         * 放在这里而不是走 `SessionCommand`:自定义命令是异步投递的,而 [pauseForAppBackground]
         * 由 `Activity.onStop` 同步调用 —— "打开听视频后立刻锁屏"这条最常见的路径上,命令很
         * 可能还没到,服务读到的仍是 false,刚开的听视频当场被摁停。同进程的一个 volatile
         * 字段没有这个窗口,写完立刻可见。
         *
         * 这是策略,不是播放控制:播放控制(播/停/切/跳)一律仍走 MediaController。
         */
        @Volatile
        var backgroundPlaybackAllowed: Boolean = false
            private set

        fun setBackgroundPlaybackAllowed(allowed: Boolean) {
            backgroundPlaybackAllowed = allowed
        }

        /**
         * 应用退到后台。看视频就暂停,听视频继续。
         *
         * 这条路由确实绕过了 MediaController:要表达的东西在 MediaController 的命令集里没有
         * 对应项,而服务与 UI 同进程。服务在这里操作的是它自己的播放器,不是外部越过 session
         * 去控制它。
         */
        fun pauseForAppBackground() {
            runningService?.pauseForAppBackground()
        }

        /**
         * 导航栈上还剩哪些视频页(帧 id)。不在里面的帧连同快照丢掉。
         *
         * 同进程直接调,和 [stop] 同一个理由:这是导航栈的事实,不是播放控制;调用方是
         * MainActivity,它看得到整个导航栈,而 MediaController 只属于某一个页面。
         */
        fun retainFrames(ids: Set<String>) {
            runningService?.retainFrames(ids)
        }

        private val _state = MutableStateFlow(AudioPlaybackUiState())

        /** UI 观察这个;控制动作走 MediaController,不要反过来改它。 */
        val state: StateFlow<AudioPlaybackUiState> = _state.asStateFlow()

        /**
         * **当场读一次播放位置**,服务没起来(或播放器还没建)时为 null。
         *
         * [positionTicks] 是半秒一条的快照,消费方要更细的粒度得自己外推;而外推要有一个速率,
         * 唯一能拿到的是 `playbackParameters.speed` —— 那是**请求**的倍速,立刻生效,而位置要
         * 等已经写进 AudioTrack 的那几百毫秒旧倍速音频放完才跟上(media3 用一队 checkpoint 记
         * 着新参数从哪个输出位置起算,见 `DefaultAudioSink.applyMediaPositionParameters`)。
         * 两者在变速的那一小段里说的不是同一件事,而弹幕位置是位置的直接函数,差多少就跳多少。
         *
         * 这里问的是播放器本人,没有第二个估计器。**这和 `MediaController` 的那个同名方法不是
         * 一回事** —— 那一侧是跨进程的外推,锚点是它的私有状态(见
         * [dev.bilby.player.PositionTick])。但它**不是逐帧连续的**:非 offload 时返回播放线程
         * 每轮 `doSomeWork` 写一次的 `PlaybackInfo.positionUs`,播放中每 10ms 一格,不外推
         * (media3 1.10.1,`ExoPlayerImpl.getCurrentPositionUsInternal`)。按帧取位置的消费方
         * 要自己平滑。
         *
         * **只能在主线程调**:ExoPlayer 认自己的 application looper,而服务与界面同进程、
         * 都在主线程上。控制动作仍旧全走 MediaController,这里出去的只有状态。
         */
        fun currentPositionMillis(): Long? =
            runningService?.takeIf { it::player.isInitialized }?.player?.currentPosition

        /**
         * 当场读播放器本人的画面尺寸。`MediaController` 在有 masked 命令(`setVideoSurfaceView`、
         * `setTrackSelectionParameters`)在飞时把 `onPlayerInfoChanged` 攒进 `pendingPlayerInfo`
         * 而不派发,且 `interfaceVersion >= 5` 时 future 完成不触发 fallback flush,会导致自动
         * 连播切视频后 `controller.videoSize` 卡在上一条竖屏视频的尺寸上。
         */
        fun videoSize(): VideoDimensions? =
            runningService?.takeIf { it::player.isInitialized }?.player?.videoSize
                ?.let { VideoDimensions(it.width, it.height, it.pixelWidthHeightRatio) }

        private val _positionTicks = MutableStateFlow(PositionTick())

        /**
         * 播放位置的权威读数,由服务这一侧发出,见 [PositionTick]。
         *
         * **和 [state] 分开一条流**:它每半秒变一次,并进 [state] 的话每一个读播放状态的
         * 组合都会跟着重组。读它的是弹幕时钟和弹幕分段拉取,两者要的都是位置本身。
         */
        val positionTicks: StateFlow<PositionTick> = _positionTicks.asStateFlow()

        private val _sleepTimerState = MutableStateFlow(SleepTimerState())
        val sleepTimerState: StateFlow<SleepTimerState> = _sleepTimerState.asStateFlow()

        private val _volumeBoost = MutableStateFlow(1f)
        val volumeBoost: StateFlow<Float> = _volumeBoost.asStateFlow()

        fun setVolumeBoost(boost: Float) {
            val clamped = boost.coerceIn(1f, MAX_VOLUME_SCALE)
            _volumeBoost.value = clamped
            runningService?.let { service ->
                service.audioEnhanceProcessor.setVolumeBoost(clamped)
                service.applyAudioOffloadPolicy()
            }
        }

        /**
         * 播放器的生命周期到此为止。
         *
         * 队列从第一个播放页打开开始存在,到 backstack 上再没有播放页为止 —— 调用方是
         * MainActivity,判据是"还有没有播放页",不是"这一页是被弹出还是被覆盖"。
         * 后者是导航层的判断,CLAUDE.md 记着它被做错过。
         *
         * **停的动作由服务自己做。** `stopService` 和 `stopSelf` 受同一条约束:播放暂停、停止、
         * 失败或结束之后 `isPlaybackOngoing()` 仍会在 foreground service timeout 那段时间里为真,
         * 那期间服务停不掉,而这里要的是当场停。走 MediaController 的调用方发
         * [ACTION_STOP_SERVICE],落到同一个 `pauseAllPlayersAndStopSelf()`。
         */
        fun stop(context: Context) {
            val service = runningService
            if (service != null) {
                service.pauseAllPlayersAndStopSelf()
            } else {
                // 服务没起来。这一句此时是空操作,留着是为了连带撤掉可能还在路上的那次启动。
                context.stopService(Intent(context, AudioPlaybackService::class.java))
            }
        }

        /** UI 用它建 MediaController(播放/暂停/上下条/随机/定时/打开视频都走 controller)。 */
        fun sessionToken(context: Context): SessionToken =
            SessionToken(context, ComponentName(context, AudioPlaybackService::class.java))
    }
}
