package com.hftv.tv.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.hftv.tv.HftvApp
import com.hftv.tv.data.BaseItem
import com.hftv.tv.data.Catalog
import com.hftv.tv.data.CatalogEntry
import com.hftv.tv.data.Search
import com.hftv.tv.data.SearchFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.util.Locale

/** The letters of the on-screen keyboard, seven to a row. */
private enum class Keys(val label: String, val rows: List<String>, val rtl: Boolean) {
    Arabic("عربي", listOf("ابتثجحخ", "دذرزسشص", "ضطظعغفق", "كلمنهوي", "ةىءئؤأإ"), true),
    English("ABC", listOf("abcdefg", "hijklmn", "opqrstu", "vwxyz'&"), false),
    Digits("123", listOf("1234567", "890-:.!"), false),
}

/** [filter]: null for a search by name only. */
data class Query(val text: String, val filter: SearchFilter?)

/** Titles of a custom search read from the server at a time. */
private const val PART = 60

class SearchState {
    var text by mutableStateOf("")
    var results by mutableStateOf<List<BaseItem>>(emptyList())
    /** Custom search; it runs on the list kept on the box, not on the server. */
    var filter by mutableStateOf(SearchFilter())
    /** Everything custom search found; [results] holds as much of it as was looked at. */
    var found by mutableStateOf<List<CatalogEntry>>(emptyList())
    var read by mutableIntStateOf(0)
    /** What the results on screen answer: coming back from a title's page must not start over. */
    var answered by mutableStateOf<Query?>(null)
    /** Set when the choices were opened: their answer takes the remote to the first result. */
    var jump = false
    var failed by mutableStateOf(false)
    /** New for every answer, so it starts from the top; scrolling the old one while its titles change crashes. */
    var grid by mutableStateOf(LazyGridState())
}

/** The full items of these entries, in the same order. */
private suspend fun itemsOf(e: List<CatalogEntry>): List<BaseItem> {
    val byId = HftvApp.instance.emby.shelfByIds(e.map { it.id.toString() }).associateBy { it.Id }
    return e.mapNotNull { byId[it.id.toString()] }
}

