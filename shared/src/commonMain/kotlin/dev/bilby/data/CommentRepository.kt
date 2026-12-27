package dev.bilby.data

import dev.bilby.api.BiliClient
import dev.bilby.api.BiliConstants
import dev.bilby.api.BiliResult
import dev.bilby.api.dto.ReplyItemDto
import dev.bilby.api.dto.ReplyJumpUrlDto
import dev.bilby.api.dto.ReplyMainResponseDto
import dev.bilby.api.dto.ReplyReplyResponseDto
import dev.bilby.api.dto.ReplyAddResponseDto
import dev.bilby.api.getData
import dev.bilby.api.map
import dev.bilby.api.postAction
import dev.bilby.api.postForm
import dev.bilby.api.toHttpsUrl
import kotlinx.coroutines.flow.first

/** 视频评论排序。数值即请求参数(notes §1.5):未登录传 `mode = ordinal + 2`,已登录直传 `sort`。 */
enum class CommentSort(val ordinal0: Int) {
    TIME(0),
    HOT(1),
}

/**
 * 主楼列表的续页游标。未登录用 `pagination_str` 携带的字符串偏移量,已登录用页码——
 * 两者结构不同,由 sealed class 区分,避免拿字符串硬凑出两种含义(notes §1.1)。
 */
sealed interface CommentCursor {
    data class Offset(val nextOffset: String) : CommentCursor
    data class Page(val pn: Int) : CommentCursor
}

data class CommentItem(
    val rpid: Long,
    val rootRpid: Long, // 楼中楼列表用它请求;主楼本身该值等于 rpid
    /**
     * 这条回复挂在谁下面。一级评论是 0;直接回复主楼的楼中楼等于 [rootRpid];回复楼中楼里
     * 某一条时是那一条的 rpid。
     *
     * **它决定正文开头有没有"回复 @某某 :"**:那一截是发送方客户端自己拼进 message 的
     * (见 [CommentRepository.postComment]),服务端不另给字段。所以渲染楼中楼时要靠
     * `parentRpid != rootRpid` 判断正文是否已自带回复对象,不能只看 message 的字面。
     */
    val parentRpid: Long = 0L,
    val mid: Long,
    val uname: String,
    val avatarUrl: String,
    val isUploader: Boolean,
    /** IP 属地的地区名,「广东」这样,不带前缀;没有时为空。 */
    val ipRegion: String,
    val level: Int,
    val isSeniorMember: Boolean,
    val ctimeEpochSeconds: Long,
    val likeCount: Int,
    val liked: Boolean,
    val message: String,
    val emotes: Map<String, String>, // 占位符文本(如 "[doge]") -> 图片地址
    /** 正文里被 @ 到的人,顺序即接口给的顺序。名字与 mid 的对应见 CommentSection.resolveMentions。 */
    val mentions: List<CommentMention>,
    /**
     * 正文里被服务端标成链接的那几段,key 是正文里的**字面文本**(`av170001`、`BV1xx411c7mD`、
     * 或者一整条 https 链接)。空 map 表示这条评论里没有可落地的链接。
     */
    val links: Map<String, CommentLink>,
    val pictureUrls: List<String>,
    val subReplyCount: Int,
    val previewReplies: List<CommentItem>, // 展开前先用它垫着,展开后由 loadSubReplies 的结果替换
)

/** 一个被 @ 到的人。[uname] 是**当前**昵称,不一定等于正文里那串字。 */
data class CommentMention(val mid: Long, val uname: String)

/**
 * 正文里的一段链接。
 *
 * [url] 是一条**普通的 https 站内地址**,不是 `bilibili://` schema,也不是自定义的路由串:
 * 全应用的站内落地只有 `ui/BilbyLink.kt` 的 `destinationOf` 一个入口(通知、专栏正文、
 * 分享进来的链接都走它),这里造一个它认得的地址,认不出来的自然交给浏览器。
 * 不在这一层判断"能不能打开",那是落地那一侧的事。
 */
