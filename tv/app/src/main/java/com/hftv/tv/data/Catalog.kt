package com.hftv.tv.data

import android.content.Context
import android.os.Process
import android.util.JsonReader
import android.util.JsonToken
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.Reader
import java.util.Locale
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream

/** Where a title comes from. Anime is a kind of its own, so it has no place here. */
enum class Region(val label: String) { Foreign("أجنبي"), Arabic("عربي"), Asian("آسيوي"), Hindi("هندي"), Turkish("تركي") }

enum class TitleKind(val label: String) { Movie("فلم"), Series("مسلسل"), Anime("أنمي") }

/** One movie or series of the library, as small as searching needs it: there are about 50,000 of them. */
class CatalogEntry(
    val id: Long,
    val name: String,
    /** Only where it differs from [name]. */
    val original: String?,
    val isSeries: Boolean,
    var anime: Boolean,
    var region: Region,
    /** Bit n is set when the title is of Genres.all[n]. */
    val genres: Int,
    val year: Int,
    /** The title's provider key (see [keyCode]), 0 without one; copies of a title share it. */
    val key: Long,
    val fourK: Boolean,
    val dubbed: Boolean,
    val documentary: Boolean,
    /** 0 is the newest on the server. */
    val recency: Int,
    val imdbId: Int,
    /** 0–100, or -1. */
    val critic: Int,
    /** IMDb's average times ten, and how many voted; 0 votes: not rated. */
    var imdbTenths: Int = 0,
    var votes: Int = 0,
) {
    /** Our rating; NaN when too few people rated the title. */
    var score: Double = Double.NaN

    val kind: TitleKind get() = if (anime) TitleKind.Anime else if (isSeries) TitleKind.Series else TitleKind.Movie

    /** Movies and series are numbered apart on TMDB, so the type is part of a title's identity. */
    val group: Any get() = if (key != 0L) (if (isSeries) -key else key) else "$isSeries|$name|$year"

    fun rate() {
        score = Rating.score(this)
    }

    companion object {
        /** "tmdb:123" as a number: the provider in the top bits, then its id. */
        fun keyCode(key: String?): Long {
            if (key == null) return 0
            val at = key.indexOf(':')
            val provider = when (key.substring(0, at)) { "tmdb" -> 1L; "imdb" -> 2L; else -> 3L }
            val value = key.substring(at + 1)
            val number = if (value.length <= 15) value.toLongOrNull()?.takeIf { it >= 0 } else null
            return if (number != null) (provider shl 56) or number
            else ((provider or 8L) shl 56) or (value.hashCode().toLong() and 0xFFFFFFFFL)
        }
    }
}

/** The server names genres in several languages and spellings; these are the ones the app shows. Same list on the iPhone. */
object Genres {
    val all: List<Pair<String, List<String>>> = listOf(
        "دراما" to listOf("Drama", "دراما"),
        "كوميديا" to listOf("Comedy", "كوميديا", "كوميدي", "喜剧"),
        "أكشن" to listOf("Action", "Action & Adventure", "Action/Adventure", "Martial Arts", "حركة", "فعل", "حركة ومغامرة"),
        "مغامرة" to listOf("Adventure", "Action & Adventure", "Action/Adventure", "مغامرة", "حركة ومغامرة"),
        "إثارة" to listOf("Thriller", "Suspense", "إثارة", "قصة مثيرة", "تشويق وإثارة"),
        "رعب" to listOf("Horror", "رعب"),
        "غموض" to listOf("Mystery", "Misterio", "غموض"),
        "جريمة" to listOf("Crime", "Film-Noir", "جريمة"),
        "خيال علمي" to listOf("Science Fiction", "Sci-Fi", "Sci-Fi & Fantasy", "خيال علمي", "خيال علمي وفانتازيا"),
        "فانتازيا" to listOf("Fantasy", "Sci-Fi & Fantasy", "فانتازيا", "خيال علمي وفانتازيا"),
        "رومانسي" to listOf("Romance", "رومانسي", "رومنسية"),
        "تاريخي" to listOf("History", "تاريخ", "تاريخي"),
        "حرب" to listOf("War", "War & Politics", "حرب", "حرب وسياسة"),
        "سيرة ذاتية" to listOf("Biography", "سيرة ذاتية"),
        "رسوم متحركة" to listOf("Animation", "Anime", "رسوم متحركة", "صور متحركة", "动画"),
        "عائلي" to listOf("Family", "عائلي", "للعائلة"),
        "أطفال" to listOf("Children", "أطفال"),
        "مسلسل قصير" to listOf("Mini-Series"),
        "وثائقي" to listOf("Documentary", "وثائقي"),
        "رياضة" to listOf("Sport"),
        "موسيقى" to listOf("Music", "Musical", "موسيقى"),
        "ويسترن" to listOf("Western", "غربي"),
        "واقع ومسابقات" to listOf("Reality", "Reality-TV", "Game Show", "تلفزيون الحقيقة", "واقع"),
        "برامج حوارية" to listOf("Talk Show", "Talk", "News", "حوار", "عرض ناطق"),
        "طبخ وسفر" to listOf("Food", "Travel", "Home and Garden"),
    )

