package com.hftv.tv.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import com.hftv.tv.data.ticksClock
import com.hftv.tv.data.Library
import com.hftv.tv.data.BaseItem
import com.hftv.tv.HftvApp
import coil3.compose.AsyncImage
import androidx.tv.material3.Text
import androidx.tv.material3.LocalTextStyle
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.foundation.layout.BoxWithConstraints

val Signal = Color(0xFF59A9FF)
val Navy = Color(0xFF1B3351)
val Bone = Color(0xFF21344C)
val BoneLine = Color(0xFF314963)
val NightFade = Brush.verticalGradient(0f to Color(0xFF152B46), .38f to Color(0xFF0C1624), .82f to Base)
private val word = PathParser().parsePathString(
    "M0 0H18V16H42V0H60V68H42V52H18V68H0Z M23 22V46L42 34Z M67 0H116V16H85V28H111L105 43H85V68H67Z M120 0H173V16H156V68H137V16H120Z M176 0H196L208 45L220 0H240L219 68H197Z"
).toPath().apply { fillType = PathFillType.EvenOdd }

/** The H occupies 60 of 240 units. Keep it centred until the reveal starts, even in RTL. */
@Composable
fun Wordmark(width: Dp, modifier: Modifier = Modifier, reveal: () -> Float = { 1f }) {
    Canvas(modifier.size(width, width * (68f / 240f)).semantics { contentDescription = "HFTV" }) {
        val fraction = reveal()
        scale(size.width / 240f, size.height / 68f, androidx.compose.ui.geometry.Offset.Zero) {
            translate(90f * (1 - fraction)) {
                clipRect(0f, 0f, 61f + 179f * fraction, 68f) { drawPath(word, Signal) }
            }
        }
    }
}

/** A sibling of the live screen. Neither navigation nor network jobs wait for this animation. */
@Composable
fun Opening() {
    var visible by remember { mutableStateOf(true) }
    if (!visible) return
    val reveal = remember { Animatable(0f) }
    val fade = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        reveal.animateTo(1f, tween(385, 365, CubicBezierEasing(.32f, 0f, .13f, 1f)))
        fade.animateTo(0f, tween(185, 330))
        visible = false
    }
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = fade.value }
        .background(Brush.radialGradient(listOf(Navy, Color(0xFF0E2036)),
            radius = with(androidx.compose.ui.platform.LocalDensity.current) { 680.dp.toPx() })),
        contentAlignment = Alignment.Center) { Wordmark(298.dp) { reveal.value } }
}

/** Short, draw-only wash when changing screens. Never place it over video. */
@Composable
fun ScreenFade() {
    val strength = remember { Animatable(.14f) }
    LaunchedEffect(Unit) { strength.animateTo(0f, tween(220)) }
    Canvas(Modifier.fillMaxSize()) {
        if (strength.value > 0f) drawRect(Navy, alpha = strength.value)
    }
}

@Composable
fun BoneBlock(modifier: Modifier, pulse: State<Float>, color: Color = Bone) {
    Spacer(modifier.graphicsLayer { alpha = pulse.value }.background(color, RoundedCornerShape(7.dp)))
}

@Composable
fun DetailSkeleton() {
    val pulse = rememberPulse()
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        BoneBlock(Modifier.size(250.dp, 68.dp), pulse)
        BoneBlock(Modifier.size(310.dp, 10.dp), pulse, BoneLine)
        BoneBlock(Modifier.size(412.dp, 9.dp), pulse)
        BoneBlock(Modifier.size(360.dp, 9.dp), pulse)
        BoneBlock(Modifier.size(180.dp, 34.dp), pulse, BoneLine)
        Spacer(Modifier.height(28.dp))
        EpisodeSkeleton()
    }
}

@Composable
fun EpisodeSkeleton() {
    val pulse = rememberPulse()
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        repeat(4) { ThumbPlaceholder(pulse) }
    }
}

@Composable
fun PlaybackSkeleton(initial: Boolean, item: BaseItem? = null, from: Long? = null) {
    if (initial) LoadingCover(item, from)
    else BoxWithConstraints(Modifier.fillMaxSize()) { LoadingBar(Modifier.align(Alignment.Center).width(88.dp)) }
}

/**
 * Until the first picture of the video: the title's own picture (the episode's, for an episode) with its
 * name and where it starts. The picture moves in once, slowly, and stays; the line below keeps moving.
 */
@Composable
private fun LoadingCover(item: BaseItem?, from: Long?) {
    val episodeStill = item?.takeIf { it.Type == "Episode" }?.ImageTags?.get("Primary")?.let {
        HftvApp.instance.emby.imageUrl(item.Id, "Primary", it, maxWidth = 1280)
    }
    val url = episodeStill ?: item?.let { Library.backdropUrl(it) }
    val shown = remember { Animatable(0f) }
    val zoom = remember { Animatable(1f) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(loaded) {
        if (!loaded) return@LaunchedEffect
        launch { shown.animateTo(1f, tween(600)) }
        zoom.animateTo(1.1f, tween(20_000, easing = LinearOutSlowInEasing))
    }
    Box(Modifier.fillMaxSize().background(Base)) {
        if (url != null) AsyncImage(
            url, null, contentScale = ContentScale.Crop, onSuccess = { loaded = true },
            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = shown.value; scaleX = zoom.value; scaleY = zoom.value },
        )
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Color.Black.copy(alpha = 0.3f))
            drawRect(Brush.horizontalGradient(0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.7f)))
            drawRect(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.85f)))
        }
        Wordmark(58.dp, Modifier.padding(start = ScreenPadH, top = 24.dp).graphicsLayer { alpha = 0.85f })
        Column(Modifier.align(Alignment.BottomStart).padding(start = ScreenPadH, bottom = 44.dp).width(440.dp)) {
            if (item != null) {
                TitleArt(item, Modifier.size(280.dp, 74.dp))
                Spacer(Modifier.height(12.dp))
                if (item.Type == "Episode") {
                    Text("الموسم ${item.ParentIndexNumber ?: 1} · الحلقة ${item.IndexNumber ?: "—"}", fontSize = 12.sp, color = Soft)
                    Text(item.Name, fontSize = 17.sp, fontWeight = FontWeight.Medium, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = LocalTextStyle.current.copy(textDirection = TextDirection.Content))
                    Spacer(Modifier.height(4.dp))
                }
            }
            Text(when { from == null -> " "; from > 0 -> "تكمل من ${ticksClock(from)}"; else -> "من البداية" }, fontSize = 12.sp, color = Faint)
            Spacer(Modifier.height(14.dp))
            LoadingBar(Modifier.width(240.dp))
        }
    }
}

/** A short piece of light running along a line, again and again, one way: still loading. */
@Composable
private fun LoadingBar(modifier: Modifier) {
    val run = rememberInfiniteTransition(label = "loading").animateFloat(
        -0.35f, 1f, infiniteRepeatable(tween(1300, easing = FastOutSlowInEasing)), label = "run",
    )
    Canvas(modifier.height(3.dp)) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(Color.White.copy(alpha = 0.18f), cornerRadius = r)
        val piece = size.width * 0.35f
        // The page is right to left: the light runs the same way the text reads.
        val start = size.width - (run.value * size.width + piece)
        clipRect { drawRoundRect(Signal, Offset(start, 0f), Size(piece, size.height), r) }
    }
}
