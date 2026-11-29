package dev.bilby.ui.search

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.bilby.data.ContentFilterPrefs
import dev.bilby.data.SearchRepository
import dev.bilby.ui.AdaptiveListContent
import dev.bilby.ui.components.RefreshBox
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/**
 * 标签结果页的 ViewModel:一个关键词、一份 [NormalSearchController]。关键词是路由身份
 * (Destinations.kt 的 SearchResult),不会中途换,所以没有 switchTo —— 换关键词就是
 * 另一个目的地、另一个实例。
 *
 * **不写搜索历史。** 历史是"自己敲过的字"(SearchChatViewModel 那边的判据),点标签
 * 没有敲字这个动作,记进去反而会把五条历史挤掉一条。
 */
class SearchResultViewModel(
    keyword: String,
    searchRepository: SearchRepository,
    contentFilter: Flow<ContentFilterPrefs> = flowOf(ContentFilterPrefs()),
) : ViewModel() {
    private val controller = NormalSearchController(viewModelScope, searchRepository, contentFilter)
    val state: StateFlow<NormalSearchState> = controller.state

    init {
        controller.search(keyword)
    }

    fun loadMore() = controller.loadMore()
    fun onOrderChanged(order: SearchOrder) = controller.onOrderChanged(order)
    fun onDurationChanged(duration: SearchDuration) = controller.onDurationChanged(duration)
    fun onArticleOrderChanged(order: SearchOrder) = controller.onArticleOrderChanged(order)
    fun onPubTimeChanged(pubTime: SearchPubTime) = controller.onPubTimeChanged(pubTime)
    fun onZoneChanged(zone: SearchZone) = controller.onZoneChanged(zone)
    fun onUserOrderChanged(order: SearchUserOrder) = controller.onUserOrderChanged(order)
    fun onTabSelected(tab: SearchTab) = controller.selectTab(tab)
    fun retry() = controller.retry()
}

/**
 * 一个关键词的普通搜索结果,从播放页的标签点进来。结果区与搜索 tab 的普通模式共用
 * [SearchResults];这一页没有输入框 —— 要换词去搜索 tab,这里的词是点进来那枚标签,
 * 顶栏(路由那层的 BilbyTopBar)已经把它当标题写着。
 */
@Composable
fun SearchResultScreen(
    state: NormalSearchState,
    actions: SearchResultActions,
    modifier: Modifier = Modifier,
) {
    AdaptiveListContent(modifier = modifier.fillMaxSize()) { columns ->
        SearchResults(state = state, actions = actions, columns = columns)
    }
}
