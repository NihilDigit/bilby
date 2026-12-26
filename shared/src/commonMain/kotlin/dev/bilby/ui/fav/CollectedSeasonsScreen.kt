package dev.bilby.ui.fav

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkRemove
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.bilby.api.BiliResult
import dev.bilby.data.CollectedSeason
import dev.bilby.data.FavRepository
import dev.bilby.resources.*
import dev.bilby.stringResource
import dev.bilby.ui.AdaptiveListContent
import dev.bilby.ui.components.BilbyTooltip
import dev.bilby.ui.components.ContextMenuBox
import dev.bilby.ui.components.MetaSeparator
import dev.bilby.ui.components.PagedColumn
import dev.bilby.ui.components.PagedLayout
import dev.bilby.ui.components.RefreshBox
import dev.bilby.ui.components.menuItemShape
import dev.bilby.ui.components.rememberCopyAction
import dev.bilby.ui.errorTextRes
import dev.bilby.ui.theme.Dimens
import dev.bilby.ui.theme.Spacing
import dev.bilby.ui.theme.interactiveCard
import dev.bilby.ui.theme.noHoverCombinedClickable
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource

@Immutable
data class CollectedSeasonsUiState(
    val items: List<CollectedSeason> = emptyList(),
    val loading: Boolean = true,
    val appending: Boolean = false,
    val refreshing: Boolean = false,
    val hasMore: Boolean = true,
    val error: StringResource? = null,
    val actionNotice: StringResource? = null,
)

class CollectedSeasonsViewModel(private val repository: FavRepository) : ViewModel() {

    private val _state = MutableStateFlow(CollectedSeasonsUiState())
    val state: StateFlow<CollectedSeasonsUiState> = _state.asStateFlow()

    private var page = 0
    private var generation = 0
    private var job: Job? = null
    private var fetching = false
    private var entered = false
    private val pendingUncollectKeys = mutableSetOf<Pair<Int, Long>>()

    init {
        reload(indicator = false)
    }

    fun onEnter() {
        if (!entered) {
            entered = true
            return
        }
        reload(indicator = false)
    }

    fun refresh() = reload(indicator = true)

    fun retry() {
        if (_state.value.items.isEmpty() || page == 0) {
            reload(indicator = _state.value.items.isNotEmpty())
        } else {
            loadMore()
        }
    }

    fun clearActionNotice() {
        _state.update { it.copy(actionNotice = null) }
    }

    fun uncollect(item: CollectedSeason) {
        val key = item.type to item.id
        val previous = _state.value.items
        val index = previous.indexOfFirst { it.id == item.id && it.type == item.type }
        if (index < 0) return
        pendingUncollectKeys.add(key)
        _state.update { state ->
            state.copy(items = state.items.filterNot { it.id == item.id && it.type == item.type })
        }
        viewModelScope.launch {
            val result = try {
                repository.uncollectSeason(item)
            } finally {
                pendingUncollectKeys.remove(key)
            }
            if (result !is BiliResult.Ok) {
                val reason = result.errorTextRes("取消订阅合集(id=${item.id})")
                _state.update { state ->
                    val restored = if (state.items.any { it.id == item.id && it.type == item.type }) {
                        state.items
                    } else {
                        state.items.toMutableList().apply {
                            add(index.coerceIn(0, size), item)
                        }
                    }
                    state.copy(items = restored, actionNotice = reason)
                }
            }
        }
    }

    private fun reload(indicator: Boolean) {
        job?.cancel()
        generation++
        page = 0
        fetching = false
        val hasItems = _state.value.items.isNotEmpty()
        _state.update {
            it.copy(
                loading = !hasItems,
                refreshing = indicator && hasItems,
                appending = false,
                hasMore = true,
                error = null,
            )
        }
        loadMore()
    }