/** Search by name, and custom search: the keyboard on one side, the titles appear on the other while typing. */
@Composable
fun SearchScreen() {
    val nav = LocalNav.current
    val entry = LocalEntry.current
    val st = rememberInEntry("search") { SearchState() }
    val prefs = LocalContext.current.getSharedPreferences("search", 0)
    var keys by remember {
        mutableStateOf(Keys.entries.firstOrNull { it.name == prefs.getString("keys", null) } ?: Keys.English)
    }
    var typing by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<BaseItem?>(null) }
    menu?.let { ItemMenu(it, inResume = false) { menu = null } }
    if (typing) SystemKeyboard(st) { typing = false }

    val term = st.text.trim()
    val catalog = HftvApp.instance.catalog
    val filter = st.filter.takeIf { it.count > 0 }
    val ready = filter == null || catalog.state == Catalog.State.Ready
    val query = Query(term, filter)
    LaunchedEffect(query, ready) {
        if (query == st.answered) {
            st.jump = false
            return@LaunchedEffect
        }
        st.failed = false
        if (!ready || (filter == null && term.length < 2)) {
            if (ready) st.jump = false
            st.results = emptyList()
            st.found = emptyList()
            st.answered = null
            return@LaunchedEffect
        }
        delay(if (st.jump) 0 else 400)
        while (true) {
            try {
                // Arabic, Turkish and kids libraries, and what the user hid, are all here: they asked by name.
                val hits = if (filter != null) runFilter(filter, term) else emptyList()
                val items = if (filter != null) itemsOf(hits.take(PART)) else Search.run(HftvApp.instance.emby, term)
                st.grid = LazyGridState()
                st.results = items
                st.found = hits
                st.read = minOf(PART, hits.size)
                st.answered = query
                st.failed = false
                if (st.jump) {
                    st.jump = false
                    items.firstOrNull()?.let { entry.pendingFocus = "res:${it.Id}" }
                }
                return@LaunchedEffect
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                st.failed = true
                delay(4000)
            }
        }
    }
    // Custom search can find thousands: the next part is read when the end of the list comes near.
    LaunchedEffect(st.grid, st.found) {
        val (grid, found) = st.grid to st.found
        snapshotFlow {
            val last = grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            if (last > st.results.size - 25) st.read else found.size
        }.collect { from ->
            if (from >= found.size) return@collect
            val part = found.subList(from, minOf(from + PART, found.size))
            var more: List<BaseItem>? = null
            while (more == null) more = try { itemsOf(part) } catch (e: CancellationException) { throw e } catch (e: Exception) { delay(4000); null }
            // Another search may have answered meanwhile.
            if (st.found !== found) return@collect
            st.results = st.results + more
            st.read = from + part.size
        }
    }
    LaunchedEffect(Unit) { if (st.filter.count > 0) catalog.prepare(now = true) }
    LaunchedEffect(Unit) { entry.ensureFocus(listOf("key:${keys.rows[0][0]}") + st.results.map { "res:${it.Id}" } + listOf("key:ime", "key:custom", "key:order")) }

    Row(
        Modifier.fillMaxSize().padding(horizontal = ScreenPadH),
        horizontalArrangement = Arrangement.spacedBy(26.dp),
    ) {
        Column(Modifier.width(286.dp).padding(top = ScreenPadV), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(
                Modifier.fillMaxWidth().height(40.dp).border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                SearchGlyph(Soft)
                Text(
                    st.text.ifEmpty { "اسم الفلم أو المسلسل" }, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.StartEllipsis,
                    color = if (st.text.isEmpty()) Faint else Ink, fontWeight = FontWeight.Medium,
                    style = TextStyle(textDirection = TextDirection.Content), modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(4.dp))
            CompositionLocalProvider(LocalLayoutDirection provides if (keys.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                for (row in keys.rows) KeyRow {
                    for (c in row) key(c) { Key("$c", "key:$c") { st.text += c } }
                }
            }
            KeyRow {
                Key("مسافة", "key:space", 2f) { if (st.text.isNotEmpty() && !st.text.endsWith(" ")) st.text += " " }
                Key("حذف حرف", "key:back", 2f) { st.text = st.text.dropLast(1) }
                Key("مسح الكل", "key:clear", 2f) { st.text = "" }
            }
            KeyRow {
                for (k in Keys.entries) Key(k.label, "key:${k.name}", selected = k == keys) {
                    keys = k
                    if (k != Keys.Digits) prefs.edit().putString("keys", k.name).apply()
                }
            }
            KeyRow { Key("كيبورد التلفزيون أو الصوت", "key:ime") { typing = true } }
            KeyRow {
                Key(if (filter == null) "بحث مخصص" else "بحث مخصص · ${filter.count}", "key:custom", 2f, selected = filter != null) {
                    st.jump = true
                    nav.push(Screen.Filter(st))
                }
                if (filter != null) Key("امسح", "key:nofilter") {
                    st.filter = SearchFilter(order = filter.order)
                    entry.pendingFocus = "key:custom"
                }
            }
            if (filter != null) KeyRow {
                val orders = SearchFilter.Order.entries
                Key("الترتيب: ${filter.order.label}", "key:order") {
                    st.filter = filter.copy(order = orders[(filter.order.ordinal + 1) % orders.size])
                }
            }
        }

        Box(Modifier.weight(1f).fillMaxHeight()) {
            val note = when {
                st.failed -> "السيرفر ما رد، أجرّب مرة ثانية…"
                filter != null && catalog.state == Catalog.State.Failed -> "ما قدرت أجهّز قائمة المكتبة"
                !ready -> "أجهّز قائمة المكتبة والتقييمات، أول مرة تاخذ شوي… ${catalog.percent}%"
                filter == null && term.length < 2 -> "اكتب حرفين أو أكثر، والنتايج تطلع هني"
                st.answered == null && st.results.isEmpty() -> "جاري البحث…"
                st.answered == query && st.results.isEmpty() -> "ما لقيت شي"
                else -> null
            }
            val waiting = !st.failed && catalog.state.let { ready || it != Catalog.State.Failed } &&
                (filter != null || term.length >= 2) && (st.answered != query || !ready)
            val pulse = if (waiting) rememberPulse() else null
            if (note != null && !waiting && (st.results.isEmpty() || st.failed)) {
                Text(note, color = Soft, fontSize = 13.sp, modifier = Modifier.align(Alignment.Center))
            } else key(st.grid) { LazyVerticalGrid(
                columns = GridCells.Fixed(5),
                state = st.grid,
                contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = ScreenPadV + 6.dp, bottom = 40.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (waiting && !ready && note != null) item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(note, color = Soft, fontSize = 12.sp)
                }
                if (!waiting && st.found.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }, key = "count") {
                    Text("${"%,d".format(Locale.US, st.found.size)} نتيجة", fontSize = 12.sp, color = Soft)
                }
                if (!waiting) items(st.results, key = { it.Id }) { item ->
                    PosterCard(item, "res:${item.Id}", { openItem(nav, item) }, width = null, meta = true, onLongClick = { menu = item })
                }
                if (pulse != null) items(15, key = { "pending:$it" }) { PosterPlaceholder(pulse, null) }
                else if (st.read < st.found.size) items(5, key = { "next:$it" }) { PosterPlaceholder(rememberPulse(), null) }
            } }
        }
    }
}

@Composable
private fun KeyRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp), content = content)
}

@Composable
private fun RowScope.Key(label: String, id: String, weight: Float = 1f, selected: Boolean = false, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.weight(weight).height(36.dp).focusKey(id),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.White.copy(alpha = if (selected) 0.22f else 0.08f), contentColor = Ink,
            focusedContainerColor = Ink, focusedContentColor = OnInk,
        ),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(label, fontSize = if (label.length == 1) 15.sp else 11.5.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

/** The box's own keyboard, which can also listen (microphone) and take text typed on a phone. */
@Composable
private fun SystemKeyboard(st: SearchState, onClose: () -> Unit) {
    val field = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    Dialog(onDismissRequest = onClose) {
        Box(Modifier.width(420.dp).background(Base, RoundedCornerShape(16.dp)).padding(18.dp)) {
            OutlinedTextField(
                value = st.text, onValueChange = { st.text = it }, singleLine = true,
                textStyle = TextStyle(color = Ink, fontFamily = Plex, fontSize = 16.sp, textAlign = TextAlign.Start, textDirection = TextDirection.Content),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onClose() }),
                modifier = Modifier.fillMaxWidth().focusRequester(field),
            )
        }
        LaunchedEffect(Unit) {
            delay(60)
            runCatching { field.requestFocus() }
            keyboard?.show()
        }
    }
}

/** A magnifying glass, drawn so it keeps the weight of the text beside it. */
@Composable
fun SearchGlyph(color: Color = LocalContentColor.current) {
    Canvas(Modifier.size(12.dp)) {
        val w = 1.6.dp.toPx()
        val r = size.width * 0.36f
        val c = Offset(r + w / 2, r + w / 2)
        drawCircle(color, r, c, style = Stroke(w))
        drawLine(color, c + Offset(r * 0.72f, r * 0.72f), Offset(size.width - w / 2, size.height - w / 2), w, StrokeCap.Round)
    }
}
