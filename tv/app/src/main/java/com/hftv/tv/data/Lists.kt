package com.hftv.tv.data

import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The user's own lists, kept in their Emby display preferences (record "hftv") so the TV and the
 * iPhone share them:
 *  - "mylist": titles the user wants to watch, newest first.
 *  - "waiting": series the user has caught up on, with how far they got, to flag new seasons.
 *  - "hidden": titles kept out of every row and list; only search still finds them.
 *  - "dismissed": titles taken off "continue watching" until the user plays them again.
 *  - "recent": where and when the user last stopped each title. Emby forgets a stop in the first few
 *    percent of a title; from 30 seconds in, the app keeps it and puts the title in "continue watching".
 * Also reads the personal data the iPhone and TV share from the same record (taste, marvel, tmdb).
 */
class Lists(private val emby: EmbyClient) {

    @Serializable
    data class Mine(val id: String, val at: Long = 0)

    @Serializable
    data class Waiting(
        /** The series. */
        val id: String,
        /** Highest season watched, and how many regular episodes the series had then. */
        val season: Int = 0,
        val episodes: Int = 0,
        val at: Long = 0,
    )

    /** A title marked by the user: its series or movie id, and its TMDB/IMDB key so every copy matches. */
    @Serializable
    data class Mark(val id: String, val key: String? = null, val at: Long = 0)

    /** Where the user stopped [id] (an episode or a movie), and when; [pos] is 0 when it ran to its end. */
    @Serializable
    data class Stop(val id: String, val series: String? = null, val pos: Long = 0, val at: Long = 0)

    private val lock = Mutex()
    private var prefs: JsonObject? = null

    /** Compose state, so buttons and rows update as soon as something changes. */
    val mine = mutableStateMapOf<String, Mine>()
    val waiting = mutableStateMapOf<String, Waiting>()
    val hidden = mutableStateMapOf<String, Mark>()
    val dismissed = mutableStateMapOf<String, Mark>()
    val recent = mutableStateMapOf<String, Stop>()

    private val mineSer = ListSerializer(Mine.serializer())
    private val waitSer = ListSerializer(Waiting.serializer())
    private val markSer = ListSerializer(Mark.serializer())
    private val stopSer = ListSerializer(Stop.serializer())

