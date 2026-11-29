package dev.bilby.data

import dev.bilby.BiliLog
import dev.bilby.BvidCodec
import dev.bilby.api.BiliClient
import dev.bilby.api.BiliConstants
import dev.bilby.api.BiliResult
import dev.bilby.api.DmImgParams
import dev.bilby.api.dto.MemberCardResponseDto
import dev.bilby.api.dto.PbpDataDto
import dev.bilby.api.dto.PbpResponseDto
import dev.bilby.api.dto.PlayUrlDto
import dev.bilby.api.dto.UgcSeasonDto
import dev.bilby.api.dto.VideoDetailDto
import dev.bilby.api.dto.VideoTagDto
import dev.bilby.api.getCdnJson
import dev.bilby.api.getData
import dev.bilby.api.map
import dev.bilby.api.toHttpsUrl
import dev.bilby.player.AUDIO_QUALITY_BEST
import dev.bilby.player.DEFAULT_PREFERRED_CODECS
import dev.bilby.player.SelectedStreams
import dev.bilby.player.finishedThresholdMillis
import dev.bilby.player.isInPbpOutroWindow
import dev.bilby.player.pbpFinishedThresholdMillis
import dev.bilby.player.resumePositionMillis
import dev.bilby.player.selectStreams
import dev.bilby.player.videoQualityLabel
import dev.bilby.data.model.RichSpan
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** 播放页要显示的一切。分 P 与合集分集都摊平成列表,cid 已经取好,播放器那边不用再挖嵌套。 */
data class VideoDetail(
    val bvid: String,
    val aid: Long,
    /** 默认播放的 cid。取流必需(notes/playurl.md §7)。 */
    val cid: Long,
    val title: String,
    val description: String,
    /** 简介的富文本,@、链接、时间点能点。见 [parseDescriptionSpans]。 */
    val descriptionSpans: List<RichSpan>,
    val coverUrl: String,
    val durationSeconds: Long,
    val publishedAtEpochSeconds: Long,
    val up: VideoUp,
    val staff: List<VideoStaff>,
    val stat: VideoStat,
    /**
     * 这条视频最多收几枚币。
     *
     * **转载稿只收 1 枚**,自制稿收 2 枚。判据照 PiliPlus 的
     * `introduction/ugc/widgets/triple_mixin.dart`:`copyright != 2` 为自制,
     * `reachCoinLimit` 对转载稿的上限就是 1。投满之后再投服务端只会拒绝,而拒绝在界面上
     * 只表现为按钮没反应。
     */
    val maxCoins: Int,
    /** 单 P 视频这里也有一个元素;UI 判断要不要显示分 P 列表看 size > 1。 */
    val pages: List<VideoPart>,
    val seasonTitle: String,
    /** 合集 id。用来打开这个合集的目录页,不属于合集时为 0。 */
    val seasonId: Long,
    /**
     * 合集的归属 mid。**不等同于 [up] 的 mid** —— 联合投稿的合集挂在发起者名下,而这条视频的
     * up 字段给的是本条的作者。目录接口按 mid + season_id 取,拿错了会取到空目录。
     */
    val seasonMid: Long,
    /** 合集分集,已跨 section 摊平。不属于合集时为空。 */
    val seasonEpisodes: List<SeasonEpisode>,
    /**
     * 以动态形式发的视频。它不在投稿列表里,队列要到这位 UP 的动态里去找
     * (见 QueueSourceRepository.affiliation)。缓存里旧的详情没有这个字段,读出来是 false。
     */
    val isStory: Boolean = false,
    /** 1 = 自制, 2 = 转载; 0 表示未知(旧离线索引等)。 */
    val copyright: Int = 0,
    /** 自制稿件是否声明「未经作者授权，禁止转载」(rights.no_reprint == 1)。 */
    val noReprint: Boolean = false,
    /** 是否为充电专属视频(is_upower_exclusive)。 */
    val chargingOnly: Boolean = false,
    /** 子分区名称(tname)。 */
    val tname: String = "",
    /** 争议/风险提示信息(argue_info.argue_msg)。 */
    val argueMsg: String = "",
)

data class VideoUp(val mid: Long, val name: String, val faceUrl: String)

data class VideoStaff(val mid: Long, val title: String, val name: String, val faceUrl: String)

