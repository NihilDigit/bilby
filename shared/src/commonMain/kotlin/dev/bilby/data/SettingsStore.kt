package dev.bilby.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.bilby.AppBuild
import dev.bilby.BiliLog
import dev.bilby.api.toHttpsUrl
import dev.bilby.player.DEFAULT_PREFERRED_CODECS
import dev.bilby.player.AUDIO_QUALITY_BEST
import dev.bilby.player.VideoCodecId
import dev.bilby.ui.theme.platformUsesStandardMotion
import dev.nihildigit.danmaku.DanmakuDensity
import dev.nihildigit.danmaku.DanmakuFrameRateCap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * 凭据与 LLM 配置一律明文存 DataStore。单用户个人设备的威胁模型下已明确接受
 * (DESIGN 2.6);Keystore 加密是 TODO,不阻塞任何里程碑。
 *
 * [store] 由平台按文件创建,见 [preferencesStore]。同一个文件在进程里只能有一个 DataStore 实例,
 * 所以它只在 AppContainer 里建一次。
 */
class SettingsStore(private val store: DataStore<Preferences>) {

    val credentials: Flow<Credentials> = store.data.map { p ->
        Credentials(
            sessdata = p[KEY_SESSDATA].orEmpty(),
            biliJct = p[KEY_BILI_JCT].orEmpty(),
            dedeUserId = p[KEY_DEDE_USER_ID].orEmpty(),
            dedeUserIdCkMd5 = p[KEY_DEDE_CK_MD5].orEmpty(),
            appRefreshToken = p[KEY_APP_REFRESH_TOKEN].orEmpty(),
            accessKey = p[KEY_ACCESS_KEY].orEmpty(),
        )
    }

    /**
     * 一次写入全部登录产物。access_key 也在这里 —— 拆成两次 edit 会让 credentials 流
     * 先发一个"已登录但没有 access_key"的中间态,那一瞬间发出去的点赞/投币会裸奔。
     */
    suspend fun saveLogin(value: Credentials) {
        store.edit { p ->
            p[KEY_SESSDATA] = value.sessdata
            p[KEY_BILI_JCT] = value.biliJct
            p[KEY_DEDE_USER_ID] = value.dedeUserId
            p[KEY_DEDE_CK_MD5] = value.dedeUserIdCkMd5
            p[KEY_APP_REFRESH_TOKEN] = value.appRefreshToken
            p[KEY_ACCESS_KEY] = value.accessKey
        }
    }

    /** 播放偏好:完播行为与队列顺序。是用户偏好,不按队列类型猜(DESIGN 2.4b)。 */
    val playbackPrefs: Flow<PlaybackPrefs> = store.data.map { p ->
        PlaybackPrefs(
            endMode = PlayEndMode.fromPrefs(p[KEY_END_MODE], p[KEY_AUTO_NEXT]),
            order = QueueOrder.fromPrefs(p[KEY_QUEUE_ORDER], p[KEY_SHUFFLED]),
        )
    }

    suspend fun savePlaybackPrefs(value: PlaybackPrefs) {
        store.edit { p ->
            p[KEY_END_MODE] = value.endMode.key
            p[KEY_AUTO_NEXT] = value.autoNext
            p[KEY_QUEUE_ORDER] = value.order.key
            p[KEY_SHUFFLED] = value.shuffled
        }
    }

    /** 桌面端 mpv 的软件音量（0..2，支持 200%）与静音开关。Android 走系统媒体音量，不读这里。 */
    val desktopAudioPrefs: Flow<DesktopAudioPrefs> = store.data.map { p ->
        DesktopAudioPrefs(
            volume = (p[KEY_DESKTOP_VOLUME] ?: 1f).coerceIn(0f, dev.bilby.player.MAX_VOLUME_SCALE),
            muted = p[KEY_DESKTOP_MUTED] ?: false,
        )
    }

    suspend fun saveDesktopAudio(volume: Float, muted: Boolean) {
        store.edit { p ->
            p[KEY_DESKTOP_VOLUME] = volume.coerceIn(0f, dev.bilby.player.MAX_VOLUME_SCALE)
            p[KEY_DESKTOP_MUTED] = muted
        }
    }

    /** 播放设置面板里的音频增强配置（响度均衡与人声降噪），双端跨会话持久化。 */
    val audioEnhancePrefs: Flow<AudioEnhancePrefs> = store.data.map { p ->
        AudioEnhancePrefs(
            normalization = AudioNormalizationMode.fromKey(p[KEY_AUDIO_NORMALIZATION]),
            denoise = p[KEY_AUDIO_DENOISE] ?: false,
        )
    }

    suspend fun saveAudioNormalization(mode: AudioNormalizationMode) {
        store.edit { p -> p[KEY_AUDIO_NORMALIZATION] = mode.key }
    }

    suspend fun saveAudioDenoise(enabled: Boolean) {
        store.edit { p -> p[KEY_AUDIO_DENOISE] = enabled }
    }

    /**
     * 宽屏右侧的侧栏:开着没有(默认开)、拖到多宽。每个页面一份,同一个页面的所有实例共用
     * (所有 UP 的空间页是同一份):关掉它、拖窄它的人多半一直想要这样,每进一次再弄一次是折腾。
     * 两项都是用户亲手调的,不是从行为里猜的。宽度记住是 M3 的 persistent pane resizing
     * (scaffold.md)。
     */
    fun sidePanel(panel: SidePanelId): Flow<SideSheetPrefs> = store.data.map { p ->
        SideSheetPrefs(
            open = p[sidePanelOpenKey(panel)] ?: true,
            widthDp = p[sidePanelWidthKey(panel)],
        )
    }

    suspend fun saveSidePanelOpen(panel: SidePanelId, open: Boolean) {
        store.edit { p -> p[sidePanelOpenKey(panel)] = open }
    }

    suspend fun saveSidePanelWidth(panel: SidePanelId, widthDp: Float) {
        store.edit { p -> p[sidePanelWidthKey(panel)] = widthDp }
    }

    private fun sidePanelOpenKey(panel: SidePanelId) = booleanPreferencesKey("side_panel_${panel.key}_open")

    private fun sidePanelWidthKey(panel: SidePanelId) = floatPreferencesKey("side_panel_${panel.key}_width_dp")

    suspend fun clearCredentials() {
        store.edit { p -> ALL_CREDENTIAL_KEYS.forEach(p::remove) }
    }

    /** 未配置时回落到 BuildConfig(debug 版从 local.properties 注入),省去每次装机重输。 */
    val llmConfig: Flow<LlmConfig> = store.data.map { p ->
        val baseUrl = p[KEY_LLM_BASE_URL] ?: AppBuild.llmBaseUrl.ifEmpty { DEFAULT_LLM_BASE_URL }
        LlmConfig(
            baseUrl = baseUrl,
            apiKey = p[KEY_LLM_API_KEY] ?: AppBuild.llmApiKey,
            model = p[KEY_LLM_MODEL] ?: AppBuild.llmModel.ifBlank {
                if (baseUrl.isBlank() || baseUrl.contains("deepseek", ignoreCase = true)) DEFAULT_LLM_MODEL else ""
            },
        )
    }

    suspend fun saveLlmConfig(value: LlmConfig) {
        store.edit { p ->
            p[KEY_LLM_BASE_URL] = value.baseUrl.withScheme()
                .trimEnd('/')
                .removeSuffix("/chat/completions")
                .trimEnd('/')
            p[KEY_LLM_API_KEY] = value.apiKey.trim()
            p[KEY_LLM_MODEL] = value.model.trim()
        }
    }

    /**
     * 播放器偏好。默认画质、默认音质在设置页里设;播放页的菜单默认只改那一次播放,
     * 见 [PlayerPrefs.playerPickUpdatesDefault]。
     */
    val playerPrefs: Flow<PlayerPrefs> = store.data.map { p ->
        PlayerPrefs(
            codec = CodecPreference.fromKey(p[KEY_PREFERRED_CODEC]),
            // 老键继续当 WiFi 那一档读:它存的就是用户此前设的那个值,而绝大多数人是在
            // WiFi 上调的画质。换个新键会让所有人的偏好在升级那一刻悄悄回到 1080P。
            defaultQualityWifi = p[KEY_DEFAULT_QUALITY] ?: DEFAULT_QUALITY,
            defaultQualityMetered = p[KEY_DEFAULT_QUALITY_METERED] ?: DEFAULT_QUALITY_METERED,
            defaultAudioWifi = p[KEY_DEFAULT_AUDIO] ?: DEFAULT_AUDIO_QUALITY,
            defaultAudioMetered = p[KEY_DEFAULT_AUDIO_METERED] ?: DEFAULT_AUDIO_QUALITY_METERED,
            defaultLiveQualityWifi = p[KEY_DEFAULT_LIVE_QUALITY] ?: DEFAULT_LIVE_QUALITY,
            defaultLiveQualityMetered = p[KEY_DEFAULT_LIVE_QUALITY_METERED] ?: DEFAULT_LIVE_QUALITY_METERED,
            playerPickUpdatesDefault = p[KEY_PLAYER_PICK_UPDATES_DEFAULT] ?: false,
            doubleTapSeek = p[KEY_DOUBLE_TAP_SEEK] ?: true,
            longPressSpeed = p[KEY_LONG_PRESS_SPEED] ?: true,
            longPressSpeedDial = p[KEY_LONG_PRESS_SPEED_DIAL] ?: true,
            defaultHoldSpeed = (p[KEY_DEFAULT_HOLD_SPEED] ?: p[KEY_LEGACY_HOLD_SPEED] ?: DEFAULT_HOLD_SPEED)
                .takeIf { it in HOLD_SPEED_OPTIONS } ?: DEFAULT_HOLD_SPEED,
            swipeSeek = p[KEY_SWIPE_SEEK] ?: true,
            swipeBrightnessVolume = p[KEY_SWIPE_BRIGHTNESS_VOLUME] ?: true,
            pbpOutroCompletion = p[KEY_PBP_OUTRO_COMPLETION] ?: true,
            layout = decodePlayerLayoutPrefs(p[KEY_PLAYER_LAYOUT_JSON]),
        )
    }

