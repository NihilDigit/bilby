package dev.bilby.data

import dev.bilby.BiliLog
import dev.bilby.player.resumePositionMillis
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 合集/系列唯一键。合集(season)与系列(series)的 id 空间各自独立，必须成对区分。 */
@Serializable
data class CollectionKey(
    val isSeason: Boolean,
    val id: Long,
)

/** 单集未完播时的本地进度快照，用于在目录项上绘制封面底部细进度条与断点提示。 */
@Serializable
data class EpisodeProgress(
    val positionMillis: Long = 0L,
    val durationMillis: Long = 0L,
)

/**
 * 单个合集或系列的本机观看进度记录。
 *
 * 独立于走 `fallbackToDestructiveMigration` 的 [dev.bilby.data.db.BilbyDatabase] 落盘，
 * 保证缓存表升级不会丢失用户的合集观看记录。
 */
@Serializable
data class CollectionProgress(
    val isSeason: Boolean,
    val id: Long,
    val lastBvid: String,
    val lastCid: Long = 0L,
    val lastTitle: String = "",
    val positionMillis: Long = 0L,
    val durationMillis: Long = 0L,
    val completed: Boolean = false,
    /** 最近观看条目在默认顺序（非倒序）下的 0-based 下标，未知时为 null。 */
    val defaultOrderIndex: Int? = null,
    /** 该合集/系列已知的总集数，未知时为 0。 */
    val totalCount: Int = 0,
    val updatedAtMillis: Long = 0L,
    val watchedBvids: Set<String> = emptySet(),
    /** 未完播的各集断点位置，完播并进入 [watchedBvids] 后自动移出以保持文件精简。 */
    val episodePositions: Map<String, EpisodeProgress> = emptyMap(),
) {
    val key: CollectionKey get() = CollectionKey(isSeason = isSeason, id = id)
}

/** 一次播放进度上报对应的目标合集/系列与位置线索。 */
data class CollectionPlaybackTarget(
    val isSeason: Boolean,
    val id: Long,
    val defaultOrderIndex: Int? = null,
    val totalCount: Int = 0,
    val title: String = "",
)

/**
 * 合集与系列观看进度的独立 JSON 持久化存储。
 *
 * - 落盘于 `platform.filesDir` 下的独立 JSON 文件（先写临时文件再 rename 原子替换），不碰 Room 缓存库。
 * - 当账号开启「暂停记录观看历史」时停止写入；清空记录或登出时同步清内存并删除文件。
 * - 与 [dev.bilby.player.ProgressSession] 对齐：忽略不足 1 秒的起播位置，仅在完播或进度达到 85%
 *   时将条目加入 `watchedBvids`。
 */
