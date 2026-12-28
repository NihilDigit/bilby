package dev.bilby.ui.night

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.PeopleAlt
import androidx.compose.material.icons.filled.WatchLater
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PeopleAlt
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WatchLater
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.NavigationRailDefaults
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.bilby.data.FavFolderDetail
import dev.bilby.data.ScheduleRule
import dev.bilby.data.WhitelistedCollectedSeason
import dev.bilby.data.WhitelistedFavFolder
import dev.bilby.data.WhitelistedUp
import dev.bilby.data.formatEpochRange
import dev.bilby.data.formatEpochTime
import dev.bilby.data.formatMinuteOfDay
import dev.bilby.data.formatNightRange
import dev.bilby.parseDurationSeconds
import dev.bilby.resources.Res
import dev.bilby.resources.collected_seasons_title
import dev.bilby.resources.fav_folder_count
import dev.bilby.resources.fav_folders_title
import dev.bilby.resources.history_title
import dev.bilby.resources.menu_item_actions
import dev.bilby.resources.night_mode_all_ups
import dev.bilby.resources.night_mode_empty_all
import dev.bilby.resources.night_mode_empty_ups
import dev.bilby.resources.night_mode_empty_videos
import dev.bilby.resources.night_mode_go_settings
import dev.bilby.resources.night_mode_hold_body
import dev.bilby.resources.night_mode_hold_title
import dev.bilby.resources.night_mode_multi_active_subtitle
import dev.bilby.resources.night_mode_open_space
import dev.bilby.resources.night_mode_search_empty
import dev.bilby.resources.night_mode_search_hint
import dev.bilby.resources.night_mode_tab_collections
import dev.bilby.resources.night_mode_tab_ups
import dev.bilby.resources.night_mode_temp_exit
import dev.bilby.resources.night_mode_until_subtitle
import dev.bilby.resources.offline_title
import dev.bilby.resources.settings_section_night_mode
import dev.bilby.resources.settings_title
import dev.bilby.resources.tab_search
import dev.bilby.resources.tab_toview
import dev.bilby.resources.video_action_toview_desc
import dev.bilby.stringResource
import dev.bilby.ui.AdaptiveListContent
import dev.bilby.ui.AdaptiveVideoGridContent
import dev.bilby.ui.BilbyWindowSize
import dev.bilby.ui.CaptionDragHeight
import dev.bilby.ui.DesktopIslandFrame
import dev.bilby.ui.DesktopIslandSurface
import dev.bilby.ui.LocalIsDesktopWindow
import dev.bilby.ui.LocalWindowCaption
import dev.bilby.ui.rememberCaptionSlot
import dev.bilby.ui.rememberIsHeightCompact
import dev.bilby.ui.windowDragArea
import dev.bilby.ui.components.Avatar
import dev.bilby.ui.components.BilbySearchTopBar
import dev.bilby.ui.components.BilbyTooltip
import dev.bilby.ui.components.ContextMenuBox
import dev.bilby.ui.components.TopBarRefreshButton
import dev.bilby.ui.components.EmptyState
import dev.bilby.ui.components.LocalPointerSource
import dev.bilby.ui.components.MetaSeparator
import dev.bilby.ui.components.PagedColumn
import dev.bilby.ui.components.PagedLayout
import dev.bilby.ui.components.RefreshBox
import dev.bilby.ui.components.RegisterPageSearch
import dev.bilby.ui.components.VideoCommonMenuItems
import dev.bilby.ui.components.VideoGridCard
import dev.bilby.ui.components.VideoRow
import dev.bilby.ui.components.VideoRowUi
import dev.bilby.ui.components.chargingBadgeText
import dev.bilby.ui.components.fadingRightEdge
import dev.bilby.ui.components.menuItemShape
import dev.bilby.ui.components.verticalWheelScrollsRow
import dev.bilby.ui.components.videoCommonMenuItemCount
import dev.bilby.ui.fav.FavFolderCover
import dev.bilby.ui.fav.FavFolderGridCard
import dev.bilby.ui.fav.FavFolderRow
import dev.bilby.ui.formatRelativeTime
import dev.bilby.ui.isAtLeast
import dev.bilby.ui.navigationBarsBottom
import dev.bilby.ui.padScaffoldExceptBottom
import dev.bilby.ui.rememberBilbyWindowSize
import dev.bilby.ui.theme.Dimens
import dev.bilby.ui.theme.tabular
import dev.bilby.ui.theme.Spacing
import dev.bilby.ui.theme.interactiveCard
import dev.bilby.ui.theme.noHoverClickable
import dev.bilby.ui.theme.tabular

/**
 * 夜间模式非模态提醒横幅：显示切入倒计时或"播完本条后进入"，并提供一键立即进入。
 */
