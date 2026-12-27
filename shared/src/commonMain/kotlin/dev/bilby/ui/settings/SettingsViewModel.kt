package dev.bilby.ui.settings

import dev.bilby.api.BiliResult
import dev.bilby.api.map
import dev.bilby.api.toHttpsUrl
import dev.bilby.appendDistinctBy
import dev.bilby.data.CollectedSeason
import dev.bilby.data.CollectionProgressStore
import dev.bilby.data.FavFolderDetail
import dev.bilby.data.FavRepository
import dev.bilby.data.FollowOrder
import dev.bilby.data.FollowRepository
import dev.bilby.data.HistoryRepository
import dev.bilby.data.AppearancePrefs
import dev.bilby.data.MotionStyle
import dev.bilby.data.NightModePrefs
import dev.bilby.data.ScheduleRule
import dev.bilby.data.StartTab
import dev.bilby.data.ThemeMode
import dev.bilby.data.UpBrief
import dev.bilby.data.computeManualRuleEndEpochMillis
import dev.bilby.data.computeNextNightEndEpochMillis
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.bilby.data.CodecPreference
import dev.bilby.data.ContentFilterPrefs
import dev.bilby.agent.LlmClient
import dev.bilby.agent.LlmModelInfo
import dev.bilby.data.ExcludedUp
import dev.bilby.data.LlmConfig
import dev.bilby.data.NavigationPrefs
import dev.bilby.data.PlayEndMode
import dev.bilby.data.PlayerLayoutPrefs
import dev.bilby.data.SettingsStore
import dev.bilby.data.SponsorBlockPrefs
import dev.bilby.player.hardwareDecodableCodecIds
import dev.bilby.player.VideoCodecId
import dev.bilby.ui.errorTextRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource

@Immutable
data class SettingsUiState(
    val llm: LlmConfig? = null,
    val llmTest: LlmTest = LlmTest.Idle,
    val llmModels: LlmModelsState = LlmModelsState.Idle,
    val llmModelFetcher: LlmModelFetcher = LlmModelFetcher(),
    /**
     * DataStore 那一批值到齐了没有。**没到齐之前不画任何一行。**
     *
     * 每个字段都有一个编译期默认值,而它和用户真正存的值多半不同 —— 先按默认值画一遍再改
     * 过来,开关会当着人的面自己滑一下(自动连播那一项最明显:默认开、实际关,进页面就左滑)。
     * 一个还不知道状态的开关不该先摆出一个姿势。
     *
     * 全部 prefs 都是同一个 `store.data` 的 map,所以任何一条发出第一次即代表全部可用。
     */
    val loaded: Boolean = false,
    val codec: CodecPreference = CodecPreference.Auto,
    /** 不计费网络(界面上叫 WiFi)下的默认画质。 */
    val defaultQualityWifi: Int = SettingsStore.DEFAULT_QUALITY,
    val defaultQualityMetered: Int = SettingsStore.DEFAULT_QUALITY_METERED,
    val defaultAudioWifi: Int = SettingsStore.DEFAULT_AUDIO_QUALITY,
    val defaultAudioMetered: Int = SettingsStore.DEFAULT_AUDIO_QUALITY_METERED,
    val defaultLiveQualityWifi: Int = SettingsStore.DEFAULT_LIVE_QUALITY,
    val defaultLiveQualityMetered: Int = SettingsStore.DEFAULT_LIVE_QUALITY_METERED,
    /** 见 [dev.bilby.data.PlayerPrefs.playerPickUpdatesDefault]。 */
    val playerPickUpdatesDefault: Boolean = false,
    val sponsorBlock: SponsorBlockPrefs = SponsorBlockPrefs(),
    /** 本机真有硬解器的编码,决定编解码那一节列出哪几项。 */
    val hardwareCodecIds: Set<Int> = emptySet(),
    val doubleTapSeek: Boolean = true,
    val longPressSpeed: Boolean = true,
    val longPressSpeedDial: Boolean = true,
    val defaultHoldSpeed: Float = SettingsStore.DEFAULT_HOLD_SPEED,
    val swipeSeek: Boolean = true,
    val swipeBrightnessVolume: Boolean = true,
    val playerLayout: PlayerLayoutPrefs = PlayerLayoutPrefs.Default,
    val navigationPrefs: NavigationPrefs = NavigationPrefs.Default,
    /** 一条内容播完后的行为。见 [dev.bilby.data.PlaybackPrefs.endMode]。 */
    val endMode: PlayEndMode = PlayEndMode.Continue,
    /** 见 [dev.bilby.data.PlayerPrefs.pbpOutroCompletion]。 */
    val pbpOutroCompletion: Boolean = true,
    /** 排除的 UP 主,名字已经带上。为空时那一行不显示 —— 没排除过的人不需要看见这个概念。 */
    val excludedFeedUps: List<ExcludedUp> = emptyList(),
    /** 搜索屏蔽的 UP 主与关键词过滤规则，与 [excludedFeedUps] 正交。 */
    val contentFilter: ContentFilterPrefs = ContentFilterPrefs(),
    /** 直播间要不要去 danmakus.com 补本场早前的醒目留言。见 SettingsStore.danmakusArchiveEnabled。 */
    val danmakusArchive: Boolean = true,
    val offlineConcurrency: Int = SettingsStore.DEFAULT_OFFLINE_CONCURRENCY,
    val appearance: AppearancePrefs = AppearancePrefs(),
    val nightMode: NightModePrefs = NightModePrefs(),
    /** 服务端的「暂停记录观看历史」。不是本机偏好,所以有读不到这一档,见 [HistoryPause]。 */
    val historyPause: HistoryPause = HistoryPause.Loading,
    /** 本机已记录观看进度的合集与系列数量。 */
    val collectionProgressCount: Int = 0,
)

