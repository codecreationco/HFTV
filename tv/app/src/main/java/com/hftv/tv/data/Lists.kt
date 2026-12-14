package com.hftv.tv.data

import androidx.compose.runtime.mutableStateMapOf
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

    private val lock = Mutex()
    private var prefs: JsonObject? = null

    /** Compose state, so buttons and rows update as soon as something changes. */
    val mine = mutableStateMapOf<String, Mine>()
    val waiting = mutableStateMapOf<String, Waiting>()

    private val mineSer = ListSerializer(Mine.serializer())
    private val waitSer = ListSerializer(Waiting.serializer())

    /** Reads the record once per launch (again when [force]). */
    suspend fun load(force: Boolean = false) = lock.withLock {
        if (prefs != null && !force) return@withLock
        val custom = runCatching { emby.appPrefs()["CustomPrefs"] as? JsonObject }.getOrNull() ?: return@withLock
        prefs = custom
        mine.clear()
        string(custom, "mylist")?.let { raw -> runCatching { emby.json.decodeFromString(mineSer, raw) }.getOrNull() }
            ?.forEach { mine[it.id] = it }
        waiting.clear()
        string(custom, "waiting")?.let { raw -> runCatching { emby.json.decodeFromString(waitSer, raw) }.getOrNull() }
            ?.forEach { waiting[it.id] = it }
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

    /** Writes both lists back; every other key in the record is kept. The last device to save a list wins. */
    private suspend fun save() = lock.withLock {
        runCatching {
            val doc = emby.appPrefs()
            val custom = (doc["CustomPrefs"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
            custom["mylist"] = JsonPrimitive(emby.json.encodeToString(mineSer, mine.values.sortedByDescending { it.at }))
            custom["waiting"] = JsonPrimitive(emby.json.encodeToString(waitSer, waiting.values.toList()))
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
        val eps = runCatching { emby.episodes(w.id) }.getOrNull() ?: return null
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
}