@Composable
fun NightReminderBanner(
    text: String,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.Comfortable, vertical = Spacing.Tight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.Tight),
        ) {
            Icon(
                imageVector = Icons.Outlined.Schedule,
                contentDescription = null,
                modifier = Modifier.size(Dimens.IconInline),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium.tabular,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}

/**
 * 定时白名单生效主视图：与正常模式同构的自适应导航骨架（宽屏左侧导航轨 + 内容岛，窄屏底部
 * `ShortNavigationBar`），按白名单配置动态展示 UP 主投稿、收藏夹/合集与白名单过滤后的稍后再看。
 */
private enum class NightModeTab { Ups, Collections, ToView }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NightModeScreen(
    activeRules: List<ScheduleRule>,
    windowStartEpochMillis: Long? = null,
    windowEndEpochMillis: Long?,
    activeSlotLabel: String? = null,
    state: NightModeUiState,
    allowedFavFolders: List<WhitelistedFavFolder> = emptyList(),
    allowedCollectedSeasons: List<WhitelistedCollectedSeason> = emptyList(),
    onSelectUp: (Long?) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
    onVideoClick: (NightVideoItem) -> Unit,
    onSearchHitClick: (NightSearchHit) -> Unit = {},
    onSearchQueryChange: (String) -> Unit = {},
    onSubmitSearch: () -> Unit = {},
    onCloseSearch: () -> Unit = {},
    onAddToView: (NightVideoItem) -> Unit,
    onClearToViewNotice: () -> Unit,
    onOpenSpace: (Long) -> Unit,
    onOpenFavFolder: (WhitelistedFavFolder) -> Unit = {},
    onOpenCollectedSeason: (WhitelistedCollectedSeason) -> Unit = {},
    toViewRefreshing: Boolean = false,
    onRefreshToView: (() -> Unit)? = null,
    toViewContent: (@Composable (PaddingValues) -> Unit)? = null,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onOpenHistory: () -> Unit,
    onOpenOffline: () -> Unit,
    onOpenSettings: () -> Unit,
    onTempExit: () -> Unit,
    manual: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val currentOnClearNotice by rememberUpdatedState(onClearToViewNotice)
    var showExitHoldSheet by rememberSaveable { mutableStateOf(false) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchFocusNonce by remember { mutableIntStateOf(0) }
    val searching = searchOpen || state.appliedSearchQuery.isNotBlank()

    val hasFolders = allowedFavFolders.isNotEmpty()
    val hasSeasons = allowedCollectedSeasons.isNotEmpty()
    val hasCollections = hasFolders || hasSeasons
    val hasAnyWhitelist = state.allowedUps.isNotEmpty() || hasCollections
    if (hasAnyWhitelist) {
        RegisterPageSearch(
            onTrigger = {
                searchOpen = true
                searchFocusNonce++
            },
        )
    }

    val availableTabs = remember(state.allowedUps, allowedFavFolders, allowedCollectedSeasons, toViewContent != null) {
        buildList {
            if (state.allowedUps.isNotEmpty()) add(NightModeTab.Ups)
            if (allowedFavFolders.isNotEmpty() || allowedCollectedSeasons.isNotEmpty()) add(NightModeTab.Collections)
            if (state.allowedUps.isNotEmpty() && toViewContent != null) add(NightModeTab.ToView)
        }
    }
    var selectedTab by rememberSaveable { mutableStateOf(NightModeTab.Ups) }
    val effectiveTab = if (selectedTab in availableTabs) selectedTab else availableTabs.firstOrNull()
    val windowSize = rememberBilbyWindowSize()
    val isCompact = windowSize == BilbyWindowSize.Compact
    val wide = windowSize.isAtLeast(BilbyWindowSize.Expanded)
    val showCompactBottomBar = isCompact && !searching && availableTabs.size > 1

    state.toViewNotice?.let { notice ->
        val message = stringResource(notice.message)
        LaunchedEffect(notice.id) {
            snackbarHostState.showSnackbar(message)
            currentOnClearNotice()
        }
    }

    val singleRule = activeRules.singleOrNull()
    val topTitle = singleRule?.name?.takeIf { it.isNotBlank() }
        ?: stringResource(Res.string.settings_section_night_mode)
    val endFormatted = windowEndEpochMillis?.let { formatEpochTime(it) }
        ?: singleRule?.let { formatMinuteOfDay(it.endMinuteOfDay) }
        ?: ""
    val windowRangeFormatted = if (windowStartEpochMillis != null && windowEndEpochMillis != null) {
        formatEpochRange(windowStartEpochMillis, windowEndEpochMillis)
    } else {
        singleRule?.let { formatNightRange(it.startMinuteOfDay, it.endMinuteOfDay) }
    }
    val topSubtitle = when {
        activeRules.size > 1 && endFormatted.isNotEmpty() ->
            stringResource(Res.string.night_mode_multi_active_subtitle, activeRules.size, endFormatted)
        manual && endFormatted.isNotEmpty() ->
            stringResource(Res.string.night_mode_until_subtitle, endFormatted)
        singleRule != null && windowRangeFormatted != null ->
            if (!activeSlotLabel.isNullOrBlank()) {
                "$activeSlotLabel$MetaSeparator$windowRangeFormatted"
            } else {
                windowRangeFormatted
            }
        endFormatted.isNotEmpty() ->
            stringResource(Res.string.night_mode_until_subtitle, endFormatted)
        else -> null
    }

    val collectionsLabel = when {
        hasFolders && hasSeasons -> stringResource(Res.string.night_mode_tab_collections)
        hasFolders -> stringResource(Res.string.fav_folders_title)
        else -> stringResource(Res.string.collected_seasons_title)
    }

    val currentRefreshing = when (effectiveTab) {
        NightModeTab.Ups -> state.refreshing
        NightModeTab.ToView -> toViewRefreshing
        else -> false
    }
    val currentOnRefresh = when (effectiveTab) {
        NightModeTab.Ups -> onRefresh.takeIf { state.allowedUps.isNotEmpty() }
        NightModeTab.ToView -> onRefreshToView
        else -> null
    }

    val contentScaffold: @Composable (Modifier) -> Unit = { scaffoldModifier ->
        Scaffold(
            modifier = scaffoldModifier.nestedScroll(scrollBehavior.nestedScrollConnection),
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                if (searching) {
                    BilbySearchTopBar(
                        title = topTitle,
                        searching = true,
                        query = state.searchQuery,
                        placeholder = stringResource(Res.string.night_mode_search_hint),
                        onQueryChange = onSearchQueryChange,
                        onSearch = onSubmitSearch,
                        onOpenSearch = { searchOpen = true },
                        onCloseSearch = {
                            searchOpen = false
                            onCloseSearch()
                        },
                        onBack = {
                            searchOpen = false
                            onCloseSearch()
                        },
                        scrollBehavior = scrollBehavior,
                        focusRequestNonce = searchFocusNonce,
                    )
                } else {
                    NightHeader(
                        title = topTitle,
                        subtitle = topSubtitle,
                        refreshing = currentRefreshing,
                        onRefresh = currentOnRefresh,
                        canSearch = hasAnyWhitelist,
                        showOverflowMenu = isCompact,
                        onOpenSearch = {
                            searchOpen = true
                            searchFocusNonce++
                        },
                        onRequestTempExit = { showExitHoldSheet = true },
                        onOpenHistory = onOpenHistory,
                        onOpenOffline = onOpenOffline,
                        onOpenSettings = onOpenSettings,
                    )
                }
            },
            bottomBar = {
                if (showCompactBottomBar) {
                    ShortNavigationBar {
                        availableTabs.forEach { tab ->
                            val selected = tab == effectiveTab
                            val label = nightTabLabel(tab, collectionsLabel)
                            val icon = nightTabIcon(tab, selected)
                            ShortNavigationBarItem(
                                selected = selected,
                                onClick = { selectedTab = tab },
                                icon = { Icon(icon, contentDescription = null) },
                                label = { Text(label, maxLines = 1, softWrap = false) },
                            )
                        }
                    }
                }
            },
        ) { insets ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (showCompactBottomBar) {
                            Modifier.padding(insets)
                        } else {
                            Modifier.padScaffoldExceptBottom(insets)
                        },
                    ),
            ) {
                if (state.appliedSearchQuery.isNotBlank()) {
                    NightSearchResultsPane(
                        state = state,
                        onHitClick = onSearchHitClick,
                        onOpenSpace = onOpenSpace,
                        onRetry = onSubmitSearch,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    when (effectiveTab) {
                        null -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(Spacing.Spacious),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(Spacing.Comfortable),
                                ) {
                                    EmptyState(
                                        message = stringResource(Res.string.night_mode_empty_all),
                                        icon = Icons.Outlined.Schedule,
                                        modifier = Modifier,
                                    )
                                    FilledTonalButton(onClick = onOpenSettings) {
                                        Text(stringResource(Res.string.night_mode_go_settings))
                                    }
                                }
                            }
                        }

                        NightModeTab.Ups -> {
                            AdaptiveVideoGridContent(
                                modifier = Modifier.fillMaxSize(),
                            ) { gridCols ->
                                val useGrid = gridCols > 1
                                val effectiveColumns = GridCells.Fixed(gridCols)
                                val bottomPad = if (showCompactBottomBar) 0.dp else navigationBarsBottom()
                                val listPadding = if (useGrid) {
                                    PaddingValues(
                                        start = Spacing.Tight - GridCardOuterPadding,
                                        end = Spacing.Tight - GridCardOuterPadding,
                                        top = Spacing.Hair,
                                        bottom = Spacing.Comfortable + bottomPad,
                                    )
                                } else {
                                    PaddingValues(bottom = bottomPad)
                                }

                                RefreshBox(
                                    refreshing = state.refreshing,
                                    onRefresh = onRefresh,
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    PagedColumn(
                                        layout = PagedLayout.Grid(effectiveColumns),
                                        items = state.items,
                                        key = { it.bvid },
                                        loading = state.loading,
                                        appending = state.appending,
                                        hasMore = state.hasMore,
                                        error = state.error?.let { stringResource(it) },
                                        emptyText = stringResource(Res.string.night_mode_empty_videos),
                                        onLoadMore = onLoadMore,
                                        onRetry = onRetry,
                                        contentPadding = listPadding,
                                        header = {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(
                                                        top = Spacing.Hair,
                                                        bottom = Spacing.Hair,
                                                    ),
                                            ) {
                                                NightUpAvatarBar(
                                                    allowedUps = state.allowedUps,
                                                    selectedMid = state.selectedMid,
                                                    onSelectUp = onSelectUp,
                                                    onOpenSpace = onOpenSpace,
                                                    horizontalInset = if (useGrid) {
                                                        Spacing.Tight + GridCardOuterPadding
                                                    } else {
                                                        Spacing.Comfortable
                                                    },
                                                )
                                            }
                                        },
                                    ) { item ->
                                        NightVideoCard(
                                            item = item,
                                            showUpName = state.selectedMid == null,
                                            useGrid = useGrid,
                                            wide = wide || useGrid,
                                            onClick = { onVideoClick(item) },
                                            onOpenSpace = onOpenSpace,
                                            onAddToView = { onAddToView(item) },
                                            modifier = if (useGrid) Modifier.padding(GridCardOuterPadding) else Modifier,
                                        )
                                    }
                                }
                            }
                        }

                        NightModeTab.Collections -> {
                            NightCollectionsTab(
                                folders = allowedFavFolders,
                                seasons = allowedCollectedSeasons,
                                onOpenFolder = onOpenFavFolder,
                                onOpenSeason = onOpenCollectedSeason,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        NightModeTab.ToView -> {
                            val bottomPad = if (showCompactBottomBar) 0.dp else navigationBarsBottom()
                            toViewContent?.invoke(PaddingValues(bottom = bottomPad))
                        }
                    }
                }
            }
        }
    }

    if (isCompact) {
        DesktopIslandFrame {
            contentScaffold(modifier.fillMaxSize())
        }
    } else {
        LocalWindowCaption.current?.Host()
        val desktopFramed = LocalIsDesktopWindow.current
        val isHeightCompact = rememberIsHeightCompact()
        Column(
            modifier = modifier
                .fillMaxSize()
                .then(
                    if (desktopFramed) {
                        Modifier.background(MaterialTheme.colorScheme.surfaceContainer)
                    } else {
                        Modifier
                    },
                ),
        ) {
            if (desktopFramed) {
                Spacer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(Spacing.Tight)
                        .windowDragArea(),
                )
            }
            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                NightNavigationRail(
                    availableTabs = availableTabs,
                    selectedTab = effectiveTab,
                    collectionsLabel = collectionsLabel,
                    isHeightCompact = isHeightCompact,
                    desktopFramed = desktopFramed,
                    onSelectTab = { tab ->
                        if (searching) {
                            searchOpen = false
                            onCloseSearch()
                        }
                        selectedTab = tab
                    },
                    onOpenHistory = onOpenHistory,
                    onOpenOffline = onOpenOffline,
                    onOpenSettings = onOpenSettings,
                )
                if (desktopFramed) {
                    DesktopIslandSurface(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .padding(end = Spacing.Tight, bottom = Spacing.Tight),
                    ) {
                        contentScaffold(Modifier.fillMaxSize())
                    }
                } else {
                    contentScaffold(Modifier.weight(1f))
                }
            }
        }
    }

    if (showExitHoldSheet) {
        NightExitHoldSheet(
            title = stringResource(Res.string.night_mode_hold_title),
            body = endFormatted.takeIf { it.isNotEmpty() }?.let {
                stringResource(Res.string.night_mode_hold_body, it)
            },
            onCompleted = {
                showExitHoldSheet = false
                onTempExit()
            },
            onDismiss = { showExitHoldSheet = false },
        )
    }
}

