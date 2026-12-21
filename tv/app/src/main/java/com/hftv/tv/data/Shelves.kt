package com.hftv.tv.data

import android.content.Context
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.time.LocalDate
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/** The browse pages. Home is personal; the others are by kind. */
enum class Page { Home, Lists, Movies, Series, Anime }

/** Where a row's "عرض الكل" card goes: the full grid of that genre, in one [library] or in all of them. */
data class MoreLink(val title: String, val collectionType: String, val genres: String?, val library: String? = null)

/** Notes whether a request failed while a row was loading, so an empty row is not mistaken for "nothing to show". */
class LoadTrace : AbstractCoroutineContextElement(LoadTrace) {
    companion object Key : CoroutineContext.Key<LoadTrace>

    @Volatile var failed = false
}

suspend fun markLoadFailed() {
    coroutineContext[LoadTrace]?.failed = true
}

/** One row of a browse page: its title, and how to fill it (ranked, best first). */
class ShelfSpec(
    val key: String,
    /** Can change once the row loads (e.g. "لأن عجبك Dark"). */
    var title: String,
    val more: MoreLink? = null,
    /** Kept in its own order (newest, a list to follow); every other row is mixed on each visit. */
    val ordered: Boolean = false,
    /**
     * Every title that belongs in the row, when [load] only reads the best of them; null: [load] has them all.
     * Throws when the server does not answer, so a part is never shown as if it were everything.
     */
    private val whole: (suspend () -> List<BaseItem>)? = null,
    /** The server answers differently each time ("more like this"): "عرض الكل" shows the very list the row came from. */
    private val varies: Boolean = false,
    /** Often has nothing to show, so no placeholder is kept for it while it loads. */
    val maybeEmpty: Boolean = false,
    private val load: suspend () -> List<BaseItem>,
) {
    /** How many titles the row had when it was filled; only some of them are on screen. */
    @Volatile var total = 0
        private set
    @Volatile private var first: List<BaseItem>? = null

    /** True when there are more titles than the [shown] ones that [more] does not already lead to. */
    fun hasRest(shown: Int): Boolean = more == null && (whole != null || total > shown)

    /** Best rated first when the row's own order says nothing about the whole list. */
    val restByRating: Boolean get() = whole != null

    /** For "عرض الكل": every title of the row, or null when the server did not answer. */
    suspend fun everything(): List<BaseItem>? = when (val w = whole) {
        // A row made of many requests may have missed one: worth one more try before showing it as everything.
        null -> first ?: read().let { (list, failed) -> if (failed) fill() else list }
        else -> try {
            w()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** The row's titles, or null when it came out empty because the server did not answer: worth another try. */
    suspend fun fill(): List<BaseItem>? {
        val (list, failed) = read()
        total = list.size
        if (varies && list.isNotEmpty()) first = list
        return if (list.isEmpty() && failed) null else list
    }

    /** The row's titles, and whether any request for them failed. */
    private suspend fun read(): Pair<List<BaseItem>, Boolean> {
        val trace = LoadTrace()
        val list = withContext(trace) {
            try {
                load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                trace.failed = true
                emptyList()
            }
        }
        return list to trace.failed
    }
}

/** A different row on each visit: drawn from the best of the ranked list, the higher ones more likely. */
fun mixRow(ranked: List<BaseItem>, show: Int = 60, pool: Int = 120): List<BaseItem> {
    val r = java.util.Random()
    // Each title draws its number once, before sorting: a number that changes while sorting breaks the sort.
    return ranked.take(pool).mapIndexed { i, item -> Math.pow(r.nextDouble(), 1.0 + i / 15.0) to item }
        .sortedByDescending { it.first }
        .take(show).map { it.second }
}

/**
 * The user's taste, from the taste page. It lives in .local/tv-assets/taste.json, outside the source
 * tree, and is packed into the app as an asset; without it Home simply has no personal rows.
 */
@Serializable
data class Taste(
    val love: List<String> = emptyList(),
    val like: List<String> = emptyList(),
    val faded: List<String> = emptyList(),
    val drop: List<String> = emptyList(),
    val want: List<String> = emptyList(),
    val rows: List<TasteRow> = emptyList(),
    /** Loved titles that take turns in the "لأن عجبك …" row, one per day. */
    val because: List<String> = emptyList(),
)

@Serializable
data class TasteRow(
    val key: String,
    val title: String,
    /** Titles the user loves: their "more like this" lists fill the row. */
    val seeds: List<String> = emptyList(),
    /** Hand-picked titles that belong in the row. */
    val picks: List<String> = emptyList(),
    /** A title from the "more like this" lists must have one of these genres (empty: any). */
    val genres: List<String> = emptyList(),
    /** Korean and anime titles are welcome here. */
    val asian: Boolean = false,
)

/** What makes a title good enough for a general row, and how rows are ranked. */
object Quality {

    /** Older titles must be rated higher to show: nothing like a 1985 title rated 4/10. */
    fun passes(i: BaseItem): Boolean {
        val y = i.ProductionYear ?: return false
        val r = i.CommunityRating ?: return false
        return when {
            y >= 2015 -> r >= 6.5
            y >= 2000 -> r >= 7.0
            y >= 1990 -> r >= 7.5
            else -> false
        }
    }

    /** Before 1990: only the very best, and only in the classics row. */
    fun classic(i: BaseItem): Boolean = (i.ProductionYear ?: 9999) < 1990 && (i.CommunityRating ?: 0.0) >= 8.0

    /**
     * Rank within a row: the rating, trusted less when it can't be trusted (a 10/10 nobody has seen,
     * a title out for a few weeks, an obscure title with no artwork), plus a nudge for recent years.
     */
    fun score(i: BaseItem): Double {
        val r = i.CommunityRating ?: return 0.0
        val c = i.CriticRating
        var q = when {
            c != null -> 0.75 * r + 0.25 * c / 10
            i.Type == "Series" -> r
            else -> minOf(r, 7.4) - 0.3
        }
        if (r >= 9.3) q = minOf(q, 6.9)
        premiere(i)?.let { if (it.isAfter(LocalDate.now().minusDays(270))) q = minOf(q, 7.6) }
        if ("Thumb" !in i.ImageTags) q -= 0.5
        if ("Logo" !in i.ImageTags) q -= 0.5
        if (i.Type == "Series") q += when (i.ChildCount ?: 1) { 1 -> 0.0; 2 -> 0.15; else -> 0.25 }
        val y = i.ProductionYear ?: 2000
        return q + ((y - 2012) * 0.06).coerceIn(-0.6, 0.8)
    }

    fun premiere(i: BaseItem): LocalDate? =
        i.PremiereDate?.take(10)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    private val latin = Regex("^[\\u0000-\\u024F\\u1E00-\\u1EFF\\u2000-\\u206F]*$")

    /** Original title in Latin letters: keeps Indian, Arabic and other non-Western titles out of general rows. */
    fun isLatin(i: BaseItem): Boolean = latin.matches(i.OriginalTitle.orEmpty())

    private val kidsRating = Regex("^(TV-Y7?|TV-G|G|[0-9]|1[0-2]|U|PG)$", RegexOption.IGNORE_CASE)
    private val kidsGenres = setOf("Family", "Children", "Kids")

    fun isKids(i: BaseItem): Boolean = kidsRating.matches(i.OfficialRating.orEmpty()) || i.Genres.any { it in kidsGenres }

    /** Folders whose titles may appear in personal rows: no Arabic, Turkish, Hindi or kids libraries. */
    private val allowed = Regex("/(Movies_Hollywood|Movies_4K|Movies_Asian|TVShows_[A-Za-z0-9]+|Anime_TV|Anime_Movies|AAKT/Asian)/")
    private val asianPath = Regex("/(Anime_TV|Anime_Movies|AAKT/Asian|Movies_Asian)/")

    fun allowedPath(i: BaseItem): Boolean = allowed.containsMatchIn(i.Path.orEmpty())
    fun asianPath(i: BaseItem): Boolean = asianPath.containsMatchIn(i.Path.orEmpty())

    /** Letters of the languages the "TV - Asian" library is made of, Indian ones included as the server files them. */
    private val asianLetters = Regex("[\\u0900-\\u109F\\u1100-\\u11FF\\u1780-\\u17FF\\u3040-\\u30FF\\u3130-\\u318F\\u3400-\\u9FFF\\uAC00-\\uD7AF]")

    /** In the libraries that mix every country: the only series worth comparing with the Asian library. */
    fun mixedSeries(i: BaseItem): Boolean = i.Type == "Series" && "/TvShows/" in i.Path.orEmpty()

    /**
     * An Asian series, wherever the server keeps it: the 4K library mixes them in, some under an English
     * name. [asianIds]: provider ids of the Asian library. Anime is a kind of its own, not "Asian".
     */
    fun asianSeries(i: BaseItem, asianIds: Set<String>): Boolean = i.Type == "Series" && (
        "/AAKT/Asian/" in i.Path.orEmpty() || mixedSeries(i) && (
            providerIds(i).any { it in asianIds } ||
                asianLetters.containsMatchIn(i.OriginalTitle.orEmpty()) && i.Genres.none { it == "Animation" || it == "Anime" }))

    fun providerIds(i: BaseItem): List<String> =
        i.ProviderIds.filterKeys { it.lowercase() in setOf("tmdb", "imdb", "tvdb") }.map { (k, v) -> "${k.lowercase()}:$v" }

    private val europe = setOf(
        "France", "Germany", "Spain", "Italy", "Denmark", "Sweden", "Norway", "Finland", "Iceland", "Belgium",
        "Netherlands", "Poland", "Austria", "Switzerland", "Portugal", "Czech Republic", "Czechia", "Greece",
        "Hungary", "Romania", "Luxembourg",
    )

    /** Made mainly in continental Europe (not the UK or Ireland, whose films are in English). */
    fun european(i: BaseItem): Boolean = i.ProductionLocations.firstOrNull() in europe
}

private const val ANIME_SERIES = "TV - Anime"
private const val ANIME_MOVIES = "Movies - Anime"

/** Titles per request when a whole library is read. */
private const val PART = 1000

/** Builds the rows of each page from Emby queries. */
class Shelves(private val context: Context, private val emby: EmbyClient, private val lists: Lists) {

    private class Libs(private val views: List<BaseItem>) {
        fun id(name: String) = views.firstOrNull { it.Name.equals(name, ignoreCase = true) }?.Id
        val movies = listOfNotNull(id("Movies"), id("Movies - 4K"))
        val series = listOfNotNull(id("TV"), id("TV - 4K"))
        val animeSeries = listOfNotNull(id(ANIME_SERIES))
        val animeMovies = listOfNotNull(id(ANIME_MOVIES))
        val asianSeries = listOfNotNull(id("TV - Asian"))
        val dubbed = listOfNotNull(id("TV - Kids Arabic"))
        val dubbedMovies = listOfNotNull(id("Movies - Kids Dubbed"))
    }

    private var libsCache: Libs? = null
    private val libsLock = Mutex()
    private suspend fun libs(): Libs = libsLock.withLock { libsCache ?: Libs(limited { emby.views() }).also { libsCache = it } }

    @Volatile private var asianCache: Set<String>? = null
    private val asianLock = Mutex()

    private suspend fun asianIds(): Set<String> = asianCache ?: asianLock.withLock {
        asianCache ?: try {
            libs().asianSeries.flatMap { limited { emby.titlesOf(it, "Series") } }.flatMap(Quality::providerIds).toSet()
                .also { asianCache = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptySet()   // Folder and original name still tell most of them; asked again for the next row.
        }
    }

    /** Asian series have their own row; every other row, and its "عرض الكل", goes through here. */
    suspend fun withoutAsian(list: List<BaseItem>): List<BaseItem> {
        // A single new episode says nothing about its country: its series does.
        val parents = list.filter { it.Type == "Episode" }.mapNotNull { it.SeriesId }.distinct()
        val series = if (parents.isEmpty()) emptyList() else runCatching { limited { emby.shelfByIds(parents) } }.getOrDefault(emptyList())
        val ids = if ((list + series).any(Quality::mixedSeries)) asianIds() else emptySet()
        val out = series.filter { Quality.asianSeries(it, ids) }.map { it.Id }.toSet()
        return list.filterNot { Quality.asianSeries(it, ids) || (it.Type == "Episode" && it.SeriesId in out) }
    }

    suspend fun libraryId(name: String): String? = libs().id(name)

    /** Personal data comes from the user's Emby record (shared with the iPhone); the packed file is a fallback. */
    private fun personal(name: String, asset: String): String? =
        lists.shared(name) ?: runCatching { context.assets.open(asset).bufferedReader().use { it.readText() } }.getOrNull()

    val taste: Taste? by lazy {
        personal("taste", "taste.json")?.let { runCatching { emby.json.decodeFromString(Taste.serializer(), it) }.getOrNull() }
    }

    /** A watch list to follow in order (the Marvel list before Doomsday), from the marvel.json asset. */
    val marvel: WatchList? by lazy {
        personal("marvel", "marvel.json")?.let { runCatching { emby.json.decodeFromString(WatchList.serializer(), it) }.getOrNull() }
    }

    /** Series id → its first new episode, for "ناطر الجديد": one press plays what is new. */
    val jumpTo = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** "قائمتي": titles the user added, newest first, without what they finished. */
    private suspend fun myList(): List<BaseItem> {
        val ids = lists.mine.values.sortedByDescending { it.at }.map { it.id }
        val items = runCatching { limited { emby.shelfByIds(ids) } }.getOrDefault(emptyList()).associateBy { it.Id }
        return ids.mapNotNull { items[it] }.filter { it.UserData?.Played != true }
    }

    /** "ناطر الجديد": only the series that got something new since the user caught up. */
    private suspend fun waitingNews(): List<BaseItem> = coroutineScope {
        val news = lists.waiting.values.map { w -> async { w.id to runCatching { limited { lists.news(w) } }.getOrNull() } }.awaitAll()
            .filter { it.second != null }
        if (news.isEmpty()) return@coroutineScope emptyList()
        val items = runCatching { limited { emby.shelfByIds(news.map { it.first }) } }.getOrDefault(emptyList()).associateBy { it.Id }
        news.mapNotNull { (id, n) ->
            items[id]?.also { reasons[id] = n!!.first; jumpTo[id] = n.second.Id }
        }
    }

    /** Preserve the order and mark finished entries instead of dropping them. */
    private suspend fun watchList(w: WatchList): List<BaseItem> = coroutineScope {
        val ids = w.items.map { it.id }.distinct()
        val items = runCatching { limited { emby.shelfByIds(ids) } }.getOrDefault(emptyList()).associateBy { it.Id }
        val seasonal = w.items.filter { it.season != null }.map { it.id }.distinct()
        val seasons = seasonal.associateWith { id -> async { runCatching { limited { emby.seasons(id) } }.getOrDefault(emptyList()) } }
            .mapValues { it.value.await() }
        val labels = arrayOf("", "لازم", "إذا عندك وقت", "مو لازم بس مؤثر", "مو لازم بس حلو", "مو لازم")
        val out = LinkedHashMap<String, BaseItem>()
        for (e in w.items) {
            val i = items[e.id] ?: continue
            if (e.id in out) continue
            val finished = e.done || when (val n = e.season) {
                null -> i.UserData?.Played == true
                else -> seasons[e.id]?.firstOrNull { it.IndexNumber == n }?.UserData?.Played == true
            }
            out[e.id] = i
            reasons[i.Id] = listOfNotNull(
                if (finished) "✓ شفته" else null,
                labels.getOrNull(e.prio)?.takeIf { it.isNotEmpty() },
                e.season?.let { "الموسم $it" },
                e.note.takeIf { it.isNotBlank() },
            ).joinToString("  ·  ")
        }
        out.values.toList()
    }

    private val trending by lazy { Trending(personal("tmdb", "tmdb.txt")?.trim(), emby) }

    /** "ترند هالأسبوع": TMDB's week, what this server has, in TMDB's order. */
    private fun trendingSpec(key: String, title: String, kind: String): ShelfSpec? =
        if (!trending.available) null else ShelfSpec(key, title, ordered = true) {
            // Before the numbers are given, so none is missing.
            withoutAsian(trending.week(kind)).also { list ->
                list.forEachIndexed { i, item -> reasons.putIfAbsent(item.Id, "رقم ${i + 1} بالترند هالأسبوع") }
            }
        }

    /** Item id → why it is suggested ("يشبه Dark و Lost"), for personal rows. */
    val reasons = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** At most a few requests at once: the server is shared and the box is small. */
    private val gate = Semaphore(6)

    /** Tries twice: one lost request must not cost a whole row. */
    private suspend fun <T> limited(block: suspend () -> T): T = try {
        gate.withPermit { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (first: Exception) {
        // Gone from the server: asking again gives the same answer.
        if (first is EmbyException && first.code in setOf(400, 404)) throw first
        delay(1500)
        try {
            gate.withPermit { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            markLoadFailed()
            throw e
        }
    }

    fun specs(page: Page): List<ShelfSpec> = when (page) {
        Page.Movies -> movieSpecs()
        Page.Series -> seriesSpecs()
        Page.Anime -> animeSpecs()
        Page.Home -> homeSpecs(false)
        Page.Lists -> homeSpecs(true)
    }

    // ---------------------------------------------------------------- shared helpers

    /** One copy per title (1080p before 4K), and no title twice under different ids. */
    private fun unique(items: List<BaseItem>): List<BaseItem> {
        val seen = HashSet<String>()
        return Library.dedupe(items).filter { seen.add("${it.Name.lowercase()}|${it.ProductionYear}") }
    }

    /** Runs the same query on each library, merges the answers and keeps the ones [keep] accepts. */
    private suspend fun query(
        libIds: List<String>, type: String, q: Map<String, Any?>,
        keep: (BaseItem) -> Boolean = { Quality.passes(it) && Quality.isLatin(it) && !Quality.isKids(it) },
    ): List<BaseItem> = coroutineScope {
        val lists = libIds.map { lib ->
            async {
                runCatching {
                    limited { emby.shelfItems(mapOf("ParentId" to lib, "IncludeItemTypes" to type) + q) }
                }.getOrDefault(emptyList())
            }
        }.awaitAll()
        unique(lists.flatten()).filter(keep).let { if (libIds == libs().asianSeries) it else withoutAsian(it) }
    }

    /** Every title of the libraries that [keep] accepts, read in parts. One failed part fails it all. */
    private suspend fun everyTitle(
        libIds: List<String>, type: String, q: Map<String, Any?> = emptyMap(), keep: (BaseItem) -> Boolean = { true },
    ): List<BaseItem> = coroutineScope {
        libIds.map { lib ->
            async {
                buildList {
                    var start = 0
                    do {
                        val part = limited {
                            emby.gridItems(mapOf("ParentId" to lib, "IncludeItemTypes" to type, "StartIndex" to start, "Limit" to PART) + q)
                        }
                        addAll(part.filter(keep))
                        start += PART
                    } while (part.size == PART)
                }
            }
        }.awaitAll().flatten()
    }

    /** Best titles of the given genres ("Horror|Thriller"), ranked by [Quality.score]. */
    private suspend fun genre(libIds: List<String>, type: String, genres: String?, minRating: Double = 6.5) =
        query(libIds, type, mapOf(
            "Genres" to genres, "MinCommunityRating" to minRating, "MinPremiereDate" to "1990-01-01",
            "SortBy" to "CommunityRating", "SortOrder" to "Descending", "Limit" to 300,
        )).sortedByDescending(Quality::score)

    private fun best(limit: Int): Map<String, Any?> =
        mapOf("SortBy" to "CommunityRating", "SortOrder" to "Descending", "Limit" to limit)

    /** One season and finished, or marked as a mini-series. */
    private fun short(i: BaseItem): Boolean = "Mini-Series" in i.Genres || (i.ChildCount == 1 && i.Status == "Ended")

    private fun genreSpec(key: String, title: String, ct: String, genres: String, load: suspend () -> List<BaseItem>) =
        ShelfSpec(key, title, MoreLink(title, ct, genres), load = load)


    // ---------------------------------------------------------------- movies

    private fun movieSpecs(): List<ShelfSpec> {
        val g: (String, String, String) -> ShelfSpec = { key, title, genres ->
            genreSpec(key, title, "movies", genres) { genre(libs().movies, "Movie", genres) }
        }
        val year = LocalDate.now().year
        val top = listOf(
            ShelfSpec("m:new", "أُضيف حديثاً", ordered = true) {
                // Newest first, as added to the server; only those that pass the quality gate.
                query(libs().movies, "Movie", mapOf(
                    "SortBy" to "DateCreated", "SortOrder" to "Descending", "Limit" to 200, "MinCommunityRating" to 6.5,
                ))
            },
            bestOfYear("Movie", year),
        )
        val rest = listOf(
            g("m:action", "أكشن", "Action"),
            g("m:thriller", "إثارة", "Thriller"),
            g("m:horror", "رعب", "Horror"),
            g("m:crime", "جريمة", "Crime"),
            g("m:mystery", "غموض", "Mystery"),
            g("m:scifi", "خيال علمي", "Science Fiction"),
            g("m:drama", "دراما", "Drama"),
            g("m:comedy", "كوميديا", "Comedy"),
            g("m:war", "حرب وتاريخ", "War|History"),
            g("m:adventure", "مغامرة وفانتازيا", "Adventure|Fantasy"),
            (mapOf("MinCommunityRating" to 7.0, "MinPremiereDate" to "1990-01-01")).let { q ->
                val keep = { i: BaseItem -> Quality.passes(i) && Quality.european(i) && !Quality.isKids(i) }
                ShelfSpec("m:europe", "أوروبي مميز", whole = { unique(everyTitle(libs().movies, "Movie", q, keep)) }) {
                    query(libs().movies, "Movie", q + best(1500), keep).sortedByDescending(Quality::score)
                }
            },
            ShelfSpec("m:classics", "كلاسيكيات", whole = {
                unique(everyTitle(libs().movies, "Movie", mapOf("MinCommunityRating" to 8.0, "MaxPremiereDate" to "1989-12-31")) {
                    Quality.classic(it) && Quality.isLatin(it) && !Quality.isKids(it)
                })
            }) {
                query(libs().movies, "Movie", mapOf(
                    "MinCommunityRating" to 8.0, "MaxPremiereDate" to "1989-12-31",
                    "SortBy" to "CommunityRating", "SortOrder" to "Descending", "Limit" to 200,
                ), keep = { Quality.classic(it) && Quality.isLatin(it) && !Quality.isKids(it) })
                    .sortedByDescending { (it.CommunityRating ?: 0.0) + (it.CriticRating ?: 0.0) / 100 }
            },
        )
        return discover("Movie", top, trendingSpec("m:trend", "ترند الأفلام هالأسبوع", "movie"), rest, year)
    }


    private fun discover(type: String, top: List<ShelfSpec>, trend: ShelfSpec?, rest: List<ShelfSpec>, year: Int,
                         asian: ShelfSpec? = null): List<ShelfSpec> {
        val priorities = listOf("mystery", "horror", "scifi")
        val (featured, other) = rest.partition { it.key.substringAfter(':') in priorities }
        fun pick(name: String) = featured.first { it.key.endsWith(":$name") }
        fun recent(votes: Boolean): ShelfSpec {
            val label = if (votes) "الأكثر تصويتًا" else "الأعلى تقييمًا"
            return ShelfSpec("$type:recent:$votes", "$label · آخر 5 سنوات", ordered = true, varies = true) {
                val catalog = com.hftv.tv.HftvApp.instance.catalog
                if (catalog.entries.isEmpty()) {
                    catalog.prepare(now = true)
                    androidx.compose.runtime.snapshotFlow { catalog.state }.first {
                        it == Catalog.State.Ready || it == Catalog.State.Failed
                    }
                }
                val entries = catalog.entries
                val ids = withContext(kotlinx.coroutines.Dispatchers.Default) {
                    val order = if (votes) compareByDescending<CatalogEntry> { it.votes }.thenByDescending { it.score }
                        else compareByDescending<CatalogEntry> { it.score }.thenByDescending { it.votes }
                    entries.asSequence().filter {
                        it.year in year - 4..year && it.isSeries == (type == "Series") &&
                            !it.anime && !it.dubbed && it.score >= 7.0 && !(it.isSeries && it.region == Region.Asian)
                    }.sortedWith(order).map { it.id.toString() }.take(160).toList()
                }
                val found = limited { emby.shelfByIds(ids) }.associateBy { it.Id }
                withoutAsian(unique(ids.mapNotNull(found::get)).filter {
                    Quality.allowedPath(it) && Quality.passes(it) && Quality.isLatin(it) && !Quality.isKids(it)
                })
            }
        }
        return listOfNotNull(pick("mystery"), recent(true), pick("horror"), top.first(), pick("scifi"),
            recent(false), trend, top.last(), asian) + withYears(other, type, year)
    }

    private fun withYears(rows: List<ShelfSpec>, type: String, year: Int): List<ShelfSpec> =
        withYears(rows, year) { bestOfYear(type, it) }

    private fun withYears(rows: List<ShelfSpec>, year: Int, best: (Int) -> ShelfSpec): List<ShelfSpec> {
        val years = (year - 1 downTo 2020).map(best).iterator()
        return buildList {
            rows.shuffled().forEachIndexed { i, r ->
                add(r)
                if (i % 2 == 1 && years.hasNext()) add(years.next())
            }
            years.forEach { add(it) }
        }
    }

    /** "أفضل أفلام 2023": the year's titles that pass the quality gate, best first. */
    private fun bestOfYear(type: String, year: Int): ShelfSpec {
        val movies = type == "Movie"
        val title = (if (movies) "أفضل أفلام " else "أفضل مسلسلات ") + year
        return ShelfSpec("${if (movies) "m" else "s"}:y$year", title) {
            val l = libs()
            // Early in the year there is too little: the current year also counts the last.
            val years = if (year == LocalDate.now().year && LocalDate.now().monthValue < 4) "${year - 1},$year" else "$year"
            query(if (movies) l.movies else l.series, type, mapOf("Years" to years, "MinCommunityRating" to 6.5, "Limit" to 400))
                .sortedByDescending(Quality::score)
        }
    }

    // ---------------------------------------------------------------- series

    /** The one row for Asian series: the best of them on the page, and every one of them in "عرض الكل". */
    private fun asianSpec() = ShelfSpec("s:asian", "مسلسلات آسيوية", whole = {
        val ids = asianIds()
        unique(everyTitle(libs().asianSeries, "Series") + everyTitle(libs().series, "Series") { Quality.asianSeries(it, ids) })
    }) {
        query(libs().asianSeries, "Series", best(300) + ("MinCommunityRating" to 6.5)) { Quality.passes(it) && !Quality.isKids(it) }
            .sortedByDescending(Quality::score)
    }

    private fun seriesSpecs(): List<ShelfSpec> {
        val g: (String, String, String) -> ShelfSpec = { key, title, genres ->
            genreSpec(key, title, "tvshows", genres) { genre(libs().series, "Series", genres) }
        }
        val year = LocalDate.now().year
        val top = listOf(
            ShelfSpec("s:new", "حلقات جديدة", ordered = true) {
                // Series with new episodes, newest first. Emby groups new episodes under their series.
                val l = libs()
                val lists: List<List<BaseItem>> = coroutineScope {
                    l.series.map { lib ->
                        async { runCatching { limited { emby.latest(lib, 40) } }.getOrDefault(emptyList<BaseItem>()) }
                    }.awaitAll()
                }
                withoutAsian(unique(lists.flatten()).filter { i: BaseItem ->
                    Quality.isLatin(i) && !Quality.isKids(i) && (i.Type != "Series" || Quality.passes(i))
                })
            },
            bestOfYear("Series", year),
        )
        val rest = listOf(
            g("s:drama", "دراما", "Drama"),
            g("s:crime", "جريمة", "Crime"),
            g("s:mystery", "غموض", "Mystery"),
            g("s:scifi", "خيال علمي وفانتازيا", "Science Fiction|Sci-Fi & Fantasy|Fantasy"),
            g("s:horror", "رعب وإثارة", "Horror|Thriller|Suspense"),
            g("s:action", "أكشن ومغامرة", "Action|Adventure|Action & Adventure"),
            g("s:comedy", "كوميديا", "Comedy"),
            g("s:war", "حرب وتاريخ", "War|History|War & Politics"),
            ShelfSpec("s:mini", "مسلسلات قصيرة", whole = { withoutAsian(unique(everyTitle(libs().series, "Series", keep = ::short))) }) {
                query(libs().series, "Series", mapOf(
                    "MinCommunityRating" to 7.3, "MinPremiereDate" to "1990-01-01",
                    "SortBy" to "CommunityRating", "SortOrder" to "Descending", "Limit" to 500,
                ), keep = {
                    Quality.passes(it) && Quality.isLatin(it) && !Quality.isKids(it) && short(it)
                }).sortedByDescending(Quality::score)
            },
            (mapOf("MinCommunityRating" to 8.0, "MinPremiereDate" to "1995-01-01")).let { q ->
                val keep = { i: BaseItem -> Quality.passes(i) && !Quality.isKids(i) && "Sport" !in i.Genres }
                ShelfSpec("s:anime", "أنمي مختار", whole = { unique(everyTitle(libs().animeSeries, "Series", q, keep)) }) {
                    query(libs().animeSeries, "Series", q + best(300), keep).sortedByDescending(Quality::score)
                }
            },
        )
        return discover("Series", top, trendingSpec("s:trend", "ترند المسلسلات هالأسبوع", "tv"), rest, year, asianSpec())
    }

    // ---------------------------------------------------------------- anime

    private val animeOk: (BaseItem) -> Boolean = { Quality.passes(it) && !Quality.isKids(it) }

    private suspend fun anime(libIds: List<String>, type: String, q: Map<String, Any?>, keep: (BaseItem) -> Boolean = animeOk) =
        query(libIds, type, mapOf(
            "MinCommunityRating" to 6.5, "MinPremiereDate" to "1990-01-01",
            "SortBy" to "CommunityRating", "SortOrder" to "Descending", "Limit" to 300,
        ) + q, keep).sortedByDescending(Quality::score)

    private fun animeYear(year: Int) = ShelfSpec("a:y$year", "أفضل أنمي $year") {
        // Early in the year there is too little: the current year also counts the last.
        val years = if (year == LocalDate.now().year && LocalDate.now().monthValue < 4) "${year - 1},$year" else "$year"
        anime(libs().animeSeries, "Series", mapOf("Years" to years))
    }

    /** Katakana or hiragana in the original title: made in Japan. */
    private val kana = Regex("[\\u3040-\\u30FF]")
    private val notAnime = setOf("Game Show", "Reality", "Talk Show", "Documentary")

    /**
     * Anime dubbed in Arabic, series and films. The server keeps it among all the dubbed cartoons, so it is
     * told apart here: the anime libraries have the same title, or its original name is Japanese (much of
     * what was dubbed long ago is not in the anime libraries at all).
     */
    private suspend fun dubbedAnime(): List<BaseItem> = coroutineScope {
        val l = libs()
        suspend fun part(dubbed: List<String>, anime: List<String>, type: String): List<BaseItem> = coroutineScope {
            val known = async { anime.flatMap { limited { emby.titlesOf(it, type) } }.flatMap(Quality::providerIds).toSet() }
            val all = everyTitle(dubbed, type)
            val ids = known.await()
            all.filter { i -> i.Genres.none { it in notAnime } && (kana.containsMatchIn(i.OriginalTitle.orEmpty()) || Quality.providerIds(i).any { it in ids }) }
        }
        val series = async { part(l.dubbed, l.animeSeries, "Series") }
        val movies = async { part(l.dubbedMovies, l.animeMovies, "Movie") }
        // Two dubbed titles can carry the same id by mistake, so only the same name counts as the same title.
        (series.await() + movies.await()).distinctBy { "${it.Type}|${Library.dedupeKey(it)}|${it.Name}" }
    }

    private fun animeSpecs(): List<ShelfSpec> {
        val g: (String, String, String) -> ShelfSpec = { key, title, genres ->
            ShelfSpec(key, title, MoreLink(title, "tvshows", genres, ANIME_SERIES)) {
                anime(libs().animeSeries, "Series", mapOf("Genres" to genres))
            }
        }
        val year = LocalDate.now().year
        val t = taste
        val top = listOfNotNull(
            ShelfSpec("a:new", "حلقات جديدة", ordered = true) {
                unique(libs().animeSeries.flatMap { limited { emby.latest(it, 80) } })
                    .filter { i -> !Quality.isKids(i) && (i.Type != "Series" || Quality.passes(i)) }
            },
            t?.rows?.firstOrNull { it.key == "anime" }?.let { r -> ShelfSpec("a:taste", r.title, varies = true) { tasteRow(r, t) } },
            animeYear(year),
            ShelfSpec("a:top", "الأعلى تقييماً", MoreLink("كل مسلسلات الأنمي", "tvshows", null, ANIME_SERIES)) {
                anime(libs().animeSeries, "Series", mapOf("MinCommunityRating" to 8.0))
            },
            ShelfSpec("a:movies", "أفلام أنمي", MoreLink("كل أفلام الأنمي", "movies", null, ANIME_MOVIES)) {
                anime(libs().animeMovies, "Movie", mapOf("MinCommunityRating" to 7.0))
            },
        )
        val rest = listOf(
            g("a:action", "أكشن", "Action|Martial Arts"),
            g("a:adventure", "مغامرة وفانتازيا", "Adventure|Fantasy|Sci-Fi & Fantasy|Action/Adventure|Action & Adventure"),
            g("a:mystery", "غموض ورعب", "Mystery|Thriller|Suspense|Crime|Horror"),
            g("a:scifi", "خيال علمي", "Science Fiction|Sci-Fi & Fantasy"),
            g("a:drama", "دراما", "Drama"),
            g("a:romance", "رومانسي", "Romance"),
            g("a:comedy", "كوميديا", "Comedy"),
            g("a:sport", "رياضي", "Sport"),
            ShelfSpec("a:short", "أنمي قصير · موسم واحد وخلص", whole = { unique(everyTitle(libs().animeSeries, "Series", keep = ::short)) }) {
                anime(libs().animeSeries, "Series", mapOf("MinCommunityRating" to 7.5, "Limit" to 800),
                    keep = { animeOk(it) && short(it) })
            },
            ShelfSpec("a:old", "أنمي زمان", whole = {
                unique(everyTitle(libs().animeSeries, "Series", mapOf("MaxPremiereDate" to "2007-12-31")))
            }) {
                anime(libs().animeSeries, "Series", mapOf("MinCommunityRating" to 7.5, "MaxPremiereDate" to "2007-12-31"))
            },
            ShelfSpec("a:dubbed", "أنمي مدبلج عربي", whole = ::dubbedAnime) {
                dubbedAnime().filter { (it.CommunityRating ?: 0.0) >= 6.5 }.sortedByDescending(Quality::score)
            },
        )
        return top + withYears(rest, year, ::animeYear)
    }

    // ---------------------------------------------------------------- home (personal)

    /** Titles the user has already seen, by id and by title key, so personal rows only suggest new ones. */
    private class Seen(val ids: Set<String>, val keys: Set<String>, val names: Map<String, String>, val series: Set<String> = emptySet())

    private var seenCache: Seen? = null

    private suspend fun seen(t: Taste): Seen = seenCache ?: run {
        val ids = (t.love + t.like + t.faded + t.drop + t.want + t.because).toSet()
        // Not kept when it failed, so the next row asks again.
        val items = runCatching { limited { emby.shelfByIds(ids) } }.getOrNull() ?: return Seen(ids, emptySet(), emptyMap())
        Seen(ids, items.mapNotNull(Library::providerKey).toSet(), items.associate { it.Id to it.Name },
            items.filter { it.Type == "Series" }.map { it.Id }.toSet())
            .also { seenCache = it }
    }

    /** Not seen, not started, and from a library the user browses. */
    private fun fresh(i: BaseItem, s: Seen): Boolean {
        if (i.Id in s.ids || Library.providerKey(i) in s.keys) return false
        val u = i.UserData
        if (u?.Played == true || (u?.PlayedPercentage ?: 0.0) > 0.0 || (u?.PlaybackPositionTicks ?: 0L) > 0L) return false
        return Quality.allowedPath(i) && !Quality.isKids(i)
    }

    /**
     * A personal row: hand-picked titles, then what Emby finds "more like" the user's favourites.
     * A title that several favourites point to ranks higher; quality breaks ties.
     */
    private suspend fun tasteRow(row: TasteRow, t: Taste): List<BaseItem> = coroutineScope {
        val s = seen(t)
        val picks = async { runCatching { limited { emby.shelfByIds(row.picks) } }.getOrDefault(emptyList()) }
        val similar = row.seeds.map { id -> async { runCatching { limited { emby.similar(id) } }.getOrDefault(emptyList()) } }
        val weight = HashMap<String, Double>()
        val best = LinkedHashMap<String, BaseItem>()
        /** Title key → favourite id → how strongly that favourite points to it. */
        val from = HashMap<String, HashMap<String, Double>>()
        fun add(i: BaseItem, w: Double, seed: String? = null) {
            val k = Library.dedupeKey(i)
            val cur = best[k]
            if (cur == null || (Library.is4K(cur) && !Library.is4K(i))) best[k] = i
            weight[k] = (weight[k] ?: 0.0) + w
            if (seed != null) from.getOrPut(k) { HashMap() }.merge(seed, w, Double::plus)
        }
        picks.await().forEach { add(it, 2.4) }
        row.seeds.zip(similar.awaitAll()).forEach { (seed, list) ->
            list.forEachIndexed { pos, i ->
                if (row.genres.isEmpty() || i.Genres.any { it in row.genres }) add(i, 1.0 / (1 + pos / 6.0), seed)
            }
        }
        val western = withoutAsian(best.values.toList()).map { it.Id }.toSet()
        val ranked = best.entries
            .filter { (_, i) ->
                i.Id in western && fresh(i, s) && Quality.passes(i) && (row.asian || Quality.isLatin(i) || Quality.asianPath(i))
            }
            .sortedByDescending { (k, i) -> weight[k]!! + 0.35 * Quality.score(i) }
        for ((k, i) in ranked) {
            val names = from[k].orEmpty().entries.sortedByDescending { it.value }.mapNotNull { s.names[it.key] }.take(2)
            val why = when {
                names.isNotEmpty() -> "يشبه " + names.joinToString(" و ")
                else -> "اخترته لك"
            }
            reasons.putIfAbsent(i.Id, why)
        }
        ranked.map { it.value }
    }

    private fun homeSpecs(forLists: Boolean): List<ShelfSpec> {
        val t = taste
        val personal = t?.rows?.map { r -> ShelfSpec("h:${r.key}", r.title, varies = true) { tasteRow(r, t) } }.orEmpty()
        val because = t?.because?.takeIf { it.isNotEmpty() }?.let { list ->
            var spec: ShelfSpec? = null
            ShelfSpec("h:because", "لأنك تحب", varies = true) {
                val known = seen(t)
                val shows = list.filter { it in known.series }
                if (shows.isEmpty()) return@ShelfSpec emptyList()
                val seed = shows[LocalDate.now().dayOfYear % shows.size]
                spec?.title = "لأنك تحب ${known.names[seed]}"
                tasteRow(TasteRow("because", "", seeds = listOf(seed)), t).filter { it.Type == "Series" }
            }.also { spec = it }
        }
        val general = listOf(
            ShelfSpec("h:fresh", "جديد ويستاهل") {
                val l = libs()
                val since = LocalDate.now().minusDays(365).toString()
                val q = mapOf("MinPremiereDate" to since, "MinCommunityRating" to 7.0, "Limit" to 200)
                coroutineScope {
                    val m = async { query(l.movies, "Movie", q) }
                    val s = async { query(l.series, "Series", q) }
                    (m.await() + s.await()).sortedByDescending(Quality::score)
                }
            },
            ShelfSpec("h:picks", "مختارات", varies = true) {
                val history = t?.let { seen(it) } ?: Seen(emptySet(), emptySet(), emptyMap())
                val l = libs()
                val q = mapOf(
                    "MinCommunityRating" to 8.0, "MinPremiereDate" to "1990-01-01",
                    "SortBy" to "CommunityRating", "SortOrder" to "Descending", "Limit" to 150,
                )
                coroutineScope {
                    val m = async { query(l.movies, "Movie", q) }
                    val s = async { query(l.series, "Series", q) }
                    (m.await() + s.await()).filter { fresh(it, history) }.shuffled()
                }
            },
        )
        // Once "قائمتي" exists (seeded from this list), it takes this row's place.
        val want = t?.want?.takeIf { it.isNotEmpty() && lists.mine.isEmpty() }?.let { ids ->
            ShelfSpec("h:want", "ودّك تشوفه") {
                runCatching { limited { emby.shelfByIds(ids) } }.getOrDefault(emptyList())
                    .filter { it.UserData?.Played != true }
            }
        }
        val faded = t?.faded?.takeIf { it.isNotEmpty() }?.let { ids ->
            ShelfSpec("h:faded", "عجبتك وما كمّلتها") {
                runCatching { limited { emby.shelfByIds(ids) } }.getOrDefault(emptyList())
                    .filter { it.UserData?.Played != true }
            }
        }
        if (!forLists) return listOfNotNull(trendingSpec("h:trend", "ترند المسلسلات", "tv"), because) + general
        val list = marvel?.let { w -> ShelfSpec("h:marvel", "قائمة مارفل", ordered = true) { watchList(w) } }
        val news = ShelfSpec("h:news", "ناطر الجديد · نزل شي جديد", ordered = true, maybeEmpty = lists.waiting.isEmpty()) { waitingNews() }
        val mine = ShelfSpec("h:mine", "قائمتي", ordered = true, maybeEmpty = lists.mine.isEmpty()) { myList() }
        // One past year's best, movies or series, different on each visit.
        val pastYear = bestOfYear(if (Math.random() < 0.5) "Movie" else "Series", (2020..LocalDate.now().year - 1).random())
        pastYear.title = "من الأرشيف · ${pastYear.title}"
        return listOfNotNull(mine, list, want) + personal + listOfNotNull(pastYear, faded, news)
    }
}


@Serializable
data class WatchList(val release: String = "", val film: String = "", val items: List<WatchEntry> = emptyList())

@Serializable
data class WatchEntry(
    val key: String, val id: String, val season: Int? = null, val prio: Int = 5, val note: String = "", val done: Boolean = false,
)