/**
 * UP 主的等级信息,来自 `x/web-interface/card`——`getVideoDetail` 的 `owner` 只有
 * mid/name/face,不带等级。独立于 [VideoDetail] 是因为它是独立请求,拿不到不该拖累
 * 详情页其余部分的展示(见 `VideoRepository.getMemberCard` 的说明)。
 */
data class MemberCard(val level: Int, val isSeniorMember: Boolean, val follower: Long)

data class VideoStat(
    val view: Long,
    val danmaku: Long,
    val reply: Long,
    val favorite: Long,
    val coin: Long,
    val share: Long,
    val like: Long,
)

data class VideoPart(val cid: Long, val index: Int, val title: String, val durationSeconds: Long)

/** 一枚视频标签。[type] 的已知取值与各自的展示规则见 notes/video-tags.md。 */
data class VideoTag(val name: String, val type: String)

internal val VideoTag.isBgm: Boolean
    get() = type.equals("bgm", ignoreCase = true)

/**
 * 提取 BGM 标签的纯净曲名：B 站接口常返回 `发现《歌名》` 等官端入口文案，
 * 依次剥离前导 `发现`、首尾空白及成对外层书名号 `《...》`（若无书名号或格式变化则稳健回退）。
 */
internal fun VideoTag.bgmTitle(): String {
    val raw = name.trim()
    if (raw.isEmpty()) return ""
    var stripped = if (raw.startsWith("发现")) raw.removePrefix("发现").trim() else raw
    if (stripped.startsWith('《') && stripped.endsWith('》') && stripped.indexOf('》') == stripped.lastIndex) {
        stripped = stripped.substring(1, stripped.lastIndex).trim()
    }
    return stripped.ifEmpty { raw }
}

/** 站内搜索与剪贴板复制共用的标签词：BGM 使用清洗后的纯净曲名，其余使用原始标签名。 */
internal fun VideoTag.searchQuery(): String = if (isBgm) bgmTitle() else name

data class SeasonEpisode(
    val cid: Long,
    val aid: Long,
    val bvid: String,
    val title: String,
    val coverUrl: String,
    val durationSeconds: Long,
)

/** 一次取流的全部结果。 */
data class PlayInfo(
    val streams: SelectedStreams,
    /**
     * 续播位置。**它来自 playurl 响应自身的 last_play_time,不需要另外调
     * `x/player/wbi/v2`**(notes §8.2:那个接口只给 last_play_cid、字幕、看点,没有秒数)。
     * 0 表示没有进度或已看完。
     */
    val lastPlayTimeMillis: Long,
    /** 上次播放到哪一 P;多 P 视频进入播放页时可用它替换默认 cid。0 表示服务端没给。 */
    val lastPlayCid: Long,
    /** 画质菜单的数据源,来自 accept_quality,不一定每档都真有流。 */
    val availableQualities: List<QualityOption>,
    val durationMillis: Long,
    /**
     * 这条视频剩下多少毫秒就算看完了。默认是 [finishedThresholdMillis];当热度曲线识别出
     * "几乎没人看"的片尾(见 [pbpFinishedThresholdMillis])时扩到片尾起点。
     */
    val finishedThresholdMillis: Long = finishedThresholdMillis(durationMillis),
    /** 服务端 EBU R128 响度测量值（`voice_balance=1`，notes/playurl-volume.md）；未下发或直播时为 null。 */
    val volume: dev.bilby.player.PlayVolumeInfo? = null,
)

data class QualityOption(val quality: Int, val label: String)

/**
 * 这次从哪儿接着播。**放网络流时云端那份是唯一来源。**
 *
 * 本地曾经另存一份 Room 进度并与云端取较大者,那份是"视频播不动"的根因:全 app 只有一个
 * 播放器,翻到新视频时它还装着上一条,新页一 compose 就按自己的 bvid 把上一条的位置写了
 * 下去。一个 780 秒的视频因此拿到 1587 秒的续播点,seek 落到文件末尾之外,CDN 收下连接却
 * 不给响应头,最后以 SocketTimeout 收场。删掉本地那份之后这类串味无处产生。
 *
 * PiliPlus 也是这个分工:网络播放只认 last_play_time,本地那份只服务下载好的文件
 * (`pages/video/controller.dart` 里读写它的两处都包在 `isFileSource` 里)。缓存内容的
 * 本地进度现在存在 `meta.json` 里,见 [dev.bilby.offline.OfflineItem],与这条路径不相交。
 *
 * `last_play_time` 属于 `last_play_cid` 那一 P。cid 对不上就不能用,否则多 P 视频互相串。
 * 分 P 各自的进度服务端根本不存(全站每条视频只有一对 cid + 秒数,网页端同样如此),所以
 * 对不上时只能归零,不存在"去另一处取"这个选项。
 *
 * 看完之后从头播这条判据不在这里,在 [resumePositionMillis] —— 它对本地副本和网络流是同一
 * 条规则,而这个函数只负责把服务端那份取出来。
 */