@Composable
private fun nightTabLabel(tab: NightModeTab, collectionsLabel: String): String = when (tab) {
    NightModeTab.Ups -> stringResource(Res.string.night_mode_tab_ups)
    NightModeTab.Collections -> collectionsLabel
    NightModeTab.ToView -> stringResource(Res.string.tab_toview)
}

private fun nightTabIcon(tab: NightModeTab, selected: Boolean) = when (tab) {
    NightModeTab.Ups -> if (selected) Icons.Filled.PeopleAlt else Icons.Outlined.PeopleAlt
    NightModeTab.Collections -> if (selected) Icons.Filled.CollectionsBookmark else Icons.Outlined.CollectionsBookmark
    NightModeTab.ToView -> if (selected) Icons.Filled.WatchLater else Icons.Outlined.WatchLater
}

private val NightRailWidth = 80.dp
private val NightRailCompactHeightDesktop = 500.dp
private val NightRailCompactHeightInset = 540.dp

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NightHeader(
    title: String,
    subtitle: String?,
    refreshing: Boolean,
    onRefresh: (() -> Unit)?,
    canSearch: Boolean,
    showOverflowMenu: Boolean,
    onOpenSearch: () -> Unit,
    onRequestTempExit: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenOffline: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    LocalWindowCaption.current?.Host()
    val captionSlot = rememberCaptionSlot()
    Row(
        modifier = captionSlot.modifier
            .fillMaxWidth()
            .windowInsetsPadding(TopAppBarDefaults.windowInsets)
            .heightIn(min = dev.bilby.ui.theme.Dimens.MinTouchTarget)
            .padding(
                start = Spacing.Comfortable,
                end = if (captionSlot.buttons != null) Spacing.Hair else Spacing.Tight,
                top = Spacing.Tight,
                bottom = Spacing.Hair,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.windowDragArea(captionSlot.atTop)) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmallEmphasized,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium.tabular,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onRefresh != null) {
            TopBarRefreshButton(
                refreshing = refreshing,
                onRefresh = onRefresh,
                modifier = Modifier.padding(start = Spacing.Hair),
            )
        }
        Spacer(
            modifier = Modifier
                .weight(1f)
                .height(CaptionDragHeight)
                .windowDragArea(captionSlot.atTop),
        )
        if (canSearch) {
            val searchLabel = stringResource(Res.string.tab_search)
            BilbyTooltip(text = searchLabel, shortcut = "Ctrl+F") {
                IconButton(onClick = onOpenSearch) {
                    Icon(Icons.Outlined.Search, contentDescription = searchLabel)
                }
            }
        }
        TextButton(onClick = onRequestTempExit) {
            Text(
                text = stringResource(Res.string.night_mode_temp_exit),
                maxLines = 1,
                softWrap = false,
            )
        }
        if (showOverflowMenu) {
            var overflowOpen by remember { mutableStateOf(false) }
            val moreLabel = stringResource(Res.string.menu_item_actions)
            Box {
                BilbyTooltip(text = moreLabel) {
                    IconButton(onClick = { overflowOpen = true }) {
                        Icon(Icons.Outlined.MoreVert, contentDescription = moreLabel)
                    }
                }
                DropdownMenu(
                    expanded = overflowOpen,
                    onDismissRequest = { overflowOpen = false },
                    shape = MenuDefaults.shape,
                    containerColor = MenuDefaults.containerColor,
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.history_title)) },
                        leadingIcon = { Icon(Icons.Outlined.History, contentDescription = null) },
                        shape = menuItemShape(0, 3),
                        onClick = {
                            overflowOpen = false
                            onOpenHistory()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.offline_title)) },
                        leadingIcon = { Icon(Icons.Outlined.DownloadForOffline, contentDescription = null) },
                        shape = menuItemShape(1, 3),
                        onClick = {
                            overflowOpen = false
                            onOpenOffline()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.settings_title)) },
                        leadingIcon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                        shape = menuItemShape(2, 3),
                        onClick = {
                            overflowOpen = false
                            onOpenSettings()
                        },
                    )
                }
            }
        }
        captionSlot.buttons?.invoke()
    }
}

