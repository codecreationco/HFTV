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

/** A title marked by the user: its series or movie id, and its TMDB/IMDB key so every copy matches. */
struct Mark: Codable, Hashable {
    var id: String
    var key: String?
    var at: Int64?
}

@MainActor
final class UserLists: ObservableObject {
    static let shared = UserLists()

    @Published private(set) var mine: [String: Mine] = [:]
    @Published private(set) var waiting: [String: Waiting] = [:]
    /** Kept out of every row and list; only search still finds them. Shared with the TV. */
    @Published private(set) var hidden: [String: Mark] = [:]
    /** Taken off "continue watching" until played again. Shared with the TV. */
    @Published private(set) var dismissed: [String: Mark] = [:]
    @Published private(set) var loaded = false
    private var custom: [String: Any] = [:]

    private var emby: Emby { Emby.shared }

    func load(force: Bool = false) async {
        if loaded && !force { return }
        var found: [String: Any]?
        for wait in [0, 1.5, 4] {
            if wait > 0 { try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000)) }
            found = try? await emby.appPrefs()
            if found != nil { break }
        }
        guard let doc = found else { return }
        custom = doc["CustomPrefs"] as? [String: Any] ?? [:]
        mine = Dictionary(decode([Mine].self, "mylist")?.map { ($0.id, $0) } ?? [], uniquingKeysWith: { a, _ in a })
        waiting = Dictionary(decode([Waiting].self, "waiting")?.map { ($0.id, $0) } ?? [], uniquingKeysWith: { a, _ in a })
        hidden = Dictionary(decode([Mark].self, "hidden")?.map { ($0.id, $0) } ?? [], uniquingKeysWith: { a, _ in a })
        dismissed = Dictionary(decode([Mark].self, "dismissed")?.map { ($0.id, $0) } ?? [], uniquingKeysWith: { a, _ in a })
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

    // ---------------------------------------------------------------- hidden and taken off "continue watching"

    private static func find(_ m: [String: Mark], _ id: String, _ key: String?) -> Mark? {
        if let x = m[id] { return x }
        guard let key else { return nil }
        return m.values.first { $0.key == key }
    }

    private static func drop(_ m: inout [String: Mark], _ id: String, _ key: String?) -> Bool {
        let gone = Array(m.filter { $0.key == id || (key != nil && $0.value.key == key) }.keys)
        for k in gone { m[k] = nil }
        return !gone.isEmpty
    }

    func isHidden(_ id: String, _ key: String?) -> Bool { Self.find(hidden, id, key) != nil }

    /** Hidden by the user: kept out of every row and list (search still finds it). */
    func isHidden(_ i: BaseItem) -> Bool {
        let v = Versions.shared
        return isHidden(v.ownerId(i), v.keyOf(i))
    }

    func setHidden(_ i: BaseItem, _ hide: Bool) async {
        let v = Versions.shared
        let id = v.ownerId(i), key = v.keyOf(i)
        if hide { hidden[id] = Mark(id: id, key: key, at: Self.now) } else { _ = Self.drop(&hidden, id, key) }
        await save()
    }

    private static let iso: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f
    }()

    private static func millis(_ s: String?) -> Int64 {
        guard let s else { return 0 }
        // Emby writes seven fractional digits; the formatter wants at most three.
        let trimmed = s.replacingOccurrences(of: "(\\.\\d{3})\\d+", with: "$1", options: .regularExpression)
        let d = iso.date(from: trimmed) ?? ISO8601DateFormatter().date(from: s)
        return d.map { Int64($0.timeIntervalSince1970 * 1000) } ?? 0
    }

    /** Taken off "continue watching" and not played since. */
    func isDismissed(_ i: BaseItem) -> Bool {
        let v = Versions.shared
        guard let m = Self.find(dismissed, v.ownerId(i), v.keyOf(i)) else { return false }
        return Self.millis(i.userData?.lastPlayedDate) <= (m.at ?? 0)
    }

    func dismiss(_ i: BaseItem) async {
        let v = Versions.shared
        let id = v.ownerId(i)
        dismissed[id] = Mark(id: id, key: v.keyOf(i), at: Self.now)
        // Only the newest few hundred matter.
        for m in dismissed.values.sorted(by: { ($0.at ?? 0) > ($1.at ?? 0) }).dropFirst(300) { dismissed[m.id] = nil }
        await save()
    }

    /** Playing a title puts it back in "continue watching". */
    func undismiss(_ id: String, _ key: String?) async {
        if Self.drop(&dismissed, id, key) { await save() }
    }

    /** Writes the lists back; every other key in the record is kept. The last device to save a list wins. */
    private func save() async {
        guard var doc = try? await emby.appPrefs() else { return }
        var c = doc["CustomPrefs"] as? [String: Any] ?? [:]
        // The record could not be read at launch: keep what it holds instead of writing over it.
        if !loaded {
            custom = c
            for x in decode([Mine].self, "mylist") ?? [] where mine[x.id] == nil { mine[x.id] = x }
            for x in decode([Waiting].self, "waiting") ?? [] where waiting[x.id] == nil { waiting[x.id] = x }
            for x in decode([Mark].self, "hidden") ?? [] where hidden[x.id] == nil { hidden[x.id] = x }
            for x in decode([Mark].self, "dismissed") ?? [] where dismissed[x.id] == nil { dismissed[x.id] = x }
            loaded = true
        }
        let enc = JSONEncoder()
        if let d = try? enc.encode(mine.values.sorted { ($0.at ?? 0) > ($1.at ?? 0) }) { c["mylist"] = String(decoding: d, as: UTF8.self) }
        if let d = try? enc.encode(Array(waiting.values)) { c["waiting"] = String(decoding: d, as: UTF8.self) }
        if let d = try? enc.encode(hidden.values.sorted { ($0.at ?? 0) > ($1.at ?? 0) }) { c["hidden"] = String(decoding: d, as: UTF8.self) }
        if let d = try? enc.encode(dismissed.values.sorted { ($0.at ?? 0) > ($1.at ?? 0) }) { c["dismissed"] = String(decoding: d, as: UTF8.self) }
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
