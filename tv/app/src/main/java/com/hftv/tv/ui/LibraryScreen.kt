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
import kotlinx.coroutines.CancellationException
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
    val nav = LocalNav.current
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
            for (item in res.Items) {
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
            .collect { last -> if (last > st.items.size - 30) loadMore() }
    }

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
                Text(screen.title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                if (st.total >= 0 && screen.parentId != null) Text("${st.total}", color = Muted)
                if (screen.recursive) SORTS.forEachIndexed { i, s ->
                    FilterChip(
                        selected = st.sort == i,
                        onClick = {
                            if (st.sort != i) {
                                st.items.clear(); st.index.clear(); st.fetched = 0; st.total = -1; st.sort = i
                            }
                        },
                        modifier = Modifier.focusKey("sort:$i"),
                    ) { Text(s.label) }
                }
            }
        }
        st.error?.let { err ->
            item(key = "error", span = { GridItemSpan(maxLineSpan) }) { Text(err, color = MaterialTheme.colorScheme.error) }
        }
        // Titles the user hid stay out here too; only search finds them.
        itemsIndexed(st.items.filterNot { it.isHiddenNow() }, key = { _, it -> it.Id }) { _, item ->
            PosterCard(item, "lib:${item.Id}", { openItem(nav, item) }, width = null, meta = true, onLongClick = { menu = item })
        }
    }
}