fun PlayInfo.resumeAtMillisFor(cid: Long): Long {
    if (lastPlayCid != 0L && lastPlayCid != cid) return 0
    return resumePositionMillis(lastPlayTimeMillis, durationMillis, finishedThresholdMillis)
}

class VideoRepository(private val client: BiliClient) {

    private val detailCache = ExpiringLruCache<String, VideoDetail>(DETAIL_CACHE_SIZE, DETAIL_TTL_NANOS)

    /** 热度曲线只和 cid 有关,整场播放都不会变。 */
    private val pbpCache = ExpiringLruCache<Long, PbpDataDto>(PBP_CACHE_SIZE, PBP_TTL_NANOS)

    /** 正在飞的详情请求,按 bvid 归并。见 [getVideoDetail]。 */
    private val detailInFlight = ConcurrentHashMap<String, CompletableDeferred<VideoDetail?>>()

    /** 读取内存缓存中的视频详情（不发起网络请求），供播放层就近获取合集归属与分集序号。 */
    fun cachedVideoDetail(bvid: String): VideoDetail? = detailCache.get(bvid)

    /**
     * 视频详情。**同一条视频的并发请求合并成一次,并在很短的时间内复用结果。**
     *
     * 打开一条视频时这份详情会被问两遍:播放页要标题、统计和分 P,播放服务建队列要
     * `ugc_season` 和 UP 的 mid。两次请求几乎同时发出,谁都不知道对方存在,而它们要的是
     * 同一份响应 —— 多出来的那次纯粹是在风控额度上花钱。
     *
     * TTL 只有 [DETAIL_TTL_NANOS],覆盖的就是这个"几乎同时"的窗口。不敢再长:点赞、投币、
     * 收藏数走的是本地乐观更新、按约定不重拉(CLAUDE.md),缓存留太久会让退出再进来时看到
     * 一个比刚才更旧的数字。
     *
     * 失败不进缓存也不共享:等待方拿到 null 时自己重来一次。把别人的失败当成自己的失败,
     * 会让"页面报错但播放正常"这类组合无从解释。
     */
    suspend fun getVideoDetail(bvid: String): BiliResult<VideoDetail> {
        while (true) {
            detailCache.get(bvid)?.let { return BiliResult.Ok(it) }

            val own = CompletableDeferred<VideoDetail?>()
            val running = detailInFlight.putIfAbsent(bvid, own) ?: own
            if (running !== own) {
                running.await()?.let { return BiliResult.Ok(it) }
                // 那一次被取消或失败了(播放页退出、切集都会取消调用方)。自己重来一遍:
                // 循环回到开头时 in-flight 那一格已经空出来,这次由自己当发起方。
                continue
            }

            var fetched: VideoDetail? = null
            try {
                val result = client.getData<VideoDetailDto>(VIEW_URL, mapOf("bvid" to bvid))
                    .map { it.toDomain() }
                if (result is BiliResult.Ok) {
                    fetched = result.value
                    detailCache.put(bvid, result.value)
                }
                return result
            } finally {
                // 先摘牌再放人,顺序反过来的话被放出来的等待方会重新等到这块已经作废的牌上。
                detailInFlight.remove(bvid, own)
                own.complete(fetched)
            }
        }
    }

    /**
     * UP 主等级(+顺带粉丝数,这一轮不显示,留着给以后用)。公开接口,不需要登录态、
     * 不需要 WBI 签名——实测抓包确认过(见 [dev.bilby.api.dto.MemberCardResponseDto] 的注释)。
     *
     * 每打开一条视频多一次请求,风控上是有代价的(`x/player/wbi/v2` 今天已经因为额外请求
     * 撞过一次 -412),但这是产品决定要的信息,不是技术上顺手加的。调用方(VideoViewModel)
     * 要让这次失败独立于视频详情——查不到等级不该连累 UP 名和关注按钮。
     */
    suspend fun getMemberCard(mid: Long): BiliResult<MemberCard> =
        client.getData<MemberCardResponseDto>(CARD_URL, mapOf("mid" to mid.toString(), "photo" to "false"))
            .map { it.toDomain() }

