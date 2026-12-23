package dev.bilby.ui.history

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.bilby.BiliLog
import dev.bilby.api.BiliResult
import dev.bilby.appendDistinctBy
import dev.bilby.data.HistoryItem
import dev.bilby.data.HistoryRepository
import dev.bilby.formatDurationSeconds
import dev.bilby.resources.*
import dev.bilby.stringResource
import dev.bilby.ui.AdaptiveVideoGridContent
import dev.bilby.ui.components.ContextMenuBox
import dev.bilby.ui.components.PagedColumn
import dev.bilby.ui.components.PagedLayout
import dev.bilby.ui.components.RefreshBox
import dev.bilby.ui.components.VideoCommonMenuItems
import dev.bilby.ui.components.VideoGridCard
import dev.bilby.ui.components.VideoRow
import dev.bilby.ui.components.VideoRowUi
import dev.bilby.ui.components.menuItemShape
import dev.bilby.ui.components.videoCommonMenuItemCount
import dev.bilby.ui.errorTextRes
import dev.bilby.ui.formatRelativeTime
import dev.bilby.ui.theme.BilbyTheme
import dev.bilby.ui.theme.Spacing
import java.time.Instant
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource

@Immutable
data class HistoryUiState(
    val items: List<HistoryItem> = emptyList(),
    val cursorMax: Long = 0L,
    val cursorViewAt: Long = 0L,
    val loading: Boolean = false,
    val appending: Boolean = false,
    val refreshing: Boolean = false,
    val hasMore: Boolean = true,
    val error: StringResource? = null,
    /** 输入框中的搜索词，回车提交后写入 [appliedKeyword]。 */
    val keyword: String = "",
    val appliedKeyword: String = "",
    /** 删除或清空正在飞。顶栏的那几个入口据此禁用,避免同一批记录被删两次。 */
    val mutating: Boolean = false,
    /**
     * 删除失败的原因。**不并进 [error]**:那一个归翻页用,写进去会让整页退成"重试"
     * 状态,而重试按钮做的是再拉一页,跟刚才失败的删除没有关系。
     */
    val mutationError: StringResource? = null,
)

/**
 * 历史记录(DESIGN 2 节)。
 *
 * 分页照 [HistoryRepository] 的游标语义:每页把服务端给的 `max`/`view_at` 原样带下去。
 */
