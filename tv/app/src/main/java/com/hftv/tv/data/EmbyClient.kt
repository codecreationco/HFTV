package com.hftv.tv.data

import android.os.Build
import com.hftv.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class EmbyException(val code: Int, message: String) : Exception(message)

/** Fields the home screen needs to show a title large: text, rating and provider ids for matching. */
private const val HERO_FIELDS = "Overview,Genres,CommunityRating,OfficialRating,ProductionYear,ProviderIds,Path"
/** What the shelves need on top of the hero: enough to judge quality and to tell copies apart. */
private const val SHELF_FIELDS = "$HERO_FIELDS,OriginalTitle,PremiereDate,CriticRating,ChildCount,ProductionLocations,Status"
private const val GRID_FIELDS =
    "Genres,CommunityRating,OfficialRating,ProductionYear,ProviderIds,Path,OriginalTitle,PremiereDate,CriticRating,ChildCount,ProductionLocations,Status"
private const val PREFS_ID = "hftv"

/** Thin client for the parts of the Emby REST API this app uses. */
class EmbyClient(private val store: SessionStore) {

    val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }
    private val jsonType = "application/json".toMediaType()

    /** One HTTP client for API calls, images and video. Adds the token only for our own server. */
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val req = chain.request()
            val s = store.current
            val b = req.newBuilder().header("X-Emby-Authorization", authHeader(s?.userId))
            if (s != null && req.url.host == s.host) b.header("X-Emby-Token", s.token)
            chain.proceed(b.build())
        }
        .build()

    val deviceId: String get() = store.deviceId
    val session: Session get() = store.current ?: throw EmbyException(401, "not logged in")
    private val userId: String get() = session.userId

    private fun authHeader(uid: String?) =
        "Emby UserId=\"${uid ?: ""}\", Client=\"HFTV\", Device=\"${Build.MODEL}\", " +
            "DeviceId=\"${store.deviceId}\", Version=\"${BuildConfig.VERSION_NAME}\""

    fun url(path: String, query: Map<String, Any?> = emptyMap(), server: String? = null): HttpUrl {
        val base = (server ?: session.server).trimEnd('/')
        val b = "$base/emby$path".toHttpUrl().newBuilder()
        query.forEach { (k, v) -> if (v != null) b.addQueryParameter(k, v.toString()) }
        return b.build()
    }

    private suspend fun exec(req: Request): String = withContext(Dispatchers.IO) {
        http.newCall(req).execute().use { r ->
            val body = r.body?.string() ?: ""
            if (!r.isSuccessful) throw EmbyException(r.code, "HTTP ${r.code}: ${body.take(200)}")
            body
        }
    }

    suspend fun getRaw(path: String, query: Map<String, Any?> = emptyMap(), server: String? = null): String =
        exec(Request.Builder().url(url(path, query, server)).header("Accept", "application/json").build())

    suspend fun postRaw(path: String, query: Map<String, Any?> = emptyMap(), body: String = "", server: String? = null): String {
        sending.incrementAndGet()
        try {
            return exec(Request.Builder().url(url(path, query, server)).post(body.toRequestBody(jsonType)).build())
        } finally {
            sending.decrementAndGet()
        }
    }

    /** What is on its way to the server right now: where the user stopped, changes to their lists. */
    private val sending = AtomicInteger()

    /** Waits until everything is sent, but not for long: called before the app closes. */
    suspend fun finishSending(limitMs: Long = 3_000) {
        withTimeoutOrNull(limitMs) { while (sending.get() > 0) delay(50) }
    }

    suspend inline fun <reified T> get(path: String, query: Map<String, Any?> = emptyMap(), server: String? = null): T =
        json.decodeFromString(getRaw(path, query, server))

    // ---------------------------------------------------------------- auth

    suspend fun publicInfo(server: String): PublicInfo = get("/System/Info/Public", server = server)

    suspend fun login(server: String, user: String, password: String): Session {
        val body = buildJsonObject { put("Username", user); put("Pw", password) }.toString()
        val res: AuthResult = json.decodeFromString(postRaw("/Users/AuthenticateByName", body = body, server = server))
        return Session(server.trimEnd('/'), res.User.Id, res.AccessToken, res.User.Name).also { store.save(it) }
    }

    suspend fun logout() {
        runCatching { postRaw("/Sessions/Logout") }
        store.clear()
    }

    // ---------------------------------------------------------------- browsing

    suspend fun views(): List<BaseItem> = get<ItemsResult>("/Users/$userId/Views").Items

    suspend fun latest(parentId: String, limit: Int = 24): List<BaseItem> =
        get("/Users/$userId/Items/Latest", mapOf(
            "ParentId" to parentId, "Limit" to limit, "ImageTypeLimit" to 1,
            "Fields" to "$HERO_FIELDS,OriginalTitle",
        ))

    suspend fun resume(limit: Int = 30): List<BaseItem> =
        get<ItemsResult>("/Users/$userId/Items/Resume", mapOf(
            "Limit" to limit, "MediaTypes" to "Video", "ImageTypeLimit" to 1,
            "Fields" to "$HERO_FIELDS,MediaSources",
        )).Items

    suspend fun nextUp(limit: Int = 30, seriesId: String? = null): List<BaseItem> =
        get<ItemsResult>("/Shows/NextUp", mapOf(
            "UserId" to userId, "Limit" to limit, "SeriesId" to seriesId, "ImageTypeLimit" to 1,
            "Fields" to "$HERO_FIELDS,MediaSources",
        )).Items

    suspend fun items(
        parentId: String?, types: String?, sortBy: String, sortOrder: String,
        start: Int, limit: Int, recursive: Boolean = true, genres: String? = null,
    ): ItemsResult = get("/Users/$userId/Items", mapOf(
        "ParentId" to parentId, "IncludeItemTypes" to types, "Recursive" to recursive, "Genres" to genres,
        "SortBy" to sortBy, "SortOrder" to sortOrder, "StartIndex" to start, "Limit" to limit,
        "ImageTypeLimit" to 1, "Fields" to "ProductionYear,ProviderIds,Path,OriginalTitle,Genres",
    ))

    /** One query for a shelf: [query] holds Emby's filters (ParentId, Genres, MinCommunityRating…). */
    suspend fun shelfItems(query: Map<String, Any?>): List<BaseItem> =
        get<ItemsResult>("/Users/$userId/Items", mapOf(
            "Recursive" to true, "ImageTypeLimit" to 1, "EnableUserData" to true, "Fields" to SHELF_FIELDS,
        ) + query).Items

    /** Like [shelfItems] for long lists: without the descriptions, and in an order that holds from part to part. */
    suspend fun gridItems(query: Map<String, Any?>): List<BaseItem> =
        shelfItems(mapOf("Fields" to GRID_FIELDS, "SortBy" to "DateCreated,SortName", "SortOrder" to "Descending") + query)

    /** Movies and series whose name matches, best match first. */
    suspend fun search(term: String): List<BaseItem> =
        shelfItems(mapOf("SearchTerm" to term, "IncludeItemTypes" to "Movie,Series", "Limit" to 60))

    /** Only names and provider ids, for comparing whole libraries. */
    suspend fun titlesOf(parentId: String, type: String): List<BaseItem> =
        get<ItemsResult>("/Users/$userId/Items", mapOf(
            "ParentId" to parentId, "IncludeItemTypes" to type, "Recursive" to true, "Fields" to "ProviderIds",
            "EnableImages" to false, "EnableUserData" to false, "Limit" to 6000,
        )).Items

    /**
     * A part of every movie and series there is, with only what Catalog needs. [read] takes it as it arrives,
     * on the calling thread, which Catalog keeps at a low priority.
     */
    fun <T> catalogPage(start: Int, limit: Int, read: (java.io.Reader) -> T): T {
        val u = url("/Users/$userId/Items", mapOf(
            "Recursive" to true, "IncludeItemTypes" to "Movie,Series", "StartIndex" to start, "Limit" to limit,
            "SortBy" to "DateCreated", "SortOrder" to "Descending", "EnableImages" to false, "EnableUserData" to false,
            "Fields" to "ProviderIds,Path,Genres,CriticRating,ProductionYear,OriginalTitle,ProductionLocations",
        ))
        return http.newCall(Request.Builder().url(u).header("Accept", "application/json").build()).execute().use { r ->
            val body = r.body
            if (!r.isSuccessful || body == null) throw EmbyException(r.code, "HTTP ${r.code}")
            read(body.charStream())
        }
    }

    /** Emby's "more like this" for a movie or series. */
    suspend fun similar(id: String, limit: Int = 24): List<BaseItem> =
        get<ItemsResult>("/Items/$id/Similar", mapOf(
            "UserId" to userId, "Limit" to limit, "ImageTypeLimit" to 1, "Fields" to SHELF_FIELDS,
        )).Items

    /** Several items with everything a shelf card and the hero need. */
    suspend fun shelfByIds(ids: Collection<String>): List<BaseItem> =
        if (ids.isEmpty()) emptyList() else shelfItems(mapOf("Ids" to ids.joinToString(",")))

    /** Titles by id, with what a "continue watching" card needs. */
    suspend fun resumeByIds(ids: Collection<String>): List<BaseItem> =
        if (ids.isEmpty()) emptyList()
        else get<ItemsResult>("/Users/$userId/Items", mapOf(
            "Ids" to ids.joinToString(","), "ImageTypeLimit" to 1, "Fields" to "$HERO_FIELDS,MediaSources",
        )).Items

    /** Several items in one call, e.g. the series behind a list of episodes. */
    suspend fun itemsByIds(ids: Collection<String>): List<BaseItem> =
        if (ids.isEmpty()) emptyList()
        else get<ItemsResult>("/Users/$userId/Items", mapOf("Ids" to ids.joinToString(","), "Fields" to "ProviderIds,Path")).Items

    // ---------------------------------------------------------------- app settings on the server

    /** The app keeps its own small settings record in the user's Emby display preferences, so devices share it. */
    suspend fun appPrefs(): JsonObject =
        json.parseToJsonElement(getRaw("/DisplayPreferences/$PREFS_ID", mapOf("UserId" to userId, "Client" to PREFS_ID))) as JsonObject

    suspend fun saveAppPrefs(prefs: JsonObject) {
        postRaw("/DisplayPreferences/$PREFS_ID", mapOf("UserId" to userId, "Client" to PREFS_ID), prefs.toString())
    }

    suspend fun item(id: String): BaseItem = get("/Users/$userId/Items/$id")

    /** Every copy of a title across libraries (1080p, 4K, dubbed), by a provider key such as "tmdb:70523". */
    suspend fun copies(providerKey: String, type: String): List<BaseItem> =
        get<ItemsResult>("/Users/$userId/Items", mapOf(
            "AnyProviderIdEquals" to providerKey.replace(':', '.'), "IncludeItemTypes" to type,
            "Recursive" to true, "Fields" to "Path,ProviderIds,MediaSources",
        )).Items

    suspend fun seasons(seriesId: String): List<BaseItem> =
        get<ItemsResult>("/Shows/$seriesId/Seasons", mapOf("UserId" to userId)).Items

    suspend fun episodes(seriesId: String, seasonId: String? = null): List<BaseItem> =
        get<ItemsResult>("/Shows/$seriesId/Episodes", mapOf(
            "UserId" to userId, "SeasonId" to seasonId, "Fields" to "Overview,Path,Chapters",
        )).Items

    // ---------------------------------------------------------------- playback

    suspend fun playbackInfo(itemId: String, startTicks: Long, isPlayback: Boolean): PlaybackInfo {
        val body = buildJsonObject { put("UserId", userId) }.toString()
        return json.decodeFromString(postRaw("/Items/$itemId/PlaybackInfo", mapOf(
            "UserId" to userId, "StartTimeTicks" to startTicks, "IsPlayback" to isPlayback,
            "AutoOpenLiveStream" to isPlayback, "MaxStreamingBitrate" to 200_000_000,
        ), body))
    }

    /** event: "" (start), "/Progress" or "/Stopped". Failures are ignored: playback must not stop for this. */
    suspend fun report(event: String, body: JsonObject) {
        runCatching { postRaw("/Sessions/Playing$event", body = body.toString()) }
    }

    suspend fun stopEncoding(playSessionId: String) {
        runCatching {
            exec(Request.Builder().url(url("/Videos/ActiveEncodings", mapOf(
                "DeviceId" to deviceId, "PlaySessionId" to playSessionId,
            ))).delete().build())
        }
    }

    fun directStreamUrl(itemId: String, src: MediaSource, playSessionId: String): String {
        val container = (src.Container ?: "mkv").substringBefore(',')
        return url("/Videos/$itemId/stream.$container", mapOf(
            "Static" to true, "MediaSourceId" to src.Id, "PlaySessionId" to playSessionId, "DeviceId" to deviceId,
        )).toString()
    }

    /** Fallback when the TV cannot play the file as-is: keep the video, convert audio to AAC, serve as HLS. */
    fun hlsUrl(itemId: String, src: MediaSource, playSessionId: String, audioIndex: Int?): String =
        url("/Videos/$itemId/master.m3u8", mapOf(
            "MediaSourceId" to src.Id, "PlaySessionId" to playSessionId, "DeviceId" to deviceId,
            "VideoCodec" to "h264,hevc", "AudioCodec" to "aac", "AudioStreamIndex" to audioIndex,
            "MaxAudioChannels" to 6, "TranscodingMaxAudioChannels" to 6,
            "AllowVideoStreamCopy" to true, "AllowAudioStreamCopy" to false,
            "SegmentContainer" to "ts", "MinSegments" to 1, "BreakOnNonKeyFrames" to true,
        )).toString()

    /**
     * The picture made again by the server at a lower size and rate, as plain 8-bit H.264. Lighter on the
     * connection, and it plays files the box shows badly (green blocks on some 10-bit encodes).
     */
    fun reducedUrl(itemId: String, src: MediaSource, playSessionId: String, audioIndex: Int?, maxHeight: Int, bitrate: Int): String =
        url("/Videos/$itemId/master.m3u8", mapOf(
            "MediaSourceId" to src.Id, "PlaySessionId" to playSessionId, "DeviceId" to deviceId,
            "VideoCodec" to "h264", "AudioCodec" to "aac", "AudioStreamIndex" to audioIndex,
            "MaxHeight" to maxHeight, "MaxWidth" to maxHeight * 16 / 9, "VideoBitrate" to bitrate,
            "MaxAudioChannels" to 2, "TranscodingMaxAudioChannels" to 2, "AudioBitrate" to 192_000,
            "AllowVideoStreamCopy" to false, "AllowAudioStreamCopy" to false,
            "SegmentContainer" to "ts", "MinSegments" to 1, "BreakOnNonKeyFrames" to true,
        )).toString()

    fun subtitleUrl(itemId: String, sourceId: String, stream: MediaStream): String {
        val codec = stream.Codec?.lowercase() ?: ""
        val ext = if (codec == "srt" || codec == "subrip") "srt" else "vtt"
        return url("/Videos/$itemId/$sourceId/Subtitles/${stream.Index}/Stream.$ext").toString()
    }

    fun imageUrl(
        itemId: String, type: String, tag: String?, maxHeight: Int? = null, maxWidth: Int? = null, index: Int? = null,
    ): String = url("/Items/$itemId/Images/$type" + (index?.let { "/$it" } ?: ""), mapOf(
        "tag" to tag, "maxHeight" to maxHeight, "maxWidth" to maxWidth, "quality" to 85,
    )).toString()
}
