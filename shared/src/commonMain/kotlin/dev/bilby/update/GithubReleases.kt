package dev.bilby.update

import dev.bilby.BiliLog
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException

private const val GITHUB_PREFIX = "https://github.com/"
private const val GHFAST_PREFIX = "https://ghfast.top/"

/** Release 的一个附件。[sha256] 取自 GitHub 为每个附件算好的 digest(小写十六进制)。 */
data class ReleaseAsset(
    val name: String,
    val url: String,
    val size: Long,
    val sha256: String?,
) {
    /**
     * 依次尝试的下载地址：先直连 GitHub，再走代理镜像 ghfast.top。镜像仅用于搬运字节，
     * 下载完成后仍按 GitHub 官方元数据给出的 [sha256] 严格校验，不符即丢弃。
     */
    val urls: List<String>
        get() = listOf(url) + listOfNotNull(url.takeIf { it.startsWith(GITHUB_PREFIX) }?.let { GHFAST_PREFIX + it })
}

data class LatestRelease(
    val version: String,
    val notes: String,
    val pageUrl: String,
    val assets: List<ReleaseAsset>,
) {
    fun asset(name: String): ReleaseAsset? = assets.firstOrNull { it.name == name }
}

sealed interface ReleaseCheck {
    data class Newer(val release: LatestRelease) : ReleaseCheck
    data object UpToDate : ReleaseCheck
    data class Failed(val cause: Throwable) : ReleaseCheck
}

/** 下载内容与 Release 公布的摘要或清单不符。 */
class ChecksumMismatchException(message: String) : Exception(message)

/** 网络不通时该先换个网,其余原因只能稍后再试,界面按这两类措辞。 */
fun Throwable.isNetworkFailure(): Boolean = this is IOException

/**
 * 从 GitHub Releases 取最新版本并下载附件。两端共用;挑哪个附件、怎么安装归各平台。
 *
 * 不走 `BiliClient`:那是 B 站接口的唯一出口,这里访问的是 GitHub,两边的鉴权、签名、风控
 * 完全不相干。
 *
 * [latestReleaseUrls] 按顺序尝试，前一个失败才试下一个，见 [LATEST_RELEASE_SOURCES]；
 * 也可通过系统属性替换为本地假 Release 地址做端到端测试。
 */