class HistoryViewModel(
    private val repository: HistoryRepository,
    /** 专注模式下按白名单 UP 的 mid 过滤历史记录；null 表示展示全部。 */
    private val allowedUpMids: Set<Long>? = null,
) : ViewModel() {

    private val _state = MutableStateFlow(HistoryUiState())
    val state: StateFlow<HistoryUiState> = _state.asStateFlow()

    /**
     * refresh 和 append 共用同一对游标(cursorMax/cursorViewAt),不能并发改(性能计划 7.2)。
     * refresh 把游标清零重来,但保留屏上的旧列表直到第一页成功;一条还在飞的旧 append
     * 落地必须被当作过期丢弃,否则它会把清零前的游标写回来,或把上一轮条目拼进新列表。
     */
    private var generation = 0
    private var loadJob: Job? = null
    private var lastRequestWasReplace = false
    private var searchPage = 0

    init {
        loadMore()
    }

    fun retry() = loadMore(replace = lastRequestWasReplace)

    fun onKeywordChange(keyword: String) = _state.update { it.copy(keyword = keyword) }

    fun search() {
        val keyword = _state.value.keyword.trim()
        if (keyword == _state.value.appliedKeyword) return
        generation++
        loadJob?.cancel()
        searchPage = 0
        _state.update {
            it.copy(
                appliedKeyword = keyword,
                items = emptyList(),
                cursorMax = 0L,
                cursorViewAt = 0L,
                hasMore = true,
                loading = false,
                appending = false,
                refreshing = false,
                error = null,
            )
        }
        loadMore(replace = true)
    }

    fun closeSearch() {
        val wasFiltering = _state.value.appliedKeyword.isNotEmpty()
        _state.update { it.copy(keyword = "", appliedKeyword = "") }
        if (!wasFiltering) return
        generation++
        loadJob?.cancel()
        searchPage = 0
        _state.update {
            it.copy(
                items = emptyList(),
                cursorMax = 0L,
                cursorViewAt = 0L,
                hasMore = true,
                loading = false,
                appending = false,
                refreshing = false,
                error = null,
            )
        }
        loadMore(replace = true)
    }

    fun refresh() {
        generation++
        loadJob?.cancel()
        searchPage = 0
        _state.update {
            it.copy(
                cursorMax = 0L,
                cursorViewAt = 0L,
                hasMore = true,
                refreshing = true,
                loading = false,
                appending = false,
                error = null,
            )
        }
        loadMore(replace = true)
    }

    fun loadMore(replace: Boolean = false) {
        val current = _state.value
        if (current.loading || current.appending || !current.hasMore) return
        lastRequestWasReplace = replace
        val firstPage = replace || current.items.isEmpty()
        val gen = generation
        val appliedKeyword = current.appliedKeyword
        val nextSearchPage = if (replace) 1 else searchPage + 1
        _state.update { it.copy(loading = firstPage, appending = !firstPage, error = null) }
        loadJob = viewModelScope.launch {
            try {
                if (appliedKeyword.isNotBlank()) {
                    var page = nextSearchPage
                    val firstBatch = replace || nextSearchPage == 1
                    var accumulated = emptyList<HistoryItem>()
                    var pageHasMore = true
                    var hops = 0
                    while (true) {
                        when (val result = repository.search(appliedKeyword, page)) {
                            is BiliResult.Ok -> {
                                if (gen != generation) return@launch
                                searchPage = page
                                pageHasMore = result.value.hasMore
                                val filtered = result.value.items.filterAllowed()
                                accumulated = if (accumulated.isEmpty()) {
                                    filtered.distinctBy { item -> item.oid }
                                } else {
                                    accumulated.appendDistinctBy(filtered) { item -> item.oid }
                                }
                                hops++
                                // 白名单过滤可能把单页筛空，自动多翻几页直至拿到匹配项或到底。
                                if (allowedUpMids != null && accumulated.isEmpty() && pageHasMore && hops < MAX_FILTER_HOPS) {
                                    page++
                                    continue
                                }
                                _state.update {
                                    it.copy(
                                        items = if (firstBatch) {
                                            accumulated
                                        } else {
                                            it.items.appendDistinctBy(accumulated) { item -> item.oid }
                                        },
                                        hasMore = pageHasMore,
                                    )
                                }
                                break
                            }

                            else -> {
                                if (gen == generation) _state.update { it.copy(error = result.errorTextRes("搜索历史记录")) }
                                break
                            }
                        }
                    }
                } else {
                    var cursorMax = current.cursorMax
                    var cursorViewAt = current.cursorViewAt
                    var accumulated = emptyList<HistoryItem>()
                    var isEnd = false
                    var hops = 0
                    while (true) {
                        when (val result = repository.loadPage(cursorMax, cursorViewAt)) {
                            is BiliResult.Ok -> {
                                if (gen != generation) return@launch
                                cursorMax = result.value.nextMax
                                cursorViewAt = result.value.nextViewAt
                                isEnd = result.value.isEnd
                                val filtered = result.value.items.filterAllowed()
                                accumulated = if (accumulated.isEmpty()) {
                                    filtered.distinctBy { item -> item.oid }
                                } else {
                                    accumulated.appendDistinctBy(filtered) { item -> item.oid }
                                }
                                hops++
                                if (allowedUpMids != null && accumulated.isEmpty() && !isEnd && hops < MAX_FILTER_HOPS) {
                                    continue
                                }
                                _state.update {
                                    it.copy(
                                        // 读 it 而不是协程外那份 current 快照:并发刷新时不能把旧列表
                                        // 重新拼回去。
                                        //
                                        // 按 oid 去重是必需的:同一个视频重复观看在历史里本来就会再出现一条,
                                        // 游标翻页时上一页的条目会跟着漂到下一页。
                                        items = if (replace) {
                                            accumulated
                                        } else {
                                            it.items.appendDistinctBy(accumulated) { item -> item.oid }
                                        },
                                        cursorMax = cursorMax,
                                        cursorViewAt = cursorViewAt,
                                        hasMore = !isEnd,
                                    )
                                }
                                break
                            }

                            else -> {
                                if (gen == generation) _state.update { it.copy(error = result.errorTextRes("历史记录列表")) }
                                break
                            }
                        }
                    }
                }
            } finally {
                // 按当前 generation 释放:被 refresh 取消的旧一代不该把刷新刚置上的
                // loading/refreshing 又扒下来。
                if (gen == generation) _state.update { it.copy(loading = false, appending = false, refreshing = false) }
            }
        }
    }

    /**
     * 删除选中的这些。**删成功才从列表里摘掉**:乐观更新的前提是失败能回滚,而这是一个
     * 游标列表,把行插回原来的位置没有可靠的做法。删除本身也不可撤销 —— 服务端没有恢复
     * 接口,所以入口那侧用确认对话框,不用可撤销的 Snackbar。
     */
    fun delete(items: List<HistoryItem>) {
        if (_state.value.mutating) return
        // kid 缺了就拼成 archive_0,那指向的是一条谁也不知道的记录。宁可少删一条。
        val deletable = items.filter { it.kid != 0L }
        if (deletable.size != items.size) {
            BiliLog.w("历史记录删除跳过 ${items.size - deletable.size} 条没有 kid 的条目")
        }
        if (deletable.isEmpty()) return
        val removedOids = deletable.map { it.oid }.toSet()
        cancelInFlightLoad()
        _state.update { it.copy(mutating = true, mutationError = null) }
        viewModelScope.launch {
            when (val result = repository.delete(deletable.map { it.kid })) {
                is BiliResult.Ok -> _state.update {
                    it.copy(mutating = false, items = it.items.filterNot { item -> item.oid in removedOids })
                }

                else -> _state.update { it.copy(mutating = false, mutationError = result.errorTextRes("删除历史记录")) }
            }
        }
    }

    /** 清空全部。服务端一条接口做完,不必逐条删(notes §3.7)。 */
    fun clearAll() {
        if (_state.value.mutating) return
        cancelInFlightLoad()
        _state.update { it.copy(mutating = true, mutationError = null) }
        viewModelScope.launch {
            when (val result = repository.clear()) {
                // 清完之后没有下一页:游标归零、hasMore 关掉,否则触底预取立刻再拉一次。
                // 下拉刷新会把 hasMore 重新打开,所以这不是把这一页锁死。
                is BiliResult.Ok -> _state.update {
                    it.copy(
                        mutating = false,
                        items = emptyList(),
                        cursorMax = 0L,
                        cursorViewAt = 0L,
                        hasMore = false,
                    )
                }

                else -> _state.update { it.copy(mutating = false, mutationError = result.errorTextRes("清空历史记录")) }
            }
        }
    }

    fun dismissMutationError() = _state.update { it.copy(mutationError = null) }

    /**
     * 掐掉在飞的那一页。删之前发出去的请求落地时会把刚删掉的条目原样拼回列表。
     * generation 一动,那个协程的 finally 就不再回写标志位,所以 loading/appending
     * 要在这里自己清干净;清不干净的话 appending 会一直挂着,之后再也翻不了页。
     */
    private fun cancelInFlightLoad() {
        generation++
        loadJob?.cancel()
        _state.update { it.copy(loading = false, appending = false, refreshing = false) }
    }

    private fun List<HistoryItem>.filterAllowed(): List<HistoryItem> {
        val mids = allowedUpMids ?: return this
        return if (mids.isEmpty()) emptyList() else filter { it.upMid in mids }
    }

    private companion object {
        const val MAX_FILTER_HOPS = 8
    }
}