class CollectionProgressStore(
    private val file: File,
    private val json: Json,
    private val isHistoryPaused: () -> Boolean = { false },
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val lock = Mutex()

    @Volatile
    private var loaded = false

    private val _entries = MutableStateFlow<Map<CollectionKey, CollectionProgress>>(emptyMap())
    val entries: StateFlow<Map<CollectionKey, CollectionProgress>> = _entries.asStateFlow()

    /**
     * 从目录页点开系列（`isSeason == false`）时暂存的正序下标与总集数。
     * 不在此刻写盘也不标记已看，待播放推进到真实位置后再并入持久化记录。
     */
    private val rememberedOrders = ConcurrentHashMap<EpisodeOrderKey, EpisodeOrderHint>()

    suspend fun ensureLoaded() {
        if (loaded) return
        lock.withLock {
            if (loaded) return
            val diskEntries = readFromDisk()
            _entries.value = diskEntries
            loaded = true
        }
    }

    fun observe(isSeason: Boolean, id: Long): Flow<CollectionProgress?> {
        val key = CollectionKey(isSeason = isSeason, id = id)
        return _entries
            .onStart { ensureLoaded() }
            .map { it[key] }
            .distinctUntilChanged()
    }

    fun observeCount(): Flow<Int> = _entries
        .onStart { ensureLoaded() }
        .map { it.size }
        .distinctUntilChanged()

    suspend fun get(isSeason: Boolean, id: Long): CollectionProgress? {
        ensureLoaded()
        return _entries.value[CollectionKey(isSeason = isSeason, id = id)]
    }

    suspend fun snapshot(): Map<CollectionKey, CollectionProgress> {
        ensureLoaded()
        return _entries.value
    }

    /** 暂存用户在合集/系列目录点击某集时已知的默认顺序下标，不产生 0 秒观看记录。 */
    fun rememberEpisodeOrder(
        isSeason: Boolean,
        id: Long,
        bvid: String,
        defaultOrderIndex: Int?,
        totalCount: Int,
    ) {
        if (id <= 0L || bvid.isBlank()) return
        if (defaultOrderIndex == null && totalCount <= 0) return
        rememberedOrders[EpisodeOrderKey(isSeason, id, bvid)] = EpisodeOrderHint(
            defaultOrderIndex = defaultOrderIndex?.takeIf { it >= 0 },
            totalCount = totalCount.coerceAtLeast(0),
        )
    }

    /**
     * 记录一次来自播放层的有效观看进度。
     *
     * - 暂停历史开启时静默忽略。
     * - 未完播且位置不足 [MIN_RECORD_POSITION_MILLIS]（1 秒）时忽略，避免 0 秒起播污染进度或误标已看。
     * - 仅当 [completed] 为真或 `durationMillis > 0 && positionMillis >= (durationMillis * 85) / 100`
     *   时加入 `watchedBvids` 并记为已完成。
     */
    suspend fun recordProgress(
        isSeason: Boolean,
        id: Long,
        bvid: String,
        cid: Long,
        title: String,
        positionMillis: Long,
        durationMillis: Long,
        completed: Boolean,
        defaultOrderIndex: Int? = null,
        totalCount: Int = 0,
    ) {
        if (id <= 0L || bvid.isBlank()) return
        if (isHistoryPaused()) return
        val safePosition = positionMillis.coerceAtLeast(0L)
        val safeDuration = durationMillis.coerceAtLeast(0L)
        if (safePosition < MIN_RECORD_POSITION_MILLIS && !completed) return

        val watchedNow = completed || isWatchedByProgress(safePosition, safeDuration)
        val hint = rememberedOrders[EpisodeOrderKey(isSeason, id, bvid)]
        val key = CollectionKey(isSeason = isSeason, id = id)

        lock.withLock {
            if (!loaded) {
                _entries.value = readFromDisk()
                loaded = true
            }
            val currentMap = _entries.value
            val existing = currentMap[key]

            val resolvedOrderIndex = defaultOrderIndex?.takeIf { it >= 0 }
                ?: hint?.defaultOrderIndex
                ?: existing?.takeIf { it.lastBvid == bvid }?.defaultOrderIndex
            val resolvedTotalCount = totalCount.takeIf { it > 0 }
                ?: hint?.totalCount?.takeIf { it > 0 }
                ?: existing?.totalCount
                ?: 0
            val resolvedTitle = title.ifBlank {
                existing?.takeIf { it.lastBvid == bvid }?.lastTitle.orEmpty()
            }
            val nextWatched = if (watchedNow) {
                existing?.watchedBvids.orEmpty() + bvid
            } else {
                existing?.watchedBvids.orEmpty()
            }
            val nextPositions = existing?.episodePositions.orEmpty().toMutableMap()
            if (watchedNow || bvid in nextWatched) {
                nextPositions.remove(bvid)
            } else {
                val prevDuration = nextPositions[bvid]?.durationMillis ?: 0L
                nextPositions[bvid] = EpisodeProgress(
                    positionMillis = safePosition,
                    durationMillis = safeDuration.takeIf { it > 0L } ?: prevDuration,
                )
            }

            val updated = CollectionProgress(
                isSeason = isSeason,
                id = id,
                lastBvid = bvid,
                lastCid = cid.takeIf { it > 0L } ?: existing?.takeIf { it.lastBvid == bvid }?.lastCid ?: 0L,
                lastTitle = resolvedTitle,
                positionMillis = safePosition,
                durationMillis = safeDuration.takeIf { it > 0L }
                    ?: existing?.takeIf { it.lastBvid == bvid }?.durationMillis
                    ?: 0L,
                completed = watchedNow,
                defaultOrderIndex = resolvedOrderIndex,
                totalCount = resolvedTotalCount,
                updatedAtMillis = clock(),
                watchedBvids = nextWatched,
                episodePositions = nextPositions,
            )
            val nextMap = currentMap + (key to updated)
            _entries.value = nextMap
            writeToDisk(nextMap)
        }
    }

    /** 清空全部合集与系列观看记录并删除磁盘文件。 */
    suspend fun clearAll() {
        rememberedOrders.clear()
        lock.withLock {
            loaded = true
            _entries.value = emptyMap()
            writeToDisk(emptyMap())
        }
    }

    private suspend fun readFromDisk(): Map<CollectionKey, CollectionProgress> = withContext(Dispatchers.IO) {
        if (!file.isFile) return@withContext emptyMap()
        runCatching {
            val catalog = json.decodeFromString<StoredCatalog>(file.readText())
            catalog.items
                .filter { it.id > 0L && it.lastBvid.isNotBlank() }
                .associateBy { it.key }
        }.onFailure {
            BiliLog.w("Failed to read collection progress file=${file.name}", it)
        }.getOrDefault(emptyMap())
    }

    private suspend fun writeToDisk(entries: Map<CollectionKey, CollectionProgress>) = withContext(Dispatchers.IO) {
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "${file.name}.tmp")
            if (entries.isEmpty()) {
                temp.delete()
                file.delete()
                return@runCatching
            }
            val payload = StoredCatalog(
                version = CATALOG_VERSION,
                items = entries.values.sortedByDescending { it.updatedAtMillis },
            )
            temp.writeText(json.encodeToString(StoredCatalog.serializer(), payload))
            if (!temp.renameTo(file)) {
                file.writeText(temp.readText())
                temp.delete()
            }
        }.onFailure {
            BiliLog.w("Failed to write collection progress file=${file.name}", it)
        }
    }

    @Serializable
    private data class StoredCatalog(
        val version: Int = CATALOG_VERSION,
        val items: List<CollectionProgress> = emptyList(),
    )

    private data class EpisodeOrderKey(
        val isSeason: Boolean,
        val id: Long,
        val bvid: String,
    )

    private data class EpisodeOrderHint(
        val defaultOrderIndex: Int?,
        val totalCount: Int,
    )

    companion object {
        private const val CATALOG_VERSION = 1

        /** 与 ProgressSession 一致：忽略不足 1 秒的起播位置。 */
        const val MIN_RECORD_POSITION_MILLIS = 1_000L

        /** 达到视频总时长 85% 即视为已看完。 */
        const val WATCHED_THRESHOLD_PERCENT = 85L
    }
}