    val bits: Map<String, Int> = HashMap<String, Int>().also { m ->
        all.forEachIndexed { n, g -> g.second.forEach { w -> m[w] = (m[w] ?: 0) or (1 shl n) } }
    }
}

/**
 * Our rating, the same as on the iPhone. IMDb's average is only as good as the number of people behind
 * it, so every title starts at the average of its own kind and moves to its IMDb rating as votes come
 * in. How many votes that takes depends on the kind: an Arabic series never gets the votes of a
 * Hollywood movie. Critics, where the server has them, weigh one fifth.
 */
object Rating {
    private const val FEWEST_VOTES = 20

    /** Set from the real vote counts of the library (December 2026): votes needed, average of movies, of series. */
    private enum class Scale(val votes: Double, val movie: Double, val series: Double) {
        Foreign(5000.0, 6.2, 7.0), Documentary(1500.0, 6.9, 7.1), Arabic(300.0, 5.9, 6.8), Asian(700.0, 6.5, 7.1),
        Hindi(3000.0, 6.3, 6.8), Turkish(500.0, 6.1, 6.1), Anime(500.0, 6.75, 6.75),
    }

    private fun scale(e: CatalogEntry): Scale = if (e.anime) Scale.Anime else when (e.region) {
        Region.Arabic -> Scale.Arabic
        Region.Asian -> Scale.Asian
        Region.Hindi -> Scale.Hindi
        Region.Turkish -> Scale.Turkish
        Region.Foreign -> if (e.documentary) Scale.Documentary else Scale.Foreign
    }

    fun score(e: CatalogEntry): Double {
        if (e.votes < FEWEST_VOTES) return Double.NaN
        val s = scale(e)
        val weighted = (e.imdbTenths / 10.0 * e.votes + (if (e.isSeries) s.series else s.movie) * s.votes) / (e.votes + s.votes)
        return if (e.critic < 0 || s == Scale.Arabic) weighted else 0.8 * weighted + 0.2 * e.critic / 10
    }
}

/**
 * The whole library as a light list on the box, with our rating: custom search runs on it, so any mix of
 * choices answers at once. Read again from the server once a day, IMDb's public ratings once a week,
 * on a thread of low priority and never while something plays.
 */
