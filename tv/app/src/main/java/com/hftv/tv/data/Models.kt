@file:Suppress("PropertyName")

package com.hftv.tv.data

import kotlinx.serialization.Serializable

// Field names match Emby's JSON (PascalCase) so no per-field annotations are needed.

@Serializable
data class PublicInfo(val ServerName: String = "", val Version: String = "")

@Serializable
data class UserDto(val Id: String, val Name: String = "")

@Serializable
data class AuthResult(val User: UserDto, val AccessToken: String)

@Serializable
data class ItemsResult(val Items: List<BaseItem> = emptyList(), val TotalRecordCount: Int = 0)

@Serializable
data class UserItemData(
    val PlaybackPositionTicks: Long = 0,
    val Played: Boolean = false,
    val PlayedPercentage: Double? = null,
    val UnplayedItemCount: Int? = null,
    val LastPlayedDate: String? = null,
)

@Serializable
data class MediaStream(
    val Index: Int = -1,
    val Type: String = "",
    val Codec: String? = null,
    val Language: String? = null,
    val DisplayTitle: String? = null,
    val Title: String? = null,
    val IsExternal: Boolean = false,
    val IsDefault: Boolean = false,
    val IsForced: Boolean = false,
    val IsTextSubtitleStream: Boolean = false,
    val Height: Int? = null,
    val Width: Int? = null,
    val BitDepth: Int? = null,
)

@Serializable
data class MediaSource(
    val Id: String = "",
    val Container: String? = null,
    val Protocol: String? = null,
    val SupportsDirectPlay: Boolean = false,
    val SupportsDirectStream: Boolean = false,
    val SupportsTranscoding: Boolean = false,
    val Bitrate: Long? = null,
    val MediaStreams: List<MediaStream> = emptyList(),
)

@Serializable
data class PlaybackInfo(
    val MediaSources: List<MediaSource> = emptyList(),
    val PlaySessionId: String? = null,
    val ErrorCode: String? = null,
)

@Serializable
data class BaseItem(
    val Id: String,
    val Name: String = "",
    val Type: String = "",
    val CollectionType: String? = null,
    val SeriesId: String? = null,
    val SeriesName: String? = null,
    val SeasonId: String? = null,
    val SeasonName: String? = null,
    val IndexNumber: Int? = null,
    val ParentIndexNumber: Int? = null,
    val RunTimeTicks: Long? = null,
    val ProductionYear: Int? = null,
    val Overview: String? = null,
    val OfficialRating: String? = null,
    val CommunityRating: Double? = null,
    /** Rotten Tomatoes score (0–100) where Emby has one; movies only. */
    val CriticRating: Double? = null,
    val OriginalTitle: String? = null,
    val PremiereDate: String? = null,
    /** Countries, for movies ("France"…). Series don't carry them on this server. */
    val ProductionLocations: List<String> = emptyList(),
    /** "Ended" or "Continuing" for series. */
    val Status: String? = null,
    val Genres: List<String> = emptyList(),
    val ImageTags: Map<String, String> = emptyMap(),
    val BackdropImageTags: List<String> = emptyList(),
    val ParentBackdropItemId: String? = null,
    val ParentBackdropImageTags: List<String> = emptyList(),
    val ParentThumbItemId: String? = null,
    val ParentThumbImageTag: String? = null,
    val SeriesPrimaryImageTag: String? = null,
    val ParentLogoItemId: String? = null,
    val ParentLogoImageTag: String? = null,
    val Path: String? = null,
    val UserData: UserItemData? = null,
    val ProviderIds: Map<String, String> = emptyMap(),
    val MediaSources: List<MediaSource> = emptyList(),
    val ChildCount: Int? = null,
    /** Chapters, including Emby's intro markers (IntroStart / IntroEnd) and any "Credits" chapter in the file. */
    val Chapters: List<ChapterInfo> = emptyList(),
)

@Serializable
data class ChapterInfo(val StartPositionTicks: Long = 0, val Name: String? = null, val MarkerType: String? = null)

const val TICKS_PER_MS = 10_000L

/** Where to resume: the server's position, else where the app saw the user stop (from 30 seconds in). */
val BaseItem.positionTicks: Long
    get() {
        val server = UserData?.PlaybackPositionTicks ?: 0L
        if (server > 0 || UserData?.Played == true) return server
        return com.hftv.tv.HftvApp.instance.lists.ownPosition(Id)
    }

val BaseItem.progress: Float
    get() {
        val r = RunTimeTicks ?: return 0f
        if (r <= 0) return 0f
        return (positionTicks.toFloat() / r).coerceIn(0f, 1f)
    }

val BaseItem.isContainer: Boolean get() = Type in setOf("BoxSet", "Folder", "CollectionFolder", "Playlist")

val BaseItem.videoHeight: Int
    get() = MediaSources.firstOrNull()?.MediaStreams?.firstOrNull { it.Type == "Video" }?.Height ?: 0

private val TEXT_SUB_CODECS = setOf("srt", "subrip", "ass", "ssa", "vtt", "webvtt", "mov_text", "text")

val MediaStream.isTextSubtitle: Boolean
    get() = IsTextSubtitleStream || (Codec?.lowercase() ?: "") in TEXT_SUB_CODECS

/** "S1:E31" style label for episodes, empty for everything else. */
val BaseItem.episodeLabel: String
    get() = if (Type == "Episode") "S${ParentIndexNumber ?: 0}:E${IndexNumber ?: 0}" else ""
