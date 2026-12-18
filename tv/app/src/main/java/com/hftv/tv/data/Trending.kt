package com.hftv.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * What people watch this week, from TMDB, kept to what this server has. The TMDB key comes from the
 * user's Emby record (or .local/tv-assets/tmdb.txt, outside the source tree); without it there are no trending rows.
 * TMDB gets its own HTTP client so nothing of the Emby session ever goes to it.
 */
class Trending(private val key: String?, private val emby: EmbyClient) {

    @Serializable
    private data class Page(val results: List<Hit> = emptyList())

    @Serializable
    private data class Hit(val id: Long = 0, val media_type: String? = null)

    val available: Boolean get() = !key.isNullOrBlank()

    private val http = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()

    /** [kind]: "all", "movie" or "tv". Titles in TMDB's order, each once (1080p copy preferred). */
    suspend fun week(kind: String, pages: Int = 3): List<BaseItem> {
        val k = key ?: return emptyList()
        val hits = (1..pages).flatMap { p -> fetch(k, kind, p) }
        val wanted = hits.mapIndexedNotNull { i, h ->
            val type = when (h.media_type ?: if (kind == "tv") "tv" else "movie") {
                "movie" -> "Movie"
                "tv" -> "Series"
                else -> null
            }
            type?.let { Triple(it, h.id.toString(), i) }
        }.distinctBy { it.first to it.second }
        val found = wanted.map { it.second }.distinct().chunked(40).flatMap { ids ->
            runCatching {
                emby.shelfItems(mapOf(
                    "AnyProviderIdEquals" to ids.joinToString(",") { "tmdb.$it" },
                    "IncludeItemTypes" to "Movie,Series",
                ))
            }.onFailure { markLoadFailed() }.getOrDefault(emptyList())
        }.filter { Quality.allowedPath(it) }
        val byKey = Library.dedupe(found).groupBy { it.Type to (it.ProviderIds.entries.firstOrNull { e -> e.key.equals("Tmdb", true) }?.value ?: "") }
        return wanted.mapNotNull { (type, id, _) -> byKey[type to id]?.firstOrNull() }
    }

    private suspend fun fetch(key: String, kind: String, page: Int): List<Hit> = withContext(Dispatchers.IO) {
        runCatching {
            // A v4 read token is a long JWT; a v3 key is short and goes in the query.
            val bearer = key.length > 60
            val url = "https://api.themoviedb.org/3/trending/$kind/week?page=$page" + if (bearer) "" else "&api_key=$key"
            val req = Request.Builder().url(url).apply { if (bearer) header("Authorization", "Bearer $key") }.build()
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                emby.json.decodeFromString(Page.serializer(), r.body!!.string()).results
            }
        }.onFailure { markLoadFailed() }.getOrDefault(emptyList())
    }
}
