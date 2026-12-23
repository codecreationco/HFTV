import Foundation

// Emby's JSON uses PascalCase. The decoder lowers the first letter of every key (see Emby.decoder), so
// "SeriesId" lands in `seriesId`. Dictionary keys are lowered too: read them with `tag(_:)` / `provider(_:)`.

struct ItemsResult: Decodable {
    var items: [BaseItem] = []
    var totalRecordCount: Int?
}

struct UserData: Codable, Hashable {
    var playbackPositionTicks: Int64?
    var played: Bool?
    var playedPercentage: Double?
    var unplayedItemCount: Int?
    var lastPlayedDate: String?
}

struct MediaStream: Codable, Hashable {
    var index: Int?
    var type: String?
    var codec: String?
    var language: String?
    var displayTitle: String?
    var title: String?
    var isExternal: Bool?
    var isDefault: Bool?
    var height: Int?
    var width: Int?
}

struct MediaSource: Codable, Hashable {
    var id: String?
    var container: String?
    var supportsDirectPlay: Bool?
    var supportsDirectStream: Bool?
    var supportsTranscoding: Bool?
    var transcodingUrl: String?
    var bitrate: Int64?
    var mediaStreams: [MediaStream]?

    var videoHeight: Int { mediaStreams?.first { $0.type == "Video" }?.height ?? 0 }
}

struct PlaybackInfo: Decodable {
    var mediaSources: [MediaSource]?
    var playSessionId: String?
}

struct Chapter: Codable, Hashable {
    var startPositionTicks: Int64?
    var name: String?
    var markerType: String?
}

struct BaseItem: Codable, Hashable, Identifiable {
    var id: String
    var name: String?
    var type: String?
    var collectionType: String?
    var seriesId: String?
    var seriesName: String?
    var seasonId: String?
    var indexNumber: Int?
    var parentIndexNumber: Int?
    var runTimeTicks: Int64?
    var productionYear: Int?
    var overview: String?
    var officialRating: String?
    var communityRating: Double?
    var criticRating: Double?
    var originalTitle: String?
    var premiereDate: String?
    var productionLocations: [String]?
    var status: String?
    var genres: [String]?
    var imageTags: [String: String]?
    var backdropImageTags: [String]?
    var parentBackdropItemId: String?
    var parentBackdropImageTags: [String]?
    var parentThumbItemId: String?
    var parentThumbImageTag: String?
    var seriesPrimaryImageTag: String?
    var parentLogoItemId: String?
    var parentLogoImageTag: String?
    var path: String?
    var userData: UserData?
    var providerIds: [String: String]?
    var mediaSources: [MediaSource]?
    var childCount: Int?
    var chapters: [Chapter]?

    var title: String { name ?? "" }
    var kind: String { type ?? "" }
    var genreList: [String] { genres ?? [] }
    var isSeries: Bool { kind == "Series" }
    var isEpisode: Bool { kind == "Episode" }

    func tag(_ name: String) -> String? { imageTags?[name] ?? imageTags?[name.lowercased()] }

    func provider(_ name: String) -> String? {
        providerIds?.first { $0.key.caseInsensitiveCompare(name) == .orderedSame }?.value
    }

    /** Where to resume: the server's position, else where the app saw the user stop (from 30 seconds in). */
    var positionTicks: Int64 {
        let server = userData?.playbackPositionTicks ?? 0
        if server > 0 || played { return server }
        return Stops.shared.position(id)
    }
    var played: Bool { userData?.played ?? false }

    var progress: Double {
        guard let r = runTimeTicks, r > 0 else { return 0 }
        return min(max(Double(positionTicks) / Double(r), 0), 1)
    }

    var episodeLabel: String { isEpisode ? "S\(parentIndexNumber ?? 0):E\(indexNumber ?? 0)" : "" }

    var videoHeight: Int { mediaSources?.first?.videoHeight ?? 0 }
}

let ticksPerSecond: Double = 10_000_000

func clock(_ seconds: Double) -> String {
    let s = max(0, Int(seconds))
    let h = s / 3600, m = (s % 3600) / 60, sec = s % 60
    return h > 0 ? String(format: "%d:%02d:%02d", h, m, sec) : String(format: "%d:%02d", m, sec)
}
