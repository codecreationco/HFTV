package com.hftv.tv.data

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * Some titles exist twice in different languages (original and Arabic dubbed). Emby links the two by
 * their TMDB/IMDB id and copies watch progress from one to the other, so both look "in progress".
 *
 * The app remembers which copy the user actually plays, per title, and treats the other copy's progress
 * as not theirs: it stays out of "continue watching" and shows as unwatched. The choice is kept on the
 * device and in the user's Emby display preferences, so the TV and the iPhone agree.
 */
class Versions(context: Context, private val emby: EmbyClient) {

    @Serializable
    data class Pick(val id: String, val at: Long)

    private val prefs = context.getSharedPreferences("versions", Context.MODE_PRIVATE)
    private val mapSer = MapSerializer(String.serializer(), Pick.serializer())
    private val lock = Mutex()

    /** Title key (e.g. "tmdb:31654") → the series or movie the user watches. Compose state, so screens update. */
    private val chosen = mutableStateMapOf<String, Pick>()

    /** Series id → title key. Episodes don't carry their series' ids, so these are looked up once. */
    private val seriesKeys = HashMap<String, String?>()

    init {
        runCatching { chosen.putAll(emby.json.decodeFromString(mapSer, prefs.getString("picks", "{}")!!)) }
    }

    /** Title key → the copy the user watches, numbered as in the catalogue. */
    fun picks(): Map<Long, Long> = chosen.toMap().entries
        .mapNotNull { (k, v) -> v.id.toLongOrNull()?.let { CatalogEntry.keyCode(k) to it } }.toMap()

    /** The series for an episode, otherwise the item itself: what a version choice points at. */
    fun ownerId(i: BaseItem): String = if (i.Type == "Episode") i.SeriesId ?: i.Id else i.Id

    fun keyOf(i: BaseItem): String? =
        if (i.Type == "Episode") i.SeriesId?.let { seriesKeys[it] } else Library.providerKey(i)

    fun isOtherCopy(key: String?, ownerId: String): Boolean {
        val p = chosen[key ?: return false] ?: return false
        return p.id != ownerId
    }

    /** True when the user watches another copy of this title, so the progress Emby shows here is borrowed. */
    fun isOtherCopy(i: BaseItem): Boolean = isOtherCopy(keyOf(i), ownerId(i))

    /** Looks up the series behind any episodes in [items] so [isOtherCopy] can answer for them. */
    suspend fun learn(items: List<BaseItem>) {
        val missing = items.mapNotNull { if (it.Type == "Episode") it.SeriesId else null }
            .filter { it !in seriesKeys }.distinct()
        if (missing.isEmpty()) return
        val found = runCatching { emby.itemsByIds(missing) }.getOrNull() ?: return
        found.forEach { seriesKeys[it.Id] = Library.providerKey(it) }
        missing.forEach { if (it !in seriesKeys) seriesKeys[it] = null }
    }

    suspend fun keyForSeries(seriesId: String): String? {
        if (seriesId !in seriesKeys) {
            val s = runCatching { emby.itemsByIds(listOf(seriesId)).firstOrNull() }.getOrNull()
            seriesKeys[seriesId] = s?.let(Library::providerKey)
        }
        return seriesKeys[seriesId]
    }

    /**
     * Drops entries whose progress belongs to the other copy of the title. When no copy has been
     * chosen yet, only the first entry per title stays (Emby lists the one played last first).
     */
    suspend fun filterMine(items: List<BaseItem>): List<BaseItem> {
        learn(items)
        val seen = HashSet<String>()
        return items.filterNot(::isOtherCopy).filter { i -> keyOf(i)?.let(seen::add) ?: true }
    }

    /** Called when playback starts: from now on this copy is the one the user watches. */
    suspend fun choose(key: String, ownerId: String) {
        if (chosen[key]?.id == ownerId) return
        chosen[key] = Pick(ownerId, System.currentTimeMillis())
        saveLocal()
        push()
    }

    /** Merges the choices stored on the server with this device's; the newer choice per title wins. */
    suspend fun sync() {
        val remote = runCatching { readRemote() }.getOrNull() ?: return
        merge(remote)
        saveLocal()
        if (chosen.any { (k, v) -> remote[k] != v }) push()
    }

    private fun merge(other: Map<String, Pick>) {
        other.forEach { (k, v) -> if ((chosen[k]?.at ?: -1) < v.at) chosen[k] = v }
    }

    private fun saveLocal() {
        prefs.edit().putString("picks", emby.json.encodeToString(mapSer, HashMap(chosen))).apply()
    }

    private suspend fun readRemote(): Map<String, Pick> {
        val custom = emby.appPrefs()["CustomPrefs"] as? JsonObject ?: return emptyMap()
        val raw = custom["versions"]?.jsonPrimitive?.content ?: return emptyMap()
        return runCatching { emby.json.decodeFromString(mapSer, raw) }.getOrDefault(emptyMap())
    }

    /** Writes the merged choices back without touching anything else in the record. */
    private suspend fun push() = lock.withLock {
        runCatching {
            val doc = emby.appPrefs()
            val custom = (doc["CustomPrefs"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
            custom["versions"]?.jsonPrimitive?.content?.let { raw ->
                runCatching { merge(emby.json.decodeFromString(mapSer, raw)) }
            }
            custom["versions"] = JsonPrimitive(emby.json.encodeToString(mapSer, HashMap(chosen)))
            val out = doc.toMutableMap()
            out["Id"] = JsonPrimitive("hftv")
            out["Client"] = JsonPrimitive("hftv")
            out["CustomPrefs"] = JsonObject(custom)
            emby.saveAppPrefs(JsonObject(out))
            saveLocal()
        }
    }
}
