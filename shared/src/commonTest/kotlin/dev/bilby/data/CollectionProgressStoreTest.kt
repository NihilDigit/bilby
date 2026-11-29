package dev.bilby.data

import dev.bilby.player.PartRequest
import dev.bilby.player.PlaybackStartHint
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CollectionProgressStoreTest {

    private lateinit var tempDir: File
    private lateinit var storeFile: File
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
        encodeDefaults = true
    }

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("bilby-collection-progress-test").toFile()
        storeFile = File(tempDir, "collection-progress.json")
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `持久化读写跨实例恢复`() = runTest {
        var now = 1_700_000_000_000L
        val store1 = CollectionProgressStore(storeFile, json, clock = { now })

        store1.recordProgress(
            isSeason = true,
            id = 42L,
            bvid = "BV1ep01",
            cid = 1001L,
            title = "第一集",
            positionMillis = 120_000L,
            durationMillis = 600_000L,
            completed = false,
            defaultOrderIndex = 3,
            totalCount = 120,
        )
        now += 10_000L
        store1.recordProgress(
            isSeason = false,
            id = 42L,
            bvid = "BV1series01",
            cid = 2002L,
            title = "系列条目",
            positionMillis = 520_000L,
            durationMillis = 600_000L,
            completed = false,
            defaultOrderIndex = 65,
            totalCount = 90,
        )

        assertTrue("独立 JSON 文件必须落盘", storeFile.isFile)

        val store2 = CollectionProgressStore(storeFile, json)
        val season = store2.observe(isSeason = true, id = 42L).first()
        val series = store2.observe(isSeason = false, id = 42L).first()

        assertNotNull(season)
        assertEquals("BV1ep01", season?.lastBvid)
        assertEquals(1001L, season?.lastCid)
        assertEquals("第一集", season?.lastTitle)
        assertEquals(120_000L, season?.positionMillis)
        assertEquals(3, season?.defaultOrderIndex)
        assertEquals(120, season?.totalCount)
        assertFalse(season?.completed ?: true)
        assertTrue(season?.watchedBvids?.isEmpty() == true)
        assertEquals(120_000L, season?.episodePositions?.get("BV1ep01")?.positionMillis)

        assertNotNull(series)
        assertEquals("BV1series01", series?.lastBvid)
        assertEquals(65, series?.defaultOrderIndex)
        assertEquals(90, series?.totalCount)
        assertTrue(series?.completed == true)
        assertEquals(setOf("BV1series01"), series?.watchedBvids)
        assertNull("完播后从进行中映射移除", series?.episodePositions?.get("BV1series01"))
    }

    @Test
    fun `低于 85 百分比不标已看，达到 85 百分比或完播才加入 watchedBvids`() = runTest {
        val store = CollectionProgressStore(storeFile, json)

        // 84% (84_000 / 100_000): 不标已看
        store.recordProgress(
            isSeason = true,
            id = 10L,
            bvid = "BV1a",
            cid = 1L,
            title = "A",
            positionMillis = 84_000L,
            durationMillis = 100_000L,
            completed = false,
        )
        val at84 = store.get(true, 10L)!!
        assertFalse(at84.completed)
        assertFalse("BV1a" in at84.watchedBvids)

        // 恰好 85% (85_000 / 100_000): 标已看
        store.recordProgress(
            isSeason = true,
            id = 10L,
            bvid = "BV1a",
            cid = 1L,
            title = "A",
            positionMillis = 85_000L,
            durationMillis = 100_000L,
            completed = false,
        )
        val at85 = store.get(true, 10L)!!
        assertTrue(at85.completed)
        assertTrue("BV1a" in at85.watchedBvids)

        // 时长未知但 ProgressSession 明确报 completed=true（如 PBP 片尾或连播切条）: 标已看
        store.recordProgress(
            isSeason = true,
            id = 10L,
            bvid = "BV1b",
            cid = 2L,
            title = "B",
            positionMillis = 30_000L,
            durationMillis = 0L,
            completed = true,
        )
        val byCompleted = store.get(true, 10L)!!
        assertTrue(byCompleted.completed)
        assertEquals(setOf("BV1a", "BV1b"), byCompleted.watchedBvids)
    }

    @Test
    fun `第 0 秒起播与不足 1 秒的位置一律忽略`() = runTest {
        val store = CollectionProgressStore(storeFile, json)

        store.recordProgress(
            isSeason = true,
            id = 99L,
            bvid = "BV1zero",
            cid = 1L,
            title = "刚点开",
            positionMillis = 0L,
            durationMillis = 300_000L,
            completed = false,
        )
        store.recordProgress(
            isSeason = true,
            id = 99L,
            bvid = "BV1zero",
            cid = 1L,
            title = "不足一秒",
            positionMillis = 999L,
            durationMillis = 300_000L,
            completed = false,
        )

        assertNull("0 秒与不足 1 秒不应产生记录", store.get(true, 99L))
        assertFalse("未写入有效进度时不应创建文件", storeFile.exists())
    }

    @Test
    fun `暂停历史开关开启时不记录`() = runTest {
        var paused = true
        val store = CollectionProgressStore(storeFile, json, isHistoryPaused = { paused })

        store.recordProgress(
            isSeason = true,
            id = 77L,
            bvid = "BV1paused",
            cid = 1L,
            title = "暂停期间观看",
            positionMillis = 90_000L,
            durationMillis = 100_000L,
            completed = true,
        )
        assertNull("开启暂停历史时必须拦截写入", store.get(true, 77L))
        assertFalse(storeFile.exists())

        paused = false
        store.recordProgress(
            isSeason = true,
            id = 77L,
            bvid = "BV1resumed",
            cid = 2L,
            title = "恢复后观看",
            positionMillis = 15_000L,
            durationMillis = 100_000L,
            completed = false,
        )
        assertEquals("BV1resumed", store.get(true, 77L)?.lastBvid)
    }

    @Test
    fun `清空记录同时清空内存与磁盘文件`() = runTest {
        val store = CollectionProgressStore(storeFile, json)
        store.rememberEpisodeOrder(isSeason = false, id = 5L, bvid = "BV1x", defaultOrderIndex = 70, totalCount = 100)
        store.recordProgress(
            isSeason = false,
            id = 5L,
            bvid = "BV1x",
            cid = 1L,
            title = "测试",
            positionMillis = 10_000L,
            durationMillis = 60_000L,
            completed = false,
        )
        assertEquals(70, store.get(false, 5L)?.defaultOrderIndex)
        assertEquals(1, store.observeCount().first())
        assertTrue(storeFile.isFile)

        store.clearAll()

        assertNull(store.get(false, 5L))
        assertEquals(0, store.observeCount().first())
        assertFalse("清空后磁盘文件应被删除", storeFile.exists())
    }

    @Test
    fun `跨深页与正倒序 anchorPage 换算准确`() {
        val pageSize = SpaceRepository.COLLECTION_PAGE_SIZE // 30

        // 默认顺序：第 0 集 -> 第 1 页，第 29 集 -> 第 1 页，第 30 集 -> 第 2 页，第 85 集 -> 第 3 页，第 95 集 -> 第 4 页
        assertEquals(1, computeCollectionAnchorPage(0, totalCount = 100, reversed = false, pageSize = pageSize))
        assertEquals(1, computeCollectionAnchorPage(29, totalCount = 100, reversed = false, pageSize = pageSize))
        assertEquals(2, computeCollectionAnchorPage(30, totalCount = 100, reversed = false, pageSize = pageSize))
        assertEquals(3, computeCollectionAnchorPage(85, totalCount = 100, reversed = false, pageSize = pageSize))
        assertEquals(4, computeCollectionAnchorPage(95, totalCount = 100, reversed = false, pageSize = pageSize))

        // 倒序（total = 100）：
        // defaultOrderIndex = 99 -> reversedIndex = 0 -> page 1
        // defaultOrderIndex = 70 -> reversedIndex = 29 -> page 1
        // defaultOrderIndex = 69 -> reversedIndex = 30 -> page 2
        // defaultOrderIndex = 5  -> reversedIndex = 94 -> page 4
        // defaultOrderIndex = 0  -> reversedIndex = 99 -> page 4
        assertEquals(1, computeCollectionAnchorPage(99, totalCount = 100, reversed = true, pageSize = pageSize))
        assertEquals(1, computeCollectionAnchorPage(70, totalCount = 100, reversed = true, pageSize = pageSize))
        assertEquals(2, computeCollectionAnchorPage(69, totalCount = 100, reversed = true, pageSize = pageSize))
        assertEquals(4, computeCollectionAnchorPage(5, totalCount = 100, reversed = true, pageSize = pageSize))
        assertEquals(4, computeCollectionAnchorPage(0, totalCount = 100, reversed = true, pageSize = pageSize))

        // 未知序号或倒序未知总数时安全退回第 1 页
        assertEquals(1, computeCollectionAnchorPage(null, totalCount = 100, reversed = false, pageSize = pageSize))
        assertEquals(1, computeCollectionAnchorPage(50, totalCount = 0, reversed = true, pageSize = pageSize))

        // 反向换算往返一致
        val defaultIdx = computeDefaultOrderIndex(displayIndex = 94, totalCount = 100, reversed = true)
        assertEquals(5, defaultIdx)
        assertEquals(4, computeCollectionAnchorPage(defaultIdx, totalCount = 100, reversed = true, pageSize = pageSize))
    }

    @Test
    fun `resolveCollectionTargets 覆盖详情合集与倒序系列队列`() {
        val episodes = (0 until 75).map { idx ->
            SeasonEpisode(
                cid = idx + 1L,
                aid = idx + 100L,
                bvid = "BV1ep$idx",
                title = "第 $idx 集",
                coverUrl = "",
                durationSeconds = 300L,
            )
        }
        val detail = VideoDetail(
            bvid = "BV1ep68",
            aid = 168L,
            cid = 69L,
            title = "第 68 集",
            description = "",
            descriptionSpans = emptyList(),
            coverUrl = "",
            durationSeconds = 300L,
            publishedAtEpochSeconds = 0L,
            up = VideoUp(1L, "UP", ""),
            staff = emptyList(),
            stat = VideoStat(0, 0, 0, 0, 0, 0, 0),
            maxCoins = 2,
            pages = listOf(VideoPart(69L, 1, "P1", 300L)),
            seasonTitle = "长合集",
            seasonId = 500L,
            seasonMid = 1L,
            seasonEpisodes = episodes,
        )

        val seasonTargets = resolveCollectionTargets(
            bvid = "BV1ep68",
            cachedDetail = detail,
            frameContext = QueueContext.Collection(mid = 1L, id = 500L, isSeason = true, name = "长合集", page = 1, reversed = true),
            frameSource = QueueSource(mid = 1L, id = 500L, isSeason = true, name = "长合集"),
            sourcePosition = 7,
            sourceTotal = 75,
            detached = false,
        )
        assertEquals(1, seasonTargets.size)
        assertEquals(true, seasonTargets[0].isSeason)
        assertEquals(500L, seasonTargets[0].id)
        assertEquals(68, seasonTargets[0].defaultOrderIndex)
        assertEquals(75, seasonTargets[0].totalCount)

        // 系列倒序播放：总计 100 集，当前在倒序列表第 10 位（1-based）-> 默认顺序下标 90
        val seriesTargets = resolveCollectionTargets(
            bvid = "BV1ser",
            cachedDetail = null,
            frameContext = QueueContext.Collection(mid = 2L, id = 888L, isSeason = false, name = "系列", page = 1, reversed = true),
            frameSource = QueueSource(mid = 2L, id = 888L, isSeason = false, name = "系列"),
            sourcePosition = 10,
            sourceTotal = 100,
            detached = false,
            fallbackTitle = "系列第 10 条",
        )
        assertEquals(1, seriesTargets.size)
        assertEquals(false, seriesTargets[0].isSeason)
        assertEquals(888L, seriesTargets[0].id)
        assertEquals(90, seriesTargets[0].defaultOrderIndex)
        assertEquals(100, seriesTargets[0].totalCount)
        assertEquals("系列第 10 条", seriesTargets[0].title)
    }

    @Test
    fun `本地续播兜底在云端缺失或落后时生效且防越界`() {
        // 云端为 0 时，本地兜底 12:34 生效
        assertEquals(
            754_000L,
            resolveEffectiveResumeMillis(
                explicitOverrideMillis = null,
                cloudOrLocalStartMillis = 0L,
                fallbackResumeMillis = 754_000L,
                durationMillis = 1_200_000L,
            ),
        )
        // 云端比本地更新时，取云端
        assertEquals(
            900_000L,
            resolveEffectiveResumeMillis(
                explicitOverrideMillis = null,
                cloudOrLocalStartMillis = 900_000L,
                fallbackResumeMillis = 754_000L,
                durationMillis = 1_200_000L,
            ),
        )
        // 显式覆写（切清晰度等）优先
        assertEquals(
            100_000L,
            resolveEffectiveResumeMillis(
                explicitOverrideMillis = 100_000L,
                cloudOrLocalStartMillis = 900_000L,
                fallbackResumeMillis = 754_000L,
                durationMillis = 1_200_000L,
            ),
        )
        // 兜底位置落在片尾完播窗口内时安全归零，绝不跳到片尾之外
        assertEquals(
            0L,
            resolveEffectiveResumeMillis(
                explicitOverrideMillis = null,
                cloudOrLocalStartMillis = 0L,
                fallbackResumeMillis = 1_195_000L,
                durationMillis = 1_200_000L,
            ),
        )
    }

    @Test
    fun `PartRequest 一次性起播断点消费后清空`() {
        val req = PartRequest()
        req.requestResume(bvid = "BV1abc", cid = 321L, fallbackPositionMillis = 754_000L)

        assertEquals(PlaybackStartHint(), req.consumeHint("BV1other"))
        assertEquals(PlaybackStartHint(cid = 321L, fallbackPositionMillis = 754_000L), req.consumeHint("BV1abc"))
        assertEquals(PlaybackStartHint(), req.consumeHint("BV1abc"))
    }
}
