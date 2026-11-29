package dev.bilby.ui.space

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.bilby.api.BiliResult
import dev.bilby.appendDistinctBy
import dev.bilby.data.CollectionProgress
import dev.bilby.data.CollectionProgressStore
import dev.bilby.data.SpaceRepository
import dev.bilby.data.SpaceVideoItem
import dev.bilby.data.computeDefaultOrderIndex
import dev.bilby.formatDurationMillis
import dev.bilby.parseDurationSeconds
import dev.bilby.resources.*
import dev.bilby.stringResource
import dev.bilby.ui.CaptionDragHeight
import dev.bilby.ui.LocalWindowCaption
import dev.bilby.ui.components.BilbyTooltip
import dev.bilby.ui.components.MetaSeparator
import dev.bilby.ui.components.RefreshBox
import dev.bilby.ui.components.SortMenu
import dev.bilby.ui.components.TopBarRefreshButton
import dev.bilby.ui.errorTextRes
import dev.bilby.ui.padScaffoldExceptBottom
import dev.bilby.ui.rememberCaptionSlot
import dev.bilby.ui.theme.Dimens
import dev.bilby.ui.theme.Spacing
import dev.bilby.ui.theme.interactiveCard
import dev.bilby.ui.theme.tabular
import dev.bilby.ui.windowDragArea
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource

@Immutable
data class CollectionUiState(
    val items: List<SpaceVideoItem> = emptyList(),
    val page: Int = 1,
    val total: Int = 0,
    val reversed: Boolean = false,
    val progress: CollectionProgress? = null,
    val loading: Boolean = false,
    val appending: Boolean = false,
    val refreshing: Boolean = false,
    val hasMore: Boolean = true,
    val error: String? = null,
    val errorRes: StringResource? = null,
)

@Immutable
data class CollectionResumeAction(
    val bvid: String,
    val cid: Long,
    val fallbackPositionMillis: Long,
    val defaultOrderIndex: Int?,
    val totalCount: Int,
)

/**
 * 一个合集/系列的目录。页面身份由 (mid, id, isSeason) 三样构成,全部来自导航参数。
 */
class CollectionViewModel(
    private val mid: Long,
    private val id: Long,
    private val isSeason: Boolean,
    private val repository: SpaceRepository,
    private val progressStore: CollectionProgressStore? = null,
) : ViewModel() {

    private val _state = MutableStateFlow(CollectionUiState())
    val state: StateFlow<CollectionUiState> = _state.asStateFlow()

    /** 刷新或切换排序会把游标退回第一页。代次让迟到的旧响应即使参数相同也写不回来。 */
    private var generation = 0L

    init {
        loadMore()
        progressStore?.let { store ->
            viewModelScope.launch {
                store.observe(isSeason, id).collect { progress ->
                    _state.update { it.copy(progress = progress) }
                }
            }
        }
    }

    fun setReversed(reversed: Boolean) {
        if (reversed == _state.value.reversed) return
        generation++
        _state.update {
            it.copy(
                reversed = reversed,
                items = emptyList(),
                page = 1,
                loading = false,
                appending = false,
                refreshing = false,
                hasMore = true,
                error = null,
                errorRes = null,
            )
        }
        loadMore(replace = true)
    }

    fun rememberOrder(bvid: String, displayIndex: Int) {
        val current = _state.value
        val total = current.total.takeIf { it > 0 } ?: current.items.size
        val defaultIdx = computeDefaultOrderIndex(displayIndex, total, reversed = current.reversed)
        progressStore?.rememberEpisodeOrder(
            isSeason = isSeason,
            id = id,
            bvid = bvid,
            defaultOrderIndex = defaultIdx,
            totalCount = total,
        )
    }

    fun refresh() {
        generation++
        _state.update {
            it.copy(
                page = 1,
                refreshing = true,
                loading = false, appending = false, hasMore = true, error = null, errorRes = null,
            )
        }
        loadMore(replace = true)
    }

    fun loadMore(replace: Boolean = false) {
        val current = _state.value
        if (current.loading || current.appending || !current.hasMore) return
        val firstPage = replace || current.items.isEmpty()
        val requestedPage = if (replace) 1 else current.page
        val requestedReversed = current.reversed
        val requestedGeneration = generation
        _state.update { it.copy(loading = firstPage, appending = !firstPage, error = null, errorRes = null) }
        viewModelScope.launch {
            val result = repository.loadCollectionDetail(
                mid = mid,
                id = id,
                isSeason = isSeason,
                page = requestedPage,
                reversed = requestedReversed,
            )
            _state.update { state ->
                if (requestedGeneration != generation ||
                    state.page != requestedPage ||
                    state.reversed != requestedReversed
                ) {
                    return@update state
                }
                when (result) {
                    is BiliResult.Ok -> {
                        val pageItems = result.value.items
                        val merged = if (replace) {
                            pageItems.distinctBy { it.bvid }
                        } else {
                            state.items.appendDistinctBy(pageItems) { v -> v.bvid }
                        }
                        state.copy(
                            items = merged,
                            page = if (pageItems.isEmpty()) state.page else requestedPage + 1,
                            total = result.value.total,
                            loading = false,
                            appending = false,
                            refreshing = false,
                            hasMore = pageItems.isNotEmpty() && merged.size < result.value.total,
                        )
                    }

                    else -> state.copy(
                        loading = false,
                        appending = false,
                        refreshing = false,
                        error = null,
                        errorRes = result.errorTextRes("合集详情"),
                    )
                }
            }
        }
    }
}