    /** 默认音质,按网络计不计费分两档,同 [saveDefaultQuality]。 */
    suspend fun saveDefaultAudio(quality: Int, metered: Boolean) {
        store.edit { p ->
            if (metered) p[KEY_DEFAULT_AUDIO_METERED] = quality else p[KEY_DEFAULT_AUDIO] = quality
        }
    }

    /** 见 [PlayerPrefs.playerPickUpdatesDefault]。 */
    suspend fun savePlayerPickUpdatesDefault(enabled: Boolean) {
        store.edit { p -> p[KEY_PLAYER_PICK_UPDATES_DEFAULT] = enabled }
    }

    suspend fun saveCodecPreference(value: CodecPreference) {
        store.edit { p -> p[KEY_PREFERRED_CODEC] = value.key }
    }

    suspend fun saveDoubleTapSeek(enabled: Boolean) {
        store.edit { p -> p[KEY_DOUBLE_TAP_SEEK] = enabled }
    }

    suspend fun saveLongPressSpeed(enabled: Boolean) {
        store.edit { p -> p[KEY_LONG_PRESS_SPEED] = enabled }
    }

    suspend fun saveLongPressSpeedDial(enabled: Boolean) {
        store.edit { p -> p[KEY_LONG_PRESS_SPEED_DIAL] = enabled }
    }

    suspend fun saveDefaultHoldSpeed(speed: Float) {
        val valid = speed.takeIf { it in HOLD_SPEED_OPTIONS } ?: DEFAULT_HOLD_SPEED
        store.edit { p -> p[KEY_DEFAULT_HOLD_SPEED] = valid }
    }

    suspend fun saveSwipeSeek(enabled: Boolean) {
        store.edit { p -> p[KEY_SWIPE_SEEK] = enabled }
    }

    suspend fun saveSwipeBrightnessVolume(enabled: Boolean) {
        store.edit { p -> p[KEY_SWIPE_BRIGHTNESS_VOLUME] = enabled }
    }

    /** 见 [PlayerPrefs.pbpOutroCompletion]。 */
    suspend fun savePbpOutroCompletion(enabled: Boolean) {
        store.edit { p -> p[KEY_PBP_OUTRO_COMPLETION] = enabled }
    }

    suspend fun savePlayerLayout(layout: PlayerLayoutPrefs) {
        val sanitized = layout.sanitize()
        store.edit { p -> p[KEY_PLAYER_LAYOUT_JSON] = encodePlayerLayoutPrefs(sanitized) }
    }

    /**
     * 存默认画质。**按网络计不计费分成两档**。播放页里切画质默认只管那一次播放
     * (见 `AudioPlaybackService.sessionQuality`),打开 [PlayerPrefs.playerPickUpdatesDefault]
     * 之后也写这里,写的是当下所在网络的那一格。
     */
    suspend fun saveDefaultQuality(quality: Int, metered: Boolean) {
        store.edit { p ->
            if (metered) p[KEY_DEFAULT_QUALITY_METERED] = quality else p[KEY_DEFAULT_QUALITY] = quality
        }
    }

    /** 默认直播画质,按网络计不计费分两档,同 [saveDefaultQuality]。 */
    suspend fun saveDefaultLiveQuality(quality: Int, metered: Boolean) {
        store.edit { p ->
            if (metered) p[KEY_DEFAULT_LIVE_QUALITY_METERED] = quality else p[KEY_DEFAULT_LIVE_QUALITY] = quality
        }
    }

    /**
     * 用户按「忽略此版本」压掉的那个版本号。
     *
     * **存版本号而不是一个布尔**:存布尔的话,下一个版本发出来时那个"已忽略"还在,而用户
     * 忽略的是上一个版本,不是"以后都别提"。存号之后,只要发的不是这一版,提示照常出现。
     */
    val ignoredUpdateVersion: Flow<String> = store.data.map { p -> p[KEY_IGNORED_UPDATE].orEmpty() }

    suspend fun saveIgnoredUpdateVersion(version: String) {
        store.edit { p -> p[KEY_IGNORED_UPDATE] = version }
    }

    /**
     * 外观:明暗、纯黑、配色来源。枚举按名字存,读不出(旧值、拼错)一律退回默认,
     * 不让一条坏数据把整个主题读挂。语言不在这里,见 [dev.bilby.ui.AppLanguage]。
     */
    val appearancePrefs: Flow<AppearancePrefs> = store.data.map { p ->
        AppearancePrefs(
            mode = p[KEY_THEME_MODE]?.let { name -> ThemeMode.entries.firstOrNull { it.name == name } }
                ?: ThemeMode.System,
            pureBlack = p[KEY_PURE_BLACK] ?: false,
            palette = p[KEY_THEME_PALETTE] ?: AppearancePrefs.DYNAMIC,
            startTab = p[KEY_START_TAB]?.let { name -> StartTab.entries.firstOrNull { it.name == name } }
                ?: StartTab.Feed,
            searchLanding = p[KEY_SEARCH_LANDING] ?: true,
            predictiveBack = p[KEY_PREDICTIVE_BACK] ?: true,
            videoGridColumns = (p[KEY_VIDEO_GRID_COLUMNS] ?: AppearancePrefs.DEFAULT_VIDEO_GRID_COLUMNS)
                .coerceIn(AppearancePrefs.MIN_VIDEO_GRID_COLUMNS, AppearancePrefs.MAX_VIDEO_GRID_COLUMNS),
            compactTwoColumnGrid = p[KEY_COMPACT_TWO_COLUMN_GRID] ?: false,
            motionStyle = MotionStyle.fromPrefs(p[KEY_MOTION_STYLE]),
        )
    }

    val startTab: Flow<StartTab> = store.data.map { p ->
        p[KEY_START_TAB]?.let { name -> StartTab.entries.firstOrNull { it.name == name } } ?: StartTab.Feed
    }

    /** 启动页、主导航栏与桌面端侧栏快捷入口偏好。未落盘时兼容旧版 [KEY_START_TAB]。 */
    val navigationPrefs: Flow<NavigationPrefs> = store.data.map { p ->
        val raw = p[KEY_NAVIGATION_PREFS_JSON]
        if (!raw.isNullOrBlank()) {
            decodeNavigationPrefs(raw)
        } else {
            val legacyTab = p[KEY_START_TAB]?.let { name -> StartTab.entries.firstOrNull { it.name == name } }
            val startup = when (legacyTab) {
                StartTab.Search -> StartupDestination.Search
                StartTab.Profile -> StartupDestination.Library
                StartTab.Feed, null -> StartupDestination.Feed
            }
            NavigationPrefs.Default.copy(startupPage = startup).sanitize()
        }
    }

    suspend fun saveNavigationPrefs(prefs: NavigationPrefs) {
        val sanitized = prefs.sanitize()
        store.edit { p ->
            p[KEY_NAVIGATION_PREFS_JSON] = encodeNavigationPrefs(sanitized)
            when (sanitized.startupPage) {
                StartupDestination.Feed -> p[KEY_START_TAB] = StartTab.Feed.name
                StartupDestination.Search -> p[KEY_START_TAB] = StartTab.Search.name
                StartupDestination.Library -> p[KEY_START_TAB] = StartTab.Profile.name
                StartupDestination.ToView,
                StartupDestination.FavFolders,
                StartupDestination.CollectedSeasons,
                StartupDestination.History,
                StartupDestination.Offline,
                -> Unit
            }
        }
    }

    suspend fun saveThemeMode(mode: ThemeMode) {
        store.edit { p -> p[KEY_THEME_MODE] = mode.name }
    }

    suspend fun savePureBlack(enabled: Boolean) {
        store.edit { p -> p[KEY_PURE_BLACK] = enabled }
    }

    /** [AppearancePrefs.palette] 的取值:[AppearancePrefs.DYNAMIC] 或内置配色的名字。 */
    suspend fun saveThemePalette(palette: String) {
        store.edit { p -> p[KEY_THEME_PALETTE] = palette }
    }

    suspend fun saveStartTab(tab: StartTab) {
        store.edit { p -> p[KEY_START_TAB] = tab.name }
    }

    suspend fun saveSearchLanding(enabled: Boolean) {
        store.edit { p -> p[KEY_SEARCH_LANDING] = enabled }
    }

    suspend fun savePredictiveBack(enabled: Boolean) {
        store.edit { p -> p[KEY_PREDICTIVE_BACK] = enabled }
    }

    suspend fun saveVideoGridColumns(columns: Int) {
        val clamped = columns.coerceIn(AppearancePrefs.MIN_VIDEO_GRID_COLUMNS, AppearancePrefs.MAX_VIDEO_GRID_COLUMNS)
        store.edit { p -> p[KEY_VIDEO_GRID_COLUMNS] = clamped }
    }

    suspend fun saveCompactTwoColumnGrid(enabled: Boolean) {
        store.edit { p -> p[KEY_COMPACT_TWO_COLUMN_GRID] = enabled }
    }

    suspend fun saveMotionStyle(style: MotionStyle) {
        store.edit { p -> p[KEY_MOTION_STYLE] = style.name }
    }

    /**
     * 同时下几条缓存。为什么默认 1、上限 3,见 [dev.bilby.offline.OfflineDownloader] 的
     * "并发度"一节 —— 这里只负责把用户选的那个数存下来。
     */
    val offlineConcurrency: Flow<Int> = store.data.map { p ->
        (p[KEY_OFFLINE_CONCURRENCY] ?: DEFAULT_OFFLINE_CONCURRENCY).coerceIn(1, MAX_OFFLINE_CONCURRENCY)
    }

    suspend fun saveOfflineConcurrency(value: Int) {
        store.edit { p -> p[KEY_OFFLINE_CONCURRENCY] = value.coerceIn(1, MAX_OFFLINE_CONCURRENCY) }
    }

