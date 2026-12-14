package com.hftv.tv.data

import com.hftv.tv.HftvApp

/** Rules that shape the library the way this app shows it. */
object Library {

    /** 4K libraries hold second copies of titles that already exist in 1080p, so they stay out of browsing. */
    fun isUhdView(v: BaseItem): Boolean = v.Name.contains("4K", ignoreCase = true)

    fun isHiddenView(v: BaseItem): Boolean = isUhdView(v) || v.CollectionType == "playlists"

    /** 4K copies live in folders such as Movies_4K and carry "2160p" in the file name. */
    fun is4K(i: BaseItem): Boolean {
        if (i.videoHeight >= 2000) return true
        val p = i.Path ?: return false
        return Regex("(^|[/_ .-])4K([/_ .-]|$)|2160p", RegexOption.IGNORE_CASE).containsMatchIn(p)
    }

    /** Identity of a movie or series across libraries: its TMDB, IMDB or TVDB id. */
    fun providerKey(i: BaseItem): String? {
        fun id(name: String) = i.ProviderIds.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        return id("Tmdb")?.let { "tmdb:$it" } ?: id("Imdb")?.let { "imdb:$it" } ?: id("Tvdb")?.let { "tvdb:$it" }
    }

    /** Same title in two libraries (1080p and 4K) gets the same key. */
    fun dedupeKey(i: BaseItem): String = when (i.Type) {
        "Episode" -> "ep|${i.SeriesName}|${i.ParentIndexNumber}|${i.IndexNumber}"
        else -> providerKey(i) ?: "name|${i.Type}|${i.Name}|${i.ProductionYear}"
    }

    /** Keeps one entry per title, preferring the 1080p copy over the 4K one. Order is kept. */
    fun dedupe(items: List<BaseItem>): List<BaseItem> {
        val chosen = LinkedHashMap<String, BaseItem>()
        for (i in items) {
            val k = dedupeKey(i)
            val cur = chosen[k]
            if (cur == null || (is4K(cur) && !is4K(i))) chosen[k] = i
        }
        return chosen.values.toList()
    }

    // ---------------------------------------------------------------- images

    private val emby get() = HftvApp.instance.emby

    fun posterUrl(i: BaseItem): String? {
        val own = i.ImageTags["Primary"]
        return when {
            i.Type == "Episode" && i.SeriesId != null && i.SeriesPrimaryImageTag != null ->
                emby.imageUrl(i.SeriesId, "Primary", i.SeriesPrimaryImageTag, maxHeight = 330)
            own != null -> emby.imageUrl(i.Id, "Primary", own, maxHeight = 330)
            else -> null
        }
    }

    fun thumbUrl(i: BaseItem): String? {
        val primary = i.ImageTags["Primary"]
        val thumb = i.ImageTags["Thumb"]
        return when {
            i.Type == "Episode" && primary != null -> emby.imageUrl(i.Id, "Primary", primary, maxWidth = 480)
            thumb != null -> emby.imageUrl(i.Id, "Thumb", thumb, maxWidth = 480)
            i.ParentThumbItemId != null && i.ParentThumbImageTag != null ->
                emby.imageUrl(i.ParentThumbItemId, "Thumb", i.ParentThumbImageTag, maxWidth = 480)
            i.BackdropImageTags.isNotEmpty() -> emby.imageUrl(i.Id, "Backdrop", i.BackdropImageTags[0], maxWidth = 480, index = 0)
            i.ParentBackdropItemId != null && i.ParentBackdropImageTags.isNotEmpty() ->
                emby.imageUrl(i.ParentBackdropItemId, "Backdrop", i.ParentBackdropImageTags[0], maxWidth = 480, index = 0)
            else -> posterUrl(i)
        }
    }

    fun backdropUrl(i: BaseItem, width: Int = 1280): String? = when {
        i.BackdropImageTags.isNotEmpty() -> emby.imageUrl(i.Id, "Backdrop", i.BackdropImageTags[0], maxWidth = width, index = 0)
        i.ParentBackdropItemId != null && i.ParentBackdropImageTags.isNotEmpty() ->
            emby.imageUrl(i.ParentBackdropItemId, "Backdrop", i.ParentBackdropImageTags[0], maxWidth = width, index = 0)
        else -> null
    }

    /** The title's logo artwork (series logo for episodes), shown instead of plain text when there is one. */
    fun logoUrl(i: BaseItem): String? {
        val own = i.ImageTags["Logo"]
        return when {
            own != null && i.Type != "Episode" -> emby.imageUrl(i.Id, "Logo", own, maxWidth = 640)
            i.ParentLogoItemId != null && i.ParentLogoImageTag != null ->
                emby.imageUrl(i.ParentLogoItemId, "Logo", i.ParentLogoImageTag, maxWidth = 640)
            else -> null
        }
    }
}

fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

fun ticksClock(ticks: Long): String = clock(ticks / TICKS_PER_MS)