/** 是否达到 85% 已看阈值。 */
fun isWatchedByProgress(positionMillis: Long, durationMillis: Long): Boolean =
    durationMillis > 0L &&
        positionMillis >= (durationMillis * CollectionProgressStore.WATCHED_THRESHOLD_PERCENT) / 100L

/**
 * 将列表当前展示顺序下的 0-based 下标换算为默认顺序（非倒序）下的 0-based 下标。
 * 倒序且未知总集数时无法反推，返回 null。
 */
fun computeDefaultOrderIndex(
    displayIndex: Int,
    totalCount: Int,
    reversed: Boolean,
): Int? {
    if (displayIndex < 0) return null
    if (!reversed) return displayIndex
    if (totalCount <= 0) return null
    return (totalCount - 1 - displayIndex).coerceAtLeast(0)
}

/**
 * 根据默认顺序下的 0-based 下标与当前展示方向，计算 `PagedFeed.open()` 应锚定的 1-based 页码。
 */
fun computeCollectionAnchorPage(
    defaultOrderIndex: Int?,
    totalCount: Int,
    reversed: Boolean,
    pageSize: Int = SpaceRepository.COLLECTION_PAGE_SIZE,
): Int {
    val idx = defaultOrderIndex ?: return 1
    if (idx < 0 || pageSize <= 0) return 1
    val effectiveIndex = if (reversed) {
        if (totalCount <= 0) return 1
        (totalCount - 1 - idx).coerceAtLeast(0)
    } else {
        idx
    }
    return effectiveIndex / pageSize + 1
}

/**
 * 解析当前播放条目归属的合集/系列目标（可同时命中详情里的合集与队列上下文里的系列）。
 *
 * 优先级与来源：
 * 1. 已缓存的 [VideoDetail]（`seasonId > 0`），直接给出 `seasonEpisodes` 的精确默认序号与总数；
 * 2. 活帧上下文 [QueueContext.Collection]（覆盖系列 `isSeason == false` 与带排序的合集目录）；
 * 3. 活帧补全后的 [QueueSource]（覆盖从归属解析 `fromSeries` / `fromSeason` 进入的场景）。
 */
