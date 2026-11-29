package dev.bilby.player

/** 一条字幕轨的可选项,给 UI 的下拉菜单用。 */
data class SubtitleTrack(
    /** 语言代码,如 `ai-zh`。用它在轨与用户偏好之间对号,不用展示名——那个会跟着 AI 后缀变。 */
    val lan: String,
    /** 已经拼好「（AI）」后缀的展示名,照 PiliPlus `subtitle.dart` 的做法。 */
    val displayName: String,
    val isAi: Boolean,
    val subtitleUrl: String,
)

/** 一条字幕。[fromMillis]/[toMillis] 左闭右开,`text` 已经 trim 过。 */
data class SubtitleCue(val fromMillis: Long, val toMillis: Long, val text: String)

/**
 * 播放位置命中的那条字幕,`cues` 落在两条之间的空档里(常见,句与句之间有停顿)时返回 null。
 *
 * 二分而不是线性扫:一条长视频几千条 cue,跟着位置轮询线性扫是白烧 CPU。要求
 * `cues` 按 `fromMillis` 升序——接口本来就是顺序给的,取正文时不重排。
 * 若存在长短字幕重叠(例如较长外语行覆盖一条短注释),回溯寻找仍在有效期内的字幕,避免前一条提前消失。
 */
fun List<SubtitleCue>.cueAt(positionMillis: Long): SubtitleCue? {
    val index = indexNear(positionMillis)
    if (index < 0) return null
    val cue = this[index]
    if (positionMillis < cue.toMillis) return cue
    return cuesAt(positionMillis).lastOrNull()
}

/** 常规台词向前扫描重叠字幕的最大回溯窗口(30s),避免偶发超长条目拖慢 150ms 轮询。 */
const val MAX_SUBTITLE_BACKSCAN_WINDOW_MILLIS = 30_000L

/** 待渲染的字幕展示行。[secondary] 为真表示双语/叠加副行,开启柔和样式时缩小并柔化字色。 */
data class SubtitleDisplayLine(val text: String, val secondary: Boolean)

/**
 * 预计算的重叠字幕查询索引。
 *
 * 常规条目(≤ 30s)在 `indexNear` 附近以有界窗口回溯;偶发的超长跨度条目(如数分钟译者署名或全片注释)
 * 单独收录于 [longCueEntries],既不丢失显示也不把常规查询退化成全表扫描。
 */
data class SubtitleCueIndex(
    val cues: List<SubtitleCue>,
    val normalMaxDurationMillis: Long,
    val longCueEntries: List<IndexedValue<SubtitleCue>>,
)

/** 为按 `fromMillis` 升序排列的字幕轨构建有界回溯索引。 */
fun List<SubtitleCue>.buildSubtitleIndex(): SubtitleCueIndex {
    var normalMax = 0L
    var longEntries: MutableList<IndexedValue<SubtitleCue>>? = null
    forEachIndexed { idx, cue ->
        val duration = (cue.toMillis - cue.fromMillis).coerceAtLeast(0L)
        if (duration > MAX_SUBTITLE_BACKSCAN_WINDOW_MILLIS) {
            if (longEntries == null) longEntries = mutableListOf()
            longEntries.add(IndexedValue(idx, cue))
        } else if (duration > normalMax) {
            normalMax = duration
        }
    }
    return SubtitleCueIndex(
        cues = this,
        normalMaxDurationMillis = normalMax,
        longCueEntries = longEntries ?: emptyList(),
    )
}

/** 整条字幕轨中最长单条时长(封顶于 [MAX_SUBTITLE_BACKSCAN_WINDOW_MILLIS]),用于限制 [cuesAt] 回溯窗口。 */
fun List<SubtitleCue>.maxCueDurationMillis(): Long =
    (maxOfOrNull { (it.toMillis - it.fromMillis).coerceAtLeast(0L) } ?: 0L)
        .coerceAtMost(MAX_SUBTITLE_BACKSCAN_WINDOW_MILLIS)

/**
 * 使用预计算索引查询 [positionMillis] 时刻所有生效中的字幕(按原序列升序),
 * 在有界回溯窗口内处理常规重叠字幕,并合并生效中的超长跨度条目。
 */
