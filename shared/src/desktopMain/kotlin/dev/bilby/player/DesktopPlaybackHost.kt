package dev.bilby.player

import dev.bilby.AppContainer
import dev.bilby.BiliLog
import dev.bilby.BvidCodec
import dev.bilby.api.BiliConstants
import dev.bilby.api.BiliResult
import dev.bilby.data.AudioEnhancePrefs
import dev.bilby.data.AudioNormalizationMode
import dev.bilby.data.CollectionKey
import dev.bilby.data.CollectionPlaybackTarget
import dev.bilby.data.OpenedQueue
import dev.bilby.data.PlayEndMode
import dev.bilby.data.PlayInfo
import dev.bilby.data.QueueContext
import dev.bilby.data.QueueFeed
import dev.bilby.data.QueueOrder
import dev.bilby.data.QueueSource
import dev.bilby.data.SettingsStore
import dev.bilby.data.decodeQueueContext
import dev.bilby.data.resolveCollectionTargets
import dev.bilby.data.resolveEffectiveResumeMillis
import dev.bilby.data.resumeAtMillisFor
import dev.bilby.elapsedRealtimeMillis
import dev.bilby.getString
import dev.bilby.getStringBlocking
import dev.bilby.offline.OfflineItem
import dev.bilby.offline.OfflineStatus
import dev.bilby.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.openani.mediamp.PlaybackErrorCode
import org.openani.mediamp.PlaybackEvent
import org.openani.mediamp.PlaybackException

/**
 * 桌面上的播放服务。和 Android 的 AudioPlaybackService 一样,**进程里只有一个播放器,归这里
 * 所有**:页面只读 [state]、发命令。
 *
 * 队列、队列栈、上/下一条、随机、自动连播、续取与补全的规则都照搬 Android 服务,那边的注释
 * 是这些规则的出处,这里不再复述理由。差别只在队列存在哪:mpv 一次只装一条,队列是
 * [DesktopQueue] 这份纯状态,轮到哪一条才去取那一条的流。于是"播到时才取流"在这里是自然
 * 成立的(playurl 的直链带时效,见 Android 的 LazyMediaSource),不需要延迟源那一层包装;
 * Android 上"解析早于切条"的那一整类问题(`adoptResolved`)在这里也不存在。
 *
 * 心跳、续播位置、清晰度与音质的默认档和 Android 走同一套公共规则([ProgressSession]、
 * [LoadResolver]、[resumeAtMillisFor]、SettingsStore 的播放偏好)。
 *
 * @param container 取仓库用。平台对象先于容器创建,所以这里拿的是一个延后求值的入口。
 */
