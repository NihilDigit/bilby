package dev.bilby.ui.live

import androidx.compose.foundation.text.selection.SelectionContainer

import dev.bilby.ui.BackHandler
import dev.bilby.ui.CaptionDragHeight
import dev.bilby.ui.CaptionLeadWithDrag
import dev.bilby.ui.DesktopIslandSurface
import dev.bilby.ui.LocalIsDesktopWindow
import dev.bilby.ui.LocalWindowCaption
import dev.bilby.ui.RegisterPlayerFullscreenExit
import dev.bilby.ui.rememberCaptionSlot
import dev.bilby.ui.windowDragArea
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.DragInteraction
import kotlinx.coroutines.flow.filter
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.HeadsetOff
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import coil3.compose.LocalPlatformContext
import dev.bilby.player.PlayerHandle
import dev.bilby.resources.*
import org.jetbrains.compose.resources.StringResource
import dev.bilby.data.DanmakuPrefs
import dev.bilby.data.DanmakuPrefsEditor
import dev.bilby.data.EmoteAction
import dev.bilby.data.QualityOption
import androidx.compose.material3.IconToggleButton
import dev.bilby.ui.components.BilbyIcons
import dev.bilby.ui.components.EmotePickerPanel
import dev.bilby.ui.components.EmoteToggleButton
import dev.bilby.ui.components.ListScrollbar
import dev.bilby.ui.components.LocalPointerSource
import dev.bilby.ui.components.PrefetchNearEnd
import dev.bilby.ui.components.insertAtCursor
import dev.bilby.ui.components.rememberComplementEmotePanelHeight
import dev.bilby.ui.components.rememberLiveEmoteState
import dev.bilby.ui.components.touchOnlyPaging
import dev.bilby.ui.components.verticalWheelScrollsRow
import dev.bilby.ui.components.LocalSidePane
import dev.bilby.ui.components.MetaSeparator
import dev.bilby.ui.components.SidePaneDismissLayer
import dev.bilby.ui.components.SidePaneLayer
import dev.bilby.ui.components.rememberSidePaneState
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.Dp
import dev.bilby.data.PlayerControlId
import dev.bilby.data.PlayerLayoutPrefs
import dev.bilby.data.PlayerPanelItem
import dev.bilby.data.SideSheetPrefs
import dev.bilby.ui.player.LocalPlayerLayoutPrefs
import dev.bilby.ui.components.SplitPaneResizeHandle
import androidx.compose.runtime.CompositionLocalProvider
import dev.bilby.ui.player.PlayerTooltip
import dev.bilby.ui.video.LiveSettingsContent
import dev.bilby.ui.video.PlayerSettingsButton
import dev.bilby.ui.player.ControlBarDanmaku
import dev.bilby.ui.player.ControlBarDanmakuField
import dev.bilby.ui.player.ControlBarPlayButton
import dev.bilby.ui.video.PlayerSettingsHost
import dev.bilby.ui.video.PlayerSettingsSection
import dev.bilby.live.LiveMessage
import dev.bilby.ui.AdaptiveContent
import dev.bilby.ui.BilbyWindowSize
import dev.bilby.ui.LocalSystemActions
import dev.bilby.ui.formatTimeOfDay
import dev.bilby.ui.barsAndCutout
import dev.bilby.ui.isAtLeast
import dev.bilby.ui.rememberBilbyWindowSize
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onLongClick
import dev.bilby.ui.components.ContextMenuBox
import dev.bilby.ui.components.menuItemShape
import dev.bilby.ui.components.rememberCopyAction
import dev.bilby.ui.theme.tabular
import dev.bilby.ui.components.Avatar
import dev.bilby.ui.components.FollowButton
import dev.bilby.ui.components.ListSkeleton
import dev.bilby.ui.components.PersonRowSkeleton
import dev.bilby.ui.components.SkeletonLine
import dev.bilby.ui.components.skeleton
import androidx.compose.foundation.shape.CircleShape
import dev.bilby.ui.components.PillInputField
import androidx.compose.material.icons.filled.Share
import androidx.compose.foundation.layout.fillMaxHeight
import dev.bilby.ui.components.BiliAsyncImage
import dev.bilby.ui.components.EmptyState
import dev.bilby.ui.components.FullScreenError
import dev.bilby.ui.components.formatCount
import dev.bilby.ui.components.ListFooter
import dev.bilby.ui.components.LoadingSpinner
import dev.bilby.ui.player.ControlButton
import dev.bilby.ui.player.CenterPlayButton
import dev.bilby.ui.player.rememberIsInPipMode
import dev.bilby.ui.player.rememberPictureInPicture
import dev.bilby.ui.player.videoAspect
import androidx.compose.material.icons.filled.PictureInPictureAlt
import dev.bilby.ui.player.DanmakuButton
import dev.bilby.ui.player.MediaBackButton
import dev.bilby.ui.player.DanmakuFeed
import dev.bilby.ui.player.DanmakuFontSizeSp
import dev.bilby.ui.player.rememberLargePlayer
import dev.bilby.ui.player.PlaybackFailure
import dev.bilby.ui.player.PlayerDanmakuLayer
import dev.bilby.ui.player.PlayerGestureOptions
import dev.bilby.ui.player.PlayerShell
import dev.bilby.ui.player.PlayerVolumeControl
import dev.bilby.ui.player.PlayerIconButton
import dev.bilby.ui.player.FullscreenButton
import dev.bilby.ui.player.InlineDanmakuBarMinWidth
import dev.bilby.ui.player.playerControlBar
import dev.bilby.ui.theme.Dimens
import dev.bilby.ui.theme.Breakpoints
import dev.bilby.ui.theme.Spacing
import dev.bilby.ui.theme.FixedColors
import dev.nihildigit.danmaku.Danmaku
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import dev.bilby.stringResource
import androidx.compose.ui.unit.dp

