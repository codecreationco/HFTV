@file:OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)

package com.hftv.tv.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.hftv.tv.HftvApp
import com.hftv.tv.data.BaseItem
import com.hftv.tv.data.EmbyException
import com.hftv.tv.data.Library
import com.hftv.tv.data.MoreLink
import com.hftv.tv.data.Page
import com.hftv.tv.data.ShelfSpec
import com.hftv.tv.data.votesLabel
import com.hftv.tv.data.isContainer
import com.hftv.tv.data.mixRow
import com.hftv.tv.data.positionTicks
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class HomeState {
    var resume by mutableStateOf<List<BaseItem>>(emptyList())
    var nextUp by mutableStateOf<List<BaseItem>>(emptyList())
    var specs by mutableStateOf<List<ShelfSpec>>(emptyList())
    /** Row key → its titles, ranked; filled as each row finishes loading. */
    val shelves = mutableStateMapOf<String, List<BaseItem>>()
    /** Rows the server never answered for: they give up their place until the page is opened again. */
    val missing = mutableStateMapOf<String, Boolean>()
    /** Only the first shelves and the next two near the viewport are requested. */
    var mineIds: Set<String> = emptySet()
    var waitingIds: Set<String> = emptySet()
    var topReady by mutableStateOf(false)
    private val loading = HashSet<String>()
    var loaded by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var reload by mutableIntStateOf(0)

    /** The focused title, described in the strip at the bottom. */
    var focused by mutableStateOf<BaseItem?>(null)
    var currentRow by mutableStateOf("")

    /**
     * Fills the rows that are not filled yet. Runs in the app's own scope: opening a title or starting
     * to watch must not cut the loading short. A row the server did not answer for is tried again.
     */
    fun fillRows(scope: CoroutineScope, through: Int = 3) {
        for (spec in specs.take(through)) {
            if (spec.key in shelves || spec.key in missing || !loading.add(spec.key)) continue
            scope.launch {
                try {
                    for (wait in longArrayOf(0, 5_000, 20_000, 60_000)) {
                        delay(wait)
                        val ranked = spec.fill()
                        if (ranked != null) {
                            val mixed = if (spec.ordered) ranked else mixRow(ranked)
                            // Only move duplicates when a row arrives. A late neighbour must not move focus.
                            val front = specs.takeWhile { it.key != spec.key }.flatMap { shelves[it.key].orEmpty().take(ROW_FRONT) }
                                .map(Library::dedupeKey).toSet()
                            val (again, fresh) = mixed.partition { Library.dedupeKey(it) in front }
                            shelves[spec.key] = if (spec.ordered) mixed else fresh + again
                            break
                        }
                    }
                    if (spec.key !in shelves) missing[spec.key] = true
                } finally {
                    loading.remove(spec.key)
                }
            }
        }
    }
}

/** Where a click on a browse card goes when there is nothing to continue: the title's page. */
fun openItem(nav: Navigator, item: BaseItem) {
    when {
        item.isContainer -> nav.push(Screen.Library(item.Id, item.Name, item.CollectionType, recursive = false))
        item.Type == "Episode" && item.SeriesId != null -> nav.push(Screen.Details(item.SeriesId))
        else -> nav.push(Screen.Details(item.Id))
    }
}

/**
 * One press to keep watching: a started movie resumes, a started series plays its next episode.
 * Anything new opens its page, so the user can look before starting.
 */
fun openOrContinue(nav: Navigator, item: BaseItem, nextUp: List<BaseItem>, scope: CoroutineScope) {
    val app = HftvApp.instance
    if (app.versions.isOtherCopy(item)) return openItem(nav, item)
    val u = item.UserData
    app.shelves.jumpTo[item.Id]?.let { return nav.push(Screen.Player(it, 0)) }
    when {
        // A single episode on a list (a special): play it.
        item.Type == "Episode" -> nav.push(Screen.Player(item.Id))
        item.Type == "Movie" && item.positionTicks > 0 && u?.Played != true -> nav.push(Screen.Player(item.Id))
        item.Type == "Series" && (u?.PlayedPercentage ?: 0.0) > 0.0 && u?.Played != true -> {
            val known = nextUp.firstOrNull { it.SeriesId == item.Id }
            if (known != null) nav.push(Screen.Player(known.Id))
            else scope.launch {
                val ep = runCatching { app.emby.nextUp(1, item.Id).firstOrNull() }.getOrNull()
                if (ep != null) nav.push(Screen.Player(ep.Id)) else openItem(nav, item)
            }
        }
        else -> openItem(nav, item)
    }
}

