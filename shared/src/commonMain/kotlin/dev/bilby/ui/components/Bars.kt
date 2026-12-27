package dev.bilby.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import dev.bilby.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.bilby.resources.*
import dev.bilby.ui.BackHandler
import dev.bilby.ui.CaptionDragHeight
import dev.bilby.ui.LocalWindowCaption
import dev.bilby.ui.rememberCaptionSlot
import dev.bilby.ui.theme.Dimens
import dev.bilby.ui.theme.Spacing
import dev.bilby.ui.theme.tabular
import dev.bilby.ui.windowDragArea

/**
 * 顶栏。M3 的 small app bar:页面标题 + 最多两个动作。
 *
 * 以前每个页面自己拿 `WindowInsets.systemBars` 往内容上贴 padding,四个页面四种写法,
 * 状态栏下的留白各不相同,滚动时内容还会直接压到状态栏文字上。TopAppBar 自带 windowInsets
 * 处理和滚动时的容器色变化,这些不该每页重写一遍。
 *
 * 除了两页之外都用 small 这一档:medium/large flexible 是给"标题本身是内容"的页面用的,
 * 而 Bilby 的页面标题基本都是路牌(「历史记录」「收藏夹」),给它三行高度是浪费首屏。
 * 两个例外走 [BilbyFlexibleTopBar],判据写在那里。
 *
 * @param scrollBehavior 传进来之后内容滚上去时顶栏换一档容器色(M3 app bars 的 on-scroll
 *   fill),顶栏和内容之间才有边界可言。默认 null:调用方还得把同一个 behavior 的
 *   `nestedScrollConnection` 挂到自己那层 `Scaffold` 上,这里给不了,所以只有接好了的页面
 *   才传,没传的照旧是一条不变色的顶栏。
 * @param center 叠在整条顶栏正中的内容(宽屏的搜索框)。TopAppBar 没有这个槽位:标题槽跟在
 *   返回键后面,actions 贴右,两者都居不了中。调用方负责只在宽度够时传,窄屏上它会压住标题。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BilbyTopBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    scrollBehavior: TopAppBarScrollBehavior? = null,
    center: (@Composable () -> Unit)? = null,
    subtitle: String? = null,
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val caption = LocalWindowCaption.current
    caption?.Host()
    val captionSlot = rememberCaptionSlot()
    val splitCenterDrag = caption != null && captionSlot.atTop && center != null
    val splitDrag = remember(caption) {
        object {
            val leftKey = Any()
            val rightKey = Any()
            var titleBounds: Rect = Rect.Zero
            var centerBounds: Rect = Rect.Zero
            var active: Boolean = false

            fun sync() {
                if (caption == null) return
                if (!active || titleBounds.isEmpty || centerBounds.isEmpty) {
                    caption.setDragArea(leftKey, null)
                    caption.setDragArea(rightKey, null)
                    return
                }
                val leftEnd = minOf(titleBounds.right, centerBounds.left)
                val leftRect = if (leftEnd > titleBounds.left) {
                    Rect(titleBounds.left, titleBounds.top, leftEnd, titleBounds.bottom)
                } else {
                    null
                }
                val rightStart = maxOf(titleBounds.left, centerBounds.right)
                val rightRect = if (titleBounds.right > rightStart) {
                    Rect(rightStart, titleBounds.top, titleBounds.right, titleBounds.bottom)
                } else {
                    null
                }
                caption.setDragArea(leftKey, leftRect)
                caption.setDragArea(rightKey, rightRect)
            }
        }
    }
    DisposableEffect(caption, splitDrag, splitCenterDrag) {
        splitDrag.active = splitCenterDrag
        splitDrag.sync()
        onDispose {
            splitDrag.active = false
            splitDrag.sync()
        }
    }
    Box(modifier = modifier.then(captionSlot.modifier)) {
        SmallTopBar(
            title = title,
            subtitle = subtitle,
            onBack = onBack,
            refreshing = refreshing,
            onRefresh = onRefresh,
            scrollBehavior = scrollBehavior,
            dragTitleArea = captionSlot.atTop && center == null,
            onTitleBoundsChanged = if (splitCenterDrag) {
                { bounds ->
                    splitDrag.titleBounds = bounds
                    splitDrag.sync()
                }
            } else {
                null
            },
            actions = {
                actions()
                captionSlot.buttons?.invoke()
            },
        )
        if (center != null) {
            Box(
                modifier = Modifier.matchParentSize().windowInsetsPadding(TopAppBarDefaults.windowInsets),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier.onGloballyPositioned { coordinates ->
                        splitDrag.centerBounds = if (coordinates.isAttached) coordinates.boundsInWindow() else Rect.Zero
                        splitDrag.sync()
                    },
                ) {
                    center()
                }
            }
        }
    }
}

/**
 * 带统一页内搜索态的顶栏：常态为标准 [BilbyTopBar]（在 `actions` 前置带 `Ctrl+F` 提示的搜索按钮）；
 * 展开态切换为紧凑 [TopAppBar] 内嵌自动聚焦的 [SearchField]，支持 `Esc` 与系统返回关闭，
 * 完整保留桌面端窗口控制按钮槽位。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BilbySearchTopBar(
    title: String,
    searching: Boolean,
    query: String,
    placeholder: String,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onOpenSearch: () -> Unit,
    onCloseSearch: () -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    scrollBehavior: TopAppBarScrollBehavior? = null,
    subtitle: String? = null,
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    searchEnabled: Boolean = true,
    focusRequestNonce: Int = 0,
    actions: @Composable RowScope.() -> Unit = {},
) {
    BackHandler(enabled = searching, onBack = onCloseSearch)
    if (!searching) {
        BilbyTopBar(
            title = title,
            modifier = modifier,
            onBack = onBack,
            scrollBehavior = scrollBehavior,
            subtitle = subtitle,
            refreshing = refreshing,
            onRefresh = onRefresh,
            actions = {
                val searchLabel = stringResource(Res.string.fav_search)
                BilbyTooltip(text = searchLabel, shortcut = "Ctrl+F") {
                    IconButton(onClick = onOpenSearch, enabled = searchEnabled) {
                        Icon(Icons.Outlined.Search, contentDescription = searchLabel)
                    }
                }
                actions()
            },
        )
        return
    }

    LocalWindowCaption.current?.Host()
    val captionSlot = rememberCaptionSlot()
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(searching, focusRequestNonce) {
        if (searching) runCatching { focusRequester.requestFocus() }
    }
    TopAppBar(
        modifier = modifier
            .then(captionSlot.modifier)
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                    onCloseSearch()
                    true
                } else {
                    false
                }
            },
        title = {
            SearchField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = placeholder,
                onSearch = onSearch,
                focusRequester = focusRequester,
            )
        },
        navigationIcon = {
            if (onBack != null || onRefresh != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (onBack != null) {
                        val backLabel = stringResource(Res.string.action_back)
                        BilbyTooltip(text = backLabel, shortcut = "Alt+←") {
                            IconButton(onClick = onBack) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = backLabel,
                                )
                            }
                        }
                    }
                    if (onRefresh != null) {
                        TopBarRefreshButton(refreshing = refreshing, onRefresh = onRefresh)
                    }
                }
            }
        },
        actions = {
            val closeLabel = stringResource(Res.string.fav_search_close)
            BilbyTooltip(text = closeLabel, shortcut = "Esc") {
                IconButton(onClick = onCloseSearch) {
                    Icon(Icons.Outlined.Close, contentDescription = closeLabel)
                }
            }
            captionSlot.buttons?.invoke()
        },
        colors = TopAppBarDefaults.topAppBarColors(),
        scrollBehavior = scrollBehavior,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SmallTopBar(
    title: String,
    onBack: (() -> Unit)?,
    scrollBehavior: TopAppBarScrollBehavior?,
    dragTitleArea: Boolean,
    subtitle: String? = null,
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    onTitleBoundsChanged: ((Rect) -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit,
) {
    LaunchedEffect(title) {
        scrollBehavior?.state?.let { state ->
            state.contentOffset = 0f
            state.heightOffset = 0f
        }
    }
    TopAppBar(
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = SmallTopBarDragHeight)
                    .windowDragArea(dragTitleArea)
                    .then(
                        if (onTitleBoundsChanged != null) {
                            Modifier.onGloballyPositioned { coordinates ->
                                onTitleBoundsChanged(
                                    if (coordinates.isAttached) coordinates.boundsInWindow() else Rect.Zero,
                                )
                            }
                        } else {
                            Modifier
                        },
                    ),
            ) {
                if (subtitle == null) {
                    Text(
                        text = title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelMedium.tabular,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
        navigationIcon = {
            if (onBack != null || onRefresh != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (onBack != null) {
                        val backLabel = stringResource(Res.string.action_back)
                        BilbyTooltip(text = backLabel, shortcut = "Alt+←") {
                            IconButton(onClick = onBack) {
                                // AutoMirrored:supportsRtl 开着,RTL 语言下返回箭头必须翻过来。
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = backLabel,
                                )
                            }
                        }
                    }
                    if (onRefresh != null) {
                        TopBarRefreshButton(refreshing = refreshing, onRefresh = onRefresh)
                    }
                }
            }
        },
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(),
        scrollBehavior = scrollBehavior,
    )
}

/**
 * 名字本身就是这一页的内容时用的顶栏:**「我的」和个人空间这两页**。
 *
 * §2.5 那条"只用 small 一档"是按"标题是不是路牌"立的,而这两页的标题不是路牌 ——
 * 顶栏上写的是这个账号/这位 UP 的名字,它是整页在讲的那个东西。展开态给它
 * `headlineMedium`(136dp 高),滚起来收回 64dp 只留一行小标题,让出去的高度归下面的列表。
 *
 * **副标题在收起态也在。** material3 的 `MediumFlexibleTopAppBar` 把同一个 `subtitle`
 * 槽位同时用作 `smallSubtitle`(读 1.5.0-alpha25 的 sources 核实过),所以这里只放得下一行
 * 短字,放不了头像和那排数据 —— 那些留在顶栏下面的第一块内容里。
 *
 * @param windowInsets 默认让开状态栏。根 tab 里那一层 `Scaffold` 已经把顶部 inset padding
 *   过了一遍(见 `MainActivity` 的 `RootTabsContent`),那种调用方要传 `WindowInsets(0)`,
 *   否则状态栏高度会被让开两次。
 */
