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
import androidx.compose.ui.focus.focusRestorer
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
import com.hftv.tv.data.isContainer
import com.hftv.tv.data.mixRow
import com.hftv.tv.data.positionTicks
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
    /** Rows the server is slow with or did not answer for: the rows below show without waiting for them. */
    val late = mutableStateMapOf<String, Boolean>()
    /** Rows the server never answered for: they give up their place until the page is opened again. */
    val missing = mutableStateMapOf<String, Boolean>()
    /** "Continue watching" and "next episode" are here, or are taking too long to wait for. */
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
    fun fillRows(scope: CoroutineScope) {
        for (spec in specs) {
            if (spec.key in shelves || !loading.add(spec.key)) continue
            missing.remove(spec.key)
            scope.launch {
                val slow = launch { delay(10_000); late[spec.key] = true }
                try {
                    for (wait in longArrayOf(0, 5_000, 20_000, 60_000)) {
                        delay(wait)
                        val ranked = spec.fill()
                        if (ranked != null) {
                            shelves[spec.key] = if (spec.ordered) ranked else mixRow(ranked)
                            break
                        }
                        late[spec.key] = true
                    }
                    if (spec.key !in shelves) missing[spec.key] = true
                } finally {
                    slow.cancel()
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
                    launch { app.versions.sync() }
                    val slow = launch { delay(10_000); st.topReady = true }
                    val resume = launch { st.resume = app.versions.filterMine(Library.dedupe(app.emby.resume())) }
                    val next = launch { st.nextUp = app.versions.filterMine(Library.dedupe(app.emby.nextUp())) }
                    launch { resume.join(); next.join(); slow.cancel(); st.topReady = true }
                }
                if (!st.loaded) {
                    app.lists.load()
                    st.specs = app.shelves.specs(page)
                    st.loaded = true
                }
                st.fillRows(app.appScope)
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
            // Resume entries that are also "next up" only show once.
            // What the user hid or took off "continue watching" stays out.
            val resume = st.resume.filterNot { it.isHiddenNow() || it.isDismissedNow() }
            val resumeKeys = resume.map(Library::dedupeKey).toSet()
            // The other language copy of something in "continue watching" doesn't show either.
            val resumeTitles = resume.mapNotNull(app.versions::keyOf).toSet()
            val nextUp = st.nextUp.filter {
                !it.isHiddenNow() && !it.isDismissedNow() &&
                    Library.dedupeKey(it) !in resumeKeys && app.versions.keyOf(it)?.let { k -> k in resumeTitles } != true
            }
            // Every row has its place from the start: placeholders until its titles come, so nothing jumps.
            // A title at the front of one row moves behind fresh titles in the rows below it, so a row
            // waits for those above it, unless the server is late with them.
            val front = HashSet<String>()
            var waiting = page == Page.Home && !st.topReady
            buildList {
                if (waiting) add(HomeRow("resume", "أكمل المشاهدة", emptyList(), landscape = true, loading = true))
                else if (resume.isNotEmpty()) add(HomeRow("resume", "أكمل المشاهدة", resume, landscape = true))
                if (nextUp.isNotEmpty() && !waiting) add(HomeRow("next", "الحلقة التالية", nextUp, landscape = true))
                if (st.specs.isEmpty()) repeat(3) { add(HomeRow("wait:$it", " ", emptyList(), landscape = false, loading = true)) }
                for (spec in st.specs) {
                    val late = st.late[spec.key] == true
                    val ranked = st.shelves[spec.key]?.filterNot { it.isHiddenNow() }
                    if (ranked?.isEmpty() == true || st.missing[spec.key] == true) continue
                    if (ranked == null && !late) waiting = true
                    if (ranked == null || waiting) {
                        if (!spec.maybeEmpty) add(HomeRow(spec.key, spec.title, emptyList(), landscape = false, loading = true))
                        continue
                    }
                    val (again, fresh) = ranked.partition { Library.dedupeKey(it) in front }
                    val shown = (fresh + again).take(ROW_SIZE)
                    // One that came late does not reorder the rows already on screen below it.
                    if (!late) shown.take(ROW_FRONT).forEach { front.add(Library.dedupeKey(it)) }
                    add(HomeRow(spec.key, spec.title, shown, landscape = false, more = spec.more, rest = spec.takeIf { it.hasRest(shown.size) }))
                }
            }
        }
    }

    LaunchedEffect(rows, st.loaded) {
        val focusKeys = buildList {
            rows.forEach { r -> r.items.forEach { add("${r.key}:${it.Id}") }; if (r.hasMore) add("${r.key}:more") }
            // While the rows load, the tab that was just opened keeps the focus.
            add(when (page) { Page.Home -> "nav:home"; Page.Series -> "nav:series"; Page.Movies -> "nav:movies"; Page.Anime -> "nav:anime" })
            addAll(listOf("nav:home", "nav:series", "nav:movies", "nav:anime", "nav:search", "nav:account"))
        }
        entry.ensureFocus(focusKeys)
    }

    Box(Modifier.fillMaxSize().background(Base)) {
        TopNav(nav, page)
        if (st.error == null || rows.any { !it.loading }) Rows(rows, st, column, nav)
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
        Text(
            "HFTV", fontSize = 17.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.04.em, color = Ink,
            modifier = Modifier.padding(start = 12.dp, end = 16.dp),
        )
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
        NavItem("مسلسلات", "nav:series", selected = page == Page.Series) { go(Page.Series) }
        NavItem("أفلام", "nav:movies", selected = page == Page.Movies) { go(Page.Movies) }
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
                Modifier.padding(top = 3.dp).size(3.dp)
                    .background(if (selected) Ink else Color.Transparent, CircleShape)
            )
        }
    }
}