/**
 * 直播间。
 *
 * 播放器用的是和视频页同一个 [PlayerShell],只把 seek 那一档手势关掉 —— 直播的时间轴上
 * 没有"往回拖"这回事,而方向锁定、浮层、长按加速这些两边一模一样。
 *
 * 下面三屏:滚动消息流、此刻有效的醒目留言、大航海。**没有"推荐直播"那一类东西** ——
 * 进这个页面是因为用户点了某个 UP 的直播,不是因为有人替他挑了一个。
 *
 * 消息流里混着弹幕、醒目留言、上舰和系统提示,各类的样子归 [LiveFeedRow]。**礼物、进场、
 * 进场特效、红包天选、全站广播都不显示**,那是产品决定,理由见 `docs/live-room-redesign.md` §4。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun LiveRoomScreen(
    state: LiveRoomUiState,
    danmaku: Flow<Danmaku>,
    player: PlayerHandle?,
    attached: Boolean,
    danmakuPrefs: DanmakuPrefs,
    danmakuEditor: DanmakuPrefsEditor,
    audioEnhancePrefs: dev.bilby.data.AudioEnhancePrefs = dev.bilby.data.AudioEnhancePrefs(),
    audioEnhanceEditor: dev.bilby.data.AudioEnhancePrefsEditor? = null,
    onQualityChange: (Int) -> Unit,
    /**
     * 这个直播间只要声音。**页内的临时状态**:关掉直播间就没了,不跨房间,也不写进设置。
     * 它只改变一件事——退到后台时播放不停,见 [dev.bilby.ui.live.LiveRoomRoute]。
     */
    onlyAudio: Boolean,
    onOnlyAudioChange: (Boolean) -> Unit,
    onLoadMoreGuards: () -> Unit,
    /** 发一条弹幕。直播不需要暂停,也不做本地回显(见 LiveRoomViewModel.sendDanmaku)。 */
    onSendDanmaku: (String) -> Unit,
    onSendEmoticon: (String) -> Unit = {},
    onRetry: () -> Unit,
    /**
     * 播到一半断了,而且服务的退避重试已经用完。**和 [LiveRoomUiState.error] 不是一回事**:
     * 那个说的是房间信息或流地址没取到,此刻页面上还没有画面;这个说的是画面停在了最后一帧。
     */
    playbackError: String?,
    /**
     * 重新取一次流。**失败面板上的重试和控制条上的刷新是同一个动作**,只是入口的时机不同:
     * 面板是服务放弃之后的出口,刷新按钮让人在服务还在退避、或者画面只是卡着还没算失败时
     * 先动手。所以它们共用这一对参数,而不是各接一条路。
     */
    onReloadStream: () -> Unit,
    reloadingStream: Boolean,
    /** 分享要给出 `live.bilibili.com/<roomId>`,而房间号不在 [state] 里。 */
    roomId: Long,
    swipeBrightnessVolume: Boolean = true,
    onBack: () -> Unit,
    /** 进主播的个人空间。mid 由 [state] 带,这一页不认识导航。 */
    onUserClick: (Long) -> Unit,
    /** 关注或取关主播。取关的确认框由按钮自己弹(见 FollowButton)。 */
    onToggleFollow: () -> Unit,
    panelPrefs: SideSheetPrefs? = null,
    onPanelWidthChange: (Float) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    var locked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(fullscreen) { if (!fullscreen) locked = false }
    RegisterPlayerFullscreenExit(isFullscreen = fullscreen, onExit = {
        fullscreen = false
        locked = false
    })
    var settingsOpen by remember { mutableStateOf(false) }
    var settingsOnly by remember { mutableStateOf<PlayerSettingsSection?>(null) }
    // 服务端给的是从低到高,面板里反过来:上手就该看见最好的那档。
    val sortedQualities = remember(state.qualities) { state.qualities.sortedDescending() }
    val qualityOptions = sortedQualities.map { QualityOption(it, stringResource(qualityLabel(it))) }
    val sendErrorText = state.sendError ?: state.sendErrorRes?.let { stringResource(it) }
    val system = LocalSystemActions.current
    // 画中画借全屏的布局,不借全屏的行为(转屏、藏系统栏、返回键),理由同播放页。
    val inPip = rememberIsInPipMode()
    val immersive = fullscreen || inPip
    val pip = rememberPictureInPicture()
    val share = { system.shareLiveRoom(roomId, state.title) }
    // 跟着房间走:换一个实例会让屏上已录好的弹幕全部重录。
    val imageContext = LocalPlatformContext.current
    val emoteImages = remember(roomId) { LiveEmoteImageSource(imageContext) }

    // 和普通视频页同一套返回语义:先解锁,再退出沉浸,最后才离开直播间。
    BackHandler(enabled = fullscreen) {
        if (locked) locked = false else fullscreen = false
    }

    // 和播放页同一条规则(见 VideoScreen 里那段"状态栏那一条填黑"):不垫页面底色,改在画面
    // 上方补一条黑边;宽屏或紧凑高度横屏切换两栏布局。下面的 Tab 自己躲左右和底部。
    val windowSize = rememberBilbyWindowSize()
    val density = LocalDensity.current
    val containerHeightPx = LocalWindowInfo.current.containerSize.height
    val isHeightCompact = containerHeightPx > 0 && containerHeightPx < with(density) { 480.dp.roundToPx() }
    val expandedLayout = windowSize.isAtLeast(BilbyWindowSize.Expanded) ||
        (windowSize == BilbyWindowSize.Medium && isHeightCompact)

    // 弹幕草稿归页面:底部发言栏与全屏控制条里的输入框是同一句话的两个位置,进出全屏不丢。
    // 以 State 传递,避免打字触发 LiveRoomScreen / LiveRoomTabs 重组。
    val danmakuDraftState = rememberSaveable { mutableStateOf("") }
    var danmakuFocusNonce by remember { mutableStateOf(0) }
    val bottomDanmakuFocusRequester = remember { FocusRequester() }
    val sendDanmakuDraft: () -> Unit = {
        onSendDanmaku(danmakuDraftState.value)
        danmakuDraftState.value = ""
    }

    // 画面这一块在两种排法里是同一份,只是外面的尺寸不同,见下面的 Row / Column。
    val playerPaneContent: @Composable (Modifier) -> Unit = { paneModifier ->
        Box(modifier = paneModifier.background(Color.Black)) {
            if (player != null && state.isLive && state.streamUrl != null) {
                PlayerShell(
                    player = player,
                    // 纯音频时流里根本没有视频轨,挂上画面就是一块黑。屏幕常亮也认这个值,于是
                    // 纯音频时屏幕能自己息掉(见 PlayerShell)。
                    attached = attached && !onlyAudio,
                    placeholderCoverUrl = state.coverUrl,
                    isFullscreen = fullscreen,
                    onFullscreenChange = { fullscreen = it },
                    locked = locked,
                    onLockedChange = { locked = it },
                    title = state.title,
                    fullBleed = true,
                    // 宽屏下画面只占中间一块,状态栏两端露在页面底色上,图标明暗顾不过来。
                    hideStatusBar = expandedLayout,
                    // 同播放页:渐变归壳画,弹幕才落在它上面。
                    topScrim = !fullscreen,
                    externalLoading = reloadingStream && playbackError == null,
                    // 直播既不能 seek 也不能快进:前者那条时间轴上没有往回拖这回事,后者会把
                    // 倍速设成 3x —— 在一条一直往前走的流上,那只是冲到最前沿然后卡住等数据。
                    // 亮度和音量照旧,它们跟内容是什么无关。
                    gestures = PlayerGestureOptions(
                        seek = false,
                        fastForward = false,
                        brightnessAndVolume = swipeBrightnessVolume,
                    ),
                    // 分享与高能榜人数跟控件一起显隐,同播放页:常驻的话它们一直压在画面右上角。
                    pip = inPip,
                    wheelAdjustsVolume = fullscreen || expandedLayout,
                    onToggleDanmaku = { danmakuEditor.setEnabled(!danmakuPrefs.enabled) },
                    onRequestDanmakuInput = {
                        if (fullscreen) {
                            danmakuFocusNonce++
                        } else {
                            runCatching { bottomDanmakuFocusRequester.requestFocus() }
                        }
                    },
                    // 全屏顶栏同样给画中画,理由同播放页:它只从按钮进。
                    layoutPrefs = LocalPlayerLayoutPrefs.current,
                    topBarActions = {
                        if (pip.supported) {
                            val pipLabel = stringResource(Res.string.player_pip)
                            PlayerTooltip(pipLabel, anchorAbove = false) {
                                PlayerIconButton(
                                    onClick = { pip.enter(player.videoAspect()) },
                                    icon = Icons.Filled.PictureInPictureAlt,
                                    contentDescription = pipLabel,
                                )
                            }
                        }
                    },
                    topBarControlRenderer = { control ->
                        val showBg = control.showBackground
                        when (control.id) {
                            PlayerControlId.Settings -> PlayerSettingsButton(showBackground = showBg) {
                                settingsOnly = null
                                settingsOpen = true
                            }
                            PlayerControlId.DanmakuToggle -> DanmakuButton(
                                enabled = danmakuPrefs.enabled,
                                onEnabledChange = { danmakuEditor.setEnabled(it) },
                                isFullscreen = fullscreen,
                                showBackground = showBg,
                            )
                            PlayerControlId.Volume -> PlayerVolumeControl(showBackground = showBg)
                            PlayerControlId.Fullscreen -> FullscreenButton(
                                isFullscreen = fullscreen,
                                onClick = { fullscreen = !fullscreen },
                                showBackground = showBg,
                            )
                            else -> Unit
                        }
                    },
                    embeddedTopActions = {
                        OnlineRankLabel(state.onlineRank)
                        // 画中画在分享左边,同播放页。
                        if (pip.supported) {
                            val pipLabel = stringResource(Res.string.player_pip)
                            PlayerTooltip(pipLabel, anchorAbove = false) {
                                PlayerIconButton(
                                    onClick = { pip.enter(player.videoAspect()) },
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
                    overlay = {
                        if (onlyAudio && state.coverUrl.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = AudioOnlyCoverScrimAlpha)),
                            )
                        }
                        if (!inPip || danmakuPrefs.inPip) {
                            PlayerDanmakuLayer(
                                player = player,
                                prefs = danmakuPrefs,
                                feed = DanmakuFeed.Stream(danmaku),
                                specialPool = emptyList(),
                                // 直播没有分 P,房间号就是"这池弹幕属于谁"。
                                cid = state.anchorMid,
                                fontSizeSp = DanmakuFontSizeSp.of(
                                    largePlayer = rememberLargePlayer(fullscreen),
                                    pip = inPip,
                                    scale = danmakuPrefs.fontScale,
                                ),
                                imageSource = emoteImages,
                                avoidSystemBars = !inPip,
                            )
                        }
                    },
                    controlBar = {
                        LiveControlBar(
                            isFullscreen = isFullscreen,
                            largePlayer = isFullscreen || expandedLayout,
                            playWhenReady = playWhenReady,
                            onTogglePlayPause = {
                                actions.togglePlayPause()
                                keepControlsAwake()
                            },
                            danmakuField = if (isFullscreen) {
                                ControlBarDanmaku(
                                    draft = { danmakuDraftState.value },
                                    onDraftChange = { danmakuDraftState.value = it },
                                    maxLength = LiveDanmakuMaxLength,
                                    sending = state.sendingDanmaku,
                                    error = sendErrorText?.let { stringResource(Res.string.danmaku_send_failed, it) },
                                    onSend = sendDanmakuDraft,
                                )
                            } else {
                                null
                            },
                            danmakuFocusNonce = danmakuFocusNonce,
                            // 写弹幕时控制条不自动收起,同设置面板开着时。
                            onDanmakuFieldFocusChange = { setMenuOpen(it) },
                            watched = state.watched,
                            danmakuEnabled = danmakuPrefs.enabled,
                            onDanmakuEnabledChange = {
                                danmakuEditor.setEnabled(it)
                                keepControlsAwake()
                            },
                            onOpenSettings = { section ->
                                settingsOnly = section
                                settingsOpen = true
                                // 面板开着时控件不自动收,同播放页。
                                setMenuOpen(true)
                            },
                            qualityLabel = qualityOptions.takeIf { it.size > 1 }
                                ?.firstOrNull { it.quality == state.currentQn }?.label,
                            onlyAudio = onlyAudio,
                            onOnlyAudioChange = {
                                onOnlyAudioChange(it)
                                keepControlsAwake()
                            },
                            reloading = reloadingStream,
                            onReload = {
                                onReloadStream()
                                keepControlsAwake()
                            },
                            onFullscreenToggle = { toggleFullscreen() },
                            pip = inPip,
                        )
                    },
                    // 外壳与内容的排法同播放页,见 PlayerSettingsHost。
                    panel = {
                        if (settingsOpen) setMenuOpen(true)
                        val close = {
                            settingsOpen = false
                            setMenuOpen(false)
                        }
                        PlayerSettingsHost(isFullscreen, settingsOpen, settingsOnly, onDismiss = close) {
                            LiveSettingsContent(
                                qualities = qualityOptions,
                                currentQuality = state.currentQn,
                                onQualityChange = {
                                    onQualityChange(it)
                                    keepControlsAwake()
                                },
                                danmakuPrefs = danmakuPrefs,
                                danmakuEditor = danmakuEditor,
                                audioEnhancePrefs = audioEnhancePrefs,
                                audioEnhanceEditor = audioEnhanceEditor,
                                only = settingsOnly,
                            )
                        }
                    },
                )
                // 断流之后画面停在最后一帧,除了这一块以外页面上没有任何东西说明发生了什么,
                // 也没有可按的地方。盖在画面正中,和视频页同一份(见 [PlaybackFailure])。
                if (playbackError != null) {
                    PlaybackFailure(
                        message = playbackError,
                        retrying = reloadingStream,
                        onRetry = onReloadStream,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            } else {
                LiveOffline(state, onBack = onBack, onShare = share, onRetry = onRetry)
            }

            if (!immersive && player != null && state.isLive && state.streamUrl != null) {
                // 正在直播时 PlayerShell 没有页面级返回动作,把它放在画面左上角,和普通视频页
                // 同一条返回路径;顶部渐变保证亮色画面上箭头仍有对比度。分享在壳里,跟控件走。
                MediaBackButton(onBack = onBack, scrim = false)
            }
        }
    }
    // Row 与 Column 两支各调一次就是两个位置,竖屏进全屏跨过 Expanded 时画面会整块重建,
    // 新壳头一帧不知道比例、铺满拉伸。理由同播放页的 playerPane。
    val latestPlayerPane by rememberUpdatedState(playerPaneContent)
    val playerPane = remember { movableContentOf { paneModifier: Modifier -> latestPlayerPane(paneModifier) } }

    // 主播、聊天、醒目留言、大航海。
    val infoPane: @Composable (Modifier) -> Unit = { paneModifier ->
        Column(modifier = paneModifier) {
            LiveAnchorRow(
                state = state,
                roomId = roomId,
                onUserClick = onUserClick,
                onToggleFollow = onToggleFollow,
            )
            LiveRoomTabs(
                state = state,
                roomId = roomId,
                onLoadMoreGuards = onLoadMoreGuards,
                danmakuDraft = { danmakuDraftState.value },
                onDanmakuDraftChange = { danmakuDraftState.value = it },
                sendErrorText = sendErrorText,
                onSendDanmaku = sendDanmakuDraft,
                onSendEmoticon = onSendEmoticon,
                // 双栏时开关在画面的控制条上,发言栏左端不再放一枚。
                showDanmakuToggle = !expandedLayout,
                danmakuEnabled = danmakuPrefs.enabled,
                onDanmakuEnabledChange = danmakuEditor::setEnabled,
                onUserClick = onUserClick,
                danmakuFocusRequester = bottomDanmakuFocusRequester,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        }
    }

    if (expandedLayout) {
        if (!immersive) LocalWindowCaption.current?.Host()
        // 宽屏两栏,同播放页:左栏约三分之二整列是画面,画面按比例居中在自己的黑底里;右栏是聊天,
        // 从上到下铺满,输入框一直在手边。**全屏也走这个分支**,只是右栏不组合、左栏权重给满 ——
        // 布局树的形状不变,进出全屏时播放器不会重挂。
        // 播放设置这类二级面板画在右栏里,不挡画面(见 [SidePaneState])。
        val sidePane = rememberSidePaneState()
        CompositionLocalProvider(LocalSidePane provides sidePane) {
        var containerWidth by remember { mutableStateOf(0.dp) }
        val effectiveWidth = if (containerWidth > 0.dp) containerWidth else Breakpoints.Expanded
        Box(
            modifier = modifier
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
            // 桌面端对齐详情页与首页内容岛：outer surfaceContainer 底框 + 8dp 顶栏拖拽边及四周间隙，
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
                                Modifier.windowDragArea(!locked && !sidePane.isOpen)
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
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(leftPlayerShape),
                    ) {
                        playerPane(Modifier.fillMaxSize())
                        SidePaneDismissLayer(sidePane)
                        if (desktopFramed) {
                            Spacer(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .fillMaxWidth()
                                    .padding(start = 64.dp, end = 200.dp)
                                    .height(CaptionDragHeight)
                                    .windowDragArea(!locked && !sidePane.isOpen),
                            )
                        }
                    }
                    if (!immersive) {
                        if (desktopFramed) {
                            Spacer(Modifier.width(Spacing.Tight))
                        }
                        val rightContent: @Composable () -> Unit = {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .windowInsetsPadding(
                                        WindowInsets.barsAndCutout
                                            .only(WindowInsetsSides.End + WindowInsetsSides.Vertical),
                                    ),
                            ) {
                                CompositionLocalProvider(
                                    LocalWindowCaption provides LocalWindowCaption.current.takeIf { !sidePane.isOpen },
                                ) {
                                    infoPane(Modifier.fillMaxSize())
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
        Column(modifier = modifier.fillMaxSize()) {
            if (!immersive) {
                Spacer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsTopHeight(WindowInsets.barsAndCutout)
                        .background(Color.Black),
                )
            }
            playerPane(
                if (immersive) {
                    Modifier.fillMaxSize()
                } else {
                    // widthIn 在 fillMaxWidth 之前,否则上限夹不动(见 AdaptiveContent 的说明)。
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .widthIn(max = Breakpoints.MediaWidth)
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        // **上面那条黑边只是取了 inset 的高度,没有消费它**
                        // (`windowInsetsTopHeight` 不消费)。不声明的话画面里的返回和分享会以为
                        // 自己还贴着屏幕上沿,各自再躲一次系统栏 —— 表现就是这两个按钮往画面里
                        // 掉了一条状态栏的高度。播放页在同一处写着同一行,这边漏了。
                        .consumeWindowInsets(WindowInsets.barsAndCutout)
                },
            )
            if (!immersive) {
                AdaptiveContent(
                    // 上边没有 inset 要躲,那一侧是画面;左右和底下要躲。
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(
                            WindowInsets.barsAndCutout
                                .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
                        ),
                    maxWidth = Breakpoints.ReadableWidth,
                ) {
                    infoPane(Modifier.fillMaxSize())
                }
            }
        }
    }
}

private const val AudioOnlyCoverScrimAlpha = 0.25f

/** 未开播、或者流没取到。封面配一句话,不空着一块黑。 */
@Composable
private fun LiveOffline(
    state: LiveRoomUiState,
    onBack: () -> Unit,
    onShare: () -> Unit,
    onRetry: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        if (state.coverUrl.isNotEmpty()) {
            BiliAsyncImage(
                url = state.coverUrl,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        }
        // 和正在直播时同一个位置、同一份渐变:开没开播不该改变"怎么离开这一页"。
        MediaBackButton(onBack = onBack, onShare = onShare)
        // **在等就画播放键的加载形态,不写一句"加载中"。** 播放器壳接上来时正中就是这颗键,
        // 从占位到画面不换东西,同播放页起播那一段。已经知道在播、只是播放器还没连上的那一下
        // 也算在等 —— 那时这里原先写的是"未开播",是句假话。
        val waiting = state.loading || (state.isLive && state.error == null)
        if (waiting) {
            Box(modifier = Modifier.align(Alignment.Center)) {
                CenterPlayButton(isPlaying = true, loading = true, large = false, onClick = {})
            }
            return@Box
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .align(Alignment.Center)
                .clip(MaterialTheme.shapes.small)
                .background(FixedColors.ScrimOnMedia)
                .padding(horizontal = Spacing.Cozy, vertical = Spacing.Tight),
        ) {
            Text(
                text = when {
                    // state 里存的是资源 id,见 [LiveRoomUiState.error]。
                    state.error != null -> stringResource(state.error)
                    else -> stringResource(Res.string.live_offline)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = FixedColors.OnMedia,
            )
            // 只有失败才给重试。未开播不是错误,再拉一次也还是没开播。
            if (state.error != null) {
                TextButton(onClick = onRetry) {
                    Text(stringResource(Res.string.action_retry), color = FixedColors.OnMedia)
                }
            }
        }
    }
}

/**
 * 直播的控制条:播放/暂停、刷新、人气值、弹幕开关、纯音频、清晰度、全屏。**没有进度条**,
 * 那条时间轴上没有位置可拖;也没有分 P 和队列。
 *
 * 刷新挨着播放/暂停,因为它们是同一类动作——都直接作用于"现在这一路流"。它和失败面板分工
 * 明确:面板是服务放弃之后的出口,而网不好时画面往往只是卡着,服务还没判成失败,这个按钮
 * 让人先于服务动手。
 */
@Composable
private fun LiveControlBar(
    isFullscreen: Boolean,
    /** 全屏,或双栏里的大画面。这时 chip、弹幕开关与只管弹幕的 ⚙ 都上到控制条,同播放页。 */
    largePlayer: Boolean,
    playWhenReady: Boolean,
    onTogglePlayPause: () -> Unit,
    /** 全屏时这一行里的弹幕输入框;双栏时输入框在右栏聊天底下,这里是 null。 */
    danmakuField: ControlBarDanmaku?,
    danmakuFocusNonce: Int = 0,
    onDanmakuFieldFocusChange: (Boolean) -> Unit,
    /** 「N 人看过」整句,服务端拼好的。空串就不画这一格,见 LiveRoomUiState.watched。 */
    watched: String,
    danmakuEnabled: Boolean,
    onDanmakuEnabledChange: (Boolean) -> Unit,
    /** 打开设置面板;带上一段就只开那一段,null 开整块。 */
    onOpenSettings: (PlayerSettingsSection?) -> Unit,
    /** 当前画质的档名。只有一档时为 null,全屏也不画那枚 chip。 */
    qualityLabel: String?,
    onlyAudio: Boolean,
    onOnlyAudioChange: (Boolean) -> Unit,
    /** 正在重新取流。此刻按钮换成转圈并且按不动,免得连按叠出几次请求。 */
    reloading: Boolean,
    onReload: () -> Unit,
    onFullscreenToggle: () -> Unit,
    /** 小窗:只留刷新与人数。弹幕、画质、纯音频、设置、全屏都藏起来,理由同播放页的控制条。 */
    pip: Boolean = false,
) {
    // 触屏走正中播放键；键鼠模式下将形变+强调色播放键置于最左端，不遮挡直播画面。
    val isTouchLike = LocalPointerSource.current.isTouchLike
    val layoutPrefs = LocalPlayerLayoutPrefs.current
    val activeLayout = layoutPrefs.layoutFor(isLargeOrFullscreen = largePlayer && !pip)
    val centerActive = layoutPrefs.isCenterControlsActive(isTouchLike)
    fun barBg(id: PlayerControlId): Boolean = activeLayout.bottomBar
        .filterIsInstance<PlayerPanelItem.Control>()
        .firstOrNull { it.id == id }
        ?.showBackground ?: true
    val density = LocalDensity.current
    var barWidth by remember { mutableStateOf(0.dp) }
    Box(
        Modifier
            .playerControlBar(isFullscreen, compact = pip)
            .onSizeChanged { barWidth = with(density) { it.width.toDp() } },
    ) {
        val wide = largePlayer && barWidth >= Breakpoints.StackedControlBar
        val roomy = barWidth >= InlineDanmakuBarMinWidth
        var composing by remember { mutableStateOf(false) }
        LaunchedEffect(danmakuFocusNonce) {
            if (danmakuFocusNonce > 0 && danmakuField != null) composing = true
        }
        val showField = !pip && danmakuField != null && (roomy || composing)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (!pip && activeLayout.hasInBottomBar(PlayerControlId.PlayPause) &&
                !activeLayout.isHiddenByCenter(PlayerControlId.PlayPause, centerActive)
            ) {
                ControlBarPlayButton(
                    isPlaying = playWhenReady,
                    onClick = onTogglePlayPause,
                )
            }
            // 取流中把图标换成转圈,而不是把图标置灰:置灰压在任意画面上要么看不出来,要么和
            // "这个功能不可用"撞在一起。发弹幕那个按钮是同一个做法。
            if (reloading) {
                if (pip) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(30.dp)) {
                        LoadingSpinner(size = 16.dp, color = MaterialTheme.colorScheme.onSurface)
                    }
                } else {
                    IconButton(onClick = {}, enabled = false) {
                        LoadingSpinner(color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            } else {
                val reloadLabel = stringResource(Res.string.live_refresh)
                PlayerTooltip(reloadLabel) {
                    PlayerIconButton(
                        onClick = onReload,
                        icon = Icons.Filled.Refresh,
                        contentDescription = reloadLabel,
                        compact = pip,
                    )
                }
            }
            if (!pip) PlayerVolumeControl(showBackground = barBg(PlayerControlId.Volume))
            // 拿不到就留白,不写"0 人看过" —— 那是个具体而错误的数字。宽度照占,不然弹幕按钮
            // 会在这一句到货的那一刻横着跳一下。
            if (!composing || roomy || pip) Text(
                text = watched,
                style = (if (pip) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium).tabular,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .then(if (showField) Modifier.widthIn(max = Breakpoints.StackedControlBar / 3) else Modifier.weight(1f))
                    .padding(start = if (pip) Spacing.Hair else Spacing.Tight),
            )
            if (pip) return@Row
            if (showField) {
                ControlBarDanmakuField(
                    draft = danmakuField.draft,
                    onDraftChange = danmakuField.onDraftChange,
                    maxLength = danmakuField.maxLength,
                    sending = danmakuField.sending,
                    error = danmakuField.error,
                    onSend = danmakuField.onSend,
                    onFocusChange = { focused ->
                        composing = focused
                        onDanmakuFieldFocusChange(focused)
                    },
                    autoFocus = !roomy,
                    focusRequestNonce = danmakuFocusNonce,
                    modifier = Modifier.weight(1f).padding(horizontal = Spacing.Cozy),
                )
            }
            // 排法同播放页:单栏内嵌只有 ⚙ 和全屏键,弹幕开关在底部发言栏的左端;大画面时弹幕开关、
            // 快速换画质的 chip 和只管弹幕的 ⚙ 上到这里。
            if (wide && (roomy || !composing) && qualityLabel != null) {
                val description = stringResource(Res.string.player_quality)
                PlayerTooltip(description) {
                    ControlButton(
                        expanded = false,
                        onClick = { onOpenSettings(PlayerSettingsSection.Quality) },
                        label = qualityLabel,
                        showBackground = barBg(PlayerControlId.Quality),
                        icon = { tint ->
                            Icon(Icons.Filled.HighQuality, description, tint = tint, modifier = Modifier.size(18.dp))
                        },
                    )
                }
            }
            if (danmakuField != null && !showField) {
                val description = stringResource(Res.string.danmaku_send)
                PlayerTooltip(description) {
                    PlayerIconButton(
                        onClick = { composing = true },
                        icon = Icons.Filled.Edit,
                        contentDescription = description,
                        showBackground = barBg(PlayerControlId.DanmakuInput),
                    )
                }
            }
            if (roomy || !composing) LiveAudioOnlyButton(onlyAudio, onOnlyAudioChange, isFullscreen)
            if ((wide || isFullscreen) && activeLayout.hasInBottomBar(PlayerControlId.DanmakuToggle)) {
                DanmakuButton(
                    enabled = danmakuEnabled,
                    onEnabledChange = onDanmakuEnabledChange,
                    isFullscreen = isFullscreen,
                    showBackground = barBg(PlayerControlId.DanmakuToggle),
                )
            }
            if (activeLayout.hasInBottomBar(PlayerControlId.Settings)) {
                PlayerSettingsButton(showBackground = barBg(PlayerControlId.Settings)) { onOpenSettings(null) }
            }
            if (activeLayout.hasInBottomBar(PlayerControlId.Fullscreen)) {
                FullscreenButton(
                    isFullscreen = isFullscreen,
                    onClick = onFullscreenToggle,
                    showBackground = barBg(PlayerControlId.Fullscreen),
                )
            }
        }
    }
}

/**
 * 只要声音。**换的是流本身**:服务端直接给一条纯音频流(`only_audio=1`),不是本地把画面
 * 关掉,所以省下的是那一路视频的流量和解码。
 *
 * 图标随状态换,不只靠着色区分:控制条压在任意画面上,单靠一点颜色差读不出开没开。
 */
@Composable
private fun LiveAudioOnlyButton(
    onlyAudio: Boolean,
    onOnlyAudioChange: (Boolean) -> Unit,
    isFullscreen: Boolean,
) {
    val description = stringResource(
        if (onlyAudio) Res.string.live_audio_only_off else Res.string.live_audio_only_on,
    )
    PlayerTooltip(description) {
        ControlButton(
            expanded = onlyAudio,
            onClick = { onOnlyAudioChange(!onlyAudio) },
            label = null,
            icon = { tint ->
                Icon(
                    imageVector = if (onlyAudio) Icons.Filled.Headset else Icons.Filled.HeadsetOff,
                    contentDescription = description,
                    tint = tint,
                    modifier = Modifier.size(if (isFullscreen) 22.dp else 18.dp),
                )
            },
        )
    }
}

/**
 * 主播那一行:头像、名字、这场的标题,整行进他的个人空间;行尾是关注。
 *
 * **这一页此前没有任何地方能到主播的空间**,而"这个人还发过什么"正是看直播时最容易起的
 * 念头 —— 之前只能退回上一页再从别处找他。头像和名字本来也只存在于通知栏里,页面上一个
 * 字都没有。
 *
 * 房间标题放在这里而不是画面上:全屏那条顶栏只在全屏时出现(见 §4.1b),竖屏时标题此前
 * 无处可读。
 *
 * 整行是一个语义节点(`clickable` + `role`),不是给头像单独挂点击 —— 那样读屏会把头像和
 * 名字念成两件无关的东西,而且只有那个小圆点能点(风格指南 §3)。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LiveAnchorRow(
    state: LiveRoomUiState,
    roomId: Long,
    onUserClick: (Long) -> Unit,
    onToggleFollow: () -> Unit,
) {
    val captionSlot = rememberCaptionSlot()
    val hasWindowCaption = LocalIsDesktopWindow.current
    val copy = rememberCopyAction()
    val copyTitleLabel = stringResource(Res.string.action_copy_live_title)
    val copyUpNameLabel = stringResource(Res.string.action_copy_up_name)
    val copyUidLabel = stringResource(Res.string.action_copy_uid)
    val copyRoomIdLabel = stringResource(Res.string.action_copy_room_id)
    val menuLabel = stringResource(Res.string.menu_item_actions)

    val anchorMenuItems = remember(
        state.title,
        state.anchorName,
        state.anchorMid,
        roomId,
        copyTitleLabel,
        copyUpNameLabel,
        copyUidLabel,
        copyRoomIdLabel,
    ) {
        buildList {
            if (state.title.isNotBlank()) add(copyTitleLabel to state.title)
            if (state.anchorName.isNotBlank()) add(copyUpNameLabel to state.anchorName)
            if (state.anchorMid != 0L) add(copyUidLabel to state.anchorMid.toString())
            if (roomId > 0L) add(copyRoomIdLabel to roomId.toString())
        }
    }

    val anchorIdentity: @Composable (Modifier, Dp) -> Unit = { outerModifier, endPadding ->
        ContextMenuBox(
            // mid 要到房间信息回来才有,那之前整行不跳转空间,但右键/长按仍可复制房间号等信息。
            onClick = if (state.anchorMid != 0L) ({ onUserClick(state.anchorMid) }) else null,
            menuLabel = menuLabel,
            modifier = outerModifier.then(
                if (state.anchorMid != 0L) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier,
            ),
            menu = { close ->
                anchorMenuItems.forEachIndexed { idx, (label, value) ->
                    DropdownMenuItem(
                        onClick = {
                            close()
                            copy(value)
                        },
                        text = { Text(label) },
                        leadingIcon = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                        shape = menuItemShape(idx, anchorMenuItems.size),
                    )
                }
            },
        ) { openMenu ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.Cozy),
                modifier = Modifier
                    .then(if (hasWindowCaption) Modifier else Modifier.fillMaxWidth())
                    .then(
                        if (state.anchorMid == 0L && anchorMenuItems.isNotEmpty()) {
                            Modifier
                                .semantics {
                                    onLongClick(label = menuLabel) {
                                        openMenu()
                                        true
                                    }
                                }
                                .pointerInput(openMenu) {
                                    detectTapGestures(onLongPress = { openMenu() })
                                }
                        } else {
                            Modifier
                        },
                    )
                    .padding(
                        start = Spacing.Comfortable,
                        end = endPadding,
                        top = Spacing.Tight,
                        bottom = Spacing.Tight,
                    ),
            ) {
                Avatar(url = state.anchorFace, size = Dimens.AvatarRow)
                Column(modifier = if (hasWindowCaption) Modifier.weight(1f, fill = false) else Modifier.weight(1f)) {
                    // 开播时刻跟在名字后面,整块只占两行:单独一行时它比名字和标题都短,却要多占一行高度。
                    // 名字过长时截断的是名字,时刻留着 —— 名字截掉一截还认得出是谁,时刻截掉就没了。
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = state.anchorName,
                            style = MaterialTheme.typography.bodyMediumEmphasized,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        state.liveStartedAt?.let { startedAt ->
                            Text(
                                text = MetaSeparator +
                                    stringResource(Res.string.live_started_at, formatTimeOfDay(startedAt * 1000)),
                                style = MaterialTheme.typography.labelSmall.tabular,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                    if (state.title.isNotBlank()) {
                        Text(
                            text = state.title,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (!hasWindowCaption) {
                    state.followState?.let { follow ->
                        FollowButton(state = follow, onClick = onToggleFollow, prominent = false, name = state.anchorName)
                    }
                }
            }
        }
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = captionSlot.modifier
            .fillMaxWidth()
            .padding(end = if (captionSlot.buttons != null) Spacing.Hair else 0.dp),
    ) {
        if (hasWindowCaption) {
            CaptionLeadWithDrag(
                dragEnabled = captionSlot.atTop,
                modifier = Modifier.weight(1f),
            ) {
                anchorIdentity(Modifier, Spacing.Tight)
            }
            state.followState?.let { follow ->
                Box(modifier = Modifier.padding(end = if (captionSlot.buttons != null) Spacing.Tight else Spacing.Comfortable)) {
                    FollowButton(state = follow, onClick = onToggleFollow, prominent = false, name = state.anchorName)
                }
            }
        } else {
            anchorIdentity(
                Modifier.weight(1f),
                if (captionSlot.buttons != null) Spacing.Tight else Spacing.Comfortable,
            )
        }
        captionSlot.buttons?.invoke()
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LiveRoomTabs(
    state: LiveRoomUiState,
    roomId: Long,
    onLoadMoreGuards: () -> Unit,
    danmakuDraft: () -> String,
    onDanmakuDraftChange: (String) -> Unit,
    sendErrorText: String?,
    onSendDanmaku: () -> Unit,
    onSendEmoticon: (String) -> Unit,
    showDanmakuToggle: Boolean,
    danmakuEnabled: Boolean,
    onDanmakuEnabledChange: (Boolean) -> Unit,
    onUserClick: (Long) -> Unit,
    danmakuFocusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
) {
    val pager = rememberPagerState(pageCount = { 3 })
    val scope = rememberCoroutineScope()
    val tabLabels = listOf(
        stringResource(Res.string.live_tab_chat),
        stringResource(Res.string.live_tab_super_chat),
        stringResource(Res.string.live_tab_guard),
    )
    val tabColors = ToggleButtonDefaults.colors(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        checkedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
        checkedContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    )
    Column(modifier = modifier) {
        // M3E connected ButtonGroup + ToggleButton：零红点/计数注意力标记。
        ButtonGroup(
            overflowIndicator = {},
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.Comfortable, vertical = Spacing.Tight)
                .selectableGroup(),
        ) {
            tabLabels.forEachIndexed { index, label ->
                customItem(
                    buttonGroupContent = {
                        val interactionSource = remember { MutableInteractionSource() }
                        ToggleButton(
                            checked = pager.currentPage == index,
                            onCheckedChange = { scope.launch { pager.animateScrollToPage(index) } },
                            interactionSource = interactionSource,
                            shapes = when (index) {
                                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                tabLabels.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                            },
                            colors = tabColors,
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = Spacing.Cozy),
                            modifier = Modifier
                                .weight(1f)
                                .animateWidth(interactionSource)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .semantics { role = Role.Tab },
                        ) {
                            Text(text = label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    menuContent = {},
                )
            }
        }
        // weight 而不是 fillMaxSize:在 Column 里 fillMaxSize 会让 pager 从 tab 栏下面
        // 再要一整屏,底部被推出可视区。
        HorizontalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth().touchOnlyPaging()) { page ->
            when (page) {
                0 -> ChatPane(
                    feed = state.feed,
                    sessionSuperChats = state.sessionSuperChats,
                    onUserClick = onUserClick,
                )

                1 -> SuperChatPane(
                    sessionSuperChats = state.sessionSuperChats,
                    superChatsLoading = state.superChatsLoading,
                    hasArchive = state.hasArchive,
                    onUserClick = onUserClick,
                )

                else -> GuardPane(state.guards, onLoadMoreGuards, onUserClick)
            }
        }

        // **常驻输入栏,而且在 pager 外面** —— 三屏共用一条。"在这个房间里说话"和当前看的是
        // 哪一屏无关,而它跟着 pager 走的时候,划到大航海那一屏就没法发言了,键盘还留在
        // 屏幕上。
        //
        // 不是弹出面板:播放页那边的弹幕输入要盖一层、还要暂停视频,是因为那一行按钮下面就是
        // 简介和评论,没有它的位置;直播间本来就有一条聊天栏,输入栏接在它下面读起来就是
        // "在这儿说话",和评论区是同一个形状。直播也没什么好暂停的。
        LiveDanmakuInput(
            roomId = roomId,
            draft = danmakuDraft,
            onTextChange = onDanmakuDraftChange,
            sending = state.sendingDanmaku,
            error = sendErrorText,
            // 未开播时不给输入:此刻画面是一张封面,服务端也会拒。
            enabled = state.isLive,
            onSend = onSendDanmaku,
            onSendEmoticon = onSendEmoticon,
            showDanmakuToggle = showDanmakuToggle,
            danmakuEnabled = danmakuEnabled,
            onDanmakuEnabledChange = onDanmakuEnabledChange,
            externalFocusRequester = danmakuFocusRequester,
        )
    }
}

/**
 * 高能榜人数,摆在画面右上角分享的左边。
 *
 * **没收到过这条命令就不画**,不写"高能榜 0" —— 那是个具体而错误的数字(同一条判断见
 * 「N 人看过」那一格)。这条命令进房后几秒才来,所以开场那几秒这里是空的。
 *
 * 量级折算走 [formatCount]:服务端在这条上只给数字,不像 `WATCHED_CHANGE` 给拼好的句子。
 */
@Composable
private fun OnlineRankLabel(count: Int) {
    if (count <= 0) return
    Text(
        text = stringResource(Res.string.live_online_rank, formatCount(count.toLong())),
        style = MaterialTheme.typography.labelMedium.tabular,
        color = FixedColors.OnMedia,
        modifier = Modifier.padding(end = Spacing.Hair),
    )
}

/**
 * 醒目留言那一栏。**没有底色,不占布局,浮在聊天最上面**(由调用方 align 到顶)。
 *
 * 这个位置上的横条当初被撤掉有两条理由(`docs/live-room-redesign.md` §2),现在两条都不成立:
 * "窄屏一次只露得出一张半卡片"由 chip 解掉(一个 chip 只有头像加金额,一屏排得下四五个);
 * "零与非零之间跳一次高度"由叠放解掉 —— 它根本不参与布局,聊天列表一格都不让。代价是盖住
 * 最上面那几行,而那是这一栏里最旧的几条,正在往上走,自己会走开。
 *
 * **只放生效中的那些。** 过期的进不来,否则这一栏会一直长;要看本场早前的切到那一屏。
 * 点一个 chip 在这一栏下方**原地展开完整卡片**(再点同一枚或点卡片外收起),不切走当前正在看的聊天。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SuperChatStrip(
    superChats: List<LiveMessage.SuperChat>,
    expandedId: Long?,
    onToggleExpand: (Long) -> Unit,
    onDismissExpand: () -> Unit,
    onUserClick: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 仅在下一条 SC 到期时唤醒过滤，不在未展开卡片时每秒重组整栏。
    var nowSeconds by remember { mutableStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(superChats) {
        nowSeconds = System.currentTimeMillis() / 1000
        while (true) {
            val nextExpiry = superChats.asSequence()
                .map { it.endTimeSeconds }
                .filter { it > nowSeconds }
                .minOrNull() ?: break
            delay(((nextExpiry - nowSeconds).coerceAtLeast(1L)) * 1_000L + 100L)
            nowSeconds = System.currentTimeMillis() / 1000
        }
    }
    val live = remember(superChats, nowSeconds) {
        superChats.filter { it.endTimeSeconds > nowSeconds }
    }
    LaunchedEffect(expandedId, live) {
        if (expandedId != null && live.none { it.id == expandedId }) {
            onDismissExpand()
        }
    }
    BackHandler(enabled = expandedId != null, onBack = onDismissExpand)
    if (live.isEmpty()) return
    val surfaceColor = MaterialTheme.colorScheme.surface
    val dark = surfaceColor.luminance() < DarkSurfaceLuminance
    val stripScrimColor = remember(surfaceColor) { surfaceColor.copy(alpha = StripScrimAlpha) }
    val stripFadeBrush = remember(stripScrimColor) {
        Brush.verticalGradient(listOf(stripScrimColor, Color.Transparent))
    }
    val expandedSc = live.firstOrNull { it.id == expandedId }
    val stripRowState = rememberLazyListState()
    // 托一层底。chip 本身是不透明的,乱的是**缝**:聊天正文从 chip 之间和两端穿出来,和金额
    // 混在一行里读不出哪几个字是一起的。底色压住那些缝,这一栏就成了一件东西。
    //
    // 不做背景高斯:Compose 1.12 与 material3 1.5 都没有背景模糊(`Modifier.blur` 模糊的是
    // 自己的内容),自己实现要把整个聊天列表画进 GraphicsLayer 再模糊重绘 —— 弹幕每秒都在滚,
    // 那是每帧一次全列表离屏渲染,压在正在解码的画面旁边。
    Column(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(stripScrimColor),
        ) {
            LazyRow(
                state = stripRowState,
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalWheelScrollsRow(stripRowState),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    horizontal = Spacing.Comfortable,
                    vertical = Spacing.Tight,
                ),
                horizontalArrangement = Arrangement.spacedBy(Spacing.Tight),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(live, key = { it.id }, contentType = { "sc-chip" }) { sc ->
                    SuperChatChip(
                        sc = sc,
                        palette = FixedColors.superChatPalette(sc.priceYuan, dark),
                        selected = sc.id == expandedId,
                        onClick = { onToggleExpand(sc.id) },
                    )
                }
            }
            if (expandedSc != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = Spacing.Comfortable,
                            end = Spacing.Comfortable,
                            bottom = Spacing.Tight,
                        ),
                ) {
                    SuperChatSummaryCard(
                        sc = expandedSc,
                        endTimeSeconds = expandedSc.endTimeSeconds,
                        onUserClick = onUserClick,
                        onCardClick = onDismissExpand,
                    )
                }
            }
        }
        // 底边渐隐,不留一条硬边。硬边会读成"上面是另一栏",而这一栏是浮在聊天上的 ——
        // 被盖住的那几行正在往上走,渐隐让它们走出去而不是被切断。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(StripFadeHeight)
                .background(stripFadeBrush),
        )
    }
}

/**
 * 托底的不透明度。压得住正文,又留得出"下面还有东西"这个印象 —— 全不透明会让这一栏读成
 * 一条固定的顶栏,而它其实是会自己消失的。
 */
private const val StripScrimAlpha = 0.92f

/** 底边渐隐的高度。一行聊天大约 20dp,渐隐比它短,盖住的行不会整行淡掉。 */
private val StripFadeHeight = 12.dp

/**
 * 一个 chip:头像加金额,没有昵称 —— 带上昵称一个 chip 宽一倍,一屏排不下两个,而头像本身
 * 就是"是谁"的线索。
 *
 * 底色与文字色成对取自该档位的 [FixedColors.SuperChatPalette];展开态加一圈同色描边标出当前看的是哪枚。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SuperChatChip(
    sc: LiveMessage.SuperChat,
    palette: FixedColors.SuperChatPalette,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.extraLarge,
        color = palette.container,
        contentColor = palette.onContainer,
        border = if (selected) BorderStroke(SelectedChipBorderWidth, palette.onContainer) else null,
        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = SuperChatChipMinHeight)
                .padding(start = Spacing.Tight, end = Spacing.Cozy, top = Spacing.Hair, bottom = Spacing.Hair),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.Tight),
        ) {
            Avatar(url = sc.senderFace, size = Dimens.AvatarNested)
            Text(
                text = stringResource(Res.string.live_super_chat_price, sc.priceYuan),
                style = MaterialTheme.typography.labelLargeEmphasized.tabular,
                color = palette.onContainer,
            )
        }
    }
}

private val SuperChatChipMinHeight = 36.dp
private val SelectedChipBorderWidth = 1.5.dp

/**
 * 此刻仍在有效期内的醒目留言,按到期时间从近到远排 —— 这一屏读的是"还剩多久",最快消失的
 * 那条该在最上面。进房前发出的那些由 `getMessageList` 补上(见 `LiveRoomViewModel`)。
 *
 * **到期分两层计时**:外层只在下一条 SC 过期时刻唤醒重新分组,倒计时读数归每张卡的叶子组件自己每秒更新。
 */
@Composable
private fun SuperChatPane(
    sessionSuperChats: List<LiveMessage.SuperChat>,
    superChatsLoading: Boolean,
    hasArchive: Boolean,
    onUserClick: (Long) -> Unit,
) {
    var nowSeconds by remember { mutableStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(sessionSuperChats) {
        nowSeconds = System.currentTimeMillis() / 1000
        while (true) {
            val nextExpiry = sessionSuperChats.asSequence()
                .map { it.endTimeSeconds }
                .filter { it > nowSeconds }
                .minOrNull() ?: break
            delay(((nextExpiry - nowSeconds).coerceAtLeast(1L)) * 1_000L + 100L)
            nowSeconds = System.currentTimeMillis() / 1000
        }
    }
    // 两节都从同一份日志派生(见 LiveRoomUiState.sessionSuperChats):生效中按到期时间排,
    // 最快消失的在最上面;本场早前按发出时间倒序。
    val live = remember(sessionSuperChats, nowSeconds) {
        sessionSuperChats
            .filter { it.endTimeSeconds > nowSeconds }
            .sortedBy { it.endTimeSeconds }
    }
    val earlier = remember(sessionSuperChats, nowSeconds) {
        sessionSuperChats.filter { it.endTimeSeconds <= nowSeconds }
    }
    val listState = rememberLazyListState()

    if (live.isEmpty() && earlier.isEmpty()) {
        // 正在补历史时给转圈,补完仍然空才说"暂无" —— 两者读起来完全不同,而这一屏在补历史
        // 的那一两秒里本来就是空的。
        if (superChatsLoading) {
            ListSkeleton(
                modifier = Modifier.padding(horizontal = Spacing.Comfortable, vertical = Spacing.Comfortable),
                count = SuperChatSkeletonCards,
            ) { SuperChatCardSkeleton() }
        } else {
            EmptyState(stringResource(Res.string.live_super_chat_empty), Modifier.fillMaxSize())
        }
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(Spacing.Comfortable),
            verticalArrangement = Arrangement.spacedBy(Spacing.Tight),
        ) {
            items(live, key = { superChatKey(it) }, contentType = { "sc-live" }) { sc ->
                SuperChatSummaryCard(
                    sc = sc,
                    endTimeSeconds = sc.endTimeSeconds,
                    onUserClick = onUserClick,
                )
            }

            // 本场早前那一节。**只在拿到内容时才出现**:拿不到(没开开关、这位主播没被收录、
            // 这一场没在录、任何一步失败)就是没有这一节,不解释也不报错。
            if (earlier.isNotEmpty()) {
                item(key = "earlier-header", contentType = "earlier-header") {
                    Text(
                        text = stringResource(Res.string.live_super_chat_earlier),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = Spacing.Tight),
                    )
                }
                items(earlier, key = { superChatKey(it) }, contentType = { "sc-earlier" }) { sc ->
                    SuperChatSummaryCard(
                        sc = sc,
                        endTimeSeconds = null,
                        onUserClick = onUserClick,
                    )
                }
                if (hasArchive) {
                    item(key = "earlier-source", contentType = "earlier-source") {
                        // 站外来的东西要说一句从哪来。**只在真有站外内容时说** —— 开关关着时这一节
                        // 里全是你在场期间过期的那些,标 danmakus 就是句假话(见 hasArchive)。
                        Text(
                            text = stringResource(Res.string.live_super_chat_source),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = Spacing.Tight),
                        )
                    }
                }
            }
        }
        ListScrollbar(listState, Modifier.align(Alignment.CenterEnd))
    }
}

/**
 * 醒目留言的完整卡片(汇总屏与聊天顶栏原地展开共用)。
 *
 * 底色与文字色成对取自该档位的 [FixedColors.superChatPalette],与流内那一行完全一致,
 * 比流内行多一行剩余时间读数。
 *
 * **剩余时间是数字,不是进度条。** 规范给这种已知终点的等待留的形态确实是 determinate 进度条,
 * 但一条持续跑动的进度条在直播间里就是一处一直在动的东西,而 M3 自己的可用性页写着动效要
 * "use it sparingly since motion can be distracting"。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SuperChatSummaryCard(
    sc: LiveMessage.SuperChat,
    /** 到期时间戳(秒)。**null 表示这一条早过期了**(本场早前那一节),那时不画倒计时。 */
    endTimeSeconds: Long?,
    onUserClick: (Long) -> Unit,
    onCardClick: (() -> Unit)? = null,
) {
    val copy = rememberCopyAction()
    val copyDanmakuLabel = stringResource(Res.string.action_copy_danmaku)
    val copyNicknameLabel = stringResource(Res.string.action_copy_nickname)
    val copyUidLabel = stringResource(Res.string.action_copy_uid)
    val menuLabel = stringResource(Res.string.menu_item_actions)
    val dark = MaterialTheme.colorScheme.surface.luminance() < DarkSurfaceLuminance
    val palette = FixedColors.superChatPalette(sc.priceYuan, dark)
    val scMenuItems = remember(
        sc.message,
        sc.senderName,
        sc.senderMid,
        copyDanmakuLabel,
        copyNicknameLabel,
        copyUidLabel,
    ) {
        buildList {
            if (sc.message.isNotBlank()) add(copyDanmakuLabel to sc.message)
            if (sc.senderName.isNotBlank()) add(copyNicknameLabel to sc.senderName)
            if (sc.senderMid != 0L) add(copyUidLabel to sc.senderMid.toString())
        }
    }
    ContextMenuBox(
        onClick = onCardClick,
        menuLabel = menuLabel,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .then(if (onCardClick != null) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier),
        menu = { close ->
            scMenuItems.forEachIndexed { idx, (label, value) ->
                DropdownMenuItem(
                    onClick = {
                        close()
                        copy(value)
                    },
                    text = { Text(label) },
                    leadingIcon = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                    shape = menuItemShape(idx, scMenuItems.size),
                )
            }
        },
    ) { openMenu ->
        val pointerSelectsText = onCardClick == null && !LocalPointerSource.current.isTouchLike
        Surface(
            color = palette.container,
            contentColor = palette.onContainer,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (onCardClick == null && !pointerSelectsText && scMenuItems.isNotEmpty()) {
                        Modifier
                            .semantics {
                                onLongClick(label = menuLabel) {
                                    openMenu()
                                    true
                                }
                            }
                            .pointerInput(openMenu) {
                                detectTapGestures(onLongPress = { openMenu() })
                            }
                    } else {
                        Modifier
                    },
                ),
        ) {
            Column(
                modifier = Modifier.padding(Spacing.Cozy),
                verticalArrangement = Arrangement.spacedBy(Spacing.Tight),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.Tight),
                ) {
                    SenderRow(
                        face = sc.senderFace,
                        name = sc.senderName,
                        contentColor = palette.onContainer,
                        modifier = Modifier.weight(1f),
                        onClick = { onUserClick(sc.senderMid) },
                    )
                    Text(
                        text = stringResource(Res.string.live_super_chat_price, sc.priceYuan),
                        style = MaterialTheme.typography.labelLargeEmphasized.tabular,
                        color = palette.onContainer,
                    )
                }
                val scText: @Composable () -> Unit = {
                    Text(
                        text = sc.message,
                        style = MaterialTheme.typography.bodyMediumEmphasized,
                        color = palette.onContainer,
                    )
                }
                if (pointerSelectsText) SelectionContainer(content = scText) else scText()
                endTimeSeconds?.let { expiry ->
                    SuperChatCountdown(endTimeSeconds = expiry, contentColor = palette.onContainer)
                }
            }
        }
    }
}

@Composable
private fun SuperChatCountdown(endTimeSeconds: Long, contentColor: Color) {
    var nowSeconds by remember(endTimeSeconds) { mutableStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(endTimeSeconds) {
        nowSeconds = System.currentTimeMillis() / 1000
        while (endTimeSeconds > nowSeconds) {
            delay(1_000L)
            nowSeconds = System.currentTimeMillis() / 1000
        }
    }
    Text(
        text = stringResource(Res.string.live_super_chat_remaining, formatRemaining(endTimeSeconds - nowSeconds)),
        style = MaterialTheme.typography.labelMedium.tabular,
        color = contentColor,
    )
}

/**
 * [SuperChatSummaryCard] 的占位:同一个容器、同一个内边距,头像加名字一行、留言两行。
 * 卡片之间的间隔由下边距给,[ListSkeleton] 是一列紧排的行。
 */
@Composable
private fun SuperChatCardSkeleton() {
    Column(
        modifier = Modifier
            .padding(bottom = Spacing.Tight)
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.medium)
            .padding(Spacing.Cozy),
        verticalArrangement = Arrangement.spacedBy(Spacing.Tight),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.Tight)) {
            Box(Modifier.size(Dimens.AvatarRow).skeleton(CircleShape))
            SkeletonLine(Modifier.fillMaxWidth(SkeletonNameFraction))
        }
        SkeletonLine(Modifier.fillMaxWidth())
        SkeletonLine(Modifier.fillMaxWidth(SkeletonSecondLineFraction))
    }
}