// Expressive 那一项只为桌面端:CMP 1.12.1 对应的 material3 alpha22 里这个组件还要它,alpha25 已不要。
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun BilbyFlexibleTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    scrollBehavior: TopAppBarScrollBehavior? = null,
    windowInsets: WindowInsets = TopAppBarDefaults.windowInsets,
    actions: @Composable RowScope.() -> Unit = {},
) {
    LocalWindowCaption.current?.Host()
    val captionSlot = rememberCaptionSlot()
    MediumFlexibleTopAppBar(
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = CaptionDragHeight)
                    .windowDragArea(captionSlot.atTop),
            ) {
                Text(
                    text = title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        },
        subtitle = subtitle?.let {
            {
                Text(it, style = LocalTextStyle.current.tabular, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        navigationIcon = {
            if (onBack != null) {
                val backLabel = stringResource(Res.string.action_back)
                BilbyTooltip(text = backLabel, shortcut = "Alt+←") {
                    IconButton(onClick = onBack) {
                        // 同 BilbyTopBar:RTL 下返回箭头必须翻过来。
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = backLabel,
                        )
                    }
                }
            }
        },
        actions = {
            actions()
            captionSlot.buttons?.invoke()
        },
        windowInsets = windowInsets,
        colors = TopAppBarDefaults.topAppBarColors(),
        scrollBehavior = scrollBehavior,
        modifier = modifier.then(captionSlot.modifier),
    )
}

/**
 * 页面内的小节标题(播放队列、找相关)。用 titleSmall 而不是 labelLarge:
 * label 那一档是给控件里的文字用的,拿来当标题会和旁边的按钮文字一样重,分不出层级。
 *
 * @param trailing 小节标题右边的操作(顺序/随机、听视频)。
 * @param onTitleClick 非空时标题本身是个入口(播放队列的标题就是它的来源合集)。**只有标题
 *   那一段可点**,不是整行 —— 行尾那几个图标各有各的动作,把它们盖在一个更大的点击区里,
 *   点偏一点就会跑去开合集。可点时补一个右尖括号:同样一行字,没有这个记号读不出它能点。
 */
@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    onTitleClick: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    // 整行也吃这个下限,不只是下面那个可点分支:否则同一页里可点的小节标题比不可点的高 10dp,
    // 「播放队列」和「找相关」两条并排就对不齐了。
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = Dimens.MinTouchTarget),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val titleStyle = MaterialTheme.typography.titleSmall
        if (onTitleClick == null) {
            Text(
                text = title,
                style = titleStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(vertical = Spacing.Tight),
            )
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                // titleSmall 一行加上下 8dp 只有 38dp 左右,够不到 48dp 的触摸下限。
                // 撑的是点击区,字号和上下留白都没动。
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = Dimens.MinTouchTarget)
                    .clip(MaterialTheme.shapes.small)
                    .clickable(role = Role.Button, onClick = onTitleClick)
                    .padding(vertical = Spacing.Tight),
            ) {
                Text(
                    text = title,
                    style = titleStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    modifier = Modifier.size(Dimens.IconInline),
                )
            }
        }
        trailing()
    }
}

