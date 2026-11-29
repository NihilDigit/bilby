package dev.bilby.data

import dev.bilby.offline.OfflineItem
import dev.bilby.offline.OfflineStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class QueueSourceOfflineTest {

    private fun cachedItem(
        bvid: String,
        cid: Long,
        title: String,
        upMid: Long = 100L,
        upName: String = "UP甲",
        seasonId: Long = 0L,
        seasonTitle: String = "",
        partTitle: String = "",
        createdAtMillis: Long = 1000L,
        status: OfflineStatus = OfflineStatus.Completed,
    ) = OfflineItem(
        bvid = bvid,
        cid = cid,
        title = title,
        partTitle = partTitle,
        upMid = upMid,
        upName = upName,
        seasonId = seasonId,
        seasonTitle = seasonTitle,
        createdAtMillis = createdAtMillis,
        status = status,
    )

    private val sampleItems = listOf(
        cachedItem(
            bvid = "BV1s1",
            cid = 101L,
            title = "Kotlin 协程入门",
            upMid = 10L,
            upName = "开发者A",
            seasonId = 500L,
            seasonTitle = "Kotlin 进阶合集",
            createdAtMillis = 5000L,
        ),
        cachedItem(
            bvid = "BV1s1",
            cid = 102L,
            title = "Kotlin 协程入门",
            partTitle = "第二讲 取消与超时",
            upMid = 10L,
            upName = "开发者A",
            seasonId = 500L,
            seasonTitle = "Kotlin 进阶合集",
            createdAtMillis = 4900L,
        ),
        cachedItem(
            bvid = "BV1s2",
            cid = 201L,
            title = "Flow 状态管理",
            upMid = 10L,
            upName = "开发者A",
            seasonId = 500L,
            seasonTitle = "Kotlin 进阶合集",
            createdAtMillis = 4000L,
        ),
        cachedItem(
            bvid = "BV1u1",
            cid = 301L,
            title = "Compose 动画实战",
            upMid = 10L,
            upName = "开发者A",
            seasonId = 0L,
            createdAtMillis = 3000L,
        ),
        cachedItem(
            bvid = "BV1b1",
            cid = 401L,
            title = "Rust 异步编程",
            upMid = 20L,
            upName = "开发者B",
            seasonId = 600L,
            seasonTitle = "Rust 系统编程",
            createdAtMillis = 6000L,
        ),
        cachedItem(
            bvid = "BV1wip",
            cid = 501L,
            title = "下载中的视频",
            upMid = 10L,
            upName = "开发者A",
            seasonId = 500L,
            seasonTitle = "Kotlin 进阶合集",
            createdAtMillis = 7000L,
            status = OfflineStatus.Running,
        ),
    )

    @Test
    fun `无作用域时返回全部已完成缓存按创建时间倒序并按 bvid 去重`() {
        val opened = resolveOfflineQueue(sampleItems, bvid = "BV1s1")
        assertNotNull(opened)
        assertEquals(listOf("BV1b1", "BV1s1", "BV1s2", "BV1u1"), opened!!.items.map { it.bvid })
        assertEquals("离线缓存", opened.label)
        assertFalse(opened.feed.hasBefore)
        assertFalse(opened.feed.hasAfter)
    }

    @Test
    fun `按合集作用域建队只收录该合集已完成条目并展示合集名`() {
        val opened = resolveOfflineQueue(
            sampleItems,
            bvid = "BV1s2",
            context = QueueContext.Offline(seasonId = 500L),
        )
        assertNotNull(opened)
        assertEquals(listOf("BV1s1", "BV1s2"), opened!!.items.map { it.bvid })
        assertEquals("离线缓存  Kotlin 进阶合集", opened.label)
        assertFalse(opened.label.contains('\u00B7'))
    }

    @Test
    fun `按 UP 主作用域建队只收录该 UP 已完成条目并展示 UP 名`() {
        val opened = resolveOfflineQueue(
            sampleItems,
            bvid = "BV1u1",
            context = QueueContext.Offline(upMid = 10L),
        )
        assertNotNull(opened)
        assertEquals(listOf("BV1s1", "BV1s2", "BV1u1"), opened!!.items.map { it.bvid })
        assertEquals("离线缓存  开发者A", opened.label)
    }

    @Test
    fun `按关键词作用域支持忽略大小写多词匹配与分 P 标题命中`() {
        val opened = resolveOfflineQueue(
            sampleItems,
            bvid = "BV1s1",
            context = QueueContext.Offline(keyword = "开发者a 超时"),
        )
        assertNotNull(opened)
        assertEquals(listOf("BV1s1"), opened!!.items.map { it.bvid })
        assertEquals("离线缓存  「开发者a 超时」", opened.label)
    }

    @Test
    fun `合集子视图叠加关键词筛选时仅保留同时命中的条目`() {
        val opened = resolveOfflineQueue(
            sampleItems,
            bvid = "BV1s2",
            context = QueueContext.Offline(seasonId = 500L, keyword = "flow"),
        )
        assertNotNull(opened)
        assertEquals(listOf("BV1s2"), opened!!.items.map { it.bvid })
        assertEquals("离线缓存  Kotlin 进阶合集", opened.label)
    }

    @Test
    fun `筛选子集不含当前视频时安全回退到全部已完成缓存,未完成则返回 null`() {
        val fallback = resolveOfflineQueue(
            sampleItems,
            bvid = "BV1b1",
            context = QueueContext.Offline(seasonId = 500L),
        )
        assertNotNull(fallback)
        assertEquals(listOf("BV1b1", "BV1s1", "BV1s2", "BV1u1"), fallback!!.items.map { it.bvid })
        assertEquals("离线缓存", fallback.label)

        assertNull(resolveOfflineQueue(sampleItems, bvid = "BV1wip"))
        assertNull(resolveOfflineQueue(sampleItems, bvid = "BV1missing"))
    }
}