private val SeasonSortOptions = listOf(
    false to Res.string.collection_sort_default,
    true to Res.string.collection_sort_reverse,
)

private val SeriesSortOptions = listOf(
    false to Res.string.collection_sort_newest,
    true to Res.string.collection_sort_oldest,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CollectionScreen(
    title: String,
    isSeason: Boolean,
    state: CollectionUiState,
    onBack: () -> Unit,
    onLoadMore: () -> Unit,
    onRefresh: () -> Unit,
    onReversedChange: (Boolean) -> Unit,
    onVideoClick: (SpaceVideoItem) -> Unit,
    onResumeClick: ((CollectionResumeAction) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val totalCount = state.total.takeIf { it > 0 } ?: state.items.size
    val errorText = state.errorRes?.let { stringResource(it) } ?: state.error
    val progress = state.progress
    val sortOptions = if (isSeason) SeasonSortOptions else SeriesSortOptions

    val resumeTarget = remember(progress, state.items, state.reversed, totalCount, isSeason) {
        progress?.let { resolveCollectionResumeTarget(it, state.items, isSeason, state.reversed, totalCount) }
    }

    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LocalWindowCaption.current?.Host()
            val captionSlot = rememberCaptionSlot()
            val backLabel = stringResource(Res.string.action_back)
            MediumFlexibleTopAppBar(
                modifier = captionSlot.modifier,
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = CaptionDragHeight)
                            .windowDragArea(captionSlot.atTop),
                    ) {
                        Text(
                            text = title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BilbyTooltip(text = backLabel, shortcut = "Alt+←") {
                            IconButton(onClick = onBack) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = backLabel,
                                )
                            }
                        }
                        TopBarRefreshButton(refreshing = state.refreshing, onRefresh = onRefresh)
                    }
                },
                actions = {
                    captionSlot.buttons?.invoke()
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        RefreshBox(
            refreshing = state.refreshing,
            onRefresh = onRefresh,
            modifier = Modifier.fillMaxSize().padScaffoldExceptBottom(padding),
        ) {
            VideoListTab(
                items = state.items,
                appending = state.appending,
                hasMore = state.hasMore,
                loading = state.loading,
                error = errorText,
                emptyText = stringResource(Res.string.space_empty_collection_detail),
                onLoadMore = onLoadMore,
                onVideoClick = onVideoClick,
                header = if (totalCount > 0 || resumeTarget != null) {
                    {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(Spacing.Tight),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = Spacing.Hair, bottom = Spacing.Tight),
                        ) {
                            CollectionHeaderBar(
                                totalCount = totalCount,
                                watchedCount = progress?.watchedBvids?.size ?: 0,
                                reversed = state.reversed,
                                sortOptions = sortOptions,
                                onReversedChange = onReversedChange,
                            )
                            if (resumeTarget != null && onResumeClick != null) {
                                CollectionContinueBanner(
                                    target = resumeTarget,
                                    onClick = { onResumeClick(resumeTarget.action) },
                                )
                            }
                        }
                    }
                } else {
                    null
                },
                itemMeta = if (progress != null) {
                    { item -> collectionItemMeta(item, progress) }
                } else {
                    null
                },
                itemProgressFraction = if (progress != null) {
                    { item -> collectionItemProgressFraction(item, progress) }
                } else {
                    null
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CollectionHeaderBar(
    totalCount: Int,
    watchedCount: Int,
    reversed: Boolean,
    sortOptions: List<Pair<Boolean, StringResource>>,
    onReversedChange: (Boolean) -> Unit,
) {
    val summaryText = buildString {
        if (totalCount > 0) {
            append(stringResource(Res.string.collection_total_count, totalCount))
        }
        if (watchedCount > 0) {
            if (isNotEmpty()) append(MetaSeparator)
            append(stringResource(Res.string.collection_watched_count, watchedCount))
        }
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.Tight),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = Dimens.MinTouchTarget)
                .padding(start = Spacing.Comfortable, end = Spacing.Tight, top = Spacing.Hair, bottom = Spacing.Hair),
        ) {
            Text(
                text = summaryText,
                style = MaterialTheme.typography.titleSmallEmphasized.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            SortMenu(
                options = sortOptions,
                selected = reversed,
                onSelect = onReversedChange,
            )
        }
    }
}

private enum class ContinueBadgeKind {
    InProgress,
    NextEpisode,
    Finished,
}

private data class ResolvedContinueTarget(
    val title: String,
    val badgeKind: ContinueBadgeKind,
    val positionMillis: Long,
    val action: CollectionResumeAction,
)

