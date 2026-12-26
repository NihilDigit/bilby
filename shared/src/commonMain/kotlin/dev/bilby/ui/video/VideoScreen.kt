package dev.bilby.ui.video

import dev.bilby.ui.BackHandler
import dev.bilby.ui.DesktopIslandFrame
import dev.bilby.ui.DesktopIslandSurface
import dev.bilby.ui.LocalIsDesktopWindow
import dev.bilby.ui.LocalPlaybackHost
import dev.bilby.ui.LocalSystemActions
import dev.bilby.ui.LocalWindowCaption
import dev.bilby.ui.RegisterPlayerFullscreenExit
import dev.bilby.ui.rememberNotificationPermissionRequest
import dev.bilby.player.PlaybackCommand
import dev.bilby.player.PlayerHandle
import dev.bilby.player.PlayerListener
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import dev.bilby.stringResource
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import dev.bilby.BiliLog
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.PictureInPictureAlt
import dev.bilby.ui.player.rememberIsInPipMode
import dev.bilby.ui.player.rememberPictureInPicture
import dev.bilby.ui.player.videoAspect
import dev.bilby.resources.*
import dev.bilby.ui.theme.FixedColors
import dev.bilby.ui.player.BelowVideoSpeedOverlay
import dev.bilby.ui.player.EpisodeTarget
import dev.bilby.ui.player.PlayerIconButton
import dev.bilby.ui.player.rememberPlaybackSpeedController
import dev.bilby.ui.player.ControlBarDanmaku
import dev.bilby.ui.player.CenterPlayButton
import dev.bilby.ui.theme.PlayerTheme
import dev.bilby.ui.player.QueueEdges
import dev.bilby.ui.player.QueueEditActions
import dev.bilby.ui.player.QueuePositionText
import dev.bilby.ui.player.buildEpisodeRows
import dev.bilby.data.CommentSort
import dev.bilby.data.FavFolder
import dev.bilby.data.FollowState
import dev.bilby.data.MemberCard
import dev.bilby.data.QueueContext
import dev.bilby.data.QueueOrder
import dev.bilby.data.QueueSource
import dev.bilby.data.SettingsStore
import dev.bilby.data.encodeQueueContext
import dev.bilby.data.SponsorSegment
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import dev.bilby.data.VideoRelation
import dev.bilby.data.VideoTag
import dev.bilby.player.SleepTimerMode
import dev.bilby.player.SubtitleCue
import dev.bilby.player.SubtitleTrack
import dev.bilby.danmaku.DanmakuVote
import dev.bilby.data.DanmakuPrefs
import dev.bilby.data.DanmakuPrefsEditor
import dev.nihildigit.danmaku.Danmaku
import dev.nihildigit.danmaku.SpecialDanmaku
import dev.bilby.ui.comment.CommentSection
import dev.bilby.ui.comment.CommentSortMenu
import dev.bilby.ui.comment.CommentUiState
import dev.bilby.ui.listen.ListenScreen
import dev.bilby.ui.CaptionDragHeight
import dev.bilby.ui.barsAndCutout
import dev.bilby.ui.horizontalCutout
import dev.bilby.ui.BilbyWindowSize
import dev.bilby.ui.isAtLeast
import dev.bilby.ui.rememberBilbyWindowSize
import dev.bilby.ui.windowDragArea
import dev.bilby.ui.player.MediaBackButton
import dev.bilby.ui.player.PlaybackFailure
import dev.bilby.ui.player.PlayerGestureOptions
import dev.bilby.ui.player.playOrReplay
import dev.bilby.ui.player.rememberSettledPlaybackError
import dev.bilby.ui.theme.Spacing
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.nestedscroll.nestedScroll
import dev.bilby.offline.CachedIndex
import dev.bilby.offline.offlineId
import dev.bilby.ui.components.BilbyTooltip
import dev.bilby.ui.components.LocalSidePane
import dev.bilby.ui.components.PaneSheet
import dev.bilby.ui.components.SidePaneDismissLayer
import dev.bilby.ui.components.SidePaneLayer
import dev.bilby.ui.components.collapsingHeader
import dev.bilby.ui.components.rememberSidePaneState
import dev.bilby.ui.components.rememberCollapsingHeaderState
import androidx.compose.foundation.layout.width
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.bilby.data.SideSheetPrefs
import dev.bilby.ui.components.SplitPaneResizeHandle
import dev.bilby.ui.player.PlayerTooltip
import dev.bilby.ui.theme.Breakpoints

/**
 * 视频页在队列栈里的那一帧(docs/queue-redesign.md 决定 3):帧 id 与点开时的入口上下文,
 * 都来自导航 key。
 */
data class PlayerFrame(val id: String, val context: QueueContext)