    /**
     * SponsorBlock。服务器地址可配是有原因的:它是社区跑的第三方服务,挂掉或换域名时
     * 我们这边发不出版本,用户得能自己改(PiliPlus 同样把它做成可配项)。
     */
    val sponsorBlockPrefs: Flow<SponsorBlockPrefs> = store.data.map { p ->
        SponsorBlockPrefs(
            enabled = p[KEY_SB_ENABLED] ?: true,
            categories = p[KEY_SB_CATEGORIES] ?: DEFAULT_SB_CATEGORIES,
            serverUrl = resolveSponsorBlockServer(p[KEY_SB_SERVER]),
        )
    }

    suspend fun saveSponsorBlockPrefs(value: SponsorBlockPrefs) {
        store.edit { p ->
            p[KEY_SB_ENABLED] = value.enabled
            p[KEY_SB_CATEGORIES] = value.categories
            p[KEY_SB_SERVER] = value.serverUrl
        }
    }

    /**
     * AI 字幕选的是哪条轨(语言代码),空字符串表示关。**默认关**——字幕默认关闭是产品要求,
     * 不是"还没设置过"才关;换视频后按语言代码去找同名轨,找不到就照样关掉,不自动挑一条。
     */
    val subtitlePrefs: Flow<SubtitlePrefs> = store.data.map { p ->
        SubtitlePrefs(
            lan = p[KEY_SUBTITLE_LAN].orEmpty(),
            fontScale = (p[KEY_SUBTITLE_FONT_SCALE] ?: SubtitlePrefs.DEFAULT_FONT_SCALE)
                .coerceIn(SubtitlePrefs.MIN_FONT_SCALE, SubtitlePrefs.MAX_FONT_SCALE),
            backgroundAlpha = (p[KEY_SUBTITLE_BG_ALPHA] ?: SubtitlePrefs.DEFAULT_BG_ALPHA)
                .coerceIn(SubtitlePrefs.MIN_BG_ALPHA, SubtitlePrefs.MAX_BG_ALPHA),
            bottomOffsetDp = (p[KEY_SUBTITLE_BOTTOM_OFFSET] ?: SubtitlePrefs.DEFAULT_BOTTOM_OFFSET_DP)
                .coerceIn(SubtitlePrefs.MIN_BOTTOM_OFFSET_DP, SubtitlePrefs.MAX_BOTTOM_OFFSET_DP),
            bilingualSecondaryStyle = p[KEY_SUBTITLE_BILINGUAL_STYLE] ?: true,
        )
    }

    suspend fun saveSubtitleLan(lan: String) {
        store.edit { p -> p[KEY_SUBTITLE_LAN] = lan }
    }

    suspend fun saveSubtitleFontScale(scale: Float) {
        store.edit { p ->
            p[KEY_SUBTITLE_FONT_SCALE] = scale.coerceIn(SubtitlePrefs.MIN_FONT_SCALE, SubtitlePrefs.MAX_FONT_SCALE)
        }
    }

    suspend fun saveSubtitleBackgroundAlpha(alpha: Float) {
        store.edit { p ->
            p[KEY_SUBTITLE_BG_ALPHA] = alpha.coerceIn(SubtitlePrefs.MIN_BG_ALPHA, SubtitlePrefs.MAX_BG_ALPHA)
        }
    }

    suspend fun saveSubtitleBottomOffsetDp(offsetDp: Int) {
        store.edit { p ->
            p[KEY_SUBTITLE_BOTTOM_OFFSET] = offsetDp.coerceIn(
                SubtitlePrefs.MIN_BOTTOM_OFFSET_DP,
                SubtitlePrefs.MAX_BOTTOM_OFFSET_DP,
            )
        }
    }

    suspend fun saveSubtitleBilingualStyle(enabled: Boolean) {
        store.edit { p -> p[KEY_SUBTITLE_BILINGUAL_STYLE] = enabled }
    }

    suspend fun resetSubtitleStyle() {
        store.edit { p ->
            p.remove(KEY_SUBTITLE_FONT_SCALE)
            p.remove(KEY_SUBTITLE_BG_ALPHA)
            p.remove(KEY_SUBTITLE_BOTTOM_OFFSET)
            p.remove(KEY_SUBTITLE_BILINGUAL_STYLE)
        }
    }

    /**
     * 弹幕开关。**默认关**——和字幕一样,是产品要求,不是"还没设置过"才关。
     *
     * 滚动弹幕显示区域、同屏密度、帧率三项存的是"用户选了什么",不是引擎内部的轨道数或帧
     * 间隔:后者会随字号、画布尺寸和面板刷新率变,存进去只会在换设备后变成一份错误的记忆。
     */
    val danmakuPrefs: Flow<DanmakuPrefs> = store.data.map { p ->
        DanmakuPrefs(
            enabled = p[KEY_DANMAKU_ENABLED] ?: false,
            opacity = (p[KEY_DANMAKU_OPACITY] ?: DEFAULT_DANMAKU_OPACITY).coerceIn(0.1f, 1f),
            scrollShowArea = (p[KEY_DANMAKU_SCROLL_SHOW_AREA] ?: DEFAULT_DANMAKU_SCROLL_SHOW_AREA).coerceIn(0.1f, 1f),
            density = danmakuDensityOf(p[KEY_DANMAKU_DENSITY]),
            frameRateCap = danmakuFrameRateOf(p[KEY_DANMAKU_FRAME_RATE]),
            inPip = p[KEY_DANMAKU_IN_PIP] ?: true,
            fontScale = (p[KEY_DANMAKU_FONT_SCALE] ?: 1f).coerceIn(DANMAKU_FONT_SCALE_MIN, DANMAKU_FONT_SCALE_MAX),
            pauseOnEdit = p[KEY_DANMAKU_PAUSE_ON_EDIT] ?: true,
        )
    }

    suspend fun saveDanmakuInPip(enabled: Boolean) {
        store.edit { p -> p[KEY_DANMAKU_IN_PIP] = enabled }
    }

    suspend fun saveDanmakuPauseOnEdit(enabled: Boolean) {
        store.edit { p -> p[KEY_DANMAKU_PAUSE_ON_EDIT] = enabled }
    }

    suspend fun saveDanmakuEnabled(enabled: Boolean) {
        store.edit { p -> p[KEY_DANMAKU_ENABLED] = enabled }
    }

    suspend fun saveDanmakuOpacity(opacity: Float) {
        store.edit { p -> p[KEY_DANMAKU_OPACITY] = opacity.coerceIn(0.1f, 1f) }
    }

    /**
     * 存比例而不是四个档位的序号:档位是界面的事,加一档不该让旧值全部错位。
     *
     * 名字里的 scroll 不是修饰词,是范围:它只管滚动和顶部弹幕能铺到哪儿,底部弹幕照旧贴
     * 画面底沿。叫"弹幕显示区域"会让下一个人以为它管全部三类。
     */
    suspend fun saveDanmakuScrollShowArea(fraction: Float) {
        store.edit { p -> p[KEY_DANMAKU_SCROLL_SHOW_AREA] = fraction.coerceIn(0.1f, 1f) }
    }

    suspend fun saveDanmakuFontScale(scale: Float) {
        store.edit { p -> p[KEY_DANMAKU_FONT_SCALE] = scale.coerceIn(DANMAKU_FONT_SCALE_MIN, DANMAKU_FONT_SCALE_MAX) }
    }

    suspend fun saveDanmakuDensity(density: DanmakuDensity) {
        store.edit { p -> p[KEY_DANMAKU_DENSITY] = density.name }
    }

    suspend fun saveDanmakuFrameRate(cap: DanmakuFrameRateCap) {
        store.edit { p -> p[KEY_DANMAKU_FRAME_RATE] = cap.name }
    }

    /**
     * 排除的 UP 主。只影响本机的关注动态流(首页与"其他动态"两半),不改变 B 站的关注关系,
     * 也不影响"正在直播""最常访问"那两排 —— 那是导航,不是时间线。
     *
     * 每一项存成 `mid|名字`。**名字只为设置页里那份可撤销的名单而存**:一条动态被隐藏之后
     * 界面上再也没有它的痕迹,只给一串数字的话,撤销时无从判断哪个是谁。按第一个 `|` 切开,
     * 名字里再有 `|` 也不受影响。
     */
    val excludedFeedMids: Flow<Set<Long>> = store.data.map { p ->
        p[KEY_EXCLUDED_FEED_MIDS].orEmpty().mapNotNullTo(mutableSetOf()) { it.toExcludedMid() }
    }

    val excludedFeedUps: Flow<List<ExcludedUp>> = store.data.map { p ->
        p[KEY_EXCLUDED_FEED_MIDS].orEmpty()
            .mapNotNull { entry ->
                val mid = entry.toExcludedMid() ?: return@mapNotNull null
                ExcludedUp(mid = mid, name = entry.substringAfter(EXCLUDED_SEPARATOR, "").ifBlank { mid.toString() })
            }
            .sortedBy { it.name }
    }

    suspend fun excludeFeedMid(mid: Long, name: String) {
        store.edit { p ->
            val kept = p[KEY_EXCLUDED_FEED_MIDS].orEmpty().filterNot { it.toExcludedMid() == mid }
            p[KEY_EXCLUDED_FEED_MIDS] = kept.toSet() + "$mid$EXCLUDED_SEPARATOR$name"
        }
    }

    /**
     * 直播间的「本场早前的醒目留言」要不要去 danmakus.com 补。
     *
     * **默认开(owner 定)。** 代价说清楚:一进直播间就会把**主播的 mid** 发给一个站外服务器
     * ——不带任何 B 站凭据,也不含用户自己的身份,但那台服务器因此知道有人在看这位主播。
     * 关掉的含义是**一个请求都不发**,不是"发了但不显示",与 SponsorBlock 那条一致
     * (见 VideoViewModel.loadSponsorSegments)。
     */
    val danmakusArchiveEnabled: Flow<Boolean> = store.data.map { p ->
        p[KEY_DANMAKUS_ARCHIVE] ?: true
    }

    suspend fun setDanmakusArchiveEnabled(enabled: Boolean) {
        store.edit { p -> p[KEY_DANMAKUS_ARCHIVE] = enabled }
    }

