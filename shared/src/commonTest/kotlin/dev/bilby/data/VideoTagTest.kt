package dev.bilby.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoTagTest {

    @Test
    fun bgmTitleStripsPrefixAndBookTitleBrackets() {
        val tag = VideoTag(name = "发现《晴天》", type = "bgm")
        assertTrue(tag.isBgm)
        assertEquals("晴天", tag.bgmTitle())
        assertEquals("晴天", tag.searchQuery())
    }

    @Test
    fun bgmTitleHandlesWhitespaceAndLongLyricsTitle() {
        val tag = VideoTag(
            name = "  发现 《交响曲第9号 d小调 Op.125 第四乐章 (Live)》 ",
            type = "BGM",
        )
        assertTrue(tag.isBgm)
        assertEquals("交响曲第9号 d小调 Op.125 第四乐章 (Live)", tag.bgmTitle())
        assertEquals("交响曲第9号 d小调 Op.125 第四乐章 (Live)", tag.searchQuery())
    }

    @Test
    fun bgmTitleFallsBackSafelyWithoutBracketsOrPrefix() {
        assertEquals("夜曲 - 周杰伦", VideoTag(name = "发现夜曲 - 周杰伦", type = "bgm").bgmTitle())
        assertEquals("Summer", VideoTag(name = "《Summer》", type = "bgm").bgmTitle())
        assertEquals("Original Sound", VideoTag(name = "Original Sound", type = "bgm").bgmTitle())
    }

    @Test
    fun bgmTitlePreservesMultipleBracketedSegments() {
        val tag = VideoTag(name = "发现《前奏》与《尾声》", type = "bgm")
        assertEquals("《前奏》与《尾声》", tag.bgmTitle())
    }

    @Test
    fun bgmTitleHandlesDegenerateEmptyBrackets() {
        assertEquals("发现《》", VideoTag(name = "发现《》", type = "bgm").bgmTitle())
        assertEquals("", VideoTag(name = "   ", type = "bgm").bgmTitle())
    }

    @Test
    fun nonBgmTagsKeepOriginalSearchQuery() {
        val topic = VideoTag(name = "科技猎手", type = "topic")
        val normal = VideoTag(name = "发现好音乐", type = "old_channel")
        assertFalse(topic.isBgm)
        assertFalse(normal.isBgm)
        assertEquals("科技猎手", topic.searchQuery())
        assertEquals("发现好音乐", normal.searchQuery())
    }
}
