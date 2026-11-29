package dev.bilby.data

import androidx.compose.runtime.Immutable
import dev.bilby.data.model.DynamicAdditional
import dev.bilby.data.model.DynamicCard
import dev.bilby.data.model.DynamicContent
import dev.bilby.data.model.FeedEntry
import dev.bilby.data.model.RichSpan
import dev.bilby.data.model.plainText
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/**
 * 在搜索结果中被屏蔽的 UP 主。
 *
 * 与订阅流的 [ExcludedUp] 严格正交：这里只过滤搜索结果里的视频与专栏，不影响订阅动态流、
 * 个人空间、合集、收藏夹、历史记录、稍后再看与离线缓存。
 */
@Immutable
@Serializable
data class BlockedSearchUp(
    val mid: Long,
    val name: String,
)

/**
 * 搜索与关键词本地过滤偏好。
 *
 * - [blockedSearchUps]：仅作用于搜索结果（视频与专栏），不侵入订阅动态流与其他页面。
 * - [keywords]：纯文本大小写不敏感子串匹配（不用正则防回溯），作用于搜索结果（视频标题、
 *   专栏标题与摘要）与主页订阅动态流（视频标题、专栏标题与摘要、动态正文与转发原帖正文/标题）。
 */
@Immutable
@Serializable
data class ContentFilterPrefs(
    val blockedSearchUps: List<BlockedSearchUp> = emptyList(),
    val keywords: List<String> = emptyList(),
) {
    @Transient
    private val blockedMidSet: Set<Long> = if (blockedSearchUps.isEmpty()) {
        emptySet()
    } else {
        blockedSearchUps.mapTo(HashSet(blockedSearchUps.size)) { it.mid }
    }

    @Transient
    private val effectiveKeywords: List<String> = if (keywords.isEmpty()) {
        emptyList()
    } else {
        keywords.mapNotNull { it.trim().takeIf(String::isNotEmpty) }
    }

    val isEmpty: Boolean
        get() = blockedSearchUps.isEmpty() && effectiveKeywords.isEmpty()

    val hasKeywordFilters: Boolean
        get() = effectiveKeywords.isNotEmpty()

    val hasSearchFilters: Boolean
        get() = blockedMidSet.isNotEmpty() || effectiveKeywords.isNotEmpty()

    val totalRuleCount: Int
        get() = blockedSearchUps.size + effectiveKeywords.size

    fun sanitized(): ContentFilterPrefs {
        val cleanedUps = blockedSearchUps
            .asSequence()
            .filter { it.mid != 0L }
            .distinctBy { it.mid }
            .map { up -> up.copy(name = up.name.trim().ifBlank { up.mid.toString() }) }
            .toList()
        val cleanedKeywords = keywords
            .asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinctBy(String::lowercase)
            .toList()
        return ContentFilterPrefs(
            blockedSearchUps = cleanedUps,
            keywords = cleanedKeywords,
        )
    }

    fun matchesSearchVideo(video: SearchVideo): Boolean =
        matchesSearchVideo(upMid = video.upMid, title = video.title)

    fun matchesSearchVideo(upMid: Long, title: String): Boolean {
        if (upMid != 0L && upMid in blockedMidSet) return true
        return containsAnyKeyword(title)
    }

    fun matchesSearchArticle(article: SearchArticle): Boolean =
        matchesSearchArticle(
            authorMid = article.authorMid,
            title = article.title,
            summary = article.summary,
        )

    fun matchesSearchArticle(authorMid: Long, title: String, summary: String): Boolean {
        if (authorMid != 0L && authorMid in blockedMidSet) return true
        return containsAnyKeyword(title) || containsAnyKeyword(summary)
    }

    /**
     * 首页订阅流（投稿视频与专栏）过滤：**仅应用关键词**，不应用 [blockedSearchUps]。
     */
    fun matchesFeedEntry(entry: FeedEntry): Boolean {
        if (effectiveKeywords.isEmpty()) return false
        return when (entry) {
            is FeedEntry.Video -> containsAnyKeyword(entry.title)
            is FeedEntry.Article -> containsAnyKeyword(entry.title) || containsAnyKeyword(entry.summary)
        }
    }

    /**
     * 订阅动态流（图文、纯文字、转发动态等）过滤：**仅应用关键词**，覆盖正文、内嵌内容标题
     * 与转发原帖正文/标题，不应用 [blockedSearchUps]。
     */
    fun matchesFeedEntry(card: DynamicCard): Boolean = matchesDynamicCard(card)

    fun matchesDynamicCard(card: DynamicCard): Boolean {
        if (effectiveKeywords.isEmpty()) return false
        return matchesDynamicCard(card, depth = 0)
    }

    private fun matchesDynamicCard(card: DynamicCard, depth: Int): Boolean {
        if (matchesRichText(card.text)) return true
        if (card.topic != null && containsAnyKeyword(card.topic)) return true
        if (matchesDynamicContent(card.content)) return true
        if (matchesDynamicAdditional(card.additional)) return true
        val forwarded = card.forwarded
        if (forwarded != null && depth < MAX_FORWARD_DEPTH) {
            return matchesDynamicCard(forwarded, depth + 1)
        }
        return false
    }

    private fun matchesRichText(spans: List<RichSpan>): Boolean {
        when (spans.size) {
            0 -> return false
            1 -> return containsAnyKeyword(spans[0].plainText)
            else -> {
                for (i in spans.indices) {
                    if (containsAnyKeyword(spans[i].plainText)) return true
                }
                return containsAnyKeyword(spans.plainText())
            }
        }
    }

    private fun matchesDynamicContent(content: DynamicContent?): Boolean = when (content) {
        null -> false
        is DynamicContent.Video -> containsAnyKeyword(content.title)
        is DynamicContent.Season -> containsAnyKeyword(content.title)
        is DynamicContent.Live -> containsAnyKeyword(content.title)
        is DynamicContent.Music -> containsAnyKeyword(content.title)
        is DynamicContent.Medialist -> containsAnyKeyword(content.title) || containsAnyKeyword(content.subTitle)
        is DynamicContent.Common -> containsAnyKeyword(content.title) || containsAnyKeyword(content.description)
        is DynamicContent.Images,
        is DynamicContent.Gone,
        -> false
    }

    private fun matchesDynamicAdditional(additional: DynamicAdditional?): Boolean = when (additional) {
        null -> false
        is DynamicAdditional.Vote -> containsAnyKeyword(additional.title)
        is DynamicAdditional.Reserve -> containsAnyKeyword(additional.title) || containsAnyKeyword(additional.description)
        is DynamicAdditional.Video -> containsAnyKeyword(additional.title) || containsAnyKeyword(additional.description)
        is DynamicAdditional.Common -> containsAnyKeyword(additional.title) || containsAnyKeyword(additional.description)
    }

    private fun containsAnyKeyword(text: String): Boolean {
        if (text.isEmpty() || effectiveKeywords.isEmpty()) return false
        for (i in effectiveKeywords.indices) {
            if (text.contains(effectiveKeywords[i], ignoreCase = true)) return true
        }
        return false
    }

    companion object {
        private const val MAX_FORWARD_DEPTH = 4
    }
}