/** 夜间模式“添加 UP 主”选择面板的关注列表分页状态。 */
@Immutable
data class NightFollowPickerState(
    val items: List<UpBrief> = emptyList(),
    val query: String = "",
    val loading: Boolean = false,
    val appending: Boolean = false,
    val hasMore: Boolean = true,
    val error: StringResource? = null,
)

@Immutable
data class NightFavFolderPickerState(
    val items: List<FavFolderDetail> = emptyList(),
    val loading: Boolean = false,
    val appending: Boolean = false,
    val hasMore: Boolean = true,
    val error: StringResource? = null,
)

@Immutable
data class NightCollectedSeasonPickerState(
    val items: List<CollectedSeason> = emptyList(),
    val loading: Boolean = false,
    val appending: Boolean = false,
    val hasMore: Boolean = true,
    val error: StringResource? = null,
)

/**
 * 「暂停记录观看历史」的三态。
 *
 * **读不到不能兜底成"未暂停"。** 这一项是服务端的账号设置,不像别的开关那样本机就有答案;
 * 拉失败时画一个关着的开关,等于告诉用户"正在记录",而实际上谁也不知道。三态摆开之后,
 * [Unavailable] 这一档在界面上是一行说明加一次重试,不是一个可以拨的开关。
 */
sealed interface HistoryPause {
    data object Loading : HistoryPause

    data class Known(val paused: Boolean) : HistoryPause

    data object Unavailable : HistoryPause
}

/**
 * 设置页的状态。
 *
 * **账号信息与登出已经搬到「我的」页**(`ui/profile/ProfileViewModel`)——这一页只剩
 * "怎么做"这一类设置(DESIGN 2 节),不再是登出的入口。
 *
 * **凭据不进日志**(DESIGN 8):这个类仍会经手 LLM 的 API key,
 * 全文没有一处 `BiliLog`,新增分支时也不要加 —— 想排查就看 UI 上的值。
 */
