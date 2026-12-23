@file:OptIn(UnstableApi::class)

package com.hftv.tv.ui

import android.graphics.Color as AColor
import android.view.KeyEvent
import android.view.View
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import com.hftv.tv.HftvApp
import com.hftv.tv.MainActivity
import com.hftv.tv.data.clock
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the remote is driving: nothing on screen, the timeline, the buttons under it, or a menu. */
private enum class Layer { None, Timeline, Buttons, Menu }

private enum class Action { Prev, Next, Subtitles, Audio, Quality, Speed }

/** [adjust]: what left (-1) and right (+1) do on this row, with how many times the key has repeated while held. */
private class MenuRow(
    val label: String, val checked: Boolean, val keepOpen: Boolean = false, val hint: String? = null,
    val adjust: ((Int, Int) -> Unit)? = null, val run: () -> Unit,
)

/** 1250 → "+1.25 ث"; the marks keep the sign on the left of the number in Arabic text. */
private fun delayLabel(ms: Long): String {
    if (ms == 0L) return "0"
    val n = (kotlin.math.abs(ms) / 1000.0).toString().removeSuffix(".0")
    return "\u200E${if (ms > 0) "+" else "−"}$n\u200E ث"
}

private val SubSizes = floatArrayOf(1.0f, 1.3f, 1.65f)
private val SubSizeNames = arrayOf("صغير", "عادي", "كبير")