private const val SuperChatSkeletonCards = 3
private const val SkeletonNameFraction = 0.35f
private const val SkeletonSecondLineFraction = 0.6f

/**
 * 列表键。**不用 id** —— danmakus 补来的那些 id 是合成的(见 LiveRoomViewModel.toMessage),
 * 撞一次 LazyColumn 就会崩在 "Key was already used" 上。
 *
 * 三段与 LiveRoomViewModel 的去重键逐字段相同,唯一性由那份去重保证:键会撞的两条在进这份
 * 清单之前就已经并成一条。**留言要整条写进键里**,取长度不行 —— 同一个人在同一秒发两条等长
 * 的留言,去重留下两条而键相同,崩的正是这个键要避开的地方。
 */
private fun superChatKey(sc: LiveMessage.SuperChat) =
    "${sc.senderMid}-${sc.startTimeSeconds}-${sc.message}"

/** `分:秒`,秒补零。超过一小时的档位也照分钟数写下去,不另分一段小时。 */
private fun formatRemaining(seconds: Long): String {
    val safe = seconds.coerceAtLeast(0)
    return "${safe / 60}:${(safe % 60).toString().padStart(2, '0')}"
}

/**
 * 消息流。
 *
 * 弹幕、醒目留言、上舰、系统提示排在同一条流里,各类的样子归 [LiveFeedRow]。
 *
 * **发言栏不在这里,在 [LiveRoomTabs] 的 pager 外面。** 它原先是这一屏的最后一个子节点,
 * 于是划到醒目留言或大航海那两屏时它跟着划走,而"在这个房间里说话"跟当前看的是哪一屏无关;
 * 更难受的是键盘开着时划一下,输入栏走了键盘还在,屏幕底下剩一块空。
 *
 * **醒目留言此前是这一屏顶上一条横滚的卡片带,现在撤掉了。** 两个代价是实打实的:数量在零和
 * 非零之间变化时整条列表要跳一次高度;窄屏上一次只露得出一张半卡片,而横滚压在一条本来就要
 * 竖滚的列表上面。现在它在流里出现一次(不会错过),完整清单在旁边那一屏。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ChatPane(
    feed: List<LiveFeedItem>,
    sessionSuperChats: List<LiveMessage.SuperChat>,
    onUserClick: (Long) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        val listState = rememberLazyListState()
        var expandedScId by remember { mutableStateOf<Long?>(null) }
        /*
         * **只在本来就贴着底的时候跟着新消息走。** 用户往上翻是在读某一条,而这一栏每秒新增
         * 几十行,无条件跟到底等于把他刚找到的位置一次次拽走。往上翻之后列表就停在那儿,
         * 新消息在下面堆着;翻回底部,又开始跟。
         *
         * 判据留 [BottomSlack] 条余量,不是"最后一条正好可见":这段 LaunchedEffect 跑在新条目
         * 已经进列表、但布局还没跑过的那一刻,`layoutInfo` 是上一帧的,严格比较会永远判成
         * "已经离开底部",于是再也不跟。
         *
         * key 用**最新一条的 id**,不是条数:列表封顶 200 条,到顶之后条数恒为 200,拿它当
         * key 就再也不会触发了。也不在 LaunchedEffect 里 snapshotFlow `state` —— 它是普通
         * 参数不是 State 对象,块里捕获的是启动那一刻那一份。
         *
         * 用瞬时的 scrollToItem 而不是 animateScrollToItem:直播消息密集,动画每来一条就被
         * 取消重来一次,永远走不完,看上去就是不动。同一条理由让新行没有进入动画。
         */
        /*
         * **跟不跟是一个记着的意图,不是每次现算的几何。**
         *
         * 先前两版都从 `layoutInfo` 推断"此刻是不是贴着底",再决定要不要跟。那个推断在三种
         * 情况下会翻:布局还没跑过时读到的是上一帧;动画落点差几像素;列表封顶从前面挤掉旧条
         * 导致下标整体前移。每翻一次,表现都是"再也不跟了",而症状处补一个余量或补一次收口
         * 只是把下一次翻推远一点。
         *
         * 现在只记一个 [following]:用户自己拖走就置 false,滚动停在底部或者按了「回到最新」
         * 就置 true。新消息来了只问它,不问几何。
         */
        var following by remember { mutableStateOf(true) }
        // 手指一搭上就算翻走了。**程序化滚动不产生 DragInteraction**,所以这里认的确实是人做的。
        LaunchedEffect(listState) {
            listState.interactionSource.interactions.collect {
                if (it is DragInteraction.Start) following = false
            }
        }
        // 滚动停下来时如果正好在底部,就重新开始跟 —— 不管这一下是谁滚的:用户自己划回底部
        // 和按「回到最新」滚回底部,想要的是同一件事。
        LaunchedEffect(listState) {
            snapshotFlow { listState.isScrollInProgress }
                .filter { !it }
                .collect { if (!listState.canScrollForward) following = true }
        }

        val lastId = feed.lastOrNull()?.id
        /** 「回到最新」那一下要用的实时条数:按下那一刻的下标在动画走完前就过期了。 */
        val feedSize by rememberUpdatedState(feed.size.coerceAtLeast(1))
        LaunchedEffect(lastId, feed.size) {
            if (lastId != null && following) listState.scrollToItem(feed.lastIndex)
        }
        val scope = rememberCoroutineScope()
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    horizontal = Spacing.Comfortable,
                    vertical = Spacing.Tight,
                ),
                // 行之间只留间隔,不画分割线:M3 的 lists 页把 gap 定为 contained 列表的默认答案,
                // 分割线留给"没有容器、且确实需要更强分隔"的列表。重复版式的条目更是明写着可以
                // 只靠间距。
                verticalArrangement = Arrangement.spacedBy(Spacing.Hair),
            ) {
                items(
                    feed,
                    key = { it.id },
                    contentType = { it::class.simpleName },
                ) { item -> LiveFeedRow(item, onUserClick) }
            }
            ListScrollbar(listState, Modifier.align(Alignment.CenterEnd))
            if (expandedScId != null) {
                // 展开卡片外侧的透明点击区:点聊天区任意位置即收起卡片,不打断看弹幕。
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            indication = null,
                            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                        ) { expandedScId = null },
                )
            }
            // **浮在聊天上面,不占一栏。** 被盖住的是最上面那几行,也就是这一栏里最旧的几条,
            // 而它们正在往上走 —— 盖住是暂时的,自己会走开。换来的是列表一格高度都不让,
            // 有没有醒目留言都不影响读到的行数。
            SuperChatStrip(
                superChats = sessionSuperChats,
                expandedId = expandedScId,
                onToggleExpand = { id -> expandedScId = if (expandedScId == id) null else id },
                onDismissExpand = { expandedScId = null },
                onUserClick = onUserClick,
                modifier = Modifier.align(Alignment.TopCenter),
            )
            // 翻上去之后给一条回程。**不带条数** —— 一个自己会变大的数字说的是"有多少条在等你",
            // 那是风格指南 §4.2 否掉的那类注意力标记;这一颗只回答"怎么回去"。
            //
            // 用 animateScrollToItem:这一下是用户自己按的,一次滚动动画正是他要的反馈;
            // 上面跟着新消息走的那处不能用动画,理由见那段注释。
            androidx.compose.animation.AnimatedVisibility(
                visible = !following && feed.isNotEmpty(),
                enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
                exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = Spacing.Tight),
            ) {
                Surface(
                    onClick = {
                        // **先立意图,再滚。** 动画落在哪儿不再影响跟不跟 —— 就算这几百毫秒里
                        // 又来了几条、落点差在末尾之上,下一条消息也会把它接回底部。
                        following = true
                        scope.launch { listState.animateScrollToItem(feedSize - 1) }
                    },
                    shape = MaterialTheme.shapes.extraLarge,
                    // 靠容器色浮起来,不加投影:M3E 把"分层"交给色彩,而这一颗压着的是一列
                    // 深浅不一的聊天行,投影在其中一些上面几乎看不出来。
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Row(
                        // 一个图标加四个字只有 32dp 高。这一颗浮在聊天行上面,而它下面就是
                        // 可点的弹幕行:按偏一点不是"没反应",是点开了别人的头像。
                        modifier = Modifier
                            .heightIn(min = Dimens.MinTouchTarget)
                            .padding(horizontal = Spacing.Cozy, vertical = Spacing.Tight),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.Hair),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.KeyboardArrowDown,
                            contentDescription = null,
                            modifier = Modifier.size(Dimens.IconInline),
                        )
                        Text(
                            text = stringResource(Res.string.live_chat_jump_latest),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }

    }
}

