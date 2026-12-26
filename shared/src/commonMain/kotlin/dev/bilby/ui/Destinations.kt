package dev.bilby.ui

import androidx.navigation3.runtime.NavKey
import androidx.savedstate.serialization.SavedStateConfiguration
import dev.bilby.data.QueueContext
import dev.bilby.ui.settings.SettingsSection
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclassesOfSealed
import java.util.UUID

/**
 * Nav3 的 backstack 就是一个 SnapshotStateList<NavKey>,没有独立的图定义。
 *
 * DESIGN 2 节写的是"五个界面加登录"。[Followings] 与 [FavFolderContents] 是之后加的两个,加之前
 * 按 1.1 的机制表逐条对过:两者的内容都来自用户自己的选择(关注了谁、收藏了什么),都是有限
 * 集合、都不排序不推荐,不落在四个机制的任何一条上。**新增第三个之前照样先回去对一遍。**
 */
@Serializable
sealed interface Destination : NavKey

/**
 * backstack 存进 saved state 时按它序列化。Android 上 Nav3 能反射找到每个目的地的序列化器,
 * 其余平台不能,要显式登记;登记的是整个 [Destination] 密封族,新增目的地不用回来改这里。
 */
@OptIn(ExperimentalSerializationApi::class)
val DestinationSavedState = SavedStateConfiguration {
    serializersModule = SerializersModule {
        polymorphic(NavKey::class) { subclassesOfSealed<Destination>() }
    }
}

@Serializable
data object Home : Destination

@Serializable
data object Search : Destination

/**
 * 一个关键词的普通搜索结果页,入口是播放页简介里的标签。按 1.1 的机制表对过:关键词来自
 * 用户点的那枚标签,结果就是搜索 tab 普通模式对同一个词给出的那一份,不多不少,排序与
 * 翻页也同一套。压栈而不是跳搜索 tab:返回要回到那条视频,而搜索 tab 在根部,跳过去等于
 * 把整条栈弹掉。
 */
@Serializable
data class SearchResult(val keyword: String) : Destination

@Serializable
data object ToView : Destination

/**
 * **身份只有 bvid,没有 cid。** 放到哪一 P 是播放层在装载时解析出来的内部状态(见
 * `player/LoadResolver.kt`)。写进路由的话它会跟着页面一起被复原:转屏之后又执行一遍,
 * 把服务端记着的那一 P 顶回用户几分钟前点的那一行。缓存列表指名的那一 P 走
 * [dev.bilby.player.PartRequest],一次性,取完即弃。
 *
 * @param listening 直接以听视频的状态打开。**听视频仍然只有播放页一个宿主** ——
 *   空间页的「听这位 UP 的投稿」靠这个参数进来,而不是自己再承载一份听视频界面。
 *   它是目的地身份的一部分(以什么状态打开这个视频),不是可变标志位。
 */
@Serializable
data class Video(
    val bvid: String,
    val listening: Boolean = false,
    /** 点开这条视频时用户眼前的那份列表,队列就是它。见 [QueueContext]。 */
    val context: QueueContext = QueueContext.Affiliation,
    /**
     * 这一页在队列栈里的帧 id(docs/queue-redesign.md 决定 3)。**每次压栈都是新的一帧**,
     * 同一条视频从别处再点开一次也是:栈里的每一页各自记着自己的队列。它也让 key 全栈唯一,
     * [pushUnique] 对视频页因此总是压栈。
     *
     * **由压栈的那一处分配([withNewFrame]),不在构造时生成。** 解析一条链接得到的是"要去哪",
     * 还不是栈上的一页;构造时现生成的话,同一个目的地构造两次就不相等了。
     */
    val frame: String = "",
) : Destination

/** 压栈前给视频页分配帧 id。已经有的(恢复出来的)原样留着。 */
fun NavKey.withNewFrame(): NavKey =
    if (this is Video && frame.isEmpty()) copy(frame = UUID.randomUUID().toString()) else this

/**
 * 设置页。它不是产品面的第六个界面,是必要的杂物间(DESIGN 2 节)——
 * 所以入口在动态页顶栏的图标,不占底部导航的一格:底部三格是"我要去哪",设置不是目的地。
 */
@Serializable
data object Settings : Destination

/**
 * 设置的一个二级页面。**八页共用这一个 key**,差别只有 [section] —— 它们没有各自的参数,
 * 拆成八个 NavKey 只会让 `MainActivity` 多七条长得一样的 entry。
 *
 * Nav3 按 key 分组 ViewModel 和 saveable 槽,而这里 `section` 参与 equals,所以两页各存各的
 * 滚动位置,同一页压两次仍然由 `pushUnique` 挡住。
 */