    /**
     * 视频标签。第一次展开简介时才拉(见 VideoViewModel.loadVideoTags),不随详情 eager 拉:
     * 简介默认收起,标签看不见,却要每次打开视频都多背一次请求 —— [getMemberCard] 那条
     * 风控账在这里同样成立,而这一份可以懒。公开接口,无签名,cid 照 PiliPlus 带上
     * (notes/video-tags.md)。
     */
    suspend fun getVideoTags(bvid: String, cid: Long): BiliResult<List<VideoTag>> =
        client.getData<List<VideoTagDto>>(TAG_URL, mapOf("bvid" to bvid, "cid" to cid.toString()))
            .map { list ->
                list.filter { it.tagName.isNotBlank() }.map { VideoTag(it.tagName, it.tagType) }
            }

    /**
     * cid 必须由调用方给:同一个 bvid 下多 P/合集各有各的 cid,这里不替调用方决定播哪一 P。
     */
    suspend fun getPlayUrl(
        bvid: String,
        cid: Long,
        preferredQuality: Int,
        preferredCodecs: List<Int> = DEFAULT_PREFERRED_CODECS,
        preferredAudioQuality: Int = AUDIO_QUALITY_BEST,
        pbpOutroCompletion: Boolean = false,
    ): BiliResult<PlayInfo> {
        val result =
            client.getData<PlayUrlDto>(
                PLAY_URL,
                playUrlParams(bvid, cid, preferredQuality, loggedIn = client.isLoggedIn()),
                signed = true,
            )
        return when (result) {
            is BiliResult.Ok -> {
                val dto = result.value
                // 请求 80 以上的档位时,服务端只回那一档;有的稿件那一档是空的 —— 报着
                // quality=112、带着音轨,视频流却是零路,不会自己降档(notes/playurl.md)。
                // 退回 80 再取一次:PiliPlus 起播从来只请求 80,拿整套低档位在本地挑,
                // 80 是一定有流的那一档。只退一次,80 本身不再触发这一支。
                if (dto.dash != null && dto.dash.video.isEmpty() && preferredQuality > STANDARD_QUALITY) {
                    BiliLog.w(
                        "playurl qn=$preferredQuality 下发了空视频流(quality=${dto.quality}),退回 " +
                            "qn=$STANDARD_QUALITY 重取 bvid=$bvid cid=$cid",
                    )
                    return getPlayUrl(bvid, cid, STANDARD_QUALITY, preferredCodecs, preferredAudioQuality, pbpOutroCompletion)
                }
                val streams = dto.dash
                    ?.let { selectStreams(it, preferredQuality, preferredCodecs, preferredAudioQuality) }
                    ?: dto.durlFallback()
                if (streams == null) {
                    // code 0 却没有流:把实际收到的形状记下来。这一支和"网络失败"在界面上同形,
                    // 不记的话只剩一句"dash 与 durl 都为空",分不出是没下发还是下发了却没有地址。
                    val dash = dto.dash
                    BiliLog.w(
                        "playurl 无可用流 bvid=$bvid cid=$cid quality=${dto.quality} " +
                            "accept=${dto.acceptQuality} dash=${if (dash == null) "null" else "video=${dash.video.size}" +
                            "(有地址 ${dash.video.count { it.baseUrl.isNotEmpty() }}) audio=${dash.audio?.size}"} " +
                            "durl=${dto.durl?.size}",
                    )
                    BiliResult.Failure(IllegalStateException("playurl 没有可用的流(dash 与 durl 都为空)"))
                } else {
                    // **last_play_time 本来就是毫秒,不要再乘 1000。** PiliPlus 是
                    // `Duration(milliseconds: data.lastPlayTime)`(lib/pages/video/
                    // controller.dart:843)。乘过一次之后每个位置都远超片长,于是被
                    // resumeAtMillisFor 的"看完即归零"那道闸吞掉,表现是心跳照常回传、
                    // 每次进来却都从头开始 —— 一个单位错误伪装成了一个逻辑问题。
                    //
                    // 服务端在"没进度"和"已看完"时都可能给 <=0(notes §3),统一归零,
                    // 免得 seek 到负数。
                    val lastPlayTimeMillis = dto.lastPlayTime.coerceAtLeast(0)
                    val durationMillis = dto.dash?.duration?.times(1000L) ?: dto.timeLength
                    // 只有开关开启且上次恰好停在片尾窗口内(比如网页端看进 ERB 的 Casting 后关掉)时,
                    // 才在起播前顺手查一次热度曲线;常规续播或从头看都不挡起播。
                    val thresholdMillis =
                        if (pbpOutroCompletion &&
                            (dto.lastPlayCid == 0L || dto.lastPlayCid == cid) &&
                            isInPbpOutroWindow(lastPlayTimeMillis, durationMillis)
                        ) {
                            withTimeoutOrNull(PBP_STARTUP_TIMEOUT_MILLIS) {
                                resolveFinishedThresholdMillis(bvid, cid, durationMillis)
                            } ?: finishedThresholdMillis(durationMillis)
                        } else {
                            finishedThresholdMillis(durationMillis)
                        }
                    BiliResult.Ok(
                        PlayInfo(
                            streams = streams,
                            lastPlayTimeMillis = lastPlayTimeMillis,
                            lastPlayCid = dto.lastPlayCid,
                            availableQualities = dto.qualityOptions(),
                            durationMillis = durationMillis,
                            finishedThresholdMillis = thresholdMillis,
                            volume = dto.volume?.let { v ->
                                dev.bilby.player.PlayVolumeInfo(
                                    measuredI = v.measuredI,
                                    measuredLra = v.measuredLra,
                                    measuredTp = v.measuredTp,
                                    measuredThreshold = v.measuredThreshold,
                                    targetOffset = v.targetOffset,
                                    targetI = v.targetI,
                                    targetTp = v.targetTp,
                                )
                            },
                        )
                    )
                }
            }
            is BiliResult.ApiError -> result
            is BiliResult.Failure -> result
        }
    }

    /**
     * 拉取高能进度条(`bvc.bilivideo.com/pbp/data`,见 `notes/playurl.md` §9)并算出该分 P
     * 的完播豁免阈值。接口无数据或请求失败时退回 [finishedThresholdMillis]。
     */
    suspend fun resolveFinishedThresholdMillis(
        bvid: String,
        cid: Long,
        durationMillis: Long,
    ): Long {
        val base = finishedThresholdMillis(durationMillis)
        if (cid <= 0L || durationMillis <= 0L) return base
        val cached = pbpCache.get(cid)
        if (cached != null) {
            return pbpFinishedThresholdMillis(durationMillis, cached.stepSec, cached.events?.default.orEmpty())
        }
        val aid = BvidCodec.toAid(bvid)
        if (aid <= 0L) return base
        val result = client.getCdnJson<PbpResponseDto>(
            url = PBP_URL,
            params = mapOf(
                "aid" to aid.toString(),
                "bvid" to bvid,
                "cid" to cid.toString(),
                "r" to "loader",
            ),
            referer = "${BiliConstants.REFERER}/video/$bvid",
        )
        val data = when (result) {
            is BiliResult.Ok -> result.value.effectiveData ?: PbpDataDto()
            else -> return base
        }
        pbpCache.put(cid, data)
        return pbpFinishedThresholdMillis(durationMillis, data.stepSec, data.events?.default.orEmpty())
    }

    /**
     * 参数原样抄自 PiliPlus(notes §1.1,lib/http/video.dart:216-238)。
     *
     * `fnval = 4048` 是**照抄的整数**:PiliPlus 只写了"获取所有格式的视频",仓库里没有位掩码
     * 常量表,**每一位的含义(DASH/HDR/4K/杜比/8K/AV1 各占哪位)UNSURE**,笔记里明确拒绝
     * 凭记忆填。改这个值之前先查 bilibili-API-collect 的 videostream_url.md。
     *
     * gaia_source / isGaiaAvoided / web_location / dm_* 都是风控相关的埋点参数,
     * PiliPlus 全带上了,**是否必需 UNSURE**(它没做过省略测试)。宁可多带:少带一个字段
     * 换来的 -403 很难和其他失败区分。
     *
     * **`try_look` 只在未登录时带**(PiliPlus `!isLogin && Pref.p1080`)。它是免登录试看
     * 1080P 的开关,登录后带上会把账号当试看处理:大会员档位照样出现在 accept_quality 里、
     * `quality` 也照报,视频流却只给到 80(notes/playurl.md §3.5)。
     */
    private fun playUrlParams(bvid: String, cid: Long, qn: Int, loggedIn: Boolean): Map<String, String> = mapOf(
        "bvid" to bvid,
        "cid" to cid.toString(),
        "qn" to qn.toString(),
        "fnval" to "4048",
        "fnver" to "0",
        "fourk" to "1",
        // 请求顶层 data.volume 响度元数据（实测字段与 0.001 哨兵值见 notes/playurl-volume.md）。
        "voice_balance" to "1",
        "gaia_source" to "pre-load",
        "isGaiaAvoided" to "true",
        "web_location" to "1315873",
    ) + (if (loggedIn) emptyMap() else mapOf("try_look" to "1")) + DmImgParams.next()

    private fun MemberCardResponseDto.toDomain() = MemberCard(
        level = card.levelInfo.currentLevel,
        isSeniorMember = isSeniorMember == 1,
        follower = follower,
    )

    private fun VideoDetailDto.toDomain(): VideoDetail = VideoDetail(
        bvid = bvid,
        aid = aid,
        cid = cid,
        title = title,
        description = desc,
        descriptionSpans = parseDescriptionSpans(descV2, desc),
        coverUrl = pic.toHttpsUrl(),
        durationSeconds = duration,
        publishedAtEpochSeconds = pubdate,
        up = VideoUp(
            mid = owner?.mid ?: 0,
            name = owner?.name.orEmpty(),
            faceUrl = owner?.face.orEmpty().toHttpsUrl(),
        ),
        staff = staff.map {
            VideoStaff(mid = it.mid, title = it.title, name = it.name, faceUrl = it.face.toHttpsUrl())
        }.filter { it.mid != 0L && it.name.isNotBlank() },
        stat = VideoStat(
            view = stat?.view ?: 0,
            danmaku = stat?.danmaku ?: 0,
            reply = stat?.reply ?: 0,
            favorite = stat?.favorite ?: 0,
            coin = stat?.coin ?: 0,
            share = stat?.share ?: 0,
            like = stat?.like ?: 0,
        ),
        maxCoins = if (copyright == COPYRIGHT_REPRINT) 1 else VideoActionRepository.MAX_COIN_PER_VIDEO,
        pages = pages.mapIndexed { i, p ->
            VideoPart(
                cid = p.cid,
                // page 字段理论上从 1 开始,但兜一下:序号错了会让"下一 P"跳错。
                index = if (p.page > 0) p.page else i + 1,
                title = p.part,
                durationSeconds = p.duration,
            )
        },
        seasonTitle = ugcSeason?.title.orEmpty(),
        seasonId = ugcSeason?.id ?: 0L,
        seasonMid = ugcSeason?.mid ?: 0L,
        seasonEpisodes = ugcSeason?.flattenEpisodes().orEmpty(),
        isStory = isStory,
        copyright = copyright,
        noReprint = rights?.noReprint == 1,
        chargingOnly = isUpowerExclusive,
        tname = tname,
        argueMsg = argueInfo?.argueMsg.orEmpty(),
    )

    /**
     * UNSURE:分集 cid 的权威路径没被核实过(notes §7 明确标了这条)。PiliPlus 推测是
     * `ugc_season.sections[].episodes[].cid`,但 episode 下还有一个 page 对象也带 cid。
     * 这里取非零的那个,并丢掉两处都是 0 的分集——cid 为 0 传给 playurl 只会拿到一个
     * 难以归因的错误码。真机上验过之后可以把这段收敛成单一路径。
     */
    private fun UgcSeasonDto.flattenEpisodes(): List<SeasonEpisode> =
        sections.flatMap { it.episodes }.mapNotNull { ep ->
            val cid = if (ep.cid != 0L) ep.cid else ep.page?.cid ?: 0L
            if (cid == 0L) return@mapNotNull null
            SeasonEpisode(
                cid = cid,
                aid = ep.aid,
                bvid = ep.bvid,
                title = ep.title,
                coverUrl = ep.arc?.pic.orEmpty().toHttpsUrl(),
                durationSeconds = ep.arc?.duration ?: ep.page?.duration ?: 0L,
            )
        }

    /** 档名取本地清晰度表,不取 accept_description,见 [videoQualityLabel]。 */
    private fun PlayUrlDto.qualityOptions(): List<QualityOption> =
        acceptQuality.map { q -> QualityOption(q, videoQualityLabel(q)) }

    /**
     * dash 缺席时的老格式兜底(notes §3.2:FLV/MP4,PiliPlus 说"已被淘汰")。这类流音视频
     * 合一,所以 audioUrl 为 null,播放器那边不要走 MergingMediaSource。
     *
     * 多段(durl.size > 1)直接放弃:PiliPlus 靠 mpv 的 edl:// 把多段拼成一条虚拟流,
     * Media3 没有对应能力(要拼得自己做 ConcatenatingMediaSource + 分段时长),
     * 而这条路本身已经罕见,不值得在没有样本的情况下先写。
     */
    private fun PlayUrlDto.durlFallback(): SelectedStreams? {
        val single = durl?.singleOrNull()?.takeIf { it.url.isNotEmpty() } ?: return null
        return SelectedStreams(
            videoUrl = single.url,
            audioUrl = null,
            qualityLabel = videoQualityLabel(quality),
            // 兜底流基本都是老的 flv/mp4,PiliPlus 也是写死 avc1(notes §3.2)。
            codec = "AVC",
            qualityId = quality,
        )
    }

    private companion object {
        /** `copyright` 的转载取值。1 是自制,接口不给时按自制处理(多收的那一枚由服务端拒)。 */
        const val COPYRIGHT_REPRINT = 2

        const val VIEW_URL = "${BiliConstants.WEB_HOST}/x/web-interface/view"
        const val CARD_URL = "${BiliConstants.WEB_HOST}/x/web-interface/card"
        const val TAG_URL = "${BiliConstants.WEB_HOST}/x/web-interface/view/detail/tag"
        const val PLAY_URL = "${BiliConstants.WEB_HOST}/x/player/wbi/playurl"
        const val PBP_URL = "https://bvc.bilivideo.com/pbp/data"

        /** 1080P。PiliPlus 起播请求的档位,空视频流时退回这里(notes/playurl.md 3.5)。 */
        const val STANDARD_QUALITY = 80

        // 这里**不放默认画质**。默认只有一处:`SettingsStore.DEFAULT_QUALITY`(WiFi)与
        // `DEFAULT_QUALITY_METERED`(计费网络)。[getPlayUrl] 的 preferredQuality 因此没有
        // 形参默认值 —— 有的话就是第二个真相,而它和真正生效的那个会各改各的。

        /** 详情缓存:够装下一个合集里连着看的十几条,再多就是在留没人会回头的东西。 */
        const val DETAIL_CACHE_SIZE = 16

        /** 30 秒。理由见 [getVideoDetail]:它要盖住的是"同时问两遍"那个窗口,不是省流量。 */
        val DETAIL_TTL_NANOS = 30L * 1_000_000_000L

        const val PBP_CACHE_SIZE = 32
        val PBP_TTL_NANOS = 10L * 60L * 1_000_000_000L

        /** 起播命中片尾窗口时顺手查 pbp 的最大等待时间,超时退回基础阈值,绝不卡住起播。 */
        const val PBP_STARTUP_TIMEOUT_MILLIS = 800L
    }
}

/**
 * 有上限、会过期的小缓存,按访问顺序淘汰。
 *
 * **两条都要有**:只设过期时间的话,连着翻几十条视频就把整批留在内存里等它们自己老去;
 * 只设容量的话,一份过期数据会因为一直被读到而永远留在表里,并且一直被当成新的。
 *
 * 时钟用 [System.nanoTime]:它是单调的,不会被校时拽着走,而这里只做差。
 */
internal class ExpiringLruCache<K : Any, V : Any>(
    private val maxSize: Int,
    private val ttlNanos: Long,
) {
    private class Entry<V>(val value: V, val storedAtNanos: Long)

    private val entries = object : LinkedHashMap<K, Entry<V>>(16, 0.75f, /* accessOrder = */ true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, Entry<V>>): Boolean =
            size > maxSize
    }

    @Synchronized
    fun get(key: K): V? {
        val entry = entries[key] ?: return null
        if (System.nanoTime() - entry.storedAtNanos > ttlNanos) {
            entries.remove(key)
            return null
        }
        return entry.value
    }

    @Synchronized
    fun put(key: K, value: V) {
        entries[key] = Entry(value, System.nanoTime())
    }
}
