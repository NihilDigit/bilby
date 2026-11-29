package dev.bilby.offline

import dev.bilby.BiliLog
import dev.bilby.api.BiliClient
import dev.bilby.api.BiliResult
import dev.bilby.danmaku.DanmakuRepository
import dev.bilby.data.PlayInfo
import dev.bilby.data.VideoDetail
import dev.bilby.data.VideoRepository
import dev.bilby.data.VideoStat
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 一条要缓存的东西,由界面递进来。cid 允许为 0 —— 队列项的身份只有 bvid,面板上除当前这条
 * 之外的行都不知道自己是哪一 P(见 [dev.bilby.ui.video.OfflineTarget]),由这里用视频详情补上。
 */
data class OfflineRequest(
    val bvid: String,
    val cid: Long,
    val title: String,
    val upName: String,
    val coverUrl: String,
    val durationSeconds: Long,
    /** 用户选的清晰度档。真正下到哪一档由 [dev.bilby.player.selectStreams] 决定,可能降级。 */
    val qualityId: Int,
    /** 可选合集元信息,入队时若已知可直接带入,下载时也会从视频详情补全。 */
    val seasonId: Long = 0,
    val seasonTitle: String = "",
    val seasonMid: Long = 0,
)

/**
 * 离线下载器。**全 app 一个**,活在 [dev.bilby.AppContainer] 的生命周期上 —— 下载不该因为
 * 用户离开播放页就停,那正是这个功能的用途。
 *
 * ## 为什么不用 Media3 的 `DownloadManager`
 *
 * 它自带队列、断点、进度、进程重启恢复和前台服务,本来是首选。三条前提在 B 站这条链路上
 * 不成立:
 *
 * 1. **直链会过期,而 `DownloadRequest` 的 URI 换不了。** playurl 给的是带签名、有时效的
 *    CDN 地址,下载被打断几小时后恢复必然 403。`DownloadManager` 没有"重新解析这个请求的
 *    地址"的钩子,只会拿着死链一直重试到放弃。而换地址要重走一次 WBI 签名的 playurl,
 *    那是我们自己的仓库。这里的处理见 [DownloadFailure.Expired]。
 * 2. **一个条目是两条流。** DASH 的视频与音频是两个独立 URL,而一个 `Download` 只认一个
 *    URI —— 一条视频要拆成两个互不相干的 Download,"这条缓存好了没有"还得自己拼回来。
 * 3. **它的字节按 URL 索引、存成不透明分片。** 要让播放端认得,得给每条 Download 设
 *    `customCacheKey`,再让所有播放调用点叠一层 `CacheDataSource` 并遵守同一份 key 约定。
 *    落成普通文件之后,离线播放复用的是现成的 `MergingMediaSource`,播放器一行都不用改。
 *
 * 代价是队列、断点、退避要自己写,换来的是过期能自愈、文件明文可查、播放路径不变。
 *
 * 一并放弃的还有它带的两样约束设施:`Requirements`(只在 WiFi、只在充电时下)与
 * `Scheduler`(条件不满足时把任务挂起,满足了再把服务拉起来)。这里只补了其中"有网"这一条:
 * 断网时正在下的那条挂起等网,不消耗重试次数(见 [downloadWithRefresh]);进程死后没下完的
 * 那些在下次启动时自动重新排队(见 init)。网络类型与电量不看,要不要有是行为变更,另议。
 *
 * ## 并发度可调,默认 1
 *
 * 这里原本写死 1,理由是"同时下三条只会让三条都慢"。那句话对带宽是瓶颈的情形成立,而 owner
 * 的实测是瓶颈常在单条 CDN 连接上 —— 一条只跑到几百 KB/s,三条就是三倍。所以改成设置项,
 * 上限 3:再往上瓶颈换成风控(每条都要先打一次 playurl),那是这条链路上最贵的东西。
 *
 * 用令牌通道限流,而不是按设置数去起对应条数的消费者协程:后者在用户改设置时只能靠取消协程
 * 生效,而被取消的那条正下到一半。令牌的做法让改动只影响**下一条**开始的下载,已经在飞的那些
 * 走完自己的路。
 */
