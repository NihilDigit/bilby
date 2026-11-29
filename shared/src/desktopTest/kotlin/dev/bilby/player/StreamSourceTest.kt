package dev.bilby.player

import dev.bilby.api.BiliConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamSourceTest {

    @Test
    fun `local video and audio files use byte-counted mpv EDL without HTTP headers`() {
        val video = """C:\Users\测试 用户\AppData\Roaming\Bilby\offline\media\BV1xx_101\video.m4s"""
        val audio = """C:\Users\测试 用户\AppData\Roaming\Bilby\offline\media\BV1xx_101\audio.m4s"""
        val data = StreamSource(video = video, audio = audio).toMediaData()

        assertTrue("本地文件不带防盗链请求头", data.headers.isEmpty())
        val expected = "edl://!no_chapters;%${video.encodeToByteArray().size}%$video;" +
            "!new_stream;!no_chapters;%${audio.encodeToByteArray().size}%$audio"
        assertEquals(expected, data.uri)
    }

    @Test
    fun `local single video file passes raw path directly without HTTP headers`() {
        val video = """C:\Bilby\offline\media\BV1aa_1\video.m4s"""
        val data = StreamSource(video = video, audio = null).toMediaData()

        assertEquals(video, data.uri)
        assertTrue(data.headers.isEmpty())
    }

    @Test
    fun `online DASH streams attach Bilibili Referer Origin and User-Agent headers`() {
        val video = "https://upos-sz-mirror.bilivideo.com/v.m4s"
        val audio = "https://upos-sz-mirror.bilivideo.com/a.m4s"
        val data = StreamSource(video = video, audio = audio).toMediaData()

        assertTrue(data.uri.startsWith("edl://"))
        assertEquals(BiliConstants.REFERER, data.headers["Referer"])
        assertEquals(BiliConstants.ORIGIN, data.headers["Origin"])
        assertEquals(BiliConstants.USER_AGENT, data.headers["User-Agent"])
    }
}
