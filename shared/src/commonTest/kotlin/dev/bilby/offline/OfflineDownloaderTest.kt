package dev.bilby.offline

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import dev.bilby.api.BiliClient
import dev.bilby.api.DeviceFingerprint
import dev.bilby.api.WbiKeys
import dev.bilby.api.WbiSigner
import dev.bilby.danmaku.DanmakuRepository
import dev.bilby.data.FingerprintStore
import dev.bilby.data.SettingsStore
import dev.bilby.data.VideoRepository
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 离线下载器队列控制测试:覆盖启动不自动续下 Paused、pause 保留分片、resume/pauseAll/resumeAll/
 * retryAllFailed、clearQueue 仅清未完成条目、以及 deleteAndAwait 落盘后再算空间。
 */
class OfflineDownloaderTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    private class FakePreferencesDataStore : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            val next = transform(state.value)
            state.value = next
            return next
        }
    }

    private fun newStore(): OfflineStore = OfflineStore(temp.newFolder("offline"), json)

    private fun newDownloader(
        scope: CoroutineScope,
        store: OfflineStore,
        hasNetwork: () -> Boolean = { false },
        awaitNetwork: suspend () -> Unit = { CompletableDeferred<Unit>().await() },
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = {
            respond(
                content = """{"code":-404,"message":"mock"}""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            )
        },
    ): OfflineDownloader {
        val prefs = FakePreferencesDataStore()
        val http = HttpClient(MockEngine(handler)) {
            expectSuccess = false
            install(ContentNegotiation) {
                json(json)
            }
        }
        val client = BiliClient(
            http = http,
            settings = SettingsStore(prefs),
            wbiSigner = WbiSigner { WbiKeys("0".repeat(32), "1".repeat(32)) },
            fingerprint = DeviceFingerprint(FingerprintStore(prefs), http, json),
        )
        return OfflineDownloader(
            scope = scope,
            store = store,
            client = client,
            videoRepository = VideoRepository(client),
            danmakuRepository = DanmakuRepository(client),
            concurrency = flowOf(1),
            preferredCodecs = { emptyList() },
            hasNetwork = hasNetwork,
            awaitNetwork = awaitNetwork,
            diskFullReason = { "存储空间不足" },
        )
    }

    private fun playUrlJson(
        videoBandwidth: Long,
        durationSeconds: Int = 10,
        audioUrl: String = "https://cdn.bilivideo.com/audio.m4s",
        videoUrl: String = "https://cdn.bilivideo.com/video.m4s",
    ): String = """
        {
          "code": 0,
          "message": "0",
          "data": {
            "quality": 80,
            "timelength": ${durationSeconds * 1000L},
            "accept_quality": [80],
            "dash": {
              "duration": $durationSeconds,
              "video": [
                {
                  "id": 80,
                  "baseUrl": "$videoUrl",
                  "bandwidth": $videoBandwidth,
                  "codecid": 7,
                  "codecs": "avc1.640032"
                }
              ],
              "audio": [
                {
                  "id": 30280,
                  "baseUrl": "$audioUrl",
                  "bandwidth": 192000,
                  "codecs": "mp4a.40.2"
                }
              ]
            }
          }
        }
    """.trimIndent()

    private fun request(bvid: String, cid: Long) = OfflineRequest(
        bvid = bvid,
        cid = cid,
        title = "视频 $bvid",
        upName = "作者",
        coverUrl = "",
        durationSeconds = 60,
        qualityId = 80,
        seasonId = 900L,
        seasonTitle = "合集甲",
        seasonMid = 77L,
    )

    @Test
    fun `启动时 Paused 条目不被自动重新排队且保留分片文件`() = runBlocking {
        val store = newStore()
        val paused = OfflineItem(
            bvid = "BV1paused",
            cid = 101L,
            title = "已暂停",
            status = OfflineStatus.Paused,
            downloadedBytes = 512L,
            totalBytes = 2048L,
            createdAtMillis = 100L,
        )
        store.write(paused)
        store.videoFile("BV1paused", 101L).writeBytes(ByteArray(512))

        val networkWaits = AtomicInteger(0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val downloader = newDownloader(
                scope = scope,
                store = store,
                hasNetwork = { false },
                awaitNetwork = {
                    networkWaits.incrementAndGet()
                    CompletableDeferred<Unit>().await()
                },
            )
            withTimeout(5_000) {
                downloader.items.first { list -> list.any { it.bvid == "BV1paused" } }
            }
            val loaded = downloader.items.value.single { it.bvid == "BV1paused" }
            assertEquals(OfflineStatus.Paused, loaded.status)
            assertEquals(0, networkWaits.get())
            assertEquals(512L, store.videoFile("BV1paused", 101L).length())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `pause 取消运行中任务但保留部分分片文件,resume 重新入队`() = runBlocking {
        val store = newStore()
        val enteredRunOne = CompletableDeferred<Unit>()
        val resumedRunOne = CompletableDeferred<Unit>()
        val attempts = AtomicInteger(0)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val downloader = newDownloader(
                scope = scope,
                store = store,
                hasNetwork = { false },
                awaitNetwork = {
                    if (attempts.incrementAndGet() == 1) {
                        enteredRunOne.complete(Unit)
                    } else {
                        resumedRunOne.complete(Unit)
                    }
                    CompletableDeferred<Unit>().await()
                },
            )
            downloader.enqueue(listOf(request("BV1a", 10L)))
            withTimeout(5_000) { enteredRunOne.await() }

            // 模拟已落盘的部分 .m4s 分片
            val partial = store.videoFile("BV1a", 10L)
            partial.parentFile?.mkdirs()
            partial.writeBytes(ByteArray(4096))

            downloader.pauseAndAwait("BV1a", 10L)

            val afterPause = downloader.items.value.single { it.bvid == "BV1a" }
            assertEquals(OfflineStatus.Paused, afterPause.status)
            assertEquals(900L, afterPause.seasonId)
            assertEquals("合集甲", afterPause.seasonTitle)
            assertTrue("暂停不得删除已下载的分片文件", partial.isFile)
            assertEquals(4096L, partial.length())
            assertEquals(OfflineStatus.Paused, store.read("BV1a", 10L)?.status)

            // 恢复后重新进入排队并再次被消费者拉起
            downloader.resume("BV1a", 10L)
            withTimeout(5_000) { resumedRunOne.await() }
            assertEquals(OfflineStatus.Queued, downloader.items.value.single { it.bvid == "BV1a" }.status)
            assertEquals(4096L, partial.length())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `pauseAll 与 resumeAll 及 retryAllFailed 按状态精准筛选`() = runBlocking {
        val store = newStore()
        val completed = OfflineItem(
            bvid = "BV1done", cid = 1L, title = "已完成", status = OfflineStatus.Completed, createdAtMillis = 1L,
        )
        val failed = OfflineItem(
            bvid = "BV1fail", cid = 2L, title = "失败", status = OfflineStatus.Failed, error = "取流失败", createdAtMillis = 2L,
        )
        store.write(completed)
        store.write(failed)

        val activeStarted = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val downloader = newDownloader(
                scope = scope,
                store = store,
                hasNetwork = { false },
                awaitNetwork = {
                    activeStarted.complete(Unit)
                    CompletableDeferred<Unit>().await()
                },
            )
            withTimeout(5_000) {
                downloader.items.first { list -> list.size == 2 }
            }
            downloader.enqueue(listOf(request("BV1q1", 11L), request("BV1q2", 12L)))
            withTimeout(5_000) { activeStarted.await() }
            withTimeout(5_000) {
                downloader.items.first { list -> list.count { it.status == OfflineStatus.Queued } == 2 }
            }

            // pauseAll 只暂停排队/下载中的两条,不动已完成与已失败
            downloader.pauseAllAndAwait()
            val afterPauseAll = downloader.items.value.associateBy { it.bvid }
            assertEquals(OfflineStatus.Paused, afterPauseAll["BV1q1"]?.status)
            assertEquals(OfflineStatus.Paused, afterPauseAll["BV1q2"]?.status)
            assertEquals(OfflineStatus.Completed, afterPauseAll["BV1done"]?.status)
            assertEquals(OfflineStatus.Failed, afterPauseAll["BV1fail"]?.status)

            // retryAllFailed 只重试失败条目,不动已暂停条目
            downloader.retryAllFailed()
            withTimeout(5_000) {
                downloader.items.first { list ->
                    list.firstOrNull { it.bvid == "BV1fail" }?.status == OfflineStatus.Queued
                }
            }
            val afterRetry = downloader.items.value.associateBy { it.bvid }
            assertEquals(OfflineStatus.Paused, afterRetry["BV1q1"]?.status)
            assertEquals(OfflineStatus.Paused, afterRetry["BV1q2"]?.status)

            // resumeAll 恢复全部已暂停条目
            downloader.resumeAll()
            withTimeout(5_000) {
                downloader.items.first { list ->
                    list.none { it.status == OfflineStatus.Paused }
                }
            }
            val afterResumeAll = downloader.items.value.associateBy { it.bvid }
            assertEquals(OfflineStatus.Queued, afterResumeAll["BV1q1"]?.status)
            assertEquals(OfflineStatus.Queued, afterResumeAll["BV1q2"]?.status)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `clearQueue 仅清除未完成条目与分片,绝不触碰已完成视频`() = runBlocking {
        val store = newStore()
        val done = OfflineItem(
            bvid = "BV1done", cid = 1L, title = "已完成", status = OfflineStatus.Completed, createdAtMillis = 1L,
        )
        val paused = OfflineItem(
            bvid = "BV1paused", cid = 2L, title = "暂停", status = OfflineStatus.Paused, createdAtMillis = 2L,
        )
        val failed = OfflineItem(
            bvid = "BV1fail", cid = 3L, title = "失败", status = OfflineStatus.Failed, error = "err", createdAtMillis = 3L,
        )
        store.write(done)
        store.videoFile("BV1done", 1L).writeBytes(ByteArray(2048))
        store.write(paused)
        store.videoFile("BV1paused", 2L).writeBytes(ByteArray(1024))
        store.write(failed)
        store.videoFile("BV1fail", 3L).writeBytes(ByteArray(512))

        val queuedEntered = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val downloader = newDownloader(
                scope = scope,
                store = store,
                hasNetwork = { false },
                awaitNetwork = {
                    queuedEntered.complete(Unit)
                    CompletableDeferred<Unit>().await()
                },
            )
            withTimeout(5_000) { downloader.items.first { it.size == 3 } }
            downloader.enqueue(listOf(request("BV1queued", 4L)))
            withTimeout(5_000) { queuedEntered.await() }
            store.videoFile("BV1queued", 4L).apply { parentFile?.mkdirs(); writeBytes(ByteArray(256)) }

            downloader.clearQueueAndAwait()

            assertEquals(listOf("BV1done"), downloader.items.value.map { it.bvid })
            assertTrue("已完成视频文件必须保留", store.videoFile("BV1done", 1L).isFile)
            assertFalse("已暂停分片应被清掉", store.videoFile("BV1paused", 2L).exists())
            assertFalse("已失败分片应被清掉", store.videoFile("BV1fail", 3L).exists())
            assertFalse("排队中分片应被清掉", store.videoFile("BV1queued", 4L).exists())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `deleteAndAwait 返回后磁盘文件已清除,usedBytes 统计无竞态`() = runBlocking {
        val store = newStore()
        val done = OfflineItem(
            bvid = "BV1del", cid = 5L, title = "待删", status = OfflineStatus.Completed, createdAtMillis = 1L,
        )
        store.write(done)
        store.videoFile("BV1del", 5L).writeBytes(ByteArray(8192))

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val downloader = newDownloader(scope = scope, store = store)
            withTimeout(5_000) { downloader.items.first { it.size == 1 } }
            assertTrue(store.usedBytes() >= 8192L)

            downloader.deleteAndAwait(done)

            assertEquals(0L, store.usedBytes())
            assertTrue(downloader.items.value.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `pauseAll(ids) 与 resumeAll(ids) 仅操作选中条目且在单次持锁内批量完成`() = runBlocking {
        val store = newStore()
        val done = OfflineItem(
            bvid = "BV1done", cid = 1L, title = "已完成", status = OfflineStatus.Completed, createdAtMillis = 1L,
        )
        val fail1 = OfflineItem(
            bvid = "BV1f1", cid = 2L, title = "失败1", status = OfflineStatus.Failed, error = "err", createdAtMillis = 2L,
        )
        val fail2 = OfflineItem(
            bvid = "BV1f2", cid = 3L, title = "失败2", status = OfflineStatus.Failed, error = "err", createdAtMillis = 3L,
        )
        store.write(done)
        store.write(fail1)
        store.write(fail2)

        val started = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val downloader = newDownloader(
                scope = scope,
                store = store,
                hasNetwork = { false },
                awaitNetwork = {
                    started.complete(Unit)
                    CompletableDeferred<Unit>().await()
                },
            )
            withTimeout(5_000) { downloader.items.first { it.size == 3 } }
            downloader.enqueue(listOf(request("BV1q1", 11L), request("BV1q2", 12L), request("BV1q3", 13L)))
            withTimeout(5_000) { started.await() }
            withTimeout(5_000) {
                downloader.items.first { list -> list.count { it.status == OfflineStatus.Queued } == 3 }
            }

            // 仅暂停 q1 与 q2，q3 应保持 Queued，已完成与失败条目不变
            val selectedPauseIds = setOf(offlineId("BV1q1", 11L), offlineId("BV1q2", 12L))
            downloader.pauseAllAndAwait(selectedPauseIds)
            val afterPause = downloader.items.value.associateBy { it.bvid }
            assertEquals(OfflineStatus.Paused, afterPause["BV1q1"]?.status)
            assertEquals(OfflineStatus.Paused, afterPause["BV1q2"]?.status)
            assertEquals(OfflineStatus.Queued, afterPause["BV1q3"]?.status)
            assertEquals(OfflineStatus.Completed, afterPause["BV1done"]?.status)
            assertEquals(OfflineStatus.Failed, afterPause["BV1f1"]?.status)

            // 仅恢复 q1 与 fail1，q2 与 fail2 应保持原状态
            val selectedResumeIds = setOf(offlineId("BV1q1", 11L), offlineId("BV1f1", 2L))
            downloader.resumeAll(selectedResumeIds)
            withTimeout(5_000) {
                downloader.items.first { list ->
                    val map = list.associateBy { it.bvid }
                    map["BV1q1"]?.status == OfflineStatus.Queued && map["BV1f1"]?.status == OfflineStatus.Queued
                }
            }
            val afterResume = downloader.items.value.associateBy { it.bvid }
            assertEquals(OfflineStatus.Paused, afterResume["BV1q2"]?.status)
            assertEquals(OfflineStatus.Failed, afterResume["BV1f2"]?.status)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `音频下载阶段实时上报进度并结合码率估算,切视频后平滑累加已落盘音频字节`() = runBlocking {
        val store = newStore()
        val audioTotal = 10_000L
        val videoTotal = 30_000L
        // 32_000 bps * 10s / 8 = 40_000 bytes (故意与真实视频 30_000 区分,验证视频响应头到达后切换为精确总长)
        val estimatedVideoBytes = 40_000L

        val audioChannel = ByteChannel(autoFlush = true)
        val videoChannel = ByteChannel(autoFlush = true)
        val releaseVideoResponse = CompletableDeferred<Unit>()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val downloader = newDownloader(
                scope = scope,
                store = store,
                hasNetwork = { true },
                handler = { req ->
                    val url = req.url.toString()
                    when {
                        "/x/player/wbi/playurl" in url -> respond(
                            content = playUrlJson(videoBandwidth = 32_000L, durationSeconds = 10),
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                        )
                        "audio.m4s" in url -> respond(
                            content = audioChannel,
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentLength, audioTotal.toString()),
                        )
                        "video.m4s" in url -> {
                            releaseVideoResponse.await()
                            respond(
                                content = videoChannel,
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentLength, videoTotal.toString()),
                            )
                        }
                        else -> respond(
                            content = """{"code":-404,"message":"skip"}""",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                        )
                    }
                },
            )

            downloader.enqueue(listOf(request("BV1prog", 201L)))

            // 1. 音频响应头一到达(尚未写入任何字节),writeChannel 即触发初始进度,totalBytes 含视频估算
            val audioInitial = withTimeout(5_000) {
                downloader.items.first { list ->
                    val it = list.firstOrNull { it.bvid == "BV1prog" }
                    it != null && it.status == OfflineStatus.Running && it.totalBytes == audioTotal + estimatedVideoBytes
                }.single { it.bvid == "BV1prog" }
            }
            assertEquals(0L, audioInitial.downloadedBytes)
            assertEquals(audioTotal + estimatedVideoBytes, audioInitial.totalBytes)
            assertNotNull(audioInitial.progress)
            assertEquals(0f, audioInitial.progress!!, 0.0001f)

            // 2. 音频流写完且视频流被门控:进度停在 10_000 / 50_000 = 20%,不会虚高到 100%
            audioChannel.writeFully(ByteArray(audioTotal.toInt()) { 1 })
            audioChannel.close()
            val afterAudio = withTimeout(5_000) {
                downloader.items.first { list ->
                    val it = list.firstOrNull { it.bvid == "BV1prog" }
                    it != null && it.downloadedBytes == audioTotal
                }.single { it.bvid == "BV1prog" }
            }
            assertEquals(audioTotal, afterAudio.downloadedBytes)
            assertEquals(audioTotal + estimatedVideoBytes, afterAudio.totalBytes)
            assertEquals(0.2f, afterAudio.progress!!, 0.0001f)

            // 3. 放行视频流响应头(尚未写视频字节):总长切换为精确的 audio + video = 40_000,已下保持累加 10_000
            releaseVideoResponse.complete(Unit)
            val videoInitial = withTimeout(5_000) {
                downloader.items.first { list ->
                    val it = list.firstOrNull { it.bvid == "BV1prog" }
                    it != null && it.totalBytes == audioTotal + videoTotal
                }.single { it.bvid == "BV1prog" }
            }
            assertEquals(audioTotal, videoInitial.downloadedBytes)
            assertEquals(audioTotal + videoTotal, videoInitial.totalBytes)
            assertEquals(0.25f, videoInitial.progress!!, 0.0001f)

            // 4. 视频流写完进入 Completed:总字节与已完成字节保持 40_000 不跳变
            videoChannel.writeFully(ByteArray(videoTotal.toInt()) { 2 })
            videoChannel.close()
            val completed = withTimeout(5_000) {
                downloader.items.first { list ->
                    list.firstOrNull { it.bvid == "BV1prog" }?.status == OfflineStatus.Completed
                }.single { it.bvid == "BV1prog" }
            }
            assertEquals(audioTotal + videoTotal, completed.downloadedBytes)
            assertEquals(audioTotal + videoTotal, completed.totalBytes)
            assertEquals(1f, completed.progress!!, 0.0001f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `无视频码率估算时音频阶段仍上报确定态进度`() = runBlocking {
        val store = newStore()
        val audioTotal = 8_000L
        val videoTotal = 24_000L
        val audioChannel = ByteChannel(autoFlush = true)
        val releaseVideoResponse = CompletableDeferred<Unit>()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val downloader = newDownloader(
                scope = scope,
                store = store,
                hasNetwork = { true },
                handler = { req ->
                    val url = req.url.toString()
                    when {
                        "/x/player/wbi/playurl" in url -> respond(
                            content = playUrlJson(videoBandwidth = 0L, durationSeconds = 10),
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                        )
                        "audio.m4s" in url -> respond(
                            content = audioChannel,
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentLength, audioTotal.toString()),
                        )
                        "video.m4s" in url -> {
                            releaseVideoResponse.await()
                            respond(
                                content = ByteArray(videoTotal.toInt()) { 3 },
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentLength, videoTotal.toString()),
                            )
                        }
                        else -> respond(
                            content = """{"code":-404,"message":"skip"}""",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                        )
                    }
                },
            )

            downloader.enqueue(listOf(request("BV1nobw", 202L)))

            val audioStarted = withTimeout(5_000) {
                downloader.items.first { list ->
                    val it = list.firstOrNull { it.bvid == "BV1nobw" }
                    it != null && it.status == OfflineStatus.Running && it.totalBytes == audioTotal
                }.single { it.bvid == "BV1nobw" }
            }
            assertEquals(0L, audioStarted.downloadedBytes)
            assertNotNull(audioStarted.progress)

            audioChannel.writeFully(ByteArray(audioTotal.toInt()) { 1 })
            audioChannel.close()
            val audioFinished = withTimeout(5_000) {
                downloader.items.first { list ->
                    val it = list.firstOrNull { it.bvid == "BV1nobw" }
                    it != null && it.downloadedBytes == audioTotal && it.totalBytes == audioTotal
                }.single { it.bvid == "BV1nobw" }
            }
            assertEquals(1f, audioFinished.progress!!, 0.0001f)

            releaseVideoResponse.complete(Unit)
            val done = withTimeout(5_000) {
                downloader.items.first { list ->
                    list.firstOrNull { it.bvid == "BV1nobw" }?.status == OfflineStatus.Completed
                }.single { it.bvid == "BV1nobw" }
            }
            assertEquals(audioTotal + videoTotal, done.downloadedBytes)
            assertEquals(audioTotal + videoTotal, done.totalBytes)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `断点恢复时按盘上分片与预期总长兜底进度并继续 206 续传`() = runBlocking {
        val store = newStore()
        val audioTotal = 10_000L
        val videoTotal = 30_000L
        val partialVideo = 12_000L

        // 模拟进程被杀前只落盘了 expected*Bytes,meta.json 的 downloadedBytes/totalBytes 仍为 0
        val interrupted = OfflineItem(
            bvid = "BV1resume",
            cid = 203L,
            title = "续传测试",
            status = OfflineStatus.Paused,
            downloadedBytes = 0L,
            totalBytes = 0L,
            expectedAudioBytes = audioTotal,
            expectedVideoBytes = videoTotal,
            createdAtMillis = 100L,
        )
        store.write(interrupted)
        store.audioFile("BV1resume", 203L).writeBytes(ByteArray(audioTotal.toInt()) { 1 })
        store.videoFile("BV1resume", 203L).writeBytes(ByteArray(partialVideo.toInt()) { 2 })

        val releasePlayUrl = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val downloader = newDownloader(
                scope = scope,
                store = store,
                hasNetwork = { true },
                handler = { req ->
                    val url = req.url.toString()
                    when {
                        "/x/player/wbi/playurl" in url -> {
                            releasePlayUrl.await()
                            respond(
                                content = playUrlJson(videoBandwidth = 32_000L, durationSeconds = 10),
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        }
                        "audio.m4s" in url -> respond(
                            content = "",
                            status = HttpStatusCode.RequestedRangeNotSatisfiable,
                            headers = headersOf(HttpHeaders.ContentRange, "bytes */$audioTotal"),
                        )
                        "video.m4s" in url -> {
                            assertEquals("bytes=$partialVideo-", req.headers[HttpHeaders.Range])
                            val remaining = (videoTotal - partialVideo).toInt()
                            respond(
                                content = ByteArray(remaining) { 3 },
                                status = HttpStatusCode.PartialContent,
                                headers = headersOf(
                                    HttpHeaders.ContentRange to listOf("bytes $partialVideo-${videoTotal - 1}/$videoTotal"),
                                    HttpHeaders.ContentLength to listOf(remaining.toString()),
                                ),
                            )
                        }
                        else -> respond(
                            content = """{"code":-404,"message":"skip"}""",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                        )
                    }
                },
            )

            withTimeout(5_000) { downloader.items.first { it.any { item -> item.bvid == "BV1resume" } } }
            downloader.resume("BV1resume", 203L)

            // 1. 刚进入 Running(连 playurl 还未返回)就应由盘上分片与 expected*Bytes 恢复出 22_000 / 40_000
            val resumedRunning = withTimeout(5_000) {
                downloader.items.first { list ->
                    val it = list.firstOrNull { it.bvid == "BV1resume" }
                    it != null && it.status == OfflineStatus.Running
                }.single { it.bvid == "BV1resume" }
            }
            assertEquals(audioTotal + partialVideo, resumedRunning.downloadedBytes)
            assertEquals(audioTotal + videoTotal, resumedRunning.totalBytes)
            assertEquals(0.55f, resumedRunning.progress!!, 0.0001f)

            // 2. 放行取流后走 416(音频已完成) + 206(视频续传),最终完结为 40_000 / 40_000
            releasePlayUrl.complete(Unit)
            val completed = withTimeout(5_000) {
                downloader.items.first { list ->
                    list.firstOrNull { it.bvid == "BV1resume" }?.status == OfflineStatus.Completed
                }.single { it.bvid == "BV1resume" }
            }
            assertEquals(audioTotal + videoTotal, completed.downloadedBytes)
            assertEquals(audioTotal + videoTotal, completed.totalBytes)
            assertEquals(audioTotal, store.audioFile("BV1resume", 203L).length())
            assertEquals(videoTotal, store.videoFile("BV1resume", 203L).length())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `estimateStreamBytes 与 seedResumedBytes 覆盖常见边界`() {
        assertEquals(0L, estimateStreamBytes(0L, 60_000L))
        assertEquals(0L, estimateStreamBytes(1_000_000L, 0L))
        assertEquals(15_000_000L, estimateStreamBytes(2_000_000L, 60_000L))

        // 进程异常退出后 meta.json 字节为 0,但双流 expected 与盘上分片都在
        val killedMidVideo = OfflineItem(
            bvid = "BV1",
            cid = 1L,
            title = "",
            expectedAudioBytes = 10_000L,
            expectedVideoBytes = 100_000L,
        )
        assertEquals(50_000L to 110_000L, seedResumedBytes(killedMidVideo, 10_000L, 40_000L))

        // 音频阶段手动暂停后保留估算的 totalBytes
        val pausedMidAudio = OfflineItem(
            bvid = "BV1",
            cid = 1L,
            title = "",
            downloadedBytes = 4_000L,
            totalBytes = 110_000L,
            expectedAudioBytes = 10_000L,
            expectedVideoBytes = 0L,
        )
        assertEquals(4_200L to 110_000L, seedResumedBytes(pausedMidAudio, 4_200L, 0L))

        // 外部清掉分片文件后 downloadedBytes 以盘上实际长度 0 为准
        assertEquals(0L to 110_000L, seedResumedBytes(killedMidVideo, 0L, 0L))
    }
}