    /** 撤销其中一位。 */
    suspend fun restoreFeedMid(mid: Long) {
        store.edit { p ->
            p[KEY_EXCLUDED_FEED_MIDS] = p[KEY_EXCLUDED_FEED_MIDS].orEmpty()
                .filterNot { it.toExcludedMid() == mid }
                .toSet()
        }
    }

    suspend fun clearExcludedFeedMids() {
        store.edit { p -> p.remove(KEY_EXCLUDED_FEED_MIDS) }
    }

    /**
     * 搜索与关键词本地过滤偏好，与 [excludedFeedMids] 严格正交。
     * 见 [ContentFilterPrefs]。
     */
    val contentFilterPrefs: Flow<ContentFilterPrefs> = store.data.map { p ->
        decodeContentFilterPrefs(p[KEY_CONTENT_FILTER_JSON])
    }

    suspend fun addBlockedSearchUp(mid: Long, name: String) {
        if (mid == 0L) return
        val label = name.trim().ifBlank { mid.toString() }
        store.edit { p ->
            val current = decodeContentFilterPrefs(p[KEY_CONTENT_FILTER_JSON])
            val nextUps = listOf(BlockedSearchUp(mid = mid, name = label)) +
                current.blockedSearchUps.filterNot { it.mid == mid }
            writeContentFilterPrefs(p, current.copy(blockedSearchUps = nextUps))
        }
    }

    suspend fun removeBlockedSearchUp(mid: Long) {
        store.edit { p ->
            val current = decodeContentFilterPrefs(p[KEY_CONTENT_FILTER_JSON])
            val nextUps = current.blockedSearchUps.filterNot { it.mid == mid }
            writeContentFilterPrefs(p, current.copy(blockedSearchUps = nextUps))
        }
    }