class OfflineDownloader(
    private val scope: CoroutineScope,
    private val store: OfflineStore,
    private val client: BiliClient,
    private val videoRepository: VideoRepository,
    private val danmakuRepository: DanmakuRepository,
    /** 用户设的并发度,见 [dev.bilby.data.SettingsStore.offlineConcurrency]。 */
    private val concurrency: Flow<Int>,
    /**
     * 用户设的编码偏好,取流时现读。和在线播放用同一份([dev.bilby.data.PlayerPrefs.codec]):
     * 设成 AVC 的人多半是设备解不动 HEVC/AV1,缓存下来一份解不动的文件比在线时更糟 —— 离线时
     * 连换一档的机会都没有。
     */
    private val preferredCodecs: suspend () -> List<Int>,
    /** 此刻有没有网,见 [dev.bilby.player.hasInternetNetwork]。 */
    private val hasNetwork: () -> Boolean,
    /** 挂起到有网为止。 */
    private val awaitNetwork: suspend () -> Unit,
    /** 盘满时摆在条目上的那句话。走资源而不是常量,这一句要跟着界面语言。 */
    private val diskFullReason: () -> String,
    /** 有活儿要干/干完了。宿主用它拉起或收掉前台服务,见 [OfflineDownloadService]。 */
    private val onBusyChanged: (Boolean) -> Unit = {},
) {

    private val _items = MutableStateFlow<List<OfflineItem>>(emptyList())

    /** 盘上的全部条目 + 正在下的那条,按创建时间倒序。界面只读这一份。 */
    val items: StateFlow<List<OfflineItem>> = _items.asStateFlow()

    private data class PendingEntry(
        val ticket: Long,
        val key: String,
        val request: OfflineRequest,
    )

    private class RunningEntry(
        val ticket: Long,
        val requestKey: String,
        val job: Job,
        @Volatile var resolvedKey: String? = null,
        @Volatile var resolvedCid: Long = 0L,
    )

    private data class DetachedWork(
        val jobs: List<Job>,
        val affectedKeys: Set<String>,
        val resolvedCids: Set<Long>,
    )

    private val queueLock = Any()

    /**
     * 串行化队列控制操作(入队/暂停/继续/重试/删除/清空),避免连续点击"暂停→继续"或"入队→清空"
     * 时两条控制协程交错写盘或互相覆盖状态。下载子协程 [runOne] 绝不获取此锁,故 [cancelAndJoin]
     * 不会死锁。
     *
     * 构造时直接置为已锁定(`locked = true`),由 [init] 启动恢复协程在 `finally` 中解锁,确保构造后
     * 立刻调用的 [enqueue]/[pause] 严格排在盘上残留恢复之后,不会在多线程调度下抢先落盘再被当成
     * 上次异常中断项误判为 [OfflineStatus.Failed]。
     */
    private val controlMutex = Mutex(locked = true)

    private val nextTicket = java.util.concurrent.atomic.AtomicLong(0)

    /**
     * 待办队列。改用显式 [ArrayDeque] + 唤醒信号 [pendingSignal],使暂停、取消、清空队列能
     * 立刻把未开始的请求摘出队列并清掉去重票据,避免"暂停后马上继续"撞上通道里残留的旧请求。
     */
    private val pendingQueue = ArrayDeque<PendingEntry>()

    private val pendingSignal = Channel<Unit>(Channel.UNLIMITED)

    /**
     * 还没干完的件数。**忙不忙用计数判,不用"消费者协程还活着没有"判** —— 后者在消费者正要
     * 退出、而生产者刚放进一件的那一瞬会读到"还活着",于是新的一件永远没人取。
     */
    private val outstanding = java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * 开工令牌。**在飞的下载条数 = 已发出去的令牌数**,由 [concurrency] 增减(见 init)。
     *
     * 容量取上限而不是当前设置值:通道容量建了就改不了,而设置随时会变大。
     */
    private val permits = Channel<Unit>(MAX_CONCURRENCY)

    /**
     * 正在下的那些,以及各自的协程与解析后的真 cid 键。**为了 [delete]/[pause] 能精准掐掉**
     * —— 不掐的话,删除会把目录删掉,而还在写的那条流立刻把目录重建出来。
     */
    private val running = java.util.concurrent.ConcurrentHashMap<String, RunningEntry>()

    /**
     * 已经排进 [pendingQueue] 或正在下载的键 -> 唯一票据号。**入队去重与无竞态取消/暂停全看它。**
     *
     * 用票据号而不是布尔集合:暂停一条再立刻继续时,新入队拿到新票据号;旧协程在 finally 里按
     * `(key, oldTicket)` 条件移除,绝不会把新票据误删。
     */
    private val activeTickets = java.util.concurrent.ConcurrentHashMap<String, Long>()

    init {
        @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
        scope.launch(start = CoroutineStart.ATOMIC) {
            try {
                // 先扫无主文件再读列表。**顺序不能反** —— 扫的判据正是"列表里认不认得它",
                // 而这一刻还没有任何一条在下,不存在扫到一半正好在写的情形(见 sweepOrphans)。
                store.sweepOrphans()
                val onDisk = store.list()
                val interrupted = onDisk.filter {
                    it.status == OfflineStatus.Running || it.status == OfflineStatus.Queued
                }
                _items.value = onDisk.map { it.recoveredFromInterruption() }
                // 上一次进程没走完就被杀了的那些要落盘改状态,否则下次启动读回来的还是 Running。
                // 已暂停(Paused)的条目保持 Paused,不自动重排。
                _items.value.filter { it.error == OFFLINE_INTERRUPTED }.forEach { store.write(it) }
                // 然后接着下,不等人点(PiliPlus 同样把没下完的读回等待队列)。进程被杀不是用户的
                // 决定,排进去的东西该下完。**只接被打断的,不碰已暂停与真失败的**。
                enqueueInternal(interrupted.map { it.toRequest() })
            } finally {
                controlMutex.unlock()
            }
            backfillLegacyMetadata()
        }

        // 令牌的发放与回收。收令牌会挂起到某条下载结束才拿得到,于是"调小"这件事天然只作用于
        // 下一条,不打断在飞的。
        scope.launch {
            var granted = 0
            concurrency.map { it.coerceIn(1, MAX_CONCURRENCY) }.distinctUntilChanged().collect { target ->
                while (granted < target) {
                    permits.send(Unit)
                    granted++
                }
                while (granted > target) {
                    permits.receive()
                    granted--
                }
            }
        }

        // 消费者常驻,条数按上限起。真正的并发度由令牌卡住,多出来的那几条只是空等。
        repeat(MAX_CONCURRENCY) {
            scope.launch {
                while (true) {
                    val entry = takeNextPending()
                    permits.receive()
                    var runningEntry: RunningEntry? = null
                    try {
                        val started = synchronized(queueLock) {
                            if (activeTickets[entry.key] != entry.ticket) {
                                null
                            } else {
                                val holder = arrayOfNulls<RunningEntry>(1)
                                // **每一条起一个子协程再 join,不直接调 runOne。** LAZY 启动确保
                                // 放进 [running] 之后才开始跑,暂停/删除在任意时点都能命中它。
                                val job = scope.launch(start = CoroutineStart.LAZY) {
                                    runOne(entry.request, entry.ticket) { resolvedKey, resolvedCid ->
                                        holder[0]?.let {
                                            it.resolvedKey = resolvedKey
                                            it.resolvedCid = resolvedCid
                                        }
                                    }
                                }
                                val created = RunningEntry(entry.ticket, entry.key, job)
                                holder[0] = created
                                running[entry.key] = created
                                created
                            }
                        }
                        if (started != null) {
                            runningEntry = started
                            started.job.start()
                            started.job.join()
                        }
                    } finally {
                        synchronized(queueLock) {
                            runningEntry?.let {
                                running.remove(it.requestKey, it)
                                it.resolvedKey?.let { rk -> activeTickets.remove(rk, it.ticket) }
                            }
                            activeTickets.remove(entry.key, entry.ticket)
                        }
                        permits.send(Unit)
                        if (outstanding.decrementAndGet() == 0) onBusyChanged(false)
                    }
                }
            }
        }
    }

    private suspend fun takeNextPending(): PendingEntry {
        while (true) {
            val next = synchronized(queueLock) { pendingQueue.removeFirstOrNull() }
            if (next != null) return next
            pendingSignal.receive()
        }
    }

    /**
     * 加入队列。**已经下完的直接跳过**,不重下 —— 用户在选择面板里勾中一条已缓存的
     * (面板会把它标成已缓存并禁选,但队列内容可能在面板打开期间变过),重下一遍的代价是
     * 几百 MB 和一次白跑的风控额度。
     *
     * 暂停或失败过的那条要能重来,所以只跳过 [OfflineStatus.Completed]。
     */
    fun enqueue(requests: List<OfflineRequest>) {
        if (requests.isEmpty()) return
        scope.launch { controlMutex.withLock { enqueueInternal(requests) } }
    }

    private suspend fun enqueueInternal(requests: List<OfflineRequest>) {
        requests.forEach { request ->
            val existing = _items.value.firstOrNull { it.bvid == request.bvid && it.cid == request.cid }
            if (existing?.status == OfflineStatus.Completed) return@forEach
            val key = offlineId(request.bvid, request.cid)
            // 已经在队列里或正在下的那条不重复排。先占位再落盘,落盘后再入待办队列。
            val ticket = synchronized(queueLock) {
                if (activeTickets.containsKey(key)) return@forEach
                val next = nextTicket.incrementAndGet()
                activeTickets[key] = next
                next
            }
            // 盘上已有这一条(重试、继续、启动时接着下)就在它身上改状态,不重建:重建会把创建时间
            // 换成现在,每次启动自动续传都把这几条挪到列表最前面。
            upsert(
                existing?.copy(
                    status = OfflineStatus.Queued,
                    error = null,
                    speedBytesPerSecond = 0,
                    seasonId = existing.seasonId.takeIf { it != 0L } ?: request.seasonId,
                    seasonTitle = existing.seasonTitle.ifEmpty { request.seasonTitle },
                    seasonMid = existing.seasonMid.takeIf { it != 0L } ?: request.seasonMid,
                ) ?: request.toQueuedItem(),
            )
            val enqueued = synchronized(queueLock) {
                if (activeTickets[key] != ticket) {
                    false
                } else {
                    pendingQueue.addLast(PendingEntry(ticket, key, request))
                    true
                }
            }
            if (enqueued) {
                if (outstanding.getAndIncrement() == 0) onBusyChanged(true)
                pendingSignal.trySend(Unit)
            }
        }
    }

    /**
     * 暂停一条下载。掐掉正在跑的协程但**保留磁盘上已写入的分片文件**,
     * 下次 [resume] 时沿用现有 HTTP Range 续传。
     */
    fun pause(bvid: String, cid: Long) {
        scope.launch { controlMutex.withLock { performPause(bvid, cid) } }
    }

    /** 可等待版本的 [pause],供测试与需要有序衔接的场景使用。 */
    suspend fun pauseAndAwait(bvid: String, cid: Long) {
        scope.launch { controlMutex.withLock { performPause(bvid, cid) } }.join()
    }

    private suspend fun performPause(bvid: String, cid: Long) {
        val targetKey = offlineId(bvid, cid)
        val detached = detachMatching(targetKey)
        detached.jobs.forEach { it.cancelAndJoin() }
        val targets = _items.value.filter {
            it.id in detached.affectedKeys &&
                (it.status == OfflineStatus.Queued || it.status == OfflineStatus.Running)
        }
        targets.forEach { current ->
            upsert(current.copy(status = OfflineStatus.Paused, speedBytesPerSecond = 0, error = null))
        }
    }

    /** 恢复一条已暂停或已失败的下载,回到排队态并重新入队。 */
    fun resume(bvid: String, cid: Long) {
        scope.launch {
            controlMutex.withLock {
                val target = _items.value.firstOrNull { it.bvid == bvid && it.cid == cid } ?: return@withLock
                if (target.status != OfflineStatus.Paused && target.status != OfflineStatus.Failed) return@withLock
                enqueueInternal(listOf(target.toRequest()))
            }
        }
    }

    /** 暂停全部排队中与下载中的条目,保留各自的分片文件。 */
    fun pauseAll() {
        scope.launch { controlMutex.withLock { performPauseAll() } }
    }

    /** 批量暂停指定 id 集合中排队或下载中的条目,在单次 [controlMutex] 持锁内完成。 */
    fun pauseAll(ids: Set<String>) {
        if (ids.isEmpty()) return
        scope.launch { controlMutex.withLock { performPauseIds(ids) } }
    }

    /** 可等待版本的 [pauseAll]。 */
    suspend fun pauseAllAndAwait() {
        scope.launch { controlMutex.withLock { performPauseAll() } }.join()
    }

    /** 可等待版本的按 id 批量暂停。 */
    suspend fun pauseAllAndAwait(ids: Set<String>) {
        if (ids.isEmpty()) return
        scope.launch { controlMutex.withLock { performPauseIds(ids) } }.join()
    }

    private suspend fun performPauseAll() {
        val jobs = detachAll()
        jobs.forEach { it.cancelAndJoin() }
        val activeItems = _items.value.filter {
            it.status == OfflineStatus.Queued || it.status == OfflineStatus.Running
        }
        activeItems.forEach { item ->
            upsert(item.copy(status = OfflineStatus.Paused, speedBytesPerSecond = 0, error = null))
        }
    }

    private suspend fun performPauseIds(ids: Set<String>) {
        val jobs = mutableListOf<Job>()
        val affectedKeys = linkedSetOf<String>()
        ids.forEach { targetKey ->
            val detached = detachMatching(targetKey)
            jobs += detached.jobs
            affectedKeys += detached.affectedKeys
        }
        jobs.forEach { it.cancelAndJoin() }
        val targets = _items.value.filter {
            it.id in affectedKeys &&
                (it.status == OfflineStatus.Queued || it.status == OfflineStatus.Running)
        }
        targets.forEach { current ->
            upsert(current.copy(status = OfflineStatus.Paused, speedBytesPerSecond = 0, error = null))
        }
    }

    /** 恢复全部已暂停的条目。 */
    fun resumeAll() {
        scope.launch {
            controlMutex.withLock {
                val paused = _items.value.filter { it.status == OfflineStatus.Paused }
                if (paused.isNotEmpty()) enqueueInternal(paused.map { it.toRequest() })
            }
        }
    }

    /** 批量恢复指定 id 集合中已暂停或已失败的条目,在单次 [controlMutex] 持锁内重新入队。 */
    fun resumeAll(ids: Set<String>) {
        if (ids.isEmpty()) return
        scope.launch {
            controlMutex.withLock {
                val targets = _items.value.filter {
                    it.id in ids && (it.status == OfflineStatus.Paused || it.status == OfflineStatus.Failed)
                }
                if (targets.isNotEmpty()) enqueueInternal(targets.map { it.toRequest() })
            }
        }
    }

    /** 重试全部已失败的条目。 */
    fun retryAllFailed() {
        scope.launch {
            controlMutex.withLock {
                val failed = _items.value.filter { it.status == OfflineStatus.Failed }
                if (failed.isNotEmpty()) enqueueInternal(failed.map { it.toRequest() })
            }
        }
    }

    /**
     * 清空下载队列:仅取消并删除所有未完成条目([OfflineStatus.Queued]/[OfflineStatus.Running]/
     * [OfflineStatus.Paused]/[OfflineStatus.Failed])及其磁盘临时文件,**绝不触碰已完成条目**。
     */
    fun clearQueue() {
        scope.launch { controlMutex.withLock { performClearQueue() } }
    }

    /** 可等待版本的 [clearQueue],在磁盘文件实际删完后返回。 */
    suspend fun clearQueueAndAwait() {
        scope.launch { controlMutex.withLock { performClearQueue() } }.join()
    }

    private suspend fun performClearQueue() {
        val jobs = detachAll()
        jobs.forEach { it.cancelAndJoin() }
        val incomplete = _items.value.filter { it.status != OfflineStatus.Completed }
        incomplete.forEach { item ->
            if (item.hasIdentity) {
                store.delete(item.bvid, item.cid)
            }
        }
        _items.update { list -> list.filter { it.status == OfflineStatus.Completed } }
    }

    /**
     * 删一条。**正在下的那条要先把它掐掉再删文件。**
     *
     * 顺序反过来就是个必然出错的组合:目录删掉了,而还在写的那条流下一个缓冲区就把它重建
     * 出来 —— 盘上留下几百 MB,列表里却查无此人,只有去文件管理器才看得见。
     *
     * 用 `cancelAndJoin` 而不是 `cancel`:后者只是发个信号就返回,`RandomAccessFile` 那边
     * 可能还在写。等它真的停下来再删。
     */
    fun delete(item: OfflineItem) {
        scope.launch { controlMutex.withLock { performDelete(item) } }
    }

    /**
     * 可等待版本的 [delete]。在应用作用域 [scope] 上执行删除(离开页面不会中断),
     * 并在磁盘文件实际删除完成后返回,供调用方刷新已用空间。
     */
    suspend fun deleteAndAwait(item: OfflineItem) {
        scope.launch { controlMutex.withLock { performDelete(item) } }.join()
    }

    /** 可等待版本的批量删除。全部删完后返回,供调用方一次性刷新已用空间。 */
    suspend fun deleteAllAndAwait(items: List<OfflineItem>) {
        if (items.isEmpty()) return
        scope.launch { controlMutex.withLock { items.forEach { performDelete(it) } } }.join()
    }

    private suspend fun performDelete(item: OfflineItem) {
        val targetKey = offlineId(item.bvid, item.cid)
        val detached = detachMatching(targetKey)
        detached.jobs.forEach { it.cancelAndJoin() }
        if (item.hasIdentity) {
            store.delete(item.bvid, item.cid)
        }
        detached.resolvedCids.forEach { resolvedCid ->
            if (resolvedCid != 0L && resolvedCid != item.cid) {
                store.delete(item.bvid, resolvedCid)
            }
        }
        val keysToRemove = detached.affectedKeys
        _items.update { list -> list.filterNot { it.id in keysToRemove } }
    }

    private fun detachMatching(targetKey: String): DetachedWork {
        var removedPendingCount = 0
        val jobs = mutableListOf<Job>()
        val affectedKeys = linkedSetOf(targetKey)
        val resolvedCids = linkedSetOf<Long>()
        synchronized(queueLock) {
            val iter = pendingQueue.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (entry.key == targetKey) {
                    iter.remove()
                    activeTickets.remove(entry.key, entry.ticket)
                    removedPendingCount++
                }
            }
            activeTickets.remove(targetKey)
            val matchedRunning = running.values.filter {
                it.requestKey == targetKey || it.resolvedKey == targetKey
            }
            for (entry in matchedRunning) {
                running.remove(entry.requestKey, entry)
                activeTickets.remove(entry.requestKey, entry.ticket)
                affectedKeys += entry.requestKey
                entry.resolvedKey?.let { rk ->
                    activeTickets.remove(rk, entry.ticket)
                    affectedKeys += rk
                }
                if (entry.resolvedCid != 0L) resolvedCids += entry.resolvedCid
                jobs += entry.job
            }
        }
        repeat(removedPendingCount) {
            if (outstanding.decrementAndGet() == 0) onBusyChanged(false)
        }
        return DetachedWork(jobs = jobs, affectedKeys = affectedKeys, resolvedCids = resolvedCids)
    }

    private fun detachAll(): List<Job> {
        val removedPendingCount: Int
        val jobs: List<Job>
        synchronized(queueLock) {
            removedPendingCount = pendingQueue.size
            pendingQueue.clear()
            activeTickets.clear()
            jobs = running.values.map { it.job }
            running.clear()
        }
        repeat(removedPendingCount) {
            if (outstanding.decrementAndGet() == 0) onBusyChanged(false)
        }
        return jobs
    }

    /** 失败的那条重来。参数从索引里读回来,不用界面再攒一份。 */
    fun retry(item: OfflineItem) {
        enqueue(listOf(item.toRequest()))
    }

    private fun OfflineItem.toRequest() = OfflineRequest(
        bvid = bvid,
        cid = cid,
        title = title,
        upName = upName,
        coverUrl = coverUrl,
        durationSeconds = durationSeconds,
        qualityId = qualityId,
        seasonId = seasonId,
        seasonTitle = seasonTitle,
        seasonMid = seasonMid,
    )

    private suspend fun runOne(
        request: OfflineRequest,
        ticket: Long,
        onResolvedKey: (resolvedKey: String, resolvedCid: Long) -> Unit,
    ) {
        // 没网就先等网,别让下面每一步各自失败一遍:详情拉不到不算失败,于是断网时排进来的那条
        // 会带着一份残缺的元信息(没有 aid、没有分 P 序号)一路下完。
        if (!hasNetwork()) awaitNetwork()
        // **详情无条件拉一次**,不只在 cid 缺失时拉。队列项只带列表要显示的那几样,而离线播放页
        // 要的是一整份(aid 撑评论区、upMid 撑 UP 那一行、发布时间撑简介那行日期,见 OfflineItem)。
        // 拉不到不算失败:cid 已知时照样能下,只是这一条的元信息停在队列项给的那几样。
        val detail = (videoRepository.getVideoDetail(request.bvid) as? BiliResult.Ok)?.value

        // cid 为 0 的队列项要先补:拿着 0 去 playurl 会被服务端当成无效 cid,表现是这一条
        // 静默失败,而它和"网络不好"在界面上完全一样。
        val cid = request.cid.takeIf { it != 0L } ?: detail?.cid?.takeIf { it != 0L } ?: run {
            // 连是哪一 P 都不知道,这条就没有身份,只能在内存里留个失败态 —— 落盘会变成
            // 一个 `<bvid>_0` 幽灵目录(见 OfflineStore.write)。
            fail(request.toQueuedItem(), "取不到分 P 信息")
            return
        }
        val resolved = request.copy(cid = cid)

        // 真 cid 和入队键不同时,要在真 cid 上再占一次坑。[enqueue] 的去重按入队键比,而 cid=0
        // 与真 cid 是两把不同的键 —— 同一 P 以两种键各排一条时那道闸拦不住,并发度大于 1 的话
        // 两个协程同时写同一个文件,交错出一份两段重叠的坏流。占位格不用管:正主下一次发布时
        // [mergedWith] 会把它撤掉。
        val requestKey = offlineId(request.bvid, request.cid)
        val resolvedKey = offlineId(resolved.bvid, resolved.cid)
        val claimsResolvedKey = resolved.cid != request.cid
        if (claimsResolvedKey) {
            val claimed = synchronized(queueLock) {
                if (activeTickets[requestKey] != ticket || activeTickets.containsKey(resolvedKey)) {
                    false
                } else {
                    activeTickets[resolvedKey] = ticket
                    onResolvedKey(resolvedKey, resolved.cid)
                    true
                }
            }
            if (!claimed) {
                BiliLog.d("缓存去重或已取消:这一 P 已在队列里 $resolvedKey")
                return
            }
        }
        runResolved(resolved, detail)
    }

    private suspend fun runResolved(resolved: OfflineRequest, detail: VideoDetail?) {
        val cid = resolved.cid

        // **补出 cid 之后才谈得上"是不是已经缓存过了"。** [enqueue] 那道去重在 cid 还是 0
        // 时判不了:它比的是 (bvid, cid),而 0 跟任何真 cid 都不相等。漏了这一句的后果是
        // 一条已经下好的视频从空间页再点一次缓存会整个重下一遍。
        val alreadyDone = _items.value.any {
            it.bvid == resolved.bvid && it.cid == cid && it.status == OfflineStatus.Completed
        }
        if (alreadyDone) {
            // 占位格要撤掉,否则列表里留着一条永远 Queued 的空行。
            publish(_items.value.first { it.bvid == resolved.bvid && it.cid == cid })
            return
        }

        // 第一次带着真 cid 发布,[mergedWith] 会顺手把 cid=0 那格占位撤掉。
        // 预期总长从盘上那份带过来:这里的 item 是重建的,而续传("上次没下完,点一下继续"或暂停继续)
        // 恰恰要拿上一次记下的总长去验这次换出来的直链 —— 不带的话最需要校验的那条路上没有校验。
        val prior = store.read(resolved.bvid, cid)
        val videoFile = store.videoFile(resolved.bvid, cid)
        val audioFile = store.audioFile(resolved.bvid, cid)
        val (seededDownloaded, seededTotal) = seedResumedBytes(
            prior = prior,
            existingAudioBytes = if (audioFile.isFile) audioFile.length() else 0L,
            existingVideoBytes = if (videoFile.isFile) videoFile.length() else 0L,
        )
        var item = resolved.toQueuedItem().withMetadataFrom(detail, cid).copy(
            status = OfflineStatus.Running,
            downloadedBytes = seededDownloaded,
            totalBytes = seededTotal,
            expectedVideoBytes = prior?.expectedVideoBytes ?: 0,
            expectedAudioBytes = prior?.expectedAudioBytes ?: 0,
            createdAtMillis = prior?.createdAtMillis?.takeIf { it > 0 } ?: System.currentTimeMillis(),
            seasonId = detail?.seasonId?.takeIf { it != 0L }
                ?: resolved.seasonId.takeIf { it != 0L }
                ?: prior?.seasonId ?: 0L,
            seasonTitle = detail?.seasonTitle?.ifEmpty { null }
                ?: resolved.seasonTitle.ifEmpty { null }
                ?: prior?.seasonTitle.orEmpty(),
            seasonMid = detail?.seasonMid?.takeIf { it != 0L }
                ?: detail?.takeIf { it.seasonId != 0L }?.up?.mid?.takeIf { it != 0L }
                ?: resolved.seasonMid.takeIf { it != 0L }
                ?: prior?.seasonMid ?: 0L,
        )
        upsert(item)

        var playInfo = fetchPlayUrlWhenOnline(resolved) ?: run { fail(item, "取流失败"); return }
        // 本地进度与 base 用这一刻服务端记着的值起头。不起头的话,在线看到一半再缓存的视频第一次
        // 离线打开从 0 播,而 base 是 0、云端不是 0,核对那一步还会弹一条"别处已看到"—— 那个
        // "别处"其实就是本机。取值规则和核对时一样(见 AudioPlaybackService.reconcileCachedProgress):
        // 记录属于别的 P 就当这一 P 没有记录。
        val serverMillis = if (playInfo.lastPlayCid == cid) playInfo.lastPlayTimeMillis else 0L
        item = item.copy(
            qualityId = playInfo.streams.qualityId,
            qualityLabel = playInfo.streams.qualityLabel,
            codec = playInfo.streams.codec,
            watchedPositionMillis = serverMillis,
            serverProgressBaseMillis = serverMillis,
        )
        upsert(item)

        videoFile.parentFile?.mkdirs()

        // 音频先下:音频阶段同样持续上报进度。尚未知视频真实 Content-Length 时,用 DASH 码率与时长
        // 估算视频字节数并入总长(估算不可用时退回音频单流总长),避免音频走完切视频时进度从 100% 回落。
        if (playInfo.streams.audioUrl != null) {
            val audioFailure = downloadWithRefresh(
                request = resolved,
                target = audioFile,
                urlOf = { it.streams.audioUrl },
                initial = playInfo,
                onRefreshed = { playInfo = it },
                expectedBytes = { item.expectedAudioBytes },
                onExpectedBytes = { bytes ->
                    if (bytes != item.expectedAudioBytes) {
                        item = item.copy(expectedAudioBytes = bytes)
                        upsert(item)
                    }
                },
                onProgress = { downloaded, total, speed ->
                    val videoOnDisk = if (videoFile.isFile) videoFile.length() else 0L
                    val durationMillis = playInfo.durationMillis.takeIf { it > 0L } ?: (item.durationSeconds * 1000L)
                    val estimatedVideo = estimateStreamBytes(playInfo.streams.videoBandwidth, durationMillis)
                    val videoTotal = item.expectedVideoBytes.takeIf { it > 0L }
                        ?: maxOf(estimatedVideo, videoOnDisk)
                    val combinedDownloaded = downloaded + videoOnDisk
                    val combinedTotal = if (total > 0L) total + videoTotal else 0L
                    item = item.copy(
                        downloadedBytes = combinedDownloaded,
                        totalBytes = combinedTotal,
                        speedBytesPerSecond = if (speed > 0L) speed else item.speedBytesPerSecond,
                    )
                    // 进度只进内存不落盘,避免高频写盘;恢复时按盘上分片实际长度与 expected*Bytes 重建。
                    publish(item)
                },
            )
            if (audioFailure != null) {
                fail(item, reasonFor(audioFailure, "音频流下载失败"))
                return
            }
        }

        val audioDoneBytes = if (audioFile.isFile) audioFile.length() else 0L
        val videoFailure = downloadWithRefresh(
            request = resolved,
            target = videoFile,
            urlOf = { it.streams.videoUrl },
            initial = playInfo,
            onRefreshed = { playInfo = it },
            expectedBytes = { item.expectedVideoBytes },
            onExpectedBytes = { bytes ->
                if (bytes != item.expectedVideoBytes) {
                    item = item.copy(expectedVideoBytes = bytes)
                    upsert(item)
                }
            },
            onProgress = { downloaded, total, speed ->
                val combinedDownloaded = audioDoneBytes + downloaded
                val combinedTotal = if (total > 0L) audioDoneBytes + total else 0L
                item = item.copy(
                    downloadedBytes = combinedDownloaded,
                    totalBytes = combinedTotal,
                    speedBytesPerSecond = if (speed > 0L) speed else item.speedBytesPerSecond,
                )
                // 进度只进内存不落盘,避免高频写盘;恢复时按盘上分片实际长度与 expected*Bytes 重建。
                publish(item)
            },
        )
        if (videoFailure != null) {
            fail(item, reasonFor(videoFailure, "视频流下载失败"))
            return
        }

        // 弹幕无条件存(owner 定):一条视频的全部弹幕只有几十 KB,相对视频本身可以忽略,而
        // 离线时没有弹幕的 B 站视频是另一个东西。所以它不再是缓存面板上的一个勾。
        val danmakuSaved = saveDanmaku(cid, item.durationSeconds)

        // 进度从盘上重读:下载途中在线看这条视频,心跳会把进度写进同一份 meta.json,拿内存里
        // 起头时那份覆盖回去就把它退回了下载开始那一刻。
        val latest = store.read(resolved.bvid, cid)
        upsert(
            item.copy(
                watchedPositionMillis = latest?.watchedPositionMillis ?: item.watchedPositionMillis,
                serverProgressBaseMillis = latest?.serverProgressBaseMillis ?: item.serverProgressBaseMillis,
                status = OfflineStatus.Completed,
                hasDanmaku = danmakuSaved,
                downloadedBytes = videoFile.length() + audioFile.length(),
                totalBytes = videoFile.length() + audioFile.length(),
                speedBytesPerSecond = 0,
                error = null,
            ),
        )
    }

    /**
     * 把详情里那份完整元信息盖到条目上。**详情为 null 时原样返回** —— 队列项给的标题、封面、
     * UP 名虽然少,但都是对的,拿一份空详情去覆盖只会把它们抹成空白。
     *
     * [OfflineItem.partTitle] 只在多 P 时填:单 P 视频的 `pages[0].title` 常常是 "1" 或者
     * 和标题一字不差,写进去只会让列表每行下面多一句废话。
     */
    private fun OfflineItem.withMetadataFrom(detail: VideoDetail?, cid: Long): OfflineItem =
        applyVideoDetailMetadata(detail, cid)

    /**
     * 取流。**用户选的档在这条视频上不一定存在** —— 批量勾十条时,有的片源最高只有 720,
     * 有的最低就是 1080。就近回退的规则在 [dev.bilby.player.resolveQuality] 里,和播放共用
     * 同一条,这里不做任何特殊处理。
     *
     * 真正下到哪一档以响应为准,写回 [OfflineItem.qualityLabel],列表上如实显示 ——
     * 回退是要让人看得见的,但不值得为它弹一个打断操作的提示。
     */
    private suspend fun fetchPlayUrl(request: OfflineRequest): PlayInfo? =
        when (
            val result = videoRepository.getPlayUrl(
                bvid = request.bvid,
                cid = request.cid,
                preferredQuality = request.qualityId,
                preferredCodecs = preferredCodecs(),
            )
        ) {
            is BiliResult.Ok -> result.value
            is BiliResult.ApiError -> {
                BiliLog.w("缓存取流被拒 bvid=${request.bvid} cid=${request.cid} code=${result.code} ${result.message}")
                null
            }
            is BiliResult.Failure -> {
                BiliLog.w("缓存取流异常 bvid=${request.bvid} cid=${request.cid}", result.cause)
                null
            }
        }

    /**
     * 取流,没网就等网再取。**等网不算失败**:断网时排进来的那几条、下到一半断了网要换地址的
     * 那一条,都该停在原地等,而不是落成一行红字要人回来一条条点重试。有网还取不到才是真失败。
     */
    private suspend fun fetchPlayUrlWhenOnline(request: OfflineRequest): PlayInfo? {
        while (true) {
            fetchPlayUrl(request)?.let { return it }
            if (hasNetwork()) return null
            BiliLog.d("缓存取流时没有网络,等网 bvid=${request.bvid} cid=${request.cid}")
            awaitNetwork()
        }
    }

    /** 失败摆在条目上的那句话。盘满单独一句:它要人去腾空间,和别的失败要做的事不一样。 */
    private fun reasonFor(failure: DownloadFailure, generic: String): String =
        if (failure == DownloadFailure.DiskFull) diskFullReason() else generic

    /**
     * 下一条流,**地址过期就换一个接着下**。成功返回 null,失败返回最后那次失败的类别。
     *
     * 这是整个下载器存在的理由(见类注释第 1 条):签名直链的有效期比一部长视频的下载时间短,
     * 而 `Range` 续传让"换地址"几乎零成本。[urlOf] 从新的 [PlayInfo] 里挑同一条流(视频或
     * 音频)。**新地址通常指向同一份文件,但这是个要验的事实,不是前提** —— 重新解析可能落到
     * 另一次转码上,接着写就是把两份文件粘在一起。校验在 [downloadTo],粘错时走
     * [DownloadFailure.Mismatch] 推倒重来。
     */
    private suspend fun downloadWithRefresh(
        request: OfflineRequest,
        target: File,
        urlOf: (PlayInfo) -> String?,
        initial: PlayInfo,
        onRefreshed: (PlayInfo) -> Unit,
        /** 这条流已经记下的完整长度,0 表示还不知道。每轮现读:上一轮可能刚把它记下来。 */
        expectedBytes: () -> Long,
        /** 总长有了新说法就记下来(落盘)。传 0 表示作废 —— 推倒重来之后由新响应重新申报。 */
        onExpectedBytes: suspend (Long) -> Unit,
        onProgress: ProgressSink = { _, _, _ -> },
    ): DownloadFailure? {
        var info = initial
        var attempt = 0
        var lastFailure = DownloadFailure.Fatal
        while (attempt < MAX_ATTEMPTS) {
            val url = urlOf(info) ?: return DownloadFailure.Fatal
            val lengthBefore = if (target.isFile) target.length() else 0L
            val failure = downloadTo(url, target, expectedBytes(), onExpectedBytes, onProgress) ?: return null
            lastFailure = failure
            when (failure) {
                DownloadFailure.Expired -> {
                    BiliLog.w("缓存直链过期,重取 playurl bvid=${request.bvid} cid=${request.cid}")
                    info = fetchPlayUrlWhenOnline(request) ?: return DownloadFailure.Expired
                    onRefreshed(info)
                }
                DownloadFailure.Transient -> {
                    // 断网造成的失败不计次数:退避几秒网也不会回来,三次一过这条就判死了,而人
                    // 可能只是进了一趟电梯。等网回来接着下,这一轮当没发生过。
                    if (!hasNetwork()) {
                        BiliLog.d("缓存下载断网,等网续传 file=${target.name}")
                        awaitNetwork()
                        continue
                    }
                    delay(RETRY_BASE_DELAY_MILLIS shl attempt)
                }
                DownloadFailure.Mismatch -> {
                    // 细节在 downloadTo 里已经打过日志。已有的字节不可信,清掉;预期总长一并
                    // 作废,下一轮是全新下载,总长由新响应重新申报。
                    withContext(Dispatchers.IO) { RandomAccessFile(target, "rw").use { it.setLength(0) } }
                    onExpectedBytes(0)
                }
                DownloadFailure.Fatal, DownloadFailure.DiskFull -> return failure
            }
            // 有进展就把计数清零(Media3 DownloadManager 的语义):按连续无进展计数,长视频
            // 下几个小时攒够三次瞬时失败并不难,而一条一直在动的下载不该被判死。
            val lengthAfter = if (target.isFile) target.length() else 0L
            attempt = if (lengthAfter > lengthBefore) 0 else attempt + 1
        }
        return lastFailure
    }

    /**
     * 把一条流写到 [target],已经有的字节接着写。成功返回 null,失败返回该怎么理解这次失败。
     *
     * **服务端可能不接受 Range**(回 200 而不是 206),那时必须从头重写,不能追加 —— 追加的
     * 结果是一个前面重复了一段的文件,播放器会在那个接缝上解码失败,而失败点离原因很远。
     *
     * 接受 Range 也不等于接得对。续传的正确性靠三道校验,缺一道都是静默写坏:
     * 206 的起点要正是请求的偏移;总长要和上次记下的一致(换出来的直链才算同一份文件);
     * 读到头之后盘上的长度要正好等于总长(短了是没下完,长了是这份字节不对)。
     */
    private suspend fun downloadTo(
        url: String,
        target: File,
        expectedBytes: Long,
        onExpectedBytes: suspend (Long) -> Unit,
        onProgress: ProgressSink,
    ): DownloadFailure? = runCatching {
        val existing = if (target.isFile) target.length() else 0L
        client.streamGet(url, rangeStart = existing) { response ->
            val contentRange = response.headers[HttpHeaders.ContentRange]
            when {
                // 416 = 要的区间超出文件长度。本地长度恰好等于总长才是"已经下完";超出的话
                // 这份文件不对,当成功放行会把它标成 Completed。
                response.status == HttpStatusCode.RequestedRangeNotSatisfiable ->
                    classifyDownloadedLength(existing, contentRangeTotal(contentRange) ?: expectedBytes)
                !response.status.isSuccess() -> classifyHttpFailure(response.status.value)
                response.status == HttpStatusCode.PartialContent && existing > 0 ->
                    appendFrom(response, target, existing, expectedBytes, onExpectedBytes, onProgress)
                else -> {
                    // 200(或首次下载):从头写,总长以这次响应申报的为准。
                    val total = response.contentLength() ?: 0L
                    if (total > 0) onExpectedBytes(total)
                    if (!hasRoomFor(target, total)) return@streamGet DownloadFailure.DiskFull
                    writeChannel(response.bodyAsChannel(), target, 0L, total, onProgress)
                    classifyDownloadedLength(target.length(), total)
                }
            }
        }
    }.getOrElse { cause ->
        if (cause is CancellationException) throw cause
        if (cause.isDiskFull()) {
            BiliLog.w("缓存写盘时空间不足 file=${target.name}", cause)
            return@getOrElse DownloadFailure.DiskFull
        }
        BiliLog.w("缓存流写盘失败 file=${target.name}", cause)
        DownloadFailure.Transient
    }

    /**
     * 剩下的字节放得下吗。响应头到了、写第一个字节之前问一次:几百 MB 的文件写到一半才撞上
     * ENOSPC,那一半是白下的,而 `usableSpace` 只是一次 statfs。
     *
     * 总长未知([remaining] 不是正数)时放行,真写满了由 [isDiskFull] 接住。
     */
    private fun hasRoomFor(target: File, remaining: Long): Boolean {
        if (remaining <= 0) return true
        val usable = (target.parentFile ?: target).usableSpace
        // usableSpace 在拿不到时回 0,那不是"没有空间",而是"不知道"。
        if (usable <= 0) return true
        if (usable >= remaining) return true
        BiliLog.w("缓存空间不足 需要=$remaining 可用=$usable file=${target.name}")
        return false
    }

    /** 206 的追加路径,三道校验里的前两道在这里。[existing] 是发请求时的本地长度。 */
    private suspend fun appendFrom(
        response: HttpResponse,
        target: File,
        existing: Long,
        expectedBytes: Long,
        onExpectedBytes: suspend (Long) -> Unit,
        onProgress: ProgressSink,
    ): DownloadFailure? {
        val header = response.headers[HttpHeaders.ContentRange]
        val range = parseContentRange(header)
        if (range == null || range.start != existing) {
            BiliLog.w("缓存续传起点不符 想要=$existing 响应=$header file=${target.name}")
            return DownloadFailure.Mismatch
        }
        val total = range.total ?: 0L
        if (expectedBytes > 0 && total > 0 && total != expectedBytes) {
            BiliLog.w("缓存续传总长不符 想要=$expectedBytes 响应=$total file=${target.name}")
            return DownloadFailure.Mismatch
        }
        if (total > 0) onExpectedBytes(total)
        val effectiveTotal = if (total > 0) total else expectedBytes
        if (!hasRoomFor(target, effectiveTotal - existing)) return DownloadFailure.DiskFull
        writeChannel(response.bodyAsChannel(), target, existing, effectiveTotal, onProgress)
        return classifyDownloadedLength(target.length(), effectiveTotal)
    }

    /**
     * 边收边写。用 [RandomAccessFile] 定位到 [startAt] 而不是 `FileOutputStream(append)`:
     * 服务端不接受 Range 时要从 0 覆盖写,两种情形在这里是同一句 `seek`。
     */
    private suspend fun writeChannel(
        channel: ByteReadChannel,
        target: File,
        startAt: Long,
        total: Long,
        onProgress: ProgressSink,
    ) = withContext(Dispatchers.IO) {
        RandomAccessFile(target, "rw").use { file ->
            file.seek(startAt)
            if (startAt == 0L) file.setLength(0)
            // 响应头已拿到总长时先发一次初始进度,避免攒够 1MB 或 1s 前一直显示不定态。
            if (total > 0L) onProgress(startAt, total, 0L)
            val buffer = ByteArray(BUFFER_SIZE)
            var written = startAt
            var lastReported = startAt
            var lastReportedAt = System.currentTimeMillis()
            var speed = 0L
            while (true) {
                val read = channel.readAvailable(buffer, 0, buffer.size)
                if (read <= 0) break
                file.write(buffer, 0, read)
                written += read
                // 每写够一档才上报一次:每个缓冲区都发一次状态会让界面每秒重组几百次,
                // 而进度条上的差别肉眼看不出来。**再加一条按时间的**:网速只有几百 KB/s 时
                // 攒够 1MB 要好几秒,那期间速度那一栏是不动的,看上去像卡住了。
                val now = System.currentTimeMillis()
                if (written - lastReported >= PROGRESS_STEP_BYTES ||
                    now - lastReportedAt >= PROGRESS_STEP_MILLIS
                ) {
                    // **速度按两次上报之间实测**,不用"总字节 / 总耗时":后者在续传时会把
                    // 上次那几百 MB 也算进这一秒里,显示成几十 MB/s。
                    val elapsed = now - lastReportedAt
                    if (elapsed > 0) speed = (written - lastReported) * 1000 / elapsed
                    lastReported = written
                    lastReportedAt = now
                    onProgress(written, total, speed)
                }
            }
            if (written > lastReported) {
                val elapsed = System.currentTimeMillis() - lastReportedAt
                if (elapsed > 0L) speed = (written - lastReported) * 1000 / elapsed
            }
            onProgress(written, total, speed)
        }
    }

    /**
     * 把整条视频的弹幕逐段存盘。**失败不算整条缓存失败** —— 视频已经在盘上了,因为弹幕没拉到
     * 就把它判成失败,用户只会看到一条明明能播的视频被标成红字。拉到几段算几段,
     * [OfflineItem.hasDanmaku] 如实反映有没有拿到东西。
     */
    private suspend fun saveDanmaku(cid: Long, durationSeconds: Long): Boolean {
        var saved = 0
        repeat(danmakuSegmentCount(durationSeconds)) { index ->
            val segment = index + 1
            when (val result = danmakuRepository.getSegmentBytes(cid, segment)) {
                is BiliResult.Ok -> {
                    store.writeDanmaku(cid, segment, result.value)
                    saved++
                }
                // 仓库那侧已经按 path/code/message 记过一行,这里不重复打。
                else -> Unit
            }
        }
        return saved > 0
    }

    private suspend fun fail(item: OfflineItem, reason: String) {
        BiliLog.w("缓存失败 bvid=${item.bvid} cid=${item.cid}: $reason")
        upsert(item.copy(status = OfflineStatus.Failed, speedBytesPerSecond = 0, error = reason))
    }

    /**
     * 给加这套元信息之前存下来的条目补课。
     *
     * 判据是 `aid == 0`:那是"这条索引是旧的"唯一可靠的信号(见 [OfflineItem.aid]),而旧索引
     * 的后果不是显示得少一点,是**显示错的东西** —— 评论区拿 `aid = 0` 去打接口,简介那行日期
     * 是 1970-01-01。按 bvid 重新拉一次详情就能全补上(owner 定的做法)。
     *
     * 顺手把弹幕也补了:补课的条目多半是"默认缓存弹幕"之前存的,离线打开时一条弹幕都没有。
     *
     * 一条一条来,不并发:这是启动时的后台活儿,没人在等它,而它打的是同一个详情接口 ——
     * 开机就并发轰十几次正是风控最容易注意到的形状。
     */
    private suspend fun backfillLegacyMetadata() {
        val legacy = _items.value.filter { it.status == OfflineStatus.Completed && it.aid == 0L && it.hasIdentity }
        if (legacy.isEmpty()) return
        BiliLog.d("缓存索引补课 ${legacy.size} 条")
        legacy.forEach { item ->
            val detail = (videoRepository.getVideoDetail(item.bvid) as? BiliResult.Ok)?.value ?: return@forEach
            val hasDanmaku = item.hasDanmaku || saveDanmaku(item.cid, item.durationSeconds)
            upsert(item.withMetadataFrom(detail, item.cid).copy(hasDanmaku = hasDanmaku))
            delay(BACKFILL_INTERVAL_MILLIS)
        }
    }

    /** 落盘 + 发布。没有 cid 的那份 [OfflineStore.write] 自己会拒,这里不重复判。 */
    private suspend fun upsert(item: OfflineItem) {
        store.write(item)
        publish(item)
    }

    /** 合并规则(含"真 cid 到手就撤掉占位格")在 [mergedWith] 里,那条不变式值得单独测。 */
    private fun publish(item: OfflineItem) {
        _items.update { it.mergedWith(item) }
    }

    private fun OfflineRequest.toQueuedItem() = OfflineItem(
        bvid = bvid,
        cid = cid,
        title = title,
        upName = upName,
        coverUrl = coverUrl,
        durationSeconds = durationSeconds,
        qualityId = qualityId,
        status = OfflineStatus.Queued,
        createdAtMillis = System.currentTimeMillis(),
        seasonId = seasonId,
        seasonTitle = seasonTitle,
        seasonMid = seasonMid,
    )

    private companion object {
        /** 同一条流最多试几次(含换地址那次)。和播放重试同一个数,理由也一样。 */
        const val MAX_ATTEMPTS = 3
        const val RETRY_BASE_DELAY_MILLIS = 1_000L
        const val BUFFER_SIZE = 64 * 1024

        /** 进度上报的粒度。1MB 在几百 MB 的视频上是几百次更新,足够顺滑又不会刷爆重组。 */
        const val PROGRESS_STEP_BYTES = 1024L * 1024

        /** 慢速时按这个间隔兜底上报,不然速度那一栏几秒才动一次。 */
        const val PROGRESS_STEP_MILLIS = 1_000L

        /** 并发度上限,和 [dev.bilby.data.SettingsStore.MAX_OFFLINE_CONCURRENCY] 同值。 */
        const val MAX_CONCURRENCY = 3

        /** 补课两条之间歇一下,别在开机那几秒里连着打同一个接口。 */
        const val BACKFILL_INTERVAL_MILLIS = 500L
    }
}