private fun resolveCollectionResumeTarget(
    progress: CollectionProgress,
    items: List<SpaceVideoItem>,
    isSeason: Boolean,
    reversed: Boolean,
    totalCount: Int,
): ResolvedContinueTarget {
    val effectiveTotal = totalCount.takeIf { it > 0 } ?: progress.totalCount
    if (!progress.completed) {
        return ResolvedContinueTarget(
            title = progress.lastTitle.ifBlank { progress.lastBvid },
            badgeKind = ContinueBadgeKind.InProgress,
            positionMillis = progress.positionMillis,
            action = CollectionResumeAction(
                bvid = progress.lastBvid,
                cid = progress.lastCid,
                fallbackPositionMillis = progress.positionMillis,
                defaultOrderIndex = progress.defaultOrderIndex,
                totalCount = effectiveTotal,
            ),
        )
    }

    val lastIdx = items.indexOfFirst { it.bvid == progress.lastBvid }
    val nextEpisode = if (lastIdx >= 0) {
        val chronologicalForward = (isSeason && !reversed) || (!isSeason && reversed)
        if (chronologicalForward) {
            items.drop(lastIdx + 1).firstOrNull { it.bvid !in progress.watchedBvids }
        } else {
            items.take(lastIdx).lastOrNull { it.bvid !in progress.watchedBvids }
        }
    } else {
        null
    }

    if (nextEpisode != null) {
        val nextIdx = items.indexOfFirst { it.bvid == nextEpisode.bvid }
        return ResolvedContinueTarget(
            title = nextEpisode.title.ifBlank { nextEpisode.bvid },
            badgeKind = ContinueBadgeKind.NextEpisode,
            positionMillis = 0L,
            action = CollectionResumeAction(
                bvid = nextEpisode.bvid,
                cid = 0L,
                fallbackPositionMillis = 0L,
                defaultOrderIndex = computeDefaultOrderIndex(nextIdx, effectiveTotal, reversed = reversed),
                totalCount = effectiveTotal,
            ),
        )
    }

    return ResolvedContinueTarget(
        title = progress.lastTitle.ifBlank { progress.lastBvid },
        badgeKind = ContinueBadgeKind.Finished,
        positionMillis = 0L,
        action = CollectionResumeAction(
            bvid = progress.lastBvid,
            cid = 0L,
            fallbackPositionMillis = 0L,
            defaultOrderIndex = progress.defaultOrderIndex,
            totalCount = effectiveTotal,
        ),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CollectionContinueBanner(
    target: ResolvedContinueTarget,
    onClick: () -> Unit,
) {
    val statusDetail = when (target.badgeKind) {
        ContinueBadgeKind.InProgress -> if (target.positionMillis > 0L) {
            stringResource(Res.string.collection_continue_progress, formatDurationMillis(target.positionMillis))
        } else {
            ""
        }

        ContinueBadgeKind.NextEpisode -> stringResource(Res.string.collection_continue_next)
        ContinueBadgeKind.Finished -> stringResource(Res.string.collection_continue_finished)
    }
    val heading = stringResource(Res.string.collection_continue_watching)
    val labelLine = if (statusDetail.isNotEmpty()) "$heading$MetaSeparator$statusDetail" else heading

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.Cozy),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.MinTouchTarget)
            .interactiveCard(
                shape = MaterialTheme.shapes.large,
                baseColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                hoverColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Spacing.Comfortable, vertical = Spacing.Cozy),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(ContinueIconSize)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
        ) {
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(Spacing.Hair / 2),
            modifier = Modifier.weight(1f),
        ) {
            Text(
                text = labelLine,
                style = MaterialTheme.typography.labelMedium.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = target.title,
                style = MaterialTheme.typography.bodyLargeEmphasized,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun collectionItemMeta(item: SpaceVideoItem, progress: CollectionProgress): String? {
    if (item.bvid in progress.watchedBvids) {
        return stringResource(Res.string.history_finished)
    }
    val episodePos = progress.episodePositions[item.bvid]?.positionMillis
        ?: progress.positionMillis.takeIf { item.bvid == progress.lastBvid && !progress.completed }
        ?: 0L
    if (episodePos > 0L) {
        return stringResource(Res.string.history_progress, formatDurationMillis(episodePos))
    }
    return null
}

private fun collectionItemProgressFraction(item: SpaceVideoItem, progress: CollectionProgress): Float? {
    if (item.bvid in progress.watchedBvids) return 1f
    val ep = progress.episodePositions[item.bvid]
    val pos = ep?.positionMillis
        ?: progress.positionMillis.takeIf { item.bvid == progress.lastBvid && !progress.completed }
        ?: return null
    if (pos <= 0L) return null
    val durationMillis = ep?.durationMillis?.takeIf { it > 0L }
        ?: progress.durationMillis.takeIf { item.bvid == progress.lastBvid && it > 0L }
        ?: parseDurationSeconds(item.durationText).takeIf { it > 0L }?.times(1000L)
        ?: return null
    return (pos.toFloat() / durationMillis.toFloat()).coerceIn(0f, 1f)
}

private val ContinueIconSize = 36.dp