class DesktopPlaybackHost(
    private val container: () -> AppContainer,
    private val silentAudioOutput: Boolean = false,
) : PlaybackHost {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)

    private val _state = MutableStateFlow(AudioPlaybackUiState())
    override val state: StateFlow<AudioPlaybackUiState> = _state.asStateFlow()

    private val _positionTicks = MutableStateFlow(PositionTick())
    override val positionTicks: StateFlow<PositionTick> = _positionTicks.asStateFlow()

    private val sleepTimer = SleepTimer(scope) { setPlayWhenReady(false) }
    override val sleepTimerState: StateFlow<SleepTimerState> get() = sleepTimer.state

    override val hasSoftwareVolume: Boolean = true
    private val _softwareVolume = MutableStateFlow(1f)
    override val softwareVolume: StateFlow<Float> = _softwareVolume.asStateFlow()
    private val _softwareMuted = MutableStateFlow(false)
    override val softwareMuted: StateFlow<Boolean> = _softwareMuted.asStateFlow()
    private var audioTouched = false
    private var audioSaveJob: Job? = null

    /** 第一次有页面连上来时才建:mpv 的初始化要加载原生库,没打开过播放页就不必付这个代价。 */
    private var player: DesktopPlayer? = null
    private var handle: MpvPlayerHandle? = null

    private val queue = DesktopQueue()

    /** 队列栈,按帧 id 存。活帧的队列就是 [queue],别的帧存着离开时的快照。 */
    private val frames = mutableMapOf<String, Frame>()
    private var liveFrame: Frame? = null

    /** 队列里那一条是直播时,它的装载参数。直播不是帧,队列只有它一条。 */
    private var liveRoom: PlaybackCommand.OpenLive? = null

    private var enrichJob: Job? = null

    /** 每补全一次 +1,迟到的补全结果靠它作废。 */
    private var openGeneration = 0
    private var extendBeforeJob: Job? = null
    private var extendAfterJob: Job? = null
    private var extendBeforeToken = 0L
    private var extendAfterToken = 0L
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

    private var loadJob: Job? = null
    private var tickJob: Job? = null
    private var progressSession: ProgressSession? = null
    private var historyPauseProbeStarted = false

    /**
     * 当前装进 mpv 的是哪一条(mediaId)、哪一 P。取流回来、打开之前置上,见 [loadCurrent]。
     * 换条时不清:此刻 mpv 里已经没有东西,但 [AudioPlaybackUiState.loadKey] 与 Android 一样
     * 要等新的一条落地才换,页面在这段窗口里靠它和队列当前条对不上来画占位。
     */
    private var loadedMediaId: String? = null
    private var loadedCid: Long = 0
    private var loadedLocalCopy: Boolean = false

    /** 装着的这条视频按顺序的全部分 P,上/下一条与自动连播据此先在 P 之间走。 */
    private var loadedParts: List<Long> = emptyList()

    private var playInfo: PlayInfo? = null

    /** 当前这一条实际在放的那一档。换条清掉,换 P、重试、切清晰度沿用。 */
    private var currentQuality = 0

    /** 这次播放里手动选的画质与音质,0 表示没选过。换一份队列清掉,见 Android 的 sessionQuality。 */
    private var sessionQuality = 0
    private var sessionAudio = 0

    /** 正在取流。换条、换 P、重试时立起,打开之后或失败时落下。 */
    private var loading = false
    private var lastError: String? = null

    /** 这一条播到末尾已经收过尾,同时就是 [AudioPlaybackUiState.stoppedAtEnd]。 */
    private var endHandled = false
    private var nightStopAtEnd = false

    /**
     * 正在取流、还没交给 mpv 的那一次装载要不要起播,不在取流时为 null。
     *
     * 换条时旧的一条先从 mpv 里卸掉,新的一条要等 playurl 回来才打开,这段时间里 mpv 没有
     * 播放意图可存;而用户在这段时间里按下的暂停、离开页面的暂停都得有地方落,否则取流回来
     * 照样出声。
     */
    private var pendingPlayWhenReady: Boolean? = null

    private var cloudResumeMillis: Long? = null
    private var cloudResumeCid: Long = 0

    private var prefsInitialized = false
    private var endMode: PlayEndMode = PlayEndMode.Continue
    private var defaultOrder: QueueOrder = QueueOrder.Forward
    private var frameOrderTouched: Boolean = false
    private var audioEnhancePrefs: AudioEnhancePrefs = AudioEnhancePrefs()
    private var currentTrackVolume: PlayVolumeInfo? = null

    private fun ensurePrefsLoaded() {
        if (prefsInitialized) return
        prefsInitialized = true
        scope.launch {
            var firstLoad = true
            container().settings.playbackPrefs.collect { prefs ->
                endMode = prefs.endMode
                defaultOrder = prefs.order
                if (firstLoad && liveFrame != null && !frameOrderTouched) {
                    val orderChanged = queue.order != prefs.order
                    queue.order = prefs.order
                    if (orderChanged) extendNearEdges()
                }
                firstLoad = false
                publishState()
            }
        }
        scope.launch {
            val audio = container().settings.desktopAudioPrefs.first()
            if (!audioTouched) {
                _softwareVolume.value = audio.volume.coerceIn(0f, MAX_VOLUME_SCALE)
                _softwareMuted.value = audio.muted
                applyAudioToPlayer()
            }
        }
        scope.launch {
            container().settings.audioEnhancePrefs.collect { prefs ->
                audioEnhancePrefs = prefs
                applyAudioToPlayer()
            }
        }
    }

    /** 与 Android 服务共用 [LoadResolver] 规则:离线缓存入口与断网/弱网时直接放本地 video.m4s + audio.m4s。 */
    private val loadResolver by lazy {
        val app = container()
        LoadResolver(
            localCopy = app.offlineStore::completedFor,
            parts = { bvid ->
                (app.videoRepository.getVideoDetail(bvid) as? BiliResult.Ok)?.value?.let { detail ->
                    VideoParts(detail.cid, detail.pages.map { it.cid })
                }
            },
            serverPart = app.subtitleRepository::lastPlayedCid,
            networkAvailable = { app.platform.network.hasInternet() },
            networkResponsive = { probeApi(app.biliClient) },
        )
    }

    /** 队列栈的一帧,字段含义同 Android 服务的 Frame。 */
    private class Frame(val id: String, val context: QueueContext) {
        var label = ""
        var source: QueueSource? = null
        var feed: QueueFeed? = null
        var enriching = false
        var incomplete = false
        var detached = false
        var anchorBvid = ""
        var pendingReset = false
        var snapshot: FrameSnapshot? = null
    }

    private class FrameSnapshot(
        val items: List<QueueItem>,
        val index: Int,
        val cid: Long,
        val positionMillis: Long,
        val order: QueueOrder,
        val detached: Boolean = false,
        val pagination: QueuePaginationSnapshot = QueuePaginationSnapshot(),
    )

    // 弹幕时钟逐帧调这里,所以读不经 JNI 的那一份,见 DesktopPlayer.positionMillis。
    override fun currentPositionMillis(): Long? = player?.takeIf { loadedMediaId != null }?.observedPositionMillis

    /**
     * 播放器自己的音量，0..2（支持最高 200%）。0..100% 走 mpv 基础 `volume`，
     * 超过 100% 部分转为精确线性振幅分贝增益写入 `volume-gain`，避免 mpv 立方缩放爆音。
     */
    var volume: Float
        get() = if (_softwareMuted.value) 0f else _softwareVolume.value
        set(value) = setSoftwareVolume(value)

    override fun setSoftwareVolume(volume: Float) {
        ensurePrefsLoaded()
        audioTouched = true
        val clamped = volume.coerceIn(0f, MAX_VOLUME_SCALE)
        _softwareVolume.value = clamped
        if (clamped > 0f && _softwareMuted.value) {
            _softwareMuted.value = false
        }
        applyAudioToPlayer()
        schedulePersistAudio()
    }

    override fun setSoftwareMuted(muted: Boolean) {
        ensurePrefsLoaded()
        audioTouched = true
        if (_softwareMuted.value == muted) return
        _softwareMuted.value = muted
        if (!muted && _softwareVolume.value <= 0f) {
            _softwareVolume.value = DEFAULT_UNMUTE_VOLUME
        }
        applyAudioToPlayer()
        schedulePersistAudio()
    }

    private fun applyAudioToPlayer() {
        val vol = _softwareVolume.value.coerceIn(0f, MAX_VOLUME_SCALE)
        val baseVolume = vol.coerceAtMost(1f) * 100.0
        val normEnabled = audioEnhancePrefs.normalization != AudioNormalizationMode.Off
        val hookActive = !silentAudioOutput && WasapiAudioEnhanceHook.isInstalled
        if (hookActive) {
            WasapiAudioEnhanceHook.updateConfig(
                DesktopAudioEnhanceConfig(
                    volumeBoost = vol.coerceIn(1f, MAX_VOLUME_SCALE),
                    normalization = audioEnhancePrefs.normalization,
                    loudnessGainDb = if (normEnabled) computeLoudnessGainDb(currentTrackVolume, peakLimit = false) else 0.0,
                    denoise = audioEnhancePrefs.denoise,
                ),
            )
        }
        val mpv = player?.mpv ?: return
        if (hookActive) {
            // 0..100% 走 WASAPI 会话音量（ISimpleAudioVolume，位于后处理之后）；100%..200% 增益、
            // EBU R128、动态稳定 DRC、人声降噪与防破音软限幅全部由 WasapiAudioEnhanceHook 内的 AudioEnhanceEngine 处理。
            mpv.setPropertyDouble("volume", baseVolume)
            mpv.setPropertyDouble("volume-gain", 0.0)
            mpv.setPropertyString("mute", if (_softwareMuted.value) "yes" else "no")
            return
        }
        // 非 Windows 或 COM 挂接失败时的安全退路：保留峰值受限的静态增益，不调用 mediamp 缺失的 avfilter 滤镜。
        val boostDb = volumeBoostDb(vol)
        val normDb = if (normEnabled) computeLoudnessGainDb(currentTrackVolume, peakLimit = true) else 0.0
        val totalGainDb = (boostDb + normDb).coerceIn(-24.0, 24.0)
        mpv.setPropertyDouble("volume", baseVolume)
        mpv.setPropertyDouble("volume-gain", totalGainDb)
        mpv.setPropertyString("mute", if (_softwareMuted.value || silentAudioOutput) "yes" else "no")
    }

    private fun schedulePersistAudio() {
        audioSaveJob?.cancel()
        val vol = _softwareVolume.value
        val muted = _softwareMuted.value
        audioSaveJob = scope.launch {
            delay(AUDIO_SAVE_DEBOUNCE_MILLIS)
            container().persistScope.launch {
                container().settings.saveDesktopAudio(vol, muted)
            }
        }
    }

    // 桌面窗口最小化不暂停,没有"后台"这回事,这两个开关无事可做。
    override fun setBackgroundPlaybackAllowed(allowed: Boolean) = Unit
    override fun pauseForAppBackground() = Unit

    override fun retainFrames(ids: Set<String>) {
        frames.keys.retainAll(ids)
        val live = liveFrame ?: return
        if (live.id in ids) return
        liveFrame = null
        enrichJob?.cancel()
        cancelQueueJobs()
        queue.cancelExtend()
        queue.finishLoadAll()
        sleepTimer.cancel()
        persistCachedProgress()
        progressSession?.flush()
        pause()
        publishState()
    }

    private fun leaveFrame(frameId: String) {
        if (frameId.isNotEmpty() && liveFrame?.id != frameId) return
        sleepTimer.cancel()
        persistCachedProgress()
        progressSession?.flush()
        pause()
    }

    override fun stop() {
        // 关窗/停播路径运行在 EDT 上，用非阻塞 observedPositionMillis 避免同步 JNI 抢 mpv 核心锁卡死退出。
        persistCachedProgress()
        closeProgressSession(atMillis = player?.observedPositionMillis)
        loadJob?.cancel()
        tickJob?.cancel()
        enrichJob?.cancel()
        cancelQueueJobs()
        sleepTimer.cancel()
        player?.mediamp?.stopPlayback()
        frames.clear()
        liveFrame = null
        liveRoom = null
        queue.set(emptyList(), 0)
        clearLoaded()
        sessionQuality = 0
        sessionAudio = 0
        loading = false
        lastError = null
        endHandled = false
        pendingPlayWhenReady = null
        _state.value = AudioPlaybackUiState()
        _positionTicks.value = PositionTick()
    }

    override fun connect(onConnected: (PlayerHandle) -> Unit): PlayerConnection {
        ensurePrefsLoaded()
        val handle = handle ?: run {
            if (!silentAudioOutput) {
                WasapiAudioEnhanceHook.ensureInstalled()
            }
            val created = DesktopPlayer(scope.coroutineContext, silentAudioOutput = silentAudioOutput)
            player = created
            applyAudioToPlayer()
            watchEnded(created)
            watchPlaybackState(created)
            MpvPlayerHandle(created, this, scope).also { handle = it }
        }
        onConnected(handle)
        // 断开不关播放器:它归这里所有,页面离开只是不再看它。
        return object : PlayerConnection {
            override fun release() = Unit
        }
    }

    internal fun handle(command: PlaybackCommand) {
        ensurePrefsLoaded()
        when (command) {
            is PlaybackCommand.ActivateFrame -> activateFrame(command)
            is PlaybackCommand.PlayPart -> if (liveRoom == null) playPart(command.cid, command.positionMillis ?: 0)
            is PlaybackCommand.SetQuality -> setQuality(command.quality)
            is PlaybackCommand.SetAudioQuality -> setAudioQuality(command.quality)
            PlaybackCommand.Retry -> reloadThisItem()
            is PlaybackCommand.OpenLive -> playLive(command)
            is PlaybackCommand.FlushProgress -> leaveFrame(command.frameId)
            is PlaybackCommand.SetSleepTimer -> sleepTimer.start(command.mode)
            is PlaybackCommand.AdjustSleepTimer -> sleepTimer.extend(command.deltaMinutes * 60_000L)
            PlaybackCommand.RetryQueue -> liveFrame?.let { frame -> queue.current?.let { enrichFrame(frame, it.bvid) } }
            is PlaybackCommand.ExtendQueue -> extendQueue(command.before)
            PlaybackCommand.LoadAllQueue -> loadAllQueue()
            PlaybackCommand.CancelLoadAllQueue -> cancelLoadAllQueue()
            PlaybackCommand.CycleQueueOrder -> setQueueOrder(queue.order.next())
            is PlaybackCommand.SetQueueOrder -> setQueueOrder(command.order)
            PlaybackCommand.CycleEndMode -> setEndMode(endMode.next())
            is PlaybackCommand.SetEndMode -> setEndMode(command.mode)
            is PlaybackCommand.EnqueueItem -> enqueueItem(command.frameId, command.item, command.playNext)
            is PlaybackCommand.MoveQueueItem -> moveQueueItem(command.bvid, command.toIndex)
            is PlaybackCommand.RemoveQueueItem -> removeQueueItem(command.bvid)
            PlaybackCommand.ClearQueueExceptCurrent -> clearQueueExceptCurrent()
            PlaybackCommand.ResetQueue -> resetLiveQueue()
            is PlaybackCommand.SetNightHoldCurrentEnd -> nightStopAtEnd = command.enabled
        }
    }

    // ---- 界面的播放控制,由 MpvPlayerHandle 转进来 ----

    internal val playWhenReady: Boolean
        get() = pendingPlayWhenReady ?: player?.mediamp?.state?.value?.playWhenReady ?: false

    fun play() {
        if (endHandled && liveRoom == null) {
            player?.mediamp?.seekTo(0)
            onSeeked(0)
        }
        setPlayWhenReady(true)
    }

    fun pause() = setPlayWhenReady(false)

    /** 放或停。取流途中落在 [pendingPlayWhenReady] 上。 */
    private fun setPlayWhenReady(value: Boolean) {
        if (pendingPlayWhenReady != null) {
            pendingPlayWhenReady = value
        }
        if (value) endHandled = false
        val mediamp = player?.mediamp ?: return
        if (value) mediamp.play() else mediamp.pause()
        // 立刻同步对外状态，避免等半秒刻度或 mpv 异步事件回来期间按钮状态滞后。
        val immediatePlaying = if (!value) false else mediamp.state.value.isPlaying
        _state.update { it.copy(isPlaying = immediatePlaying, stoppedAtEnd = endHandled) }
        emitPositionTick()
    }

    private fun setQueueOrder(order: QueueOrder) {
        frameOrderTouched = true
        val orderChanged = queue.order != order
        queue.order = order
        defaultOrder = order
        val promotedMode = if (orderChanged && order != QueueOrder.Forward && endMode != PlayEndMode.Continue) {
            PlayEndMode.Continue
        } else {
            endMode
        }
        endMode = promotedMode
        container().persistScope.launch {
            val settings = container().settings
            settings.savePlaybackPrefs(settings.playbackPrefs.first().copy(endMode = promotedMode, order = order))
        }
        if (orderChanged) extendNearEdges()
        publishState()
    }

    private fun setEndMode(mode: PlayEndMode) {
        if (endMode == mode) return
        endMode = mode
        container().persistScope.launch {
            val settings = container().settings
            settings.savePlaybackPrefs(settings.playbackPrefs.first().copy(endMode = mode))
        }
        publishState()
    }

    /** 跳到队列里的第 [index] 条。已经是它就只在这一条里跳,同 Media3 的 `seekTo(index, position)`。 */
    internal fun seekToQueueIndex(index: Int, positionMillis: Long) {
        if (index == queue.index) {
            handle?.seekTo(positionMillis)
            return
        }
        moveTo(index, playWhenReady, startMillis = positionMillis.takeIf { it > 0 })
    }

    /** 下一条先在分 P 之间走,见 Android 的 QueuePlayer.handleSeek。 */
    fun seekToNext() {
        if (liveRoom != null) return
        neighbourPart(1)?.let {
            playPart(it)
            return
        }
        queue.nextIndex()?.let { moveTo(it, playWhenReady) }
    }

    /**
     * 上一条沿用 Media3 `seekToPrevious` 的语义:播过 [MAX_SEEK_TO_PREVIOUS_MILLIS] 先回本 P
     * 开头,否则先走上一 P,再走队列里的上一条,都没有也回开头。
     */
    fun seekToPrevious() {
        if (liveRoom != null) return
        val position = player?.positionMillis ?: 0L
        if (position <= MAX_SEEK_TO_PREVIOUS_MILLIS) {
            neighbourPart(-1)?.let {
                playPart(it)
                return
            }
            queue.previousIndex()?.let {
                moveTo(it, playWhenReady)
                return
            }
        }
        handle?.seekTo(0)
    }

    private val canPrevious: Boolean get() = queue.previousIndex() != null || neighbourPart(-1) != null
    private val canNext: Boolean get() = queue.nextIndex() != null || neighbourPart(1) != null

    // ---- 队列栈 ----

    /** 视频页到了前台,报出自己的帧。三种情况与 Android 的 activateFrame 相同。 */
    private fun activateFrame(command: PlaybackCommand.ActivateFrame) {
        val frameId = command.frameId
        val bvid = command.bvid
        if (frameId.isEmpty() || bvid.isEmpty()) {
            BiliLog.w("ActivateFrame 缺 frameId 或 bvid,忽略")
            return
        }
        // 指名在入口取走,理由见 [PartRequest]。
        val startHint = container().partRequest.consumeHint(bvid)
        val requestedCid = startHint.cid
        val fallbackStartMillis = startHint.fallbackPositionMillis.takeIf { it > 0L }

        val live = liveFrame
        if (live?.id == frameId) {
            resumeFrame(live, bvid, requestedCid, fallbackStartMillis)
            return
        }
        val context = decodeQueueContext(command.queueContext) ?: QueueContext.Affiliation
        suspendLiveFrame()
        val frame = frames.getOrPut(frameId) { Frame(frameId, context) }
        val snapshot = frame.snapshot
        if (snapshot != null) restoreFrame(frame, snapshot) else openFrame(frame, bvid, requestedCid, fallbackStartMillis)
    }

    /** 回到了活帧那一页。不续播,理由见 Android 的 resumeFrame;云端进度在这里核对。 */
    private fun resumeFrame(frame: Frame, bvid: String, requestedCid: Long, fallbackStartMillis: Long?) {
        val current = queue.current?.bvid
        if (current != null) {
            if (current == bvid) {
                if (requestedCid != 0L && requestedCid != loadedCid) {
                    playPart(requestedCid, fallbackStartMillis ?: 0L)
                } else if (fallbackStartMillis != null && (player?.observedPositionMillis ?: 0L) < 1_000L) {
                    handle?.seekTo(fallbackStartMillis)
                }
            }
            reconcileCloudProgress(current)
        }
        publishState()
        if (frame.incomplete && current != null) enrichFrame(frame, current)
    }

    /** 活帧退到栈里:存下它此刻的队列、当前条、分 P 与位置。 */
    private fun suspendLiveFrame() {
        sleepTimer.cancel()
        val frame = liveFrame ?: return
        liveFrame = null
        enrichJob?.cancel()
        cancelQueueJobs()
        queue.cancelExtend()
        queue.finishLoadAll()
        if (frame.enriching) {
            frame.enriching = false
            frame.incomplete = true
        }
        if (liveRoom != null) return
        val current = queue.current ?: return
        frame.snapshot = FrameSnapshot(
            items = queue.items,
            index = queue.index,
            cid = if (loadedMediaId == current.bvid) loadedCid else 0,
            positionMillis = player?.positionMillis ?: 0L,
            order = queue.order,
            detached = frame.detached,
            pagination = queue.paginationSnapshot(),
        )
    }

    /** 换回一帧离开时的样子。停在离开时的位置,不起播。 */
    private fun restoreFrame(frame: Frame, snapshot: FrameSnapshot) {
        frame.snapshot = null
        frame.detached = snapshot.detached
        replaceQueue(
            snapshot.items,
            snapshot.index,
            snapshot.cid,
            startMillis = snapshot.positionMillis.takeIf { it > 0 },
            playWhenReady = false,
        )
        queue.order = snapshot.order
        if (snapshot.detached) {
            queue.detachToCustomQueue()
        } else {
            queue.restorePagination(snapshot.pagination)
        }
        // 帧在队列换完之后才认领,理由同 Android 的 restoreFrame。
        liveFrame = frame
        publishState()
        if (frame.incomplete) enrichFrame(frame, snapshot.items[snapshot.index].bvid)
    }

    /** 新的一帧:先装一份只有这条的临时队列并立刻起播,来源由 [enrichFrame] 在后台补上。 */
    private fun openFrame(frame: Frame, bvid: String, requestedCid: Long, fallbackStartMillis: Long?) {
        if (frame.anchorBvid.isEmpty()) frame.anchorBvid = bvid
        frameOrderTouched = false
        queue.order = defaultOrder
        val temporary = QueueItem(bvid = bvid, title = "", upName = "", coverUrl = "", durationSeconds = 0)
        val kept = replaceQueue(
            items = listOf(temporary),
            index = 0,
            requestedCid = requestedCid,
            startMillis = null,
            playWhenReady = true,
            fallbackStartMillis = fallbackStartMillis,
        )
        liveFrame = frame
        if (kept) {
            if (requestedCid != 0L && requestedCid != loadedCid) {
                playPart(requestedCid, fallbackStartMillis ?: 0L)
            } else if (fallbackStartMillis != null && (player?.observedPositionMillis ?: 0L) < 1_000L) {
                handle?.seekTo(fallbackStartMillis)
            }
        }
        enrichFrame(frame, bvid)
    }

    /**
     * 换一份队列,从第 [index] 条起。**mpv 正在放的就是那一条时留着它**,不重新取流,只换两边;
     * 留下的那一条保留它已经补好的标题与封面。
     *
     * @return 是否留下了正在放的那一条。
     */
    private fun replaceQueue(
        items: List<QueueItem>,
        index: Int,
        requestedCid: Long,
        startMillis: Long?,
        playWhenReady: Boolean,
        fallbackStartMillis: Long? = null,
    ): Boolean {
        val current = queue.current
        if (liveRoom != null || current == null || current.bvid != items[index].bvid) {
            setQueue(items, index)
            loadCurrent(
                playWhenReady = playWhenReady,
                requestedCid = requestedCid,
                startMillis = startMillis,
                fallbackStartMillis = fallbackStartMillis,
            )
            return false
        }
        queue.set(items.toMutableList().also { it[index] = current }, index)
        setPlayWhenReady(playWhenReady)
        return true
    }

    /**
     * 按帧的入口上下文建队列,补到正在播的这一条前后。结果过两道校验才用,理由同 Android 的
     * enrichFrame:generation 与活帧挡"期间又打开了别的视频",当前 bvid 挡"期间队列被上/下一条挪过"。
     */
    private fun enrichFrame(frame: Frame, bvid: String, allowReplace: Boolean = frame.pendingReset) {
        enrichJob?.cancel()
        frame.incomplete = false
        frame.enriching = true
        val generation = ++openGeneration
        enrichJob = scope.launch {
            val opened = if (allowReplace && frame.context !is QueueContext.Offline) {
                val repository = container().queueSourceRepository
                if (frame.context is QueueContext.Affiliation && frame.anchorBvid.isNotEmpty()) {
                    repository.open(frame.context, frame.anchorBvid)
                        ?: repository.open(frame.context, bvid)
                        ?: openQueue(frame.context, bvid)
                } else {
                    repository.open(frame.context, bvid)
                        ?: frame.anchorBvid.takeIf { it.isNotEmpty() && it != bvid }
                            ?.let { repository.open(frame.context, it) }
                        ?: openQueue(frame.context, bvid)
                }
            } else {
                openQueue(frame.context, bvid)
            }
            if (generation != openGeneration || liveFrame !== frame || queue.current?.bvid != bvid) return@launch
            frame.enriching = false
            val unique = opened?.items?.distinctBy { it.bvid }.orEmpty()
            if (opened != null && fillQueueAround(bvid, unique)) {
                frame.pendingReset = false
                frame.label = opened.label
                frame.source = opened.source
                frame.feed = opened.feed
                queue.bindFeedMeta(
                    offsetOfFirst = opened.feed.offsetOfFirst,
                    total = opened.feed.total,
                    hasBefore = opened.feed.hasBefore,
                    hasAfter = opened.feed.hasAfter,
                )
                publishState()
                return@launch
            }
            if (allowReplace && opened != null && unique.isNotEmpty()) {
                replaceQueue(
                    unique,
                    0,
                    requestedCid = 0L,
                    startMillis = null,
                    playWhenReady = playWhenReady,
                )
                frame.pendingReset = false
                frame.label = opened.label
                frame.source = opened.source
                frame.feed = opened.feed
                queue.bindFeedMeta(
                    offsetOfFirst = opened.feed.offsetOfFirst,
                    total = opened.feed.total,
                    hasBefore = opened.feed.hasBefore,
                    hasAfter = opened.feed.hasAfter,
                )
                publishState()
                return@launch
            }
            BiliLog.w("队列补全失败或来源里没有当前视频,留在单条队列 bvid=$bvid")
            frame.incomplete = true
            publishState()
        }
        publishState()
    }

    private suspend fun openQueue(context: QueueContext, bvid: String): OpenedQueue? {
        val repository = container().queueSourceRepository
        if (context is QueueContext.Offline) return repository.offline(bvid, context)
        return repository.open(context, bvid)
            ?: repository.offline(bvid)?.also {
                BiliLog.w("队列:入口来源打不开,本地有副本,退到缓存库 bvid=$bvid")
            }
    }

    /** 把来源里当前这条的前后两段插进队列,正在播的那一条原样留着。 */
    private fun fillQueueAround(bvid: String, items: List<QueueItem>): Boolean {
        val unique = items.distinctBy { it.bvid }
        val here = unique.indexOfFirst { it.bvid == bvid }
        if (here < 0) return false
        // 先插后面那段再插前面那段:先插前面会把当前下标推走,后面那段就落错位置。
        queue.insert(queue.index + 1, unique.drop(here + 1))
        queue.insert(queue.index, unique.take(here))
        return true
    }

    private fun extendNearEdges() {
        val frame = liveFrame ?: return
        if (frame.feed == null) return
        val isCustom = frame.context is QueueContext.Custom
        if (queue.shouldAutoExtendBefore(detached = frame.detached, isCustomContext = isCustom)) {
            extendQueue(before = true)
        }
        if (queue.shouldAutoExtendAfter(detached = frame.detached, isCustomContext = isCustom)) {
            extendQueue(before = false)
        }
    }

    /** 往队列的一头续一段。同一头同时只有一个请求在飞,整段重复时接着往下续。 */
    private fun extendQueue(before: Boolean) {
        val frame = liveFrame ?: return
        val feed = frame.feed ?: return
        if (frame.detached) return
        if (!queue.beginExtend(before)) return
        val token = if (before) ++extendBeforeToken else ++extendAfterToken
        val prevLoadAll = loadAllJob
        fun isOwner(): Boolean = liveFrame === frame &&
            frame.feed === feed &&
            !frame.detached &&
            (if (before) extendBeforeToken else extendAfterToken) == token
        publishState()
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
                    queue.failExtend(before)
                    publishState()
                    return@launch
                }
                val added = queue.completeExtend(
                    before = before,
                    freshItems = loaded,
                    feedHasBefore = feed.hasBefore,
                    feedHasAfter = feed.hasAfter,
                    feedTotal = feed.total,
                )
                publishState()
                val moreInDirection = if (before) queue.hasBefore else queue.hasAfter
                if (added == 0 && loaded.isNotEmpty() && moreInDirection) extendQueue(before)
            } catch (t: CancellationException) {
                // Desktop 端所有帧共用一份 queue.pagination，仅在仍是当前帧与当前任务时才清理标志。
                if (isOwner()) queue.cancelExtend(before)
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
        if (!queue.beginLoadAll()) return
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
        publishState()
        loadAllJob = scope.launch {
            try {
                prevLoadAll?.cancelAndJoin()
                prevBefore?.cancelAndJoin()
                prevAfter?.cancelAndJoin()
                if (!isOwner()) return@launch
                loadAllQueuePages(
                    feed = feed,
                    pagination = queue.pagination,
                    order = queue.order,
                    isStillValid = isOwner,
                    applyItems = { before, loaded ->
                        queue.insert(if (before) 0 else queue.size, loaded)
                    },
                    playlistSize = { queue.size },
                    onProgress = { publishState() },
                )
            } finally {
                if (loadAllToken == token) loadAllJob = null
                if (isOwner() && queue.loadingAll) {
                    queue.finishLoadAll()
                    publishState()
                }
            }
        }
    }

    private fun cancelLoadAllQueue() {
        if (liveFrame == null) return
        if (!queue.loadingAll && loadAllJob?.isActive != true) return
        loadAllToken++
        // 保留 loadAllJob 引用至其真正退出，确保后续 extendQueue / loadAllQueue 先 cancelAndJoin() 再访问 QueueFeed。
        loadAllJob?.cancel()
        queue.finishLoadAll()
        publishState()
    }

    /** 队列经用户手工编辑后与原分页/合集来源脱钩，不再续取、不再由补全覆盖。 */
    private fun detachToCustomQueue(frame: Frame) {
        if (liveFrame === frame) {
            enrichJob?.cancel()
            cancelQueueJobs()
            openGeneration++
            queue.detachToCustomQueue()
        }
        frame.enriching = false
        frame.incomplete = false
        frame.detached = true
        frame.pendingReset = false
        frame.feed = null
        frame.source = null
        frame.label = getStringBlocking(Res.string.queue_source_custom)
    }

    private fun enqueueItem(frameId: String, item: QueueItem, playNext: Boolean) {
        val live = liveFrame
        if (live?.id == frameId) {
            if (liveRoom != null) return
            if (queue.enqueue(item, playNext)) {
                detachToCustomQueue(live)
                publishState()
            }
            return
        }
        val frame = frames[frameId] ?: return
        val snap = frame.snapshot ?: return
        val temp = DesktopQueue().apply {
            set(snap.items, snap.index)
            order = snap.order
        }
        if (temp.enqueue(item, playNext)) {
            temp.detachToCustomQueue()
            detachToCustomQueue(frame)
            frame.snapshot = FrameSnapshot(
                items = temp.items,
                index = temp.index,
                cid = snap.cid,
                positionMillis = snap.positionMillis,
                order = snap.order,
                detached = frame.detached,
                pagination = temp.paginationSnapshot(),
            )
        }
    }

    private fun moveQueueItem(bvid: String, toIndex: Int) {
        val live = liveFrame ?: return
        if (liveRoom != null) return
        val from = queue.indexOf(bvid)
        if (from < 0) return
        if (queue.move(from, toIndex)) {
            detachToCustomQueue(live)
            publishState()
        }
    }

    private fun removeQueueItem(bvid: String) {
        val live = liveFrame ?: return
        if (liveRoom != null || queue.size <= 1) return
        val idx = queue.indexOf(bvid)
        if (idx < 0) return
        val removingCurrent = idx == queue.index
        val successor = if (removingCurrent) {
            queue.nextIndex() ?: ((idx + 1).takeIf { it < queue.size } ?: (idx - 1))
        } else {
            -1
        }
        if (removingCurrent) {
            moveTo(successor, playWhenReady)
        }
        if (queue.removeAt(idx)) {
            detachToCustomQueue(live)
            publishState()
        }
    }

    private fun clearQueueExceptCurrent() {
        val live = liveFrame ?: return
        if (liveRoom != null || queue.size <= 1) return
        if (queue.clearExceptCurrent()) {
            detachToCustomQueue(live)
            publishState()
        }
    }

    private fun resetLiveQueue() {
        val frame = liveFrame ?: return
        if (liveRoom != null) return
        val current = queue.current ?: return
        enrichJob?.cancel()
        cancelQueueJobs()
        frame.detached = false
        frame.pendingReset = true
        frame.feed = null
        frame.source = null
        frame.label = ""
        queue.set(listOf(current), 0)
        enrichFrame(frame, current.bvid, allowReplace = true)
    }

    /**
     * 换一份队列。上一条留下的装载状态一并作废,手动选的画质与音质到此为止。旧的一条从 mpv
     * 里卸掉,理由同 [moveTo]。
     */
    private fun setQueue(items: List<QueueItem>, startIndex: Int) {
        closeProgressSession()
        player?.mediamp?.stopPlayback()
        liveRoom = null
        queue.set(items, startIndex)
        clearLoaded()
        sessionQuality = 0
        sessionAudio = 0
    }

    // ---- 直播 ----

    /** 打开一个直播间。幂等:只有装载参数变了才重新取流,其余几趟只更新展示信息。 */
    private fun playLive(command: PlaybackCommand.OpenLive) {
        val display = QueueItem(
            bvid = liveMediaId(command.roomId),
            title = command.title,
            upName = command.upName,
            coverUrl = command.coverUrl,
            durationSeconds = 0,
        )
        val current = liveRoom
        if (current != null && current.roomId == command.roomId) {
            liveRoom = command
            fillItemDisplay(display.bvid, display.title, display.upName, display.coverUrl)
            if (current.qn != command.qn || current.onlyAudio != command.onlyAudio) {
                loadCurrent(playWhenReady = true)
                return
            }
            publishState()
            return
        }
        // 直播不是帧。盖在视频页上面时先把那一帧存下来,返回时它换回自己的队列。
        suspendLiveFrame()
        setQueue(listOf(display), 0)
        queue.order = QueueOrder.Forward
        liveRoom = command
        loadCurrent(playWhenReady = true)
    }

    // ---- 装载 ----

    /**
     * 队列换到了第 [index] 条。旧的一条到此为止:定格补发它的最终位置,从 mpv 里卸掉。
     *
     * mpv 此刻装的还是旧的那一条,所以它的位置就是旧条目的最终位置,不必像 Android 那样
     * 从切条事件里取。卸掉而不是留着放到新的一条打开:页面已经跟着队列换到新的一条上了,
     * 旧的声音再响一两秒,听起来就是按了下一条没反应。
     *
     * @param completed 自动连播走到下一条,即上一条播完了,定格上报发完播。
     */
    private fun moveTo(index: Int, playWhenReady: Boolean, startMillis: Long? = null, completed: Boolean = false) {
        if (!queue.moveTo(index)) return
        val atMillis = player?.positionMillis
        persistCachedProgress(atMillis ?: 0L)
        closeProgressSession(atMillis = atMillis, completed = completed)
        player?.mediamp?.stopPlayback()
        currentQuality = 0
        loadCurrent(playWhenReady, startMillis = startMillis)
        extendNearEdges()
    }

    /**
     * 装载队列当前这一条:换条、换 P、重试、切清晰度、直播换档都走这里。
     *
     * 旧的会话先定格关掉;同一条重来时旧的流留在 mpv 里接着放,到新的流打开的那一刻才换下,
     * 切清晰度因此没有静音的空档。
     */
    private fun loadCurrent(
        playWhenReady: Boolean,
        requestedCid: Long = 0L,
        startMillis: Long? = null,
        fallbackStartMillis: Long? = null,
    ) {
        val player = player ?: return
        val item = queue.current ?: return
        loadJob?.cancel()
        closeProgressSession()
        endHandled = false
        lastError = null
        loading = true
        pendingPlayWhenReady = playWhenReady
        setCloudResume(null)
        publishState()
        val live = liveRoom
        loadJob = scope.launch {
            val resolved = if (live != null) {
                resolveLive(live)
            } else {
                resolveVideo(item.bvid, requestedCid, startMillis, fallbackStartMillis)
            }
            if (resolved == null) {
                pendingPlayWhenReady = null
                return@launch
            }
            // **先报 loadKey,再打开。** 页面按 loadKey 决定挂不挂画面,而 mpv 的 D3D11 输出要等
            // 画面挂上才建得起来,打开会一直等到出第一帧。反过来排就是互相等:页面在等打开
            // 完成才挂画面,打开在等画面。Android 没有这层依赖,那边 loadKey 在装载完成后才置上。
            if (item.bvid != loadedMediaId) loadedParts = emptyList()
            loadedMediaId = item.bvid
            loadedCid = resolved.cid
            loadedLocalCopy = resolved.localCopy
            playInfo = resolved.playInfo
            currentTrackVolume = resolved.playInfo?.volume
            currentQuality = resolved.quality
            WasapiAudioEnhanceHook.requestEngineReset()
            applyAudioToPlayer()
            publishState()
            val play = pendingPlayWhenReady ?: playWhenReady
            PlayerLog.d("desktop open id=${item.bvid} cid=${resolved.cid} q=${resolved.quality} local=${resolved.localCopy} start=${resolved.startMillis}")
            try {
                player.open(resolved.source, play, resolved.startMillis)
            } catch (failure: PlaybackException) {
                pendingPlayWhenReady = null
                // 不接住的话协程带着异常退出,界面停在转圈上,日志里只有线程的未捕获异常。
                // 连播走到一条打不开的视频时最容易撞上。
                // 不带错误码:mediamp 的错误是枚举,序号对谁都没有意义(Android 那边报的是
                // ExoPlayer 的错误码,查得到)。是哪一种留在下面这行日志里。
                val shown = if (failure.code == PlaybackErrorCode.IO) {
                    getString(Res.string.playback_error_network)
                } else {
                    getString(Res.string.playback_error_open)
                }
                fail("打开失败 id=${item.bvid} ${failure.code} ${failure.message}", shown)
                return@launch
            }
            val desiredPlay = pendingPlayWhenReady
            pendingPlayWhenReady = null
            if (desiredPlay != null && desiredPlay != play) {
                if (desiredPlay) player.mediamp.play() else player.mediamp.pause()
            }
            loading = false
            startProgressSession(item.bvid, resolved.cid)
            publishState()
            if (live == null) {
                loadPartsOf(item.bvid, localOnly = resolved.localCopy)
                if (resolved.localCopy) {
                    scope.launch {
                        container().offlineStore.completedFor(item.bvid, resolved.cid)?.let {
                            reconcileCachedProgress(it)
                        }
                    }
                }
            }
            startTicking()
        }
    }

    private class Resolved(
        val source: StreamSource,
        val cid: Long,
        val startMillis: Long,
        val playInfo: PlayInfo?,
        val quality: Int,
        val localCopy: Boolean = false,
    )

    /** 视频那一支:放哪一 P 交给 [LoadResolver],离线缓存或断网直接放本地文件,有网按 Android 同一套次序。 */
    private suspend fun resolveVideo(
        bvid: String,
        requestedCid: Long,
        startMillis: Long?,
        fallbackStartMillis: Long?,
    ): Resolved? {
        val app = container()
        val preferLocal = liveFrame?.context is QueueContext.Offline
        val cid = when (val plan = loadResolver.resolve(bvid, requestedCid, preferLocal)) {
            is LoadPlan.LocalCopy -> return localCopyResolved(plan, startMillis, fallbackStartMillis)
            is LoadPlan.Online -> plan.cid
            LoadPlan.Unresolved -> {
                fail("解析不出要放哪一 P bvid=$bvid", getString(Res.string.playback_error_detail))
                return null
            }
        }
        fillDisplayFromDetail(bvid)
        val prefs = app.settings.playerPrefs.first()
        val metered = app.platform.network.isMetered()
        val quality = currentQuality.takeIf { it != 0 }
            ?: sessionQuality.takeIf { it != 0 }
            ?: prefs.defaultQualityOn(metered)
        val audio = sessionAudio.takeIf { it != 0 } ?: prefs.defaultAudioOn(metered)
        val info = when (val result = app.videoRepository.getPlayUrl(bvid, cid, quality, prefs.codec.codecIds, audio, prefs.pbpOutroCompletion)) {
            is BiliResult.Ok -> result.value
            is BiliResult.ApiError -> {
                loadResolver.localFallback(bvid, cid)?.let { fallback ->
                    BiliLog.w("桌面在线取流接口失败(${result.code}),退到本地副本 bvid=$bvid cid=$cid")
                    return localCopyResolved(fallback, startMillis, fallbackStartMillis)
                }
                fail("取流失败 bvid=$bvid code=${result.code} ${result.message}", getString(Res.string.playback_error_stream, result.message))
                return null
            }
            is BiliResult.Failure -> {
                loadResolver.localFallback(bvid, cid)?.let { fallback ->
                    BiliLog.w("桌面在线取流网络失败,退到本地副本 bvid=$bvid cid=$cid")
                    return localCopyResolved(fallback, startMillis, fallbackStartMillis)
                }
                fail("取流失败 bvid=$bvid ${result.cause.message}", getString(Res.string.playback_error_network))
                return null
            }
        }
        val local = app.offlineStore.completed(bvid, cid)
            ?.takeIf { prefersLocalFiles(it.qualityId, info.streams.qualityId, sessionQuality != 0) }
        if (local != null) {
            val localDuration = info.durationMillis.takeIf { it > 0L } ?: local.durationSeconds * 1000L
            return Resolved(
                source = localStreamSource(local),
                cid = cid,
                startMillis = resolveEffectiveResumeMillis(
                    explicitOverrideMillis = startMillis,
                    cloudOrLocalStartMillis = localCopyResumeMillis(local, info, cid),
                    fallbackResumeMillis = fallbackStartMillis,
                    durationMillis = localDuration,
                    finishedThresholdMillis = info.finishedThresholdMillis,
                ),
                playInfo = info,
                quality = local.qualityId,
                localCopy = false,
            )
        }
        return Resolved(
            source = StreamSource(info.streams.videoUrl, info.streams.audioUrl),
            cid = cid,
            startMillis = resolveEffectiveResumeMillis(
                explicitOverrideMillis = startMillis,
                cloudOrLocalStartMillis = info.resumeAtMillisFor(cid),
                fallbackResumeMillis = fallbackStartMillis,
                durationMillis = info.durationMillis,
                finishedThresholdMillis = info.finishedThresholdMillis,
            ),
            playInfo = info,
            // 实际选中的那一档,不是请求的那一档,见 Android 的 resolveOnlineStream。
            quality = info.streams.qualityId,
            localCopy = false,
        )
    }

    private fun localCopyResolved(
        plan: LoadPlan.LocalCopy,
        startMillis: Long?,
        fallbackStartMillis: Long?,
    ): Resolved {
        val cached = plan.item
        fillItemDisplay(cached.bvid, cached.title, cached.upName, cached.coverUrl, cached.durationSeconds)
        return Resolved(
            source = localStreamSource(cached),
            cid = cached.cid,
            startMillis = resolveEffectiveResumeMillis(
                explicitOverrideMillis = startMillis,
                cloudOrLocalStartMillis = plan.startPositionMillis,
                fallbackResumeMillis = fallbackStartMillis,
                durationMillis = cached.durationSeconds * 1000L,
            ),
            playInfo = null,
            quality = cached.qualityId,
            localCopy = true,
        )
    }

    private fun localStreamSource(cached: OfflineItem): StreamSource {
        val store = container().offlineStore
        val videoPath = store.videoFile(cached.bvid, cached.cid).absolutePath
        val audioPath = store.audioFile(cached.bvid, cached.cid).takeIf { it.isFile }?.absolutePath
        return StreamSource(video = videoPath, audio = audioPath)
    }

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

    private suspend fun resolveLive(command: PlaybackCommand.OpenLive): Resolved? {
        val playback = container().liveRepository.loadPlayback(command.roomId, command.qn, command.onlyAudio)
        val url = (playback as? BiliResult.Ok)?.value?.stream?.url
        if (url == null) {
            val detail = when (playback) {
                is BiliResult.ApiError -> "${playback.code} ${playback.message}"
                is BiliResult.Failure -> playback.cause.message ?: playback.cause.javaClass.simpleName
                is BiliResult.Ok -> "没有可放的流"
            }
            fail("直播取流失败 roomId=${command.roomId} $detail", getString(Res.string.playback_error_live_stream))
            return null
        }
        // 直播没有分 P,于是也没有进度会话,见 [startProgressSession]。
        return Resolved(StreamSource(url, referer = BiliConstants.LIVE_REFERER), cid = 0, startMillis = 0, playInfo = null, quality = 0)
    }

    /**
     * [shown] 是画面上那句,原始的错误码与异常只进日志:异常的 message 是系统原文,英文、带主机名,
     * 断网时画面上就是一句 `Unable to resolve host`。文案与 Android 服务同一套。
     */
    private fun fail(logged: String, shown: String) {
        BiliLog.w("桌面播放:$logged")
        loading = false
        lastError = shown
        publishState()
    }

    /** 条目还没有标题时才去问详情(空间投稿来源的列表不带标题与 UP 名)。 */
    private suspend fun fillDisplayFromDetail(bvid: String) {
        val at = queue.indexOf(bvid)
        if (at >= 0 && queue[at].title.isNotEmpty()) return
        val detail = (container().videoRepository.getVideoDetail(bvid) as? BiliResult.Ok)?.value ?: return
        fillItemDisplay(bvid, detail.title, detail.up.name, detail.coverUrl, detail.durationSeconds)
    }

    /** 把标题、UP 名、封面补到队列项上。空值不覆盖,理由同 Android 的 fillItemDisplay。 */
    private fun fillItemDisplay(bvid: String, title: String, upName: String, coverUrl: String, durationSeconds: Long = 0) {
        val at = queue.indexOf(bvid)
        if (at < 0) return
        val existing = queue[at]
        val merged = existing.copy(
            title = title.ifEmpty { existing.title },
            upName = upName.ifEmpty { existing.upName },
            coverUrl = coverUrl.ifEmpty { existing.coverUrl },
            durationSeconds = existing.durationSeconds.takeIf { it > 0 } ?: durationSeconds,
        )
        if (merged == existing) return
        queue.update(at, merged)
        publishState()
    }

    /** 分 P 清单不随装载一起等。回来时装着的已经不是这一条就作废。 */
    private fun loadPartsOf(bvid: String, localOnly: Boolean = false) {
        scope.launch {
            val parts = if (localOnly) {
                cachedPartsOf(bvid)
            } else {
                when (val detail = container().videoRepository.getVideoDetail(bvid)) {
                    is BiliResult.Ok -> detail.value.pages.map { it.cid }
                    else -> {
                        BiliLog.w("取不到分 P 清单,切换只在视频之间 bvid=$bvid")
                        emptyList()
                    }
                }
            }
            if (loadedMediaId != bvid) return@launch
            loadedParts = parts
            publishState()
        }
    }

    private suspend fun cachedPartsOf(bvid: String): List<Long> {
        val cached = container().offlineStore.list().filter { it.bvid == bvid && it.status == OfflineStatus.Completed }
        if (cached.isEmpty()) return emptyList()
        if (cached.all { it.partIndex > 0 }) return cached.sortedBy { it.partIndex }.map { it.cid }
        val detail = (container().videoRepository.getVideoDetail(bvid) as? BiliResult.Ok)?.value
        if (detail != null) {
            val cachedCids = cached.mapTo(HashSet()) { it.cid }
            return detail.pages.map { it.cid }.filter { it in cachedCids }
        }
        return cached
            .sortedWith(compareBy<OfflineItem>({ if (it.partIndex > 0) it.partIndex else Int.MAX_VALUE }, { it.cid }))
            .map { it.cid }
    }

    /**
     * 与 [loadedCid] 相隔 [offset] 的那一 P,没有则为 null。先认队列当前条还是不是装着的那一条:
     * 换条之后、新一条落地之前,[loadedCid] 仍是上一条的。
     */
    private fun neighbourPart(offset: Int): Long? {
        if (queue.current?.bvid != loadedMediaId) return null
        val here = loadedParts.indexOf(loadedCid)
        if (here < 0) return null
        return loadedParts.getOrNull(here + offset)
    }

    /** 换分 P。分 P 是这条视频内部的结构,不动队列位置。 */
    private fun playPart(cid: Long, positionMillis: Long = 0) {
        loadCurrent(
            playWhenReady = true,
            requestedCid = cid,
            // 位置只有云端续播提示会带,见 Android 的 playPart。
            startMillis = positionMillis.takeIf { it > 0 },
        )
        // 从这一刻起哪一 P 是没有答案的,弹幕、字幕、分 P 高亮都跟着这个值走,当场发出去。
        // 排在 loadCurrent 后面:它先按旧的那一 P 把会话定格关掉。
        loadedCid = 0
        publishState()
    }

    private fun setQuality(quality: Int) {
        currentQuality = quality
        sessionQuality = quality
        persistPickIfEnabled { settings, metered -> settings.saveDefaultQuality(quality, metered) }
        reloadAtCurrentPosition()
    }

    private fun setAudioQuality(quality: Int) {
        sessionAudio = quality
        persistPickIfEnabled { settings, metered -> settings.saveDefaultAudio(quality, metered) }
        reloadAtCurrentPosition()
    }

    /** 设置里打开了"播放页的选择改写默认值"时,把这一下写进当前网络那一格。 */
    private fun persistPickIfEnabled(save: suspend (SettingsStore, metered: Boolean) -> Unit) {
        val app = container()
        val metered = app.platform.network.isMetered()
        app.persistScope.launch {
            if (app.settings.playerPrefs.first().playerPickUpdatesDefault) save(app.settings, metered)
        }
    }

    /** 原地重新取流:同一条、同一 P、同一个位置,换的是画质或音质。 */
    private fun reloadAtCurrentPosition() {
        if (liveRoom != null) return
        loadCurrent(playWhenReady = true, requestedCid = currentItemCid(), startMillis = player?.positionMillis)
    }

    /** 当前这一条原地重来,视频沿用它那一 P,直播沿用它的档位。 */
    private fun reloadThisItem() {
        loadCurrent(playWhenReady = true, requestedCid = currentItemCid())
    }

    /** 重来一遍该沿用哪一 P,答不上来时为 0(交回 [LoadResolver] 重新解析)。 */
    private fun currentItemCid(): Long =
        loadedCid.takeIf { loadedMediaId != null && loadedMediaId == queue.current?.bvid } ?: 0L

    private fun clearLoaded() {
        loadedMediaId = null
        loadedCid = 0
        loadedLocalCopy = false
        loadedParts = emptyList()
        playInfo = null
        currentTrackVolume = null
        currentQuality = 0
        WasapiAudioEnhanceHook.requestEngineReset()
        setCloudResume(null)
    }

    // ---- 播完、刻度、进度 ----

    /** mpv 报出播到末尾。只认这一个事件,不从状态里轮询 Ended:换条的途中状态会停在上一条的 Ended 上。 */
    private fun watchEnded(player: DesktopPlayer) {
        scope.launch {
            player.mediamp.events.collect { event ->
                if (event is PlaybackEvent.MediaEnded) onReachedEnd()
            }
        }
    }

    /** 实时跟随 mediamp 播放态变化，避免暂停/恢复要等 500ms 刻度才反映到 UI 与系统媒体控件。 */
    private fun watchPlaybackState(player: DesktopPlayer) {
        scope.launch {
            var lastPlaying: Boolean? = null
            player.mediamp.state.collect { state ->
                val playing = state.isPlaying
                if (playing) endHandled = false
                if (lastPlaying != playing) {
                    lastPlaying = playing
                    _state.update { it.copy(isPlaying = playing, stoppedAtEnd = endHandled) }
                    emitPositionTick()
                }
            }
        }
    }

    /**
     * 播到了这一条的末尾。次序与 Android 相同:没有"播完这条"的定时时,单条循环回本 P 开头再放,
     * 连播则先走下一 P、再走队列里的下一条;其余停下。
     *
     * Android 把连播换条交给播放器自己做,后几种由 `pauseAtEndOfMediaItems` 拦下来再到这里;
     * 桌面没有播放器可交,几种都在这里分。
     */
    private fun onReachedEnd() {
        if (endHandled) return
        endHandled = true
        persistCachedProgress(player?.mediamp?.mediaProperties?.value?.durationMillis ?: player?.observedPositionMillis ?: 0L)
        val forceStop = nightStopAtEnd
        nightStopAtEnd = false
        val endOfItem = sleepTimer.state.value.mode == SleepTimerMode.EndOfItem || forceStop
        if (!endOfItem) {
            if (endMode == PlayEndMode.RepeatOne && liveRoom == null) {
                progressSession?.onCompleted()
                player?.mediamp?.seekTo(0)
                onSeeked(0)
                play()
                return
            }
            val nextPart = neighbourPart(1)
            val nextItem = queue.nextIndex()
            if (endMode == PlayEndMode.Continue && nextPart == null && nextItem != null) {
                moveTo(nextItem, playWhenReady = true, completed = true)
                return
            }
            // 完播上报,但不关会话:这一条还装着,拖回去还能接着看。
            progressSession?.onCompleted()
            if (nextPart != null && endMode == PlayEndMode.Continue) {
                playPart(nextPart)
                return
            }
        } else {
            progressSession?.onCompleted()
        }
        if (forceStop) pause()
        sleepTimer.onItemFinished()
        publishState()
    }

    /**
     * 半秒一格:刻度、播放状态、心跳都在这里推进。mediamp 的状态流更新间隔不固定,
     * 这里按固定节拍读一次,和 Android 服务的刻度同频。
     */
    private fun startTicking() {
        tickJob?.cancel()
        val player = player ?: return
        tickJob = scope.launch {
            var wasPlaying = false
            while (true) {
                val playing = player.mediamp.state.value.isPlaying
                val position = player.observedPositionMillis
                val duration = player.mediamp.mediaProperties.value?.durationMillis ?: 0L
                emitPositionTick(position)
                progressSession?.let { session ->
                    if (playing && !wasPlaying) session.onResumed(position, duration)
                    else if (playing) session.onPosition(position, duration)
                    else if (wasPlaying) session.flush()
                }
                // 停在末尾之后又放起来了,就不再是"播完了"。
                if (playing) endHandled = false
                _state.update { it.copy(isPlaying = playing, stoppedAtEnd = endHandled) }
                wasPlaying = playing
                if (playing) {
                    withContext(Dispatchers.IO) { player.refreshBufferedPosition() }
                    delay(TICK_MILLIS)
                } else {
                    // 暂停或空闲时不再以 500ms 频率拿 mpv 核心锁读缓冲位置，改为监听恢复或慢速兜底。
                    withTimeoutOrNull(PAUSED_TICK_MILLIS) {
                        player.mediamp.state.first { it.isPlaying }
                    }
                }
            }
        }
    }

    /**
     * 立刻发一条带当前锚点的刻度,与 Android 服务的 `emitPositionTick` 对齐:倍速、暂停/恢复、
     * seek 在唤醒弹幕时钟之前先把最新状态写进 [positionTicks],否则时钟读到的是上一格半秒刻度。
     */
    internal fun emitPositionTick(positionMillis: Long? = null) {
        val player = player ?: return
        if (loadedMediaId == null) return
        _positionTicks.value = PositionTick(
            positionMillis = (positionMillis ?: player.observedPositionMillis).coerceAtLeast(0L),
            durationMillis = player.mediamp.mediaProperties.value?.durationMillis ?: 0L,
            isPlaying = player.mediamp.state.value.isPlaying,
            speed = player.speed,
            anchorMillis = elapsedRealtimeMillis(),
        )
    }

    /** 跳转要立刻报一次,不等下一格心跳,见 [ProgressSession.onSeeked]。 */
    internal fun onSeeked(positionMillis: Long) {
        val duration = player?.mediamp?.mediaProperties?.value?.durationMillis ?: 0L
        progressSession?.onSeeked(positionMillis, duration)
        endHandled = false
        emitPositionTick(positionMillis)
        _state.update { it.copy(stoppedAtEnd = false) }
    }

    private fun startProgressSession(bvid: String, cid: Long) {
        closeProgressSession()
        // 没有 cid 的只有直播,它的 mediaId 也换不出 aid:"直播不上报"由没有会话表达。
        if (cid == 0L) return
        val aid = BvidCodec.toAid(bvid)
        if (aid <= 0) return
        val app = container()
        val reporter = app.heartbeatReporter
        if (app.historyRepository.lastKnownPaused == null && !historyPauseProbeStarted) {
            historyPauseProbeStarted = true
            scope.launch { app.historyRepository.isPaused() }
        }
        fun resolveTargets(): List<CollectionPlaybackTarget> {
            val frame = liveFrame
            val detached = frame?.detached == true
            val currentItem = queue.current?.takeIf { it.bvid == bvid }
            val pos = if (frame != null && !detached) queue.sourcePosition else null
            val total = if (frame != null && !detached) queue.sourceTotal else null
            return resolveCollectionTargets(
                bvid = bvid,
                cachedDetail = app.videoRepository.cachedVideoDetail(bvid),
                frameContext = frame?.context,
                frameSource = frame?.source,
                sourcePosition = pos,
                sourceTotal = total,
                detached = detached,
                fallbackTitle = currentItem?.title.orEmpty(),
            )
        }
        var cachedTargets = resolveTargets()
        val fallbackDurationMillis = playInfo?.durationMillis?.takeIf { it > 0L }
            ?: queue.current?.takeIf { it.bvid == bvid }?.durationSeconds?.takeIf { it > 0L }?.times(1000L)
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
                app.persistScope.launch {
                    targets.forEach { target ->
                        app.collectionProgressStore.recordProgress(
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
            reporter.report(aid, cid, bvid, playedTimeSeconds, finished) { scope.launch { onConfirmed() } }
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
        scope.launch {
            if (!app.settings.playerPrefs.first().pbpOutroCompletion) return@launch
            val threshold = app.videoRepository.resolveFinishedThresholdMillis(bvid, cid, durationMillis)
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

    private fun closeProgressSession(atMillis: Long? = player?.positionMillis, completed: Boolean = false) {
        progressSession?.close(atMillis, completed)
        progressSession = null
    }

    /** 页面重开时问一次云端在这期间有没有被别处写过,规则同 Android 的 reconcileCloudProgress。 */
    private fun reconcileCloudProgress(bvid: String) {
        if (bvid != loadedMediaId) return
        if (loadedLocalCopy) {
            val cid = loadedCid
            scope.launch {
                container().offlineStore.completedFor(bvid, cid)?.let { reconcileCachedProgress(it) }
            }
            return
        }
        val session = progressSession ?: return
        val cid = loadedCid
        scope.launch {
            val server = container().subtitleRepository.lastPlayed(bvid, cid)
            if (bvid != loadedMediaId || cid != loadedCid || progressSession !== session) return@launch
            val elsewhere = cloudProgressWrittenElsewhere(server, session.reported)
            if (elsewhere == null && cloudResumeMillis == null) return@launch
            setCloudResume(elsewhere, cid = server?.cid ?: 0)
            publishState()
        }
    }

    private suspend fun reconcileCachedProgress(cached: OfflineItem) {
        val lastPlayed = container().subtitleRepository.lastPlayed(cached.bvid, cached.cid) ?: return
        if (loadedMediaId != cached.bvid || loadedCid != cached.cid) return
        val serverMillis = if (lastPlayed.cid == cached.cid) lastPlayed.positionMillis else 0L
        container().offlineStore.recordServerBase(cached.bvid, cached.cid, serverMillis)

        val merged = mergeCachedProgress(
            localMillis = cached.watchedPositionMillis,
            base = cached.serverProgressBaseMillis,
            serverMillis = serverMillis,
        )
        if (merged == cached.watchedPositionMillis) {
            if (cloudResumeMillis != null) {
                setCloudResume(null)
                publishState()
            }
            return
        }
        setCloudResume(
            resumePositionMillis(merged, cached.durationSeconds * 1000).takeIf { it > 0 },
            cid = cached.cid,
        )
        publishState()
    }

    private fun persistCachedProgress(positionMillis: Long = player?.observedPositionMillis ?: 0L) {
        if (!loadedLocalCopy) return
        val bvid = loadedMediaId ?: return
        val cid = loadedCid
        if (cid == 0L || positionMillis <= 0L) return
        container().persistScope.launch {
            container().offlineStore.recordProgress(bvid, cid, positionMillis)
        }
    }

    private fun setCloudResume(positionMillis: Long?, cid: Long = 0) {
        cloudResumeMillis = positionMillis
        cloudResumeCid = if (positionMillis == null) 0 else cid
    }

    private fun publishState() {
        val frame = liveFrame
        _state.value = AudioPlaybackUiState(
            nowPlaying = queue.current?.let { NowPlaying(it.title, it.upName, it.coverUrl) },
            loadKey = loadedMediaId,
            currentCid = loadedCid,
            isPlaying = player?.mediamp?.state?.value?.isPlaying == true,
            loading = loading,
            error = lastError,
            playInfo = playInfo,
            currentQuality = currentQuality,
            cloudResumeMillis = cloudResumeMillis,
            cloudResumeCid = cloudResumeCid,
            stoppedAtEnd = endHandled,
            queue = queue.toQueueState(
                endMode = endMode,
                canPrevious = canPrevious,
                canNext = canNext,
                frameId = frame?.id,
                sourceLabel = frame?.label.orEmpty(),
                source = frame?.source,
                enriching = frame?.enriching == true,
                incomplete = frame?.incomplete == true,
                detached = frame?.detached == true,
            ),
        )
    }

    private companion object {
        const val TICK_MILLIS = 500L
        const val PAUSED_TICK_MILLIS = 2_000L

        /** 上一条先回本 P 开头的界线,Media3 `C.DEFAULT_MAX_SEEK_TO_PREVIOUS_POSITION_MS` 同值。 */
        const val MAX_SEEK_TO_PREVIOUS_MILLIS = 3_000L

        const val DEFAULT_UNMUTE_VOLUME = 0.5f
        const val AUDIO_SAVE_DEBOUNCE_MILLIS = 120L
    }
}