@Composable
private fun NightNavigationRail(
    availableTabs: List<NightModeTab>,
    selectedTab: NightModeTab?,
    collectionsLabel: String,
    isHeightCompact: Boolean,
    desktopFramed: Boolean,
    onSelectTab: (NightModeTab) -> Unit,
    onOpenHistory: () -> Unit,
    onOpenOffline: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val containerHeightDp = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val compactHeightThreshold = if (desktopFramed) NightRailCompactHeightDesktop else NightRailCompactHeightInset
    val compactRailLayout = isHeightCompact || containerHeightDp < compactHeightThreshold
    val railInsets = if (desktopFramed) WindowInsets(0) else NavigationRailDefaults.windowInsets
    val verticalInset = if (compactRailLayout) Spacing.Hair else Spacing.Cozy
    val scrollModifier = if (compactRailLayout) {
        Modifier.verticalScroll(rememberScrollState())
    } else {
        Modifier
    }
    Surface(
        color = if (desktopFramed) Color.Transparent else NavigationRailDefaults.ContainerColor,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .fillMaxHeight()
            .width(NightRailWidth),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(railInsets)
                .then(scrollModifier)
                .padding(top = verticalInset, bottom = verticalInset),
        ) {
            if (!compactRailLayout) {
                Spacer(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .then(if (desktopFramed) Modifier.windowDragArea() else Modifier),
                )
            }
            if (availableTabs.size > 1) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(if (compactRailLayout) Spacing.Hair else Spacing.Tight),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    availableTabs.forEach { tab ->
                        val selected = tab == selectedTab
                        val label = nightTabLabel(tab, collectionsLabel)
                        NavigationRailItem(
                            selected = selected,
                            onClick = { onSelectTab(tab) },
                            icon = { Icon(nightTabIcon(tab, selected), contentDescription = null) },
                            label = { Text(label, maxLines = 1, softWrap = false) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            if (compactRailLayout) {
                Spacer(Modifier.height(Spacing.Tight))
            } else {
                Spacer(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .then(if (desktopFramed) Modifier.windowDragArea() else Modifier),
                )
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.Hair),
            ) {
                val historyLabel = stringResource(Res.string.history_title)
                BilbyTooltip(text = historyLabel) {
                    IconButton(onClick = onOpenHistory) {
                        Icon(Icons.Outlined.History, contentDescription = historyLabel)
                    }
                }
                val offlineLabel = stringResource(Res.string.offline_title)
                BilbyTooltip(text = offlineLabel) {
                    IconButton(onClick = onOpenOffline) {
                        Icon(Icons.Outlined.DownloadForOffline, contentDescription = offlineLabel)
                    }
                }
                val settingsLabel = stringResource(Res.string.settings_title)
                BilbyTooltip(text = settingsLabel, shortcut = "Ctrl+,") {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Outlined.Settings, contentDescription = settingsLabel)
                    }
                }
            }
        }
    }
}