@Serializable
data class SettingsPage(val section: SettingsSection) : Destination

@Serializable
data class Space(val mid: Long) : Destination

/**
 * 关注列表。入口在动态页顶上那排"最常访问"的右侧 —— 那排只放得下几个人,
 * 而"我到底关注了谁"是个正当问题,不该只能去官方端看。
 */
@Serializable
data object Followings : Destination

/** 稍后再看的列表本身。第三屏改成入口页之后,它从 tab 里搬到这里。 */
@Serializable
data object ToViewList : Destination

/**
 * 一个收藏夹的内容。收藏夹与稍后再看在产品上是同一类东西:用户自己挑好的有限存货
 * (DESIGN 1.2 否决点心盒时给的正是这个理由),所以两者并排在第三屏。
 *
 * @param title 只管顶栏的第一帧;内容接口回来之后顶栏换成它给的名字(可能在别处改过)。
 */
@Serializable
data class FavFolderContents(
    val mediaId: Long,
    val title: String,
    /** 是否本人自建收藏夹。收藏的他人收藏夹为只读，隐藏编辑/清理失效/删除入口。 */
    val editable: Boolean = true,
) : Destination

/**
 * 收藏夹列表。按 1.1 的机制表对过:内容全是用户自己建的夹子,有限、不排序、不推荐,
 * 与 [ToViewList] 同一栏。它同时是新建、改名、删除收藏夹的落点。
 */
@Serializable
data object FavFolders : Destination

/** 订阅的合集与收藏的他人收藏夹列表。 */
@Serializable
data object CollectedSeasons : Destination

/**
 * 一个合集/系列的目录。按 1.1 的机制表对过:内容是用户自己点开的那一个合集,有限、不排序、
 * 不推荐、滚到底就没了,和 [FavFolderContents]、[LiveRoom] 落在同一栏。
 *
 * **它曾经是空间页里的一个状态**(`SpaceCollectionsTabState.detail`),不是独立目的地。那样
 * 有两处走不通:一是播放页的队列来源就是某个合集,而"进入这个合集"没有目的地可去;二是
 * 空间页在栈里出现第二次时(从播放页点 UP 头像),Nav3 按 NavKey 分组 ViewModel,同一个
 * `Space(mid)` 拿到的是同一个实例,于是那个还开着的目录被当成新页面画了出来。
 *
 * @param name 目录还没拉回来时顶栏就要有标题,和 [FavFolderContents] 带 title 同一个理由。
 * @param isSeason true=合集(season),false=系列(series)。两者的目录是两个接口
 *   (notes 1.4.2 节),取哪个由它决定,所以是身份的一部分。
 */
@Serializable
data class CollectionContents(
    val mid: Long,
    val id: Long,
    val isSeason: Boolean,
    val name: String,
) : Destination

/**
 * 首页折起来的那一半:图文、转发、直播、专栏、剧集更新(DESIGN 2.1 的"图文/转发折叠为一个
 * 不显眼的入口")。
 *
 * 它和首页是同一条时间序流的两半,数据源、分页方式、有限性都相同,不是新增一个信息流 ——
 * 按 1.1 的机制表逐条对过:不排序、不推荐、翻到底就没了。
 */
@Serializable
data object OtherDynamics : Destination

/**
 * 一篇专栏。按 1.1 的机制表对过:进来的唯一方式是用户点了某条动态里的那一篇,是单个有限
 * 对象,读完就到底,页内不推荐别的文章 —— 和 [Video]、[LiveRoom] 落在同一栏。
 *
 * @param isRead true 时 [id] 是 cv 号(旧版专栏),false 时是 opus id。两种编号都是一串
 *   数字,分不出来,所以由链接/卡片那一侧带过来;取哪条接口由它决定,是身份的一部分
 *   (见 `data/ArticleRepository.kt`)。
 */
@Serializable
data class ArticlePage(val id: String, val isRead: Boolean) : Destination

/**
 * 一条动态本身,带它的评论区。按 1.1 的机制表对过:进来的唯一方式是用户点了某条动态的评论,
 * 是单个有限对象,页内不推荐别的动态 —— 和 [ArticlePage]、[Video] 落在同一栏。
 *
 * @param id 动态的 `id_str`。评论区的 oid 与 type 不在这里 —— 那两个由服务端在
 *   `basic.comment_id_str`/`basic.comment_type` 里给,这一页自己拉一次详情取回来
 *   (见 notes/dynamic-cards.md),不从列表页带过来:带过来的话,列表项缺 `basic` 时的
 *   那条回落几乎不会被走到,坏了也没人知道。
 */
