package dev.bilby.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 只测二分查找本身:边界(空列表、位置早于第一条、位置晚于最后一条)、命中、
 * 落在两句之间的空档里。跟 UI 的连线(转 State、跟播滚动)不在这里测,那属于胶水。
 */
class SubtitleCueTest {

    private fun cues() = listOf(
        SubtitleCue(fromMillis = 0, toMillis = 1_000, text = "a"),
        SubtitleCue(fromMillis = 2_000, toMillis = 3_000, text = "b"),
        SubtitleCue(fromMillis = 5_000, toMillis = 6_000, text = "c"),
    )

    @Test
    fun `空列表两个查找都给不存在`() {
        assertNull(emptyList<SubtitleCue>().cueAt(1_000))
        assertEquals(-1, emptyList<SubtitleCue>().indexNear(1_000))
    }

    @Test
    fun `位置命中某条时 cueAt 返回它`() {
        assertEquals("a", cues().cueAt(500)?.text)
        assertEquals("b", cues().cueAt(2_500)?.text)
        assertEquals("c", cues().cueAt(5_999)?.text)
    }

    @Test
    fun `位置落在两条之间的空档里,cueAt 为 null,indexNear 给最近讲完的那一条`() {
        val list = cues()
        assertNull(list.cueAt(1_500))
        assertEquals(0, list.indexNear(1_500))
    }

    @Test
    fun `位置早于第一条时 indexNear 是 -1,cueAt 也是 null`() {
        val list = cues()
        assertEquals(-1, list.indexNear(-100))
        assertNull(list.cueAt(-100))
    }

    @Test
    fun `位置晚于最后一条的 from 但已经播完,indexNear 停在最后一条`() {
        val list = cues()
        assertEquals(2, list.indexNear(10_000))
        // 早就放完了,不该继续高亮它。
        assertNull(list.cueAt(10_000))
    }

    @Test
    fun `边界值,fromMillis 命中而 toMillis 归下一次判定`() {
        val list = cues()
        // 左闭:等于 fromMillis 算命中这一条。
        assertEquals("b", list.cueAt(2_000)?.text)
        // 右开:等于 toMillis 已经不算这一条命中,但 indexNear 仍指向它(刚讲完)。
        assertNull(list.cueAt(3_000))
        assertEquals(1, list.indexNear(3_000))
    }

    @Test
    fun `长短字幕重叠时前一条不被短字幕提前截断`() {
        val list = listOf(
            SubtitleCue(fromMillis = 10_000, toMillis = 15_000, text = "long line"),
            SubtitleCue(fromMillis = 11_000, toMillis = 12_000, text = "short note"),
        )
        assertEquals("long line\nshort note", list.activeSubtitleText(11_500))
        // 13s 时短字幕已结束,但长字幕仍在有效期内
        assertEquals("long line", list.activeSubtitleText(13_000))
        assertEquals("long line", list.cueAt(13_000)?.text)
    }

    @Test
    fun `同时开始的双语字幕全部保留显示`() {
        val list = listOf(
            SubtitleCue(fromMillis = 2_000, toMillis = 5_000, text = "Hello"),
            SubtitleCue(fromMillis = 2_000, toMillis = 5_000, text = "你好"),
        )
        assertEquals("Hello\n你好", list.activeSubtitleText(3_000))
    }

    @Test
    fun `同语言家族字幕轨可跨视频回退匹配,关闭状态不自动开启`() {
        val tracks = listOf(
            SubtitleTrack(lan = "zh-CN", displayName = "中文（中国）", isAi = false, subtitleUrl = "https://a"),
            SubtitleTrack(lan = "ai-en", displayName = "英语（AI）", isAi = true, subtitleUrl = "https://b"),
        )
        assertEquals("zh-CN", tracks.findBestMatch("ai-zh")?.lan)
        assertEquals("ai-en", tracks.findBestMatch("en-US")?.lan)
        assertNull(tracks.findBestMatch(""))
        assertNull(tracks.findBestMatch("ja"))
    }

    @Test
    fun `单语内部换行保持一致主样式,不误判为双语副行`() {
        val zhMultiLine = listOf(
            SubtitleCue(fromMillis = 0, toMillis = 4_000, text = "今天我们来聊一个有意思的\n计算机图形学话题"),
        )
        assertEquals(
            listOf(
                SubtitleDisplayLine("今天我们来聊一个有意思的", secondary = false),
                SubtitleDisplayLine("计算机图形学话题", secondary = false),
            ),
            zhMultiLine.toDisplayLines(),
        )

        val enMultiLine = listOf(
            SubtitleCue(fromMillis = 0, toMillis = 4_000, text = "This is a long sentence\nwrapped into two lines"),
        )
        assertEquals(
            listOf(
                SubtitleDisplayLine("This is a long sentence", secondary = false),
                SubtitleDisplayLine("wrapped into two lines", secondary = false),
            ),
            enMultiLine.toDisplayLines(),
        )

        val zhWithEnglishWord = listOf(
            SubtitleCue(fromMillis = 0, toMillis = 4_000, text = "这一节讲的是\nKotlin 协程调度"),
        )
        assertEquals(
            listOf(
                SubtitleDisplayLine("这一节讲的是", secondary = false),
                SubtitleDisplayLine("Kotlin 协程调度", secondary = false),
            ),
            zhWithEnglishWord.toDisplayLines(),
        )
    }

    @Test
    fun `重叠多条 cue 与明确双语单条 cue 才标记副行`() {
        val overlapping = listOf(
            SubtitleCue(fromMillis = 1_000, toMillis = 4_000, text = "主台词第一行\n主台词第二行"),
            SubtitleCue(fromMillis = 1_500, toMillis = 3_000, text = "补充译文"),
        )
        assertEquals(
            listOf(
                SubtitleDisplayLine("主台词第一行", secondary = false),
                SubtitleDisplayLine("主台词第二行", secondary = false),
                SubtitleDisplayLine("补充译文", secondary = true),
            ),
            overlapping.toDisplayLines(),
        )

        val singleBilingual = listOf(
            SubtitleCue(fromMillis = 1_000, toMillis = 4_000, text = "Hello, world!\n你好，世界！"),
        )
        assertEquals(
            listOf(
                SubtitleDisplayLine("Hello, world!", secondary = false),
                SubtitleDisplayLine("你好，世界！", secondary = true),
            ),
            singleBilingual.toDisplayLines(),
        )
    }

    @Test
    fun `超长跨度 cue 单独索引,常规回溯窗口封顶且不丢失超长字幕`() {
        val watermark = SubtitleCue(fromMillis = 0, toMillis = 600_000, text = "译者署名")
        val normalCues = (1..200).map { i ->
            val start = i * 2_000L
            SubtitleCue(fromMillis = start, toMillis = start + 1_500L, text = "line-$i")
        }
        val all = listOf(watermark) + normalCues
        // 回溯上限严格封顶于 MAX_SUBTITLE_BACKSCAN_WINDOW_MILLIS
        assertEquals(MAX_SUBTITLE_BACKSCAN_WINDOW_MILLIS, all.maxCueDurationMillis())

        val index = all.buildSubtitleIndex()
        assertEquals(1_500L, index.normalMaxDurationMillis)
        assertEquals(1, index.longCueEntries.size)

        // 在 300s(第 150 条台词期间)仍能同时命中超长字幕与当前台词,并保持原序
        val activeAt300s = index.cuesAt(300_500L)
        assertEquals(listOf("译者署名", "line-150"), activeAt300s.map { it.text })
    }
}