/** One line about the focused title: what it is, and why it is suggested. */
@Composable
private fun BoxScope.InfoStrip(st: HomeState) {
    val item = st.focused ?: return
    val reason = HftvApp.instance.shelves.reasons[item.Id]
    val meta = buildList {
        if (item.Type == "Episode") add("${episodeTag(item)} · ${item.Name}")
        if (item.Genres.isNotEmpty()) add(item.Genres.take(3).joinToString("، "))
        if (item.Type == "Series") item.ChildCount?.let { add(if (it == 1) "موسم واحد" else "$it مواسم") }
        item.OfficialRating?.let { add(it) }
    }
    Row(
        Modifier.align(Alignment.BottomStart).fillMaxWidth().height(StripHeight)
            .background(Base).padding(horizontal = ScreenPadH),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            item.SeriesName ?: item.Name, fontSize = 13.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(meta.joinToString("  ·  "), fontSize = 11.5.sp, color = Soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (reason != null) {
            Text(
                reason, fontSize = 11.5.sp, color = Ink, maxLines = 1,
                modifier = Modifier.background(Color.White.copy(alpha = 0.1f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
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
private fun PlaceholderRow(landscape: Boolean) {
    val pulse = rememberPulse()
    LazyRow(
        contentPadding = PaddingValues(horizontal = ScreenPadH, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        userScrollEnabled = false,
        modifier = Modifier.fillMaxWidth(),
    ) {
        items(if (landscape) 5 else 10) { if (landscape) ThumbPlaceholder(pulse, 186.dp) else PosterPlaceholder(pulse, 90.dp) }
    }
}

@Composable
private fun BoxScope.Rows(rows: List<HomeRow>, st: HomeState, column: LazyListState, nav: Navigator) {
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
                    val state = rememberInEntry("row:${row.key}") { LazyListState() }
                    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                        Text(
                            row.title, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                            color = if (st.currentRow == row.key) Ink else Ink.copy(alpha = 0.8f),
                            modifier = Modifier.padding(start = ScreenPadH, bottom = 2.dp),
                        )
                        if (row.loading) PlaceholderRow(row.landscape)
                        else LazyRow(
                            state = state,
                            contentPadding = PaddingValues(horizontal = ScreenPadH, vertical = 9.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            modifier = Modifier.fillMaxWidth().focusRestorer(),
                        ) {
                            itemsIndexed(row.items, key = { _, it -> it.Id }) { _, item ->
                                val key = "${row.key}:${item.Id}"
                                val focus = { st.focused = item; st.currentRow = row.key }
                                if (row.landscape) {
                                    // Continue watching: one press plays from where it stopped.
                                    ThumbCard(
                                        item, key, { nav.push(Screen.Player(item.Id)) },
                                        width = 186.dp, onLongClick = { menu = item to true }, onFocus = focus,
                                    )
                                } else {
                                    PosterCard(
                                        item, key, { openOrContinue(nav, item, st.nextUp, scope) },
                                        width = 90.dp, onLongClick = { menu = item to false }, onFocus = focus, meta = true,
                                    )
                                }
                            }
                            if (row.hasMore) {
                                item(key = "${row.key}:more") {
                                    MoreCard("${row.key}:more", "عرض الكل", width = 90.dp, onFocus = { st.currentRow = row.key }) {
                                        val m = row.more
                                        if (m == null) row.rest?.let { nav.push(Screen.Row(it)) }
                                        else scope.launch {
                                            val lib = m.library?.let { runCatching { HftvApp.instance.shelves.libraryId(it) }.getOrNull() }
                                            nav.push(Screen.Library(lib, m.title, m.collectionType, genres = m.genres))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