@Composable
fun PlayerScreen(itemId: String, startTicks: Long?) {
    val context = LocalContext.current
    val activity = context as MainActivity
    val nav = LocalNav.current
    val app = HftvApp.instance
    val scope = rememberCoroutineScope()
    val ctrl = remember { PlayerController(context, app.emby, app.appScope) }
    val p = ctrl.player
    var view by remember { mutableStateOf<PlayerView?>(null) }

    var layer by remember { mutableStateOf(Layer.None) }
    var buttonAt by remember { mutableIntStateOf(0) }
    var menuTitle by remember { mutableStateOf("") }
    var menuRows by remember { mutableStateOf<List<MenuRow>>(emptyList()) }
    var menuAt by remember { mutableIntStateOf(0) }

    // Polled position: the overlay, the intro button and the countdown read it.
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }

    // Seeking: where the marker is while the user moves it; the jump happens when they let go.
    var scrub by remember { mutableStateOf<Long?>(null) }
    var lastStepAt by remember { mutableLongStateOf(0L) }
    var commitJob by remember { mutableStateOf<Job?>(null) }
    var peek by remember { mutableStateOf(false) }
    var peekJob by remember { mutableStateOf<Job?>(null) }
    var lastInput by remember { mutableLongStateOf(0L) }

    var skipDismissed by remember { mutableStateOf<String?>(null) }
    var nextCancelled by remember { mutableStateOf<String?>(null) }
    var countdown by remember { mutableStateOf<Int?>(null) }

    var playbackState by remember { mutableIntStateOf(p.playbackState) }
    var rendered by remember { mutableStateOf(false) }
    DisposableEffect(p) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) { playbackState = state }
            override fun onRenderedFirstFrame() { rendered = true }
        }
        p.addListener(listener)
        onDispose { p.removeListener(listener) }
    }
    LaunchedEffect(Unit) { ctrl.start(itemId, startTicks) }
    DisposableEffect(Unit) { onDispose { ctrl.release() } }
    // Nothing big is read from the server while something plays.
    DisposableEffect(Unit) {
        HftvApp.instance.catalog.held = true
        onDispose { HftvApp.instance.catalog.held = false }
    }

    // Leaving the app (Home button) pauses; progress is reported by the pause itself.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) p.pause() }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(ctrl.subtitleSize, view) {
        view?.subtitleView?.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * SubSizes[ctrl.subtitleSize])
    }

    // Subtitles move up while the buttons are on screen, so they stay readable.
    LaunchedEffect(layer == Layer.None, view) {
        view?.subtitleView?.setBottomPaddingFraction(if (layer == Layer.None) 0.06f else 0.25f)
    }

    // Read through a function so the key handler (made once) always sees the current values.
    fun skipVisible(): Boolean {
        val intro = ctrl.intro ?: return false
        return layer == Layer.None && countdown == null && skipDismissed != ctrl.item?.Id &&
            pos >= intro.first && pos < intro.last - 1500
    }

    // The clock: position, the countdown to the next episode, and leaving when everything has played.
    LaunchedEffect(Unit) {
        while (true) {
            delay(250)
            pos = p.currentPosition.coerceAtLeast(0)
            dur = p.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
            playing = p.isPlaying
            val id = ctrl.item?.Id
            countdown = if (dur > 0 && p.hasNextMediaItem() && nextCancelled != id && ctrl.error == null) {
                // From the credits when the file marks them, otherwise for the last ten seconds.
                val from = ctrl.credits ?: (dur - 10_000)
                if (pos >= from) {
                    val left = 10 - ((pos - from) / 1000).toInt()
                    if (left <= 0) { p.seekToNextMediaItem(); null } else left
                } else null
            } else null
            if (p.playbackState == Player.STATE_ENDED && !p.hasNextMediaItem()) {
                // The last episode there is of a series still running: wait for its next season.
                val last = ctrl.item
                if (last?.Type == "Episode" && last.SeriesId != null && ctrl.neighbour(1) == null) {
                    app.appScope.launch {
                        val s = runCatching { app.emby.item(last.SeriesId) }.getOrNull()
                        if (s?.Status == "Continuing") app.lists.markCaughtUp(last.SeriesId)
                    }
                }
                nav.pop()
                break
            }
        }
    }

    // The overlay goes away by itself while playing; it stays while paused.
    LaunchedEffect(layer, lastInput, playing) {
        if ((layer == Layer.Timeline || layer == Layer.Buttons) && playing && scrub == null) {
            delay(5000)
            layer = Layer.None
        }
    }

    fun touch() { lastInput = System.currentTimeMillis() }

    fun actions(): List<Pair<Action, String>> = buildList {
        if (ctrl.neighbour(-1) != null) add(Action.Prev to "الحلقة السابقة")
        if (ctrl.neighbour(1) != null) add(Action.Next to "الحلقة التالية")
        add(Action.Subtitles to "الترجمة")
        if (ctrl.audioChoices().size > 1) add(Action.Audio to "الصوت")
        add(Action.Quality to "الجودة · " + (ctrl.level?.height?.let { "${it}p" } ?: ctrl.quality))
        add(Action.Speed to if (ctrl.speed == 1f) "السرعة" else "السرعة · ${speedLabel(ctrl.speed)}")
    }

    fun openMenu(title: String, rows: List<MenuRow>) {
        menuTitle = title
        menuRows = rows
        menuAt = rows.indexOfFirst { it.checked }.coerceAtLeast(0)
        layer = Layer.Menu
    }

    fun subtitleMenu() {
        val rows = buildList {
            if (ctrl.hasSubtitle) add(MenuRow(
                "توقيت الترجمة: ${delayLabel(ctrl.subtitleDelay)}", false, keepOpen = true,
                hint = "يمين تأخير  ·  يسار تقديم  ·  OK صفر",
                // A press moves a quarter of a second; holding moves faster.
                adjust = { side, held -> ctrl.changeSubtitleDelay(ctrl.subtitleDelay + side * if (held > 12) 1000L else 250L) },
            ) { ctrl.changeSubtitleDelay(0) })
            add(MenuRow("حجم الخط: ${SubSizeNames[ctrl.subtitleSize]}", false, keepOpen = true) { ctrl.cycleSubtitleSize() })
            ctrl.subtitleChoices().forEach { c -> add(MenuRow(c.label, c.selected) { ctrl.select(C.TRACK_TYPE_TEXT, c) }) }
        }
        openMenu("الترجمة", rows)
    }

    /** Another episode picked by hand keeps the speed. */
    fun goTo(step: Int) {
        val e = ctrl.neighbour(step) ?: return
        ctrl.carrySpeed()
        nav.replace(Screen.Player(e.Id))
    }

    fun act(a: Action) {
        when (a) {
            Action.Prev -> goTo(-1)
            Action.Next -> goTo(1)
            Action.Speed -> openMenu("السرعة", Speeds.map { v ->
                MenuRow(if (v == 1f) "عادي" else speedLabel(v), ctrl.speed == v) { if (ctrl.speed != v) ctrl.chooseSpeed(v) }
            })
            Action.Subtitles -> subtitleMenu()
            Action.Audio -> openMenu("الصوت", ctrl.audioChoices().map { c ->
                MenuRow(c.label, c.selected) { ctrl.select(C.TRACK_TYPE_AUDIO, c) }
            })
            Action.Quality -> {
                // The file as it is (and its other copy, 4K or 1080p), then lighter pictures made by the server.
                val reduced = ctrl.level
                val files = buildList {
                    add(MenuRow("الأصلية · ${ctrl.sourceQuality}", reduced == null) { if (reduced != null) ctrl.chooseReduced(null) })
                    ctrl.otherQuality?.let { add(MenuRow("الأصلية · $it", false) { ctrl.switchQuality() }) }
                }.sortedBy { if (it.label.endsWith("4K")) 1 else 0 }
                openMenu("الجودة", files + ReducedLevels.map { lv ->
                    MenuRow(lv.label, reduced?.height == lv.height) { if (reduced?.height != lv.height) ctrl.chooseReduced(lv) }
                })
            }
        }
    }

    fun commitScrub() {
        commitJob?.cancel()
        val target = scrub ?: return
        p.seekTo(target)
        pos = target
        scrub = null
        if (layer == Layer.None) {
            peekJob?.cancel()
            peekJob = scope.launch { delay(1200); peek = false }
        }
    }

    /** Left/right: a press moves 10 seconds; holding moves faster the longer it is held. */
    fun step(ev: KeyEvent) {
        val forward = ev.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || ev.keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
        val base = scrub ?: p.currentPosition
        val held = ev.eventTime - ev.downTime
        val amount = if (ev.repeatCount == 0) 10_000L else {
            val speed = when {          // seconds of video per second held
                held < 2000 -> 40
                held < 4000 -> 120
                else -> 360
            }
            val dt = (ev.eventTime - lastStepAt).coerceIn(10, 200)
            speed * dt
        }
        lastStepAt = ev.eventTime
        var target = base + if (forward) amount else -amount
        target = target.coerceAtLeast(0)
        if (dur > 0) target = target.coerceAtMost(dur - 2000)
        commitJob?.cancel()
        scrub = target
        if (layer == Layer.None) {
            peekJob?.cancel()
            peek = true
        }
    }

    // Every remote key goes through here while the player is on screen.
    DisposableEffect(Unit) {
        activity.keyHandler = handler@{ ev ->
            val down = ev.action == KeyEvent.ACTION_DOWN
            val up = ev.action == KeyEvent.ACTION_UP
            val code = ev.keyCode
            val ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER
            val back = code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE
            if (ctrl.error != null) {
                if (back && up) nav.pop()
                return@handler back
            }
            touch()
            when (code) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    if (down) { if (p.isPlaying) p.pause() else p.play() }
                    return@handler true
                }
                KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    if (down) goTo(1)
                    return@handler true
                }
            }
            val seekKey = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT ||
                code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || code == KeyEvent.KEYCODE_MEDIA_REWIND
            when (layer) {
                Layer.None, Layer.Timeline -> when {
                    seekKey -> {
                        // The timeline runs left to right like the picture, whatever the language.
                        val ltrCode = when (code) {
                            KeyEvent.KEYCODE_MEDIA_REWIND -> KeyEvent.KEYCODE_DPAD_LEFT
                            else -> code
                        }
                        if (down) step(KeyEvent(ev.downTime, ev.eventTime, ev.action, ltrCode, ev.repeatCount))
                        if (up) {
                            commitJob?.cancel()
                            commitJob = scope.launch { delay(450); commitScrub() }
                        }
                    }
                    ok -> if (up) {
                        when {
                            scrub != null -> commitScrub()
                            layer == Layer.None && countdown != null -> { countdown = null; p.seekToNextMediaItem() }
                            layer == Layer.None && skipVisible() -> ctrl.intro?.let { p.seekTo(it.last); pos = it.last }
                            p.isPlaying -> { p.pause(); layer = Layer.Timeline }
                            else -> p.play()
                        }
                    }
                    code == KeyEvent.KEYCODE_DPAD_DOWN -> if (down) {
                        if (layer == Layer.None) layer = Layer.Timeline
                        else { layer = Layer.Buttons; buttonAt = 0 }
                    }
                    code == KeyEvent.KEYCODE_DPAD_UP -> if (down) {
                        layer = if (layer == Layer.None) Layer.Timeline else Layer.None
                    }
                    back -> if (up) {
                        when {
                            scrub != null -> { commitJob?.cancel(); scrub = null; peek = false }
                            layer == Layer.Timeline -> layer = Layer.None
                            countdown != null -> { nextCancelled = ctrl.item?.Id; countdown = null; ctrl.cancelNext() }
                            skipVisible() -> skipDismissed = ctrl.item?.Id
                            else -> nav.pop()
                        }
                    }
                    else -> return@handler false
                }
                Layer.Buttons -> {
                    val list = actions()
                    when {
                        // The buttons read right to left, so left moves to the next one.
                        code == KeyEvent.KEYCODE_DPAD_LEFT -> if (down) buttonAt = (buttonAt + 1).coerceAtMost(list.size - 1)
                        code == KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) buttonAt = (buttonAt - 1).coerceAtLeast(0)
                        code == KeyEvent.KEYCODE_DPAD_UP -> if (down) layer = Layer.Timeline
                        code == KeyEvent.KEYCODE_DPAD_DOWN -> Unit
                        ok -> if (up) list.getOrNull(buttonAt)?.let { act(it.first) }
                        back -> if (up) layer = Layer.None
                        else -> return@handler false
                    }
                }
                Layer.Menu -> when {
                    code == KeyEvent.KEYCODE_DPAD_UP -> if (down) menuAt = (menuAt - 1).coerceAtLeast(0)
                    code == KeyEvent.KEYCODE_DPAD_DOWN -> if (down) menuAt = (menuAt + 1).coerceAtMost(menuRows.size - 1)
                    menuRows.getOrNull(menuAt)?.adjust != null &&
                        (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) -> if (down) {
                        val at = menuAt
                        menuRows[at].adjust?.invoke(if (code == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1, ev.repeatCount)
                        subtitleMenu()
                        menuAt = at
                    }
                    ok -> if (up) {
                        val row = menuRows.getOrNull(menuAt)
                        row?.run?.invoke()
                        if (row?.keepOpen == true) {
                            // The timing and size rows stay open; show their new value.
                            val at = menuAt
                            subtitleMenu()
                            menuAt = at
                        } else layer = Layer.Buttons
                    }
                    back || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT -> if (up || !back) layer = Layer.Buttons
                    else -> return@handler false
                }
            }
            true
        }
        onDispose { activity.keyHandler = null }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    layoutDirection = View.LAYOUT_DIRECTION_LTR
                    player = p
                    useController = false
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    keepScreenOn = true
                    subtitleView?.apply {
                        setApplyEmbeddedStyles(false)
                        setApplyEmbeddedFontSizes(false)
                        setBottomPaddingFraction(0.06f)
                        setStyle(
                            CaptionStyleCompat(
                                AColor.WHITE, AColor.TRANSPARENT, AColor.TRANSPARENT,
                                CaptionStyleCompat.EDGE_TYPE_OUTLINE, AColor.BLACK, null,
                            )
                        )
                    }
                    isFocusable = false
                }.also { view = it }
            },
            modifier = Modifier.fillMaxSize(),
        )
        if (ctrl.error == null && layer == Layer.None &&
            (playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_IDLE || (!rendered && playbackState == Player.STATE_READY && !playing))) {
            PlaybackSkeleton(initial = !rendered, ctrl.opening, ctrl.openingFrom)
        }

        val full = layer != Layer.None
        // Title on top.
        AnimatedVisibility(full, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            Column(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.75f), Color.Transparent)))
                    .padding(start = ScreenPadH, end = ScreenPadH, top = 24.dp, bottom = 40.dp)
            ) {
                Text(ctrl.title, fontSize = 19.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (ctrl.subtitle.isNotBlank()) {
                    Text(ctrl.subtitle, fontSize = 12.sp, color = Soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        // Timeline and buttons at the bottom; the timeline alone while seeking with nothing else open.
        AnimatedVisibility(full || peek, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Column(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))))
                    .padding(start = ScreenPadH, end = ScreenPadH, top = 60.dp, bottom = 26.dp)
            ) {
                Timeline(pos, dur, scrub, focused = layer == Layer.Timeline || (layer == Layer.None && peek), playing, ctrl.intro, ctrl.credits)
                if (full) {
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        actions().forEachIndexed { i, (_, label) ->
                            val on = (layer == Layer.Buttons || layer == Layer.Menu) && i == buttonAt
                            Text(
                                label, fontSize = 12.5.sp,
                                fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                                color = if (on) OnInk else if (layer == Layer.Timeline) Soft else Ink,
                                modifier = Modifier
                                    .background(if (on) Signal else Color.White.copy(alpha = 0.1f), RoundedCornerShape(50))
                                    .padding(horizontal = 16.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
            }
        }

        // Menu on the side.
        if (layer == Layer.Menu) {
            Column(
                Modifier.align(AbsoluteAlignment.CenterRight).padding(end = ScreenPadH).width(280.dp)
                    .background(Color(0xF215161A), RoundedCornerShape(14.dp)).padding(vertical = 12.dp)
            ) {
                Text(menuTitle, fontSize = 13.sp, color = Soft, modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp))
                // Long lists scroll so the chosen row always stays in view.
                val listState = remember(menuTitle) { LazyListState() }
                LaunchedEffect(menuAt, menuTitle) {
                    val first = listState.firstVisibleItemIndex
                    val shown = listState.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
                    when {
                        menuAt < first + 1 -> listState.animateScrollToItem((menuAt - 1).coerceAtLeast(0))
                        menuAt > first + shown - 2 -> listState.animateScrollToItem((menuAt - shown + 2).coerceAtLeast(0))
                    }
                }
                LazyColumn(state = listState, modifier = Modifier.heightIn(max = 330.dp)) {
                itemsIndexed(menuRows) { i, row ->
                    val on = i == menuAt
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp)
                            .background(if (on) Signal else Color.Transparent, RoundedCornerShape(9.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(18.dp)) {
                            if (row.checked) Box(Modifier.size(6.dp).background(if (on) OnInk else Ink, CircleShape))
                        }
                        Column {
                            Text(
                                row.label, fontSize = 13.sp, color = if (on) OnInk else Ink,
                                fontWeight = if (row.checked) FontWeight.Medium else FontWeight.Normal,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            if (on && row.hint != null) Text(row.hint, fontSize = 10.5.sp, color = OnInk.copy(alpha = 0.65f), maxLines = 1)
                        }
                    }
                }
                }
            }
        }

        // Skip the intro / next episode: one small card in the corner, OK acts on it.
        if (layer == Layer.None && !peek) {
            when {
                countdown != null -> CornerCard(
                    "الحلقة الجاية بعد $countdown", ctrl.nextTitle(), "OK شغّلها الحين  ·  رجوع إلغاء",
                )
                skipVisible() -> CornerCard("تخطّي المقدمة", null, "OK")
            }
        }

        // Paused with nothing open: a quiet mark so the screen doesn't look frozen.
        if (!playing && layer == Layer.None && !peek && dur > 0 && p.playbackState == Player.STATE_READY) {
            Box(
                Modifier.align(Alignment.Center).size(56.dp).background(Color.Black.copy(alpha = 0.5f), CircleShape),
                contentAlignment = Alignment.Center,
            ) { PauseGlyph() }
        }

        ctrl.error?.let { msg ->
            val focus = remember { FocusRequester() }
            Column(
                Modifier.align(Alignment.Center).width(640.dp)
                    .background(Color(0xEE1B1D23), RoundedCornerShape(12.dp)).padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(msg, textAlign = TextAlign.Center)
                Spacer(Modifier.height(18.dp))
                Text("صوّر هالشاشة وأرسلها", color = Muted, fontSize = 12.sp)
                Spacer(Modifier.height(12.dp))
                Button(onClick = { nav.pop() }, modifier = Modifier.focusRequester(focus)) { Text("رجوع") }
            }
            LaunchedEffect(msg) { runCatching { focus.requestFocus() } }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.CornerCard(title: String, line: String?, hint: String) {
    Column(
        Modifier.align(AbsoluteAlignment.BottomRight).padding(horizontal = ScreenPadH, vertical = 36.dp).width(280.dp)
            .background(Ink, RoundedCornerShape(12.dp)).padding(horizontal = 18.dp, vertical = 12.dp),
    ) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = OnInk)
        if (line != null) Text(line, fontSize = 11.5.sp, color = OnInk.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
        Text(hint, fontSize = 10.5.sp, color = OnInk.copy(alpha = 0.55f))
    }
}

@Composable
private fun PauseGlyph() {
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(5.dp, 18.dp).background(Ink, RoundedCornerShape(1.dp)))
        Box(Modifier.size(5.dp, 18.dp).background(Ink, RoundedCornerShape(1.dp)))
    }
}

/** A thin bar, left to right: played part, the marker, and the time it would jump to while seeking. */
@Composable
private fun Timeline(pos: Long, dur: Long, scrub: Long?, focused: Boolean, playing: Boolean, intro: LongRange?, credits: Long?) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(Modifier.fillMaxWidth()) {
            val shown = scrub ?: pos
            BoxWithConstraints(Modifier.fillMaxWidth().height(30.dp)) {
                val w = maxWidth
                fun x(ms: Long) = if (dur > 0) w * (ms.toFloat() / dur).coerceIn(0f, 1f) else 0.dp
                // Bubble with the target time while seeking.
                if (scrub != null) {
                    val delta = scrub - pos
                    val sign = if (delta >= 0) "+" else "−"
                    Text(
                        "${clock(scrub)}   $sign${clock(kotlin.math.abs(delta))}", fontSize = 12.sp, color = OnInk,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.offset(x = (x(scrub) - 50.dp).coerceIn(0.dp, w - 120.dp))
                            .background(Ink, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth().height(14.dp), contentAlignment = Alignment.CenterStart) {
                val w = maxWidth
                fun x(ms: Long) = if (dur > 0) w * (ms.toFloat() / dur).coerceIn(0f, 1f) else 0.dp
                val h = if (focused) 5.dp else 3.dp
                Box(Modifier.fillMaxWidth().height(h).background(Color.White.copy(alpha = 0.22f), RoundedCornerShape(3.dp)))
                // Intro and credits, lightly marked.
                intro?.let { Box(Modifier.offset(x = x(it.first)).width(x(it.last) - x(it.first)).height(h).background(Color.White.copy(alpha = 0.18f))) }
                credits?.let { Box(Modifier.offset(x = x(it)).width(w - x(it)).height(h).background(Color.White.copy(alpha = 0.18f))) }
                Box(Modifier.width(x(pos)).height(h).background(Signal.copy(alpha = if (scrub != null) 0.5f else 1f), RoundedCornerShape(3.dp)))
                if (focused) {
                    Box(Modifier.offset(x = x(shown) - 7.dp).size(14.dp).background(Ink, CircleShape))
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth()) {
                Text(clock(shown), fontSize = 12.sp, color = Ink)
                Spacer(Modifier.weight(1f))
                if (dur > 0) Text("-" + clock((dur - shown).coerceAtLeast(0)), fontSize = 12.sp, color = Soft)
            }
        }
    }
}
