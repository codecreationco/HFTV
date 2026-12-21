@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package com.hftv.tv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.tv.material3.FilterChip
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.hftv.tv.HftvApp
import com.hftv.tv.data.BaseItem
import com.hftv.tv.data.Library
import com.hftv.tv.data.ShelfSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private data class SortOption(val label: String, val sortBy: String, val order: String)

private val SORTS = listOf(
    SortOption("الأحدث", "DateCreated,SortName", "Descending"),
    SortOption("الاسم", "SortName", "Ascending"),
    SortOption("السنة", "ProductionYear,SortName", "Descending"),
)

class LibraryState {
    val items = mutableStateListOf<BaseItem>()
    /** Title key → position in [items]: the whole-library view merges 4K copies into their 1080p entry. */
    val index = HashMap<String, Int>()
    var fetched = 0
    var total by mutableIntStateOf(-1)
    var sort by mutableIntStateOf(0)
    var error by mutableStateOf<String?>(null)
    val lock = Mutex()
}

@Composable
fun LibraryScreen(screen: Screen.Library) {
    val entry = LocalEntry.current
    val emby = HftvApp.instance.emby
    val st = rememberInEntry("lib") { LibraryState() }
    var menu by remember { mutableStateOf<BaseItem?>(null) }
    menu?.let { ItemMenu(it, inResume = false) { menu = null } }
    val grid = rememberInEntry("grid") { LazyGridState() }
    val types = when (screen.collectionType) {
        "movies" -> "Movie"
        "tvshows" -> "Series"
        "boxsets" -> "BoxSet"
        else -> null
    }

    suspend fun loadMore() = st.lock.withLock {
        if (st.total >= 0 && st.fetched >= st.total) return@withLock
        val sort = SORTS[st.sort]
        try {
            val res = emby.items(screen.parentId, types, sort.sortBy, sort.order, st.fetched, 120, screen.recursive, screen.genres)
            st.fetched += res.Items.size
            if (res.Items.isEmpty()) st.fetched = res.TotalRecordCount
            // A genre of every library together: Asian series have their own list.
            val shown = if (screen.parentId == null && types == "Series") HftvApp.instance.shelves.withoutAsian(res.Items) else res.Items
            for (item in shown) {
                val k = Library.dedupeKey(item)
                val at = st.index[k]
                when {
                    at == null -> { st.index[k] = st.items.size; st.items.add(item) }
                    Library.is4K(st.items[at]) && !Library.is4K(item) -> st.items[at] = item
                }
            }
            st.total = res.TotalRecordCount
            st.error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            st.error = e.message
        }
    }

    // Initial page, and the next page whenever the user nears the end of what is loaded.
    LaunchedEffect(st.sort) {
        if (st.items.isEmpty()) loadMore()
        entry.ensureFocus(st.items.map { "lib:${it.Id}" } + SORTS.indices.map { "sort:$it" })
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .collect { last ->
                // A part can add nothing (all of it left out): then the next is read at once.
                while (last > st.items.size - 30 && st.fetched < st.total && st.error == null) loadMore()
            }
    }

    TitleGrid(
        screen.title, st.total.takeIf { it >= 0 && screen.parentId != null }, grid,
        sorts = if (screen.recursive) SORTS.map { it.label } else emptyList(), sort = st.sort,
        onSort = { i -> st.items.clear(); st.index.clear(); st.fetched = 0; st.total = -1; st.sort = i },
        items = st.items, error = st.error, loading = st.total < 0 && st.error == null,
        morePending = st.fetched < st.total && st.error == null, onMenu = { menu = it },
    )
}

/** What a whole row can be put in order by. */
private enum class RowOrder(val label: String) { Own("الافتراضي"), Rating("التقييم"), Year("السنة"), Name("الاسم") }

private class RowState(first: RowOrder) {
    var all: List<BaseItem>? = null
    var order by mutableStateOf(first)
    /** The titles in the chosen order: put in order once, so nothing moves under the user. */
    var shown by mutableStateOf<List<BaseItem>?>(null)
    var failed by mutableStateOf(false)