class SettingsViewModel(
    private val settings: SettingsStore,
    private val llmClient: LlmClient,
    private val historyRepository: HistoryRepository,
    private val persistScope: CoroutineScope,
    private val followRepository: FollowRepository? = null,
    private val collectionProgressStore: CollectionProgressStore? = null,
    private val favRepository: FavRepository? = null,
) : ViewModel() {

    /**
     * 拉「暂停记录」的当前状态。进页面时来一次,失败后可以由用户再点一次。
     *
     * 只在还没读到的时候拉:已经读到之后重复拉会把用户刚拨过、服务端还没落地的那一下盖掉。
     */
    fun loadHistoryPause() {
        if (_state.value.historyPause is HistoryPause.Known) return
        // 这个进程里读到过就先用那一份,开关直接画出来;下面照样再读一次核对。
        val cached = historyRepository.lastKnownPaused
        _state.update { it.copy(historyPause = cached?.let { HistoryPause.Known(it) } ?: HistoryPause.Loading) }
        viewModelScope.launch {
            val next = when (val result = historyRepository.isPaused()) {
                is BiliResult.Ok -> HistoryPause.Known(result.value)
                // 核对失败而手上已有一份读到过的值时,不把开关换成"读取失败":那份值是这个
                // 进程里刚从服务端拿到的,比一句失败更有用。
                else -> if (cached != null) return@launch else HistoryPause.Unavailable
            }
            _state.update { it.copy(historyPause = next) }
        }
    }

    /**
     * 拨动「暂停记录」。先落到界面上再发请求,失败**拨回原位** —— 这一页没有别的地方能
     * 反映真实状态,一个拨过去又留在那里的开关会让人以为已经生效。
     */
    fun setHistoryPaused(paused: Boolean) {
        val previous = _state.value.historyPause
        _state.update { it.copy(historyPause = HistoryPause.Known(paused)) }
        viewModelScope.launch {
            if (historyRepository.setPaused(paused) !is BiliResult.Ok) {
                _state.update { it.copy(historyPause = previous) }
            }
        }
    }

    /**
     * 冒烟测试:真发一次请求,把回答显示出来。
     *
     * 结果**不落盘**:它是这一刻的连通情况,存起来只会在下次进设置页时显示一个过期的
     * "成功",而那时配置可能已经改过了。
     */
    fun smokeTestLlm() {
        if (_state.value.llmTest is LlmTest.Running) return
        _state.update { it.copy(llmTest = LlmTest.Running) }
        viewModelScope.launch {
            val result = llmClient.smokeTest()
            _state.update {
                it.copy(
                    llmTest = result.fold(
                        onSuccess = { millis -> LlmTest.Ok(millis) },
                        onFailure = { error -> LlmTest.Failed(error.message ?: "请求失败") },
                    ),
                )
            }
        }
    }

    /**
     * 拉取当前对话框所填接口地址与 key 下的可用模型清单(`GET /models`)。
     * 结果只服务于当次编辑,不落盘,也绝不记录任何凭据。
     */
    fun fetchLlmModels(baseUrl: String, apiKey: String) {
        modelsJob?.cancel()
        _state.update { it.copy(llmModels = LlmModelsState.Loading) }
        modelsJob = viewModelScope.launch {
            val result = llmClient.listModels(baseUrl, apiKey)
            _state.update {
                it.copy(
                    llmModels = result.fold(
                        onSuccess = { models -> LlmModelsState.Loaded(models) },
                        onFailure = { error -> LlmModelsState.Failed(error.message.orEmpty()) },
                    ),
                )
            }
        }
    }

    fun clearLlmModels() {
        modelsJob?.cancel()
        modelsJob = null
        _state.update { it.copy(llmModels = LlmModelsState.Idle) }
    }

    private var modelsJob: Job? = null

    private val _state = MutableStateFlow(
        SettingsUiState(
            llmModelFetcher = LlmModelFetcher(
                fetch = ::fetchLlmModels,
                clear = ::clearLlmModels,
            ),
        ),
    )
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    private val _followPicker = MutableStateFlow(NightFollowPickerState())
    val followPicker: StateFlow<NightFollowPickerState> = _followPicker.asStateFlow()

    private val _favFolderPicker = MutableStateFlow(NightFavFolderPickerState())
    val favFolderPicker: StateFlow<NightFavFolderPickerState> = _favFolderPicker.asStateFlow()

    private val _collectedSeasonPicker = MutableStateFlow(NightCollectedSeasonPickerState())
    val collectedSeasonPicker: StateFlow<NightCollectedSeasonPickerState> = _collectedSeasonPicker.asStateFlow()

    private var followPage = 0
    private var followGeneration = 0
    private var followJob: Job? = null
    private var favFolderPage = 0
    private var favFolderJob: Job? = null
    private var collectedSeasonPage = 0
    private var collectedSeasonJob: Job? = null

    init {
        // **全部持续收流,不是进页面时读一次快照。** 设置拆成首页加二级页之后,两层是两个
        // NavEntry、两个 ViewModel 实例:在子页改完返回,首页那一份快照仍是进来时读到的,
        // 而首页每行右侧正显示着这些值。一次性读还有另一条老路会踩 —— 播放页切画质写的是同
        // 一批键,那时设置页可能正开着。
        //
        // hardwareCodecIds 不在其中:本机有哪些硬解器一次开机内不会变,它也不来自 DataStore。
        _state.update { it.copy(hardwareCodecIds = hardwareDecodableCodecIds) }
        viewModelScope.launch {
            settings.llmConfig.collect { llm -> _state.update { it.copy(llm = llm) } }
        }
        viewModelScope.launch {
            settings.playerPrefs.collect { prefs ->
                _state.update {
                    it.copy(
                        loaded = true,
                        codec = prefs.codec,
                        defaultQualityWifi = prefs.defaultQualityWifi,
                        defaultQualityMetered = prefs.defaultQualityMetered,
                        defaultAudioWifi = prefs.defaultAudioWifi,
                        defaultAudioMetered = prefs.defaultAudioMetered,
                        defaultLiveQualityWifi = prefs.defaultLiveQualityWifi,
                        defaultLiveQualityMetered = prefs.defaultLiveQualityMetered,
                        playerPickUpdatesDefault = prefs.playerPickUpdatesDefault,
                        doubleTapSeek = prefs.doubleTapSeek,
                        longPressSpeed = prefs.longPressSpeed,
                        longPressSpeedDial = prefs.longPressSpeedDial,
                        defaultHoldSpeed = prefs.defaultHoldSpeed,
                        swipeSeek = prefs.swipeSeek,
                        swipeBrightnessVolume = prefs.swipeBrightnessVolume,
                        pbpOutroCompletion = prefs.pbpOutroCompletion,
                        playerLayout = prefs.layout,
                    )
                }
            }
        }
        viewModelScope.launch {
            settings.sponsorBlockPrefs.collect { prefs -> _state.update { it.copy(sponsorBlock = prefs) } }
        }
        viewModelScope.launch {
            settings.playbackPrefs.collect { prefs -> _state.update { it.copy(endMode = prefs.endMode) } }
        }
        viewModelScope.launch {
            settings.appearancePrefs.collect { prefs -> _state.update { it.copy(appearance = prefs) } }
        }
        viewModelScope.launch {
            settings.offlineConcurrency.collect { value ->
                _state.update { it.copy(offlineConcurrency = value) }
            }
        }
        viewModelScope.launch {
            settings.excludedFeedUps.collect { ups ->
                _state.update { it.copy(excludedFeedUps = ups) }
            }
        }
        viewModelScope.launch {
            settings.contentFilterPrefs.collect { filter ->
                _state.update { it.copy(contentFilter = filter) }
            }
        }
        viewModelScope.launch {
            settings.danmakusArchiveEnabled.collect { enabled ->
                _state.update { it.copy(danmakusArchive = enabled) }
            }
        }
        viewModelScope.launch {
            settings.nightModePrefs.collect { prefs ->
                _state.update { it.copy(nightMode = prefs) }
            }
        }
        viewModelScope.launch {
            settings.navigationPrefs.collect { prefs ->
                _state.update { it.copy(navigationPrefs = prefs) }
            }
        }
        collectionProgressStore?.let { store ->
            viewModelScope.launch {
                store.observeCount().collect { count ->
                    _state.update { it.copy(collectionProgressCount = count) }
                }
            }
        }
    }

    fun clearCollectionProgress() {
        persist { collectionProgressStore?.clearAll() }
    }

    fun clearExcludedFeedMids() {
        persist { settings.clearExcludedFeedMids() }
    }

    fun restoreExcludedFeedMid(mid: Long) {
        persist { settings.restoreFeedMid(mid) }
    }

    fun addBlockedKeyword(keyword: String) {
        persist { settings.addBlockedKeyword(keyword) }
    }

    fun removeBlockedKeyword(keyword: String) {
        persist { settings.removeBlockedKeyword(keyword) }
    }

    fun removeBlockedSearchUp(mid: Long) {
        persist { settings.removeBlockedSearchUp(mid) }
    }

    fun clearContentFilters() {
        persist { settings.clearContentFilters() }
    }

    fun setDanmakusArchive(enabled: Boolean) {
        persist { settings.setDanmakusArchiveEnabled(enabled) }
    }

    /**
     * 落盘一律走 [persistScope]。设置页的每一次改动都可能紧跟着一次返回,而返回会清掉
     * 这个 ViewModel、连带取消 `viewModelScope` —— DataStore 的 `edit` 是挂起函数,
     * 取消在它完成之前到达就是**改动被丢掉**。真机上复现过:勾一个类别立刻返回,再进来还是原样。
     */
    private fun persist(block: suspend () -> Unit) {
        persistScope.launch { block() }
    }

    fun saveLlm(config: LlmConfig) {
        _state.update { it.copy(llm = config) }
        persist { settings.saveLlmConfig(config) }
    }

    /**
     * 设置页改默认画质。两行各写各的那一格,和播放页切画质写的是同一批键 ——
     * 那边写的是当下所在网络的那一格,见 `AudioPlaybackService.setQuality`。
     */
    fun setDefaultAudio(quality: Int, metered: Boolean) {
        _state.update {
            if (metered) it.copy(defaultAudioMetered = quality) else it.copy(defaultAudioWifi = quality)
        }
        persist { settings.saveDefaultAudio(quality, metered) }
    }

    fun setPlayerPickUpdatesDefault(enabled: Boolean) {
        _state.update { it.copy(playerPickUpdatesDefault = enabled) }
        persist { settings.savePlayerPickUpdatesDefault(enabled) }
    }

    fun setDefaultQuality(quality: Int, metered: Boolean) {
        _state.update {
            if (metered) it.copy(defaultQualityMetered = quality) else it.copy(defaultQualityWifi = quality)
        }
        persist { settings.saveDefaultQuality(quality, metered) }
    }

    fun setDefaultLiveQuality(quality: Int, metered: Boolean) {
        _state.update {
            if (metered) it.copy(defaultLiveQualityMetered = quality) else it.copy(defaultLiveQualityWifi = quality)
        }
        persist { settings.saveDefaultLiveQuality(quality, metered) }
    }

    fun setCodec(value: CodecPreference) {
        _state.update { it.copy(codec = value) }
        persist { settings.saveCodecPreference(value) }
    }

    /**
     * 读一次再写回去,不拿界面上那份拼一个新的:[dev.bilby.data.PlaybackPrefs] 里还有随机播放,
     * 而它归播放页管、随时会变。整份覆盖会把用户刚在播放页开的随机播放悄悄关掉。
     */
    fun setEndMode(value: PlayEndMode) {
        _state.update { it.copy(endMode = value) }
        persist {
            val prefs = settings.playbackPrefs.first()
            settings.savePlaybackPrefs(prefs.copy(endMode = value))
        }
    }

    /**
     * 登出。清凭据必须扛得住页面随时被销毁,所以走 [persist];
     * 停播放服务要 Context,由调用方在 [onDone] 里做 —— 顺序是先清凭据后停服务,
     * 反过来的话中间那一瞬服务已停而凭据还在,看起来像"没登出但停了"。
     */
    fun logout(onDone: () -> Unit) {
        persist {
            settings.clearCredentials()
            collectionProgressStore?.clearAll()
            onDone()
        }
    }

    fun setDoubleTapSeek(value: Boolean) {
        _state.update { it.copy(doubleTapSeek = value) }
        persist { settings.saveDoubleTapSeek(value) }
    }

    fun setLongPressSpeed(value: Boolean) {
        _state.update { it.copy(longPressSpeed = value) }
        persist { settings.saveLongPressSpeed(value) }
    }

    fun setLongPressSpeedDial(value: Boolean) {
        _state.update { it.copy(longPressSpeedDial = value) }
        persist { settings.saveLongPressSpeedDial(value) }
    }

    fun setDefaultHoldSpeed(value: Float) {
        _state.update { it.copy(defaultHoldSpeed = value) }
        persist { settings.saveDefaultHoldSpeed(value) }
    }

    fun setSwipeSeek(value: Boolean) {
        _state.update { it.copy(swipeSeek = value) }
        persist { settings.saveSwipeSeek(value) }
    }

    fun setSwipeBrightnessVolume(value: Boolean) {
        _state.update { it.copy(swipeBrightnessVolume = value) }
        persist { settings.saveSwipeBrightnessVolume(value) }
    }

    fun setPbpOutroCompletion(value: Boolean) {
        _state.update { it.copy(pbpOutroCompletion = value) }
        persist { settings.savePbpOutroCompletion(value) }
    }

    fun setPlayerLayout(layout: PlayerLayoutPrefs) {
        val sanitized = layout.sanitize()
        _state.update { it.copy(playerLayout = sanitized) }
        persist { settings.savePlayerLayout(sanitized) }
    }

    fun updatePlayerLayout(transform: (PlayerLayoutPrefs) -> PlayerLayoutPrefs) {
        val next = transform(_state.value.playerLayout).sanitize()
        _state.update { it.copy(playerLayout = next) }
        persist { settings.savePlayerLayout(next) }
    }

    fun resetPlayerLayout() {
        setPlayerLayout(PlayerLayoutPrefs.Default)
    }

    fun saveNavigationPrefs(prefs: NavigationPrefs) {
        val sanitized = prefs.sanitize()
        _state.update { it.copy(navigationPrefs = sanitized) }
        persist { settings.saveNavigationPrefs(sanitized) }
    }

    fun updateNavigationPrefs(transform: (NavigationPrefs) -> NavigationPrefs) {
        saveNavigationPrefs(transform(_state.value.navigationPrefs))
    }

    fun resetNavigationPrefs() {
        saveNavigationPrefs(NavigationPrefs.Default)
    }

    fun setThemeMode(mode: ThemeMode) {
        _state.update { it.copy(appearance = it.appearance.copy(mode = mode)) }
        persist { settings.saveThemeMode(mode) }
    }

    fun setPureBlack(enabled: Boolean) {
        _state.update { it.copy(appearance = it.appearance.copy(pureBlack = enabled)) }
        persist { settings.savePureBlack(enabled) }
    }

    fun setThemePalette(palette: String) {
        _state.update { it.copy(appearance = it.appearance.copy(palette = palette)) }
        persist { settings.saveThemePalette(palette) }
    }

    fun setStartTab(tab: StartTab) {
        _state.update { it.copy(appearance = it.appearance.copy(startTab = tab)) }
        persist { settings.saveStartTab(tab) }
    }

    fun setSearchLanding(enabled: Boolean) {
        _state.update { it.copy(appearance = it.appearance.copy(searchLanding = enabled)) }
        persist { settings.saveSearchLanding(enabled) }
    }

    fun setPredictiveBack(enabled: Boolean) {
        _state.update { it.copy(appearance = it.appearance.copy(predictiveBack = enabled)) }
        persist { settings.savePredictiveBack(enabled) }
    }

    fun setVideoGridColumns(columns: Int) {
        val clamped = columns.coerceIn(AppearancePrefs.MIN_VIDEO_GRID_COLUMNS, AppearancePrefs.MAX_VIDEO_GRID_COLUMNS)
        _state.update { it.copy(appearance = it.appearance.copy(videoGridColumns = clamped)) }
        persist { settings.saveVideoGridColumns(clamped) }
    }

    fun setCompactTwoColumnGrid(enabled: Boolean) {
        _state.update { it.copy(appearance = it.appearance.copy(compactTwoColumnGrid = enabled)) }
        persist { settings.saveCompactTwoColumnGrid(enabled) }
    }

    fun setMotionStyle(style: MotionStyle) {
        _state.update { it.copy(appearance = it.appearance.copy(motionStyle = style)) }
        persist { settings.saveMotionStyle(style) }
    }

    fun setOfflineConcurrency(value: Int) {
        _state.update { it.copy(offlineConcurrency = value) }
        persist { settings.saveOfflineConcurrency(value) }
    }

    fun updateSponsorBlock(value: SponsorBlockPrefs) {
        _state.update { it.copy(sponsorBlock = value) }
        persist { settings.saveSponsorBlockPrefs(value) }
    }

    fun setNightModeEnabled(enabled: Boolean) {
        _state.update {
            it.copy(
                nightMode = it.nightMode.copy(
                    enabled = enabled,
                    overrideUntilEpochMillis = if (enabled) it.nightMode.overrideUntilEpochMillis else 0L,
                ),
            )
        }
        persist { settings.setNightModeEnabled(enabled) }
    }

    fun upsertScheduleRule(rule: ScheduleRule) {
        val now = System.currentTimeMillis()
        val normalized = rule.normalized().copy(
            allowedUps = rule.allowedUps
                .distinctBy { it.mid }
                .map { it.copy(faceUrl = it.faceUrl.toHttpsUrl()) },
        )
        _state.update { state ->
            val current = state.nightMode
            val idx = current.rules.indexOfFirst { it.id == normalized.id }
            val nextRules = if (idx >= 0) {
                current.rules.toMutableList().apply { set(idx, normalized) }
            } else {
                current.rules + normalized
            }
            val nextManualUntil = if (current.manualUntilEpochMillis > now && current.manualRuleId == normalized.id) {
                computeManualRuleEndEpochMillis(normalized, now)
            } else {
                current.manualUntilEpochMillis
            }
            state.copy(
                nightMode = current.copy(
                    rules = nextRules,
                    manualUntilEpochMillis = nextManualUntil,
                ),
            )
        }
        persist { settings.upsertScheduleRule(normalized, now) }
    }

    fun setScheduleRuleEnabled(ruleId: String, enabled: Boolean) {
        _state.update { state ->
            val current = state.nightMode
            state.copy(
                nightMode = current.copy(
                    rules = current.rules.map { if (it.id == ruleId) it.copy(enabled = enabled) else it },
                ),
            )
        }
        persist { settings.setScheduleRuleEnabled(ruleId, enabled) }
    }

    fun deleteScheduleRule(ruleId: String) {
        _state.update { state ->
            val current = state.nightMode
            val clearingManual = current.manualRuleId == ruleId
            state.copy(
                nightMode = current.copy(
                    rules = current.rules.filterNot { it.id == ruleId },
                    manualRuleId = if (clearingManual) null else current.manualRuleId,
                    manualUntilEpochMillis = if (clearingManual) 0L else current.manualUntilEpochMillis,
                ),
            )
        }
        persist { settings.deleteScheduleRule(ruleId) }
    }

    fun engageNightModeManually(ruleId: String) {
        val now = System.currentTimeMillis()
        val target = _state.value.nightMode.ruleById(ruleId) ?: return
        _state.update { state ->
            state.copy(
                nightMode = state.nightMode.copy(
                    manualRuleId = target.id,
                    manualUntilEpochMillis = computeManualRuleEndEpochMillis(target, now),
                    overrideUntilEpochMillis = 0L,
                ),
            )
        }
        persist { settings.engageNightModeManually(target.id, now) }
    }

    fun clearNightModeOverride() {
        _state.update { it.copy(nightMode = it.nightMode.copy(overrideUntilEpochMillis = 0L)) }
        persist { settings.setNightModeOverrideUntil(0L) }
    }

    fun loadFollowingsIfNeeded() {
        if (followPage > 0 || _followPicker.value.loading || _followPicker.value.appending) return
        loadFollowingsPage(replace = true)
    }

    fun loadMoreFollowings() {
        loadFollowingsPage(replace = followPage == 0)
    }

    fun searchFollowings(query: String) {
        if (_followPicker.value.query == query) return
        followGeneration++
        followJob?.cancel()
        followPage = 0
        _followPicker.update {
            it.copy(
                items = emptyList(),
                query = query,
                loading = false,
                appending = false,
                hasMore = true,
                error = null,
            )
        }
        loadFollowingsPage(replace = true)
    }

    private fun loadFollowingsPage(replace: Boolean) {
        val repo = followRepository ?: run {
            _followPicker.update { it.copy(loading = false, appending = false, hasMore = false) }
            return
        }
        val current = _followPicker.value
        if (current.loading || current.appending || !current.hasMore) return
        val next = if (replace) 1 else followPage + 1
        val gen = followGeneration
        _followPicker.update {
            it.copy(
                loading = replace || next == 1,
                appending = !replace && next > 1,
                error = null,
            )
        }
        followJob = viewModelScope.launch {
            val result = if (current.query.isNotBlank()) {
                repo.searchFollowings(current.query.trim(), next)
            } else {
                repo.followings(next, FollowOrder.Frequent).map { it.items }
            }
            if (gen != followGeneration) return@launch
            when (result) {
                is BiliResult.Ok -> {
                    followPage = next
                    val fetched = result.value
                    _followPicker.update {
                        it.copy(
                            items = if (replace) {
                                fetched.distinctBy(UpBrief::mid)
                            } else {
                                it.items.appendDistinctBy(fetched, UpBrief::mid)
                            },
                            hasMore = fetched.isNotEmpty(),
                            loading = false,
                            appending = false,
                            error = null,
                        )
                    }
                }

                is BiliResult.ApiError, is BiliResult.Failure -> {
                    _followPicker.update {
                        it.copy(
                            loading = false,
                            appending = false,
                            error = result.errorTextRes("夜间模式加载关注列表"),
                        )
                    }
                }
            }
        }
    }

    fun loadFavFoldersIfNeeded() {
        if (favFolderPage > 0 || _favFolderPicker.value.loading || _favFolderPicker.value.appending) return
        loadFavFoldersPage(replace = true)
    }

    fun loadMoreFavFolders() {
        loadFavFoldersPage(replace = favFolderPage == 0)
    }

    private fun loadFavFoldersPage(replace: Boolean) {
        val repo = favRepository ?: run {
            _favFolderPicker.update { it.copy(loading = false, appending = false, hasMore = false) }
            return
        }
        val current = _favFolderPicker.value
        if (current.loading || current.appending || (!replace && !current.hasMore)) return
        val next = if (replace) 1 else favFolderPage + 1
        _favFolderPicker.update {
            it.copy(
                loading = replace || next == 1,
                appending = !replace && next > 1,
                error = null,
            )
        }
        favFolderJob?.cancel()
        favFolderJob = viewModelScope.launch {
            when (val result = repo.folderPage(next)) {
                is BiliResult.Ok -> {
                    favFolderPage = next
                    val fetched = result.value.items
                    _favFolderPicker.update {
                        it.copy(
                            items = if (replace) {
                                fetched.distinctBy(FavFolderDetail::id)
                            } else {
                                it.items.appendDistinctBy(fetched, FavFolderDetail::id)
                            },
                            hasMore = result.value.hasMore,
                            loading = false,
                            appending = false,
                            error = null,
                        )
                    }
                }

                is BiliResult.ApiError, is BiliResult.Failure -> {
                    _favFolderPicker.update {
                        it.copy(
                            loading = false,
                            appending = false,
                            error = result.errorTextRes("定时白名单加载收藏夹列表"),
                        )
                    }
                }
            }
        }
    }

    fun loadCollectedSeasonsIfNeeded() {
        if (collectedSeasonPage > 0 || _collectedSeasonPicker.value.loading || _collectedSeasonPicker.value.appending) {
            return
        }
        loadCollectedSeasonsPage(replace = true)
    }

    fun loadMoreCollectedSeasons() {
        loadCollectedSeasonsPage(replace = collectedSeasonPage == 0)
    }

    private fun loadCollectedSeasonsPage(replace: Boolean) {
        val repo = favRepository ?: run {
            _collectedSeasonPicker.update { it.copy(loading = false, appending = false, hasMore = false) }
            return
        }
        val current = _collectedSeasonPicker.value
        if (current.loading || current.appending || (!replace && !current.hasMore)) return
        val next = if (replace) 1 else collectedSeasonPage + 1
        _collectedSeasonPicker.update {
            it.copy(
                loading = replace || next == 1,
                appending = !replace && next > 1,
                error = null,
            )
        }
        collectedSeasonJob?.cancel()
        collectedSeasonJob = viewModelScope.launch {
            when (val result = repo.collectedSeasonPage(next)) {
                is BiliResult.Ok -> {
                    collectedSeasonPage = next
                    val fetched = result.value.items.filterNot { it.invalid }
                    val merged = if (replace) {
                        fetched.distinctBy { s -> s.isSeason to s.id }
                    } else {
                        _collectedSeasonPicker.value.items.appendDistinctBy(fetched) { s -> s.isSeason to s.id }
                    }
                    val hasMore = result.value.hasMore
                    if (merged.isEmpty() && hasMore) {
                        _collectedSeasonPicker.update {
                            it.copy(items = merged, hasMore = true, loading = false, appending = false, error = null)
                        }
                        loadCollectedSeasonsPage(replace = false)
                    } else {
                        _collectedSeasonPicker.update {
                            it.copy(
                                items = merged,
                                hasMore = hasMore,
                                loading = false,
                                appending = false,
                                error = null,
                            )
                        }
                    }
                }

                is BiliResult.ApiError, is BiliResult.Failure -> {
                    _collectedSeasonPicker.update {
                        it.copy(
                            loading = false,
                            appending = false,
                            error = result.errorTextRes("定时白名单加载订阅合集列表"),
                        )
                    }
                }
            }
        }
    }

}