/**
 * 靠右的一个去处:图标 + 文字 + 箭头,整体贴在行尾。
 *
 * **它标的是"去哪儿",不是一条内容。** 这两处原先都是铺满整行的 `ListItem`,于是长得和它们
 * 上下的内容行一模一样 —— 「我的」页的消息入口挤在一堆预览区之间,首页的「其他动态」排在时间序
 * 流里,两个都读起来像列表的一员。缩到行尾之后,它和 [SectionHeader] 右边的「全部」是同一类
 * 东西,一眼分得出这是个出口。
 *
 * **只在 `ProfileScreen` 的消息那一处用**(首页的「关注动态」已经挪进标题行)。别处的入口该不该也换成
 * 这个形态,是逐个判断的事:铺满整行的入口在只有它一个的地方是对的,这里的毛病来自"和邻居撞脸"。
 *
 * **永远不给它红点、未读计数或角标。** 那是 DESIGN 1.3 永不实现清单上的第一条,而这两处正是
 * 它们最容易被加回来的位置 —— 「顺手显示有几条新的」听起来是信息,实际是把一条静态入口变成
 * 催人回来的提醒。
 */
@Composable
fun TrailingEntry(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = Spacing.Tight),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // TextButton 而不是自己拼一个 clickable Row:它自带 48dp 的触控下限和涟漪,
        // 而这个控件本身只有一行字那么高。内容色用它默认的 primary —— 这一行本来就要在一片
        // 内容里被认出来是个出口,压成 onSurfaceVariant 之后它和周围的正文分不开。
        TextButton(onClick = onClick) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(Dimens.IconInline))
            Text(
                text = text,
                // 比 TextButton 默认的 labelLarge 大一档,与列表行的标题同字号:它和那些行
                // 并排,小一号会让它读起来像那些行的附注。
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = Spacing.Tight, end = Spacing.Hair),
            )
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(Dimens.IconInline),
            )
        }
    }
}

/**
 * 不可逆破坏性确认动作（如删除缓存/历史记录、清空列表）的高危实心确认按钮。
 */
@Composable
fun DestructiveConfirmButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
        ),
    ) {
        Text(text)
    }
}

private val SmallTopBarDragHeight = 56.dp