class GithubReleaseClient(
    private val http: HttpClient,
    private val userAgent: String,
    private val latestReleaseUrls: List<String> = LATEST_RELEASE_SOURCES,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun check(currentVersion: String): ReleaseCheck = try {
        val release = fetchLatest()
        when {
            release == null -> ReleaseCheck.UpToDate
            isNewerVersion(release.version, currentVersion) -> ReleaseCheck.Newer(release)
            else -> ReleaseCheck.UpToDate
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        BiliLog.w("Update check failed across all ${latestReleaseUrls.size} release sources (current=$currentVersion)", e)
        ReleaseCheck.Failed(e)
    }

    /** 逐个来源尝试，全部失败时抛出最后一个异常并将前面的挂到 suppressed 上。 */
    private suspend fun fetchLatest(): LatestRelease? {
        var failure: Throwable? = null
        val total = latestReleaseUrls.size
        for ((index, url) in latestReleaseUrls.withIndex()) {
            try {
                return fetchLatest(url).also {
                    if (index > 0) {
                        BiliLog.d("Fetched latest release from fallback source #${index + 1}/$total after $index failure(s)")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                BiliLog.d("Latest release source #${index + 1}/$total failed ($url): ${e::class.simpleName}: ${e.message}")
                failure = e.also { current -> failure?.let(current::addSuppressed) }
            }
        }
        throw checkNotNull(failure) { "No release sources configured" }
    }

    /**
     * 草稿与预发布不算新版本,返回 null。releases/latest 本身已排除这两类,这里再防一道。
     * 草稿要等发布之后才推给用户,这正是 release 工作流发草稿的用意。
     */
    private suspend fun fetchLatest(url: String): LatestRelease? {
        val response = http.get(url) {
            // GitHub 不带 UA 返回 403。版本头把响应钉在 v3 的字段命名上。
            header("Accept", "application/vnd.github+json")
            header("User-Agent", userAgent)
        }
        check(response.status.isSuccess()) { "HTTP ${response.status.value} ($url)" }
        val release = json.decodeFromString(ReleaseDto.serializer(), response.bodyAsText())
        if (release.draft || release.prerelease) return null
        val version = release.tagName.removePrefix("v")
        check(version.isNotEmpty()) { "Release payload has empty tag_name" }
        return LatestRelease(
            version = version,
            notes = release.body.orEmpty().trim(),
            pageUrl = release.htmlUrl,
            assets = release.assets.map { asset ->
                ReleaseAsset(
                    name = asset.name,
                    url = asset.downloadUrl,
                    size = asset.size,
                    sha256 = asset.digest?.takeIf { it.startsWith(SHA256_PREFIX) }
                        ?.removePrefix(SHA256_PREFIX)?.lowercase(),
                )
            },
        )
    }

    /**
     * 边下边交给 [onChunk]:写文件与算摘要由调用方做,这里只管流与进度。
     *
     * 边下边写而不是整包读进内存:安装包有几十 MB,一次性读进来在低内存设备上是实打实的 OOM。
     * [onProgress] 每涨 1% 才回调一次,按块回调的话几十 MB 的包要触发几百次重组。
     *
     * 按 [ReleaseAsset.urls] 依次尝试，仅在一个字节尚未交出前失败才切换镜像；中途断流直接失败，
     * 防止把两个来源的字节拼接到一起。
     */
    suspend fun download(
        asset: ReleaseAsset,
        onChunk: (buffer: ByteArray, length: Int) -> Unit,
        onProgress: (Float) -> Unit,
    ) {
        var failure: Throwable? = null
        val urls = asset.urls
        for ((index, url) in urls.withIndex()) {
            var written = 0L
            if (index > 0) {
                BiliLog.d(
                    "Switching download of ${asset.name} to mirror #${index + 1}/${urls.size} after error before first byte: " +
                        "${failure?.let { "${it::class.simpleName}: ${it.message}" } ?: "unknown"}",
                )
            }
            try {
                http.prepareGet(url) { header("User-Agent", userAgent) }.execute { response ->
                    check(response.status.isSuccess()) { "HTTP ${response.status.value} ($url)" }
                    val channel = response.bodyAsChannel()
                    val buffer = ByteArray(DOWNLOAD_CHUNK)
                    var reported = 0f
                    while (true) {
                        val read = channel.readAvailable(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        check(asset.size <= 0 || written + read <= asset.size) {
                            "Asset download exceeded expected size for ${asset.name}: ${written + read} > ${asset.size}"
                        }
                        onChunk(buffer, read)
                        written += read
                        val progress = if (asset.size > 0) (written.toFloat() / asset.size).coerceIn(0f, 1f) else 0f
                        if (progress - reported >= 0.01f) {
                            reported = progress
                            onProgress(progress)
                        }
                    }
                    check(asset.size <= 0 || written == asset.size) {
                        "Incomplete asset download for ${asset.name}: $written / ${asset.size}"
                    }
                }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (written > 0) {
                    BiliLog.w("Download of ${asset.name} interrupted after $written/${asset.size} bytes on source #${index + 1}/${urls.size}", e)
                    throw e
                }
                failure = e.also { current -> failure?.let(current::addSuppressed) }
            }
        }
        throw checkNotNull(failure) { "No download URLs available for ${asset.name}" }
    }

    companion object {
        const val LATEST_RELEASE_URL = "https://api.github.com/repos/NihilDigit/bilby/releases/latest"
        const val RELEASE_MANIFEST = "release.json"

        /**
         * 版本元数据来源（仅限 GitHub 官方域名，严禁经第三方镜像拉取摘要元数据）：
         * 1. GitHub REST API：含最新人工编辑正文与附件摘要，但匿名按出口 IP 限流 60 次/小时；
         * 2. releases/latest/download/release.json：由 release.yml 生成的同形清单，走下载链路不限流，
         *    且对草稿 Release 不可见。
         */
        val LATEST_RELEASE_SOURCES = listOf(
            LATEST_RELEASE_URL,
            "${GITHUB_PREFIX}NihilDigit/bilby/releases/latest/download/$RELEASE_MANIFEST",
        )
        private const val SHA256_PREFIX = "sha256:"
        private const val DOWNLOAD_CHUNK = 64 * 1024
    }
}

/**
 * 只认数字段,逐段比,缺的一段按 0 计。
 *
 * 本机构建的版本是 `0.0.0-dev`,debug 还带 `-debug` 后缀,后缀一律截掉再比:开发机上任何
 * 正式 release 都会被判成更新,调试更新流程时不必先发版。
 */
fun isNewerVersion(candidate: String, current: String): Boolean {
    fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val a = parts(candidate)
    val b = parts(current)
    for (i in 0 until maxOf(a.size, b.size)) {
        val x = a.getOrElse(i) { 0 }
        val y = b.getOrElse(i) { 0 }
        if (x != y) return x > y
    }
    return false
}

@Serializable
private data class ReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<AssetDto> = emptyList(),
)

@Serializable
private data class AssetDto(
    val name: String,
    val size: Long = 0L,
    @SerialName("browser_download_url") val downloadUrl: String,
    val digest: String? = null,
)
