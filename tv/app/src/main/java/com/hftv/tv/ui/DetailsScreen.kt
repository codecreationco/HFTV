@file:OptIn(ExperimentalComposeUiApi::class, androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package com.hftv.tv.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.FilterChip
import androidx.tv.material3.FilterChipDefaults
import androidx.tv.material3.LocalTextStyle
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.hftv.tv.HftvApp
import com.hftv.tv.data.BaseItem
import com.hftv.tv.data.Library
import com.hftv.tv.data.TICKS_PER_MS
import com.hftv.tv.data.positionTicks
import com.hftv.tv.data.ticksClock
import com.hftv.tv.data.votesLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

class DetailsState {
    var item by mutableStateOf<BaseItem?>(null)
    var seasons by mutableStateOf<List<BaseItem>>(emptyList())
    var seasonId by mutableStateOf<String?>(null)
    val episodes = mutableStateMapOf<String, List<BaseItem>>()
    var nextUp by mutableStateOf<BaseItem?>(null)
    var error by mutableStateOf<String?>(null)
    var ready by mutableStateOf(false)

    /** True when the user watches the other language copy of this title: its progress here is not theirs. */
    var borrowed by mutableStateOf(false)
}

@Composable
fun DetailsScreen(itemId: String) {
    val nav = LocalNav.current
    val entry = LocalEntry.current
    val app = HftvApp.instance
    val emby = app.emby
    val context = LocalContext.current
    val st = rememberInEntry("details") { DetailsState() }
    val episodesRow = rememberInEntry("episodesRow") { LazyListState() }

    // Reloads every time the screen shows, so progress is fresh after watching.
    LaunchedEffect(Unit) {
        try {
            var item = emby.item(itemId)
            if (item.Type == "Episode" && item.SeriesId != null) {
                if (st.seasonId == null) st.seasonId = item.SeasonId
                item = emby.item(item.SeriesId)
            }
            val key = if (item.Type == "Series") app.versions.keyForSeries(item.Id) else Library.providerKey(item)
            st.borrowed = app.versions.isOtherCopy(key, item.Id)
            st.item = item
            if (item.Type == "Series") {
                coroutineScope {
                    val seasons = async { emby.seasons(item.Id) }
                    val next = async { if (st.borrowed) null else emby.nextUp(1, item.Id).firstOrNull() }
                    st.seasons = seasons.await()
                    st.nextUp = next.await()
                }
                if (st.seasonId == null) {
                    st.seasonId = st.nextUp?.SeasonId
                        ?: st.seasons.firstOrNull { (it.IndexNumber ?: 1) > 0 }?.Id ?: st.seasons.firstOrNull()?.Id
                }
                st.seasonId?.let { sid -> st.episodes[sid] = emby.episodes(item.Id, sid) }
            }
            st.error = null
            st.ready = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            st.error = "تعذّر التحميل: ${e.message}"
        }
        if (entry.pendingFocus == null && entry.lastFocused == null) entry.pendingFocus = "play"
    }

    val item = st.item
    var ambient by remember { mutableStateOf(Ambient.Default) }
    LaunchedEffect(item?.Id) {
        val u = item?.let { Library.backdropUrl(it, 320) } ?: return@LaunchedEffect
        ambient = runCatching { Ambient.of(context, u) }.getOrDefault(Ambient.Default)
    }
    val base = animateColorAsState(ambient.base, tween(900), label = "base")

    CompositionLocalProvider(LocalGlow provides Signal) {
        Box(Modifier.fillMaxSize().drawBehind { drawRect(base.value) }) {
            if (item != null) {
                Library.backdropUrl(item)?.let { url ->
                    AsyncImage(
                        url, null, contentScale = ContentScale.Crop,
                        modifier = Modifier.align(AbsoluteAlignment.TopLeft).fillMaxWidth(.68f).height(405.dp)
                            .background(NightFade)
                            .drawWithContent {
                                drawContent()
                                val c = base.value
                                drawRect(Brush.horizontalGradient(0.25f to Color.Transparent, 0.84f to c.copy(alpha = 0.83f), 1f to c))
                                drawRect(Brush.verticalGradient(0.5f to Color.Transparent, 1f to c))
                            },
                    )
                }
            }
            // The logo stays where it is; a page longer than the screen moves below it, never over it.
            Wordmark(74.dp, Modifier.padding(start = ScreenPadH, top = 18.dp))
            Column(
                Modifier.fillMaxSize().padding(top = 46.dp).clipToBounds().verticalScroll(rememberScrollState())
                    .padding(start = ScreenPadH, end = ScreenPadH, top = 14.dp, bottom = 16.dp)
            ) {
                st.error?.let { Text(it, color = Color(0xFFFFB4AB)) }
                if (item == null) {
                    if (st.error == null) DetailSkeleton()
                    return@Column
                }
                Column(Modifier.width(410.dp)) {
                    TitleArt(item, Modifier.width(320.dp).height(78.dp))
                    Spacer(Modifier.height(10.dp))
                    val meta = buildList {
                        item.ProductionYear?.let { add("$it") }
                        shownRating(item)?.let { add(it) }
                        item.OfficialRating?.let { add("\u2068$it\u2069") }   // on its own, or "PG" pulls the minutes out of order
                        item.RunTimeTicks?.takeIf { item.Type == "Movie" }?.let { add("${it / TICKS_PER_MS / 60000} د") }
                        if (item.Genres.isNotEmpty()) add(item.Genres.take(3).joinToString("، "))
                    }
                    Text(meta.joinToString("   ·   "), fontSize = 11.5.sp, color = Soft)
                    ratingDetail(item)?.let {
                        Spacer(Modifier.height(5.dp))
                        Text(it, fontSize = 10.5.sp, color = Faint, maxLines = 1)
                    }
                    HftvApp.instance.shelves.reasons[item.Id]?.let { why ->
                        Spacer(Modifier.height(8.dp))
                        Text(
                            why, fontSize = 12.sp, color = Ink,
                            modifier = Modifier.background(Color.White.copy(alpha = 0.1f), RoundedCornerShape(6.dp))
                                .padding(horizontal = 9.dp, vertical = 3.dp),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    item.Overview?.let {
                        Text(
                            it, fontSize = 12.5.sp, fontWeight = FontWeight.Light, lineHeight = 21.sp, color = Ink.copy(alpha = 0.8f),
                            // With seasons to choose from, one line less, so the episodes fit on the screen.
                            maxLines = if (st.seasons.size > 1) 3 else 4, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Right, modifier = Modifier.fillMaxWidth(),
                            style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                if (!st.ready && st.error == null) {
                    BoneBlock(Modifier.width(190.dp).height(34.dp), rememberPulse())
                    Spacer(Modifier.height(28.dp))
                    if (item.Type == "Series") EpisodeSkeleton()
                } else if (item.Type == "Series") SeriesActions(item, st, nav, episodesRow)
                else MovieActions(item, st.borrowed, nav)
            }
        }
    }
}

@Composable
private fun MovieActions(item: BaseItem, borrowed: Boolean, nav: Navigator) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val pos = if (borrowed) 0L else item.positionTicks
        if (pos > 0) {
            Pill("أكمل من ${ticksClock(pos)}", "play", primary = true, play = true) { nav.push(Screen.Player(item.Id)) }
            Pill("من البداية", "restart") { nav.push(Screen.Player(item.Id, 0)) }
        } else {
            Pill("تشغيل", "play", primary = true, play = true) { nav.push(Screen.Player(item.Id, 0)) }
        }
        MyListPill(item.Id)
    }
}

/** "+ قائمتي" / "✓ بقائمتي": adds or removes the title from the list shared with the iPhone. */
@Composable
private fun MyListPill(id: String) {
    val lists = HftvApp.instance.lists
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { lists.load() }
    val inList = id in lists.mine
    Pill(if (inList) "✓ بقائمتي" else "+ قائمتي", "mylist") { scope.launch { lists.toggleMine(id) } }
}

/** For a series the user is up to date with: remember where they are, and flag what comes next. */
@Composable
private fun WaitingPill(seriesId: String) {
    val lists = HftvApp.instance.lists
    val scope = rememberCoroutineScope()
    val waiting = seriesId in lists.waiting
    Pill(if (waiting) "✓ ناطر الجديد" else "شفته كله، ناطر الجديد", "waiting") {
        scope.launch { if (waiting) lists.setWaiting(null, seriesId) else lists.markCaughtUp(seriesId) }
    }
}

@Composable
private fun SeriesActions(series: BaseItem, st: DetailsState, nav: Navigator, episodesRow: LazyListState) {
    val firstEpisode = st.seasonId?.let { st.episodes[it]?.firstOrNull() }
    val next = st.nextUp ?: firstEpisode
    val resuming = next != null && !st.borrowed && next.positionTicks > 0
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val label = when {
            next == null -> "تشغيل"
            resuming -> "أكمل ${episodeTag(next)} من ${ticksClock(next.positionTicks)}"
            else -> "شغّل ${episodeTag(next)}"
        }
        Pill(label, "play", primary = true, play = true) {
            next?.let { nav.push(Screen.Player(it.Id, if (resuming) null else 0)) }
        }
        MyListPill(series.Id)
        WaitingPill(series.Id)
    }
    Spacer(Modifier.height(18.dp))
    if (st.seasons.size > 1) {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 4.dp),
            modifier = Modifier.focusRestorer(),
        ) {
            items(st.seasons, key = { it.Id }) { season ->
                FilterChip(
                    selected = season.Id == st.seasonId,
                    onClick = { st.seasonId = season.Id },
                    shape = FilterChipDefaults.shape(RoundedCornerShape(50)),
                    colors = FilterChipDefaults.colors(
                        containerColor = Color.White.copy(alpha = 0.08f), contentColor = Soft,
                        selectedContainerColor = Color.White.copy(alpha = 0.2f), selectedContentColor = Ink,
                        focusedContainerColor = Ink, focusedContentColor = OnInk,
                        focusedSelectedContainerColor = Ink, focusedSelectedContentColor = OnInk,
                    ),
                    modifier = Modifier.focusKey("season:${season.Id}"),
                ) { Text(season.Name, fontSize = 12.sp) }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
    val sid = st.seasonId
    LaunchedEffect(sid) {
        if (sid != null && st.episodes[sid] == null) {
            try {
                st.episodes[sid] = HftvApp.instance.emby.episodes(series.Id, sid)
                st.error = null
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { st.error = "تعذّر تحميل الحلقات" }
        }
    }
    if (sid != null && st.episodes[sid] == null && st.error == null) {
        EpisodeSkeleton()
        return
    }
    val episodes = sid?.let { st.episodes[it] }.orEmpty()
    LazyRow(
        state = episodesRow,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(vertical = 9.dp),
        modifier = Modifier.fillMaxWidth().focusRestorer(),
    ) {
        items(episodes, key = { it.Id }) { ep ->
            // Click: resume (or start). Long press: from the beginning. The other copy's position never counts.
            ThumbCard(
                ep, "ep:${ep.Id}",
                onClick = { nav.push(Screen.Player(ep.Id, if (st.borrowed) 0 else null)) },
                onLongClick = { nav.push(Screen.Player(ep.Id, 0)) },
                title = "${ep.IndexNumber ?: ""}. ${ep.Name}",
                subtitle = ep.RunTimeTicks?.let { "${it / TICKS_PER_MS / 60000} د" },
            )
        }
    }
}

/** What our rating is made of: "IMDb 8.7 (1.2M votes) · Critics 85%". */
private fun ratingDetail(item: BaseItem): String? {
    val e = HftvApp.instance.catalog.entry(item.Id) ?: return null
    val parts = buildList {
        if (e.score.isNaN()) add("Not enough votes")
        if (e.votes > 0) add("IMDb ${e.imdbTenths / 10}.${e.imdbTenths % 10} (${votesLabel(e.votes)} votes)")
        if (e.critic >= 0) add("Critics ${e.critic}%")
    }
    // Kept left to right inside the Arabic page.
    return "\u2066" + parts.joinToString("  ·  ") + "\u2069"
}