data class CommentLink(
    /** 显示出来的字,取接口给的标题;视频链接就是视频标题。 */
    val title: String,
    val url: String,
)
// 接口另给一个 `prefix_icon`(标题前那枚小图标的地址),这里不带 —— 渲染用的是本地矢量,
// 理由见 CommentSection 里那处注释。要改成拉接口那张图的话,字段名记在 notes §1.4a。

data class CommentPage(
    val topComment: CommentItem?,
    val items: List<CommentItem>,
    val nextCursor: CommentCursor?,
    val hasMore: Boolean,
    /** 服务端给的评论总数。0 表示这条路径没返回(未登录分支的游标结构里没有总数)。 */
    val total: Int = 0,
)

data class SubReplyPage(
    val items: List<CommentItem>,
    val nextPage: Int?,
    val hasMore: Boolean,
    /** 这一楼的根评论。评论详情页用它;楼中楼展开用不到。 */
    val root: CommentItem? = null,
    /** 这一楼一共多少条回复,取自分页的 count。 */
    val total: Int = 0,
)

/** 视频稿件评论区(notes §1.1)。是各方法 `type` 的默认值,不再是唯一值。 */
const val VIDEO_COMMENT_TYPE = 1

/**
 * 评论区完整读写(DESIGN 2.3)。
 *
 * **无状态**:不持有 oid,也不持有 `type`,两者每次调用显式传入。这个仓库在 `AppContainer`
 * 里是单例,同时给视频页、动态详情页和 `agent/BiliTools.kt` 用,把类型绑在实例上就等于每种
 * 内容各要一份。`type` 的取值也不由客户端推导 —— 动态那侧是服务端在 `basic.comment_type`
 * 里直接给的,见 notes/dynamic-cards.md。
 */