/**
 * 播放页。**没有相关推荐栏、没有自动连播**(DESIGN 2.3/1.3);「找相关」占的是官方相关
 * 推荐的位置,但要用户点了才跑,见 VideoTabs。
 *
 * **这里不建播放器**(DESIGN 2.4b:一个播放状态,两个 UI)。播放器归 [AudioPlaybackService]
 * 所有,页面连上去,把要播的流交给它,再通过 MediaController 控制;切到听视频只是换掉这层 UI。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun VideoScreen(
    /**
     * 这一页在看哪条视频。**故意不用 `state.detail?.bvid`**——详情要等一次网络往返才回来,
     * 到得比"播放器切没切过来"这个判断晚,会正好错过要遮画面残留的那段窗口(见下面
     * `matchesCurrentPage` 的用法)。这个值由 `VideoPane` 直接传,它手上现成的路由参数就是它。
     */
    bvid: String,
    /** 这一页在队列栈里的帧,见 [PlayerFrame]。 */
    frame: PlayerFrame,
    state: VideoUiState,
    /** 这条视频的标签,展开简介才显示,见 VideoViewModel.videoTags。 */
    videoTags: List<VideoTag>,
    /** 第一次展开简介时拉标签,见 VideoViewModel.loadVideoTags。 */
    onLoadTags: () -> Unit,
    /** 点一枚标签 = 拿它的原文开一页普通搜索结果。 */
    onTagClick: ((String) -> Unit)?,
    related: RelatedState,
    commentState: CommentUiState,
    sponsorSegments: List<SponsorSegment>,
    onFindRelated: (() -> Unit)?,
    /** 找相关之后的追问,见 VideoViewModel.askRelated。 */
    onAskRelated: (String) -> Unit,
    /** 重跑出错的那一轮找相关或追问。 */
    onRetryRelated: () -> Unit,
    /** 盘上已有的东西。缓存面板拿它把已有的那几条标出来并禁选。 */
    cached: CachedIndex = CachedIndex(),
    /** 缓存面板按下确认。清晰度与"要不要弹幕"都在面板里选,这里只负责把结果交出去。 */
    onCacheSelection: (List<OfflineTarget>, qualityId: Int) -> Unit = { _, _ -> },
    followState: FollowState,
    onToggleFollow: () -> Unit,
    /** UP 主等级,独立请求、独立失败——查不到就是 null,徽章不画(见 VideoViewModel.upCard)。 */
    upCard: MemberCard?,
    onUpClick: (mid: Long) -> Unit,
    /** 打开这份队列来自的那个合集/系列的目录。来源没有目录页时那一行点不动,不会走到这里。 */
    onOpenQueueSource: (QueueSource) -> Unit,
    /** 已关注的联合投稿成员;null = 还没查到。 */
    staffFollowed: Set<Long>?,
    onFollowStaff: (Long) -> Unit,
    relation: VideoRelation?,
    favFolders: List<FavFolder>,
    addedToView: Boolean,
    onLike: () -> Unit,
    /** 一键三连,长按点赞触发。 */
    onTriple: () -> Unit,
    /** 最近一次三连的结果,由 [TripleToast] 报一句。 */
    tripleOutcome: TripleOutcome?,
    onToggleToView: () -> Unit,
    onCoin: (count: Int, alsoLike: Boolean) -> Unit,
    coinAttempt: CoinAttempt,
    onCoinDialogClosed: () -> Unit,
    onOpenFavPicker: () -> Unit,
    onFavConfirm: (addIds: List<Long>, delIds: List<Long>) -> Unit,
    onRelatedVideoClick: (bvid: String) -> Unit,
    /** 评论正文里引的那条链接。站内解析归导航层,见 MainActivity 的 openLink。 */
    onOpenLink: (String) -> Unit,
    onCommentSort: (CommentSort) -> Unit,
    onCommentRefresh: () -> Unit,
    onCommentLoadMore: () -> Unit,
    onExpandReplies: (Long) -> Unit,
    onSendComment: (String, Long?) -> Unit,
    onLikeComment: (Long) -> Unit,
    onDeleteComment: (Long) -> Unit,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    /**
     * 听视频开着没有。**状态在上一层**(见 MainActivity 的 VideoRoute):队列往前走一条会
     * 换掉整个页面,存在这里的话自动连播就会把人踢回有画面的界面。
     */
    listening: Boolean,
    onListeningChange: (Boolean) -> Unit,
    /** 当前这条(cid)有哪些字幕轨,含 AI 生成的;看视频的控制条和听视频的文稿共用同一份。 */
    subtitleTracks: List<SubtitleTrack> = emptyList(),
    /** 选中轨的语言代码,空字符串是关(默认)。 */
    subtitleLan: String = "",
    subtitleCues: List<SubtitleCue> = emptyList(),
    onSelectSubtitle: (String) -> Unit = {},
    subtitlePrefs: dev.bilby.data.SubtitlePrefs = dev.bilby.data.SubtitlePrefs(),
    subtitleEditor: dev.bilby.data.SubtitlePrefsEditor? = null,
    audioEnhancePrefs: dev.bilby.data.AudioEnhancePrefs = dev.bilby.data.AudioEnhancePrefs(),
    audioEnhanceEditor: dev.bilby.data.AudioEnhancePrefsEditor? = null,
    /** 弹幕总开关,默认关。只在看视频时有意义——听视频没有画面挂弹幕层。 */
    danmakuPrefs: DanmakuPrefs = DanmakuPrefs(),
    danmakuEditor: DanmakuPrefsEditor? = null,
    /** 已拉到的弹幕池,时间轴的编译在 BilbyPlayer 里做(需要 Compose 层的测量与画布宽度)。 */
    danmakuPool: List<Danmaku> = emptyList(),
    specialDanmakuPool: List<SpecialDanmaku> = emptyList(),
    danmakuVotes: List<DanmakuVote> = emptyList(),
    onVoteDanmaku: (voteId: Long, optionIdx: Int, cid: Long, progressMillis: Long) -> Unit = { _, _, _, _ -> },
    /** 自己刚发出去的那条,立刻上屏。**不进弹幕池**,理由见 VideoViewModel.selfDanmaku。 */
    selfDanmaku: Flow<Danmaku> = emptyFlow(),
    /** 发弹幕这一次的进展。面板靠它显示转圈与失败原因,[DanmakuSend.Sent] 即关面板。 */
    danmakuSend: DanmakuSend = DanmakuSend.Idle,
    /** cid 与进度由这一层给:播放器装着哪一 P、放到了哪儿,权威在服务那侧。 */
    onSendDanmaku: (text: String, cid: Long, progressMillis: Long) -> Unit = { _, _, _ -> },
    onDanmakuSendConsumed: () -> Unit = {},
    gestures: PlayerGestureOptions = PlayerGestureOptions(),
    defaultHoldSpeed: Float = SettingsStore.DEFAULT_HOLD_SPEED,
    panelPrefs: SideSheetPrefs? = null,
    onPanelWidthChange: (Float) -> Unit = {},
    nightBanner: (@Composable () -> Unit)? = null,
    onAuthorResolved: (upMid: Long, staffMids: Set<Long>) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val playback = LocalPlaybackHost.current
    val system = LocalSystemActions.current
    var controller by remember { mutableStateOf<PlayerHandle?>(null) }
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    // 进入听视频时同步退出播放器全屏（应用级全屏保持不变），避免退出听视频后画面反跳回播放器全屏。
    LaunchedEffect(listening) {
        if (listening && fullscreen) fullscreen = false
    }
    RegisterPlayerFullscreenExit(isFullscreen = fullscreen && !listening, onExit = { fullscreen = false })

    val currentOnAuthorResolved by rememberUpdatedState(onAuthorResolved)
    LaunchedEffect(state.detail?.bvid, state.detail?.up?.mid, state.detail?.staff, bvid) {
        val detail = state.detail ?: return@LaunchedEffect
        if (detail.bvid == bvid) {
            currentOnAuthorResolved(detail.up.mid, detail.staff.mapTo(HashSet()) { it.mid })
        }
    }

    /**
     * 控件锁。提到这一层是因为返回键要先解锁再退出全屏(见下面的 BackHandler),而它原先是
     * BilbyPlayer 内部的 rememberSaveable —— 全屏和非全屏是两个不同的调用点,那份状态本来
     * 就各存各的,对不上。
     */
    var locked by rememberSaveable { mutableStateOf(false) }
    // 退出全屏一律解锁:锁按钮只在全屏出现,带着 locked 回到内嵌播放器的话,那边的点击手势
    // 会被静默吞掉,而屏幕上没有任何东西提示它锁着。
    LaunchedEffect(fullscreen) { if (!fullscreen) locked = false }

    /**
     * 已经忽略过的云端位置。和 [locked] 同样的理由提到这一层:[CloudResumeHint] 也有全屏和
     * 非全屏两个调用点,状态留在组件内部的话,转一次屏就换成另一个实例,忽略过的提示会重新弹。
     *
     * 存的是位置本身而不是一个布尔,因为要挡的是"同一个云端时间不再弹"。换一集之后云端位置是
     * 另一个值,那一条该弹还是要弹。
     */
    var dismissedResumeMillis by rememberSaveable { mutableStateOf<Long?>(null) }

    val currentFrameId by rememberUpdatedState(frame.id)

    DisposableEffect(playback) {
        val connection = playback.connect { controller = it }

        onDispose {
            // 播放页离开就补一条进度并暂停,只在播放器装的还是本页这一帧时生效(由服务侧核对
            // [currentFrameId],避免与 `MediaController.releaseFuture` 竞态丢掉单独的 `pause()`)。
            controller?.send(PlaybackCommand.FlushProgress(currentFrameId))
            // **不 release 播放器**:它归服务所有,不归这个页面。页面离开只断开连接——
            // 在这里 release 就等于把后台正在听的那条一起掐了,而"页面走了"和"播放结束"
            // 本来就是两件事。
            connection.release()
            controller = null
        }
    }

    // 局部变量是为了让下面的空判断能智能转换,不是随手起的别名。
    val active = controller

    val audioState by playback.state.collectAsStateWithLifecycle()
    val sleepTimerState by playback.sleepTimerState.collectAsStateWithLifecycle()

    // 忽略过的那个位置直接不往下传,两个调用点各自的 visible 就不会再被点亮。判据见上面
    // [dismissedResumeMillis] 的注释。
    val cloudResumeMillis = audioState.cloudResumeMillis?.takeIf { it != dismissedResumeMillis }

    // 播放器此刻装的是不是这一页的视频。播放器全 app 共用一份、跨页面存活,点开一条新视频
    // 到播放器真正切过去之间有一段取流 + prepare 的窗口,这段时间画面渲染的还是上一条视频的
    // 最后几帧——传给 BilbyPlayer,由它决定挂画面还是画占位(不在这里暂停或销毁播放器,那会
    // 打断后台连续播放)。
    //
    // 判据是**播放器装着的那条**,不是队列指着的那条:打开命令一到队列就指向新视频了,
    // 而取流还要几百毫秒。拿队列判的话,这段时间画面会被当成本页的挂上去,用户看到的是
    // 上一条视频冻住的最后一帧。
    val matchesCurrentPage = audioState.loadKey == bvid

    /**
     * 播放器装着的这一页的哪一 P,装的不是这一页就是 0。
     *
     * **cid 和 loadKey 是一对,不能单独拿。** 换一集之后队列立刻报新
     * 的一条、页面跟着换过来(见 MainActivity 的 VideoRoute),而 cid 要等取流回来才跟上——
     * 这段窗口里直接读 `audioState.currentCid`,得到的是上一条视频的那一 P。弹幕引擎按它重置、
     * 分 P 行按它高亮、发弹幕按它带参数,全都会认成本页这条视频的。
     */
    val currentCid = if (matchesCurrentPage) audioState.currentCid else 0L
    val speedController = rememberPlaybackSpeedController(
        player = active,
        mediaKey = bvid to currentCid,
        defaultHoldSpeed = defaultHoldSpeed,
    )
    LaunchedEffect(fullscreen, listening) {
        speedController.cancel()
        speedController.clearHint()
    }

    /**
     * 缓存面板开着没有。**只是这一页的一个浮层**,不是导航目的地也不是播放状态 ——
     * 选完就关,选的结果交给应用级的下载器,页面不留任何东西。
     */
    var cacheSheetOpen by rememberSaveable { mutableStateOf(false) }

    /** 发弹幕的输入层开着没有。和缓存面板一样,只是这一页的一个浮层。 */
    var danmakuInputOpen by rememberSaveable { mutableStateOf(false) }

    /**
     * 全屏的切集面板开着没有。**只是全屏这一形态里的一个浮层**,退出全屏就该没有 ——
     * 竖屏下切集有自己的位置(简介页那排 chip 和播放队列),再浮一块出来是第二套入口。
     */
    var episodePanelOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(fullscreen) { if (!fullscreen) episodePanelOpen = false }

    /**
     * 输入层里的草稿。**按 bvid 存**:连播走到下一条时这一页并不重建(见 VideoViewModel 的
     * switchTo),不带 key 的话上一条没发出去的半句话会跟到下一条视频上。
     */
    val danmakuDraftState = rememberSaveable(bvid) { mutableStateOf("") }

    /**
     * 这条弹幕属于哪一刻。**在打开输入层那一刻取值,之后不再动** —— 弹幕是发给人按下"发弹幕"
     * 时看到的那一帧的。写的时候画面照常走,发出去的仍是这一刻。
     */
    var danmakuProgress by remember { mutableLongStateOf(0L) }

    /**
     * 切集清单。**整页只在这里拼一次**,详情页、听视频、全屏三处都从它取数 —— 三种形态
     * 能去的地方本来就该一样,差别只在怎么画(见 `ui/player/EpisodeList.kt`)。
     *
     * 它同时是"这一刻能不能切 P"的唯一判据:身份对不上时当前那条的 `parts` 是空的,
     * 于是 chip 那一排和二级列表一并不出现,而不是画出来点不动。
     */
    val queueItems = audioState.queue?.items
    val currentQueueBvid = audioState.queue?.current?.bvid
    val detailBvid = state.detail?.bvid
    val detailPages = state.detail?.pages
    val detailDuration = state.detail?.durationSeconds ?: 0L
    val episodeRows = remember(queueItems, currentQueueBvid, detailBvid, detailPages, detailDuration, currentCid) {
        buildEpisodeRows(
            queue = queueItems.orEmpty(),
            currentBvid = currentQueueBvid,
            pageBvid = detailBvid,
            parts = detailPages.orEmpty(),
            pageDurationSeconds = detailDuration,
            currentCid = currentCid,
        )
    }


    /** 发一条自定义命令的简写。 */
    val send: (PlaybackCommand) -> Unit = { command -> active?.send(command) }

    /**
     * 这一页到了前台。**这是页面对播放器说的唯一一句"我在这儿"**,报的是帧,不是 bvid
     * (见 AudioPlaybackService.activateFrame):
     *
     * - 新压的一页:服务按帧的入口上下文建队列,从 [bvid] 起播。
     * - 返回到这一页:服务换回它离开时的队列、当前条与位置。
     * - 这一页本来就是活帧(从 UP 主页回来、重连控制器):只核对云端进度,不续播。
     *
     * 原先发的是带 bvid 的打开命令,随控制器重连重发,而页面手上的 bvid 可能已经过期 ——
     * 离开期间队列往前走了,回来就被拽回旧的那条。
     *
     * **只在连上控制器时发,不跟着 [bvid] 发。** 这一页内切集是队列自己走的,页面跟着它换
     * [bvid];跟着 bvid 再发一遍就又成了"页面推播放器"。
     *
     * 不带 cid:放到哪一 P 由播放层在装载时解析(`player/LoadResolver.kt`)。标题与封面也
     * 不带:服务取流时自己从详情补。
     */
    val activate: () -> Unit = {
        send(PlaybackCommand.ActivateFrame(frame.id, encodeQueueContext(frame.context), bvid))
    }
    LaunchedEffect(active) {
        if (active != null) activate()
    }

    /**
     * 点了云端续播提示。**这一下是用户点出来的,不是播放头自己动。**
     *
     * 别处看的可能是另一 P(服务端整条视频只存一对 `(cid, 秒数)`),那就要连 P 一起切过去,
     * 并且落在提示说的那个秒数上——只 seek 的话会把当前这一 P 拖到一个属于别的 P 的位置。
     * 切 P 是同稿件内的命令,页面身份与队列位置都不动。
     */
    val jumpToCloudResume: (Long) -> Unit = { positionMillis ->
        val cid = audioState.cloudResumeCid
        if (cid != 0L && cid != audioState.currentCid) {
            send(PlaybackCommand.PlayPart(cid, positionMillis))
        } else {
            active?.seekTo(positionMillis)
        }
    }

    /** 队列没建全时的重试。 */
    val retryQueue: () -> Unit = { send(PlaybackCommand.RetryQueue) }

    /** 完整队列滚到一头,往那头续取。见 AudioPlaybackService.extendQueue。 */
    val queueEdges = audioState.queue?.let { queue ->
        QueueEdges(
            canLoadBefore = queue.canExtendBefore,
            canLoadAfter = queue.canExtendAfter,
            loadingBefore = queue.extendingBefore,
            loadingAfter = queue.extendingAfter,
            onLoad = { before -> send(PlaybackCommand.ExtendQueue(before)) },
            errorBefore = queue.errorBefore,
            errorAfter = queue.errorAfter,
            remainingBefore = queue.remainingBefore,
            remainingAfter = queue.remainingAfter,
            loadingAll = queue.loadingAll,
            onLoadAll = { send(PlaybackCommand.LoadAllQueue) },
            onCancelLoadAll = { send(PlaybackCommand.CancelLoadAllQueue) },
            totalCount = queue.sourceTotal,
        )
    }

    /** 队列的唯一来源是服务。页面只是把它摆出来,不自己攒一份。 */
    val queueDetached = audioState.queue?.detached == true
    val queueEditActions = remember(audioState.queue?.frameId, frame.id, active, queueDetached) {
        if (audioState.queue?.frameId != frame.id || active == null) {
            null
        } else {
            QueueEditActions(
                onMove = { targetBvid, toIndex -> active.send(PlaybackCommand.MoveQueueItem(targetBvid, toIndex)) },
                onRemove = { targetBvid -> active.send(PlaybackCommand.RemoveQueueItem(targetBvid)) },
                onPlayNext = { item -> active.send(PlaybackCommand.EnqueueItem(frame.id, item, playNext = true)) },
                onClearOthers = { active.send(PlaybackCommand.ClearQueueExceptCurrent) },
                onReset = if (queueDetached) {
                    { active.send(PlaybackCommand.ResetQueue) }
                } else {
                    null
                },
            )
        }
    }

    val shownQueue = QueueUiState(
        rows = episodeRows,
        sourceLabel = audioState.queue?.sourceLabel.orEmpty(),
        source = audioState.queue?.source,
        order = audioState.queue?.order ?: QueueOrder.Forward,
        endMode = audioState.queue?.endMode ?: dev.bilby.data.PlayEndMode.Continue,
        // 判据从"取流转圈且队列是空的"换成"完整队列建好了没有"。起播现在不等建队列,队列里
        // 那一条是临时占位而不是队列内容(见 AudioPlaybackService.openFrame),按旧判据永远
        // 是"有队列",面板上会摆出一条孤零零的视频。
        enriching = (audioState.queue?.enriching == true),
        incomplete = (audioState.queue?.incomplete == true),
        edges = queueEdges,
        editActions = queueEditActions,
        state = audioState.queue,
    )

    /** 本次打开弹幕输入层时是否由它主动暂停了播放（对齐 animeko `DanmakuEditor`）。 */
    var didSetPausedForDanmaku by rememberSaveable { mutableStateOf(false) }

    val openDanmakuInput: () -> Unit = {
        if (!danmakuInputOpen) {
            danmakuProgress = active?.currentPosition?.coerceAtLeast(0L) ?: 0L
            if (danmakuPrefs.pauseOnEdit && active?.playWhenReady == true) {
                didSetPausedForDanmaku = true
                active.pause()
            }
            danmakuInputOpen = true
        }
    }

    /**
     * 输入层的唯一出口。各条路径(发送成功、点空白、系统返回、按了发送键、胶囊右端的退出键)都走这里,
     * 分开写必然漏掉一条 —— 漏掉的那条表现为输入层关了、发送状态还挂着。
     */
    val closeDanmakuInput: () -> Unit = {
        danmakuInputOpen = false
        if (didSetPausedForDanmaku) {
            didSetPausedForDanmaku = false
            active?.play()
        }
        onDanmakuSendConsumed()
    }

    // 切视频或切分 P 时清除旧暂停标记并同步弹幕时间戳，避免把旧分 P 时间点发到新分 P。
    LaunchedEffect(bvid, currentCid) {
        didSetPausedForDanmaku = false
        if (danmakuInputOpen) {
            danmakuProgress = active?.currentPosition?.coerceAtLeast(0L) ?: 0L
        }
    }

    // 发出去了就关面板并清草稿。**清草稿只在这里**:失败时留着,人改一个字就能再发一次。
    LaunchedEffect(danmakuSend) {
        if (danmakuSend is DanmakuSend.Sent) {
            danmakuDraftState.value = ""
            // 控制条里的输入框发送后会放掉焦点,也经 closeDanmakuInput 退出;这里先退的话那一下
            // 就落在 else 上,只收掉发送状态。
            if (danmakuInputOpen) closeDanmakuInput() else onDanmakuSendConsumed()
        }
    }

    // 队列顺序(正序/倒序/随机)、完播行为、上下一条与跳条目均由播放服务统一维护并广播状态。
    val cycleQueueOrder: () -> Unit = {
        send(PlaybackCommand.CycleQueueOrder)
    }
    val cycleEndMode: () -> Unit = {
        send(PlaybackCommand.CycleEndMode)
    }

    /** 点队列里的一条 = 让队列跳过去。页面不自己导航,它跟着队列走(见 VideoRoute)。 */
    val onPlayQueueItem: (String) -> Unit = { target ->
        // 面板里的列表就是 playlist 的自然顺序(随机只改播放顺序),下标可以直接用。
        val index = episodeRows.indexOfFirst { it.bvid == target }
        if (index >= 0) active?.seekTo(index, 0)
    }

    /**
     * 换这条视频的一 P。
     *
     * 身份不必在这里再判一次:分 P 只在 [episodeRows] 认过身份之后才存在(见
     * `buildEpisodeRows`),对不上时那一排 chip 和二级列表整个不出现,发不出这条命令。
     * 原先这里挂着一道 `playerHoldsThisPage()` 守卫,于是自动连播走到别的视频那段窗口里,
     * chip 画得出来、点下去什么都不发生。
     */
    val onPlayPart: (Long) -> Unit = { cid ->
        send(PlaybackCommand.PlayPart(cid))
    }

    /**
     * 切集的唯一入口。**两种目标对应两条命令**:跳队列是标准 Player 命令,换分 P 是同稿件内的
     * 自定义命令。分派收在这一处,三种形态各自只管把清单画出来。
     */
    val onSelectEpisode: (EpisodeTarget) -> Unit = { target ->
        when (target) {
            is EpisodeTarget.Video -> onPlayQueueItem(target.bvid)
            is EpisodeTarget.Part -> onPlayPart(target.cid)
        }
    }

    /** 切清晰度。位置不用页面带过去了 —— 取流的那一侧就是持有播放器的那一侧。 */
    val setQuality: (Int) -> Unit = { quality ->
        send(PlaybackCommand.SetQuality(quality))
    }

    val setAudioQuality: (Int) -> Unit = { quality ->
        send(PlaybackCommand.SetAudioQuality(quality))
    }

    /** 重试只有一个实现了:流归服务取,它自己就能重来。 */
    val retryPlayback: () -> Unit = { send(PlaybackCommand.Retry) }

    /**
     * 播放失败的提示。**只在播放器装的确实是本页这一条时显示** —— 播放器全 app 共用一个,
     * 队列走到别的视频上时,那一条的失败不该盖到这一页上。
     *
     * 身份用路由参数 [bvid],和 [playerHoldsThisPage]、[matchesCurrentPage] 同源。用
     * `state.detail?.bvid` 的那一版在详情还没回来或请求失败时是 null,谁也对不上,于是失败
     * 被整个吞掉 —— 而画面此刻正落在那个纯黑加转圈的分支上,什么都不说地一直转。
     */
    val rawPlaybackError = audioState.error?.takeIf { audioState.queue?.current?.bvid == bvid }

    /** 失败要等它稳定下来才报,见 [rememberSettledPlaybackError]。 */
    val playbackError = rememberSettledPlaybackError(rawPlaybackError)

    // SponsorBlock:默认开启。轮询而不是用 Player 的事件,是因为跳过要在片段**起点**发生,
    // 而播放器没有"位置越过某点"的回调。500ms 的粒度足够,漏跳的代价只是多看半秒。
    var skippedCategory by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(active, sponsorSegments) {
        if (active == null || sponsorSegments.isEmpty()) return@LaunchedEffect
        while (true) {
            delay(500)
            if (!active.isPlaying) continue
            val target = nextSkipTarget(active.currentPosition, sponsorSegments) ?: continue
            skippedCategory = sponsorSegments.firstOrNull { active.currentPosition in it.startMillis..it.endMillis }?.category
            active.seekTo(target)
        }
    }

    // 听视频时把视频轨关掉:不关的话画面虽然不渲染,流还是照下,白费流量和电。
    // 用禁轨而不是重建只含音频的媒体源——后者要重新 prepare 和 seek,又把"切模式
    // 不需要交接"这个性质破坏掉了。
    LaunchedEffect(active, listening) {
        active?.setVideoDisabled(listening)
    }

    // **同步写,不发自定义命令。** 后者是异步投递的,而 Activity.onStop 会同步去读它 ——
    // "打开听视频后立刻锁屏"是这个功能最常见的用法,那条路径上命令很可能还没送到,
    // 服务读到的仍是"不允许后台播",刚开的听视频当场被摁停。
    //
    // 这不需要等 MediaController 连上:它是一个进程内的策略开关,与 session 无关。
    LaunchedEffect(listening) {
        playback.setBackgroundPlaybackAllowed(listening)
    }

    // 只在播放器装的确实是本页这一条时才跳。队列自动连播走到下一条之后,
    // 这一页还停在原来那条的评论区(见页面顶部对 matchesCurrentPage 的说明),
    // 不对身份就会拿着 A 的评论里的时间戳去跳 B。
    //
    // **判据是队列指着谁,不是取流回来没有。** 用 matchesCurrentPage 的那一版
    // 在整个取流窗口里静默丢掉点击 —— 评论比流先到,那几百毫秒里点下去什么都
    // 不发生,而时间戳照样画成能点的样子,表现就是"空降坐标有时候点不动"。
    // 队列这一刻已经指向本页这条了,而播放器允许对还没拿到时间线的条目定位
    // (见 AudioPlaybackService.adoptResolved 的说明),所以这一跳落得下去。
    //
    // 跳不了的时候传 null,让时间戳退回普通文字:一个看起来能点、点了没反应的
    // 东西比一段普通文字更糟。
    //
    // 再夹一次时长:评论里的时间戳可能指向分 P 或者干脆写错,超出末尾的 seek
    // 会直接把这一条播完并翻到下一条。时长还不知道时不夹,播放器自己会截到窗口内。
    // 判据读 [audioState] 而不是叫 `playerHoldsThisPage()`:后者读的是
    // StateFlow 的 `.value`,在组合里不订阅,队列换过之后这一格不会重算。
    val seekToTimestamp: ((Long) -> Unit)? = active
        ?.takeIf { audioState.queue?.current?.bvid == bvid }
        ?.let { controller ->
            { millis: Long ->
                val end = controller.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                controller.seekTo(millis.coerceIn(0L, end))
            }
        }

    /**
     * 简介/评论两栏与评论区各自的可保存状态(滚动位置、草稿、开着的楼中楼)。
     *
     * 两者都会整块离开组合:全屏与画中画时简介/评论不组合,听视频时整页换成另一屏。离开时
     * 这里把状态存下,回来时还原。同一帧里换位置(窗口跨过 Expanded,Row 与 Column 两支互换)
     * 它接不住:新位置在组合时就读存档,旧位置要到应用变更时才写,那一种靠 movableContentOf。
     */
    val paneStates = rememberSaveableStateHolder()

    /**
     * 评论区。**简介/评论的评论页与听视频的评论面板是同一份**,存档键相同,在哪一处看到的都是
     * 上一次读到的地方。两处不会同时组合(听视频时简介/评论不在),SaveableStateHolder 的
     * "同一个键不能同时出现两次"守得住。
     *
     * @param refreshEnabled 播放器收起着的时候下滑的意思是"把它拉回来",不是刷新(见 CommentSection)。
     */
    val commentsPane: @Composable (Modifier, Boolean, Boolean, Boolean, Boolean) -> Unit =
        { paneModifier, refreshEnabled, showInlineSortBar, showInlineRefresh, registerPageRefresh ->
            paneStates.SaveableStateProvider(CommentsStateKey) {
                CommentSection(
                    state = commentState,
                    onSort = onCommentSort,
                    onRefresh = onCommentRefresh,
                    refreshEnabled = refreshEnabled,
                    showInlineSortBar = showInlineSortBar,
                    showInlineRefresh = showInlineRefresh,
                    registerPageRefresh = registerPageRefresh,
                    onLoadMore = onCommentLoadMore,
                    onExpandReplies = onExpandReplies,
                    onSend = onSendComment,
                    onLike = onLikeComment,
                    onDelete = onDeleteComment,
                    onSeek = seekToTimestamp,
                    onUserClick = onUpClick,
                    onOpenLink = onOpenLink,
                    modifier = paneModifier,
                )
            }
        }

    // TODO(动效):听视频与全屏在 M3 里都属于 container transform 的 "within a screen"
    // 子类——同一个容器改形态,播放器是 persistent element。现在三种形态是三段各自 return
    // 的独立子树,没有共同的布局树,`Modifier.animateBounds` 无从下手(它要求同一个
    // composable 实例在 LookaheadScope 里改变边界)。
    //
    // 做的话要先把这三段合成一棵树:一个播放器容器,边界按形态取(内嵌 16:9 / 全屏铺满 /
    // 听视频的封面位),外面套 LookaheadScope,其余内容按形态显隐。依赖已具备,
    // compose.animation 解析到 1.12.0-rc01,`SharedTransitionLayout` 与 `animateBounds`
    // 都在(标 @ExperimentalSharedTransitionApi)。
    //
    // 注意听视频这一段与全屏不同:全屏是同一份画面换尺寸,而听视频把视频轨关掉、显示的是
    // 封面,persistent element 到底是"播放器"还是"封面"需要先定,否则 bounds 两端接的
    // 不是同一个东西。
    val seekBarSegments = rememberSeekBarSegments(sponsorSegments)

    if (listening && active != null) {
        // 听视频时系统返回键/侧滑不会自己落到 ListenScreen 顶栏的 onBack 上——不拦的话它
        // 直接穿透到 MainActivity 的 backStack.removeLastOrNull(),整个播放页被弹掉、
        // 人回到动态流而播放器还在后台放。全屏那半边已经有同样一句(BilbyPlayer.kt)。
        //
        // 队列 Sheet 展开时的那一次返回归 ListenScreen:它在组合树里更靠后,注册的 BackHandler
        // 先接住返回、把 Sheet 收回把手,这句退听视频要按第二次才轮到。这个先后顺序是被依赖的。
        // 那是 BottomSheetScaffold,不像 ModalBottomSheet 自带返回处理,得自己注册。
        BackHandler { onListeningChange(false) }
        val renderListen: @Composable (Modifier) -> Unit = { listenModifier ->
            ListenScreen(
                player = active,
                state = audioState,
                sleepTimer = sleepTimerState,
                queue = shownQueue,
                // 页面那个 `playing` 在下面才声明(它服务于画面钉住的判据),这里读服务的状态,
                // 两者说的是同一件事。
                playing = audioState.isPlaying,
                onSelectEpisode = onSelectEpisode,
                onRetryQueue = retryQueue,
                onOpenQueueSource = onOpenQueueSource,
                // 不带 MediaItem 的那一对:服务在这两条命令上先走分 P(QueuePlayer.handleSeek)。
                onNext = { active.seekToNext() },
                onPrevious = { active.seekToPrevious() },
                onCycleEndMode = cycleEndMode,
                onCycleOrder = cycleQueueOrder,
                onRetry = retryPlayback,
                onSleepTimer = { mode -> active.send(PlaybackCommand.SetSleepTimer(mode)) },
                onSleepTimerAdjust = { deltaMinutes -> active.send(PlaybackCommand.AdjustSleepTimer(deltaMinutes)) },
                onAudioQualityChange = setAudioQuality,
                audioEnhancePrefs = audioEnhancePrefs,
                audioEnhanceEditor = audioEnhanceEditor,
                // 退出听视频就是把这个壳关掉,**没有第二件事**。队列不动、播放不停、视频轨由上面
                // 那个 LaunchedEffect 自己打开。页面此刻可能已经不是队列当前那一条了(听的时候
                // 连播过去了),跟过去是 VideoRoute 的职责 —— 它盯着队列,不需要这里通知。
                onBack = { onListeningChange(false) },
                seekBarSegments = seekBarSegments,
                subtitleTracks = subtitleTracks,
                subtitleLan = subtitleLan,
                onSelectSubtitle = onSelectSubtitle,
                subtitleCues = subtitleCues,
                comments = { paneModifier -> commentsPane(paneModifier, true, true, true, true) },
                // 听视频这一屏是普通页面(封面 + 控件),不是全出血的媒体,所以要像导航层那样
                // 躲开横向挖孔 —— 播放页整个目的地被排除在 `CutoutSafe` 之外,这里没人替它做。
                modifier = listenModifier,
            )
        }
        val baseListenModifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.horizontalCutout)
        DesktopIslandFrame {
            if (nightBanner == null) {
                renderListen(baseListenModifier)
            } else if (!LocalIsDesktopWindow.current) {
                Column(modifier = baseListenModifier) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.barsAndCutout.only(WindowInsetsSides.Top))
                            .padding(horizontal = Spacing.Comfortable, vertical = Spacing.Tight),
                    ) {
                        nightBanner()
                    }
                    renderListen(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .consumeWindowInsets(WindowInsets.barsAndCutout.only(WindowInsetsSides.Top)),
                    )
                }
            } else {
                Box(modifier = baseListenModifier) {
                    renderListen(Modifier.fillMaxSize())
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .padding(
                                top = NightListenDesktopBannerTopOffset,
                                start = Spacing.Comfortable,
                                end = Spacing.Comfortable,
                            ),
                    ) {
                        nightBanner()
                    }
                }
            }
        }
        return
    }

    // 全屏时播放器独占整屏,下面的简介/评论整块不参与布局。
    // 全屏时返回键的处理顺序照 PiliPlus 的 `onPopInvokedWithResult`
    // (plugin/pl_player/controller.dart):**先解锁,再退出全屏**,两级各吃一次返回。
    // 它那边 `canPop` 只看 isFullScreen,锁定态必然伴随全屏(锁按钮只在全屏出现),所以
    // 这里同样用 isFullscreen 当总开关就够。
    //
    // 放在播放页这一层而不是 BilbyPlayer 里:全屏分支要等 MediaController 连上才组合
    // (`fullscreen && active != null`),连上之前 BilbyPlayer 不在组合里,返回键没人接,
    // 一按就把整个播放页弹掉了。
    //
    // 左右滑动 seek 与这里无关,那是播放器自己的手势,不经过返回分发。
    BackHandler(enabled = fullscreen) {
        if (locked) locked = false else fullscreen = false
    }

    // 找相关开 modal sheet:它是对当前视频问的一句话,问完即走,不在页面上留东西。
    // 这里曾是 BottomSheetScaffold 加一个问过之后常驻的把手,sheet 高度要从简介页回报的投币行
    // 坐标反算;modal sheet 的高度规则归它自己,那条坐标回报随之不存在。
    // 结果仍存在 ViewModel 里,关掉再开看到的是上一次的回答。
    var relatedOpen by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val windowSize = rememberBilbyWindowSize()
    val isHeightCompact = LocalWindowInfo.current.containerSize.height < with(LocalDensity.current) { 480.dp.roundToPx() }
    val expandedLayout = windowSize.isAtLeast(BilbyWindowSize.Expanded) ||
        (windowSize == BilbyWindowSize.Medium && isHeightCompact)

    /*
     * **暂停之后画面跟着页面滚走,播放中钉在页顶。**
     *
     * 播放中必须钉着:一边看画面一边翻评论正是这一页的用法。暂停之后这个理由不成立 ——
     * 此刻屏幕上三分之一是一张不动的画,而人正在读下面的字。
     *
     * **两个 tab 一视同仁。** 简介页曾经不许收:那时它整栏不滚、队列占满剩下的高度,收掉画面
     * 换来的空间只会让队列忽然长一截。简介页改成一个列表之后,收画面就是"往下读",和评论页
     * 是同一件事。
     *
     * 两栏布局不做:画面是左边那一整列,和右栏的滚动没有共同的方向可言。
     */
    var playing by remember { mutableStateOf(false) }
    DisposableEffect(active) {
        val player = active ?: return@DisposableEffect onDispose { }
        playing = player.isPlaying
        val listener = object : PlayerListener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    val tabPager = rememberPagerState(pageCount = { VideoTabCount })
    /*
     * **画中画借全屏的布局,不借全屏的行为。** 进了小窗,整个窗口就是那块画面,简介、返回键、
     * 快捷播放条都不该在里面 —— 这正是全屏的布局。但 [fullscreen] 同时牵着转屏、藏系统栏和
     * 返回键的处理,小窗里一样都不该发生,所以布局看 [immersive],行为仍看 [fullscreen]。
     */
    val inPip = rememberIsInPipMode()
    LaunchedEffect(inPip) {
        if (inPip) {
            speedController.cancel()
            speedController.clearHint()
        }
    }
    val immersive = fullscreen || inPip
    val pip = rememberPictureInPicture()
    // 输入期间若用户手动恢复了播放，立刻清除自动暂停标记，防止失焦时反向干预手动播停。
    LaunchedEffect(danmakuInputOpen, playing) {
        if (danmakuInputOpen && playing && didSetPausedForDanmaku) {
            didSetPausedForDanmaku = false
        }
    }

    val playerPinned = playing || immersive || expandedLayout || speedController.active || danmakuInputOpen
    val playerScroll = rememberCollapsingHeaderState { !playerPinned }
    // 画面收到底时留下一条快捷播放条的高度,那块位置由它占住(见 QuickPlayBar)。
    // 收不干净是有意的:收干净之后"把画面拿回来"就没有入口了,只能靠一路往回滚。
    with(LocalDensity.current) { playerScroll.minVisiblePx = QuickPlayBarHeight.toPx() }
    // 又钉起来就把画面收回来。**不是 snap 而是动画**:此刻手指多半不在屏幕上(点的是通知栏
    // 或者画面上的播放键),瞬移读不出"它回来了"这件事。翻回简介页是个例外,那时手指在滑,
    // 但那一下本来就跟着页面走,动画反而顺。
    LaunchedEffect(playerPinned) {
        if (playerPinned) playerScroll.expand()
    }

    // 两栏时二级面板画在右栏里(见 [SidePaneState])。单栏时右栏的面板层不组合,面板照旧是 sheet。
    val sidePane = rememberSidePaneState()

    LaunchedEffect(onFindRelated) {
        if (onFindRelated == null) relatedOpen = false
    }

    if (relatedOpen && !immersive && onFindRelated != null) {
        val firstRelated = related.turns.firstOrNull()?.result
        val showFollowUp = firstRelated != null && !firstRelated.running
        CompositionLocalProvider(LocalSidePane provides sidePane) {
            PaneSheet(
                onDismissRequest = { relatedOpen = false },
                title = relatedSheetTitle(related),
                skipPartiallyExpanded = true,
                // 双栏下右栏面板常驻(点画面暂停时不收起,顶栏由 RelatedSheet 带窗口按钮绘制);
                // 单栏模态 sheet 由 PaneSheet 统一绘制顶栏与刷新按钮。
                persistent = expandedLayout,
                headerTrailing = if (!expandedLayout && !related.running) {
                    {
                        val refreshLabel = stringResource(Res.string.action_refresh)
                        BilbyTooltip(text = refreshLabel) {
                            IconButton(onClick = onFindRelated) {
                                Icon(
                                    Icons.Filled.Refresh,
                                    contentDescription = refreshLabel,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else {
                    null
                },
                footer = if (showFollowUp) {
                    { RelatedFollowUpBar(running = related.running, onAsk = onAskRelated) }
                } else {
                    null
                },
            ) {
                RelatedSheet(
                    onClose = if (inPane) {
                        { relatedOpen = false }
                    } else {
                        null
                    },
                    onReset = onFindRelated,
                    showHeader = inPane,
                    showFollowUpInBody = false,
                    related = related,
                    // 先关面板再跳走:面板自己注册的 BackHandler 排在导航那一层之后,
                    // 留着它跳到下一页,那一页的第一次返回会被这个看不见的面板吃掉。
                    // LiveNowSheet 是同一条规矩。
                    onVideoClick = { targetBvid ->
                        relatedOpen = false
                        onRelatedVideoClick(targetBvid)
                    },
                    onAsk = onAskRelated,
                    onRetry = onRetryRelated,
                )
            }
        }
    }

    /**
     * **宽屏是 supporting pane:画面在左,简介与评论在右。**
     *
     * 规范给的正是这个例子(breakpoints 页 Expanded 一节配图):"The large, primary pane
     * has the video, title, and actions. The secondary pane has queued videos.",主区约占
     * 三分之二。同一页也允许视频类用单栏("a single-pane layout can work when displaying
     * visually- or information-dense content, such as videos"),这里选双栏 —— 单栏在平板上
     * 只剩画面加两条黑边,右边那块空间什么也没干。
     *
     * **横竖两种排布下,播放器都是同一块 movable content。** 否则切换时 PlayerSurface
     * 销毁重建、弹幕整池重编(见 playerPane)。全屏时也走同一个分支(右栏不组合、左栏
     * 权重给满),所以最要紧的那次切换 —— 进出全屏 —— 不会重挂。
     */
    /*
     * **系统栏:画面全出血,文字躲开。**
     *
     * 两栏下画面顶到屏幕上边缘,状态栏被收起来(它会横跨黑画面和浅色的简介栏,而图标明暗
     * 只能整条设一次)。根容器一垫 inset,露出来的就是页面底色 —— 画面上方一道白带,
     * 既没有沉浸又损失了高度。
     *
     * 单栏(竖屏)只填一条黑边,画面本身不钻到状态栏底下:返回和分享贴在画面上角,状态栏
     * 会正好压住它们。图标仍然转白(见 `fullBleed`),因为它压着的是那条黑边。
     *
     * 文字那一栏自己躲。`windowInsetsPadding` 同时**消费**掉这份 inset,所以嵌在画面里的
     * 控制条和返回按钮无条件调用同一个躲避也不会重复叠加。
     */
    val safeInsets = WindowInsets.barsAndCutout
    // 根自己铺页面底色。这一层曾经是 BottomSheetScaffold,底色是它给的;去掉之后切集那一下
    // (换一条就是整页重建,详情还没回来)空着的地方露出窗口的黑底,整页黑一下。
    //
    // 根一律不垫 inset,由各块自己躲。全屏时系统栏是 FullscreenEffect 异步藏掉的,中间有一两帧
    // statusBars 还报着高度,带着它会让画面先被顶下去再弹回来;两栏时躲了就在黑画面下面垫出
    // 一条页面底色。单栏这里曾经垫过一段底部 padding,那是 BottomSheetScaffold 给的把手高度
    // (它传给内容的只有 sheetPeekHeight,不含系统栏),把手没了它也就没了。
    val rootModifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)

    // 画面这一块。**整页只有这一处 `BilbyPlayer` 调用**,两种排布传不同的约束进去;要它跨排布
    // 不重挂,靠的是下面的 movableContentOf,见 [playerPane]。
    val playerPaneContent: @Composable (Modifier) -> Unit = { paneModifier ->
        Box(modifier = paneModifier.background(Color.Black)) {
            // 壳的生命周期跟连接走,不能跟取流结果走。连播先清 playInfo,页面的 bvid 再跟
            // 队列更新;两者短暂不匹配不代表连接失效。拆壳会丢掉比例状态和事件订阅。
            // 画面是否属于本页仍由 matchesCurrentPage 控制,取流期间显示封面与加载状态。
            val shellShown = active != null
            val share = { system.shareVideo(bvid, state.detail?.title.orEmpty()) }
            // **`state.error` 画过了就不再画这一条。** 这里原先写着"两者不会同时出现",
            // 那句话不成立:详情取不到时取流同样会失败(一条不存在的 bvid 就两样都占),
            // 于是两条提示叠在同一个居中位置,字压着字,下面共用一个重试按钮,谁都读不出来。
            // 留下的是详情那一条 —— 它是根因,而取流失败只是它的后果。
            val shownError = playbackError.takeIf { state.error == null }
            when {
                active != null -> BilbyPlayer(
                    player = active,
                    qualities = audioState.playInfo?.availableQualities.orEmpty(),
                    currentQuality = audioState.currentQuality,
                    onQualityChange = { setQuality(it) },
                    audioOptions = audioState.playInfo?.streams?.audioOptions.orEmpty(),
                    currentAudio = audioState.playInfo?.streams?.audioId ?: 0,
                    onAudioChange = setAudioQuality,
                    gestures = gestures,
                    speedController = speedController,
                    showSpeedOverlay = expandedLayout || immersive,
                    isFullscreen = fullscreen,
                    spaciousEmbedded = expandedLayout,
                    onFullscreenChange = { fullscreen = it },
                    // 非全屏时画面一直顶到屏幕上边缘,状态栏压在它身上。
                    fullBleed = true,
                    // 但只有两栏要把状态栏收起来:那时它横跨黑画面和浅色的简介栏,
                    // 而图标明暗只能整条设一次(见 PlayerShell)。
                    hideStatusBar = expandedLayout,
                    // 返回/分享画在壳外面(下面那个 if),渐变归壳画,才落得到弹幕下面。
                    topScrim = !fullscreen,
                    // 失败态有自己的重试指示(PlaybackFailure),这时壳里那个要让开,
                    // 不然文字后面还有一朵在转。
                    externalLoading = (audioState.loading || state.loading) && playbackError == null,
                    title = state.detail?.title.orEmpty(),
                    seekBarSegments = seekBarSegments,
                    subtitleTracks = subtitleTracks,
                    currentSubtitleLan = subtitleLan,
                    onSubtitleTrackChange = onSelectSubtitle,
                    subtitleCues = subtitleCues,
                    subtitlePrefs = subtitlePrefs,
                    subtitleEditor = subtitleEditor,
                    audioEnhancePrefs = audioEnhancePrefs,
                    audioEnhanceEditor = audioEnhanceEditor,
                    danmakuPrefs = danmakuPrefs,
                    danmakuEditor = danmakuEditor,
                    sleepTimer = sleepTimerState,
                    onSleepTimer = { mode -> active.send(PlaybackCommand.SetSleepTimer(mode)) },
                    onSleepTimerAdjust = { deltaMinutes -> active.send(PlaybackCommand.AdjustSleepTimer(deltaMinutes)) },
                    locked = locked,
                    onLockedChange = { locked = it },
                    danmakuPool = danmakuPool,
                    specialDanmakuPool = specialDanmakuPool,
                    danmakuVotes = danmakuVotes,
                    onVoteDanmaku = { voteId, optionIdx, progressMillis ->
                        onVoteDanmaku(voteId, optionIdx, currentCid, progressMillis)
                    },
                    selfDanmaku = selfDanmaku,
                    danmakuCid = currentCid,
                    matchesCurrentPage = matchesCurrentPage,
                    placeholderCoverUrl = state.detail?.coverUrl.orEmpty(),
                    // 全屏与双栏的控制条是宽排法,弹幕直接在那一行里写;这时标签行上不再有胶囊。
                    controlBarDanmaku = if (fullscreen || expandedLayout) {
                        ControlBarDanmaku(
                            draft = { danmakuDraftState.value },
                            onDraftChange = { danmakuDraftState.value = it },
                            maxLength = DanmakuMaxLength,
                            sending = danmakuSend is DanmakuSend.Sending,
                            error = (danmakuSend as? DanmakuSend.Failed)?.let { failed ->
                                val msg = failed.message ?: failed.messageRes?.let { stringResource(it) }.orEmpty()
                                stringResource(Res.string.danmaku_send_failed, msg)
                            },
                            // 时间点取开始写的那一刻,同胶囊。
                            onSend = { onSendDanmaku(danmakuDraftState.value, currentCid, danmakuProgress) },
                            // 开始写与写完,和胶囊走同一对出入口(见 openDanmakuInput)。
                            onComposingChange = { composing ->
                                if (composing) openDanmakuInput() else if (danmakuInputOpen) closeDanmakuInput()
                            },
                        )
                    } else {
                        null
                    },
                    onRequestExternalDanmakuInput = openDanmakuInput,
                    topBarActions = {
                        // 画中画也在全屏顶栏上:它只从按钮进(见 PictureInPicture),全屏时
                        // 没有这一颗就得先退出全屏。
                        if (pip.supported) {
                            val pipLabel = stringResource(Res.string.player_pip)
                            PlayerTooltip(pipLabel, anchorAbove = false) {
                                PlayerIconButton(
                                    onClick = { pip.enter(active.videoAspect()) },
                                    icon = Icons.Filled.PictureInPictureAlt,
                                    contentDescription = pipLabel,
                                )
                            }
                        }
                        // 没有可切的东西就不给入口:单条队列的单 P 视频点开只有它自己。
                        if (episodeRows.hasSomethingToSwitch()) {
                            val episodesLabel = stringResource(Res.string.video_episodes)
                            PlayerTooltip(episodesLabel, anchorAbove = false) {
                                PlayerIconButton(
                                    onClick = { episodePanelOpen = true },
                                    icon = Icons.AutoMirrored.Filled.PlaylistPlay,
                                    contentDescription = episodesLabel,
                                )
                            }
                        }
                    },
                    embeddedTopActions = {
                        // 画中画在分享左边:它和分享一样是"把这条视频带到别处"的动作,而不是
                        // 控制条上那类"这个播放器怎么放"。设备不支持时不给。
                        if (pip.supported) {
                            val pipLabel = stringResource(Res.string.player_pip)
                            PlayerTooltip(pipLabel, anchorAbove = false) {
                                PlayerIconButton(
                                    onClick = { pip.enter(active.videoAspect()) },
                                    icon = Icons.Filled.PictureInPictureAlt,
                                    contentDescription = pipLabel,
                                )
                            }
                        }
                        val shareLabel = stringResource(Res.string.action_share)
                        PlayerTooltip(shareLabel, anchorAbove = false) {
                            PlayerIconButton(
                                onClick = share,
                                icon = Icons.Filled.Share,
                                contentDescription = shareLabel,
                            )
                        }
                    },
                    pip = inPip,
                    modifier = Modifier.fillMaxSize(),
                )

                // **和壳内那颗中央播放键的加载形态一模一样**:这里盖的是"服务还没装上这一条"
                // 的窗口,壳内那颗盖的是装上之后的取流与缓冲,两段接起来观感是同一次等待。
                // 这里原先是一个不带底色的 LoadingIndicator,壳接上来那一刻它换成一颗带底色的键,
                // 看上去是指示器闪了一下、换了个样子。
                //
                // 取流已经失败时不画:壳还没挂上的这段窗口里下面那条失败提示同样居中,两者叠在
                // 一起,加载键压着提示文字,读起来既像在等又像失败了。
                shownError == null && state.error == null -> PlayerTheme {
                    Box(modifier = Modifier.align(Alignment.Center)) {
                        CenterPlayButton(isPlaying = true, loading = true, large = fullscreen || expandedLayout, onClick = {})
                    }
                }
            }

            // 详情失败仍可重试,但不以错误分支替换整个壳。已经装上流时继续显示播放画面。
            if (state.error != null && !matchesCurrentPage && audioState.playInfo == null) {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    PlaybackFailure(
                        message = stringResource(state.error),
                        retrying = state.loading,
                        onRetry = onRetry,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            }

            if (!immersive) {
                MediaBackButton(
                    onBack = onBack,
                    // 播放器在时分享归壳,跟控件一起显隐;壳还没上来(取流中、失败)时没有控件
                    // 可跟,留在这里常驻。
                    onShare = share.takeIf { !shellShown },
                    scrim = false,
                )
            }

            // 盖在画面上而不是排在下面:失败时画面本来就是黑的,而简介区在一屏之外,
            // 提示放那儿等于没有。
            // 取流/重试退避期间的指示器归 PlayerShell(externalLoading),这里只画失败态。
            // 哪一条失败算数见上面的 shownError。
            if (shownError != null) {
                PlaybackFailure(
                    message = shownError,
                    // 两个 loading 都要看:重取那一步归本页(state.loading),重新装载
                    // 那一步归服务(audioState.loading)。只看后者的话,重取在飞的那一两秒
                    // 按钮会重新亮起来,能连按出好几次重取。
                    retrying = state.loading || audioState.loading,
                    onRetry = retryPlayback,
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            // 两条提示摞成一列而不是各自对齐:同时出现的机会很小(一条在起播那一刻,一条在
            // 跳过赞助段的时候),但真撞上时叠在一起谁都读不出来。
            //
            // 跳过提示贴画面顶部:它说的是"刚跳过了一段",归画面。
            //
            // **「别处已看到」只有全屏时才在这一层。** 它是要按的,而这个 Box 只有画面那么
            // 大 —— 竖排时它的"底部"就是进度条那一带,提示会浮在进度条上,两个可按的东西
            // 叠在一起。竖排那一份挂在整页那一层(见下面 rootBox 里那处),锚在屏幕的下
            // 四分之一,落在简介/评论上方,拇指够得着又不压任何控件。
            // 小窗里一条都不画:那几百 dp 宽的窗口里一条提示就盖掉半个画面,而且点不到。
            if (!inPip) PlayerTheme {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.Tight),
                    modifier = Modifier.align(Alignment.TopCenter).padding(Spacing.Comfortable),
                ) {
                    if (fullscreen) {
                        CloudResumeHint(
                            positionMillis = cloudResumeMillis,
                            onJump = jumpToCloudResume,
                            onDismiss = { dismissedResumeMillis = it },
                        )
                    }
                    SkipToast(skippedCategory)
                    // 三连的回执和跳过提示摞在同一列:两条都是"刚刚发生了一件事",
                    // 各挑一个位置的话同时出现时会互相盖住。
                    TripleToast(tripleOutcome)
                }
            }

            // 切集面板。挂在画面这个 Box 里,所以它盖住的正好是画面,而不是整页 ——
            // 全屏时两者相等,退出全屏时它已经被上面那个 LaunchedEffect 关掉了。
            if (fullscreen) {
                EpisodePanel(
                    visible = episodePanelOpen && !locked,
                    rows = episodeRows,
                    sourceLabel = shownQueue.sourceLabel,
                    endMode = shownQueue.endMode,
                    order = shownQueue.order,
                    onCycleEndMode = cycleEndMode,
                    onCycleOrder = cycleQueueOrder,
                    onSelect = onSelectEpisode,
                    onDismiss = { episodePanelOpen = false },
                    edges = queueEdges,
                    playing = playing,
                    editActions = shownQueue.editActions,
                    positionText = shownQueue.state?.takeIf { !shownQueue.enriching }?.let { QueuePositionText(it) },
                    loading = shownQueue.enriching,
                )
            }
        }
    }
    // **同一个 lambda 在 if 的两支里各调一次,在 Compose 看来是两个不同的位置。** 窗口宽度
    // 跨过 Expanded 时(手机竖屏进全屏转成横屏就会跨过)Row 那支和 Column 那支互换,画面整块
    // 销毁重建:比例状态丢掉,新壳头一帧按未知比例铺满,画面被拉伸一下;弹幕整池重编。
    // movableContentOf 让这一块随排布搬家,remember 的状态跟着走。
    val latestPlayerPane by rememberUpdatedState(playerPaneContent)
    val playerPane = remember { movableContentOf { paneModifier: Modifier -> latestPlayerPane(paneModifier) } }

    // 简介与评论。竖排时在画面下面、拿剩下的高度;横排时是右边那个 secondary pane。
    val commentsRefreshEnabled by remember(playerScroll) { derivedStateOf { playerScroll.offsetPx == 0f } }
    val tabsPaneContent: @Composable (Modifier) -> Unit = { paneModifier ->
        state.detail?.let { detail ->
            VideoTabs(
                pagerState = tabPager,
                detail = detail,
                onSelectEpisode = onSelectEpisode,
                videoTags = videoTags,
                onLoadTags = onLoadTags,
                onTagClick = onTagClick,
                commentTotal = commentState.total,
                comments = { commentModifier, showInlineSortBar, showInlineRefresh, registerPageRefresh ->
                    // 画面收起着的时候下滑先把它拉回来,那一下不该被读成刷新。
                    commentsPane(
                        commentModifier,
                        commentsRefreshEnabled,
                        showInlineSortBar,
                        showInlineRefresh,
                        registerPageRefresh,
                    )
                },
                commentHeaderAction = {
                    CommentSortMenu(
                        sort = commentState.sort,
                        onSort = onCommentSort,
                    )
                },
                commentsRefreshing = commentState.refreshing,
                onRefreshComments = onCommentRefresh,
                // 点闪光:没问过就发起检索,问过就只是把 sheet 再打开 —— 再点一次重跑
                // 会把已有结果冲掉,而用户此刻多半只是想再看一眼。
                onFindRelated = onFindRelated?.let { find ->
                    {
                        if (!related.started) find()
                        relatedOpen = true
                    }
                },
                onListen = {
                    fullscreen = false
                    onListeningChange(true)
                },
                danmakuInput = DanmakuInput(
                    open = danmakuInputOpen,
                    draft = { danmakuDraftState.value },
                    onDraftChange = { danmakuDraftState.value = it },
                    send = danmakuSend,
                    onOpen = openDanmakuInput,
                    onClose = closeDanmakuInput,
                    onSend = {
                        onSendDanmaku(
                            danmakuDraftState.value,
                            // 页面这条视频的那一 P。发弹幕的 bvid 由 ViewModel 带,两者必须是
                            // 同一条内容 —— 直接读 audioState 的话,换一集那一瞬发出去的是
                            // 新 bvid 配上一条的 cid。
                            currentCid,
                            danmakuProgress,
                        )
                    },
                ),
                showDanmakuCapsule = !expandedLayout,
                danmakuEnabled = danmakuPrefs.enabled,
                onDanmakuEnabledChange = { danmakuEditor?.setEnabled(it) },
                onCache = { cacheSheetOpen = true },
                // 全屏下这一栏根本不组合,所以不必先退出全屏 —— 能点到这个按钮
                // 就说明已经不在全屏了。
                followState = followState,
                onToggleFollow = onToggleFollow,
                upCard = upCard,
                queue = shownQueue,
                playing = playing,
                onOpenQueueSource = onOpenQueueSource,
                onCycleOrder = cycleQueueOrder,
                onCycleEndMode = cycleEndMode,
                onRetryQueue = retryQueue,
                onUpClick = onUpClick,
                staffFollowed = staffFollowed,
                onFollowStaff = onFollowStaff,
                relation = relation,
                favFolders = favFolders,
                addedToView = addedToView,
                onLike = onLike,
                onTriple = onTriple,
                onToggleToView = onToggleToView,
                onCoin = onCoin,
                coinAttempt = coinAttempt,
                onCoinDialogClosed = onCoinDialogClosed,
                onOpenFavPicker = onOpenFavPicker,
                onFavConfirm = onFavConfirm,
                onOpenLink = onOpenLink,
                onSeek = seekToTimestamp,
                banner = if (expandedLayout && !immersive && nightBanner != null) {
                    {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Spacing.Comfortable, vertical = Spacing.Tight),
                        ) {
                            nightBanner()
                        }
                    }
                } else {
                    null
                },
                modifier = paneModifier,
            )
        }
    }
    // 理由同上面的 playerPane:跨过 Expanded 时这一块随排布搬家,简介与评论读到的位置跟着走。
    // 全屏时它整块离开组合,那一段由 [paneStates] 存下。
    val latestTabsPane by rememberUpdatedState(tabsPaneContent)
    val tabsPane = remember {
        movableContentOf { paneModifier: Modifier ->
            paneStates.SaveableStateProvider(TabsStateKey) { latestTabsPane(paneModifier) }
        }
    }

    // 整页一层。**竖排时那条「别处已看到」挂在这里**,而不是挂在画面那个 Box 上:
    // 它要按,而画面那个 Box 的下四分之一正是进度条。挂在整页这一层,它落在简介/评论
    // 上方,离手近又不压任何控件;而且它是这一层的**兄弟节点而不是列表的孩子**,进出
    // 不会让下面那一整栏重新布局。
    // **发弹幕的输入层是整页的兄弟节点,不在 rootModifier 那个 Box 里面。** 那个 Box 单栏时
    // 自己垫了一条手势条的高度(而且是普通 padding,不是消费掉的 inset),输入层套在里面的话
    // 键盘弹起来时会在两者之间空出正好那么一条。
    Box(modifier = Modifier.fillMaxSize()) {
    Box(modifier = rootModifier) {
    if (expandedLayout) {
        if (!immersive) LocalWindowCaption.current?.Host()
        // 主区约三分之二,和规范给的比例一致。**全屏也走这个分支**,只是右栏不组合、
        // 左栏权重给满 —— 这样进出全屏时布局树的形状不变,播放器不会重挂。
        val density = LocalDensity.current
        var containerWidth by remember { mutableStateOf(0.dp) }
        val effectiveWidth = if (containerWidth > 0.dp) containerWidth else Breakpoints.Expanded
        CompositionLocalProvider(LocalSidePane provides sidePane) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { containerWidth = with(density) { it.width.toDp() } },
        ) {
            var draggingWidth by remember { mutableStateOf<Dp?>(null) }
            val minPanelWidth = 320.dp
            val maxPanelWidth = (effectiveWidth - 440.dp).coerceAtLeast(minPanelWidth)
            val defaultPanelWidth = (effectiveWidth / 3).coerceIn(minPanelWidth, 440.dp)
            val panelWidth = (draggingWidth ?: panelPrefs?.widthDp?.dp ?: defaultPanelWidth)
                .coerceIn(minPanelWidth, maxPanelWidth)

            val desktopFramed = !immersive && LocalIsDesktopWindow.current
            val frameBezel = if (desktopFramed) Spacing.Tight else 0.dp
            val leftPlayerShape = when {
                immersive -> RectangleShape
                desktopFramed -> MaterialTheme.shapes.large
                else -> MaterialTheme.shapes.large.copy(
                    topStart = CornerSize(0.dp),
                    bottomStart = CornerSize(0.dp),
                )
            }
            // 桌面端对齐首页导航与 ListDetail 内容岛：outer surfaceContainer 底框 + 8dp 顶栏拖拽边及四周间隙，
            // 左右两栏分别收在 shapes.large(16dp) 圆角岛内；移动端保持全出血 MD3（仅横屏右缘包裹 16dp 圆角）。
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        when {
                            immersive -> Color.Black
                            desktopFramed -> MaterialTheme.colorScheme.surfaceContainer
                            else -> MaterialTheme.colorScheme.surface
                        },
                    ),
            ) {
                Spacer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(frameBezel)
                        .then(
                            if (desktopFramed) {
                                Modifier.windowDragArea(!locked && !speedController.active && !sidePane.isOpen)
                            } else {
                                Modifier
                            },
                        ),
                )
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(start = frameBezel, end = frameBezel, bottom = frameBezel),
                ) {
                    // **左栏整列都是播放器**,画面按比例居中在里面,四周是它自己的黑底。
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(leftPlayerShape),
                    ) {
                        playerPane(Modifier.fillMaxSize())
                        SidePaneDismissLayer(sidePane)
                        // 桌面双栏下左栏顶边在左上返回键与右上画中画/分享键之间的空白作为窗口拖动带(照 Piko)。
                        if (desktopFramed) {
                            Spacer(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .fillMaxWidth()
                                    .padding(start = 64.dp, end = 120.dp)
                                    .height(CaptionDragHeight)
                                    .windowDragArea(!locked && !speedController.active && !sidePane.isOpen),
                            )
                        }
                    }
                    // 文字这一栏躲开状态栏与刘海,**但不躲 start 那一侧**:它的左边挨着的是播放器,
                    // 不是屏幕边缘,垫了就在画面和简介之间劈出一道缝。
                    //
                    // **也不躲底部,同竖排。** 列表铺到屏幕底边,手势条的高度由列表自己的底部留白和
                    // 评论区的 FAB 各自让(它们量的是 navigationBars)。这一栏替它们躲掉的话 inset 被
                    // 消费成 0,列表在手势条上方就被切断,滑到底也碰不到屏幕下沿。
                    if (!immersive) {
                        if (desktopFramed) {
                            Spacer(Modifier.width(Spacing.Tight))
                        }
                        val rightContent: @Composable () -> Unit = {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .windowInsetsPadding(
                                        safeInsets.only(WindowInsetsSides.End + WindowInsetsSides.Top),
                                    ),
                            ) {
                                // 右栏二级面板盖上来时撤下底层标签栏的拖动区与按钮登记,交由面板顶栏接管。
                                CompositionLocalProvider(
                                    LocalWindowCaption provides LocalWindowCaption.current.takeIf { !sidePane.isOpen },
                                ) {
                                    tabsPane(Modifier.fillMaxSize())
                                }
                                SidePaneLayer(sidePane)
                                SplitPaneResizeHandle(
                                    onDrag = { deltaDp ->
                                        draggingWidth = ((draggingWidth ?: panelWidth) - deltaDp)
                                            .coerceIn(minPanelWidth, maxPanelWidth)
                                    },
                                    onDragStopped = {
                                        draggingWidth?.let { onPanelWidthChange(it.value) }
                                    },
                                    modifier = Modifier.align(Alignment.CenterStart),
                                )
                            }
                        }
                        if (desktopFramed) {
                            DesktopIslandSurface(
                                modifier = Modifier
                                    .width(panelWidth)
                                    .fillMaxHeight(),
                                content = rightContent,
                            )
                        } else {
                            Surface(
                                color = MaterialTheme.colorScheme.surface,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .width(panelWidth)
                                    .fillMaxHeight(),
                                content = rightContent,
                            )
                        }
                    }
                }
            }
        }
        }
    } else {
        // 连接**始终挂着**,钉不钉由 playerScroll 自己判(建它时传进去的那个 lambda)。
        // 曾经按 playerPinned 增删这个修饰符,而它会在左右翻页翻到一半时翻转 —— 修饰符链
        // 一变,正在拖的那一下就被取消,表现是滑动卡在两页中间。
        Column(modifier = Modifier.fillMaxSize().nestedScroll(playerScroll.connection)) {
            // 状态栏那一条**填黑,但画面不钻进去**。
            //
            // 让画面整块顶到屏幕上边缘试过了:返回和分享按钮贴在画面左右上角,状态栏正好
            // 压在它们身上,而那两个是这一页仅有的页级动作。现在画面从状态栏下沿开始,
            // 上面那条黑边和画面的黑底连成一块 —— 拿到的是"没有一条突兀的浅色带",
            // 而不是"多出一块可用面积";后者本来也没多少,一条状态栏而已。
            if (!immersive) {
                Spacer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsTopHeight(safeInsets)
                        .background(Color.Black),
                )
            }
            // **画面和快捷播放条叠在同一块位置上。** 画面收起时留下的正是这条的高度
            // (playerScroll.minVisiblePx),条画在这块残留区上,盖住画面还露着的那一小截。
            // 不把条排在画面上面或下面:那样它要么在展开态凭空占一行,要么在收起态浮到
            // 评论第一行上。见 QuickPlayBar。
            Box {
            playerPane(
                if (immersive) {
                    Modifier.fillMaxSize()
                } else {
                    // **消费掉系统栏那份 inset。** 上面那条黑边只是"取了 inset 的高度"
                    // (`windowInsetsTopHeight` 不消费),不声明的话画面里的返回、分享和
                    // 控制条会以为自己还贴着屏幕边缘,各自再躲一次 —— 表现是箭头往画面
                    // 里缩了一条状态栏的高度。它上有黑边、下有简介栏,四周都不是屏幕边缘。
                    // **两个修饰符都在 aspectRatio 外面。** aspectRatio 会把自己量出来的
                    // 16:9 高度直接上报,套在它里面的话收起量根本传不到上一层;
                    // clipToBounds 再包一层,把挪出可视区的那一截裁掉 —— 不裁的话画面会
                    // 盖在上面那条状态栏黑边上。
                    Modifier
                        .clipToBounds()
                        .collapsingHeader(playerScroll)
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .consumeWindowInsets(safeInsets)
                },
            )
            if (!immersive) {
                // 刻度放着时半秒一条,只在 lambda 里读:读在这里的话整块画面跟着半秒重组一次,
                // 而条在放着的时候根本不出现。停着时服务每次停下、拖动都会发一条,不必轮询。
                val tick by playback.positionTicks.collectAsStateWithLifecycle()
                QuickPlayBar(
                    title = state.detail?.title.orEmpty(),
                    // 播完停在末尾,此时"继续"没有可继续的地方,按下应是从头来过。
                    finished = audioState.stoppedAtEnd,
                    progress = {
                        tick.takeIf { matchesCurrentPage && it.durationMillis > 0 }
                            ?.let { (it.positionMillis.toFloat() / it.durationMillis).coerceIn(0f, 1f) }
                    },
                    onBack = onBack,
                    onExpand = { scope.launch { playerScroll.expand() } },
                    onPlay = {
                        // 和播放器控制条里那颗按钮是同一个判断,见 playOrReplay。
                        active?.playOrReplay(playback)
                        // 展开不用在这里做:放起来之后 playerPinned 变真,
                        // 上面那个 LaunchedEffect(playerPinned) 会把画面收回来。
                    },
                    visibility = { playerScroll.collapsedFraction },
                    coverUrl = state.detail?.coverUrl.orEmpty(),
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            }
            }
            // 全屏时画面独占整屏,简介整块不参与布局。
            //
            // **weight(1f) 而不是 fillMaxWidth()。** AdaptiveContent 内部会 fillMaxSize,
            // 不给权重的话它要的是整屏高度,加上上面 16:9 的画面就超出一屏 —— 表现是
            // 播放页能往下微微滑动一点。给了权重,它拿到的就是"画面之外剩下的高度",
            // 有没有分 P 都正好占满。
            //
            // 横向挖孔在这里躲:单栏也可能是横屏(600–840dp 的中等宽度),那时挖孔在侧边,
            // 画面照旧铺过去,但下面的标题和评论不能被切。竖屏时它量到 0。
            //
            // **面板压住画面底边一条,顶上两角圆起来,角里露出的是画面。** 画面像是沉在面板
            // 底下,详情这一块嵌在它上面,而不是两块上下拼接、中间一条硬边。压住的那一条
            // 画面上没有东西:内嵌控制条底部让出了同样的高度(见 BilbyPlayer 的
            // PlayerControlBar),快捷播放条那一截也多留了同样的高度(见上面的 minVisiblePx)。
            if (!immersive) {
                if (nightBanner != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface)
                            .windowInsetsPadding(WindowInsets.horizontalCutout)
                            .padding(horizontal = Spacing.Comfortable, vertical = Spacing.Tight),
                    ) {
                        nightBanner()
                    }
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    tabsPane(
                        Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surface)
                            .windowInsetsPadding(WindowInsets.horizontalCutout),
                    )
                    if (gestures.fastForwardDial) {
                        BelowVideoSpeedOverlay(
                            controller = speedController,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }

    if (!immersive) {
        CloudResumeHint(
            positionMillis = cloudResumeMillis,
            onJump = jumpToCloudResume,
            onDismiss = { dismissedResumeMillis = it },
            modifier = Modifier.align(ToastAnchorInDetail).padding(Spacing.Comfortable),
        )
    }
    }

    // 单栏切入全屏或进入听视频时退出弹幕输入；双栏下控制条输入框随 movableContentOf 保留焦点，不强制关闭。
    LaunchedEffect(fullscreen, listening, expandedLayout) {
        if (((fullscreen && !expandedLayout) || listening) && danmakuInputOpen) {
            closeDanmakuInput()
        }
    }
    }

    val requestNotificationPermission = rememberNotificationPermissionRequest()

    // 缓存面板。挂在最外层而不是简介页里面:它是覆盖整页的 modal,而简介页是可滚动的内容,
    // 放进去会跟着滚。全屏时不开 —— 全屏下这个按钮本来就够不着。
    if (cacheSheetOpen && !fullscreen) {
        // 当前这条视频摊成分 P,别的队列项各占一行。**分 P 清单只有当前这条有** —— 它来自
        // 已经在手上的这份详情,而队列里其他视频要各打一次详情请求才知道有几 P,不值得在
        // 打开面板时先发十几个请求去换一个多数视频用不上的选项。
        val partsByBvid = remember(episodeRows) { episodeRows.associate { it.bvid to it.parts } }
        val currentDetail = state.detail
        val targets = audioState.queue?.items.orEmpty().flatMap { item ->
            val parts = partsByBvid[item.bvid].orEmpty()
            val detailMatch = currentDetail?.takeIf { it.bvid == item.bvid }
            val copyright = detailMatch?.copyright ?: 0
            val noReprint = detailMatch?.noReprint ?: false
            val chargingOnly = detailMatch?.chargingOnly ?: false
            if (parts.isEmpty()) {
                listOf(
                    OfflineTarget(
                        item = item,
                        copyright = copyright,
                        noReprint = noReprint,
                        chargingOnly = chargingOnly,
                    ),
                )
            } else {
                parts.map { part ->
                    OfflineTarget(
                        item = item,
                        cid = part.cid,
                        partTitle = stringResource(Res.string.video_part_label, part.ordinal, part.title),
                        copyright = copyright,
                        noReprint = noReprint,
                        chargingOnly = chargingOnly,
                    )
                }
            }
        }
        CompositionLocalProvider(LocalSidePane provides sidePane) {
        OfflineCacheSheet(
            targets = targets,
            cached = cached,
            // 档位清单来自当前这条视频的 accept_quality。队列里别的视频未必有同样的档,
            // 取流那边会自动降级(见 selectStreams),所以这里不必逐条去问。
            qualities = audioState.playInfo?.availableQualities.orEmpty(),
            defaultQuality = audioState.currentQuality,
            // 默认勾中正在播的**这一 P**,不是这条视频的第一 P:多 P 视频里用户看到第 7 P 才
            // 想起来缓存,想要的显然是第 7 P。
            // 按播放器装着的那一条取,不按队列指着的那一条:后者在换条的那段窗口里已经是新的
            // 一条,而 cid 还是上一条的,拼出来的身份哪一行都对不上。
            initialSelection = audioState.loadKey?.let {
                offlineId(it, audioState.currentCid)
            },
            onConfirm = { selected, quality ->
                cacheSheetOpen = false
                // 通知权限在**这里**要,不在开屏要:它唯一的用处是显示下载进度,而人此刻正好
                // 按下了"开始缓存"——弹窗解释得通。开屏问的话既没有语境,拒绝之后也再没有
                // 第二次自然的时机。
                //
                // **不等结果、也不因为被拒就不下载**:通知只是进度条,少了它下载照样跑完,
                // 缓存列表里也看得到进度。把功能压在一个可以被拒的权限上是本末倒置。
                requestNotificationPermission()
                onCacheSelection(selected, quality)
            },
            onDismiss = { cacheSheetOpen = false },
        )
        }
    }
}

/**
 * 竖排时「别处已看到」按系统 Toast 的惯例落在页面偏下 —— 简介/评论那一片,不是画面里。
 * 曾取 0.5(下四分之一处),视觉上悬在评论区中间,不像一条提示,像一块卡住的内容。
 *
 * `BiasAlignment` 的纵向取值 −1 是顶、0 是中、1 是底,0.8 即中点再往下八成,贴近底部而
 * 不压手势条。**用比例而不是从底边往上垫固定 dp**:屏幕高度差得远,固定 dp 在小屏上会
 * 压到底部手势条。
 */
private val ToastAnchorInDetail = BiasAlignment(horizontalBias = 0f, verticalBias = 0.8f)

/** [VideoScreen] 里 paneStates 的两个存档键。 */
private const val TabsStateKey = "tabs"
private const val CommentsStateKey = "comments"

/** 桌面端自定义标题栏下听视频页顶栏高度，避免提醒横幅压住窗口控制键。 */
private val NightListenDesktopBannerTopOffset = 64.dp