private class HomeRow(
    val key: String, val title: String, val items: List<BaseItem>, val landscape: Boolean,
    /** Where "عرض الكل" at the end of the row goes; null: everything is already on screen. */
    val more: MoreLink? = null, val rest: ShelfSpec? = null,
    /** Still loading: placeholders stand where its titles will be. */
    val loading: Boolean = false,
) {
    val hasMore get() = more != null || rest != null
}

/** Titles per row on screen. */
private const val ROW_SIZE = 30

/** The first cards of a row: a title shown there is pushed back in the rows below it. */
private const val ROW_FRONT = 10

// Vertical layout, in dp on a 960×540 TV canvas: a thin bar on top, rows, a one-line strip at the bottom.
private val RowsTop = 58.dp
private val StripHeight = 34.dp

/** Home, Movies, Series and Anime: rows of posters with their names, nothing heavy on top. */
@Composable
fun HomeScreen(page: Page = Page.Home) {
    val nav = LocalNav.current
    val entry = LocalEntry.current
    val app = HftvApp.instance
    val st = rememberInEntry("home") { HomeState() }
    val column = rememberInEntry("column") { LazyListState() }

    // Our ratings and the list behind custom search: made in the background, after the page itself.
    LaunchedEffect(Unit) { app.catalog.prepare() }

    // Runs every time the page comes back on screen: refresh what changes while watching.
    LaunchedEffect(st.reload) {
        try {
            coroutineScope {
                if (page == Page.Home) {
                    val sync = launch { app.versions.sync() }
                    val resume = async { app.emby.resume() }
                    val next = async { app.emby.nextUp() }
                    // Titles stopped early, which the server forgot: the app kept where.
                    val own = async {
                        app.lists.load()
                        runCatching { app.emby.resumeByIds(app.lists.stopped()) }.getOrDefault(emptyList())
                            .filter { (it.UserData?.PlaybackPositionTicks ?: 0L) == 0L && it.UserData?.Played != true }
                    }
                    launch {
                        val current = resume.await()
                        val following = next.await()
                        val early = own.await()
                        sync.join()
                        val combined = app.versions.filterMine(Library.dedupe(early + current + following))
                        // Latest stopped first; titles the app never saw stopped keep the server's order, after them.
                        st.resume = combined.withIndex()
                            .sortedWith(compareByDescending<IndexedValue<BaseItem>> { app.lists.lastStop(it.value) }.thenBy { it.index })
                            .map { it.value }
                            .distinctBy { it.SeriesId ?: it.Id }
                        st.nextUp = st.resume.filter { it.Type == "Episode" }
                        st.topReady = true
                    }
                }
                if (!st.loaded || page == Page.Lists) {
                    app.lists.load()
                    if (!st.loaded) st.specs = app.shelves.specs(page)
                    if (page == Page.Lists) {
                        if (st.mineIds != app.lists.mine.keys) st.shelves.remove("h:mine")
                        if (st.waitingIds != app.lists.waiting.keys) st.shelves.remove("h:news")
                        st.mineIds = app.lists.mine.keys.toSet()
                        st.waitingIds = app.lists.waiting.keys.toSet()
                    }
                    st.loaded = true
                }
                st.missing.clear()
                st.fillRows(app.appScope, if (page == Page.Home) 4 else 3)
            }
            st.error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: EmbyException) {
            st.topReady = true
            if (e.code == 401) {
                app.session.clear()
                nav.reset(Screen.Login)
            } else {
                st.error = e.message
                delay(8_000)
                st.reload++
            }
        } catch (e: Exception) {
            st.topReady = true
            st.error = if (e is java.io.IOException) "تعذّر الاتصال بالسيرفر: ${e.message}" else "صار خطأ بالبرنامج: ${e.message}"
            delay(8_000)
            st.reload++
        }
    }

    // Built only when the data changes, never on a focus move, so the rows don't redraw while browsing.
    val rows by remember {
        derivedStateOf {
            val resume = st.resume.filterNot { it.isHiddenNow() || it.isDismissedNow() }
            buildList {
                if (page == Page.Home && !st.topReady)
                    add(HomeRow("resume", "أكمل المشاهدة", emptyList(), landscape = true, loading = true))
                else if (resume.isNotEmpty()) add(HomeRow("resume", "أكمل المشاهدة", resume, landscape = true))
                if (!st.loaded) repeat(3) {
                    val trend = page == Page.Home && it == 0
                    add(HomeRow(if (trend) "h:trend" else "wait:$it", if (trend) "ترند المسلسلات" else " ",
                        emptyList(), landscape = false, loading = true))
                }
                for (spec in st.specs) {
                    val ranked = st.shelves[spec.key]?.filterNot { it.isHiddenNow() }
                    if (ranked?.isEmpty() == true || st.missing[spec.key] == true) continue
                    if (ranked == null) {
                        if (!spec.maybeEmpty) add(HomeRow(spec.key, spec.title, emptyList(), landscape = false, loading = true))
                        continue
                    }
                    val shown = ranked.take(ROW_SIZE)
                    add(HomeRow(spec.key, spec.title, shown, landscape = false, more = spec.more,
                        rest = spec.takeIf { it.more == null }))
                }
            }
        }
    }

    LaunchedEffect(rows, st.loaded) {
        val focusKeys = buildList {
            rows.forEach { r ->
                r.items.forEach { add("${r.key}:${it.Id}") }
                if (r.hasMore) { add("${r.key}:more"); add("${r.key}:all") }
                if (r.key == "h:picks") add("h:picks:mix")
            }
            // While the rows load, the tab that was just opened keeps the focus.
            add("nav:${page.name.lowercase()}")
            addAll(listOf("nav:home", "nav:lists", "nav:series", "nav:movies", "nav:anime", "nav:search", "nav:account"))
        }
        if (entry.lastFocused != null && entry.lastFocused !in focusKeys && entry.pendingFocus == null)
            entry.pendingFocus = focusKeys.first()
        else entry.ensureFocus(focusKeys)
    }

    val move = remember { LastMove() }
    Box(Modifier.fillMaxSize().onPreviewKeyEvent {
        if (it.type == KeyEventType.KeyDown) move.down = it.key == Key.DirectionDown
        false
    }) {
        TopNav(nav, page)
        if (st.error == null || rows.any { !it.loading }) Rows(rows, st, column, nav, move)
        LaunchedEffect(rows, st.loaded) {
            if (!st.loaded) return@LaunchedEffect
            androidx.compose.runtime.snapshotFlow { column.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
                .collect { last ->
                    val visible = rows.take(last + 1).map { it.key }
                    val end = st.specs.indexOfLast { it.key in visible }
                    if (end >= 0) st.fillRows(app.appScope, end + 3)
                }
        }
        if (rows.isEmpty() && st.loaded && st.error == null) {
            Text(if (page == Page.Lists) "ما عندك عناوين بالقوائم للحين" else "ما لقيت عناوين، جرّب مرة ثانية",
                color = Soft, modifier = Modifier.align(Alignment.Center))
        }
        InfoStrip(st)
        st.error?.let {
            Text(it, color = Color(0xFFFFB4AB), fontSize = 12.sp, modifier = Modifier.align(Alignment.Center).padding(ScreenPadH))
        }
    }
}

@Composable
private fun BoxScope.TopNav(nav: Navigator, page: Page) {
    val name = HftvApp.instance.session.current?.userName.orEmpty()
    Row(
        Modifier.align(Alignment.TopStart).fillMaxWidth().padding(horizontal = ScreenPadH - 12.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Wordmark(80.dp, Modifier.padding(start = 12.dp, end = 16.dp))
        // Movies, Series and Anime sit on top of Home: going home is going back, switching between them replaces.
        fun go(to: Page) {
            when {
                to == page -> Unit
                to == Page.Home -> nav.pop()
                page == Page.Home -> nav.push(Screen.Browse(to))
                else -> nav.replace(Screen.Browse(to))
            }
        }
        NavItem("الرئيسية", "nav:home", selected = page == Page.Home) { go(Page.Home) }
        NavItem("قوائمي", "nav:lists", selected = page == Page.Lists) { go(Page.Lists) }
        NavItem("أفلام", "nav:movies", selected = page == Page.Movies) { go(Page.Movies) }
        NavItem("مسلسلات", "nav:series", selected = page == Page.Series) { go(Page.Series) }
        NavItem("أنمي", "nav:anime", selected = page == Page.Anime) { go(Page.Anime) }
        NavItem("بحث", "nav:search", glyph = true) { nav.push(Screen.Search) }
        Spacer(Modifier.weight(1f))
        Surface(
            onClick = { nav.push(Screen.Account) },
            modifier = Modifier.size(28.dp).focusKey("nav:account"),
            shape = ClickableSurfaceDefaults.shape(CircleShape),
            colors = ClickableSurfaceDefaults.colors(
                containerColor = Color.White.copy(alpha = 0.12f), contentColor = Ink,
                focusedContainerColor = Ink, focusedContentColor = OnInk,
            ),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(name.take(1).uppercase(), fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun NavItem(label: String, key: String, selected: Boolean = false, glyph: Boolean = false, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.focusKey(key),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(50)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent, contentColor = if (selected) Ink else Faint,
            focusedContainerColor = Color.White.copy(alpha = 0.14f), focusedContentColor = Ink,
        ),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (glyph) SearchGlyph()
                Text(label, fontSize = 13.sp, fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal)
            }
            Box(
                Modifier.padding(top = 3.dp).size(24.dp, 2.dp)
                    .background(if (selected) Signal else Color.Transparent)
            )
        }
    }
}

/** One line about the focused title: what it is, and why it is suggested. */
@Composable
private fun BoxScope.InfoStrip(st: HomeState) {
    val item = st.focused ?: run {
        if (!st.loaded || !st.topReady && st.specs.any { it.key == "h:fresh" }) {
            BoneBlock(Modifier.align(Alignment.BottomStart).padding(ScreenPadH, 12.dp).size(250.dp, 9.dp), rememberPulse())
        }
        return
    }
    val reason = HftvApp.instance.shelves.reasons[item.Id]
    val meta = buildList {
        if (item.Type == "Episode") add("${episodeTag(item)} · ${item.Name}")
        if (item.Genres.isNotEmpty()) add(item.Genres.take(3).joinToString("، "))
        if (item.Type == "Series") item.ChildCount?.let { add(if (it == 1) "موسم واحد" else "$it مواسم") }
        item.ProductionYear?.let { add(it.toString()) }
        shownRating(item)?.let { rating ->
            val votes = HftvApp.instance.catalog.entry(item.SeriesId ?: item.Id)?.votes ?: 0
            add(if (votes > 0) "\u2066$rating (${votesLabel(votes)} votes)\u2069" else rating)
        }
    }
    Row(
        Modifier.align(Alignment.BottomStart).fillMaxWidth().height(StripHeight)
            .background(Color(0xFF101925)).padding(horizontal = ScreenPadH),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            item.SeriesName ?: item.Name, fontSize = 13.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 205.dp),
        )
        Text(meta.joinToString("  ·  "), fontSize = 11.5.sp, color = Soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (reason != null) {
            Text(
                reason, fontSize = 11.5.sp, color = Ink, maxLines = 1,
                modifier = Modifier.widthIn(max = 220.dp).background(Color.White.copy(alpha = 0.1f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
        if (st.currentRow == "resume") Text("OK  متابعة    ·    ضغط مطوّل للتفاصيل", fontSize = 11.sp, color = Soft)
    }
}

/** Rounded button: ivory when it is the main action, frosted otherwise; any focused button turns ivory. */
@Composable
fun Pill(label: String, key: String, primary: Boolean = false, play: Boolean = false, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.height(34.dp).focusKey(key),
        shape = ButtonDefaults.shape(RoundedCornerShape(50)),
        scale = ButtonDefaults.scale(focusedScale = 1.06f),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
        colors = ButtonDefaults.colors(
            containerColor = if (primary) Ink.copy(alpha = 0.92f) else Color.White.copy(alpha = 0.12f),
            contentColor = if (primary) OnInk else Ink,
            focusedContainerColor = Ink, focusedContentColor = OnInk,
        ),
    ) {
        if (play) {
            PlayGlyph()
            Spacer(Modifier.width(8.dp))
        }
        Text(label, fontSize = 12.5.sp, fontWeight = if (primary) FontWeight.Medium else FontWeight.Normal)
    }
}

/** ▶ drawn rather than taken from a font, so it always points the same way and has the same weight. */
@Composable
fun PlayGlyph(color: Color = androidx.tv.material3.LocalContentColor.current) {
    Canvas(Modifier.size(9.dp, 10.dp)) {
        val p = Path().apply {
            moveTo(0f, 0f); lineTo(size.width, size.height / 2); lineTo(0f, size.height); close()
        }
        drawPath(p, color)
    }
}

/** Faint cards that breathe slowly while a row loads. The remote passes over them. */
@Composable
private fun PlaceholderRow(landscape: Boolean, ranked: Boolean) {
    val pulse = rememberPulse()
    LazyRow(
        contentPadding = PaddingValues(horizontal = ScreenPadH, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        userScrollEnabled = false,
        modifier = Modifier.fillMaxWidth(),
    ) {
        items(if (landscape) 4 else 10) {
            when {
                landscape -> TicketSkeleton(pulse)
                ranked -> Box(Modifier.width(122.dp)) { BoneBlock(Modifier.size(90.dp, 135.dp), pulse) }
                else -> PosterPlaceholder(pulse, 110.dp)
            }
        }
    }
}

@Composable
private fun BoxScope.Rows(rows: List<HomeRow>, st: HomeState, column: LazyListState, nav: Navigator, move: LastMove) {
    val defaultSpec = LocalBringIntoViewSpec.current
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf<Pair<BaseItem, Boolean>?>(null) }
    menu?.let { (item, inResume) -> ItemMenu(item, inResume) { menu = null } }
    // The column never scrolls by itself when focus moves; it slides the focused row (title included)
    // to the top of the rows area, so moving down always shows, and rows above slide out of view.
    val still = remember {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
        }
    }
    LaunchedEffect(st.currentRow) {
        val i = rows.indexOfFirst { it.key == st.currentRow }
        if (i >= 0 && (column.firstVisibleItemIndex != i || column.firstVisibleItemScrollOffset != 0)) column.animateScrollToItem(i)
    }
    // A row that comes in above the others must not end up out of view above them.
    LaunchedEffect(rows) {
        val i = rows.indexOfFirst { it.key == st.currentRow }.coerceAtLeast(0)
        if (column.firstVisibleItemIndex != i) column.scrollToItem(i)
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides still) {
        LazyColumn(
            state = column,
            contentPadding = PaddingValues(bottom = 360.dp),
            modifier = Modifier.fillMaxSize().padding(top = RowsTop, bottom = StripHeight).clipToBounds(),
        ) {
            items(rows, key = { it.key }) { row ->
                CompositionLocalProvider(LocalBringIntoViewSpec provides defaultSpec) {
                    val showAll: () -> Unit = {
                        val m = row.more
                        if (m == null) row.rest?.let { nav.push(Screen.Row(it)) }
                        else scope.launch {
                            val lib = m.library?.let { runCatching { HftvApp.instance.shelves.libraryId(it) }.getOrNull() }
                            nav.push(Screen.Library(lib, m.title, m.collectionType, genres = m.genres))
                        }
                    }
                    val state = rememberInEntry("row:${row.key}") { LazyListState() }
                    val allButton = remember { FocusRequester() }
                    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                        Row(Modifier.fillMaxWidth().height(24.dp).padding(horizontal = ScreenPadH),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                            PlayGlyph(Signal)
                            if (row.title.isBlank()) BoneBlock(Modifier.size(140.dp, 11.dp), rememberPulse())
                            else Text(row.title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Ink,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 600.dp))
                            Spacer(Modifier.weight(1f))
                            if (row.landscape && !row.loading) {
                                val n = row.items.indexOfFirst { it.Id == st.focused?.Id }.coerceAtLeast(0) + 1
                                Text("\u2066$n  /  ${row.items.size}\u2069", fontSize = 11.sp, color = Soft)
                            }
                            if (row.key == "h:picks" && !row.loading) {
                                RowAction("بدّلها", "h:picks:mix", move) {
                                    st.shelves[row.key] = st.shelves[row.key].orEmpty().shuffled()
                                    scope.launch { state.scrollToItem(0) }
                                }
                            }
                            if (row.hasMore) RowAction("عرض الكل", "${row.key}:all", move, Modifier.focusRequester(allButton), showAll)
                        }
                        if (row.loading) PlaceholderRow(row.landscape, row.key == "h:trend")
                        else LazyRow(
                            state = state,
                            contentPadding = PaddingValues(horizontal = ScreenPadH, vertical = 9.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            // "Up" from any card reaches the row's own button, however far along the row it is.
                            modifier = Modifier.fillMaxWidth().onPreviewKeyEvent {
                                (row.hasMore && it.type == KeyEventType.KeyDown && it.key == Key.DirectionUp)
                                    .also { up -> if (up) allButton.requestFocus() }
                            }.focusRestorer(),
                        ) {
                            itemsIndexed(row.items, key = { _, it -> it.Id }) { index, item ->
                                val key = "${row.key}:${item.Id}"
                                val focus = { st.focused = item; st.currentRow = row.key }
                                if (row.landscape) {
                                    // Continue watching: one press plays from where it stopped.
                                    TicketCard(item, key, { nav.push(Screen.Player(item.Id)) },
                                        onLongClick = { menu = item to true }, onFocus = focus)
                                } else if (row.key == "h:trend") {
                                    RankedCard(item, index + 1, key, { openOrContinue(nav, item, st.nextUp, scope) },
                                        onLongClick = { menu = item to false }, onFocus = focus)
                                } else {
                                    PosterCard(
                                        item, key, { openOrContinue(nav, item, st.nextUp, scope) },
                                        width = 110.dp, onLongClick = { menu = item to false }, onFocus = focus, meta = true,
                                        badge = when {
                                            row.key == "h:marvel" -> {
                                                val watched = item.UserData?.Played == true ||
                                                    HftvApp.instance.shelves.reasons[item.Id]?.contains("✓ شفته") == true
                                                "${index + 1}" + if (watched) "  ✓ شفته" else ""
                                            }
                                            ":recent:" in row.key -> HftvApp.instance.catalog.entry(item.Id)?.votes?.let { "${votesLabel(it)} votes" }
                                            else -> null
                                        },
                                    )
                                }
                            }
                            if (row.hasMore) {
                                item(key = "${row.key}:more") {
                                    MoreCard("${row.key}:more", "عرض الكل", width = if (row.key == "h:trend") 90.dp else 110.dp,
                                        onFocus = { st.currentRow = row.key }, onClick = showAll)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Whether the last key was "down". Not state: it is only read while the focus looks for its next place. */
private class LastMove { var down = false }

@Composable
private fun RowAction(label: String, key: String, move: LastMove, modifier: Modifier = Modifier, action: () -> Unit) {
    Surface(
        onClick = action, modifier = modifier.focusProperties { canFocus = !move.down }.focusKey(key),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(50)),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, contentColor = Soft,
            focusedContainerColor = Signal, focusedContentColor = OnInk),
    ) { Text(label, fontSize = 11.sp, lineHeight = 15.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)) }
}
