package com.hftv.tv.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.hftv.tv.HftvApp
import com.hftv.tv.data.Catalog
import com.hftv.tv.data.Genres
import com.hftv.tv.data.Region
import com.hftv.tv.data.SearchFilter
import com.hftv.tv.data.TitleKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.GregorianCalendar

private val thisYear = GregorianCalendar().get(Calendar.YEAR).coerceAtLeast(2026)

private val spans: List<Pair<String, IntRange>> =
    listOf("من 2020" to 2020..thisYear) + (2010 downTo 1970 step 10).map { "\u2066$it – ${it + 9}\u2069" to it..it + 9 } +
        ("قبل 1970" to 1900..1969)

/** Goes through the whole library, away from the main thread. */
suspend fun runFilter(f: SearchFilter, text: String): List<com.hftv.tv.data.CatalogEntry> {
    val app = HftvApp.instance
    val all = app.catalog.entries
    val watched = app.versions.picks()
    return withContext(Dispatchers.Default) { f.run(all, text, watched) }
}

/** The choices of custom search, all on one screen. Back, or the button at the bottom, shows what was found. */
@Composable
fun FilterScreen(search: SearchState) {
    val nav = LocalNav.current
    val entry = LocalEntry.current
    val catalog = HftvApp.instance.catalog
    val f = search.filter
    var count by remember { mutableStateOf<Int?>(null) }
    fun set(next: SearchFilter) { search.filter = next }

    LaunchedEffect(Unit) {
        catalog.prepare(now = true)
        entry.ensureFocus(listOf("kind:0"))
    }
    LaunchedEffect(f, catalog.state) {
        if (catalog.state != Catalog.State.Ready) { count = null; return@LaunchedEffect }
        delay(150)
        count = runFilter(f, search.text.trim()).size
    }

    Column(Modifier.fillMaxSize().padding(horizontal = ScreenPadH, vertical = ScreenPadV)) {
        Row(Modifier.fillMaxWidth().height(ChipHeight), verticalAlignment = Alignment.CenterVertically) {
            Text("بحث مخصص", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink)
            Spacer(Modifier.width(14.dp))
            Text(
                if (search.text.isBlank()) "تقدر تختار أكثر من وحدة بكل قسم" else "مع الاسم: ${search.text.trim()}",
                fontSize = 11.5.sp, color = Faint, maxLines = 1, modifier = Modifier.weight(1f),
            )
            // Up here, so that going down always ends at the button that shows the titles.
            if (f.count > 0) Chip("امسح الكل", "clear", false) {
                set(SearchFilter(order = f.order))
                // The button goes away with the choices: the remote must not be left without a place.
                entry.pendingFocus = "kind:0"
            }
        }
        Spacer(Modifier.height(10.dp))
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            Part("النوع") {
                TitleKind.entries.forEach { k ->
                    Chip(k.label, "kind:${k.ordinal}", k in f.kinds) { set(f.copy(kinds = f.kinds.toggle(k))) }
                }
            }
            Part("المنطقة") {
                Region.entries.forEach { r ->
                    Chip(r.label, "region:${r.ordinal}", r in f.regions) { set(f.copy(regions = f.regions.toggle(r))) }
                }
            }
            Part("التقييم") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Slider("من", "low", f.low) { set(f.copy(low = it.coerceIn(0.0, f.high - 0.5))) }
                    Slider("إلى", "high", f.high) { set(f.copy(high = it.coerceIn(f.low + 0.5, 10.0))) }
                    if (f.ranged) Chip("أظهر بعد الي بدون تقييم كافي", "unrated", f.unrated) { set(f.copy(unrated = !f.unrated)) }
                }
            }
            Part("التصنيف") {
                Genres.all.forEachIndexed { n, g ->
                    Chip(g.first, "genre:$n", f.genres and (1 shl n) != 0) { set(f.copy(genres = f.genres xor (1 shl n))) }
                }
            }
            Part("السنة") {
                spans.forEachIndexed { n, (name, years) ->
                    val on = f.years.containsAll(years.toList())
                    Chip(name, "span:$n", on) { set(f.copy(years = if (on) f.years - years.toSet() else f.years + years)) }
                }
            }
            Row {
                Spacer(Modifier.width(LabelWidth))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
                    items((thisYear downTo 1950).toList(), key = { it }) { y ->
                        Chip("$y", "year:$y", y in f.years) { set(f.copy(years = f.years.toggle(y))) }
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row {
            Chip(
                when {
                    count != null -> "اعرض ${"%,d".format(java.util.Locale.US, count)} نتيجة"
                    catalog.state == Catalog.State.Failed -> "ما قدرت أجهّز القائمة، اضغط وأجرّب مرة ثانية"
                    else -> "أجهّز قائمة المكتبة… ${catalog.percent}%"
                },
                "show", on = false, strong = true,
            ) { if (catalog.state == Catalog.State.Failed) catalog.prepare(now = true) else nav.pop() }
            if (count == null && catalog.state != Catalog.State.Failed) {
                BoneBlock(Modifier.padding(12.dp).width(90.dp).height(8.dp), rememberPulse())
            }
        }
    }
}

