package dev.bilby.ui.night

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.bilby.api.BiliResult
import dev.bilby.data.FavRepository
import dev.bilby.data.QueueContext
import dev.bilby.data.SpaceArchiveOrder
import dev.bilby.data.SpaceRepository
import dev.bilby.data.SpaceVideoItem
import dev.bilby.data.ToViewRepository
import dev.bilby.data.WhitelistedCollectedSeason
import dev.bilby.data.WhitelistedFavFolder
import dev.bilby.data.WhitelistedUp
import dev.bilby.formatDurationSeconds
import dev.bilby.resources.Res
import dev.bilby.resources.feed_toview_added
import dev.bilby.resources.feed_toview_failed
import dev.bilby.ui.errorTextRes
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource

private const val BATCH_SIZE = 30
private const val MAX_REFETCH_ROUNDS = 4

/** 夜间模式下的一条点播投稿，附带所属白名单 UP 主信息与来源页号。 */
@Immutable
data class NightVideoItem(
    val up: WhitelistedUp,
    val video: SpaceVideoItem,
    val page: Int,
) {
    val bvid: String get() = video.bvid
}

@Immutable
data class NightToViewNotice(
    val id: Long,
    val message: StringResource,
)

@Immutable
data class NightSearchHit(
    val bvid: String,
    val title: String,
    val coverUrl: String,
    val durationText: String,
    val upName: String,
    val upMid: Long,
    val sourceLabel: String,
    val queueContext: QueueContext,
)

@Immutable
data class NightModeUiState(
    val allowedUps: List<WhitelistedUp> = emptyList(),
    val selectedMid: Long? = null,
    val items: List<NightVideoItem> = emptyList(),
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val appending: Boolean = false,
    val hasMore: Boolean = false,
    val error: StringResource? = null,
    val singleUpTotalCount: Int = 0,
    val toViewNotice: NightToViewNotice? = null,
    val searchQuery: String = "",
    val appliedSearchQuery: String = "",
    val searchLoading: Boolean = false,
    val searchResults: List<NightSearchHit> = emptyList(),
    val searchError: StringResource? = null,
)

/**
 * 定时白名单视图的状态管理：仅从当前生效白名单 UP 主、收藏夹与订阅合集拉取或搜索点播视频。
 */