    /** Reads the record once per launch (again when [force]). */
    suspend fun load(force: Boolean = false) = lock.withLock {
        if (prefs != null && !force) return@withLock
        var found: JsonObject? = null
        for (wait in longArrayOf(0, 1500, 4000)) {
            delay(wait)
            found = try {
                emby.appPrefs()["CustomPrefs"] as? JsonObject ?: JsonObject(emptyMap())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (found != null) break
        }
        val custom = found ?: return@withLock
        prefs = custom
        mine.clear()
        string(custom, "mylist")?.let { raw -> runCatching { emby.json.decodeFromString(mineSer, raw) }.getOrNull() }
            ?.forEach { mine[it.id] = it }
        waiting.clear()
        string(custom, "waiting")?.let { raw -> runCatching { emby.json.decodeFromString(waitSer, raw) }.getOrNull() }
            ?.forEach { waiting[it.id] = it }
        hidden.clear()
        string(custom, "hidden")?.let { raw -> runCatching { emby.json.decodeFromString(markSer, raw) }.getOrNull() }
            ?.forEach { hidden[it.id] = it }
        dismissed.clear()
        string(custom, "dismissed")?.let { raw -> runCatching { emby.json.decodeFromString(markSer, raw) }.getOrNull() }
            ?.forEach { dismissed[it.id] = it }
        recent.clear()
        string(custom, "recent")?.let { raw -> runCatching { emby.json.decodeFromString(stopSer, raw) }.getOrNull() }
            ?.forEach { recent[it.id] = it }
    }

    /** Where the user stopped [id] when the server kept nothing: 30 seconds in or more, else 0. */
    fun ownPosition(id: String): Long = recent[id]?.pos?.takeIf { it >= MIN_STOP } ?: 0L

    /** When the user last stopped this title, or any episode of this series; 0 when the app never saw it. */
    fun lastStop(i: BaseItem): Long {
        val series = i.SeriesId ?: i.Id
        return recent.values.filter { it.id == i.Id || it.series == series }.maxOfOrNull { it.at } ?: 0L
    }

    /** The titles stopped 30 seconds in or more, newest first. */
    fun stopped(limit: Int = 20): List<String> =
        recent.values.filter { it.pos >= MIN_STOP }.sortedByDescending { it.at }.take(limit).map { it.id }

    /** The player stopped [item] at [ticks]. A series keeps only its latest episode. */
    suspend fun noteStop(item: BaseItem, ticks: Long) {
        val run = item.RunTimeTicks ?: 0L
        val pos = if (ticks >= MIN_STOP && (run <= 0 || ticks < run / 10 * 9)) ticks else 0L
        item.SeriesId?.let { s -> recent.values.filter { it.series == s && it.id != item.Id }.forEach { recent.remove(it.id) } }
        recent[item.Id] = Stop(item.Id, item.SeriesId, pos, System.currentTimeMillis())
        recent.values.sortedByDescending { it.at }.drop(100).forEach { recent.remove(it.id) }
        save()
    }

    private fun MutableMap<String, Mark>.find(id: String, key: String?): Mark? =
        this[id] ?: key?.let { k -> values.firstOrNull { it.key == k } }

    private fun MutableMap<String, Mark>.drop(id: String, key: String?): Boolean {
        val gone = keys.filter { it == id || (key != null && this[it]?.key == key) }
        gone.forEach { remove(it) }
        return gone.isNotEmpty()
    }

    /** Hidden titles stay out of every row and list; search still finds them. */
    fun isHidden(id: String, key: String?): Boolean = hidden.find(id, key) != null

    suspend fun setHidden(id: String, key: String?, hide: Boolean) {
        if (hide) hidden[id] = Mark(id, key, System.currentTimeMillis()) else hidden.drop(id, key)
        save()
    }

    /** Taken off "continue watching", unless it was played again after that. */
    fun isDismissed(id: String, key: String?, lastPlayed: Long): Boolean =
        dismissed.find(id, key)?.let { lastPlayed <= it.at } ?: false

    suspend fun dismiss(id: String, key: String?) {
        dismissed[id] = Mark(id, key, System.currentTimeMillis())
        // Only the newest few hundred matter; older ones have long been played again or forgotten.
        dismissed.values.sortedByDescending { it.at }.drop(300).forEach { dismissed.remove(it.id) }
        save()
    }

    /** Playing a title puts it back in "continue watching". */
    suspend fun undismiss(id: String, key: String?) {
        if (dismissed.drop(id, key)) save()
    }

    /** A shared value from the record, e.g. "taste", "marvel" or "tmdb"; null until [load] ran or when missing. */
    fun shared(name: String): String? = prefs?.let { string(it, name) }?.takeIf { it.isNotBlank() }

    private fun string(o: JsonObject, name: String) = (o[name] as? JsonPrimitive)?.contentOrNull

    suspend fun toggleMine(id: String) {
        if (id in mine) mine.remove(id) else mine[id] = Mine(id, System.currentTimeMillis())
        save()
    }

    suspend fun setWaiting(w: Waiting?, seriesId: String) {
        if (w == null) waiting.remove(seriesId) else waiting[seriesId] = w
        save()
    }

    /** Writes the lists back; every other key in the record is kept. The last device to save a list wins. */
    private suspend fun save() = lock.withLock {
        runCatching {
            val doc = emby.appPrefs()
            val custom = (doc["CustomPrefs"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
            // The record could not be read at launch: keep what it holds instead of writing over it.
            if (prefs == null) {
                val old = JsonObject(custom)
                fun <T> list(name: String, ser: kotlinx.serialization.KSerializer<List<T>>): List<T> =
                    string(old, name)?.let { emby.json.decodeFromString(ser, it) }.orEmpty()
                list("mylist", mineSer).forEach { mine.putIfAbsent(it.id, it) }
                list("waiting", waitSer).forEach { waiting.putIfAbsent(it.id, it) }
                list("hidden", markSer).forEach { hidden.putIfAbsent(it.id, it) }
                list("dismissed", markSer).forEach { dismissed.putIfAbsent(it.id, it) }
                list("recent", stopSer).forEach { recent.putIfAbsent(it.id, it) }
            }
            custom["mylist"] = JsonPrimitive(emby.json.encodeToString(mineSer, mine.values.sortedByDescending { it.at }))
            custom["waiting"] = JsonPrimitive(emby.json.encodeToString(waitSer, waiting.values.toList()))
            custom["hidden"] = JsonPrimitive(emby.json.encodeToString(markSer, hidden.values.sortedByDescending { it.at }))
            custom["dismissed"] = JsonPrimitive(emby.json.encodeToString(markSer, dismissed.values.sortedByDescending { it.at }))
            custom["recent"] = JsonPrimitive(emby.json.encodeToString(stopSer, recent.values.sortedByDescending { it.at }))
            val out = doc.toMutableMap()
            out["Id"] = JsonPrimitive("hftv")
            out["Client"] = JsonPrimitive("hftv")
            out["CustomPrefs"] = JsonObject(custom)
            emby.saveAppPrefs(JsonObject(out))
            prefs = JsonObject(custom)
        }
    }

    /**
     * Marks a series as caught up: remembers its highest season and episode count now, so anything
     * added later shows as new.
     */
    suspend fun markCaughtUp(seriesId: String) {
        val eps = runCatching { emby.episodes(seriesId) }.getOrNull() ?: return
        val regular = eps.filter { (it.ParentIndexNumber ?: 1) > 0 }
        setWaiting(Waiting(seriesId, regular.maxOfOrNull { it.ParentIndexNumber ?: 1 } ?: 0, regular.size, System.currentTimeMillis()), seriesId)
    }

    /** What is new since the user caught up: a label and the first new episode, or null. */
    suspend fun news(w: Waiting): Pair<String, BaseItem>? {
        val eps = emby.episodes(w.id)
        val regular = eps.filter { (it.ParentIndexNumber ?: 1) > 0 }
        if (regular.size <= w.episodes) return null
        val first = regular[w.episodes]
        val season = first.ParentIndexNumber ?: 1
        val label = if (season > w.season) "نزل الموسم $season" else {
            val n = regular.size - w.episodes
            if (n == 1) "نزلت حلقة جديدة" else "نزلت $n حلقات جديدة"
        }
        return label to first
    }

    companion object {
        /** 30 seconds, in Emby's ticks. */
        const val MIN_STOP = 30L * 10_000_000L
    }
}