    fun loadMore() {
        if (fetching || !_state.value.hasMore) return
        val next = page + 1
        val gen = generation
        fetching = true
        if (next > 1) _state.update { it.copy(appending = true, error = null) }
        job = viewModelScope.launch {
            try {
                val result = repository.collectedSeasonPage(next)
                if (gen != generation) return@launch
                when (result) {
                    is BiliResult.Ok -> {
                        page = next
                        val incoming = result.value.items.filterNot { (it.type to it.id) in pendingUncollectKeys }
                        _state.update { state ->
                            val merged = if (next == 1) {
                                incoming
                            } else {
                                val seen = state.items.mapTo(mutableSetOf()) { it.id to it.type }
                                state.items + incoming.filter { seen.add(it.id to it.type) }
                            }
                            state.copy(
                                items = merged,
                                loading = false,
                                appending = false,
                                refreshing = false,
                                hasMore = result.value.hasMore,
                                error = null,
                            )
                        }
                    }

                    else -> {
                        val reason = result.errorTextRes("取订阅合集列表第 $next 页")
                        _state.update {
                            it.copy(loading = false, appending = false, refreshing = false, error = reason)
                        }
                    }
                }
            } finally {
                if (gen == generation) fetching = false
            }
        }
    }
}

private val SeasonGridMaxCellWidth = 300.dp
private val SeasonGridHalfGap = 6.dp

@Composable
fun CollectedSeasonsScreen(
    state: CollectedSeasonsUiState,
    onOpenItem: (CollectedSeason) -> Unit,
    onUpClick: (Long) -> Unit,
    onUncollect: (CollectedSeason) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
    onNoticeConsumed: () -> Unit = {},
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val noticeText = state.actionNotice?.let { stringResource(it) }
    LaunchedEffect(state.actionNotice) {
        if (noticeText != null) {
            snackbarHostState.showSnackbar(noticeText)
            onNoticeConsumed()
        }
    }

    var pendingUncollect by remember { mutableStateOf<CollectedSeason?>(null) }

    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current
    var listWidth by remember { mutableStateOf(0.dp) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { with(density) { listWidth = it.width.toDp() } },
    ) {
        AdaptiveListContent(
            modifier = Modifier.fillMaxSize(),
            maxCellWidth = SeasonGridMaxCellWidth,
        ) { columns ->
            val multiColumn = columns != GridCells.Fixed(1) &&
                (listWidth == 0.dp || listWidth >= Dimens.VideoGridMinCellWidth * 2)
            val effectiveColumns = if (multiColumn) columns else GridCells.Fixed(1)
            val gridPadding = if (multiColumn) {
                PaddingValues(
                    start = contentPadding.calculateStartPadding(layoutDirection) + (Spacing.Comfortable - SeasonGridHalfGap),
                    top = contentPadding.calculateTopPadding() + Spacing.Tight,
                    end = contentPadding.calculateEndPadding(layoutDirection) + (Spacing.Comfortable - SeasonGridHalfGap),
                    bottom = contentPadding.calculateBottomPadding() + Spacing.Comfortable,
                )
            } else {
                contentPadding
            }

            RefreshBox(
                refreshing = state.refreshing,
                onRefresh = onRefresh,
                modifier = Modifier.fillMaxSize(),
            ) {
                PagedColumn(
                    layout = PagedLayout.Grid(effectiveColumns),
                    items = state.items,
                    key = { "${it.type}:${it.id}" },
                    loading = state.loading,
                    appending = state.appending,
                    hasMore = state.hasMore,
                    error = state.error?.let { stringResource(it) },
                    emptyText = stringResource(Res.string.collected_seasons_empty),
                    onLoadMore = onLoadMore,
                    onRetry = onRetry,
                    contentPadding = gridPadding,
                ) { item ->
                    val copy = rememberCopyAction()
                    val menu: @Composable ColumnScope.(close: () -> Unit) -> Unit = { close ->
                        val hasUp = item.upMid > 0L
                        val total = if (hasUp) 3 else 2
                        var idx = 0
                        DropdownMenuItem(
                            text = { Text(stringResource(Res.string.action_copy_title)) },
                            leadingIcon = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                            shape = menuItemShape(idx++, total),
                            onClick = {
                                close()
                                copy(item.title)
                            },
                        )
                        if (hasUp) {
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.action_open_up_space)) },
                                leadingIcon = { Icon(Icons.Outlined.Person, contentDescription = null) },
                                shape = menuItemShape(idx++, total),
                                onClick = {
                                    close()
                                    onUpClick(item.upMid)
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(Res.string.collected_seasons_uncollect)) },
                            leadingIcon = { Icon(Icons.Outlined.BookmarkRemove, contentDescription = null) },
                            colors = MenuDefaults.itemColors(
                                textColor = MaterialTheme.colorScheme.error,
                                leadingIconColor = MaterialTheme.colorScheme.error,
                            ),
                            shape = menuItemShape(idx, total),
                            onClick = {
                                close()
                                pendingUncollect = item
                            },
                        )
                    }
                    ContextMenuBox(
                        onClick = null,
                        menuLabel = stringResource(Res.string.collected_seasons_item_actions, item.title),
                        menu = menu,
                    ) { openMenu ->
                        if (multiColumn) {
                            CollectedSeasonGridCard(
                                item = item,
                                onClick = { if (!item.invalid) onOpenItem(item) },
                                onLongClick = openMenu,
                                overflow = { CollectedSeasonMenu(item.title, menu) },
                                modifier = Modifier.padding(SeasonGridHalfGap),
                            )
                        } else {
                            CollectedSeasonRow(
                                item = item,
                                onClick = { if (!item.invalid) onOpenItem(item) },
                                onLongClick = openMenu,
                                trailing = { CollectedSeasonMenu(item.title, menu) },
                            )
                        }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = contentPadding.calculateBottomPadding()),
        )
    }

    pendingUncollect?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingUncollect = null },
            title = { Text(stringResource(Res.string.collected_seasons_uncollect_confirm_title)) },
            text = { Text(target.title) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingUncollect = null
                        onUncollect(target)
                    },
                ) {
                    Text(
                        stringResource(Res.string.collected_seasons_uncollect),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingUncollect = null }) {
                    Text(stringResource(Res.string.action_cancel))
                }
            },
        )
    }
}