class NightModeViewModel(
    private val spaceRepository: SpaceRepository,
    private val toViewRepository: ToViewRepository,
    private val favRepository: FavRepository? = null,
) : ViewModel() {

    private val _state = MutableStateFlow(NightModeUiState())
    val state: StateFlow<NightModeUiState> = _state.asStateFlow()

    private var userPinnedMid: Long? = null
    private var generation = 0L
    private var loadJob: Job? = null
    private var session: MergeSession? = null
    private var noticeId = 0L
    private var allowedFavFolders: List<WhitelistedFavFolder> = emptyList()
    private var allowedCollectedSeasons: List<WhitelistedCollectedSeason> = emptyList()
    private var searchJob: Job? = null
    private var searchGeneration = 0L

    fun syncActiveContext(
        ups: List<WhitelistedUp>,
        favFolders: List<WhitelistedFavFolder> = emptyList(),
        collectedSeasons: List<WhitelistedCollectedSeason> = emptyList(),
    ) {
        val prevUpMids = _state.value.allowedUps.map { it.mid }
        val prevFavIds = allowedFavFolders.map { it.id }
        val prevSeasonKeys = allowedCollectedSeasons.map { it.isSeason to it.id }
        val nextUpMids = ups.map { it.mid }
        val nextFavIds = favFolders.map { it.id }
        val nextSeasonKeys = collectedSeasons.map { it.isSeason to it.id }
        val contextChanged = prevUpMids != nextUpMids || prevFavIds != nextFavIds || prevSeasonKeys != nextSeasonKeys

        allowedFavFolders = favFolders
        allowedCollectedSeasons = collectedSeasons
        onAllowedUpsChanged(ups)

        if (contextChanged && _state.value.appliedSearchQuery.isNotBlank()) {
            if (ups.isEmpty() && favFolders.isEmpty() && collectedSeasons.isEmpty()) {
                closeSearch()
            } else {
                submitSearch()
            }
        }
    }

    fun onSearchQueryChange(query: String) {
        _state.update { it.copy(searchQuery = query) }
    }

    fun submitSearch() {
        val keyword = _state.value.searchQuery.trim()
        if (keyword.isEmpty()) return
        searchGeneration++
        val gen = searchGeneration
        searchJob?.cancel()
        val ups = _state.value.allowedUps
        val favs = allowedFavFolders
        val seasons = allowedCollectedSeasons
        _state.update {
            it.copy(
                appliedSearchQuery = keyword,
                searchLoading = true,
                searchResults = emptyList(),
                searchError = null,
            )
        }
        searchJob = viewModelScope.launch {
            val hits = ArrayList<NightSearchHit>()
            val seen = HashSet<String>()
            var anySuccess = false
            var lastError: StringResource? = null
            coroutineScope {
                val upJobs = ups.map { up ->
                    async {
                        up to spaceRepository.loadArchives(up.mid, page = 1, order = SpaceArchiveOrder.Pubdate, keyword = keyword)
                    }
                }
                val favJobs = if (favRepository != null) {
                    favs.map { folder ->
                        async {
                            folder to favRepository.folderContents(folder.id, page = 1, keyword = keyword)
                        }
                    }
                } else {
                    emptyList()
                }
                val seasonJobs = seasons.map { season ->
                    async {
                        if (season.isSeason) {
                            season to loadAllSeasonPages(season)
                        } else if (favRepository != null) {
                            season to favRepository.folderContents(season.id, page = 1, keyword = keyword)
                        } else {
                            season to null
                        }
                    }
                }

                for ((up, res) in upJobs.awaitAll()) {
                    if (gen != searchGeneration) return@coroutineScope
                    when (res) {
                        is BiliResult.Ok -> {
                            anySuccess = true
                            for (v in res.value.items) {
                                if (seen.add(v.bvid)) {
                                    hits.add(
                                        NightSearchHit(
                                            bvid = v.bvid,
                                            title = v.title,
                                            coverUrl = v.coverUrl,
                                            durationText = v.durationText,
                                            upName = up.name,
                                            upMid = up.mid,
                                            sourceLabel = up.name,
                                            queueContext = QueueContext.UpArchive(
                                                mid = up.mid,
                                                order = SpaceArchiveOrder.Pubdate,
                                                keyword = keyword,
                                                page = 1,
                                                upName = up.name,
                                            ),
                                        ),
                                    )
                                }
                            }
                        }

                        else -> lastError = res.errorTextRes("白名单搜索 UP 投稿")
                    }
                }

                for ((folder, res) in favJobs.awaitAll()) {
                    if (gen != searchGeneration) return@coroutineScope
                    when (res) {
                        is BiliResult.Ok -> {
                            anySuccess = true
                            for (v in res.value.items) {
                                if (v.playable && seen.add(v.bvid)) {
                                    hits.add(
                                        NightSearchHit(
                                            bvid = v.bvid,
                                            title = v.title,
                                            coverUrl = v.coverUrl,
                                            durationText = formatDurationSeconds(v.durationSeconds),
                                            upName = v.upName,
                                            upMid = v.upMid,
                                            sourceLabel = folder.title,
                                            queueContext = QueueContext.FavFolder(
                                                mediaId = folder.id,
                                                title = folder.title,
                                                page = 1,
                                                keyword = keyword,
                                            ),
                                        ),
                                    )
                                }
                            }
                        }

                        else -> lastError = res.errorTextRes("白名单搜索收藏夹")
                    }
                }

                for ((season, res) in seasonJobs.awaitAll()) {
                    if (gen != searchGeneration) return@coroutineScope
                    when (res) {
                        is BiliResult.Ok<*> -> {
                            anySuccess = true
                            when (val data = res.value) {
                                is dev.bilby.data.SpaceCollectionDetailPage -> {
                                    for (v in data.items) {
                                        val matches = v.title.contains(keyword, ignoreCase = true) ||
                                            v.bvid.equals(keyword, ignoreCase = true)
                                        if (matches && seen.add(v.bvid)) {
                                            hits.add(
                                                NightSearchHit(
                                                    bvid = v.bvid,
                                                    title = v.title,
                                                    coverUrl = v.coverUrl,
                                                    durationText = v.durationText,
                                                    upName = season.upName,
                                                    upMid = season.upMid,
                                                    sourceLabel = season.title,
                                                    queueContext = QueueContext.Collection(
                                                        mid = season.upMid,
                                                        id = season.id,
                                                        isSeason = true,
                                                        name = season.title,
                                                    ),
                                                ),
                                            )
                                        }
                                    }
                                }

                                is dev.bilby.data.FavPage -> {
                                    for (v in data.items) {
                                        if (v.playable && seen.add(v.bvid)) {
                                            hits.add(
                                                NightSearchHit(
                                                    bvid = v.bvid,
                                                    title = v.title,
                                                    coverUrl = v.coverUrl,
                                                    durationText = formatDurationSeconds(v.durationSeconds),
                                                    upName = v.upName,
                                                    upMid = v.upMid,
                                                    sourceLabel = season.title,
                                                    queueContext = QueueContext.FavFolder(
                                                        mediaId = season.id,
                                                        title = season.title,
                                                        page = 1,
                                                        keyword = keyword,
                                                    ),
                                                ),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        is BiliResult.ApiError, is BiliResult.Failure -> {
                            lastError = res.errorTextRes("白名单搜索订阅合集")
                        }

                        null -> Unit
                    }
                }
            }
            if (gen != searchGeneration) return@launch
            _state.update {
                it.copy(
                    searchLoading = false,
                    searchResults = hits,
                    searchError = if (hits.isEmpty() && !anySuccess) lastError else null,
                )
            }
        }
    }

    fun closeSearch() {
        searchGeneration++
        searchJob?.cancel()
        _state.update {
            it.copy(
                searchQuery = "",
                appliedSearchQuery = "",
                searchLoading = false,
                searchResults = emptyList(),
                searchError = null,
            )
        }
    }

    fun selectUp(mid: Long?) {
        val ups = _state.value.allowedUps
        if (ups.isEmpty()) return
        val normalized = if (ups.size == 1) {
            ups.first().mid
        } else {
            mid?.takeIf { target -> ups.any { it.mid == target } }
        }
        userPinnedMid = normalized
        if (normalized == _state.value.selectedMid && _state.value.items.isNotEmpty()) return
        if (normalized == _state.value.selectedMid && (_state.value.loading || _state.value.error == null)) return
        _state.update { it.copy(selectedMid = normalized) }
        startFreshLoad(ups, normalized)
    }

    fun retry() {
        val current = _state.value
        if (current.allowedUps.isEmpty()) return
        if (current.items.isEmpty()) {
            startFreshLoad(current.allowedUps, current.selectedMid)
        } else {
            loadMore()
        }
    }

    fun refresh() {
        val current = _state.value
        if (current.allowedUps.isEmpty()) return
        val activeUps = current.selectedMid?.let { mid ->
            current.allowedUps.filter { it.mid == mid }
        } ?: current.allowedUps
        if (activeUps.isEmpty()) return

        generation += 1
        val reqGen = generation
        loadJob?.cancel()
        _state.update { it.copy(refreshing = true, appending = false, error = null) }
        val freshSession = createSession(activeUps, singleUpMode = current.selectedMid != null)
        loadJob = viewModelScope.launch {
            val outcome = freshSession.loadNextBatch()
            if (reqGen != generation) return@launch
            when {
                outcome.items.isNotEmpty() || outcome.anySuccess -> {
                    session = freshSession
                    _state.update {
                        it.copy(
                            items = outcome.items,
                            loading = false,
                            refreshing = false,
                            appending = false,
                            hasMore = outcome.hasMore,
                            error = outcome.lastError,
                            singleUpTotalCount = freshSession.singleTotalCount,
                        )
                    }
                }

                else -> {
                    val err = outcome.lastError
                    _state.update { state ->
                        state.copy(
                            refreshing = false,
                            loading = false,
                            appending = false,
                            error = if (state.items.isEmpty()) err else state.error,
                        )
                    }
                }
            }
        }
    }

    fun loadMore() {
        val current = _state.value
        val activeSession = session ?: return
        if (current.loading || current.refreshing || current.appending || !current.hasMore) return
        val reqGen = generation
        _state.update { it.copy(appending = true, error = null) }
        loadJob = viewModelScope.launch {
            val outcome = activeSession.loadNextBatch()
            if (reqGen != generation) return@launch
            if (outcome.items.isEmpty() && !outcome.anySuccess && outcome.lastError != null) {
                _state.update {
                    it.copy(
                        appending = false,
                        hasMore = outcome.hasMore,
                        error = outcome.lastError,
                    )
                }
            } else {
                _state.update { state ->
                    val existingBvids = state.items.mapTo(HashSet()) { it.bvid }
                    val added = outcome.items.filter { existingBvids.add(it.bvid) }
                    state.copy(
                        items = state.items + added,
                        appending = false,
                        hasMore = outcome.hasMore,
                        error = outcome.lastError,
                        singleUpTotalCount = activeSession.singleTotalCount,
                    )
                }
            }
        }
    }

    fun addToView(item: NightVideoItem, onAdded: (() -> Unit)? = null) {
        viewModelScope.launch {
            val message = when (toViewRepository.add(item.bvid)) {
                is BiliResult.Ok -> {
                    onAdded?.invoke()
                    Res.string.feed_toview_added
                }
                else -> Res.string.feed_toview_failed
            }
            noticeId += 1
            _state.update { it.copy(toViewNotice = NightToViewNotice(noticeId, message)) }
        }
    }

    private suspend fun loadAllSeasonPages(
        season: WhitelistedCollectedSeason,
    ): BiliResult<dev.bilby.data.SpaceCollectionDetailPage> {
        val first = spaceRepository.loadCollectionDetail(
            mid = season.upMid,
            id = season.id,
            isSeason = true,
            page = 1,
        )
        if (first !is BiliResult.Ok) return first
        val firstPage = first.value
        val pageSize = dev.bilby.data.SpaceRepository.COLLECTION_PAGE_SIZE
        if (firstPage.items.isEmpty() || firstPage.items.size >= firstPage.total) return first
        val allItems = firstPage.items.toMutableList()
        val maxPages = ((firstPage.total + pageSize - 1) / pageSize).coerceAtMost(MAX_SEASON_SEARCH_PAGES)
        for (page in 2..maxPages) {
            val next = spaceRepository.loadCollectionDetail(
                mid = season.upMid,
                id = season.id,
                isSeason = true,
                page = page,
            )
            if (next is BiliResult.Ok) {
                if (next.value.items.isEmpty()) break
                allItems.addAll(next.value.items)
                if (allItems.size >= next.value.total) break
            } else {
                break
            }
        }
        return BiliResult.Ok(firstPage.copy(items = allItems))
    }

    fun clearToViewNotice() {
        _state.update { it.copy(toViewNotice = null) }
    }

    private fun onAllowedUpsChanged(ups: List<WhitelistedUp>) {
        val prev = _state.value
        val nextSelected = when {
            ups.isEmpty() -> null
            ups.size == 1 -> ups.first().mid
            else -> userPinnedMid?.takeIf { target -> ups.any { it.mid == target } }
        }
        val midsChanged = prev.allowedUps.map { it.mid } != ups.map { it.mid } ||
            prev.selectedMid != nextSelected
        val upByMid = ups.associateBy { it.mid }

        if (!midsChanged && ups.isNotEmpty() && (prev.items.isNotEmpty() || prev.loading)) {
            _state.update { state ->
                state.copy(
                    allowedUps = ups,
                    items = state.items.map { item -> upByMid[item.up.mid]?.let { item.copy(up = it) } ?: item },
                )
            }
            return
        }

        _state.update { it.copy(allowedUps = ups, selectedMid = nextSelected) }
        if (ups.isEmpty()) {
            generation += 1
            loadJob?.cancel()
            session = null
            _state.update {
                it.copy(
                    items = emptyList(),
                    loading = false,
                    refreshing = false,
                    appending = false,
                    hasMore = false,
                    error = null,
                    singleUpTotalCount = 0,
                )
            }
        } else {
            startFreshLoad(ups, nextSelected)
        }
    }

    private fun startFreshLoad(ups: List<WhitelistedUp>, selectedMid: Long?) {
        val activeUps = selectedMid?.let { mid -> ups.filter { it.mid == mid } } ?: ups
        if (activeUps.isEmpty()) return

        generation += 1
        val reqGen = generation
        loadJob?.cancel()
        val freshSession = createSession(activeUps, singleUpMode = selectedMid != null)
        session = freshSession
        _state.update {
            it.copy(
                items = emptyList(),
                loading = true,
                refreshing = false,
                appending = false,
                hasMore = true,
                error = null,
                singleUpTotalCount = 0,
            )
        }
        loadJob = viewModelScope.launch {
            val outcome = freshSession.loadNextBatch()
            if (reqGen != generation) return@launch
            if (outcome.items.isEmpty() && !outcome.anySuccess && outcome.lastError != null) {
                _state.update {
                    it.copy(
                        loading = false,
                        hasMore = outcome.hasMore,
                        error = outcome.lastError,
                    )
                }
            } else {
                _state.update {
                    it.copy(
                        items = outcome.items,
                        loading = false,
                        hasMore = outcome.hasMore,
                        error = outcome.lastError,
                        singleUpTotalCount = freshSession.singleTotalCount,
                    )
                }
            }
        }
    }

    private fun createSession(ups: List<WhitelistedUp>, singleUpMode: Boolean): MergeSession {
        return MergeSession(
            cursors = ups.map { UpCursor(it) },
            singleUpMode = singleUpMode,
            spaceRepository = spaceRepository,
        )
    }

    private class UpCursor(
        val up: WhitelistedUp,
        var nextCursorAid: Long? = null,
        var pageNumber: Int = 1,
        var hasMore: Boolean = true,
        var total: Int = 0,
        val buffer: ArrayDeque<Pair<SpaceVideoItem, Int>> = ArrayDeque(),
    )

    private class BatchOutcome(
        val items: List<NightVideoItem>,
        val hasMore: Boolean,
        val anySuccess: Boolean,
        val lastError: StringResource?,
    )

    private class MergeSession(
        private val cursors: List<UpCursor>,
        private val singleUpMode: Boolean,
        private val spaceRepository: SpaceRepository,
    ) {
        private val seenBvids = HashSet<String>()

        val singleTotalCount: Int
            get() = if (singleUpMode) cursors.firstOrNull()?.total ?: 0 else 0

        suspend fun loadNextBatch(): BatchOutcome {
            if (singleUpMode) {
                val cursor = cursors.firstOrNull() ?: return BatchOutcome(emptyList(), false, false, null)
                if (!cursor.hasMore) return BatchOutcome(emptyList(), false, true, null)
                val collected = ArrayList<NightVideoItem>()
                var anySuccess = false
                var lastError: StringResource? = null
                var rounds = 0
                while (collected.isEmpty() && cursor.hasMore && rounds < MAX_REFETCH_ROUNDS) {
                    rounds += 1
                    val requestedPage = cursor.pageNumber
                    // 夜间白名单投稿列表走 App 端游标接口（notes/space-archive-cursor.md）。
                    when (
                        val result = spaceRepository.loadArchiveCursorPage(
                            mid = cursor.up.mid,
                            order = SpaceArchiveOrder.Pubdate,
                            cursorAid = cursor.nextCursorAid,
                        )
                    ) {
                        is BiliResult.Ok -> {
                            anySuccess = true
                            val page = result.value
                            if (page.total > 0) cursor.total = page.total
                            cursor.nextCursorAid = page.nextCursorAid
                            cursor.hasMore = page.hasMore && page.nextCursorAid != null
                            if (page.items.isNotEmpty() || cursor.hasMore) {
                                cursor.pageNumber = requestedPage + 1
                            }
                            page.items
                                .filter { seenBvids.add(it.bvid) }
                                .mapTo(collected) { NightVideoItem(cursor.up, it, requestedPage) }
                        }

                        else -> {
                            lastError = result.errorTextRes("夜览取投稿")
                            break
                        }
                    }
                }
                return BatchOutcome(
                    items = collected,
                    hasMore = cursor.hasMore,
                    anySuccess = anySuccess,
                    lastError = lastError,
                )
            }

            val batch = ArrayList<NightVideoItem>(BATCH_SIZE)
            var anySuccess = false
            var lastError: StringResource? = null
            var refetchRounds = 0

            while (batch.size < BATCH_SIZE) {
                val needFetch = cursors.filter { it.buffer.isEmpty() && it.hasMore }
                var fetchFailed = false
                if (needFetch.isNotEmpty()) {
                    if (refetchRounds >= MAX_REFETCH_ROUNDS) break
                    refetchRounds += 1
                    val responses = coroutineScope {
                        needFetch.map { cursor ->
                            val requestedPage = cursor.pageNumber
                            val requestedCursorAid = cursor.nextCursorAid
                            async {
                                Triple(
                                    cursor,
                                    requestedPage,
                                    // 夜间多 UP 归并走 App 端游标接口（notes/space-archive-cursor.md）。
                                    spaceRepository.loadArchiveCursorPage(
                                        mid = cursor.up.mid,
                                        order = SpaceArchiveOrder.Pubdate,
                                        cursorAid = requestedCursorAid,
                                    ),
                                )
                            }
                        }.awaitAll()
                    }
                    for ((cursor, requestedPage, result) in responses) {
                        when (result) {
                            is BiliResult.Ok -> {
                                anySuccess = true
                                val page = result.value
                                if (page.total > 0) cursor.total = page.total
                                page.items.forEach { video -> cursor.buffer.addLast(video to requestedPage) }
                                cursor.nextCursorAid = page.nextCursorAid
                                cursor.hasMore = page.hasMore && page.nextCursorAid != null
                                if (page.items.isNotEmpty() || cursor.hasMore) {
                                    cursor.pageNumber = requestedPage + 1
                                }
                            }

                            else -> {
                                lastError = result.errorTextRes("夜览取投稿")
                                fetchFailed = true
                            }
                        }
                    }
                }

                // 某个 UP 本页拉取失败时保留其 nextCursorAid 与 hasMore，停在这里交给重试，不越过它继续吐旧视频。
                if (fetchFailed) break
                // 仍有待补页的 UP 还没拿到这一段头部数据时不再继续吐旧视频，保证跨 UP 时间倒序不乱序。
                if (cursors.any { it.buffer.isEmpty() && it.hasMore }) continue

                val bestCursor = cursors
                    .filter { it.buffer.isNotEmpty() }
                    .maxByOrNull { it.buffer.first().first.publishedAtEpochSeconds }
                    ?: break

                val (video, page) = bestCursor.buffer.removeFirst()
                if (seenBvids.add(video.bvid)) {
                    batch.add(NightVideoItem(bestCursor.up, video, page))
                }
            }

            val hasMore = cursors.any { it.buffer.isNotEmpty() || it.hasMore }
            return BatchOutcome(
                items = batch,
                hasMore = hasMore,
                anySuccess = anySuccess || batch.isNotEmpty(),
                lastError = lastError,
            )
        }
    }

    private companion object {
        const val MAX_SEASON_SEARCH_PAGES = 10
    }
}
