import Foundation
import SwiftUI

// The user's own data lives in their Emby display preferences (record "hftv", CustomPrefs), shared with the
// TV: the taste profile, the Marvel list, the TMDB key, "قائمتي" and "ناطر الجديد". Nothing personal is in the app.

struct Taste: Codable {
    var love: [String]?
    var like: [String]?
    var faded: [String]?
    var drop: [String]?
    var want: [String]?
    var rows: [TasteRow]?
    var because: [String]?

    var allSeen: Set<String> {
        var s = Set<String>()
        for list in [love, like, faded, drop, want] { s.formUnion(list ?? []) }
        return s
    }
}

struct TasteRow: Codable {
    var key: String
    var title: String
    var seeds: [String]?
    var picks: [String]?
    var genres: [String]?
    var asian: Bool?
}

struct WatchList: Codable {
    var release: String?
    var film: String?
    var items: [WatchEntry]?
}

struct WatchEntry: Codable {
    var key: String?
    var id: String
    var season: Int?
    var prio: Int?
    var note: String?
    var done: Bool?
}

struct Mine: Codable, Hashable {
    var id: String
    var at: Int64?
}

struct Waiting: Codable, Hashable {
    var id: String
    /** Highest season watched, and how many regular episodes the series had then. */
    var season: Int?
    var episodes: Int?
    var at: Int64?
}

/** What a waited-for series got since the user caught up. */
struct News {
    var label: String
    var first: BaseItem
}

/** A copy of the personal data for building rows away from the main thread. */
struct Personal {
    var taste: Taste?
    var marvel: WatchList?
    var tmdb: String?
    var mine: [Mine]
    var waiting: [Waiting]
}

@MainActor
final class UserLists: ObservableObject {
    static let shared = UserLists()

    @Published private(set) var mine: [String: Mine] = [:]
    @Published private(set) var waiting: [String: Waiting] = [:]
    @Published private(set) var loaded = false
    private var custom: [String: Any] = [:]

    private var emby: Emby { Emby.shared }

    func load(force: Bool = false) async {
        if loaded && !force { return }
        guard let doc = try? await emby.appPrefs() else { return }
        custom = doc["CustomPrefs"] as? [String: Any] ?? [:]
        mine = Dictionary(decode([Mine].self, "mylist")?.map { ($0.id, $0) } ?? [], uniquingKeysWith: { a, _ in a })
        waiting = Dictionary(decode([Waiting].self, "waiting")?.map { ($0.id, $0) } ?? [], uniquingKeysWith: { a, _ in a })
        loaded = true
    }

    private func string(_ name: String) -> String? {
        (custom[name] as? String).flatMap { $0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : $0 }
    }

    private func decode<T: Decodable>(_ type: T.Type, _ name: String) -> T? {
        guard let s = string(name), let d = s.data(using: .utf8) else { return nil }
        return try? JSONDecoder().decode(T.self, from: d)
    }

    var personal: Personal {
        Personal(
            taste: decode(Taste.self, "taste"),
            marvel: decode(WatchList.self, "marvel"),
            tmdb: string("tmdb")?.trimmingCharacters(in: .whitespacesAndNewlines),
            mine: mine.values.sorted { ($0.at ?? 0) > ($1.at ?? 0) },
            waiting: Array(waiting.values)
        )
    }

    func inMine(_ id: String) -> Bool { mine[id] != nil }
    func isWaiting(_ id: String) -> Bool { waiting[id] != nil }

    func toggleMine(_ id: String) async {
        if mine[id] != nil { mine[id] = nil } else { mine[id] = Mine(id: id, at: Self.now) }
        await save()
    }

    func setWaiting(_ w: Waiting?, for seriesId: String) async {
        waiting[seriesId] = w
        await save()
    }

    /** Remembers how far a series is now, so anything added later shows as new. */
    func markCaughtUp(_ seriesId: String) async {
        guard let eps = try? await emby.episodes(seriesId) else { return }
        let regular = eps.filter { ($0.parentIndexNumber ?? 1) > 0 }
        let top = regular.map { $0.parentIndexNumber ?? 1 }.max() ?? 0
        await setWaiting(Waiting(id: seriesId, season: top, episodes: regular.count, at: Self.now), for: seriesId)
    }

    static var now: Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

    /** Writes both lists back; every other key in the record is kept. The last device to save a list wins. */
    private func save() async {
        guard var doc = try? await emby.appPrefs() else { return }
        var c = doc["CustomPrefs"] as? [String: Any] ?? [:]
        let enc = JSONEncoder()
        if let d = try? enc.encode(mine.values.sorted { ($0.at ?? 0) > ($1.at ?? 0) }) { c["mylist"] = String(decoding: d, as: UTF8.self) }
        if let d = try? enc.encode(Array(waiting.values)) { c["waiting"] = String(decoding: d, as: UTF8.self) }
        doc["Id"] = "hftv"
        doc["Client"] = "hftv"
        doc["CustomPrefs"] = c
        try? await emby.saveAppPrefs(doc)
        custom = c
    }

    /** What is new since the user caught up: a label and the first new episode, or nil. */
    nonisolated static func news(_ w: Waiting) async -> News? {
        guard let eps = try? await Emby.shared.episodes(w.id) else { return nil }
        let regular = eps.filter { ($0.parentIndexNumber ?? 1) > 0 }
        let had = w.episodes ?? 0
        guard regular.count > had else { return nil }
        let first = regular[had]
        let season = first.parentIndexNumber ?? 1
        if season > (w.season ?? 0) { return News(label: "نزل الموسم \(season)", first: first) }
        let n = regular.count - had
        return News(label: n == 1 ? "نزلت حلقة جديدة" : (n == 2 ? "نزلت حلقتين جديدة" : "نزلت \(n) حلقات جديدة"), first: first)
    }
}