class CommentRepository(
    private val client: BiliClient,
    private val settings: SettingsStore,
) {

    /**
     * @param type 评论区所属的内容类型。**由调用方传,不是构造参数**:这个仓库在
     *   `AppContainer` 里是单例,同时给视频页、动态页和 `agent/BiliTools.kt` 用,
     *   绑在实例上就等于每种类型各要一份。
     *
     *   取值不由客户端推导 —— 动态那侧是服务端在 `basic.comment_type` 里直接给的,
     *   见 notes/dynamic-cards.md。
     */
    suspend fun loadMainPage(
        oid: Long,
        sort: CommentSort,
        cursor: CommentCursor? = null,
        type: Int = VIDEO_COMMENT_TYPE,
    ): BiliResult<CommentPage> {
        val loggedIn = settings.credentials.first().isLoggedIn
        // cursor 类型与当前登录态不匹配时(比如翻页途中登录态发生变化)直接当作首页处理,
        // 不做游标类型转换——两种分页方式本就不可换算。
        return if (loggedIn) {
            loadLoggedInPage(oid, sort, (cursor as? CommentCursor.Page)?.pn ?: 1, type)
        } else {
            loadAnonymousPage(oid, sort, (cursor as? CommentCursor.Offset)?.nextOffset ?: "", type)
        }
    }

    private suspend fun loadAnonymousPage(
        oid: Long,
        sort: CommentSort,
        offset: String,
        type: Int,
    ): BiliResult<CommentPage> {
        val params = mapOf(
            "oid" to oid.toString(),
            "type" to type.toString(),
            "mode" to (sort.ordinal0 + 2).toString(), // 2=时间 3=热度(notes §1.1/§1.5)
            "pagination_str" to """{"offset":"${offset.escapeForJsonString()}"}""",
        )
        // 未登录分支强制不带 cookie、不签 wbi(notes §1.1),BiliClient 默认行为已满足,不需要特殊处理。
        return client.getData<ReplyMainResponseDto>(MAIN_URL_ANON, params).map { dto ->
            val uploaderMid = dto.upper?.mid ?: 0L
            val nextOffset = dto.cursor?.paginationReply?.nextOffset
            val validNextOffset = nextOffset?.takeIf { dto.cursor.isEnd == false && it.isNotEmpty() }
            val hasMore = validNextOffset != null
            CommentPage(
                topComment = dto.top?.pick()?.toCommentItem(uploaderMid),
                items = dto.replies.orEmpty().map { it.toCommentItem(uploaderMid) },
                nextCursor = validNextOffset?.let { CommentCursor.Offset(it) },
                hasMore = hasMore,
                total = dto.cursor?.allCount ?: 0,
            )
        }
    }

    private suspend fun loadLoggedInPage(
        oid: Long,
        sort: CommentSort,
        pn: Int,
        type: Int,
    ): BiliResult<CommentPage> {
        val params = mapOf(
            "oid" to oid.toString(),
            "type" to type.toString(),
            "sort" to sort.ordinal0.toString(), // 直传,不加偏移(notes §1.5)
            "pn" to pn.toString(),
            "ps" to "20",
        )
        return client.getData<ReplyMainResponseDto>(MAIN_URL_LOGGED, params).map { dto ->
            val uploaderMid = dto.upper?.mid ?: 0L
            val page = dto.page
            val hasMore = page != null && page.num * page.size < page.count
            CommentPage(
                topComment = dto.top?.pick()?.toCommentItem(uploaderMid),
                items = dto.replies.orEmpty().map { it.toCommentItem(uploaderMid) },
                nextCursor = if (hasMore) CommentCursor.Page(pn + 1) else null,
                hasMore = hasMore,
                total = page?.count ?: 0,
            )
        }
    }

    /** 楼中楼,登录/未登录通用,纯页码分页(notes §1.3)。`sort` 服务端写死为 1,不受用户排序设置影响。 */
    suspend fun loadSubReplies(
        oid: Long,
        rootRpid: Long,
        page: Int = 1,
        type: Int = VIDEO_COMMENT_TYPE,
    ): BiliResult<SubReplyPage> {
        val credentials = settings.credentials.first()
        val params = buildMap {
            put("oid", oid.toString())
            put("type", type.toString())
            put("root", rootRpid.toString())
            put("pn", page.toString())
            put("sort", "1")
            if (credentials.isLoggedIn) put("csrf", credentials.biliJct) // query 参数,不是表单字段
        }
        return client.getData<ReplyReplyResponseDto>(SUBREPLY_URL, params).map { dto ->
            val uploaderMid = dto.upper?.mid ?: 0L
            val p = dto.page
            val hasMore = p != null && p.num * p.size < p.count
            SubReplyPage(
                items = dto.replies.orEmpty().map { it.toCommentItem(uploaderMid, rootOverride = rootRpid) },
                nextPage = if (hasMore) page + 1 else null,
                hasMore = hasMore,
                root = dto.root?.toCommentItem(uploaderMid),
                total = p?.count ?: 0,
            )
        }
    }

    /**
     * 发评论,`replyTo` 为空即发主楼一级评论,非空即回复该楼(notes §1.7)。
     *
     * **回复楼中楼里的某一条时,"回复 @某某 :"由这里拼进正文。** 服务端不记录回复对象:
     * `parent` 只用于挂树,取出来的条目里没有任何字段说明它冲着谁,所有客户端读到的
     * 那一截都是发送方自己写进 message 的字面文本(PiliPlus 同样在
     * `lib/pages/video/reply_new/view.dart:400` 拼这一串)。不拼的话,这条回复在官方
     * 客户端和网页端也一样看不出在跟谁说话。见 notes §1.7。
     */
    suspend fun postComment(
        oid: Long,
        message: String,
        replyTo: CommentItem? = null,
        type: Int = VIDEO_COMMENT_TYPE,
    ): BiliResult<CommentItem?> {
        val form = buildMap {
            put("type", type.toString())
            put("oid", oid.toString())
            replyTo?.let {
                put("root", it.rootRpid.toString())
                put("parent", it.rpid.toString())
            }
            put("message", replyTo.prefixReplyTarget(message))
        }
        return client.postForm<ReplyAddResponseDto>(ADD_URL, form).map { dto ->
            dto.reply?.takeIf {
                it.rpid != 0L &&
                    it.member.uname.isNotBlank() &&
                    (it.content.message.isNotBlank() || !it.content.pictures.isNullOrEmpty())
            }?.toCommentItem(
                uploaderMid = 0L,
                rootOverride = replyTo?.rootRpid,
            )?.let { item ->
                if (item.ctimeEpochSeconds <= 0L) {
                    item.copy(ctimeEpochSeconds = System.currentTimeMillis() / 1000L)
                } else {
                    item
                }
            }
        }
    }

    /**
     * 回复对象是楼中楼里的一条(`rootRpid != rpid`)时给正文加前缀,回复主楼时不加 ——
     * 主楼那一条就排在这组回复的上面,读者看得见挂在谁下面。
     *
     * 前后两个空格与冒号照抄站上的既有形态,**不带进 `at_name_to_mid`**:那份名单是给
     * 用户显式 @ 出来的人用的,自动前缀里的名字不进去,于是它渲染出来是普通文字而不是
     * 一个指向对方的链接 —— 官方客户端拼出来的也是这样。
     */
    private fun CommentItem?.prefixReplyTarget(message: String): String =
        if (this != null && rootRpid != rpid) " 回复 @$uname : $message" else message

    /** 只允许删自己的评论,UI 层已经按 mid 过滤入口,这里不重复校验——服务端本身也会拒绝越权删除。 */
    suspend fun deleteComment(oid: Long, rpid: Long, type: Int = VIDEO_COMMENT_TYPE): BiliResult<Unit> {
        val form = mapOf("type" to type.toString(), "oid" to oid.toString(), "rpid" to rpid.toString())
        return client.postAction(DEL_URL, form)
    }

    suspend fun likeComment(oid: Long, rpid: Long, like: Boolean, type: Int = VIDEO_COMMENT_TYPE): BiliResult<Unit> {
        val form = mapOf(
            "type" to type.toString(),
            "oid" to oid.toString(),
            "rpid" to rpid.toString(),
            "action" to if (like) "1" else "0",
        )
        return client.postAction(LIKE_URL, form)
    }

    /**
     * `root`/`rpid` 语义:主楼的 root=0,此时把自己的 rpid 当 rootRpid 用(请求楼中楼要用这个值)。
     * 楼中楼回复(`x/v2/reply/reply` 返回的条目)root 非 0,直接用服务端给的 root,
     * `rootOverride` 是防御性兜底,服务端字段异常时退回调用方已知的 rootRpid。
     */
    private fun ReplyItemDto.toCommentItem(uploaderMid: Long, rootOverride: Long? = null): CommentItem {
        val myMid = member.mid.toLongOrNull() ?: mid
        return CommentItem(
            rpid = rpid,
            rootRpid = root.takeIf { it != 0L } ?: rootOverride ?: rpid,
            parentRpid = parent,
            mid = myMid,
            uname = member.uname.decodeHtmlEntities(),
            avatarUrl = member.avatar.toHttpsUrl(),
            isUploader = uploaderMid != 0L && myMid == uploaderMid,
            // reply_control 和 content 是兄弟字段,层级已用真实响应确认(见 CommentDto.kt);
            // 能不能拿到 location 这个 key 取决于登录态,未登录抓包里 11 分钟内的新评论也没有它。
            // 接口给的是整句「IP属地：广东」,只留地区名,前缀由界面文案给,英文界面才不露中文。
            ipRegion = replyControl?.location.orEmpty()
                .removePrefix("IP属地：").removePrefix("IP属地:").trim(),
            level = member.levelInfo.currentLevel,
            isSeniorMember = member.isSeniorMember != 0,
            ctimeEpochSeconds = ctime,
            likeCount = like,
            liked = action == 1,
            // 登录态的 `x/v2/reply` 把正文 HTML 转义了(未登录的 `x/v2/reply/main` 没有),
            // 见 decodeHtmlEntities。表情占位符和 @ 的匹配都在解码后的文本上做,所以解码要
            // 发生在这里而不是渲染时。
            message = content.message.decodeHtmlEntities(),
            emotes = content.emote?.mapValues { (_, e) ->
                listOf(e.webpUrl, e.gifUrl, e.url).firstOrNull(String::isNotBlank).orEmpty().toHttpsUrl()
            }.orEmpty(),
            mentions = content.members.mapNotNull { member ->
                member.mid.toLongOrNull()?.takeIf { it != 0L }
                    ?.let { CommentMention(it, member.uname.decodeHtmlEntities()) }
            },
            links = content.jumpUrl
                .mapNotNull { (text, dto) -> dto.toCommentLink(text)?.let { text to it } }
                .toMap(),
            pictureUrls = content.pictures?.map { it.imgSrc.toHttpsUrl() }.orEmpty(),
            // rcount 而不是 count:后者含已删除/不可见的回复,按它算出来的"还有 N 条"点开是
            // 空的(见 ReplyItemDto.rcount)。
            subReplyCount = rcount,
            previewReplies = replies.orEmpty().map { it.toCommentItem(uploaderMid, rootOverride = root) },
        )
    }

    /**
     * 一条 `jump_url` 变成能落地的链接,认不出去处就返回 null 让正文照原样显示。
     *
     * **热词整类丢掉。** `extra.is_word_search` 为真的那些是服务端把正文里任意一个词标成
     * 站内搜索入口(`bilibili://search?keyword=…`),抽样到的 28 条全是这一类。染成可点色
     * 之后一屏评论里到处是链接,而点过去只是拿这个词搜一遍 —— 那几个字本来就能选中复制。
     *
     * **认路认 `click_report`,不认 key 那串字。** 同一条视频在正文里可能写成 `av170001`
     * 也可能写成 `BV1xx411c7mD`,而两者的 `click_report` 都是同一个 aid。见 notes §1.4a。
     */
    private fun ReplyJumpUrlDto.toCommentLink(text: String): CommentLink? {
        if (extra?.isWordSearch == true) return null
        val target = when {
            clickReport.isNotEmpty() && clickReport.all(Char::isDigit) ->
                "$SITE_HOST/video/av$clickReport"

            // 专栏笔记的 click_report 是 `{"cvid":123,...}`。这一支照 PiliPlus 的 addUrl
            // (`isCv = clickReport.startsWith('{"cvid')`),本轮抽样没抓到实例,notes §1.4a
            // 里标着 UNSURE —— 取不出数字就当认不出来,不猜一个可能打不开的去处。
            clickReport.startsWith(CVID_PREFIX) ->
                CVID_PATTERN.find(clickReport)?.groupValues?.get(1)?.let { "$SITE_HOST/read/cv$it" }

            // 正文里粘的是一整条链接时,key 本身就是地址。
            text.startsWith("http://") || text.startsWith("https://") -> text

            else -> null
        }
        // 标题为空就没有可显示的字。退回原样,让正文里那串 URL 保持可读,而不是渲染成一个空链接。
        return target?.takeIf { title.isNotEmpty() }?.let { CommentLink(title = title, url = it) }
    }

    private fun String.escapeForJsonString(): String = replace("\\", "\\\\").replace("\"", "\\\"")

    private companion object {
        /**
         * 站内链接落地用的站点地址。**不是 [BiliConstants.WEB_HOST]** —— 那个是 api 域名,
         * 拼出来的 `https://api.bilibili.com/video/av2` 虽然也能被 `BilbyLink` 认出来
         * (它按 `.bilibili.com` 后缀匹配),但那是个不存在的页面地址,交给浏览器兜底时会 404。
         */
        const val SITE_HOST = "https://www.bilibili.com"

        // 写成转义串而不是 raw string:`"""{"cvid"""` 那种写法要数引号才看得出边界在哪。
        const val CVID_PREFIX = "{\"cvid"

        // 前导引号不进模式,同样是为了不写出 `""""cvid...` 这种四连引号开头的 raw string。
        val CVID_PATTERN = Regex("""cvid"\s*:\s*(\d+)""")

        const val MAIN_URL_ANON = "${BiliConstants.WEB_HOST}/x/v2/reply/main"
        const val MAIN_URL_LOGGED = "${BiliConstants.WEB_HOST}/x/v2/reply"
        const val SUBREPLY_URL = "${BiliConstants.WEB_HOST}/x/v2/reply/reply"
        const val ADD_URL = "${BiliConstants.WEB_HOST}/x/v2/reply/add"
        const val DEL_URL = "${BiliConstants.WEB_HOST}/x/v2/reply/del"
        const val LIKE_URL = "${BiliConstants.WEB_HOST}/x/v2/reply/action"
    }
}
