package com.hftv.tv.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.zIndex
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.LocalTextStyle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.hftv.tv.HftvApp
import java.util.Locale
import com.hftv.tv.data.BaseItem
import com.hftv.tv.data.Library
import com.hftv.tv.data.progress

val ScreenPadH = 48.dp
val ScreenPadV = 27.dp
val Muted = Soft
val CardBg = Color(0xFF182331)

/** Remembers focus for this key and takes focus back when the screen asks for it. */
@Composable
fun Modifier.focusKey(key: String): Modifier {
    val entry = LocalEntry.current
    val requester = remember { FocusRequester() }
    val pending = entry.pendingFocus
    LaunchedEffect(pending) {
        if (pending == key) {
            withFrameNanos { }
            runCatching { requester.requestFocus() }.onSuccess { entry.pendingFocus = null }
        }
    }
    return this
        .focusRequester(requester)
        .onFocusChanged { if (it.isFocused) entry.lastFocused = key }
}

@Composable
fun ItemImage(url: String?, fallback: String, modifier: Modifier = Modifier.fillMaxSize()) {
    var pending by remember(url) { mutableStateOf(url != null) }
    var failed by remember(url) { mutableStateOf(url == null) }
    Box(modifier.background(if (pending) Bone else CardBg), contentAlignment = Alignment.Center) {
        if (failed) {
            Text(fallback, style = MaterialTheme.typography.bodySmall, color = Soft,
                textAlign = TextAlign.Center, maxLines = 3, modifier = Modifier.padding(8.dp))
        } else {
            AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(), onSuccess = { pending = false },
                onError = { pending = false; failed = true })
        }
    }
}

private val cardRadius = 8.dp
private val cardShape = RoundedCornerShape(cardRadius)

/** Subtle lift and a blue ring; focus stays on the actual card. */
@Composable
private fun FocusCard(
    key: String, onClick: () -> Unit, onLongClick: (() -> Unit)?, modifier: Modifier,
    onFocus: (() -> Unit)? = null,
    source: MutableInteractionSource = remember { MutableInteractionSource() },
    content: @Composable () -> Unit,
) {
    val focused by source.collectIsFocusedAsState()
    val scale by animateFloatAsState(if (focused) 1.014f else 1f, tween(125), label = "cardScale")
    Card(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .drawWithContent {
                drawContent()
                if (focused) {
                    val gap = 3.5.dp.toPx()
                    val w = 2.dp.toPx()
                    drawRoundRect(
                        Signal, topLeft = Offset(-gap, -gap),
                        size = Size(size.width + 2 * gap, size.height + 2 * gap),
                        cornerRadius = CornerRadius(cardRadius.toPx() + gap), style = Stroke(w),
                    )
                }
            }
            .focusKey(key)
            .onFocusChanged { if (it.isFocused) onFocus?.invoke() },
        shape = CardDefaults.shape(cardShape),
        colors = CardDefaults.colors(containerColor = CardBg, focusedContainerColor = CardBg),
        scale = CardDefaults.scale(focusedScale = 1f),
        border = CardDefaults.border(border = Border.None, focusedBorder = Border.None, pressedBorder = Border.None),
        glow = CardDefaults.glow(glow = Glow.None, focusedGlow = Glow.None, pressedGlow = Glow.None),
        interactionSource = source,
    ) {
        Box {
            content()
            if (!focused) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.07f)))
        }
    }
}

/** Our rating when the title is in the list on the box, the server's until then; nothing when too few people rated it. */
fun shownRating(i: BaseItem): String? = ratingOf(i).let { if (it > 0) "★ %.1f".format(Locale.US, it) else null }

/** The number behind [shownRating]; 0 when there is none. */
fun ratingOf(i: BaseItem): Double {
    val known = HftvApp.instance.catalog.entry(if (i.Type == "Episode") i.SeriesId ?: i.Id else i.Id)
    // Unrated titles are NaN in the list, which would sort above everything.
    return (if (known != null) known.score.takeIf { it > 0 } else i.CommunityRating) ?: 0.0
}

