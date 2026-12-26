package dev.bilby.api.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `GET x/web-interface/archive/relation` 的响应体(data 节点)。这个接口不在
 * notes/playurl.md 或 notes/comment-toview-history.md 覆盖范围内,字段依据
 * bilibili-API-collect 的 video/action.md(公开文档,非 PiliPlus 源码读证)。
 * UNSURE: 未经真机抓包核实,响应里另有 dislike/attention/follow 等已废弃字段,
 * 这里只取用得到的三个,其余靠 ignoreUnknownKeys 吃掉。
 */
@Serializable
data class ArchiveRelationDto(
    val like: Boolean = false,
    /** 已投币数量,0/1/2。 */
    val coin: Int = 0,
    val favorite: Boolean = false,
)

/**
 * `POST x/web-interface/archive/like/triple` 的响应体(data 节点)。
 *
 * 三个布尔是**逐项回执**,不是"请求成功了没有":硬币不够时 `coin` 回 false 而信封的
 * code 仍是 0。字段照 PiliPlus 的 `models_new/triple/ugc_triple.dart`。
 */
@Serializable
data class TripleDto(
    val like: Boolean = false,
    val coin: Boolean = false,
    val fav: Boolean = false,
    /** 这一下投进去几枚。 */
    val multiply: Int = 0,
)

/**
 * `GET x/v3/fav/folder/created/list-all` 的响应体(data 节点)。同样不在两份笔记范围内,
 * 字段依据 bilibili-API-collect 的 fav/list.md。
 */
@Serializable
data class FavFolderListDto(val count: Int = 0, val list: List<FavFolderDto> = emptyList())

/**
 * `GET x/v3/fav/folder/created/list` 的 data 节点:分页,每项带封面与简介。list-all 不带封面,
 * 这是两者的分工,见 notes/fav.md §1。没有收藏夹时 `list` 是 null。
 */
@Serializable
data class FavFolderPageDto(
    val count: Int = 0,
    val list: List<FavFolderDto>? = null,
    @SerialName("has_more") val hasMore: Boolean = false,
)

/**
 * `GET x/v3/fav/folder/info`、created/list 的每一项、resource/list 的 `info` 都是这个形状,
 * 见 notes/fav.md。
 */
@Serializable
data class FavFolderDto(
    val id: Long = 0L,
    val title: String = "",
    /** list-all 不保证带简介,folder/info 才一定有。取值的差别见 notes/fav.md。 */
    val intro: String = "",
    /** list-all 不给;created/list 与 folder/info 给。可能是空串,调用方按没有封面处理。 */
    val cover: String = "",
    /** 位域:默认夹与公开性都在里面。判据在 `data/FavFolderDetail`,不要在调用点裸写位运算。 */
    val attr: Int = 0,
    /**
     * 只有请求带了 rid 时服务端才会填这个字段(1=已收藏在此夹,0=未收藏);
     * 不带 rid 时该字段缺省为 0,不能当作"未收藏"的证据——getDefaultFavFolderId
     * 就是不带 rid 调用的,不读这个字段。
     */
    @SerialName("fav_state") val favState: Int = 0,
    @SerialName("media_count") val mediaCount: Int = 0,
)

/**
 * `GET x/v3/fav/folder/collected/list` 的 data 节点：订阅的合集与收藏的他人收藏夹。
 */
@Serializable
data class CollectedSeasonPageDto(
    val count: Int = 0,
    val list: List<CollectedSeasonDto>? = null,
    @SerialName("has_more") val hasMore: Boolean = false,
)

@Serializable
data class CollectedSeasonDto(
    val id: Long = 0L,
    val fid: Long = 0L,
    val mid: Long = 0L,
    val attr: Int = 0,
    val title: String = "",
    val cover: String = "",
    val upper: FavUpperDto = FavUpperDto(),
    val intro: String = "",
    @SerialName("media_count") val mediaCount: Int = 0,
    /** 21 为合集（season），11 为收藏的他人收藏夹（folder）。 */
    val type: Int = 21,
    /** 1 表示已失效。 */
    val state: Int = 0,
)