    fun arrange() {
        val list = all ?: return
        val rated = { i: BaseItem -> ratingOf(i) }
        shown = when (order) {
            RowOrder.Own -> list
            RowOrder.Rating -> list.sortedByDescending(rated)
            RowOrder.Year -> list.sortedWith(compareByDescending<BaseItem> { it.ProductionYear ?: 0 }.thenByDescending(rated))
            RowOrder.Name -> java.text.Collator.getInstance(java.util.Locale("ar")).let { c -> list.sortedWith { a, b -> c.compare(a.Name, b.Name) } }
        }
    }
}

/** "عرض الكل" of a row that is not simply a genre: all of its titles, not only the few the row has room for. */
@Composable
fun RowScreen(spec: ShelfSpec) {
    val entry = LocalEntry.current
    val orders = RowOrder.entries.filter { it != RowOrder.Own || !spec.restByRating }
    val st = rememberInEntry("row") { RowState(orders.first()) }
    val grid = rememberInEntry("grid") { LazyGridState() }
    var menu by remember { mutableStateOf<BaseItem?>(null) }
    menu?.let { ItemMenu(it, inResume = false) { menu = null } }

    LaunchedEffect(Unit) {
        while (st.all == null) {
            st.all = spec.everything()
            st.failed = st.all == null
            if (st.failed) delay(5_000)
        }
        if (st.shown == null) st.arrange()
        entry.ensureFocus(st.shown.orEmpty().filterNot { it.isHiddenNow() }.map { "lib:${it.Id}" } + orders.indices.map { "sort:$it" })
    }

    TitleGrid(
        spec.title, st.shown?.count { !it.isHiddenNow() }, grid,
        sorts = orders.map { it.label }, sort = orders.indexOf(st.order),
        onSort = { i -> st.order = orders[i]; st.arrange(); grid.requestScrollToItem(0) },
        items = st.shown.orEmpty(), error = if (st.failed) "السيرفر ما رد، جاري المحاولة مرة ثانية…" else null,
        loading = st.shown == null && !st.failed, onMenu = { menu = it },
    )
}

@Composable
private fun TitleGrid(
    title: String, count: Int?, grid: LazyGridState, sorts: List<String>, sort: Int, onSort: (Int) -> Unit,
    items: List<BaseItem>, error: String?, loading: Boolean = false, morePending: Boolean = false, onMenu: (BaseItem) -> Unit,
) {
    val nav = LocalNav.current
    val pulse = if (loading) rememberPulse() else null
    LazyVerticalGrid(
        columns = GridCells.Fixed(6),
        state = grid,
        contentPadding = PaddingValues(horizontal = ScreenPadH, vertical = ScreenPadV),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = "header", span = { GridItemSpan(maxLineSpan) }) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                if (count != null) Text("$count", color = Muted)
                sorts.forEachIndexed { i, label ->
                    FilterChip(
                        selected = sort == i,
                        onClick = { if (sort != i) onSort(i) },
                        modifier = Modifier.focusKey("sort:$i"),
                    ) { Text(label) }
                }
            }
        }
        if (error != null) item(key = "error", span = { GridItemSpan(maxLineSpan) }) { Text(error, color = MaterialTheme.colorScheme.error) }
        if (loading) items(18, key = { "wait:$it" }) { PosterPlaceholder(pulse!!, width = null) }
        // Titles the user hid stay out here too; only search finds them.
        itemsIndexed(items.filterNot { it.isHiddenNow() }, key = { _, it -> it.Id }) { _, item ->
            PosterCard(item, "lib:${item.Id}", { openItem(nav, item) }, width = null, meta = true, onLongClick = { onMenu(item) })
        }
        if (morePending) items(6, key = { "next:$it" }) { PosterPlaceholder(rememberPulse(), width = null) }
        if (!loading && error == null && items.none { !it.isHiddenNow() }) {
            item(span = { GridItemSpan(maxLineSpan) }) { Text("ما فيه عناوين هني", color = Soft) }
        }
    }
}