/**
 * @param selectedIds 已选中条目的 oid,`null` 表示不在多选态。
 *
 *   多选态和选中集合仍然是**一个**状态,不是一个布尔加一个集合 —— 后者能凑出互相矛盾的
 *   组合。但这里的空集合不能当作"不在多选态":顶栏的「选择」要在一条都还没选的时候就进入
 *   多选,那一刻集合本来就是空的。退出多选由 contextual 顶栏的返回箭头承担。
 *
 *   用 oid 而不是 kid:列表本来就按 oid 去重、按 oid 作 key,选中集合跟着同一个键走。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HistoryScreen(
    state: HistoryUiState,
    onItemClick: (HistoryItem) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onRefresh: () -> Unit = {},
    selectedIds: Set<Long>? = null,
    onToggleSelection: (HistoryItem) -> Unit = {},
    onDeleteSingle: ((HistoryItem) -> Unit)? = null,
    onUpClick: (Long) -> Unit = {},
    onDismissMutationError: () -> Unit = {},
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val selecting = selectedIds != null
    val haptics = LocalHapticFeedback.current
    val layoutDirection = LocalLayoutDirection.current

    // 删除失败要说出来。这条路径没有乐观更新,失败之后屏上什么都没变 —— 不给一句话的话,
    // 用户看到的是"点了删除,记录还在"。
    state.mutationError?.let { messageRes ->
        AlertDialog(
            onDismissRequest = onDismissMutationError,
            title = { Text(stringResource(Res.string.history_delete_failed)) },
            text = { Text(stringResource(messageRes)) },
            confirmButton = {
                TextButton(onClick = onDismissMutationError) { Text(stringResource(Res.string.action_close)) }
            },
        )
    }

    AdaptiveVideoGridContent(modifier = modifier) { columnCount ->
        val multiColumn = columnCount > 1
        val effectiveColumns = GridCells.Fixed(columnCount)
        val gridPadding = if (multiColumn) {
            PaddingValues(
                start = contentPadding.calculateStartPadding(layoutDirection) + (Spacing.Tight - 2.dp),
                top = contentPadding.calculateTopPadding() + Spacing.Hair,
                end = contentPadding.calculateEndPadding(layoutDirection) + (Spacing.Tight - 2.dp),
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
                    key = { it.oid },
                    loading = state.loading,
                    appending = state.appending,
                    hasMore = state.hasMore,
                    error = state.error?.let { stringResource(it) },
                    emptyText = stringResource(
                        if (state.appliedKeyword.isBlank()) Res.string.history_empty else Res.string.history_search_empty,
                    ),
                    onLoadMore = onLoadMore,
                    onRetry = onRetry,
                    contentPadding = gridPadding,
                ) { item ->
                    val rowUi = item.toRowUi()
                    val isSelected = selectedIds != null && item.oid in selectedIds
                    // 选中态淡入,不是跳变。与 OfflineScreen 同一套。
                    val rowColor by animateColorAsState(
                        targetValue = if (isSelected) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            Color.Transparent
                        },
                        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
                        label = "history-row-selected",
                    )

                    val onCardClick: () -> Unit = {
                        if (selecting) onToggleSelection(item) else onItemClick(item)
                    }
                    val onCardLongClick: () -> Unit = {
                        if (!selecting) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onToggleSelection(item)
                    }

                    val itemContent: @Composable () -> Unit = {
                        val selectionModifier = if (selecting) {
                            Modifier.semantics { this.selected = isSelected }
                        } else {
                            Modifier
                        }
                        if (multiColumn) {
                            VideoGridCard(
                                ui = rowUi,
                                onClick = onCardClick,
                                onLongClick = onCardLongClick,
                                onUpClick = if (!selecting && item.upMid != 0L) ({ onUpClick(item.upMid) }) else null,
                                overflow = if (selecting) {
                                    {
                                        Box(modifier = Modifier.padding(start = Spacing.Hair)) {
                                            Checkbox(checked = isSelected, onCheckedChange = null)
                                        }
                                    }
                                } else {
                                    null
                                },
                                modifier = Modifier
                                    .padding(2.dp)
                                    .clip(MaterialTheme.shapes.large)
                                    .drawBehind { drawRect(rowColor) }
                                    .then(selectionModifier),
                            )
                        } else {
                            VideoRow(
                                item = rowUi,
                                onClick = onCardClick,
                                onLongClick = onCardLongClick,
                                // 整行染色而不是只画一个勾:勾在行尾,而人是从左往右扫的。
                                modifier = Modifier
                                    .drawBehind { drawRect(rowColor) }
                                    .then(selectionModifier),
                                // onCheckedChange = null:整行已经是一个可点节点,勾选框自己再接一次
                                // 点击会让读屏把它和这一行当成两件事。
                                trailing = {
                                    val fadeSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
                                    AnimatedContent(
                                        targetState = selecting,
                                        transitionSpec = { fadeIn(fadeSpec) togetherWith fadeOut(fadeSpec) },
                                        label = "history-row-trailing",
                                    ) { inSelection ->
                                        if (inSelection) Checkbox(checked = isSelected, onCheckedChange = null)
                                    }
                                },
                            )
                        }
                    }

                    if (selecting) {
                        itemContent()
                    } else {
                        ContextMenuBox(
                            onClick = null,
                            menuLabel = stringResource(Res.string.menu_item_actions),
                            menu = { close ->
                                val canDeleteOne = !state.mutating && item.kid != 0L && onDeleteSingle != null
                                val leadingCount = 1 + (if (canDeleteOne) 1 else 0)
                                val totalCount = leadingCount + videoCommonMenuItemCount(
                                    bvid = item.bvid,
                                    upMid = item.upMid,
                                    onOpenUpSpace = onUpClick,
                                    title = item.title,
                                )
                                DropdownMenuItem(
                                    onClick = {
                                        close()
                                        onToggleSelection(item)
                                    },
                                    text = { Text(stringResource(Res.string.action_select)) },
                                    leadingIcon = { Icon(Icons.Outlined.Checklist, contentDescription = null) },
                                    shape = menuItemShape(0, totalCount),
                                )
                                if (canDeleteOne) {
                                    DropdownMenuItem(
                                        onClick = {
                                            close()
                                            onDeleteSingle.invoke(item)
                                        },
                                        text = { Text(stringResource(Res.string.action_delete)) },
                                        leadingIcon = { Icon(Icons.Outlined.DeleteOutline, contentDescription = null) },
                                        shape = menuItemShape(1, totalCount),
                                    )
                                }
                                VideoCommonMenuItems(
                                    bvid = item.bvid,
                                    title = item.title,
                                    close = close,
                                    upMid = item.upMid,
                                    onOpenUpSpace = onUpClick,
                                    coverUrl = item.coverUrl,
                                    upName = item.upName,
                                    durationSeconds = item.durationSeconds,
                                    startIndex = leadingCount,
                                    totalCount = totalCount,
                                )
                            },
                        ) { _ ->
                            itemContent()
                        }
                    }
                }
            }
        }
    }

/** internal(不是 private):个人页的历史记录预览区也要用同一份映射,见 ui/profile/ProfileScreen.kt。 */
@Composable
internal fun HistoryItem.toRowUi() = VideoRowUi(
    title = title,
    coverUrl = coverUrl,
    durationText = durationText,
    upName = upName,
    dateText = formatRelativeTime(viewAtEpochSeconds),
    meta = if (isFinished) {
        stringResource(Res.string.history_finished)
    } else {
        stringResource(Res.string.history_progress, formatDurationSeconds(progressSeconds))
    },
    progressFraction = when {
        isFinished -> 1f
        durationSeconds > 0 && progressSeconds > 0 -> progressSeconds.toFloat() / durationSeconds
        else -> null
    },
)