/** 下载进度上报:已下字节、总字节(未知为 0)、当前速度(字节/秒)。 */
private typealias ProgressSink = (downloaded: Long, total: Long, speedBytesPerSecond: Long) -> Unit

/**
 * 这次写盘失败是不是因为盘满了。
 *
 * 平台的写调用把 ENOSPC 包成 `IOException`,原始错误挂在 cause 上;中间隔着几层包装不一定,
 * 所以顺着 cause 链找。只认消息里的 "ENOSPC":Android 的 `ErrnoException` 消息形如
 * `write failed: ENOSPC (No space left on device)`,按文字判断与按 errno 判断等价,而这份代码
 * 两个平台共用,引用不到 Android 的 errno 常量。
 */
private fun Throwable.isDiskFull(): Boolean = generateSequence(this) { it.cause }.any { cause ->
    cause.message?.contains("ENOSPC") == true
}

private fun VideoStat.toOfflineStat() = OfflineStat(
    view = view,
    danmaku = danmaku,
    reply = reply,
    favorite = favorite,
    coin = coin,
    share = share,
    like = like,
)

/**
 * 把视频详情里完整的元信息(含合集归属)写入条目。
 *
 * 提取为 internal 顶层函数便于单元测试直接覆盖合集字段回填。
 */
internal fun OfflineItem.applyVideoDetailMetadata(detail: VideoDetail?, cid: Long): OfflineItem {
    if (detail == null) return this
    val part = detail.pages.firstOrNull { it.cid == cid }
    return copy(
        title = detail.title.ifEmpty { title },
        partTitle = if (detail.pages.size > 1) part?.title.orEmpty() else "",
        partIndex = part?.index ?: partIndex,
        upName = detail.up.name.ifEmpty { upName },
        coverUrl = detail.coverUrl.ifEmpty { coverUrl },
        durationSeconds = part?.durationSeconds?.takeIf { it > 0 }
            ?: detail.durationSeconds.takeIf { it > 0 }
            ?: durationSeconds,
        aid = detail.aid,
        upMid = detail.up.mid,
        upFaceUrl = detail.up.faceUrl,
        description = detail.description,
        publishedAtEpochSeconds = detail.publishedAtEpochSeconds,
        copyright = detail.copyright,
        noReprint = detail.noReprint,
        chargingOnly = detail.chargingOnly,
        stat = detail.stat.toOfflineStat(),
        seasonId = detail.seasonId.takeIf { it != 0L } ?: seasonId,
        seasonTitle = detail.seasonTitle.ifEmpty { seasonTitle },
        seasonMid = detail.seasonMid.takeIf { it != 0L }
            ?: detail.takeIf { it.seasonId != 0L }?.up?.mid?.takeIf { it != 0L }
            ?: seasonMid,
    )
}