/**
 * 直播间的发言栏。胶囊与私信共用一份([PillInputField]),单行:直播弹幕上限 20 字,
 * 长高没有意义。
 *
 * 草稿在发送时就清空,和评论区一样。失败时那句话没了 —— 这是评论区当初的取舍,两处保持一致
 * 比这里单独更聪明重要。
 *
 * **没有底条。** 原先外面套一层 surfaceContainer 的条,里面再放一个描边框,底部两层框;胶囊
 * 自己有底色,直接落在页面上。
 */
@Composable
private fun LiveDanmakuInput(
    roomId: Long,
    draft: () -> String,
    onTextChange: (String) -> Unit,
    sending: Boolean,
    error: String?,
    enabled: Boolean,
    onSend: () -> Unit,
    onSendEmoticon: (String) -> Unit,
    /**
     * 左端画不画弹幕开关,同视频页标签栏那一枚。全屏时这一栏不在,双栏时开关在画面的控制条上,
     * 两种情况都不画。
     */
    showDanmakuToggle: Boolean,
    danmakuEnabled: Boolean,
    onDanmakuEnabledChange: (Boolean) -> Unit,
    externalFocusRequester: FocusRequester? = null,
) {
    val focusManager = LocalFocusManager.current
    val fallbackFocusRequester = remember { FocusRequester() }
    val focusRequester = externalFocusRequester ?: fallbackFocusRequester
    val keyboard = LocalSoftwareKeyboardController.current
    val isTouchLike = LocalPointerSource.current.isTouchLike
    val complementPanelHeight = rememberComplementEmotePanelHeight()

    var emojiOpen by rememberSaveable(roomId) { mutableStateOf(false) }
    LaunchedEffect(enabled) { if (!enabled) emojiOpen = false }
    BackHandler(enabled = emojiOpen) { emojiOpen = false }
    val (emoteState, retryEmotes) = rememberLiveEmoteState(roomId = roomId, active = emojiOpen)

    val text = draft()
    var fieldValue by remember {
        mutableStateOf(TextFieldValue(text = text, selection = TextRange(text.length)))
    }
    if (fieldValue.text != text) {
        fieldValue = TextFieldValue(
            text = text,
            selection = TextRange(fieldValue.selection.start.coerceAtMost(text.length)),
        )
    }
    val updateField: (TextFieldValue) -> Unit = { next ->
        if (next.text.length <= LiveDanmakuMaxLength) {
            val changed = next.text != fieldValue.text
            fieldValue = next
            if (changed) onTextChange(next.text)
        }
    }

    val send = onSend
    Column(
        modifier = Modifier
            .imePadding()
            .fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.Cozy, vertical = Spacing.Tight),
            verticalArrangement = Arrangement.spacedBy(Spacing.Hair),
        ) {
            // 失败原因贴在输入框上面。直播间没有别的地方说这句话,而"等级不够""房间禁言"
            // 这几种失败,人得读一眼才知道下一步该干什么。
            error?.let {
                Text(
                    text = stringResource(Res.string.danmaku_send_failed, it),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = Spacing.Hair),
                )
            }
            PillInputField(
                value = fieldValue,
                onValueChange = updateField,
                placeholder = stringResource(Res.string.danmaku_input_hint),
                canSend = enabled && !sending && fieldValue.text.isNotBlank(),
                sending = sending,
                onSend = send,
                enabled = enabled,
                maxLines = 1,
                fieldModifier = Modifier
                    .focusRequester(focusRequester)
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                            keyboard?.hide()
                            focusManager.clearFocus()
                            true
                        } else {
                            false
                        }
                    },
                onFocusChange = { focused ->
                    if (focused && emojiOpen) emojiOpen = false
                },
                leading = if (showDanmakuToggle) {
                    {
                        // 开与关换的是字形,不只是颜色,同视频页那枚。
                        IconToggleButton(
                            checked = danmakuEnabled,
                            onCheckedChange = onDanmakuEnabledChange,
                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                        ) {
                            Icon(
                                imageVector = if (danmakuEnabled) BilbyIcons.Danmaku else BilbyIcons.DanmakuOff,
                                contentDescription = stringResource(Res.string.danmaku_show),
                                tint = if (danmakuEnabled) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                } else {
                    null
                },
                trailing = { focused ->
                    EmoteToggleButton(
                        open = emojiOpen,
                        enabled = enabled,
                        onToggle = {
                            if (emojiOpen) {
                                emojiOpen = false
                                focusRequester.requestFocus()
                                keyboard?.show()
                            } else {
                                emojiOpen = true
                                if (isTouchLike) focusManager.clearFocus()
                                keyboard?.hide()
                            }
                        },
                    )
                    if (focused) {
                        IconButton(
                            onClick = { focusManager.clearFocus() },
                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(Res.string.action_cancel),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
            )
        }
        if (emojiOpen) {
            EmotePickerPanel(
                state = emoteState,
                onRetry = retryEmotes,
                onSelect = { action ->
                    when (action) {
                        is EmoteAction.InsertText -> {
                            updateField(fieldValue.insertAtCursor(action.text, maxLength = LiveDanmakuMaxLength))
                        }
                        is EmoteAction.SendLiveSticker -> {
                            if (enabled && !sending) {
                                onSendEmoticon(action.emoticonUnique)
                            }
                        }
                    }
                },
                height = complementPanelHeight,
            )
        }
    }
}

/** 直播弹幕长度上限:高阶粉丝勋章最高可解锁至 40 字,内联表情占位符也按字符计。 */
private const val LiveDanmakuMaxLength = 40


@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun GuardPane(guards: LiveGuardsState, onLoadMore: () -> Unit, onUserClick: (Long) -> Unit) {
    val listState = rememberLazyListState()
    // 触底再拉下一页，携带 guards.error == null 误差门闩，防止 -412 等失败时无限重发。
    PrefetchNearEnd(
        state = listState,
        canLoad = guards.hasMore && !guards.loading && guards.error == null,
        onLoadMore = onLoadMore,
    )
    // 首屏失败给整屏错误,空列表给空态 —— 原来两种情况都只是一片什么都没有的白。
    if (guards.items.isEmpty()) {
        when {
            guards.error != null ->
                FullScreenError(stringResource(guards.error), onLoadMore, Modifier.fillMaxSize())

            !guards.loading ->
                EmptyState(stringResource(Res.string.live_guard_empty), Modifier.fillMaxSize())

            // 骨架与下面一行同尺寸:头像 AvatarRow,行高 48,行距 Cozy(上下各垫一半)。
            else -> ListSkeleton(modifier = Modifier.padding(top = Spacing.Tight)) {
                PersonRowSkeleton(
                    avatarSize = Dimens.AvatarRow,
                    verticalPadding = Spacing.Cozy / 2,
                    minHeight = Dimens.MinTouchTarget,
                )
            }
        }
        return
    }
    val itemColors = ListItemDefaults.segmentedColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    )
    val count = guards.items.size
    // M3 Expressive segmented list(见 m3-material-mirror/pages/components/lists.md):
    // 每行一块 surfaceContainer 分段,组内行间留 SegmentedGap,首尾两行各带 16dp 外圆角、中间 4dp 内圆角。
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(Spacing.Comfortable),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            itemsIndexed(
                guards.items,
                key = { _, it -> it.uid },
                contentType = { _, _ -> "guard" },
            ) { index, guard ->
                SegmentedListItem(
                    onClick = { onUserClick(guard.uid) },
                    shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
                    colors = itemColors,
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                    leadingContent = {
                        Avatar(url = guard.face, size = Dimens.AvatarRow)
                    },
                    trailingContent = {
                        GuardLevelBadge(guardLevel = guard.guardLevel)
                    },
                    content = {
                        Text(
                            text = guard.username,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
            item(key = "footer", contentType = "footer") {
                // 翻页失败不清列表,只在底下加一行重试。
                ListFooter(
                    appending = guards.loading,
                    hasMore = true,
                    hasItems = true,
                    error = guards.error?.let { stringResource(it) },
                    onRetry = onLoadMore,
                )
            }
        }
        ListScrollbar(listState, Modifier.align(Alignment.CenterEnd))
    }
}

/** 档位号到档名。取值见 PiliPlus `api.dart` 对 `getRoomPlayInfo` 的注释。 */
private fun qualityLabel(qn: Int): StringResource = when (qn) {
    30000 -> Res.string.live_quality_dolby
    20000 -> Res.string.live_quality_4k
    10000 -> Res.string.live_quality_original
    400 -> Res.string.live_quality_blu_ray
    250 -> Res.string.live_quality_ultra
    150 -> Res.string.live_quality_high
    else -> Res.string.live_quality_smooth
}
