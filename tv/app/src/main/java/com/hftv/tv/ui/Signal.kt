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
fun PlaybackSkeleton(initial: Boolean) {
    val pulse = rememberPulse()
    Box(Modifier.fillMaxSize().then(if (initial) Modifier.background(NightFade) else Modifier)) {
        if (initial) {
            Column(Modifier.padding(ScreenPadH, ScreenPadV), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                BoneBlock(Modifier.size(210.dp, 18.dp), pulse, BoneLine)
                BoneBlock(Modifier.size(126.dp, 10.dp), pulse)
            }
            Wordmark(118.dp, Modifier.align(Alignment.Center))
            Column(Modifier.align(Alignment.BottomCenter).padding(ScreenPadH, ScreenPadV),
                verticalArrangement = Arrangement.spacedBy(18.dp)) {
                BoneBlock(Modifier.fillMaxWidth().height(4.dp), pulse, BoneLine)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    repeat(5) { BoneBlock(Modifier.size(110.dp, 29.dp), pulse) }
                }
            }
        } else BoneBlock(Modifier.align(Alignment.Center).size(88.dp, 4.dp), pulse, Signal)
    }
}