/** 按 DASH 标称码率(bps)与时长(ms)估算单流字节数;任一参数未知时返回 0。 */
internal fun estimateStreamBytes(bandwidthBitsPerSecond: Long, durationMillis: Long): Long {
    if (bandwidthBitsPerSecond <= 0L || durationMillis <= 0L) return 0L
    return (bandwidthBitsPerSecond.toDouble() * durationMillis / 8000.0).toLong().coerceAtLeast(0L)
}

/**
 * 续传或进程被杀重启恢复时,结合盘上实际分片长度与持久化的预期总长兜底算出初始 `(downloadedBytes, totalBytes)`。
 * 进度写入仅进内存,进程异常退出后 meta.json 中 `downloadedBytes/totalBytes` 可能仍为 0,而分片与 `expected*Bytes` 已落盘。
 */
internal fun seedResumedBytes(
    prior: OfflineItem?,
    existingAudioBytes: Long,
    existingVideoBytes: Long,
): Pair<Long, Long> {
    val audioOnDisk = existingAudioBytes.coerceAtLeast(0L)
    val videoOnDisk = existingVideoBytes.coerceAtLeast(0L)
    val downloaded = audioOnDisk + videoOnDisk
    val expectedAudio = prior?.expectedAudioBytes?.coerceAtLeast(0L) ?: 0L
    val expectedVideo = prior?.expectedVideoBytes?.coerceAtLeast(0L) ?: 0L
    val total = when {
        expectedAudio > 0L && expectedVideo > 0L -> expectedAudio + expectedVideo
        expectedVideo > 0L -> audioOnDisk + expectedVideo
        (prior?.totalBytes ?: 0L) > 0L -> prior!!.totalBytes
        expectedAudio > 0L -> expectedAudio
        else -> 0L
    }
    return downloaded to total
}
