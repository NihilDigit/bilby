package dev.bilby.update

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class ReleaseSourceFallbackTest {
    private val manifestUrl = "https://github.com/NihilDigit/bilby/releases/latest/download/release.json"
    private val assetUrl = "https://github.com/NihilDigit/bilby/releases/download/v2.0.0/bilby-2.0.0-universal.apk"

    private val releaseJson = """
        {"tag_name":"v2.0.0","html_url":"https://github.com/NihilDigit/bilby/releases/tag/v2.0.0","body":"",
         "draft":false,"prerelease":false,
         "assets":[{"name":"bilby-2.0.0-universal.apk","size":4,"browser_download_url":"$assetUrl","digest":"sha256:ab"}]}
    """.trimIndent()

    @Test
    fun `rate-limited api falls back to release manifest`(): Unit = runBlocking {
        val requested = mutableListOf<String>()
        val client = client(
            MockEngine { request ->
                requested += request.url.toString()
                when {
                    request.url.host == "api.github.com" -> respondError(HttpStatusCode.Forbidden)
                    request.url.toString() == manifestUrl -> respond(releaseJson)
                    else -> respondError(HttpStatusCode.NotFound)
                }
            },
        )
        val check = client.check("1.2.0")
        assertTrue(check is ReleaseCheck.Newer)
        val release = (check as ReleaseCheck.Newer).release
        assertEquals("2.0.0", release.version)
        assertEquals("ab", release.asset("bilby-2.0.0-universal.apk")?.sha256)
        assertEquals(listOf(GithubReleaseClient.LATEST_RELEASE_SOURCES[0], manifestUrl), requested)
    }

    @Test
    fun `every source failing reports failure instead of up to date`(): Unit = runBlocking {
        val client = client(MockEngine { respondError(HttpStatusCode.ServiceUnavailable) })
        assertTrue(client.check("1.2.0") is ReleaseCheck.Failed)
    }

    @Test
    fun `download falls back to ghfast when github fails before first byte`(): Unit = runBlocking {
        val requested = mutableListOf<String>()
        val client = client(
            MockEngine { request ->
                requested += request.url.toString()
                if (request.url.host == "ghfast.top") {
                    respond(ByteReadChannel(byteArrayOf(1, 2, 3, 4)))
                } else {
                    respondError(HttpStatusCode.BadGateway)
                }
            },
        )
        val bytes = ByteArrayOutputStream()
        client.download(asset(), onChunk = { buffer, length -> bytes.write(buffer, 0, length) }, onProgress = {})
        assertEquals(listOf<Byte>(1, 2, 3, 4), bytes.toByteArray().toList())
        assertEquals(listOf(assetUrl, "https://ghfast.top/$assetUrl"), requested)
    }

    @Test
    fun `download interrupted mid-stream fails instead of splicing mirror`() {
        val client = client(
            MockEngine { request ->
                if (request.url.host == "ghfast.top") {
                    respond(ByteReadChannel(byteArrayOf(1, 2, 3, 4)))
                } else {
                    @OptIn(DelicateCoroutinesApi::class)
                    val body = GlobalScope.writer {
                        channel.writeFully(byteArrayOf(1, 2))
                        channel.flush()
                        delay(200)
                        error("connection reset")
                    }.channel
                    respond(body)
                }
            },
        )
        val bytes = ByteArrayOutputStream()
        var failed = false
        try {
            runBlocking {
                client.download(asset(), onChunk = { buffer, length -> bytes.write(buffer, 0, length) }, onProgress = {})
            }
        } catch (_: Throwable) {
            failed = true
        }
        assertTrue("Interrupted download must fail", failed)
        assertEquals(2, bytes.size())
    }

    @Test
    fun `download aborts before writing chunk that exceeds expected size`() {
        val client = client(
            MockEngine {
                @OptIn(DelicateCoroutinesApi::class)
                val body = GlobalScope.writer {
                    channel.writeFully(byteArrayOf(1, 2, 3))
                    channel.flush()
                    delay(100)
                    channel.writeFully(byteArrayOf(4, 5))
                    channel.flush()
                }.channel
                respond(body)
            },
        )
        val bytes = ByteArrayOutputStream()
        var failed = false
        try {
            runBlocking {
                client.download(asset(), onChunk = { buffer, length -> bytes.write(buffer, 0, length) }, onProgress = {})
            }
        } catch (_: IllegalStateException) {
            failed = true
        }
        assertTrue("Oversized response must abort", failed)
        assertEquals(3, bytes.size())
    }

    @Test
    fun `version comparison handles numeric segments and suffixes`() {
        assertTrue(isNewerVersion("1.2.1", "1.2.0"))
        assertTrue(isNewerVersion("0.10.0", "0.9.0"))
        assertFalse(isNewerVersion("1.2.0", "1.2.0-debug"))
        assertFalse(isNewerVersion("0.9.0", "0.10.0"))
    }

    private fun client(engine: MockEngine) = GithubReleaseClient(HttpClient(engine), userAgent = "test")

    private fun asset() = ReleaseAsset(name = "bilby-2.0.0-universal.apk", url = assetUrl, size = 4, sha256 = null)
}