fun SubtitleCueIndex.cuesAt(positionMillis: Long): List<SubtitleCue> {
    val normalActive = mutableListOf<IndexedValue<SubtitleCue>>()
    val index = cues.indexNear(positionMillis)
    if (index >= 0) {
        val earliestFrom = positionMillis - normalMaxDurationMillis
        var i = index
        while (i >= 0) {
            val cue = cues[i]
            if (cue.fromMillis < earliestFrom) break
            val duration = (cue.toMillis - cue.fromMillis).coerceAtLeast(0L)
            if (duration <= MAX_SUBTITLE_BACKSCAN_WINDOW_MILLIS &&
                positionMillis >= cue.fromMillis &&
                positionMillis < cue.toMillis
            ) {
                normalActive.add(IndexedValue(i, cue))
            }
            i--
        }
        if (normalActive.size > 1) normalActive.reverse()
    }
    if (longCueEntries.isEmpty()) {
        return normalActive.map { it.value }
    }
    val longActive = longCueEntries.filter { (_, cue) ->
        positionMillis >= cue.fromMillis && positionMillis < cue.toMillis
    }
    if (longActive.isEmpty()) return normalActive.map { it.value }
    if (normalActive.isEmpty()) return longActive.map { it.value }
    // 两份子表均已按原始下标升序,归并保序。
    val merged = ArrayList<SubtitleCue>(normalActive.size + longActive.size)
    var ni = 0
    var li = 0
    while (ni < normalActive.size && li < longActive.size) {
        if (normalActive[ni].index <= longActive[li].index) {
            merged.add(normalActive[ni++].value)
        } else {
            merged.add(longActive[li++].value)
        }
    }
    while (ni < normalActive.size) merged.add(normalActive[ni++].value)
    while (li < longActive.size) merged.add(longActive[li++].value)
    return merged
}

/**
 * 返回播放位置 [positionMillis] 时刻所有生效中的字幕(按原序列升序),
 * 正确处理双语/多说话人同时段或长短字幕重叠,不因后开始的短字幕结束而截断前一条。
 * 回溯窗口封顶于 [MAX_SUBTITLE_BACKSCAN_WINDOW_MILLIS]。
 */
fun List<SubtitleCue>.cuesAt(
    positionMillis: Long,
    maxCueDurationMillis: Long = maxCueDurationMillis(),
): List<SubtitleCue> {
    val index = indexNear(positionMillis)
    if (index < 0) return emptyList()
    val window = maxCueDurationMillis.coerceIn(0L, MAX_SUBTITLE_BACKSCAN_WINDOW_MILLIS)
    val earliestFrom = positionMillis - window
    val active = mutableListOf<SubtitleCue>()
    var i = index
    while (i >= 0) {
        val cue = this[i]
        if (cue.fromMillis < earliestFrom) break
        if (positionMillis >= cue.fromMillis && positionMillis < cue.toMillis) {
            active.add(cue)
        }
        i--
    }
    if (active.size > 1) active.reverse()
    return active
}

/**
 * 将同一时刻生效的一组字幕转换为展示行并判定是否属于双语/叠加副行:
 * - 多条不同 cue 同屏重叠时,第一条 cue 的行保持主样式,第二条起的 cue 标记为副行;
 * - 单条 cue 内部含 `\n` 折行时,仅在明确呈现跨语系双语对照(一行含东亚文字、另一行为纯外文字母)
 *   时才将第二行标记为副行,普通单语多行字幕全部保持一致的主样式。
 */