/** Watch progress as the user sees it: none when the progress belongs to the other language copy. */
val BaseItem.shownProgress: Float
    get() = if (HftvApp.instance.versions.isOtherCopy(this)) 0f else progress

@Composable
fun ProgressLine(progress: Float, modifier: Modifier = Modifier) {
    if (progress <= 0f) return
    val shape = RoundedCornerShape(2.dp)
    Box(modifier.fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.18f), shape)) {
        Box(Modifier.fillMaxWidth(progress.coerceAtLeast(0.03f)).height(3.dp).background(LocalGlow.current, shape))
    }
}

/**
 * 2:3 poster for movies and series. width = null fills the grid cell.
 * [nameOnFocus]: the name shows only under the focused card (home rows); otherwise always (grids).
 */
@Composable
fun PosterCard(
    item: BaseItem, key: String, onClick: () -> Unit, width: Dp? = 111.dp,
    onLongClick: (() -> Unit)? = null, onFocus: (() -> Unit)? = null, nameOnFocus: Boolean = false,
    /** Year and rating under the name. */
    meta: Boolean = false, badge: String? = null,
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    Column(if (width != null) Modifier.width(width) else Modifier.fillMaxWidth()) {
        FocusCard(key, onClick, onLongClick, Modifier.fillMaxWidth().aspectRatio(2f / 3f), onFocus = onFocus, source = source) {
            Box(Modifier.fillMaxSize()) {
                ItemImage(Library.posterUrl(item), item.Name)
                ProgressLine(item.shownProgress, Modifier.align(Alignment.BottomCenter).padding(6.dp))
                if (badge != null) Text(badge, fontSize = 10.sp, color = OnInk, fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(5.dp).background(Ivory, cardShape).padding(horizontal = 6.dp, vertical = 2.dp))
            }
        }
        Spacer(Modifier.height(if (meta) 7.dp else 9.dp))
        Text(
            item.Name, fontSize = if (meta) 11.5.sp else 12.sp, fontWeight = if (focused) FontWeight.Medium else FontWeight.Normal,
            color = if (focused) Ink else Ink.copy(alpha = 0.82f),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            // A Latin name reads left to right: laid out as Arabic, a long one loses its first letters.
            textAlign = TextAlign.Right, style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
            modifier = Modifier.fillMaxWidth().let { if (nameOnFocus && !focused) it.alpha(0f) else it },
        )
        if (meta) {
            val line = listOfNotNull(item.ProductionYear?.toString(), shownRating(item))
            Text(line.joinToString("  ·  "), fontSize = 10.sp, color = Faint, maxLines = 1)
        }
    }
}

/** The slow breathing of placeholders, read only while drawing, so nothing is laid out again for it. */
@Composable
fun rememberPulse(): State<Float> =
    rememberInfiniteTransition(label = "pulse").animateFloat(
        0.45f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pulse",
    )

/** Where a [PosterCard] with its year and rating will be: exactly as tall, so nothing moves when it comes. */
@Composable
fun PosterPlaceholder(pulse: State<Float>, width: Dp? = 111.dp) {
    val bar = BoneLine
    Column((if (width != null) Modifier.width(width) else Modifier.fillMaxWidth()).graphicsLayer { alpha = pulse.value }) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).background(Bone, cardShape))
        Spacer(Modifier.height(7.dp))
        Box(contentAlignment = Alignment.CenterStart) {
            Text("", fontSize = 11.5.sp, maxLines = 1)
            Box(Modifier.fillMaxWidth(0.8f).height(7.dp).background(bar, RoundedCornerShape(4.dp)))
        }
        Box(contentAlignment = Alignment.CenterStart) {
            Text("", fontSize = 10.sp, maxLines = 1)
            Box(Modifier.fillMaxWidth(0.5f).height(6.dp).background(bar, RoundedCornerShape(3.dp)))
        }
    }
}

/** Where a [ThumbCard] will be. */
@Composable
fun ThumbPlaceholder(pulse: State<Float>, width: Dp = 210.dp) {
    Box(
        Modifier.width(width).aspectRatio(16f / 9f).graphicsLayer { alpha = pulse.value }
            .background(Bone, cardShape)
    )
}

