@file:OptIn(UnstableApi::class)

package com.hftv.tv.ui

import android.content.Context
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.hftv.tv.HftvApp
import com.hftv.tv.data.BaseItem
import com.hftv.tv.data.EmbyClient
import com.hftv.tv.data.Library
import com.hftv.tv.data.MediaSource
import com.hftv.tv.data.TICKS_PER_MS
import com.hftv.tv.data.episodeLabel
import com.hftv.tv.data.isTextSubtitle
import com.hftv.tv.data.positionTicks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.UUID

/** A lighter picture made by the server: height and video rate. null in its place means the file as it is. */
class Reduced(val height: Int, val bitrate: Int, val label: String)

val ReducedLevels = listOf(
    Reduced(1080, 8_000_000, "1080p · 8 ميغا"),
    Reduced(720, 4_000_000, "720p · 4 ميغا"),
    Reduced(480, 1_500_000, "480p · 1.5 ميغا"),
)

val Speeds = listOf(1f, 1.25f, 1.5f, 1.75f, 2f, 2.25f, 2.5f)

/** 1.5 → "1.5×", 2.0 → "2×" */
fun speedLabel(v: Float) = v.toString().removeSuffix(".0") + "×"

/** One audio or subtitle choice in the player's menus. group = null means "off". */
class TrackChoice(val label: String, val group: Tracks.Group?, val index: Int, val selected: Boolean)

/**
 * Owns the ExoPlayer for one player screen: picks the copy to play (1080p unless asked for 4K),
 * builds stream URLs, picks Arabic subtitles, reports progress to Emby (so the other device can resume),
 * queues the next episode, reads intro and credits markers, and falls back to server-converted audio
 * if the box cannot play the file as-is.
 */