fun resolveCollectionTargets(
    bvid: String,
    cachedDetail: VideoDetail?,
    frameContext: QueueContext?,
    frameSource: QueueSource?,
    sourcePosition: Int?,
    sourceTotal: Int?,
    detached: Boolean,
    fallbackTitle: String = "",
): List<CollectionPlaybackTarget> {
    if (bvid.isBlank()) return emptyList()
    val byKey = LinkedHashMap<CollectionKey, CollectionPlaybackTarget>()
    val title = cachedDetail?.title?.takeIf { it.isNotBlank() } ?: fallbackTitle

    if (cachedDetail != null && cachedDetail.seasonId > 0L) {
        val index = cachedDetail.seasonEpisodes.indexOfFirst { it.bvid == bvid }.takeIf { it >= 0 }
        val total = cachedDetail.seasonEpisodes.size
        val key = CollectionKey(isSeason = true, id = cachedDetail.seasonId)
        byKey[key] = CollectionPlaybackTarget(
            isSeason = true,
            id = cachedDetail.seasonId,
            defaultOrderIndex = index,
            totalCount = total,
            title = title,
        )
    }

    val effectiveTotal = sourceTotal?.takeIf { it > 0 } ?: 0
    val displayIndex = if (!detached && sourcePosition != null && sourcePosition > 0) sourcePosition - 1 else null

    val collectionCtx = frameContext as? QueueContext.Collection
    if (collectionCtx != null && collectionCtx.id > 0L) {
        val key = CollectionKey(isSeason = collectionCtx.isSeason, id = collectionCtx.id)
        val orderIdx = displayIndex?.let {
            computeDefaultOrderIndex(it, effectiveTotal, reversed = collectionCtx.reversed)
        }
        val existing = byKey[key]
        byKey[key] = CollectionPlaybackTarget(
            isSeason = collectionCtx.isSeason,
            id = collectionCtx.id,
            defaultOrderIndex = existing?.defaultOrderIndex ?: orderIdx,
            totalCount = existing?.totalCount?.takeIf { it > 0 } ?: effectiveTotal,
            title = existing?.title?.ifBlank { title } ?: title,
        )
    }

    if (frameSource != null && frameSource.id > 0L) {
        val key = CollectionKey(isSeason = frameSource.isSeason, id = frameSource.id)
        val sameAsCtx = collectionCtx != null &&
            collectionCtx.isSeason == frameSource.isSeason &&
            collectionCtx.id == frameSource.id
        val reversed = if (sameAsCtx) collectionCtx.reversed else false
        val orderIdx = displayIndex?.let {
            computeDefaultOrderIndex(it, effectiveTotal, reversed = reversed)
        }
        val existing = byKey[key]
        byKey[key] = CollectionPlaybackTarget(
            isSeason = frameSource.isSeason,
            id = frameSource.id,
            defaultOrderIndex = existing?.defaultOrderIndex ?: orderIdx,
            totalCount = existing?.totalCount?.takeIf { it > 0 } ?: effectiveTotal,
            title = existing?.title?.ifBlank { title } ?: title,
        )
    }

    return byKey.values.toList()
}

/**
 * 合并显式起播位置、云端/本地续播位置与一次性合集续播兜底断点。
 *
 * - 若调用方显式指定了 [explicitOverrideMillis]（如切画质、云端续播提示、帧恢复），直接采用它；
 * - 否则当 [fallbackResumeMillis] 有效时，先经 [resumePositionMillis] 做片尾安全裁切（避免跳到片尾之外），
 *   再与云端/本地续播点取较大者，确保开启暂停历史或云端未同步时也能精准续播。
 */
fun resolveEffectiveResumeMillis(
    explicitOverrideMillis: Long?,
    cloudOrLocalStartMillis: Long,
    fallbackResumeMillis: Long?,
    durationMillis: Long,
    finishedThresholdMillis: Long? = null,
): Long {
    if (explicitOverrideMillis != null) return explicitOverrideMillis.coerceAtLeast(0L)
    val base = cloudOrLocalStartMillis.coerceAtLeast(0L)
    val rawFallback = fallbackResumeMillis?.takeIf { it > 0L } ?: return base
    val safeFallback = if (durationMillis > 0L) {
        if (finishedThresholdMillis != null) {
            resumePositionMillis(rawFallback, durationMillis, finishedThresholdMillis)
        } else {
            resumePositionMillis(rawFallback, durationMillis)
        }
    } else {
        rawFallback
    }
    return maxOf(base, safeFallback)
}