@Serializable
data class DynamicDetail(val id: String) : Destination

/** 历史记录。个人页的三个入口之一,DESIGN 2 节:历史只待在它自己这一页。 */
@Serializable
data object History : Destination

/**
 * 黑名单。内容全部来自用户自己按下的「拉黑」,是有限集合,不排序不推荐 —— 按 1.1 的机制表
 * 对过,和 [ToViewList]、[Followings] 落在同一栏。
 */
@Serializable
data object Blacklist : Destination

/**
 * 已缓存到本地的视频。按 1.1 的机制表对过:内容全部来自用户自己按下的"缓存",是有限集合,
 * 不排序、不推荐、不会在滚动时长出新东西 —— 和 [ToViewList]、[FavFolderContents] 同一栏。
 */
@Serializable
data object Offline : Destination

/**
 * 一个直播间。**入口只有 UP 的空间页** —— 进来是因为用户点了某个他自己选择去看的人,
 * 不是因为有人替他挑了一个。所以没有直播浏览页,也不会有"推荐直播"。
 *
 * 按 DESIGN 1.1 的机制表对过:内容来自用户已有的选择(他访问的这个 UP),是单个有限对象,
 * 不排序、不推荐,和 [Space]、[FavFolderContents] 落在同一栏。
 */
@Serializable
data class LiveRoom(val roomId: Long) : Destination

/**
 * 消息。私信、回复、@、赞、系统通知五格。
 *
 * 按 DESIGN 1.1 的机制表对过:内容全部是**别人对用户自己的东西的回应**,以及用户自己的
 * 会话,不排序、不推荐、不会自己长出新东西。**入口在「我的」页,而且不带任何计数或红点**
 * (1.3):红点把"有新东西"变成一个替用户安排注意力的信号,而这一页是他自己走进来的。
 */
@Serializable
data object Messages : Destination

/**
 * 私信里收起来的「UP 主推送」:最后一条是 UP 主投稿推送的那些会话。从会话列表末尾那一栏进来,
 * 判据见 `WhisperSession.lastIsUpPush`。
 */
@Serializable
data object MessagePushes : Destination

/** 自己账号的硬币收支记录。从「我的」页进来,见 `ui/profile/CoinLogScreen.kt`。 */
@Serializable
data object CoinLog : Destination

/**
 * 一条评论所在的那一楼:根评论与它底下的全部回复,打开时滚到 [targetRpid] 并短暂高亮。
 * 从「回复我的」「@我的」「收到的赞」与带评论定位的站内链接进来,见 `BilbyLink.commentThreadOf`。
 *
 * @param oid 评论区所在内容的 id(视频是 aid,动态是评论区 oid),与 [type] 一起定位评论区。
 * @param targetRpid 要定位的那一条;就是根评论本身时等于 [rootRpid]。
 */
@Serializable
data class CommentThread(
    val oid: Long,
    val type: Int,
    val rootRpid: Long,
    val targetRpid: Long,
    /** 从消息页的通知列表打开:宽窗口下排在列表右栏,见 [Whisper.inListPane]。 */
    val inListPane: Boolean = false,
) : Destination

/**
 * 一个私信会话。
 *
 * 名字随路由带,不在会话页里另查一次:列表那边刚拿到过(`account/v1/user/cards`),
 * 而顶栏要在第一帧就有标题——否则从列表点进来会先闪一个空标题。
 */
@Serializable
data class Whisper(
    val talkerId: Long,
    val talkerName: String,
    val talkerFaceUrl: String,
    /** 对面是系统通知号,没有空间可去。判据见 `WhisperSession.isSystem`。 */
    val isSystem: Boolean,
    /**
     * 从「UP 主推送」进来:会话里几乎只有投稿推送,画成推送列表而不是聊天(见 PushFeedScreen)。
     * 判据与推送页收起会话的那条相同(`WhisperSession.lastIsUpPush`);那一页顶栏进完整对话,
     * 从别处进同一个会话也是聊天,都能回话。
     */
    val upPushes: Boolean = false,
    /**
     * 从会话列表打开(消息页、推送页):宽窗口下排在列表右栏。
     *
     * **记在 key 上,不按栈上的位置判。** 分栏策略(material3 adaptive 的 ListDetailSceneStrategy)
     * 只看栈顶往下连续带分栏标记的条目,不问详情下面是不是列表;从空间页进私信也带详情标记的话,
     * 就成了左栏空着、右栏一段对话。标记因此只给从列表打开的这一种。
     */
    val inListPane: Boolean = false,
) : Destination