private fun <T> Set<T>.toggle(v: T): Set<T> = if (v in this) this - v else this + v

private val LabelWidth = 74.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Part(title: String, content: @Composable () -> Unit) {
    Row {
        Box(Modifier.width(LabelWidth).height(ChipHeight), contentAlignment = Alignment.CenterStart) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Soft)
        }
        FlowRow(
            Modifier.weight(1f).padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
        ) { content() }
    }
}

private val ChipHeight = 30.dp

/** Chosen ones stay filled while the remote is elsewhere; the focused one also grows. */
@Composable
internal fun Chip(label: String, id: String, on: Boolean, strong: Boolean = false, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.height(if (strong) 36.dp else ChipHeight).focusKey(id),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(50)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (on) Chosen else Color.White.copy(alpha = if (strong) 0.16f else 0.08f),
            contentColor = if (on) OnInk else Ink,
            focusedContainerColor = Ink, focusedContentColor = OnInk,
        ),
    ) {
        Row(Modifier.fillMaxHeight().padding(horizontal = if (strong) 18.dp else 13.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (on) "✓ $label" else label, fontSize = if (strong) 13.sp else 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

/** Darker than the focused chip, so the two are never mixed up. */
private val Chosen = Color(0xFFB9AE9B)

/** One end of the rating range: right makes it higher, left lower, half a point at a time; holding the key goes on. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Slider(label: String, id: String, value: Double, set: (Double) -> Unit) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    Row(
        Modifier.width(430.dp).height(ChipHeight)
            .background(if (focused) Ink else Color.White.copy(alpha = 0.08f), RoundedCornerShape(50))
            .onKeyEvent { e ->
                val step = when (e.key) { Key.DirectionRight -> 0.5; Key.DirectionLeft -> -0.5; else -> return@onKeyEvent false }
                if (e.type == KeyEventType.KeyDown) set(value + step)
                true
            }
            .focusKey(id)
            .focusable(interactionSource = source)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val ink = if (focused) OnInk else Ink
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = ink, modifier = Modifier.width(30.dp))
        Text(
            if (value % 1.0 == 0.0) "${value.toInt()}" else "$value", fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            color = ink, modifier = Modifier.width(34.dp),
        )
        // Low numbers on the left, as the remote's arrows move them.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text("‹", fontSize = 16.sp, color = ink.copy(alpha = if (focused && value > 0) 0.8f else 0f))
            Box(
                Modifier.weight(1f).padding(horizontal = 8.dp).height(12.dp).drawBehind {
                    val h = 4.dp.toPx()
                    val top = (size.height - h) / 2
                    val x = size.width * (value / 10).toFloat()
                    drawRoundRect(ink.copy(alpha = 0.2f), Offset(0f, top), Size(size.width, h), CornerRadius(h))
                    // The part of the line that counts: above "from", below "to".
                    val from = if (id == "low") x else 0f
                    val to = if (id == "low") size.width else x
                    drawRoundRect(ink.copy(alpha = 0.75f), Offset(from, top), Size((to - from).coerceAtLeast(0f), h), CornerRadius(h))
                    drawCircle(ink, 6.dp.toPx(), Offset(x.coerceIn(6.dp.toPx(), size.width - 6.dp.toPx()), size.height / 2))
                },
            )
            Text("›", fontSize = 16.sp, color = ink.copy(alpha = if (focused && value < 10) 0.8f else 0f))
        }
    }
}