private val Stub = 62.dp
val TicketWidth = 274.dp
private val TicketHeight = TicketWidth / 1.88f + Stub

@Composable
fun TicketSkeleton(pulse: State<Float>) {
    Column(Modifier.width(TicketWidth).height(TicketHeight).clip(cardShape)
        .graphicsLayer { alpha = pulse.value }.background(Bone)) {
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth().height(Stub).background(CardBg).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            Spacer(Modifier.size(30.dp).background(BoneLine, CircleShape))
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Spacer(Modifier.size(91.dp, 8.dp).background(BoneLine))
                Spacer(Modifier.size(64.dp, 6.dp).background(Bone))
            }
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.size(61.dp, 24.dp).background(Bone))
        }
    }
}

@Composable
fun TitleArt(item: BaseItem, modifier: Modifier) {
    val url = Library.logoUrl(item)
    var failed by remember(url) { mutableStateOf(url == null) }
    var loading by remember(url) { mutableStateOf(url != null) }
    Box(modifier, contentAlignment = Alignment.BottomStart) {
        if (failed) Text(item.SeriesName ?: item.Name, fontSize = 20.sp, lineHeight = 23.sp,
            fontWeight = FontWeight.Bold, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
        else {
            if (loading) Spacer(Modifier.fillMaxWidth(.65f).height(17.dp).background(BoneLine.copy(.58f), cardShape))
            AsyncImage(model = url, contentDescription = item.SeriesName ?: item.Name, contentScale = ContentScale.Fit,
                alignment = Alignment.BottomStart, modifier = Modifier.fillMaxSize(),
                onSuccess = { loading = false }, onError = { failed = true })
        }
    }
}

@Composable
fun TicketCard(item: BaseItem, key: String, onClick: () -> Unit, onLongClick: () -> Unit, onFocus: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val print = if (focused) OnInk else Ink
    val progress = item.shownProgress
    val seconds = (item.RunTimeTicks ?: 0L) / 10_000_000L
    val elapsed = (seconds * progress).toLong()
    fun stamp(t: Long) = if (t >= 3600) "%d:%02d:%02d".format(Locale.US, t / 3600, t / 60 % 60, t % 60)
        else "%02d:%02d".format(Locale.US, t / 60, t % 60)
    FocusCard(key, onClick, onLongClick, Modifier.width(TicketWidth).height(TicketHeight), onFocus, source) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                ItemImage(Library.thumbUrl(item), item.SeriesName ?: item.Name)
                Spacer(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.52f)))))
                TitleArt(item, Modifier.align(AbsoluteAlignment.BottomLeft).padding(start = 12.dp, end = 12.dp, bottom = 14.dp).size(142.dp, 48.dp))
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    ProgressLine(progress, Modifier.align(Alignment.BottomCenter))
                }
            }
            Row(Modifier.fillMaxWidth().height(Stub).background(if (focused) Ivory else CardBg)
                .drawBehind {
                    val r = 6.dp.toPx()
                    drawCircle(Base, r, Offset.Zero)
                    drawCircle(Base, r, Offset(size.width, 0f))
                    drawLine(print.copy(.28f), Offset(r, 0f), Offset(size.width - r, 0f),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(r / 2, r / 2)))
                }.padding(horizontal = 13.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Box(Modifier.size(31.dp).background(if (focused) OnInk else Ivory, CircleShape), contentAlignment = Alignment.Center) {
                    PlayGlyph(if (focused) Signal else OnInk)
                }
                Column(Modifier.weight(1f)) {
                    val label = if (item.Type == "Episode") "الموسم ${item.ParentIndexNumber ?: 1} · الحلقة ${item.IndexNumber ?: "—"}" else "فيلم"
                    Text(label, color = print, fontWeight = FontWeight.Medium, fontSize = 11.5.sp, lineHeight = 16.sp, maxLines = 1)
                    Text(if (progress > 0 && seconds > 0) "باقي ${(seconds - elapsed + 59) / 60} دقيقة" else "من البداية",
                        color = print.copy(.74f), fontSize = 10.5.sp, lineHeight = 16.sp, maxLines = 1)
                }
                Column(Modifier.width(74.dp)) {
                    Canvas(Modifier.fillMaxWidth().height(18.dp)) {
                        val unit = size.width / 44
                        repeat(44) { i ->
                            drawRect(print.copy(if (i < progress * 44) .95f else .38f), Offset(i * unit, 0f),
                                Size(unit * (if (i % 3 == 0) .88f else .46f), size.height))
                        }
                    }
                    Text(if (seconds > 0) "\u2066${stamp(elapsed)} / ${stamp(seconds)}\u2069" else "—",
                        color = print, fontSize = 8.sp, lineHeight = 13.sp, maxLines = 1)
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun RankedCard(item: BaseItem, rank: Int, key: String, onClick: () -> Unit, onLongClick: () -> Unit, onFocus: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    // The row scrolls until the number beside the poster is in view too, not only the focused poster.
    val density = LocalDensity.current
    val whole = remember(density) {
        object : BringIntoViewResponder {
            override fun calculateRectForParent(localRect: Rect) = with(density) {
                Rect(-16.dp.toPx(), localRect.top, (122.dp + ScreenPadH).toPx(), localRect.bottom)
            }
            override suspend fun bringChildIntoView(localRect: () -> Rect?) = Unit
        }
    }
    Box(Modifier.width(122.dp).bringIntoViewResponder(whole)) {
        FocusCard(key, onClick, onLongClick, Modifier.width(90.dp).height(135.dp), onFocus, source) {
            ItemImage(Library.posterUrl(item), item.Name)
        }
        Text("$rank", fontSize = if (rank < 10) 78.sp else 53.sp, fontWeight = FontWeight.Black,
            fontFamily = androidx.compose.ui.text.font.FontFamily.SansSerif, letterSpacing = (-3).sp,
            // A focused card is lifted above its neighbours, its own number included, unless that is higher still.
            color = if (focused) Signal else Ivory, modifier = Modifier.align(AbsoluteAlignment.BottomLeft).zIndex(1f))
    }
}

/** 16:9 card with the title over the picture, for "continue watching" and episodes. */
@Composable
fun ThumbCard(
    item: BaseItem, key: String, onClick: () -> Unit, width: Dp = 210.dp,
    onLongClick: (() -> Unit)? = null, onFocus: (() -> Unit)? = null,
    title: String = if (item.Type == "Episode") item.SeriesName ?: item.Name else item.Name,
    subtitle: String? = if (item.Type == "Episode") "${episodeTag(item)} · ${item.Name}" else null,
) {
    FocusCard(key, onClick, onLongClick, Modifier.width(width).aspectRatio(16f / 9f), onFocus = onFocus) {
        Box(Modifier.fillMaxSize()) {
            ItemImage(Library.thumbUrl(item), item.SeriesName ?: item.Name)
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))))
                    .padding(start = 10.dp, end = 10.dp, top = 20.dp, bottom = 9.dp)
            ) {
                Text(title, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle != null) {
                    Text(subtitle, fontSize = 9.sp, color = Soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val p = item.shownProgress
                if (p > 0f) {
                    Spacer(Modifier.height(6.dp))
                    ProgressLine(p)
                }
            }
        }
    }
}

fun episodeTag(i: BaseItem) = "S${i.ParentIndexNumber ?: 0}:E${i.IndexNumber ?: 0}"

/** "Show all" card at the end of a library row. */
@Composable
fun MoreCard(key: String, label: String, width: Dp = 111.dp, onFocus: (() -> Unit)? = null, onClick: () -> Unit) {
    Column(Modifier.width(width)) {
        FocusCard(key, onClick, null, Modifier.fillMaxWidth().aspectRatio(2f / 3f), onFocus = onFocus) {
            Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.06f)), contentAlignment = Alignment.Center) {
                Text(label, style = MaterialTheme.typography.titleSmall, color = Soft, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
fun MessageBox(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().padding(ScreenPadH), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.titleMedium, color = Soft, textAlign = TextAlign.Center)
    }
}