    suspend fun addBlockedKeyword(keyword: String) {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) return
        store.edit { p ->
            val current = decodeContentFilterPrefs(p[KEY_CONTENT_FILTER_JSON])
            val nextKeywords = listOf(trimmed) +
                current.keywords.filterNot { it.equals(trimmed, ignoreCase = true) }
            writeContentFilterPrefs(p, current.copy(keywords = nextKeywords))
        }
    }

    suspend fun removeBlockedKeyword(keyword: String) {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) return
        store.edit { p ->
            val current = decodeContentFilterPrefs(p[KEY_CONTENT_FILTER_JSON])
            val nextKeywords = current.keywords.filterNot { it.equals(trimmed, ignoreCase = true) }
            writeContentFilterPrefs(p, current.copy(keywords = nextKeywords))
        }
    }

    suspend fun clearContentFilters() {
        store.edit { p -> p.remove(KEY_CONTENT_FILTER_JSON) }
    }

    private fun writeContentFilterPrefs(
        prefs: androidx.datastore.preferences.core.MutablePreferences,
        value: ContentFilterPrefs,
    ) {
        val sanitized = value.sanitized()
        if (sanitized.isEmpty) {
            prefs.remove(KEY_CONTENT_FILTER_JSON)
        } else {
            prefs[KEY_CONTENT_FILTER_JSON] = encodeContentFilterPrefs(sanitized)
        }
    }

    /**
     * 普通搜索的历史,最近的在前。
     *
     * **不设条数上限。** 上限曾是 5,后来是 20:要找的那个词常常是一两周前搜过的,早被挤了
     * 出去。每一条都是用户自己敲过的字,删掉哪些该由他决定(长按删一条、清空全部),而不是
     * 替他按先来后到丢掉。一排 chip 可以换行,几十个词也只占几行。
     *
     * **只记普通搜索,不记助理。** 助理的上下文按 DESIGN 3.3 只含本次意图,把提问攒成一份
     * 可点的清单,等于给它做了一份会话历史 —— 那正是那条约束要避免的东西。
     *
     * 用换行拼成一个字符串存,不是 `stringSetPreferencesKey`:Set 不保序,而这份清单的
     * 全部意义就在顺序(最近的在最上面)。搜索词本身不可能含换行(输入框是单行)。
     */
    val searchHistory: Flow<List<String>> = store.data.map { p ->
        p[KEY_SEARCH_HISTORY].orEmpty().split('\n').filter { it.isNotEmpty() }
    }

    suspend fun addSearchHistory(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        store.edit { p ->
            val previous = p[KEY_SEARCH_HISTORY].orEmpty().split('\n').filter { it.isNotEmpty() }
            // 搜过的词再搜一次是往上提,不是多一条。
            val merged = listOf(trimmed) + previous.filterNot { it == trimmed }
            p[KEY_SEARCH_HISTORY] = merged.joinToString("\n")
        }
    }

    suspend fun clearSearchHistory() {
        store.edit { p -> p.remove(KEY_SEARCH_HISTORY) }
    }

    suspend fun removeSearchHistory(query: String) {
        store.edit { p ->
            val remaining = p[KEY_SEARCH_HISTORY].orEmpty()
                .split('\n')
                .filter { it.isNotEmpty() && it != query }
            if (remaining.isEmpty()) p.remove(KEY_SEARCH_HISTORY) else p[KEY_SEARCH_HISTORY] = remaining.joinToString("\n")
        }
    }

    /** 定时白名单设置、临时退出与手动开启截止时间戳，见 [NightModePrefs]。 */
    val nightModePrefs: Flow<NightModePrefs> = store.data.map { p -> readNightModePrefs(p) }

    private fun readNightModePrefs(p: Preferences): NightModePrefs {
        val enabled = p[KEY_NIGHT_ENABLED] ?: false
        val overrideUntil = (p[KEY_NIGHT_OVERRIDE_UNTIL] ?: 0L).coerceAtLeast(0L)
        val manualUntil = (p[KEY_NIGHT_MANUAL_UNTIL] ?: 0L).coerceAtLeast(0L)
        val storedManualRuleId = p[KEY_SCHEDULE_MODE_MANUAL_RULE_ID]?.takeIf { it.isNotBlank() }

        val rawRules = p[KEY_SCHEDULE_MODE_RULES]
        if (rawRules != null) {
            return NightModePrefs(
                enabled = enabled,
                rules = decodeScheduleRules(rawRules),
                overrideUntilEpochMillis = overrideUntil,
                manualRuleId = storedManualRuleId,
                manualUntilEpochMillis = manualUntil,
            )
        }

        val hasLegacy = p.contains(KEY_NIGHT_ENABLED) ||
            p.contains(KEY_NIGHT_START_MINUTE) ||
            p.contains(KEY_NIGHT_END_MINUTE) ||
            p.contains(KEY_NIGHT_ALLOWED_UPS) ||
            p.contains(KEY_NIGHT_OVERRIDE_UNTIL) ||
            p.contains(KEY_NIGHT_MANUAL_UNTIL)

        if (!hasLegacy) {
            return NightModePrefs()
        }

        val migratedRule = ScheduleRule(
            id = DEFAULT_SCHEDULE_RULE_ID,
            name = DEFAULT_LEGACY_RULE_NAME,
            enabled = true,
            startMinuteOfDay = (p[KEY_NIGHT_START_MINUTE] ?: DEFAULT_NIGHT_START_MINUTE)
                .coerceIn(0, MINUTES_PER_DAY - 1),
            endMinuteOfDay = (p[KEY_NIGHT_END_MINUTE] ?: DEFAULT_NIGHT_END_MINUTE)
                .coerceIn(0, MINUTES_PER_DAY - 1),
            daysOfWeek = emptySet(),
            allowedUps = decodeNightUps(p[KEY_NIGHT_ALLOWED_UPS]),
        )
        return NightModePrefs(
            enabled = enabled,
            rules = listOf(migratedRule),
            overrideUntilEpochMillis = overrideUntil,
            manualRuleId = storedManualRuleId ?: if (manualUntil > 0L) DEFAULT_SCHEDULE_RULE_ID else null,
            manualUntilEpochMillis = manualUntil,
        )
    }

    suspend fun setNightModeEnabled(enabled: Boolean) {
        store.edit { p ->
            p[KEY_NIGHT_ENABLED] = enabled
            if (!enabled) p[KEY_NIGHT_OVERRIDE_UNTIL] = 0L
        }
    }

    suspend fun upsertScheduleRule(
        rule: ScheduleRule,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        store.edit { p ->
            val current = readNightModePrefs(p)
            val normalized = rule.normalized().copy(
                allowedUps = rule.allowedUps
                    .distinctBy { it.mid }
                    .map { it.copy(faceUrl = it.faceUrl.toHttpsUrl()) },
            )
            val idx = current.rules.indexOfFirst { it.id == normalized.id }
            val nextRules = if (idx >= 0) {
                current.rules.toMutableList().apply { set(idx, normalized) }
            } else {
                current.rules + normalized
            }
            p[KEY_SCHEDULE_MODE_RULES] = encodeScheduleRules(nextRules)
            val manualUntil = p[KEY_NIGHT_MANUAL_UNTIL] ?: 0L
            if (manualUntil > nowEpochMillis && current.manualRuleId == normalized.id) {
                p[KEY_NIGHT_MANUAL_UNTIL] = computeManualRuleEndEpochMillis(normalized, nowEpochMillis)
            }
        }
    }

    suspend fun setScheduleRuleEnabled(ruleId: String, enabled: Boolean) {
        store.edit { p ->
            val current = readNightModePrefs(p)
            val nextRules = current.rules.map { if (it.id == ruleId) it.copy(enabled = enabled) else it }
            p[KEY_SCHEDULE_MODE_RULES] = encodeScheduleRules(nextRules)
        }
    }

    suspend fun deleteScheduleRule(ruleId: String) {
        store.edit { p ->
            val current = readNightModePrefs(p)
            val nextRules = current.rules.filterNot { it.id == ruleId }
            p[KEY_SCHEDULE_MODE_RULES] = encodeScheduleRules(nextRules)
            if (current.manualRuleId == ruleId) {
                p[KEY_NIGHT_MANUAL_UNTIL] = 0L
                p.remove(KEY_SCHEDULE_MODE_MANUAL_RULE_ID)
            }
        }
    }

    suspend fun setNightModeOverrideUntil(epochMillis: Long) {
        store.edit { p ->
            val clamped = epochMillis.coerceAtLeast(0L)
            p[KEY_NIGHT_OVERRIDE_UNTIL] = clamped
            if (clamped > 0L) {
                p[KEY_NIGHT_MANUAL_UNTIL] = 0L
                p.remove(KEY_SCHEDULE_MODE_MANUAL_RULE_ID)
            }
        }
    }

    suspend fun engageNightModeManually(
        ruleId: String? = null,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        store.edit { p ->
            val current = readNightModePrefs(p)
            val targetRule = current.ruleById(ruleId) ?: current.rules.firstOrNull() ?: return@edit
            p[KEY_SCHEDULE_MODE_MANUAL_RULE_ID] = targetRule.id
            p[KEY_NIGHT_MANUAL_UNTIL] = computeManualRuleEndEpochMillis(targetRule, nowEpochMillis)
            p[KEY_NIGHT_OVERRIDE_UNTIL] = 0L
        }
    }

    suspend fun exitNightModeTemporarily(nowEpochMillis: Long = System.currentTimeMillis()) {
        store.edit { p ->
            val current = readNightModePrefs(p)
            p[KEY_NIGHT_MANUAL_UNTIL] = 0L
            p.remove(KEY_SCHEDULE_MODE_MANUAL_RULE_ID)
            if (current.enabled) {
                val endEpoch = computeTempExitUntilEpochMillis(current, nowEpochMillis)
                if (endEpoch != null) {
                    p[KEY_NIGHT_OVERRIDE_UNTIL] = endEpoch
                }
            }
        }
    }

    suspend fun clearNightModeManualUntil() {
        store.edit { p ->
            p[KEY_NIGHT_MANUAL_UNTIL] = 0L
            p.remove(KEY_SCHEDULE_MODE_MANUAL_RULE_ID)
        }
    }

    companion object {
        private val KEY_SEARCH_HISTORY = stringPreferencesKey("search_history")
        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_PURE_BLACK = booleanPreferencesKey("theme_pure_black")
        private val KEY_THEME_PALETTE = stringPreferencesKey("theme_palette")
        private val KEY_START_TAB = stringPreferencesKey("start_tab")
        private val KEY_SEARCH_LANDING = booleanPreferencesKey("search_landing")
        private val KEY_PREDICTIVE_BACK = booleanPreferencesKey("predictive_back")
        private val KEY_VIDEO_GRID_COLUMNS = intPreferencesKey("video_grid_columns")
        private val KEY_COMPACT_TWO_COLUMN_GRID = booleanPreferencesKey("compact_two_column_grid")
        private val KEY_MOTION_STYLE = stringPreferencesKey("theme_motion_style")
        private val KEY_SESSDATA = stringPreferencesKey("sessdata")
        private val KEY_BILI_JCT = stringPreferencesKey("bili_jct")
        private val KEY_DEDE_USER_ID = stringPreferencesKey("dede_user_id")
        private val KEY_DEDE_CK_MD5 = stringPreferencesKey("dede_user_id_ck_md5")

        /**
         * TV/HD 扫码返回的 `token_info.refresh_token`,app 端 OAuth 那一套的刷新口令。
         *
         * **存而不用**,和 PiliPlus 一样(`LoginAccount.refresh` 全仓库没有读取点)——
         * app 端没有已知可用的"用旧 token 换新 token"接口,过期就重新扫码
         * (notes/auth-model.md §7)。留着是因为将来真出现了刷新接口时它是必需的输入,
         * 丢了就只能让用户重登。它**不是** ac_time_value,不要拿它去调网页端
         * `cookie/refresh` —— 那正是被删掉那条路犯的错。
         */
        private val KEY_APP_REFRESH_TOKEN = stringPreferencesKey("refresh_token")

        private val KEY_ACCESS_KEY = stringPreferencesKey("access_key")

        private val KEY_AUTO_NEXT = booleanPreferencesKey("playback_auto_next")
        private val KEY_END_MODE = stringPreferencesKey("playback_end_mode")
        private val KEY_QUEUE_ORDER = stringPreferencesKey("playback_queue_order")
        private val KEY_SHUFFLED = booleanPreferencesKey("playback_shuffled")
        private val KEY_DESKTOP_VOLUME = floatPreferencesKey("desktop_volume")
        private val KEY_DESKTOP_MUTED = booleanPreferencesKey("desktop_muted")
        private val KEY_AUDIO_NORMALIZATION = stringPreferencesKey("player_audio_normalization")
        private val KEY_AUDIO_DENOISE = booleanPreferencesKey("player_audio_denoise")

        private val KEY_LLM_BASE_URL = stringPreferencesKey("llm_base_url")
        private val KEY_LLM_API_KEY = stringPreferencesKey("llm_api_key")
        private val KEY_LLM_MODEL = stringPreferencesKey("llm_model")

        /** 任务简单,用最便宜档即可(DESIGN 3.1)。 */
        /**
         * 默认指向 DeepSeek:填个 key 就能用,不必先去查地址长什么样。改成别的服务只要
         * 换掉这两项,协议是 OpenAI 兼容的那一套。
         */
        const val DEFAULT_LLM_BASE_URL = "https://api.deepseek.com/v1"
        const val DEFAULT_LLM_MODEL = "deepseek-v4-flash"

        private val KEY_PREFERRED_CODEC = stringPreferencesKey("player_preferred_codec")
        private val KEY_DEFAULT_QUALITY = intPreferencesKey("player_default_quality")
        private val KEY_DEFAULT_AUDIO = intPreferencesKey("player_default_audio")
        private val KEY_DEFAULT_AUDIO_METERED = intPreferencesKey("player_default_audio_metered")
        private val KEY_DEFAULT_LIVE_QUALITY = intPreferencesKey("player_default_live_quality")
        private val KEY_DEFAULT_LIVE_QUALITY_METERED = intPreferencesKey("player_default_live_quality_metered")
        private val KEY_PLAYER_PICK_UPDATES_DEFAULT = booleanPreferencesKey("player_pick_updates_default")
        private val KEY_DEFAULT_QUALITY_METERED = intPreferencesKey("player_default_quality_metered")

        /**
         * WiFi 的出厂值:1080P60。**全 app 只有这一处定义默认画质**(计费网络那一档见
         * [DEFAULT_QUALITY_METERED]),`VideoRepository` 那边不再另有一个。
         *
         * 片源没有这一档时 [dev.bilby.player.resolveQuality] 会退到不高于它的最高一档,
         * 所以设了也不会取流失败。
         */
        const val DEFAULT_QUALITY = 116

        /** 计费网络的出厂值:720P。比 WiFi 低一截,但仍然是能好好看的画质。 */
        const val DEFAULT_QUALITY_METERED = 64

        /** WiFi 的默认音质:最高(有无损放无损,其次杜比),和加这一项之前的行为一致。 */
        const val DEFAULT_AUDIO_QUALITY = AUDIO_QUALITY_BEST

        /** 计费网络的默认音质:132K。无损一分钟十几 MB,这一档存在的理由就是省流量。 */
        const val DEFAULT_AUDIO_QUALITY_METERED = 30232

        /** WiFi 的默认直播画质:原画。直播服务端在没有该档时自动退档。 */
        const val DEFAULT_LIVE_QUALITY = 10000

        /** 计费网络的默认直播画质:超清。 */
        const val DEFAULT_LIVE_QUALITY_METERED = 250

        /**
         * 设置页能选的档。**是一张固定表,不是某条视频的 accept_quality** —— 这里设的是
         * "默认想要哪一档",而每条视频真有哪几档要取流才知道;片源没有时
         * [dev.bilby.player.resolveQuality] 会就近退档。
         *
         * 不列 8K、HDR、杜比:那几档只在极少数片源上存在,摆在默认值里等于让人设一个几乎
         * 永远退档的值。
         */
        val QUALITY_OPTIONS = listOf(120, 116, 112, 80, 64, 32, 16)

        /** 直播默认画质可选档位:原画、蓝光、超清、高清、流畅。 */
        val LIVE_QUALITY_OPTIONS = listOf(10000, 400, 250, 150, 80)

        private val KEY_DOUBLE_TAP_SEEK = booleanPreferencesKey("player_double_tap_seek")
        private val KEY_LONG_PRESS_SPEED = booleanPreferencesKey("player_long_press_speed")
        private val KEY_LONG_PRESS_SPEED_DIAL = booleanPreferencesKey("player_long_press_speed_dial")
        // 沿用 v0.18.1 已发布的键名,升级时不丢用户已选的默认长按倍速。
        private val KEY_DEFAULT_HOLD_SPEED = floatPreferencesKey("player_fast_forward_speed")
        private val KEY_LEGACY_HOLD_SPEED = floatPreferencesKey("player_default_hold_speed")
        private val KEY_SWIPE_SEEK = booleanPreferencesKey("player_swipe_seek")
        private val KEY_SWIPE_BRIGHTNESS_VOLUME = booleanPreferencesKey("player_swipe_brightness_volume")
        private val KEY_PBP_OUTRO_COMPLETION = booleanPreferencesKey("player_pbp_outro_completion")
        private val KEY_PLAYER_LAYOUT_JSON = stringPreferencesKey("player_layout_json")
        private val KEY_NAVIGATION_PREFS_JSON = stringPreferencesKey("navigation_prefs_json")

        const val DEFAULT_HOLD_SPEED = 2.5f
        val HOLD_SPEED_OPTIONS = listOf(1.5f, 2f, 2.5f, 3f, 3.5f)

        private val KEY_IGNORED_UPDATE = stringPreferencesKey("ignored_update_version")

        private val KEY_OFFLINE_CONCURRENCY = intPreferencesKey("offline_concurrency")

        /** 默认仍是一条一条下,和加这个设置之前的行为一样。 */
        const val DEFAULT_OFFLINE_CONCURRENCY = 1

        /** 上限。理由和档位清单一起写在 [OFFLINE_CONCURRENCY_OPTIONS] 上。 */
        const val MAX_OFFLINE_CONCURRENCY = 3

        /**
         * 可选并发度。**上限是 3 不是"随便填"**:再往上,瓶颈从带宽换成风控 —— 每条都要先打
         * 一次 playurl,同时打十次是那个接口最不该出现的形状。三条已经足够把家用带宽吃满。
         */
        val OFFLINE_CONCURRENCY_OPTIONS = listOf(1, 2, 3)

        private val KEY_SB_ENABLED = booleanPreferencesKey("sponsorblock_enabled")
        private val KEY_SB_CATEGORIES = stringSetPreferencesKey("sponsorblock_categories")
        private val KEY_SB_SERVER = stringPreferencesKey("sponsorblock_server")

        private val KEY_SUBTITLE_LAN = stringPreferencesKey("subtitle_lan")
        private val KEY_SUBTITLE_FONT_SCALE = floatPreferencesKey("subtitle_font_scale")
        private val KEY_SUBTITLE_BG_ALPHA = floatPreferencesKey("subtitle_bg_alpha")
        private val KEY_SUBTITLE_BOTTOM_OFFSET = intPreferencesKey("subtitle_bottom_offset_dp")
        private val KEY_SUBTITLE_BILINGUAL_STYLE = booleanPreferencesKey("subtitle_bilingual_style")
        private val KEY_DANMAKU_ENABLED = booleanPreferencesKey("danmaku_enabled")
        private val KEY_DANMAKU_OPACITY = floatPreferencesKey("danmaku_opacity")
        private val KEY_DANMAKU_SCROLL_SHOW_AREA = floatPreferencesKey("danmaku_scroll_show_area")
        private val KEY_DANMAKU_DENSITY = stringPreferencesKey("danmaku_density")
        private val KEY_DANMAKU_FRAME_RATE = stringPreferencesKey("danmaku_frame_rate")
        private val KEY_DANMAKU_IN_PIP = booleanPreferencesKey("danmaku_in_pip")
        private val KEY_DANMAKU_FONT_SCALE = floatPreferencesKey("danmaku_font_scale")
        private val KEY_DANMAKU_PAUSE_ON_EDIT = booleanPreferencesKey("danmaku_pause_on_edit")
        private val KEY_EXCLUDED_FEED_MIDS = stringSetPreferencesKey("excluded_feed_mids")
        private val KEY_CONTENT_FILTER_JSON = stringPreferencesKey("content_filter_json")

        private val KEY_DANMAKUS_ARCHIVE = booleanPreferencesKey("danmakus_archive_enabled")

        private val KEY_NIGHT_ENABLED = booleanPreferencesKey("night_mode_enabled")
        private val KEY_NIGHT_START_MINUTE = intPreferencesKey("night_mode_start_minute")
        private val KEY_NIGHT_END_MINUTE = intPreferencesKey("night_mode_end_minute")
        private val KEY_NIGHT_ALLOWED_UPS = stringPreferencesKey("night_mode_allowed_ups")
        private val KEY_NIGHT_OVERRIDE_UNTIL = longPreferencesKey("night_mode_override_until")
        private val KEY_NIGHT_MANUAL_UNTIL = longPreferencesKey("night_mode_manual_until_epoch_ms")
        private val KEY_SCHEDULE_MODE_RULES = stringPreferencesKey("schedule_mode_rules")
        private val KEY_SCHEDULE_MODE_MANUAL_RULE_ID = stringPreferencesKey("schedule_mode_manual_rule_id")

        /** 见 [excludedFeedMids]。 */
        const val EXCLUDED_SEPARATOR = '|'

        const val DEFAULT_DANMAKU_OPACITY = 1f

        /**
         * 滚动弹幕从画面顶部起占 75%,底下 25% 不铺。铺得够满,同时给画面底部留一条不被滚动
         * 弹幕糊住的带。界面上给 25/50/75/100 四档,存的是比例本身,加减档位不会让旧值错位。
         */
        const val DEFAULT_DANMAKU_SCROLL_SHOW_AREA = 0.75f
        const val DANMAKU_FONT_SCALE_MIN = 0.5f
        const val DANMAKU_FONT_SCALE_MAX = 2f

        /** 认不出来的值(降级、手改、将来删档)一律回到默认档,不抛异常。 */
        private fun danmakuDensityOf(name: String?): DanmakuDensity =
            DanmakuDensity.entries.firstOrNull { it.name == name } ?: DanmakuDensity.STANDARD

        private fun danmakuFrameRateOf(name: String?): DanmakuFrameRateCap =
            DanmakuFrameRateCap.entries.firstOrNull { it.name == name } ?: DanmakuFrameRateCap.DISPLAY

        const val DEFAULT_SB_SERVER = "https://bsb.prts.cc"

        private val RETIRED_SB_SERVERS = setOf(
            "https://www.bsbsb.top",
            "https://bsbsb.top",
            "http://www.bsbsb.top",
            "http://bsbsb.top",
        )

        /**
         * 旧版本只要改过 SponsorBlock 开关或分类，就会把当时的默认地址一起写进 DataStore。
         * 原默认服 `bsbsb.top` 停服后，读取时将已退役的旧默认域名自动迁移到新默认地址，
         * 用户自行配置的其他第三方或自建服务器地址保持不动。
         */
        internal fun resolveSponsorBlockServer(stored: String?): String {
            val trimmed = stored?.trim().orEmpty()
            if (trimmed.isEmpty()) return DEFAULT_SB_SERVER
            val normalized = trimmed.trimEnd('/').lowercase()
            return if (normalized in RETIRED_SB_SERVERS) DEFAULT_SB_SERVER else trimmed
        }

        /**
         * 默认跳过哪些类别。只含"跳过整段不会丢内容"的四类,和 BSponsorBlock 浏览器扩展的
         * 默认一致。离题闲聊(filler)故意不默认开:它按提交者的口味划,激进,漏掉正片的
         * 代价比多看半分钟大。
         */
        val DEFAULT_SB_CATEGORIES = setOf("sponsor", "selfpromo", "interaction", "intro", "outro")

        private val ALL_CREDENTIAL_KEYS = listOf(
            KEY_SESSDATA, KEY_BILI_JCT, KEY_DEDE_USER_ID, KEY_DEDE_CK_MD5,
            KEY_APP_REFRESH_TOKEN, KEY_ACCESS_KEY,
        )
    }
}

