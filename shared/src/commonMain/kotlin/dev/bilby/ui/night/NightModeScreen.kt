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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PeopleAlt
import androidx.compose.material.icons.outlined.Schedule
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
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.bilby.data.FavFolderDetail
import dev.bilby.data.ScheduleRule
import dev.bilby.data.WhitelistedCollectedSeason
import dev.bilby.data.WhitelistedFavFolder
import dev.bilby.data.WhitelistedUp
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
import dev.bilby.resources.night_mode_tab_ups
import dev.bilby.resources.night_mode_temp_exit
import dev.bilby.resources.night_mode_until_subtitle
import dev.bilby.resources.offline_title
import dev.bilby.resources.settings_section_night_mode
import dev.bilby.resources.settings_title
import dev.bilby.resources.video_action_toview_desc
import dev.bilby.stringResource
import dev.bilby.ui.AdaptiveListContent
import dev.bilby.ui.AdaptiveVideoGridContent
import dev.bilby.ui.BilbyWindowSize
import dev.bilby.ui.components.Avatar
import dev.bilby.ui.components.BilbyTooltip
import dev.bilby.ui.components.BilbyTopBar
import dev.bilby.ui.components.ContextMenuBox
import dev.bilby.ui.components.EmptyState
import dev.bilby.ui.components.LocalPointerSource
import dev.bilby.ui.components.MetaSeparator
import dev.bilby.ui.components.PagedColumn
import dev.bilby.ui.components.PagedLayout
import dev.bilby.ui.components.RefreshBox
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
 * 定时白名单生效主视图：继承全局主题外观，无底栏、无侧边导航、无动态/直播/搜索，
 * 仅展示当前生效白名单 UP 主的点播投稿与离线缓存入口。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
private enum class NightModeTab { Ups, FavFolders, CollectedSeasons }

@Composable
fun NightModeScreen(
    activeRules: List<ScheduleRule>,
    windowEndEpochMillis: Long?,
    state: NightModeUiState,
    allowedFavFolders: List<WhitelistedFavFolder> = emptyList(),
    allowedCollectedSeasons: List<WhitelistedCollectedSeason> = emptyList(),
    onSelectUp: (Long?) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
    onVideoClick: (NightVideoItem) -> Unit,
    onAddToView: (NightVideoItem) -> Unit,
    onClearToViewNotice: () -> Unit,
    onOpenSpace: (Long) -> Unit,
    onOpenFavFolder: (WhitelistedFavFolder) -> Unit = {},
    onOpenCollectedSeason: (WhitelistedCollectedSeason) -> Unit = {},
    onOpenHistory: () -> Unit,
    onOpenOffline: () -> Unit,
    onOpenSettings: () -> Unit,
    onTempExit: () -> Unit,
    manual: Boolean = false,
    bottomOverlay: @Composable BoxScope.() -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val snackbarHostState = remember { SnackbarHostState() }
    val currentOnClearNotice by rememberUpdatedState(onClearToViewNotice)
    var showExitHoldSheet by rememberSaveable { mutableStateOf(false) }

    val availableTabs = remember(state.allowedUps, allowedFavFolders, allowedCollectedSeasons) {
        buildList {
            if (state.allowedUps.isNotEmpty()) add(NightModeTab.Ups)
            if (allowedFavFolders.isNotEmpty()) add(NightModeTab.FavFolders)
            if (allowedCollectedSeasons.isNotEmpty()) add(NightModeTab.CollectedSeasons)
        }
    }
    var selectedTab by rememberSaveable { mutableStateOf(NightModeTab.Ups) }
    val effectiveTab = if (selectedTab in availableTabs) selectedTab else availableTabs.firstOrNull()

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
    val topSubtitle = when {
        activeRules.size > 1 && endFormatted.isNotEmpty() ->
            stringResource(Res.string.night_mode_multi_active_subtitle, activeRules.size, endFormatted)
        manual && endFormatted.isNotEmpty() ->
            stringResource(Res.string.night_mode_until_subtitle, endFormatted)
        singleRule != null ->
            formatNightRange(singleRule.startMinuteOfDay, singleRule.endMinuteOfDay)
        endFormatted.isNotEmpty() ->
            stringResource(Res.string.night_mode_until_subtitle, endFormatted)
        else -> null
    }

    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            BilbyTopBar(
                title = topTitle,
                subtitle = topSubtitle,
                scrollBehavior = scrollBehavior,
                refreshing = state.refreshing,
                onRefresh = onRefresh.takeIf { effectiveTab == NightModeTab.Ups && state.allowedUps.isNotEmpty() },
                actions = {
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
                    TextButton(onClick = { showExitHoldSheet = true }) {
                        Text(stringResource(Res.string.night_mode_temp_exit))
                    }
                    val settingsLabel = stringResource(Res.string.settings_title)
                    BilbyTooltip(text = settingsLabel, shortcut = "Ctrl+,") {
                        IconButton(onClick = onOpenSettings) {
                            Icon(Icons.Outlined.Settings, contentDescription = settingsLabel)
                        }
                    }
                },
            )
        },
    ) { insets ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padScaffoldExceptBottom(insets),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                if (availableTabs.size > 1 && effectiveTab != null) {
                    val selectedIndex = availableTabs.indexOf(effectiveTab).coerceAtLeast(0)
                    PrimaryTabRow(selectedTabIndex = selectedIndex) {
                        availableTabs.forEach { tab ->
                            val label = when (tab) {
                                NightModeTab.Ups -> stringResource(Res.string.night_mode_tab_ups)
                                NightModeTab.FavFolders -> stringResource(Res.string.fav_folders_title)
                                NightModeTab.CollectedSeasons -> stringResource(Res.string.collected_seasons_title)
                            }
                            Tab(
                                selected = tab == effectiveTab,
                                onClick = { selectedTab = tab },
                                text = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                }

                when (effectiveTab) {
                    null -> {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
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
                        val wide = rememberBilbyWindowSize().isAtLeast(BilbyWindowSize.Expanded)
                        AdaptiveVideoGridContent(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        ) { gridCols ->
                            val useGrid = gridCols > 1
                            val effectiveColumns = GridCells.Fixed(gridCols)
                            val listPadding = if (useGrid) {
                                PaddingValues(
                                    start = Spacing.Tight - GridCardOuterPadding,
                                    end = Spacing.Tight - GridCardOuterPadding,
                                    top = Spacing.Hair,
                                    bottom = Spacing.Comfortable + navigationBarsBottom(),
                                )
                            } else {
                                PaddingValues(bottom = navigationBarsBottom())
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
                                                    top = Spacing.Tight,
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

                    NightModeTab.FavFolders -> {
                        NightFavFoldersTab(
                            folders = allowedFavFolders,
                            onOpenFolder = onOpenFavFolder,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                    }

                    NightModeTab.CollectedSeasons -> {
                        NightCollectedSeasonsTab(
                            seasons = allowedCollectedSeasons,
                            onOpenSeason = onOpenCollectedSeason,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                    }
                }
            }
            bottomOverlay()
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

@Composable
private fun NightFavFoldersTab(
    folders: List<WhitelistedFavFolder>,
    onOpenFolder: (WhitelistedFavFolder) -> Unit,
    modifier: Modifier = Modifier,
) {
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
                items(folders, key = { it.id }) { folder ->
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
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NightCollectedSeasonsTab(
    seasons: List<WhitelistedCollectedSeason>,
    onOpenSeason: (WhitelistedCollectedSeason) -> Unit,
    modifier: Modifier = Modifier,
) {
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
                items(seasons, key = { "${it.isSeason}:${it.id}" }) { season ->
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