class PlayerController(
    context: Context,
    private val emby: EmbyClient,
    private val appScope: CoroutineScope,
) {
    private data class Meta(val item: BaseItem, val source: MediaSource, val playSessionId: String, val transcoding: Boolean, val level: Reduced?)

    /** Lighter picture chosen for this title (kept per series or movie on this box), or null for the file as it is. */
    private var reduced: Reduced? = null
    /** The user asked for the file as it is, even where the box says it cannot show it. */
    private var asItIs = false
    /** The lighter picture playing now: the user's choice, or made because the box cannot show the file. */
    var level by mutableStateOf<Reduced?>(null)
        private set
    private var reducedKey: String? = null

    /** The same title in 1080p and in 4K (either may be missing). Dubbed copies are not quality copies. */
    private class Copies(val hd: BaseItem?, val uhd: BaseItem?)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val metas = HashMap<String, Meta>()
    private val triedFallback = HashSet<String>()
    private var current: Meta? = null
    private val episodeLists = HashMap<String, List<BaseItem>>()
    private var copies: Copies? = null
    private var progressJob: Job? = null
    private val prefs = context.getSharedPreferences("player", Context.MODE_PRIVATE)

    var title by mutableStateOf("")
        private set
    var subtitle by mutableStateOf("")
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** What is playing now; changes when the next episode starts by itself. */
    var item by mutableStateOf<BaseItem?>(null)
        private set

    /** What was asked for, and from where, for the loading screen: known well before the video is. */
    var opening by mutableStateOf<BaseItem?>(null)
        private set
    var openingFrom by mutableStateOf<Long?>(null)
        private set

    /** Intro to skip, in ms, when Emby found one or the file names a chapter "Intro". */
    var intro by mutableStateOf<LongRange?>(null)
        private set

    /** Where the end credits start, in ms, when the file has a "Credits" chapter. */
    var credits by mutableStateOf<Long?>(null)
        private set

    /** The episodes of the series playing now, in order, for "previous" and "next". */
    var episodes by mutableStateOf<List<BaseItem>>(emptyList())
        private set

    /** "4K" or "1080p" for the copy playing, and whether the other one exists. */
    var quality by mutableStateOf("")
        private set
    var otherQuality by mutableStateOf<String?>(null)
        private set

    /** The file's own size ("1080p"), whatever is chosen. */
    var sourceQuality by mutableStateOf("")
        private set

    /** 0 small, 1 normal, 2 large. */
    var subtitleSize by mutableStateOf(prefs.getInt("subSize", 1))
        private set

    /** Subtitles show this much later (negative: earlier), in ms; kept on this box per file and subtitle. */
    var subtitleDelay by mutableStateOf(0L)
        private set

    /** Back to 1 every time a title is opened; stays from one episode to the next. */
    var speed by mutableStateOf(1f)
        private set

    private val renderers = PlayerRenderers(context).apply { setEnableDecoderFallback(true) }

    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setRenderersFactory(renderers)
        .setLoadControl(loadControl())
        .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(emby.http)))
        .build()
        .apply {
            // Arabic subtitles first whenever the file has them.
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setPreferredTextLanguages("ar")
                .build()
        }

    init {
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val id = mediaItem?.mediaId ?: return
                val prev = current
                if (prev?.item?.Id == id) return
                val next = metas[id] ?: return
                // The previous episode ran to its end (auto) or the user skipped to the next.
                if (prev != null) {
                    val endMs = (prev.item.RunTimeTicks ?: 0L) / TICKS_PER_MS
                    val body = body(prev, endMs, paused = false)
                    appScope.launch { emby.report("/Stopped", body) }
                    appScope.launch { HftvApp.instance.lists.noteStop(prev.item, endMs * TICKS_PER_MS) }
                }
                show(next)
                report("", 0)
                loadSubtitleDelay()
                scope.launch { queueNext(next.item) }
            }

            override fun onTracksChanged(tracks: Tracks) {
                loadSubtitleDelay()
                // No decoder at all for this picture: the sound would play over a black screen.
                if (tracks.containsType(C.TRACK_TYPE_VIDEO) && !tracks.isTypeSupported(C.TRACK_TYPE_VIDEO, true)) {
                    val m = current ?: return
                    if (m.level == null && triedFallback.add("video:" + m.item.Id)) {
                        convert(m, ReducedLevels.first()) { error = "تعذّر التشغيل:\n${it.message}" }
                        return
                    }
                }
                // The box cannot decode this sound itself: the server converts it.
                if (renderers.decodeAudio && tracks.containsType(C.TRACK_TYPE_AUDIO) && !tracks.isTypeSupported(C.TRACK_TYPE_AUDIO)) {
                    val m = current ?: return
                    if (!m.transcoding && triedFallback.add(m.item.Id)) {
                        convert(m, null) { error = "تعذّر تغيير السرعة:\n${it.message}" }
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                report("/Progress", player.currentPosition)
            }

            override fun onPlayerError(e: PlaybackException) {
                val m = current
                val format = (e as? ExoPlaybackException)?.rendererFormat
                val picture = MimeTypes.isVideo(format?.sampleMimeType)
                val failed = { x: Exception -> error = "تعذّر التشغيل:\n${e.errorCodeName}\n${x.message}" }
                if (m != null && m.level == null && (picture || m.transcoding) && triedFallback.add("video:" + m.item.Id)) {
                    // The box cannot show this picture, or keeping it was not enough: the server makes it again.
                    convert(m, ReducedLevels.first(), failed)
                } else if (m != null && !m.transcoding && triedFallback.add(m.item.Id)) {
                    convert(m, null, failed)
                } else {
                    error = "تعذّر التشغيل:\n${e.errorCodeName}\n${e.cause?.message ?: e.message ?: ""}"
                }
            }
        })
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, config: AudioSink.AudioTrackConfig) {
                encodedAudio = !Util.isEncodingLinearPcm(config.encoding)
                matchAudioToSpeed()
            }
        })
        nextSpeed?.let(::chooseSpeed)
        nextSpeed = null
    }

    /** From the same second, with the sound converted by the server; with [to], the picture too. */
    private fun convert(m: Meta, to: Reduced?, failed: (Exception) -> Unit) {
        val pos = player.currentPosition
        val index = player.currentMediaItemIndex
        scope.launch {
            try {
                finish(m, pos)
                val mi = buildMediaItem(m.item, pos * TICKS_PER_MS, transcode = true, isPlayback = true, level = to)
                current = metas[m.item.Id]
                level = current?.level
                player.replaceMediaItem(index, mi)
                player.seekTo(index, pos)
                player.prepare()
                player.play()
                report("", pos)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e)
            }
        }
    }

    /** Ends this stream on the server and waits for it: the account allows only so many at a time. */
    private suspend fun finish(m: Meta, positionMs: Long) {
        emby.report("/Stopped", body(m, positionMs, paused = true))
        if (m.transcoding) emby.stopEncoding(m.playSessionId)
        appScope.launch { HftvApp.instance.lists.noteStop(m.item, positionMs * TICKS_PER_MS) }
    }

    // ---------------------------------------------------------------- speed

    /** The sound is going to the TV still encoded. */
    private var encodedAudio = false

    fun chooseSpeed(v: Float) {
        speed = v
        player.setPlaybackSpeed(v)
        matchAudioToSpeed()
    }

    /** The user moves to another episode by hand: the new player starts at this speed too. */
    fun carrySpeed() { nextSpeed = speed }

    /** Encoded sound only plays at normal speed, so it is decoded for the others; back to 1 gives it back to the TV. */
    private fun matchAudioToSpeed() {
        val decode = speed != 1f
        if (decode == renderers.decodeAudio || (decode && !encodedAudio)) return
        renderers.decodeAudio = decode
        if (current?.transcoding == true || player.playbackState == Player.STATE_IDLE) return
        // Opens the same file again at the same second, so the sound is set up anew.
        player.stop()
        player.prepare()
    }

    suspend fun start(itemId: String, startTicks: Long?) {
        try {
            val asked = emby.item(itemId)
            opening = asked
            val owner = if (asked.Type == "Episode" && asked.SeriesId != null) emby.item(asked.SeriesId) else asked
            val key = Library.providerKey(owner)
            val c = findCopies(owner, key)
            copies = c
            // 1080p unless the user switches; a title that only exists in 4K plays in 4K.
            val item = if (c.hd != null && c.hd.Id != owner.Id) matching(asked, c.hd) ?: asked else asked

            // Dubbed and original copies share progress on the server. If the user watches the other
            // copy, this one's position is not theirs: start at the beginning, and make this the copy.
            // The 1080p and 4K copies count as one copy.
            val versions = HftvApp.instance.versions
            val mine = c.hd ?: owner
            val borrowed = versions.isOtherCopy(key, mine.Id) && (c.uhd == null || versions.isOtherCopy(key, c.uhd.Id))
            if (key != null) appScope.launch { versions.choose(key, mine.Id) }
            // Playing a title puts it back in "continue watching".
            appScope.launch { HftvApp.instance.lists.undismiss(owner.Id, key) }
            val played = item.UserData?.Played == true && !borrowed
            val ownTicks = item.positionTicks
            val resumeTicks = when {
                borrowed -> 0L
                ownTicks > 0 -> ownTicks
                else -> asked.positionTicks
            }
            val startAt = startTicks ?: if (!played && resumeTicks > 0) resumeTicks else 0L
            openingFrom = startAt
            reducedKey = "reduced:" + (key ?: owner.Id)
            val saved = prefs.getInt(reducedKey, -1)
            reduced = ReducedLevels.firstOrNull { it.height == saved }
            asItIs = saved == 0
            play(item, startAt)
            startProgressLoop()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "تعذّر فتح الحلقة:\n${e.message}"
        }
    }

    /** Replaces whatever is playing with [item] from [startTicks]. */
    private suspend fun play(item: BaseItem, startTicks: Long) {
        val mi = buildMediaItem(item, startTicks, transcode = false, isPlayback = true)
        metas.keys.retainAll(setOf(item.Id))
        show(metas.getValue(item.Id))
        player.setMediaItem(mi, startTicks / TICKS_PER_MS)
        player.prepare()
        player.playWhenReady = true
        report("", startTicks / TICKS_PER_MS)
        scope.launch { queueNext(item) }
    }

    private fun show(m: Meta) {
        current = m
        level = m.level
        val i = m.item
        item = i
        title = if (i.Type == "Episode") i.SeriesName ?: i.Name else i.Name
        subtitle = if (i.Type == "Episode") "${i.episodeLabel}  ·  ${i.Name}" else listOfNotNull(i.ProductionYear?.toString()).joinToString()
        intro = introOf(i)
        credits = creditsOf(i)
        val h = m.source.MediaStreams.firstOrNull { it.Type == "Video" }?.Height ?: 0
        quality = qualityLabel(h)
        sourceQuality = quality
        val c = copies
        otherQuality = when {
            c?.hd == null || c.uhd == null -> null
            h >= 2000 -> "1080p"
            else -> "4K"
        }
        i.SeriesId?.let { sid -> episodeLists[sid]?.let { episodes = it } }
    }

    /** Plays the file as it is again ([to] null) or a lighter picture, from the same second; remembered per title. */
    fun chooseReduced(to: Reduced?) {
        val m = current ?: return
        reduced = to
        asItIs = to == null
        reducedKey?.let { prefs.edit().putInt(it, to?.height ?: 0).apply() }
        val pos = player.currentPosition
        scope.launch {
            try {
                finish(m, pos)
                play(m.item, pos * TICKS_PER_MS)
            } catch (e: CancellationException) {
                throw e
            } catch (ex: Exception) {
                error = "تعذّر تغيير الجودة:\n${ex.message}"
            }
        }
    }

    /** Switches between the 1080p and 4K copies, keeping the position; the file plays as it is. */
    fun switchQuality() {
        val c = copies ?: return
        val m = current ?: return
        val toUhd = quality != "4K"
        val owner = (if (toUhd) c.uhd else c.hd) ?: return
        val pos = player.currentPosition
        reduced = null
        asItIs = false
        reducedKey?.let { prefs.edit().remove(it).apply() }
        scope.launch {
            try {
                val target = matching(m.item, owner) ?: return@launch
                finish(m, pos)
                play(target, pos * TICKS_PER_MS)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Stays on the copy that was playing.
            }
        }
    }

    /** The 1080p and 4K copies of a title, by its provider ids. Dubbed copies are left out. */
    private suspend fun findCopies(owner: BaseItem, key: String?): Copies {
        if (dubbed(owner)) return Copies(owner, null)
        val all = key?.let { runCatching { emby.copies(it, owner.Type) }.getOrNull() }.orEmpty()
            .filterNot(::dubbed) + owner
        val chosen = HftvApp.instance.versions
        val hd = all.filterNot(Library::is4K).let { list ->
            list.firstOrNull { it.Id == owner.Id } ?: list.firstOrNull { key != null && !chosen.isOtherCopy(key, it.Id) } ?: list.firstOrNull()
        }
        val uhd = all.filter(Library::is4K).let { list -> list.firstOrNull { it.Id == owner.Id } ?: list.firstOrNull() }
        return Copies(hd, uhd)
    }

    private fun dubbed(i: BaseItem): Boolean =
        Regex("/AAKT/Arabic|dubbed|مدبلج", RegexOption.IGNORE_CASE).containsMatchIn(i.Path ?: "")

    /** [item] itself if [owner] is its movie, otherwise the same episode in the series [owner]. */
    private suspend fun matching(item: BaseItem, owner: BaseItem): BaseItem? {
        if (item.Type != "Episode") return owner
        if (item.SeriesId == owner.Id) return item
        return episodesOf(owner.Id).firstOrNull {
            it.ParentIndexNumber == item.ParentIndexNumber && it.IndexNumber == item.IndexNumber
        }
    }

    private suspend fun episodesOf(seriesId: String): List<BaseItem> =
        episodeLists[seriesId] ?: emby.episodes(seriesId).also { episodeLists[seriesId] = it }

    private suspend fun buildMediaItem(item: BaseItem, startTicks: Long, transcode: Boolean, isPlayback: Boolean, level: Reduced? = null): MediaItem {
        val info = emby.playbackInfo(item.Id, startTicks, isPlayback)
        val src = info.MediaSources.firstOrNull() ?: metas[item.Id]?.source ?: throw IllegalStateException(
            if (info.ErrorCode == "RateLimitExceeded") "فيه أجهزة ثانية تشغّل بنفس الحساب، وقّف واحد منهم وجرّب"
            else "الملف غير متوفر على السيرفر" + (info.ErrorCode?.let { " ($it)" } ?: "")
        )
        val session = info.PlaySessionId ?: UUID.randomUUID().toString().replace("-", "")
        val audioIndex = src.MediaStreams.firstOrNull { it.Type == "Audio" && it.IsDefault }?.Index
            ?: src.MediaStreams.firstOrNull { it.Type == "Audio" }?.Index
        val r = level ?: reduced ?: if (!asItIs && cannotShow(src)) ReducedLevels.first() else null
        val url = when {
            r != null -> emby.reducedUrl(item.Id, src, session, audioIndex, r.height, r.bitrate)
            transcode -> emby.hlsUrl(item.Id, src, session, audioIndex)
            else -> emby.directStreamUrl(item.Id, src, session)
        }
        val converted = transcode || r != null

        // Subtitles inside the file come with it when playing directly. Separate subtitle files
        // (and, for the converted stream, all text subtitles) are added from the server.
        val subs = src.MediaStreams
            .filter { it.Type == "Subtitle" && it.isTextSubtitle && (converted || it.IsExternal) }
            .map { s ->
                val srt = (s.Codec?.lowercase() ?: "") in setOf("srt", "subrip")
                MediaItem.SubtitleConfiguration.Builder(Uri.parse(emby.subtitleUrl(item.Id, src.Id, s)))
                    .setMimeType(if (srt) MimeTypes.APPLICATION_SUBRIP else MimeTypes.TEXT_VTT)
                    .setLanguage(s.Language)
                    .setLabel(s.DisplayTitle ?: s.Title ?: s.Language)
                    .setId("emby-sub-${s.Index}")
                    .build()
            }

        metas[item.Id] = Meta(item, src, session, converted, r)
        return MediaItem.Builder()
            .setUri(url)
            .setMediaId(item.Id)
            .setSubtitleConfigurations(subs)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(displayTitle(item)).build())
            .apply { if (converted) setMimeType(MimeTypes.APPLICATION_M3U8) }
            .build()
    }

    /** Puts the next episode of the series behind the current one, so it can start by itself. */
    private suspend fun queueNext(item: BaseItem) {
        if (item.Type != "Episode" || item.SeriesId == null) return
        try {
            val list = playable(episodesOf(item.SeriesId), item)
            if (current?.item?.SeriesId == item.SeriesId) episodes = list
            val idx = list.indexOfFirst { it.Id == item.Id }
            val next = list.getOrNull(idx + 1) ?: return
            if (idx < 0 || metas.containsKey(next.Id)) return
            val mi = buildMediaItem(next, 0, transcode = false, isPlayback = false)
            player.addMediaItem(mi)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // No next episode queued; the current one still plays.
        }
    }

    /** Specials (season 0) only count when the user is watching one. */
    private fun playable(all: List<BaseItem>, item: BaseItem) =
        if ((item.ParentIndexNumber ?: 1) == 0) all else all.filter { (it.ParentIndexNumber ?: 1) != 0 }

    /** The episode before or after the one playing, or null. */
    fun neighbour(step: Int): BaseItem? {
        val i = item ?: return null
        val idx = episodes.indexOfFirst { it.Id == i.Id }
        return if (idx < 0) null else episodes.getOrNull(idx + step)
    }

    /** The user said no to the next episode: this one plays to its end and stops there. */
    fun cancelNext() {
        val from = player.currentMediaItemIndex + 1
        if (from < player.mediaItemCount) player.removeMediaItems(from, player.mediaItemCount)
    }

    /** Title of the episode queued after this one, if any. */
    fun nextTitle(): String? {
        if (!player.hasNextMediaItem()) return null
        return metas[player.getMediaItemAt(player.nextMediaItemIndex).mediaId]?.item?.let {
            "${it.episodeLabel}  ·  ${it.Name}"
        }
    }

    // ---------------------------------------------------------------- tracks

    fun audioChoices(): List<TrackChoice> = choices(C.TRACK_TYPE_AUDIO)

    /** "Off" first, then every subtitle in the file or on the server. */
    fun subtitleChoices(): List<TrackChoice> {
        val tracks = choices(C.TRACK_TYPE_TEXT)
        val off = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT) || tracks.none { it.selected }
        return listOf(TrackChoice("بدون ترجمة", null, -1, off)) + tracks
    }

    private fun choices(type: Int): List<TrackChoice> {
        val out = ArrayList<TrackChoice>()
        val seen = HashMap<String, Int>()
        for (g in player.currentTracks.groups) {
            if (g.type != type) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                var label = trackLabel(g.getTrackFormat(i), type)
                val n = (seen[label] ?: 0) + 1
                seen[label] = n
                if (n > 1) label = "$label $n"
                out += TrackChoice(label, g, i, g.isTrackSelected(i))
            }
        }
        return out
    }

    private fun trackLabel(f: androidx.media3.common.Format, type: Int): String {
        val lang = f.language?.takeIf { it.isNotBlank() && it != "und" }
        val name = lang?.let { Locale.forLanguageTag(it).getDisplayLanguage(Locale("ar")).takeIf { n -> n.isNotBlank() && n != it } }
            ?: f.label ?: "غير معروف"
        val extra = buildList {
            val l = (f.label ?: "").lowercase()
            if ("forced" in l || f.selectionFlags and C.SELECTION_FLAG_FORCED != 0) add("للمقاطع الأجنبية فقط")
            if ("sdh" in l) add("SDH")
            if (type == C.TRACK_TYPE_AUDIO) when {
                f.channelCount >= 6 -> add("5.1")
                f.channelCount == 2 -> add("ستيريو")
            }
        }
        return (listOf(name) + extra).joinToString("  ·  ")
    }

    fun select(type: Int, choice: TrackChoice) {
        val b = player.trackSelectionParameters.buildUpon()
        val g = choice.group
        if (g == null) {
            b.setTrackTypeDisabled(type, true)
        } else {
            b.setTrackTypeDisabled(type, false)
            b.setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, choice.index))
        }
        player.trackSelectionParameters = b.build()
    }

    fun cycleSubtitleSize() {
        subtitleSize = (subtitleSize + 1) % 3
        prefs.edit().putInt("subSize", subtitleSize).apply()
    }

    private fun delayKey(): String? {
        val id = current?.item?.Id ?: return null
        val g = player.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.isSelected } ?: return null
        val f = (0 until g.length).firstOrNull(g::isTrackSelected)?.let(g::getTrackFormat) ?: return null
        return "subDelay:$id:${f.language}:${f.label}"
    }

    val hasSubtitle: Boolean get() = delayKey() != null

    private fun loadSubtitleDelay() = applyDelay(delayKey()?.let { prefs.getLong(it, 0) } ?: 0)

    fun changeSubtitleDelay(ms: Long) {
        val k = delayKey() ?: return
        applyDelay(ms.coerceIn(-300_000, 300_000))
        prefs.edit().apply { if (subtitleDelay == 0L) remove(k) else putLong(k, subtitleDelay) }.apply()
    }

    private fun applyDelay(ms: Long) {
        subtitleDelay = ms
        renderers.subtitleDelayUs = ms * 1000
    }

    // ---------------------------------------------------------------- reporting

    private fun startProgressLoop() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                delay(10_000)
                if (player.playbackState == Player.STATE_READY) report("/Progress", player.currentPosition)
            }
        }
    }

    private fun body(m: Meta, positionMs: Long, paused: Boolean): JsonObject = buildJsonObject {
        put("ItemId", m.item.Id)
        put("MediaSourceId", m.source.Id)
        put("PlaySessionId", m.playSessionId)
        put("PositionTicks", positionMs.coerceAtLeast(0) * TICKS_PER_MS)
        put("IsPaused", paused)
        put("CanSeek", true)
        put("PlayMethod", if (m.transcoding) "Transcode" else "DirectPlay")
        put("EventName", "TimeUpdate")
    }

    private fun report(event: String, positionMs: Long) {
        val m = current ?: return
        val b = body(m, positionMs, paused = !player.isPlaying)
        appScope.launch { emby.report(event, b) }
    }

    fun release() {
        val m = current
        if (m != null) {
            val pos = player.currentPosition.takeIf { it != C.TIME_UNSET } ?: 0L
            val b = body(m, pos, paused = true)
            appScope.launch {
                emby.report("/Stopped", b)
                if (m.transcoding) emby.stopEncoding(m.playSessionId)
            }
            appScope.launch { HftvApp.instance.lists.noteStop(m.item, pos * TICKS_PER_MS) }
        }
        scope.cancel()
        player.release()
    }

    companion object {
        private var nextSpeed: Float? = null

        /**
         * How much video waits in memory. The player's own limit is 137 MB, more than all the memory some
         * boxes give an app (128 MB): a large file filled it, and the app stopped on the way back.
         */
        fun bufferBytes(): Int = (Runtime.getRuntime().maxMemory() / 4).coerceIn(24L shl 20, 64L shl 20).toInt()

        fun loadControl(): DefaultLoadControl = DefaultLoadControl.Builder().setTargetBufferBytes(bufferBytes()).build()

        /** 10-bit video (common in anime) on a box with no decoder that claims it: it fails, or shows green blocks. */
        private fun cannotShow(src: MediaSource): Boolean {
            val v = src.MediaStreams.firstOrNull { it.Type == "Video" } ?: return false
            if ((v.BitDepth ?: 8) <= 8) return false
            val (mime, profiles) = when (v.Codec?.lowercase()) {
                "h264", "avc" -> MimeTypes.VIDEO_H264 to setOf(CodecProfileLevel.AVCProfileHigh10)
                "hevc", "h265" -> MimeTypes.VIDEO_H265 to setOf(
                    CodecProfileLevel.HEVCProfileMain10, CodecProfileLevel.HEVCProfileMain10HDR10, CodecProfileLevel.HEVCProfileMain10HDR10Plus,
                )
                else -> return false
            }
            return runCatching {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.none { c ->
                    !c.isEncoder && c.supportedTypes.any { it.equals(mime, ignoreCase = true) } &&
                        c.getCapabilitiesForType(mime).profileLevels.any { it.profile in profiles }
                }
            }.getOrDefault(false)
        }

        fun displayTitle(item: BaseItem): String =
            if (item.Type == "Episode") "${item.SeriesName ?: ""}  ·  ${item.episodeLabel}  ${item.Name}" else item.Name

        fun qualityLabel(height: Int) = when {
            height >= 1500 -> "4K"
            height >= 900 -> "1080p"
            height >= 650 -> "720p"
            height > 0 -> "SD"
            else -> ""
        }

        private val introName = Regex("^(intro|opening|op)$", RegexOption.IGNORE_CASE)
        private val creditsName = Regex("^(end ?)?credits$|^outro$|^ending$|^ed$", RegexOption.IGNORE_CASE)

        /** Emby's intro markers, or a chapter the file calls "Intro" up to the chapter after it. */
        fun introOf(i: BaseItem): LongRange? {
            val ch = i.Chapters
            val s = ch.firstOrNull { it.MarkerType == "IntroStart" }
            val e = ch.firstOrNull { it.MarkerType == "IntroEnd" }
            if (s != null && e != null && e.StartPositionTicks > s.StartPositionTicks) {
                return s.StartPositionTicks / TICKS_PER_MS..e.StartPositionTicks / TICKS_PER_MS
            }
            val at = ch.indexOfFirst { introName.matches(it.Name?.trim() ?: "") }
            val next = ch.getOrNull(at + 1) ?: return null
            if (at < 0) return null
            val from = ch[at].StartPositionTicks / TICKS_PER_MS
            val to = next.StartPositionTicks / TICKS_PER_MS
            return if (to - from in 5_000..180_000) from..to else null
        }

        /** A credits marker or chapter in the last quarter of the episode. */
        fun creditsOf(i: BaseItem): Long? {
            val run = (i.RunTimeTicks ?: return null) / TICKS_PER_MS
            val c = i.Chapters.firstOrNull { it.MarkerType == "CreditsStart" }
                ?: i.Chapters.firstOrNull { creditsName.matches(it.Name?.trim() ?: "") }
                ?: return null
            val at = c.StartPositionTicks / TICKS_PER_MS
            return at.takeIf { it >= run * 3 / 4 && run - it > 10_000 }
        }
    }
}
