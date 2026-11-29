package dev.bilby.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import dev.bilby.api.BiliResult
import dev.bilby.data.model.ArticleRef
import dev.bilby.data.model.DynamicAdditional
import dev.bilby.data.model.DynamicAuthor
import dev.bilby.data.model.DynamicCard
import dev.bilby.data.model.DynamicContent
import dev.bilby.data.model.FeedEntry
import dev.bilby.data.model.RichSpan
import dev.bilby.ui.search.NormalSearchController
import dev.bilby.ui.search.SearchTab
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ContentFilterTest {

    @Test
    fun `keywords match case-insensitively, trim blanks, and treat regex metacharacters literally`() {
        val prefs = ContentFilterPrefs(
            keywords = listOf("  ", "", "  Spoiler  ", "[剧透]", "a+b*"),
        )
        assertTrue(prefs.hasKeywordFilters)

        // 大小写不敏感匹配视频标题
        assertTrue(prefs.matchesSearchVideo(video(bvid = "BV1", upMid = 10L, title = "最终章 SPOILER 解析")))
        assertTrue(prefs.matchesSearchVideo(video(bvid = "BV2", upMid = 10L, title = "正片[剧透]慎入")))
        assertTrue(prefs.matchesSearchVideo(video(bvid = "BV3", upMid = 10L, title = "表达式 a+b* 的写法")))
        // 正则元字符按字面匹配，不会把 "a+b*" 解释成正则去命中 "aaab"
        assertFalse(prefs.matchesSearchVideo(video(bvid = "BV4", upMid = 10L, title = "aaab 测试")))
        assertFalse(prefs.matchesSearchVideo(video(bvid = "BV5", upMid = 10L, title = "普通技术分享")))

        // 专栏匹配标题与摘要
        assertTrue(prefs.matchesSearchArticle(article(id = 1L, title = "spoiler 汇总", summary = "无")))
        assertTrue(prefs.matchesSearchArticle(article(id = 2L, title = "普通标题", summary = "含 [剧透] 片段")))
        assertFalse(prefs.matchesSearchArticle(article(id = 3L, title = "普通标题", summary = "普通摘要")))
    }

    @Test
    fun `empty or blank-only keywords match nothing`() {
        val prefs = ContentFilterPrefs(keywords = listOf("", "   ", "\t"))
        assertTrue(prefs.isEmpty)
        assertFalse(prefs.hasKeywordFilters)
        assertFalse(prefs.matchesSearchVideo(video(bvid = "BV1", upMid = 1L, title = "任意标题")))
        assertFalse(prefs.matchesFeedEntry(feedVideo(bvid = "BV1", upMid = 1L, title = "任意标题")))
    }

    @Test
    fun `feed keyword filter covers video, article, dynamic body, and forwarded original post`() {
        val prefs = ContentFilterPrefs(
            blockedSearchUps = listOf(BlockedSearchUp(mid = 777L, name = "营销号")),
            keywords = listOf("剧透", "引战"),
        )

        // 首页投稿：匹配视频标题与专栏标题/摘要
        assertTrue(prefs.matchesFeedEntry(feedVideo(bvid = "BV1", upMid = 1L, title = "大结局剧透解读")))
        assertFalse(prefs.matchesFeedEntry(feedVideo(bvid = "BV2", upMid = 1L, title = "正常实况")))
        assertTrue(prefs.matchesFeedEntry(feedArticle(id = "10", upMid = 1L, title = "普通", summary = "这段内容很引战")))

        // 转发动态：外层正文无关键词，命中原帖正文
        val forwardedBodyHit = dynamicCard(
            id = "dyn-1",
            authorMid = 1L,
            text = listOf(RichSpan.Text("转发看看")),
            forwarded = dynamicCard(
                id = "orig-1",
                authorMid = 2L,
                text = listOf(RichSpan.Text("前方高能"), RichSpan.Text("剧透警告")),
            ),
        )
        assertTrue(prefs.matchesFeedEntry(forwardedBodyHit))

        // 转发动态：外层与原帖正文均无关键词，命中原帖内嵌视频标题
        val forwardedVideoTitleHit = dynamicCard(
            id = "dyn-2",
            authorMid = 1L,
            text = listOf(RichSpan.Text("推荐这个视频")),
            forwarded = dynamicCard(
                id = "orig-2",
                authorMid = 2L,
                text = listOf(RichSpan.Text("新视频发啦")),
                content = DynamicContent.Video(
                    bvid = "BV99",
                    title = "刻意引战的标题",
                    coverUrl = "",
                    durationText = "05:00",
                    playCountText = "1万",
                    danmakuCountText = "100",
                ),
            ),
        )
        assertTrue(prefs.matchesFeedEntry(forwardedVideoTitleHit))

        // 转发动态：命中原帖附加视频标题
        val forwardedAdditionalHit = dynamicCard(
            id = "dyn-3",
            authorMid = 1L,
            text = listOf(RichSpan.Text("转")),
            forwarded = dynamicCard(
                id = "orig-3",
                authorMid = 2L,
                additional = DynamicAdditional.Video(
                    title = "最终话剧透",
                    coverUrl = "",
                    description = "",
                    webUrl = "",
                    durationText = "03:00",
                ),
            ),
        )
        assertTrue(prefs.matchesFeedEntry(forwardedAdditionalHit))

        // 跨 RichSpan 拼接后的关键词也能命中
        val crossSpanHit = dynamicCard(
            id = "dyn-4",
            authorMid = 1L,
            text = listOf(RichSpan.Text("前面有剧"), RichSpan.Text("透请绕行")),
        )
        assertTrue(prefs.matchesFeedEntry(crossSpanHit))
    }

    @Test
    fun `blockedSearchUps and excludedFeedMids are strictly orthogonal`() = runTest {
        val settings = SettingsStore(inMemoryPreferencesStore())
        // UP 100 仅在订阅流「不看动态」里；UP 200 仅在搜索结果里被屏蔽
        settings.excludeFeedMid(100L, "高频更新UP")
        settings.addBlockedSearchUp(200L, "洗稿营销号")

        val excludedMids = settings.excludedFeedMids.first()
        val filterPrefs = settings.contentFilterPrefs.first()

        // 订阅流只按 excludedFeedMids + keywords 过滤，绝不屏蔽 blockedSearchUps(200)
        assertTrue(100L in excludedMids)
        assertFalse(200L in excludedMids)
        assertFalse(filterPrefs.matchesFeedEntry(feedVideo(bvid = "BV200", upMid = 200L, title = "普通视频")))
        assertFalse(filterPrefs.matchesDynamicCard(dynamicCard(id = "d200", authorMid = 200L, text = listOf(RichSpan.Text("普通动态")))))

        // 搜索结果只按 blockedSearchUps + keywords 过滤，绝不屏蔽 excludedFeedMids(100)
        assertFalse(filterPrefs.matchesSearchVideo(video(bvid = "BV100", upMid = 100L, title = "高频UP的教程")))
        assertTrue(filterPrefs.matchesSearchVideo(video(bvid = "BV200", upMid = 200L, title = "营销号搬运")))
        assertFalse(filterPrefs.matchesSearchArticle(article(id = 100L, authorMid = 100L, title = "专栏")))
        assertTrue(filterPrefs.matchesSearchArticle(article(id = 200L, authorMid = 200L, title = "营销号专栏")))

        // 清空内容屏蔽不影响 excludedFeedMids，反之亦然
        settings.clearContentFilters()
        assertEquals(setOf(100L), settings.excludedFeedMids.first())
        assertTrue(settings.contentFilterPrefs.first().isEmpty)

        settings.addBlockedSearchUp(200L, "洗稿营销号")
        settings.clearExcludedFeedMids()
        assertTrue(settings.excludedFeedMids.first().isEmpty())
        assertEquals(listOf(BlockedSearchUp(200L, "洗稿营销号")), settings.contentFilterPrefs.first().blockedSearchUps)
    }

    @Test
    fun `SettingsStore persists blocked search ups and keywords with dedup and trim`() = runTest {
        val settings = SettingsStore(inMemoryPreferencesStore())
        settings.addBlockedSearchUp(0L, "无效")
        settings.addBlockedSearchUp(42L, "  营销号A  ")
        settings.addBlockedSearchUp(42L, "营销号A新名")
        settings.addBlockedKeyword("   ")
        settings.addBlockedKeyword("  ClickBait ")
        settings.addBlockedKeyword("clickbait")
        settings.addBlockedKeyword("剧透")

        val stored = settings.contentFilterPrefs.first()
        assertEquals(listOf(BlockedSearchUp(42L, "营销号A新名")), stored.blockedSearchUps)
        assertEquals(listOf("剧透", "clickbait"), stored.keywords)

        settings.removeBlockedKeyword("CLICKBAIT")
        settings.removeBlockedSearchUp(42L)
        val afterRemove = settings.contentFilterPrefs.first()
        assertTrue(afterRemove.blockedSearchUps.isEmpty())
        assertEquals(listOf("剧透"), afterRemove.keywords)

        settings.clearContentFilters()
        assertTrue(settings.contentFilterPrefs.first().isEmpty)
    }

    @Test
    fun `search auto-backfills when a full page is filtered out and stops after 3 consecutive backfills`() = runTest {
        val filterFlow = MutableStateFlow(
            ContentFilterPrefs(blockedSearchUps = listOf(BlockedSearchUp(mid = 999L, name = "营销号"))),
        )
        val requestedPages = mutableListOf<Int>()
        val controllerScope = CoroutineScope(coroutineContext + Job())
        try {
            val controller = NormalSearchController(
                scope = controllerScope,
                contentFilter = filterFlow,
                fetchVideos = { _, page, _, _, _, _ ->
                    requestedPages += page
                    val items = when (page) {
                        1, 2 -> listOf(video(bvid = "BV_SPAM_$page", upMid = 999L, title = "搬运 $page"))
                        3 -> listOf(
                            video(bvid = "BV_SPAM_3", upMid = 999L, title = "搬运 3"),
                            video(bvid = "BV_GOOD_3", upMid = 101L, title = "真正教程"),
                        )
                        else -> listOf(video(bvid = "BV_SPAM_$page", upMid = 999L, title = "搬运 $page"))
                    }
                    BiliResult.Ok(SearchPage(items = items, hasMore = true))
                },
                fetchUsers = { _, _, _ -> BiliResult.Ok(SearchPage(emptyList(), hasMore = false)) },
                fetchArticles = { _, _, _ -> BiliResult.Ok(SearchPage(emptyList(), hasMore = false)) },
            )

            // 第 1、2 页全被过滤，自动补拉到第 3 页拿到有效结果后立即停止
            controller.search("教程")
            advanceUntilIdle()
            assertEquals(listOf(1, 2, 3), requestedPages)
            assertEquals(listOf("BV_GOOD_3"), controller.state.value.videos.items.map { it.bvid })
            assertTrue(controller.state.value.videos.hasMore)
            assertFalse(controller.state.value.videos.loading)

            // 触发翻页：第 4、5、6、7 页全被过滤，单次触发最多连续自动补拉 3 页（共请求 4 页）后停止
            requestedPages.clear()
            controller.loadMore()
            advanceUntilIdle()
            assertEquals(listOf(4, 5, 6, 7), requestedPages)
            assertEquals(listOf("BV_GOOD_3"), controller.state.value.videos.items.map { it.bvid })
            assertFalse(controller.state.value.videos.appending)
            assertTrue(controller.state.value.videos.hasMore)
        } finally {
            controllerScope.cancel()
        }
    }

    @Test
    fun `search stops initial auto-backfill at cap when every page is filtered out`() = runTest {
        val filterFlow = MutableStateFlow(
            ContentFilterPrefs(keywords = listOf("广告")),
        )
        val requestedPages = mutableListOf<Int>()
        val controllerScope = CoroutineScope(coroutineContext + Job())
        try {
            val controller = NormalSearchController(
                scope = controllerScope,
                contentFilter = filterFlow,
                fetchVideos = { _, page, _, _, _, _ ->
                    requestedPages += page
                    BiliResult.Ok(
                        SearchPage(
                            items = listOf(video(bvid = "BV_AD_$page", upMid = page.toLong(), title = "全是广告 $page")),
                            hasMore = true,
                        ),
                    )
                },
                fetchUsers = { _, _, _ -> BiliResult.Ok(SearchPage(emptyList(), hasMore = false)) },
                fetchArticles = { _, _, _ -> BiliResult.Ok(SearchPage(emptyList(), hasMore = false)) },
            )

            controller.search("手机")
            advanceUntilIdle()
            // 第 1 页 + 连续自动补拉 3 页 = 共 4 页
            assertEquals(listOf(1, 2, 3, 4), requestedPages)
            assertTrue(controller.state.value.videos.items.isEmpty())
            assertFalse(controller.state.value.videos.loading)
            assertTrue(controller.state.value.videos.hasMore)
        } finally {
            controllerScope.cancel()
        }
    }

    @Test
    fun `search does not backfill on genuinely empty server page and reacts to live block and undo`() = runTest {
        val filterFlow = MutableStateFlow(ContentFilterPrefs())
        val requestedVideoPages = mutableListOf<Int>()
        val requestedArticlePages = mutableListOf<Int>()
        val controllerScope = CoroutineScope(coroutineContext + Job())
        try {
            val controller = NormalSearchController(
                scope = controllerScope,
                contentFilter = filterFlow,
                fetchVideos = { _, page, _, _, _, _ ->
                    requestedVideoPages += page
                    when (page) {
                        1 -> BiliResult.Ok(
                            SearchPage(
                                items = listOf(
                                    video(bvid = "BV_A", upMid = 10L, title = "UP A 视频"),
                                    video(bvid = "BV_B", upMid = 20L, title = "UP B 视频"),
                                ),
                                hasMore = true,
                            ),
                        )
                        else -> BiliResult.Ok(SearchPage(items = emptyList(), hasMore = false))
                    }
                },
                fetchUsers = { _, _, _ ->
                    BiliResult.Ok(
                        SearchPage(
                            items = listOf(SearchUser(mid = 10L, name = "UP A", avatarUrl = "", fansCount = 1, signature = "")),
                            hasMore = false,
                        ),
                    )
                },
                fetchArticles = { _, page, _ ->
                    requestedArticlePages += page
                    BiliResult.Ok(SearchPage(items = emptyList(), hasMore = true))
                },
            )

            controller.search("测试")
            advanceUntilIdle()
            assertEquals(listOf("BV_A", "BV_B"), controller.state.value.videos.items.map { it.bvid })

            // 实时屏蔽 UP A：视频列表立刻移除 BV_A，不额外发网络请求
            filterFlow.value = ContentFilterPrefs(blockedSearchUps = listOf(BlockedSearchUp(10L, "UP A")))
            advanceUntilIdle()
            assertEquals(listOf(1), requestedVideoPages)
            assertEquals(listOf("BV_B"), controller.state.value.videos.items.map { it.bvid })

            // 用户栏不受 blockedSearchUps 影响（用户主动搜 UP 时仍可找到）
            controller.selectTab(SearchTab.User)
            advanceUntilIdle()
            assertEquals(listOf(10L), controller.state.value.users.items.map { it.mid })

            // 撤销屏蔽：BV_A 无请求恢复
            filterFlow.value = ContentFilterPrefs()
            advanceUntilIdle()
            assertEquals(listOf(1), requestedVideoPages)
            assertEquals(listOf("BV_A", "BV_B"), controller.state.value.videos.items.map { it.bvid })

            // 专栏页服务端返回真空气页（即使 hasMore=true）也不触发自动补拉
            controller.selectTab(SearchTab.Article)
            advanceUntilIdle()
            assertEquals(listOf(1), requestedArticlePages)
        } finally {
            controllerScope.cancel()
        }
    }

    private fun video(bvid: String, upMid: Long, title: String) = SearchVideo(
        bvid = bvid,
        title = title,
        coverUrl = "",
        durationText = "01:00",
        upName = "UP$upMid",
        upMid = upMid,
        publishedAtEpochSeconds = 1_700_000_000L,
        playCount = 100L,
        danmakuCount = 10L,
    )

    private fun article(id: Long, title: String, summary: String = "", authorMid: Long = 0L) = SearchArticle(
        id = id,
        title = title,
        summary = summary,
        coverUrl = "",
        viewCount = 100L,
        replyCount = 5L,
        publishedAtEpochSeconds = 1_700_000_000L,
        categoryName = "科技",
        authorMid = authorMid,
    )

    private fun feedVideo(bvid: String, upMid: Long, title: String) = FeedEntry.Video(
        bvid = bvid,
        title = title,
        coverUrl = "",
        durationText = "02:00",
        upName = "UP$upMid",
        upMid = upMid,
        upFaceUrl = "",
        publishedAtEpochSeconds = 1_700_000_000L,
        playCount = "100",
        danmakuCount = "10",
    )

    private fun feedArticle(id: String, upMid: Long, title: String, summary: String) = FeedEntry.Article(
        ref = ArticleRef(id = id, isRead = false),
        title = title,
        summary = summary,
        coverUrl = "",
        upName = "UP$upMid",
        upMid = upMid,
        upFaceUrl = "",
        publishedAtEpochSeconds = 1_700_000_000L,
    )

    private fun dynamicCard(
        id: String,
        authorMid: Long,
        text: List<RichSpan> = emptyList(),
        content: DynamicContent? = null,
        additional: DynamicAdditional? = null,
        forwarded: DynamicCard? = null,
    ) = DynamicCard(
        id = id,
        type = "DYNAMIC_TYPE_WORD",
        author = DynamicAuthor(mid = authorMid, name = "UP$authorMid", faceUrl = ""),
        publishedAtEpochSeconds = 1_700_000_000L,
        text = text,
        content = content,
        additional = additional,
        forwarded = forwarded,
    )

    private fun inMemoryPreferencesStore(initial: Preferences = emptyPreferences()): DataStore<Preferences> =
        object : DataStore<Preferences> {
            private val mutex = Mutex()
            private val state = MutableStateFlow(initial)
            override val data: Flow<Preferences> = state
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                mutex.withLock {
                    val updated = transform(state.value)
                    state.value = updated
                    updated
                }
        }
}