private val NightAvatarSize = 48.dp
private val NightAvatarSlotWidth = 68.dp
private val NightGridMaxCellWidth = 300.dp
private val NightGridHalfGap = 6.dp

@Composable
private fun NightUpAvatarBar(
    allowedUps: List<WhitelistedUp>,
    selectedMid: Long?,
    onSelectUp: (Long?) -> Unit,
    onOpenSpace: (Long) -> Unit,
    horizontalInset: androidx.compose.ui.unit.Dp = Spacing.Comfortable,
) {
    val colors = MaterialTheme.colorScheme
    val rowScrollState = rememberScrollState()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(Spacing.Tight),
            modifier = Modifier
                .weight(1f)
                .fadingRightEdge()
                .verticalWheelScrollsRow(rowScrollState)
                .horizontalScroll(rowScrollState)
                .padding(horizontal = horizontalInset, vertical = Spacing.Hair),
        ) {
            if (allowedUps.size > 1) {
                val allSelected = selectedMid == null
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.Hair),
                    modifier = Modifier
                        .width(NightAvatarSlotWidth)
                        .clip(MaterialTheme.shapes.medium)
                        .clickable(role = Role.Button, onClick = { onSelectUp(null) })
                        .padding(vertical = Spacing.Hair),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(NightAvatarSize)
                            .clip(CircleShape)
                            .background(if (allSelected) colors.secondaryContainer else colors.surfaceContainerHigh)
                            .then(
                                if (allSelected) {
                                    Modifier.border(2.dp, colors.primary, CircleShape)
                                } else {
                                    Modifier
                                },
                            ),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PeopleAlt,
                            contentDescription = null,
                            tint = if (allSelected) colors.onSecondaryContainer else colors.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = stringResource(Res.string.night_mode_all_ups),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (allSelected) colors.primary else colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            allowedUps.forEach { up ->
                val selected = selectedMid == up.mid
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.Hair),
                    modifier = Modifier
                        .width(NightAvatarSlotWidth)
                        .clip(MaterialTheme.shapes.medium)
                        .clickable(role = Role.Button, onClick = { onSelectUp(up.mid) })
                        .padding(vertical = Spacing.Hair),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(NightAvatarSize)
                            .clip(CircleShape)
                            .then(
                                if (selected) {
                                    Modifier.border(2.dp, colors.primary, CircleShape)
                                } else {
                                    Modifier
                                },
                            ),
                    ) {
                        Avatar(url = up.faceUrl, size = NightAvatarSize)
                    }
                    Text(
                        text = up.name,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) colors.primary else colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        if (selectedMid != null) {
            TextButton(
                onClick = { onOpenSpace(selectedMid) },
                modifier = Modifier.padding(end = Spacing.Tight),
            ) {
                Text(stringResource(Res.string.night_mode_open_space))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NightSearchResultsPane(
    state: NightModeUiState,
    onHitClick: (NightSearchHit) -> Unit,
    onOpenSpace: (Long) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AdaptiveVideoGridContent(modifier = modifier) { gridCols ->
        val useGrid = gridCols > 1
        val effectiveColumns = GridCells.Fixed(gridCols)
        val listPadding = if (useGrid) {
            PaddingValues(
                start = Spacing.Tight - GridCardOuterPadding,
                end = Spacing.Tight - GridCardOuterPadding,
                top = Spacing.Tight,
                bottom = Spacing.Comfortable + navigationBarsBottom(),
            )
        } else {
            PaddingValues(bottom = navigationBarsBottom())
        }
        PagedColumn(
            layout = PagedLayout.Grid(effectiveColumns),
            items = state.searchResults,
            key = { it.bvid },
            loading = state.searchLoading,
            appending = false,
            hasMore = false,
            error = state.searchError?.let { stringResource(it) },
            emptyText = stringResource(Res.string.night_mode_search_empty),
            onLoadMore = {},
            onRetry = onRetry,
            contentPadding = listPadding,
        ) { hit ->
            val ui = VideoRowUi(
                title = hit.title,
                coverUrl = hit.coverUrl,
                durationText = hit.durationText,
                upName = hit.upName.ifBlank { hit.sourceLabel },
                dateText = hit.sourceLabel.takeIf { it != hit.upName && it.isNotBlank() },
            )
            if (useGrid) {
                VideoGridCard(
                    ui = ui,
                    onClick = { onHitClick(hit) },
                    onUpClick = hit.upMid.takeIf { it > 0L }?.let { mid -> { onOpenSpace(mid) } },
                    modifier = Modifier.padding(GridCardOuterPadding),
                )
            } else {
                VideoRow(
                    item = ui,
                    onClick = { onHitClick(hit) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NightCollectionsTab(
    folders: List<WhitelistedFavFolder>,
    seasons: List<WhitelistedCollectedSeason>,
    onOpenFolder: (WhitelistedFavFolder) -> Unit,
    onOpenSeason: (WhitelistedCollectedSeason) -> Unit,
    modifier: Modifier = Modifier,
) {
    val showSectionHeaders = folders.isNotEmpty() && seasons.isNotEmpty()
    val density = LocalDensity.current
    var listWidth by remember { mutableStateOf(0.dp) }
    Box(
        modifier = modifier.onSizeChanged { with(density) { listWidth = it.width.toDp() } },
    ) {
        AdaptiveListContent(
            modifier = Modifier.fillMaxSize(),
            maxCellWidth = NightGridMaxCellWidth,
        ) { columns ->
            val multiColumn = columns != GridCells.Fixed(1) &&
                (listWidth == 0.dp || listWidth >= Dimens.VideoGridMinCellWidth * 2)
            val effectiveColumns = if (multiColumn) columns else GridCells.Fixed(1)
            val contentPadding = if (multiColumn) {
                PaddingValues(
                    start = Spacing.Comfortable - NightGridHalfGap,
                    top = Spacing.Tight,
                    end = Spacing.Comfortable - NightGridHalfGap,
                    bottom = Spacing.Comfortable + navigationBarsBottom(),
                )
            } else {
                PaddingValues(top = Spacing.Tight, bottom = Spacing.Comfortable + navigationBarsBottom())
            }
            LazyVerticalGrid(
                columns = effectiveColumns,
                contentPadding = contentPadding,
                modifier = Modifier.fillMaxSize(),
            ) {
                if (folders.isNotEmpty()) {
                    if (showSectionHeaders) {
                        item(key = "header-favs", span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                text = stringResource(Res.string.fav_folders_title),
                                style = MaterialTheme.typography.titleMediumEmphasized,
                                modifier = Modifier.padding(
                                    horizontal = if (multiColumn) NightGridHalfGap else Spacing.Comfortable,
                                    vertical = Spacing.Tight,
                                ),
                            )
                        }
                    }
                    items(folders, key = { "fav:${it.id}" }) { folder ->
                        val detail = FavFolderDetail(
                            id = folder.id,
                            title = folder.title,
                            intro = "",
                            count = folder.count,
                            attr = 0,
                            coverUrl = folder.coverUrl,
                        )
                        if (multiColumn) {
                            FavFolderGridCard(
                                folder = detail,
                                onClick = { onOpenFolder(folder) },
                                modifier = Modifier.padding(NightGridHalfGap),
                            )
                        } else {
                            FavFolderRow(
                                folder = detail,
                                onClick = { onOpenFolder(folder) },
                            )
                        }
                    }
                }
                if (seasons.isNotEmpty()) {
                    if (showSectionHeaders) {
                        item(key = "header-seasons", span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                text = stringResource(Res.string.collected_seasons_title),
                                style = MaterialTheme.typography.titleMediumEmphasized,
                                modifier = Modifier.padding(
                                    start = if (multiColumn) NightGridHalfGap else Spacing.Comfortable,
                                    end = if (multiColumn) NightGridHalfGap else Spacing.Comfortable,
                                    top = Spacing.Comfortable,
                                    bottom = Spacing.Tight,
                                ),
                            )
                        }
                    }
                    items(seasons, key = { "season:${it.isSeason}:${it.id}" }) { season ->
                        val countText = stringResource(Res.string.fav_folder_count, season.mediaCount)
                        val meta = if (season.upName.isNotBlank()) {
                            "${season.upName}$MetaSeparator$countText"
                        } else {
                            countText
                        }
                        if (multiColumn) {
                            Column(
                                modifier = Modifier
                                    .padding(NightGridHalfGap)
                                    .fillMaxWidth()
                                    .interactiveCard(
                                        shape = MaterialTheme.shapes.large,
                                        baseColor = Color.Transparent,
                                        enableScale = false,
                                    )
                                    .noHoverClickable(role = Role.Button, onClick = { onOpenSeason(season) })
                                    .padding(Spacing.Tight),
                            ) {
                                FavFolderCover(
                                    url = season.coverUrl,
                                    count = season.mediaCount,
                                    showLip = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Spacer(Modifier.height(Spacing.Tight))
                                Text(
                                    text = season.title,
                                    style = MaterialTheme.typography.titleSmallEmphasized,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = meta,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .interactiveCard(
                                        shape = MaterialTheme.shapes.large,
                                        baseColor = Color.Transparent,
                                        enableScale = false,
                                    )
                                    .noHoverClickable(role = Role.Button, onClick = { onOpenSeason(season) })
                                    .padding(horizontal = Spacing.Comfortable, vertical = Spacing.Tight),
                                horizontalArrangement = Arrangement.spacedBy(Spacing.Cozy),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                FavFolderCover(
                                    url = season.coverUrl,
                                    count = season.mediaCount,
                                    showLip = true,
                                    modifier = Modifier.width(Dimens.ListCoverWidth),
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(Spacing.Hair),
                                ) {
                                    Text(
                                        text = season.title,
                                        style = MaterialTheme.typography.titleSmallEmphasized,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = meta,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NightVideoCard(
    item: NightVideoItem,
    showUpName: Boolean,
    useGrid: Boolean,
    wide: Boolean,
    onClick: () -> Unit,
    onOpenSpace: (Long) -> Unit,
    onAddToView: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ui = VideoRowUi(
        title = item.video.title,
        coverUrl = item.video.coverUrl,
        durationText = item.video.durationText,
        upName = item.up.name.takeIf { showUpName },
        upFaceUrl = item.up.faceUrl.takeIf { showUpName && it.isNotEmpty() },
        dateText = formatRelativeTime(item.video.publishedAtEpochSeconds),
        playText = item.video.playCountText,
        danmakuText = item.video.danmakuCountText,
        typeBadge = chargingBadgeText(item.video.chargingOnly),
    )
    val durationSeconds = parseDurationSeconds(item.video.durationText)
    val menuItems: @Composable ColumnScope.(close: () -> Unit) -> Unit = { close ->
        val commonCount = videoCommonMenuItemCount(
            bvid = item.bvid,
            upMid = item.up.mid,
            onOpenUpSpace = onOpenSpace,
            title = item.video.title,
        )
        val totalCount = 1 + commonCount
        DropdownMenuItem(
            onClick = {
                close()
                onAddToView()
            },
            text = { Text(stringResource(Res.string.video_action_toview_desc)) },
            leadingIcon = { Icon(Icons.Outlined.WatchLater, contentDescription = null) },
            shape = menuItemShape(0, totalCount),
        )
        VideoCommonMenuItems(
            bvid = item.bvid,
            title = item.video.title,
            close = close,
            upMid = item.up.mid,
            onOpenUpSpace = onOpenSpace,
            coverUrl = item.video.coverUrl,
            upName = item.up.name,
            durationSeconds = durationSeconds,
            startIndex = 1,
            totalCount = totalCount,
        )
    }

    var menuOpen by remember { mutableStateOf(false) }
    val isTouch = LocalPointerSource.current.isTouchLike
    val actionsLabel = stringResource(Res.string.menu_item_actions)
    val overflowSlot: (@Composable () -> Unit)? = if (wide) {
        null
    } else {
        {
            Box {
                BilbyTooltip(text = actionsLabel) {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(
                            Icons.Outlined.MoreVert,
                            contentDescription = actionsLabel,
                        )
                    }
                }
                val popup: @Composable () -> Unit = {
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                        shape = MenuDefaults.shape,
                        containerColor = MenuDefaults.containerColor,
                    ) {
                        menuItems { menuOpen = false }
                    }
                }
                if (isTouch) {
                    popup()
                } else {
                    MaterialExpressiveTheme(
                        colorScheme = MaterialTheme.colorScheme,
                        motionScheme = NightDesktopMenuMotionScheme,
                        typography = MaterialTheme.typography,
                        shapes = MaterialTheme.shapes,
                        content = popup,
                    )
                }
            }
        }
    }

    ContextMenuBox(
        onClick = null,
        menuLabel = actionsLabel,
        modifier = modifier,
        menu = menuItems,
    ) { openMenu ->
        if (useGrid) {
            VideoGridCard(
                ui = ui,
                onClick = onClick,
                onLongClick = openMenu,
                onUpClick = if (showUpName) ({ onOpenSpace(item.up.mid) }) else null,
                overflow = overflowSlot,
            )
        } else {
            VideoRow(
                item = ui,
                onClick = onClick,
                onLongClick = openMenu,
                overflow = overflowSlot,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private object NightDesktopMenuMotionScheme : MotionScheme {
    override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = tween(80)
    override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = tween(80)
    override fun <T> slowEffectsSpec(): FiniteAnimationSpec<T> = tween(80)
}

private val GridCardOuterPadding = 2.dp