@Composable
fun collectedSeasonMeta(item: CollectedSeason): String {
    val countText = stringResource(Res.string.fav_folder_count, item.mediaCount)
    val prefix = if (item.invalid) {
        stringResource(Res.string.collected_seasons_invalid)
    } else {
        item.upName
    }
    return if (prefix.isNotBlank()) "$prefix$MetaSeparator$countText" else countText
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CollectedSeasonRow(
    item: CollectedSeason,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (item.invalid) 0.5f else 1f)
            .then(
                if (item.invalid) {
                    Modifier.noHoverCombinedClickable(
                        enabled = onLongClick != null,
                        onClick = {},
                        onLongClick = onLongClick,
                    )
                } else {
                    Modifier
                        .interactiveCard(
                            shape = MaterialTheme.shapes.large,
                            baseColor = Color.Transparent,
                            enableScale = false,
                        )
                        .noHoverCombinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick)
                },
            )
            .padding(horizontal = Spacing.Comfortable, vertical = Spacing.Tight),
        horizontalArrangement = Arrangement.spacedBy(Spacing.Cozy),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FavFolderCover(
            url = item.coverUrl,
            count = item.mediaCount,
            showLip = true,
            modifier = Modifier.width(Dimens.ListCoverWidth),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(Spacing.Hair),
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmallEmphasized,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.intro.isNotBlank()) {
                Text(
                    text = item.intro,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = collectedSeasonMeta(item),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailing?.invoke(this)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CollectedSeasonGridCard(
    item: CollectedSeason,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    overflow: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (item.invalid) 0.5f else 1f)
            .then(
                if (item.invalid) {
                    Modifier.noHoverCombinedClickable(
                        enabled = onLongClick != null,
                        onClick = {},
                        onLongClick = onLongClick,
                    )
                } else {
                    Modifier
                        .interactiveCard(
                            shape = MaterialTheme.shapes.large,
                            baseColor = Color.Transparent,
                            enableScale = false,
                        )
                        .noHoverCombinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick)
                },
            )
            .padding(Spacing.Tight),
    ) {
        FavFolderCover(
            url = item.coverUrl,
            count = item.mediaCount,
            showLip = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(Spacing.Tight))
        Row(
            verticalAlignment = Alignment.Top,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Spacing.Hair),
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = collectedSeasonMeta(item),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            overflow?.invoke()
        }
    }
}

@Composable
private fun CollectedSeasonMenu(
    title: String,
    menu: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val label = stringResource(Res.string.collected_seasons_item_actions, title)
    Box {
        BilbyTooltip(label) {
            IconButton(onClick = { expanded = true }) {
                Icon(
                    Icons.Outlined.MoreVert,
                    contentDescription = label,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = MenuDefaults.shape,
            containerColor = MenuDefaults.containerColor,
            content = { menu { expanded = false } },
        )
    }
}