/** 排除名单里的一位。名字是排除那一刻记下的,不回头核对 —— 改名了也还是同一个人。 */
data class ExcludedUp(val mid: Long, val name: String)

/** `mid|名字` 里的 mid。旧格式(只有数字)照样认得,升级不用迁移。 */
private fun String.toExcludedMid(): Long? =
    substringBefore(SettingsStore.EXCLUDED_SEPARATOR).toLongOrNull()

data class Credentials(
    val sessdata: String = "",
    val biliJct: String = "",
    val dedeUserId: String = "",
    val dedeUserIdCkMd5: String = "",
    /** TV/HD 扫码返回的 app 端 OAuth refresh_token。存而不用,见 SettingsStore 里的说明。 */
    val appRefreshToken: String = "",
    val accessKey: String = "",
) {
    val isLoggedIn: Boolean get() = sessdata.isNotEmpty() && dedeUserId.isNotEmpty()
}

/**
 * 一条内容播完之后的自动行为:
 * - [Pause]:停在末尾(看视频只想看这一条时用)。
 * - [Continue]:接着放下一 P 或队列里的下一条;整份有限队列走完即停(DESIGN 2.4b,不从推荐池续接)。
 * - [RepeatOne]:回到本条(本 P)开头再放一遍(洗脑循环)。
 *
 * 手动的上一条/下一条(界面按钮、通知栏、媒体键)不受它影响 —— 那些是用户当场表达的意思。
 */
enum class PlayEndMode(val key: String) {
    Pause("pause"),
    Continue("continue"),
    RepeatOne("repeat_one"),
    ;

    fun next(): PlayEndMode = when (this) {
        Pause -> Continue
        Continue -> RepeatOne
        RepeatOne -> Pause
    }

    companion object {
        fun fromPrefs(modeKey: String?, legacyAutoNext: Boolean? = null): PlayEndMode =
            entries.firstOrNull { it.key == modeKey }
                ?: if (legacyAutoNext == false) Pause else Continue
    }
}

/**
 * 队列条目的播放顺序。列表本身始终按来源自然顺序摆,只改上一条/下一条与自动连播走的次序;
 * 单条视频内的分 P 始终按 P1 → P2 走,不受这里影响。
 */
enum class QueueOrder(val key: String) {
    Forward("forward"),
    Reverse("reverse"),
    Shuffle("shuffle"),
    ;

    fun next(): QueueOrder = when (this) {
        Forward -> Reverse
        Reverse -> Shuffle
        Shuffle -> Forward
    }

    companion object {
        fun fromPrefs(orderKey: String?, legacyShuffled: Boolean? = null): QueueOrder =
            entries.firstOrNull { it.key == orderKey }
                ?: if (legacyShuffled == true) Shuffle else Forward
    }
}

/**
 * [endMode] 只管**自动**前进:一条播完了是停下、接着放队列里的下一条,还是单条循环。手动的下一条
 * (界面按钮、通知栏、耳机线控双击)不受它影响 —— 那些是用户当场表达的意思,没有理由被一个设置挡住。
 *
 * 默认连播。DESIGN 1.3 原先把"自动连播"整条列进永不实现清单,那一条已经作废(见该处),现在的
 * 边界只剩 2.4b 那句:**禁止从推荐池续接队列**。队列的内容来自合集、UP 投稿或稍后再看,都是
 * 有限且能穷尽的集合,播完即停 —— 这与"放完一条自动放下一条"是两件事,前者是产品约束,后者
 * 是听感偏好。
 */
data class PlaybackPrefs(
    val endMode: PlayEndMode = PlayEndMode.Continue,
    val order: QueueOrder = QueueOrder.Forward,
) {
    val autoNext: Boolean get() = endMode == PlayEndMode.Continue
    val shuffled: Boolean get() = order == QueueOrder.Shuffle
}

data class DesktopAudioPrefs(
    val volume: Float = 1f,
    val muted: Boolean = false,
)

