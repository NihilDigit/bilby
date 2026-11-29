package dev.bilby.ui.space

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.bilby.api.BiliResult
import dev.bilby.appendDistinctBy
import dev.bilby.data.SpaceRepository
import dev.bilby.data.SpaceVideoItem
import dev.bilby.resources.*
import dev.bilby.stringResource
import dev.bilby.ui.CaptionDragHeight
import dev.bilby.ui.LocalWindowCaption
import dev.bilby.ui.components.BilbyTooltip
import dev.bilby.ui.components.RefreshBox
import dev.bilby.ui.components.SortMenu
import dev.bilby.ui.components.TopBarRefreshButton
import dev.bilby.ui.errorTextRes
import dev.bilby.ui.padScaffoldExceptBottom
import dev.bilby.ui.rememberCaptionSlot
import dev.bilby.ui.theme.Dimens
import dev.bilby.ui.theme.Spacing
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
    val loading: Boolean = false,
    val appending: Boolean = false,
    val refreshing: Boolean = false,
    val hasMore: Boolean = true,
    val error: String? = null,
    val errorRes: StringResource? = null,
)

/**
 * 一个合集/系列的目录。页面身份由 (mid, id, isSeason) 三样构成,全部来自导航参数。
 */
class CollectionViewModel(
    private val mid: Long,
    private val id: Long,
    private val isSeason: Boolean,
    private val repository: SpaceRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(CollectionUiState())
    val state: StateFlow<CollectionUiState> = _state.asStateFlow()

    /** 刷新或切换排序会把游标退回第一页。代次让迟到的旧响应即使参数相同也写不回来。 */
    private var generation = 0L

    init {
        loadMore()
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
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val totalCount = state.total.takeIf { it > 0 } ?: state.items.size
    val errorText = state.errorRes?.let { stringResource(it) } ?: state.error
    val sortOptions = if (isSeason) SeasonSortOptions else SeriesSortOptions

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
                header = if (totalCount > 0) {
                    {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(Spacing.Tight),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = Spacing.Hair, bottom = Spacing.Tight),
                        ) {
                            CollectionHeaderBar(
                                totalCount = totalCount,
                                reversed = state.reversed,
                                sortOptions = sortOptions,
                                onReversedChange = onReversedChange,
                            )
                        }
                    }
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
    reversed: Boolean,
    sortOptions: List<Pair<Boolean, StringResource>>,
    onReversedChange: (Boolean) -> Unit,
) {
    val summaryText = if (totalCount > 0) stringResource(Res.string.collection_total_count, totalCount) else ""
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