/** 本机对某个编码有没有硬解。设置页只列真支持的,不列一个选了也白选的选项。 */
fun CodecPreference.requiredCodecId(): Int? = when (this) {
    CodecPreference.Auto -> null
    CodecPreference.Avc -> VideoCodecId.AVC
    CodecPreference.Hevc -> VideoCodecId.HEVC
    CodecPreference.Av1 -> VideoCodecId.AV1
}

/** 冒烟测试的状态。成功时只给耗时:能回就说明配置是对的,内容不需要看。 */
sealed interface LlmTest {
    data object Idle : LlmTest
    data object Running : LlmTest
    data class Ok(val millis: Long) : LlmTest
    data class Failed(val message: String) : LlmTest
}

/** `/models` 可用模型列表的拉取状态。 */
sealed interface LlmModelsState {
    data object Idle : LlmModelsState
    data object Loading : LlmModelsState
    data class Loaded(val models: List<LlmModelInfo>) : LlmModelsState
    data class Failed(val message: String) : LlmModelsState
}

/**
 * 供 [AgentSettingsPage] 在未显式传入 `onFetchModels` 回调时直接触发当前 [SettingsViewModel] 的
 * 模型列表拉取与清理,避免跨文件反射查找 ViewModel。
 */
@Stable
class LlmModelFetcher(
    val fetch: (baseUrl: String, apiKey: String) -> Unit = { _, _ -> },
    val clear: () -> Unit = {},
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is LlmModelFetcher && fetch === other.fetch && clear === other.clear)

    override fun hashCode(): Int = 31 * fetch.hashCode() + clear.hashCode()
}