class Catalog(
    context: Context, private val emby: EmbyClient, private val session: SessionStore, private val scope: CoroutineScope,
) {
    enum class State { Empty, Loading, Ready, Failed }

    var state by mutableStateOf(State.Empty)
        private set

    /** How much of the library has arrived, 0–100, the first time it is read. */
    var percent by mutableIntStateOf(0)
        private set

    /** Compose state, so posters on screen get their rating when the list arrives. */
    private var loaded by mutableStateOf(Loaded(emptyList()))
    val entries: List<CatalogEntry> get() = loaded.entries

    /** Set while the player is on screen: reading waits. */
    @Volatile var held = false

    private class Loaded(val entries: List<CatalogEntry>) {
        private val byId = entries.sortedBy { it.id }
        fun find(id: Long): CatalogEntry? = byId.binarySearchBy(id) { it.id }.let { if (it >= 0) byId[it] else null }
    }

    private val prefs = context.getSharedPreferences("catalog", Context.MODE_PRIVATE)
    private val listFile = File(context.filesDir, "catalog.bin")
    private val imdbFile = File(context.cacheDir, "imdb-ratings.tsv.gz")
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "catalog")
    }.asCoroutineDispatcher()

    private var job: Job? = null
    private var owner: String? = null
    private var rush = false

    fun entry(id: String): CatalogEntry? = id.toLongOrNull()?.let(loaded::find)

    /**
     * Loads what is saved, then refreshes it when it is old. Cheap to call often.
     * [now]: the user is waiting for it; otherwise the pages of the app load first.
     */
    fun prepare(now: Boolean = false) {
        val user = session.current?.userId ?: return
        if (owner != user) {
            job?.cancel()
            job = null
            owner = user
            loaded = Loaded(emptyList())
            state = State.Empty
        }
        if (now) rush = true
        if (job?.isActive == true) return
        job = scope.launch { refresh(user) }
    }

    private suspend fun refresh(user: String) {
        try {
            if (entries.isEmpty()) {
                state = State.Loading
                percent = 0
                // A saved list that cannot be read is simply made again.
                withContext(worker) { runCatching { load(user) }.getOrNull()?.let(::Loaded) }?.let(::show)
            }
            if (entries.isNotEmpty() && !isOld(user)) return
            var waited = 0
            while (!rush && waited < 25) { delay(1000); waited++ }
            show(withContext(worker) { Loaded(build(user)) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (entries.isEmpty()) state = State.Failed
        } finally {
            rush = false
        }
    }

    private fun show(l: Loaded) {
        loaded = l
        state = State.Ready
    }

    // ---------------------------------------------------------------- files

    private fun age(f: File): Long = if (f.exists()) System.currentTimeMillis() - f.lastModified() else Long.MAX_VALUE

    private fun isOld(user: String): Boolean {
        if (age(listFile) > DAY || prefs.getString("for", null) != "$VERSION:$user") return true
        // Without IMDb's file the list has no ratings: ask again, but not at every start.
        return !prefs.getBoolean("rated", false) && System.currentTimeMillis() - prefs.getLong("asked", 0) > 3 * HOUR
    }

    private fun load(user: String): List<CatalogEntry>? {
        if (prefs.getString("for", null) != "$VERSION:$user" || !listFile.exists()) return null
        return DataInputStream(listFile.inputStream().buffered(1 shl 16)).use { d ->
            if (d.readInt() != VERSION) return null
            List(d.readInt()) { n ->
                val flags = d.readInt()
                // Arguments are read in the order save() wrote them.
                CatalogEntry(
                    id = d.readLong(), name = d.readUTF(), original = if (flags and 1 != 0) d.readUTF() else null,
                    isSeries = flags and 2 != 0, anime = flags and 4 != 0, region = Region.entries[flags shr 8],
                    genres = d.readInt(), year = d.readInt(), key = d.readLong(),
                    fourK = flags and 8 != 0, dubbed = flags and 16 != 0, documentary = flags and 32 != 0,
                    recency = n, imdbId = d.readInt(), critic = d.readInt(), imdbTenths = d.readInt(), votes = d.readInt(),
                ).also { it.rate() }
            }
        }
    }

    private fun save(user: String, all: List<CatalogEntry>, rated: Boolean) {
        fun bit(on: Boolean, n: Int) = if (on) n else 0
        val tmp = File(listFile.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered(1 shl 16)).use { d ->
            d.writeInt(VERSION)
            d.writeInt(all.size)
            for (e in all) {
                d.writeInt(
                    bit(e.original != null, 1) or bit(e.isSeries, 2) or bit(e.anime, 4) or bit(e.fourK, 8) or
                        bit(e.dubbed, 16) or bit(e.documentary, 32) or (e.region.ordinal shl 8)
                )
                d.writeLong(e.id)
                d.writeUTF(e.name)
                e.original?.let(d::writeUTF)
                d.writeInt(e.genres)
                d.writeInt(e.year)
                d.writeLong(e.key)
                d.writeInt(e.imdbId)
                d.writeInt(e.critic)
                d.writeInt(e.imdbTenths)
                d.writeInt(e.votes)
            }
        }
        if (!tmp.renameTo(listFile)) throw IOException("catalog")
        prefs.edit().putString("for", "$VERSION:$user").putBoolean("rated", rated)
            .putLong("asked", System.currentTimeMillis()).apply()
    }

    // ---------------------------------------------------------------- reading the library

    private suspend fun build(user: String): List<CatalogEntry> {
        // Without IMDb's file titles are still found, only without a rating.
        if (age(imdbFile) > 7 * DAY) runCatching { downloadImdb() }
        val all = ArrayList<CatalogEntry>(52_000)
        val seen = HashSet<Long>(70_000)
        var start = 0
        while (true) {
            while (held) delay(3000)
            val page = readPage(start, all, seen)
            start += PAGE
            if (page.total > 0) {
                val p = (start * 100L / page.total).toInt().coerceIn(1, 99)
                withContext(Dispatchers.Main) { percent = p }
            }
            if (page.count < PAGE) break
        }
        if (all.isEmpty()) throw EmbyException(0, "ما وصلت المكتبة")
        shareRegions(all)
        // A broken file is no use next time either.
        val rated = runCatching { readRatings(all) }.onFailure { imdbFile.delete() }.getOrDefault(false)
        all.forEach { it.rate() }
        // No room to keep it: it still works until the app is closed.
        runCatching { save(user, all, rated) }
        return all
    }

    private class PageRead(val count: Int, val total: Int)

    /** One part of the library, read straight from the connection: as one text it would not fit a small box's memory. */
    private suspend fun readPage(start: Int, all: ArrayList<CatalogEntry>, seen: HashSet<Long>): PageRead {
        var failures = 0
        while (true) {
            try {
                // A page that breaks half way leaves nothing behind.
                val got = ArrayList<CatalogEntry>(PAGE)
                val read = emby.catalogPage(start, PAGE) { parse(it, all.size, got) }
                for (e in got) if (seen.add(e.id)) all.add(e)
                return read
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (++failures == 3) throw e
                delay(3000L * failures)
            }
        }
    }

    private fun parse(from: Reader, first: Int, out: ArrayList<CatalogEntry>): PageRead {
        var count = 0
        var total = 0
        JsonReader(from).use { r ->
            r.beginObject()
            while (r.hasNext()) when (r.nextName()) {
                "Items" -> {
                    r.beginArray()
                    while (r.hasNext()) {
                        count++
                        item(r, first + out.size)?.let(out::add)
                    }
                    r.endArray()
                }
                "TotalRecordCount" -> total = r.nextInt()
                else -> r.skipValue()
            }
            r.endObject()
        }
        return PageRead(count, total)
    }

    private fun JsonReader.text(): String? = if (peek() == JsonToken.NULL) { nextNull(); null } else nextString()

    private fun JsonReader.texts(each: (String) -> Unit) {
        if (peek() == JsonToken.NULL) return nextNull()
        beginArray()
        while (hasNext()) text()?.let(each)
        endArray()
    }

    private fun item(r: JsonReader, recency: Int): CatalogEntry? {
        var id = 0L
        var type = ""
        var name = ""
        var original: String? = null
        var path = ""
        var genres = 0
        var animeGenre = false
        var year = 0
        var critic = -1
        val ids = HashMap<String, String>(6)
        val from = ArrayList<String>(2)
        r.beginObject()
        while (r.hasNext()) when (r.nextName()) {
            "Id" -> id = r.text()?.toLongOrNull() ?: 0
            "Type" -> type = r.text().orEmpty()
            "Name" -> name = r.text().orEmpty()
            "OriginalTitle" -> original = r.text()
            "Path" -> path = r.text().orEmpty().lowercase(Locale.ROOT)
            "Genres" -> r.texts { g ->
                genres = genres or (Genres.bits[g] ?: 0)
                if (g == "Anime") animeGenre = true
            }
            "ProductionYear" -> year = r.text()?.toIntOrNull() ?: 0
            "CriticRating" -> critic = r.text()?.toDoubleOrNull()?.toInt() ?: -1
            "ProductionLocations" -> r.texts { from.add(it) }
            "ProviderIds" -> if (r.peek() == JsonToken.NULL) r.nextNull() else {
                r.beginObject()
                while (r.hasNext()) {
                    val provider = r.nextName().lowercase(Locale.ROOT)
                    r.text()?.let { if (it.isNotEmpty()) ids[provider] = it }
                }
                r.endObject()
            }
            else -> r.skipValue()
        }
        r.endObject()
        if (id == 0L || type.isEmpty()) return null

        fun has(s: String) = path.contains(s)
        val dubbed = has("dubbed") || has("مدبلج")
        val region = when {
            has("/aakt/arabic") || has("/ramadan") || dubbed -> Region.Arabic
            has("movies_hindi") -> Region.Hindi
            has("/turkish") -> Region.Turkish
            has("/aakt/asian") || has("movies_asian") -> if (regionOf(from) == Region.Hindi) Region.Hindi else Region.Asian
            else -> regionOf(from) ?: Region.Foreign
        }
        val key = listOf("tmdb", "imdb", "tvdb").firstNotNullOfOrNull { p -> ids[p]?.let { "$p:$it" } }
        return CatalogEntry(
            id = id, name = name.take(400), original = original?.take(400)?.takeIf { it.isNotEmpty() && it != name },
            isSeries = type == "Series", anime = has("/anime/") || (animeGenre && !dubbed), region = region, genres = genres,
            year = year, key = CatalogEntry.keyCode(key), fourK = has("_4k/") || has("2160p"), dubbed = dubbed,
            documentary = DOCUMENTARY.any(::has), recency = recency, imdbId = imdbNumber(ids["imdb"]), critic = critic,
        )
    }

    /** Some ids come as "Tt123" or "./tt123". */
    private fun imdbNumber(s: String?): Int {
        val at = s?.indexOf("tt", ignoreCase = true) ?: return 0
        if (at < 0) return 0
        return s.substring(at + 2).takeWhile { it in '0'..'9' }.toIntOrNull() ?: 0
    }

    /** Only when every country listed is of one region: many American movies are also "from" Japan or the Emirates. */
    private fun regionOf(countries: List<String>): Region? =
        if (countries.isEmpty()) null else PLACES.firstOrNull { p -> countries.all { it in p.second } }?.first

    /** The 4K libraries mix every region: a 4K copy takes its region from the title's other copy. */
    private fun shareRegions(all: List<CatalogEntry>) {
        val known = HashMap<Any, CatalogEntry>()
        for (e in all) if (!e.fourK && !e.dubbed && e.key != 0L) known[e.group] = e
        for (e in all) if (e.fourK) known[e.group]?.let { e.region = it.region; e.anime = it.anime }
    }

    // ---------------------------------------------------------------- IMDb

    /** IMDb's own file for personal use, asked for with a client that knows nothing of our server. */
    private fun downloadImdb() {
        val client = OkHttpClient()
        val req = Request.Builder().url("https://datasets.imdbws.com/title.ratings.tsv.gz").header("Accept-Encoding", "identity").build()
        val tmp = File(imdbFile.path + ".tmp")
        try {
            client.newCall(req).execute().use { r ->
                val body = r.body
                if (!r.isSuccessful || body == null) throw IOException("IMDb ${r.code}")
                tmp.outputStream().use { body.byteStream().copyTo(it) }
            }
            if (!tmp.renameTo(imdbFile)) throw IOException("IMDb")
        } finally {
            tmp.delete()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    /** Average and votes of our titles, from lines such as "tt0000001⇥5.7⇥2247". False without the file. */
    private fun readRatings(all: List<CatalogEntry>): Boolean {
        if (!imdbFile.exists()) return false
        val wanted = all.mapNotNullTo(HashSet()) { e -> e.imdbId.takeIf { it > 0 } }.toIntArray().apply { sort() }
        val tenths = IntArray(wanted.size)
        val votes = IntArray(wanted.size)
        var found = 0
        Bytes(GZIPInputStream(imdbFile.inputStream(), 1 shl 16)).use { b ->
            b.number()   // the header: three names
            b.number()
            b.number()
            while (!b.done) {
                val id = b.number()
                var t = b.number()
                // A rating without a decimal would be "10".
                if (!b.decimal) t *= 10
                val v = b.number()
                val at = wanted.binarySearch(id)
                if (at >= 0) {
                    tenths[at] = t
                    votes[at] = v
                    found++
                }
            }
        }
        for (e in all) if (e.imdbId > 0) {
            val at = wanted.binarySearch(e.imdbId)
            e.imdbTenths = tenths[at]
            e.votes = votes[at]
        }
        return found > 0
    }

    /** Reads numbers out of 1.7 million lines without making a text of any of them. */
    private class Bytes(private val from: InputStream) : AutoCloseable {
        private val buf = ByteArray(1 shl 16)
        private var at = 0
        private var end = 0
        var done = false
            private set

        /** The last number had a decimal point. */
        var decimal = false
            private set

        init { fill() }

        private fun fill() {
            end = from.read(buf)
            at = 0
            if (end <= 0) done = true
        }

        /** The digits up to the next tab or line end, as one number. */
        fun number(): Int {
            var v = 0
            decimal = false
            while (!done) {
                val c = buf[at++].toInt()
                if (at == end) fill()
                if (c == 9 || c == 10) break
                if (c == 46) decimal = true else if (c in 48..57) v = v * 10 + (c - 48)
            }
            return v
        }

        override fun close() = from.close()
    }

    private companion object {
        /** Raised when entries are made differently, so saved lists are made again. */
        const val VERSION = 1
        const val PAGE = 5000
        const val HOUR = 3_600_000L
        const val DAY = 24 * HOUR
        val DOCUMENTARY = listOf("s_documentary/", "s_reality/", "/stand-up_comedy/", "s_sports/")
        val PLACES: List<Pair<Region, Set<String>>> = listOf(
            Region.Asian to setOf("Japan", "South Korea", "China", "Hong Kong", "Taiwan", "Thailand", "Indonesia", "Philippines", "Singapore", "Malaysia", "Vietnam"),
            Region.Hindi to setOf("India"),
            Region.Turkish to setOf("Turkey"),
            Region.Arabic to setOf(
                "Egypt", "مصر", "Kuwait", "الكويت", "Saudi Arabia", "المملكة العربية السعودية", "Lebanon", "لبنان", "Syrian Arab Republic",
                "سوريا", "United Arab Emirates", "الإمارات العربية المتحدة", "Qatar", "Morocco", "Tunisia", "Jordan", "Algeria", "Iraq",
                "Palestinian Territory",
            ),
        )
    }
}

/** What the user asks for. Several choices in one part mean any of them; the parts are asked for together. */
data class SearchFilter(
    val kinds: Set<TitleKind> = emptySet(),
    val regions: Set<Region> = emptySet(),
    val genres: Int = 0,
    val years: Set<Int> = emptySet(),
    val low: Double = 0.0,
    val high: Double = 10.0,
    /** With a rating range: also the titles too few people rated. */
    val unrated: Boolean = false,
    val order: Order = Order.Rating,
) {
    enum class Order(val label: String) { Rating("الأعلى تقييم"), Newest("الأحدث إنتاج"), Added("المضاف جديد") }

    val ranged: Boolean get() = low > 0 || high < 10

    /** How many parts are in use. */
    val count: Int
        get() = listOf(kinds.isNotEmpty(), regions.isNotEmpty(), genres != 0, years.isNotEmpty(), ranged).count { it }

    fun matches(e: CatalogEntry): Boolean {
        if (kinds.isNotEmpty() && e.kind !in kinds) return false
        // Anime has no region: it comes when asked for by kind, not under "Asian".
        if (regions.isNotEmpty() && !(if (e.anime) TitleKind.Anime in kinds else e.region in regions)) return false
        if (genres != 0 && genres and e.genres == 0) return false
        if (years.isNotEmpty() && e.year !in years) return false
        if (ranged) {
            if (e.score.isNaN()) return unrated
            val shown = Math.round(e.score * 10) / 10.0
            if (shown < low || shown > high) return false
        }
        return true
    }

    /** One entry per title, in the order asked for. [watched]: title key → the copy the user watches. */
    fun run(all: List<CatalogEntry>, text: String, watched: Map<Long, Long>): List<CatalogEntry> {
        val words = fold(text).split(' ').filter { it.isNotEmpty() }
        fun rank(e: CatalogEntry) =
            if (e.key != 0L && watched[e.key] == e.id) 0 else 1 + (if (e.fourK) 1 else 0) + (if (e.dubbed) 2 else 0)
        val best = HashMap<Any, CatalogEntry>()
        for (e in all) {
            if (!matches(e)) continue
            if (words.isNotEmpty()) {
                val name = fold(if (e.original == null) e.name else "${e.name} ${e.original}")
                if (!words.all { it in name }) continue
            }
            val g = e.group
            val cur = best[g]
            if (cur == null || rank(e) < rank(cur)) best[g] = e
        }
        val byRating = compareByDescending<CatalogEntry> { if (it.score.isNaN()) -1.0 else it.score }.thenBy { it.recency }
        return best.values.sortedWith(
            when (order) {
                Order.Rating -> byRating
                Order.Newest -> compareByDescending<CatalogEntry> { it.year }.then(byRating)
                Order.Added -> compareBy { it.recency }
            }
        )
    }

    private companion object {
        val marks = Regex("\\p{Mn}+")

        /** Case, accents and the Arabic letters people mix up do not matter. */
        fun fold(s: String): String {
            val plain = if (s.all { it.code < 0x80 }) s
            else java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKD).replace(marks, "")
            return Search.plain(plain)
        }
    }
}

/** "2.2M", "500K", "850" */
fun votesLabel(n: Int): String = when {
    n >= 1_000_000 -> "%.1fM".format(Locale.US, n / 1_000_000.0)
    n >= 1_000 -> "${n / 1_000}K"
    else -> "$n"
}