/** 响度规格化档位：关闭、标准（EBU R128 跨视频均衡）、动态稳定（EBU R128 叠加实时 DRC）。 */
enum class AudioNormalizationMode(val key: String) {
    Off("off"),
    Standard("standard"),
    Dynamic("dynamic"),
    ;

    companion object {
        fun fromKey(key: String?): AudioNormalizationMode =
            entries.firstOrNull { it.key == key } ?: Off
    }
}

/** 播放设置面板中的持久化音频增强配置。 */
data class AudioEnhancePrefs(
    val normalization: AudioNormalizationMode = AudioNormalizationMode.Off,
    val denoise: Boolean = false,
)

interface AudioEnhancePrefsEditor {
    fun setNormalization(mode: AudioNormalizationMode)
    fun setDenoise(enabled: Boolean)
}

class StoredAudioEnhancePrefsEditor(
    private val settings: SettingsStore,
    private val scope: kotlinx.coroutines.CoroutineScope,
) : AudioEnhancePrefsEditor {
    override fun setNormalization(mode: AudioNormalizationMode) {
        scope.launch { settings.saveAudioNormalization(mode) }
    }

    override fun setDenoise(enabled: Boolean) {
        scope.launch { settings.saveAudioDenoise(enabled) }
    }
}

/** 可拖宽的侧栏。[widthDp] 为 null 是从没拖过,宽度由界面取默认值。 */
data class SideSheetPrefs(val open: Boolean = false, val widthDp: Float? = null)

/** 哪一页的侧栏。[key] 进偏好的键名,改了等于把所有人的设置清掉。 */
enum class SidePanelId(val key: String) {
    SpaceDynamics("space_dynamics"),
    SearchAgent("search_agent"),
    VideoTabs("video_tabs"),
    LiveChat("live_chat"),
}

/**
 * 编解码偏好。选的是"取流时优先要哪一条",不是"用什么解码器" ——
 * Media3 只要某个编码有硬解就会用硬解,真正的杠杆在选流(见 `player/DeviceCodecs`)。
 *
 * [Auto] 是默认值,照抄 PiliPlus 的 `[AVC, AV1]`(它不含 HEVC)。选定某一种时把它排在
 * 最前,后面仍然跟着兜底顺序 —— 不然遇到只发了另一种编码的视频会直接没流可播。
 */
enum class CodecPreference(val key: String, val label: String, val codecIds: List<Int>) {
    Auto("auto", "自动", DEFAULT_PREFERRED_CODECS),
    Avc("avc", "AVC / H.264", listOf(VideoCodecId.AVC, VideoCodecId.AV1, VideoCodecId.HEVC)),
    Hevc("hevc", "HEVC / H.265", listOf(VideoCodecId.HEVC, VideoCodecId.AVC, VideoCodecId.AV1)),
    Av1("av1", "AV1", listOf(VideoCodecId.AV1, VideoCodecId.AVC, VideoCodecId.HEVC)),
    ;

    companion object {
        fun fromKey(key: String?): CodecPreference = entries.firstOrNull { it.key == key } ?: Auto
    }
}

data class PlayerPrefs(
    val codec: CodecPreference = CodecPreference.Auto,
    /** 不计费网络(通常就是 WiFi)下的默认画质。 */
    val defaultQualityWifi: Int = SettingsStore.DEFAULT_QUALITY,
    /** 计费网络下的默认画质。默认比 WiFi 低一截 —— 这一档存在的理由就是省流量。 */
    val defaultQualityMetered: Int = SettingsStore.DEFAULT_QUALITY_METERED,
    /** 不计费网络下的默认音质,音质 id 或 [AUDIO_QUALITY_BEST]。 */
    val defaultAudioWifi: Int = SettingsStore.DEFAULT_AUDIO_QUALITY,
    val defaultAudioMetered: Int = SettingsStore.DEFAULT_AUDIO_QUALITY_METERED,
    /** 不计费网络下的默认直播画质。 */
    val defaultLiveQualityWifi: Int = SettingsStore.DEFAULT_LIVE_QUALITY,
    /** 计费网络下的默认直播画质。 */
    val defaultLiveQualityMetered: Int = SettingsStore.DEFAULT_LIVE_QUALITY_METERED,
    /**
     * 播放页里切画质、音质时,顺带改掉设置里当前网络那一档的默认值。**默认关**:在一条恰好有
     * 1080P+ 的视频上切了一下,不该连带改掉以后所有视频的默认档。PiliPlus 默认是开的,另有
     * 一个「临时播放配置」开关关掉它;这里反过来,默认只管这一次。
     */
    val playerPickUpdatesDefault: Boolean = false,
    val doubleTapSeek: Boolean = true,
    val longPressSpeed: Boolean = true,
    val longPressSpeedDial: Boolean = true,
    val defaultHoldSpeed: Float = SettingsStore.DEFAULT_HOLD_SPEED,
    val swipeSeek: Boolean = true,
    val swipeBrightnessVolume: Boolean = true,
    /**
     * 按热度曲线识别低留存片尾(如演职员表)并提前记为已看完。关闭后完全不请求 `bvc.bilivideo.com/pbp/data`,
     * 完播阈值恒取固定容差(见 [dev.bilby.player.finishedThresholdMillis])。
     */
    val pbpOutroCompletion: Boolean = true,
    val layout: PlayerLayoutPrefs = PlayerLayoutPrefs.Default,
) {
    fun defaultAudioOn(metered: Boolean): Int = if (metered) defaultAudioMetered else defaultAudioWifi

    /**
     * 这一次该用哪一档。**判据是计不计费而不是"是不是 WiFi"** —— 要省的是流量:手机热点和
     * 按量计费的 WiFi 都该走省的那一档,而它们在 `TRANSPORT_WIFI` 眼里都是 WiFi。
     * 界面上仍叫「WiFi」和「计费网络」,那是这两种情况的常见名字。
     */
    fun defaultQualityOn(metered: Boolean): Int =
        if (metered) defaultQualityMetered else defaultQualityWifi

    fun defaultLiveQualityOn(metered: Boolean): Int =
        if (metered) defaultLiveQualityMetered else defaultLiveQualityWifi
}

/** 明暗。三档互斥;纯黑是深色之下的另一个开关,不是第四档,见 [AppearancePrefs.pureBlack]。 */
enum class ThemeMode { System, Light, Dark }

/** 冷启动时默认落到哪一栏:订阅、搜索或我的。默认保持 [Feed]。 */
enum class StartTab { Feed, Search, Profile }

/**
 * 界面动效程度。未在偏好里显式存储时，按平台直接落到对应默认档：
 * Windows / 桌面端默认 [Standard]，Android 默认 [Expressive]。
 */
enum class MotionStyle {
    Reduced,
    Standard,
    Expressive,
    ;

    companion object {
        fun defaultFor(usesStandardMotion: Boolean = platformUsesStandardMotion): MotionStyle =
            if (usesStandardMotion) Standard else Expressive

        fun fromPrefs(name: String?, usesStandardMotion: Boolean = platformUsesStandardMotion): MotionStyle =
            entries.firstOrNull { it.name == name } ?: defaultFor(usesStandardMotion)
    }
}

data class AppearancePrefs(
    val mode: ThemeMode = ThemeMode.System,
    /**
     * 深色时页面底色压到纯黑。只作用于深色(包括跟随系统时的夜间),浅色下没有意义。
     * 做成开关而不是第四档:它和"什么时候深色"是两件事,做成一档的话"跟随系统 + 纯黑"
     * 就选不出来。
     */
    val pureBlack: Boolean = false,
    /**
     * 配色来源:[DYNAMIC] 是系统按壁纸取色(Android 12+),其余是内置配色的名字
     * (`dev.bilby.ui.theme.ThemePalette`)。存名字而不是序号:以后增删内置色不会让已存的选择
     * 指到别的颜色上。
     */
    val palette: String = DYNAMIC,
    val startTab: StartTab = StartTab.Feed,
    val searchLanding: Boolean = true,
    val predictiveBack: Boolean = true,
    val videoGridColumns: Int = DEFAULT_VIDEO_GRID_COLUMNS,
    /** 窄屏下视频列表是否使用双列卡片（默认 false，保持左图右文单列）。 */
    val compactTwoColumnGrid: Boolean = false,
    val motionStyle: MotionStyle = MotionStyle.defaultFor(),
) {
    companion object {
        const val DYNAMIC = "dynamic"
        const val DEFAULT_VIDEO_GRID_COLUMNS = 5
        const val MIN_VIDEO_GRID_COLUMNS = 3
        const val MAX_VIDEO_GRID_COLUMNS = 7
        val VIDEO_GRID_COLUMN_OPTIONS = listOf(3, 4, 5, 6, 7)
    }
}

data class SponsorBlockPrefs(
    val enabled: Boolean = true,
    val categories: Set<String> = SettingsStore.DEFAULT_SB_CATEGORIES,
    val serverUrl: String = SettingsStore.DEFAULT_SB_SERVER,
)

/** 字幕轨与外观样式偏好。空 [lan] 是关(默认值),非空时是语言代码(如 `ai-zh`)。 */
data class SubtitlePrefs(
    val lan: String = "",
    val fontScale: Float = DEFAULT_FONT_SCALE,
    val backgroundAlpha: Float = DEFAULT_BG_ALPHA,
    val bottomOffsetDp: Int = DEFAULT_BOTTOM_OFFSET_DP,
    val bilingualSecondaryStyle: Boolean = true,
) {
    companion object {
        const val DEFAULT_FONT_SCALE = 1f
        const val MIN_FONT_SCALE = 0.75f
        const val MAX_FONT_SCALE = 1.6f
        const val DEFAULT_BG_ALPHA = 0.55f
        const val MIN_BG_ALPHA = 0f
        const val MAX_BG_ALPHA = 0.9f
        const val DEFAULT_BOTTOM_OFFSET_DP = 0
        const val MIN_BOTTOM_OFFSET_DP = 0
        const val MAX_BOTTOM_OFFSET_DP = 80
    }
}

interface SubtitlePrefsEditor {
    fun setFontScale(scale: Float)
    fun setBackgroundAlpha(alpha: Float)
    fun setBottomOffsetDp(offsetDp: Int)
    fun setBilingualSecondaryStyle(enabled: Boolean)
    fun resetStyle()
}