fun List<SubtitleCue>.toDisplayLines(): List<SubtitleDisplayLine> {
    if (isEmpty()) return emptyList()
    val cueGroups = mutableListOf<List<String>>()
    val seenLines = LinkedHashSet<String>()
    for (cue in this) {
        val uniqueLines = cue.text.trim()
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && seenLines.add(it) }
        if (uniqueLines.isNotEmpty()) {
            cueGroups.add(uniqueLines)
        }
    }
    if (cueGroups.isEmpty()) return emptyList()
    if (cueGroups.size > 1) {
        return buildList {
            cueGroups.forEachIndexed { cueIndex, lines ->
                val secondary = cueIndex > 0
                for (line in lines) {
                    add(SubtitleDisplayLine(text = line, secondary = secondary))
                }
            }
        }
    }
    val singleCueLines = cueGroups[0]
    if (singleCueLines.size == 2 && isLikelyBilingualPair(singleCueLines[0], singleCueLines[1])) {
        return listOf(
            SubtitleDisplayLine(text = singleCueLines[0], secondary = false),
            SubtitleDisplayLine(text = singleCueLines[1], secondary = true),
        )
    }
    return singleCueLines.map { SubtitleDisplayLine(text = it, secondary = false) }
}

private fun isLikelyBilingualPair(first: String, second: String): Boolean {
    val firstEastAsian = containsEastAsianScript(first)
    val secondEastAsian = containsEastAsianScript(second)
    if (firstEastAsian == secondEastAsian) return false
    val otherLine = if (firstEastAsian) second else first
    return countNonEastAsianLetters(otherLine) >= 2
}

private fun containsEastAsianScript(text: String): Boolean = text.any(::isEastAsianChar)

private fun countNonEastAsianLetters(text: String): Int =
    text.count { ch -> ch.isLetter() && !isEastAsianChar(ch) }

private fun isEastAsianChar(ch: Char): Boolean {
    val code = ch.code
    return code in 0x4E00..0x9FFF || // CJK Unified Ideographs
        code in 0x3400..0x4DBF || // CJK Extension A
        code in 0xF900..0xFAFF || // CJK Compatibility Ideographs
        code in 0x3040..0x30FF || // Hiragana & Katakana
        code in 0xAC00..0xD7AF || // Hangul Syllables
        code in 0x1100..0x11FF // Hangul Jamo
}

/** 将同一时刻生效的多条字幕拼成展示文本,连续重复内容去重;无生效字幕时返回 null。 */
fun List<SubtitleCue>.activeSubtitleText(
    positionMillis: Long,
    maxCueDurationMillis: Long = maxCueDurationMillis(),
): String? {
    val active = cuesAt(positionMillis, maxCueDurationMillis)
    if (active.isEmpty()) return null
    if (active.size == 1) return active[0].text
    val lines = mutableListOf<String>()
    for (cue in active) {
        if (lines.lastOrNull() != cue.text) lines.add(cue.text)
    }
    return lines.joinToString("\n")
}

/**
 * 按用户偏好的语言代码挑选最匹配字幕轨:
 * - [preferredLan] 为空时严格返回 null(保持关闭);
 * - 优先精确匹配 `lan`;
 * - 若无精确匹配(例如上次选了 `ai-zh`,新视频只有 `zh-CN`/`zh-Hans`),按同语言家族回退,
 *   保持人工字幕优先于 AI 字幕(列表已由 `SubtitleRepository` 排序)。
 */
fun List<SubtitleTrack>.findBestMatch(preferredLan: String): SubtitleTrack? {
    if (preferredLan.isBlank() || isEmpty()) return null
    firstOrNull { it.lan == preferredLan }?.let { return it }
    val targetFamily = subtitleLanguageFamily(preferredLan)
    if (targetFamily.isEmpty()) return null
    return firstOrNull { subtitleLanguageFamily(it.lan) == targetFamily }
}

private fun subtitleLanguageFamily(lan: String): String {
    val normalized = lan.trim().lowercase().removePrefix("ai-")
    return normalized.substringBefore('-').substringBefore('_')
}

/**
 * 二分定位:`fromMillis <= positionMillis` 的最后一条的下标。用于文稿跟播滚动——
 * 位置落在两条字幕之间的空档里时,[cueAt] 会返回 null,但滚动条不该停在原地等下一句,
 * 该跟着往前挪到刚讲完的那一句。空列表或位置早于第一条字幕时返回 -1。
 */
fun List<SubtitleCue>.indexNear(positionMillis: Long): Int {
    if (isEmpty()) return -1
    var lo = 0
    var hi = size - 1
    var result = -1
    while (lo <= hi) {
        val mid = (lo + hi) / 2
        if (this[mid].fromMillis <= positionMillis) {
            result = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return result
}