// ---- Preview ----

private fun previewItem(oid: Long, title: String, progress: Long) = HistoryItem(
    oid = oid,
    kid = oid,
    bvid = "BV1aa",
    title = title,
    coverUrl = "https://i0.hdslb.com/bfs/archive/preview.jpg",
    durationText = "12:34",
    durationSeconds = 754,
    upName = "某知名UP主",
    viewAtEpochSeconds = Instant.now().epochSecond - 3600,
    progressSeconds = progress,
)

@Preview(showBackground = true, name = "列表")
@Composable
private fun HistoryScreenPreview() {
    BilbyTheme {
        HistoryScreen(
            state = HistoryUiState(
                items = listOf(
                    previewItem(1, "看到一半的视频", 300),
                    previewItem(2, "已经看完的视频", -1),
                ),
            ),
            onItemClick = {},
            onLoadMore = {},
            onRetry = {},
        )
    }
}

@Preview(showBackground = true, name = "多选")
@Composable
private fun HistoryScreenSelectingPreview() {
    BilbyTheme {
        HistoryScreen(
            state = HistoryUiState(
                items = listOf(
                    previewItem(1, "看到一半的视频", 300),
                    previewItem(2, "已经看完的视频", -1),
                ),
            ),
            onItemClick = {},
            onLoadMore = {},
            onRetry = {},
            selectedIds = setOf(1L),
        )
    }
}

@Preview(showBackground = true, name = "空")
@Composable
private fun HistoryScreenEmptyPreview() {
    BilbyTheme {
        HistoryScreen(HistoryUiState(loading = false), {}, {}, {})
    }
}