class StoredSubtitlePrefsEditor(
    private val settings: SettingsStore,
    private val scope: kotlinx.coroutines.CoroutineScope,
) : SubtitlePrefsEditor {
    override fun setFontScale(scale: Float) {
        scope.launch { settings.saveSubtitleFontScale(scale) }
    }

    override fun setBackgroundAlpha(alpha: Float) {
        scope.launch { settings.saveSubtitleBackgroundAlpha(alpha) }
    }

    override fun setBottomOffsetDp(offsetDp: Int) {
        scope.launch { settings.saveSubtitleBottomOffsetDp(offsetDp) }
    }

    override fun setBilingualSecondaryStyle(enabled: Boolean) {
        scope.launch { settings.saveSubtitleBilingualStyle(enabled) }
    }

    override fun resetStyle() {
        scope.launch { settings.resetSubtitleStyle() }
    }
}

/**
 * 弹幕设置。[scrollShowArea] 是**滚动与顶部**弹幕能占画面高度的比例(界面上的 25/50/75/100%
 * 四档),底部弹幕不受它约束;[density] 决定用哪个调度器排布;[frameRateCap] 是弹幕层自己的
 * 绘制上限,和视频解码帧率无关。
 */
data class DanmakuPrefs(
    val enabled: Boolean = false,
    val opacity: Float = 1f,
    val scrollShowArea: Float = SettingsStore.DEFAULT_DANMAKU_SCROLL_SHOW_AREA,
    val density: DanmakuDensity = DanmakuDensity.STANDARD,
    val frameRateCap: DanmakuFrameRateCap = DanmakuFrameRateCap.DISPLAY,
    /**
     * 画中画小窗里画不画弹幕。**默认画**:小窗是边做别的事边看,弹幕正是那时候还想瞟一眼的
     * 东西;嫌挡画面的人在这里关。只在 [enabled] 为真时才有意义,总开关关着小窗里也不画。
     */
    val inPip: Boolean = true,
    /**
     * 字号倍数,乘在按播放器形态分好的那一档上(见 DanmakuFontSizeSp)。只存一个倍数,不分全屏
     * 与内嵌各存一份:形态之间的大小关系由分档给,人要调的只是"整体大一点还是小一点"。
     */
    val fontScale: Float = 1f,
    /** 打开或聚焦弹幕输入框时自动暂停点播视频，关闭或失焦后若由它暂停则恢复播放。 */
    val pauseOnEdit: Boolean = true,
)

data class LlmConfig(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && apiKey.isNotBlank() && model.isNotBlank()
}

/**
 * 补上省略的 scheme。不补的话 Ktor 会当成 http,而应用禁止明文,报出来的是
 * "CLEARTEXT communication not permitted" —— 这句话完全不提"你少写了 https://",
 * 用户只会以为是网络策略挡了他。
 *
 * 本机地址补 http:自建模型(ollama、LM Studio)监听的就是 http,补成 https 反而连不上。
 */
internal fun String.withScheme(): String {
    val value = trim()
    if (value.isEmpty() || value.contains("://")) return value
    val local = value.startsWith("localhost") || value.startsWith("127.0.0.1") || value.startsWith("10.0.2.2")
    return if (local) "http://$value" else "https://$value"
}

@Serializable
private data class WhitelistedUpDto(
    val mid: Long,
    val name: String,
    val faceUrl: String = "",
)

@Serializable
private data class WhitelistedFavFolderDto(
    val id: Long,
    val title: String,
    val coverUrl: String = "",
    val count: Int = 0,
)

@Serializable
private data class WhitelistedCollectedSeasonDto(
    val id: Long,
    val upMid: Long = 0L,
    val upName: String = "",
    val title: String,
    val coverUrl: String = "",
    val mediaCount: Int = 0,
    val isSeason: Boolean = true,
)

@Serializable
private data class ScheduleTimeSlotDto(
    val id: String,
    val label: String = "",
    val startMinuteOfDay: Int = DEFAULT_NIGHT_START_MINUTE,
    val endMinuteOfDay: Int = DEFAULT_NIGHT_END_MINUTE,
    val daysOfWeek: List<Int> = emptyList(),
)

@Serializable
private data class ScheduleRuleDto(
    val id: String,
    val name: String = "",
    val enabled: Boolean = true,
    val startMinuteOfDay: Int = DEFAULT_NIGHT_START_MINUTE,
    val endMinuteOfDay: Int = DEFAULT_NIGHT_END_MINUTE,
    val daysOfWeek: List<Int> = emptyList(),
    val timeSlots: List<ScheduleTimeSlotDto> = emptyList(),
    val allowedUps: List<WhitelistedUpDto> = emptyList(),
    val allowedFavFolders: List<WhitelistedFavFolderDto> = emptyList(),
    val allowedCollectedSeasons: List<WhitelistedCollectedSeasonDto> = emptyList(),
)

private val NightUpsJson = Json { ignoreUnknownKeys = true }
private val NightUpsSerializer = ListSerializer(WhitelistedUpDto.serializer())
private val ScheduleRulesJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
private val ScheduleRulesSerializer = ListSerializer(ScheduleRuleDto.serializer())
private val ContentFilterJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

private fun encodeContentFilterPrefs(prefs: ContentFilterPrefs): String =
    ContentFilterJson.encodeToString(ContentFilterPrefs.serializer(), prefs.sanitized())

private fun decodeContentFilterPrefs(raw: String?): ContentFilterPrefs {
    if (raw.isNullOrBlank()) return ContentFilterPrefs()
    return runCatching {
        ContentFilterJson.decodeFromString(ContentFilterPrefs.serializer(), raw).sanitized()
    }.onFailure {
        BiliLog.w("内容屏蔽规则解析失败: ${it.message}")
    }.getOrDefault(ContentFilterPrefs())
}

private fun decodeNightUps(raw: String?): List<WhitelistedUp> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        NightUpsJson.decodeFromString(NightUpsSerializer, raw)
            .distinctBy { it.mid }
            .map { WhitelistedUp(mid = it.mid, name = it.name, faceUrl = it.faceUrl.toHttpsUrl()) }
    }.onFailure {
        BiliLog.w("定时白名单旧版允许名单解析失败: ${it.message}")
    }.getOrDefault(emptyList())
}

private fun encodeScheduleRules(rules: List<ScheduleRule>): String =
    ScheduleRulesJson.encodeToString(
        ScheduleRulesSerializer,
        rules.map { rule ->
            val normalized = rule.normalized()
            ScheduleRuleDto(
                id = normalized.id,
                name = normalized.name,
                enabled = normalized.enabled,
                startMinuteOfDay = normalized.startMinuteOfDay,
                endMinuteOfDay = normalized.endMinuteOfDay,
                daysOfWeek = normalized.daysOfWeek.sorted(),
                timeSlots = normalized.timeSlots.map { slot ->
                    ScheduleTimeSlotDto(
                        id = slot.id,
                        label = slot.label,
                        startMinuteOfDay = slot.startMinuteOfDay,
                        endMinuteOfDay = slot.endMinuteOfDay,
                        daysOfWeek = slot.daysOfWeek.sorted(),
                    )
                },
                allowedUps = normalized.allowedUps.map {
                    WhitelistedUpDto(mid = it.mid, name = it.name, faceUrl = it.faceUrl.toHttpsUrl())
                },
                allowedFavFolders = normalized.allowedFavFolders.map {
                    WhitelistedFavFolderDto(
                        id = it.id,
                        title = it.title,
                        coverUrl = it.coverUrl.toHttpsUrl(),
                        count = it.count,
                    )
                },
                allowedCollectedSeasons = normalized.allowedCollectedSeasons.map {
                    WhitelistedCollectedSeasonDto(
                        id = it.id,
                        upMid = it.upMid,
                        upName = it.upName,
                        title = it.title,
                        coverUrl = it.coverUrl.toHttpsUrl(),
                        mediaCount = it.mediaCount,
                        isSeason = it.isSeason,
                    )
                },
            )
        },
    )

private fun decodeScheduleRules(raw: String?): List<ScheduleRule> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        ScheduleRulesJson.decodeFromString(ScheduleRulesSerializer, raw)
            .distinctBy { it.id }
            .map { dto ->
                ScheduleRule(
                    id = dto.id,
                    name = dto.name,
                    enabled = dto.enabled,
                    startMinuteOfDay = dto.startMinuteOfDay,
                    endMinuteOfDay = dto.endMinuteOfDay,
                    daysOfWeek = dto.daysOfWeek.toSet(),
                    timeSlots = dto.timeSlots.distinctBy { it.id }.map { slot ->
                        ScheduleTimeSlot(
                            id = slot.id,
                            label = slot.label,
                            startMinuteOfDay = slot.startMinuteOfDay,
                            endMinuteOfDay = slot.endMinuteOfDay,
                            daysOfWeek = slot.daysOfWeek.toSet(),
                        )
                    },
                    allowedUps = dto.allowedUps
                        .distinctBy { it.mid }
                        .map { WhitelistedUp(mid = it.mid, name = it.name, faceUrl = it.faceUrl.toHttpsUrl()) },
                    allowedFavFolders = dto.allowedFavFolders
                        .distinctBy { it.id }
                        .map {
                            WhitelistedFavFolder(
                                id = it.id,
                                title = it.title,
                                coverUrl = it.coverUrl.toHttpsUrl(),
                                count = it.count,
                            )
                        },
                    allowedCollectedSeasons = dto.allowedCollectedSeasons
                        .distinctBy { it.isSeason to it.id }
                        .map {
                            WhitelistedCollectedSeason(
                                id = it.id,
                                upMid = it.upMid,
                                upName = it.upName,
                                title = it.title,
                                coverUrl = it.coverUrl.toHttpsUrl(),
                                mediaCount = it.mediaCount,
                                isSeason = it.isSeason,
                            )
                        },
                ).normalized()
            }
    }.onFailure {
        BiliLog.w("定时白名单规则解析失败: ${it.message}")
    }.getOrDefault(emptyList())
}
