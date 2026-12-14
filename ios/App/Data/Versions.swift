import Foundation

/**
 Some titles exist twice in different languages (original and Arabic dubbed). Emby links the two by
 their TMDB/IMDB id and copies watch progress from one to the other, so both look "in progress".

 The app remembers which copy the user actually plays, per title, and treats the other copy's progress
 as not theirs: it stays out of "continue watching" and shows as unwatched. The choice is kept on the
 device and in the user's Emby display preferences ("versions"), shared with the TV.
 */
@MainActor
final class Versions: ObservableObject {
    static let shared = Versions()

    struct Pick: Codable, Equatable {
        var id: String
        var at: Int64
    }

    /** Title key (e.g. "tmdb:31654") → the series or movie the user watches. */
    @Published private(set) var chosen: [String: Pick] = [:]
    /** Series id → title key. Episodes don't carry their series' ids, so these are looked up once. */
    private var seriesKeys: [String: String?] = [:]
    private var synced = false

    private init() {
        if let d = UserDefaults.standard.data(forKey: "versions"),
           let m = try? JSONDecoder().decode([String: Pick].self, from: d) { chosen = m }
    }

    private var emby: Emby { Emby.shared }

    func ownerId(_ i: BaseItem) -> String { i.isEpisode ? (i.seriesId ?? i.id) : i.id }

    func keyOf(_ i: BaseItem) -> String? {
        if i.isEpisode { return i.seriesId.flatMap { seriesKeys[$0] ?? nil } }
        return Library.providerKey(i)
    }

    func isOtherCopy(key: String?, ownerId: String) -> Bool {
        guard let key, let p = chosen[key] else { return false }
        return p.id != ownerId
    }

    /** True when the user watches another copy of this title, so the progress Emby shows here is borrowed. */
    func isOtherCopy(_ i: BaseItem) -> Bool { isOtherCopy(key: keyOf(i), ownerId: ownerId(i)) }

    /** Progress as the user sees it: none when it belongs to the other language copy. */
    func progress(_ i: BaseItem) -> Double { isOtherCopy(i) ? 0 : i.progress }

    func keyForSeries(_ seriesId: String) async -> String? {
        if seriesKeys[seriesId] == nil {
            let s = try? await emby.byIds([seriesId]).first
            seriesKeys[seriesId] = .some(s.flatMap(Library.providerKey))
        }
        return seriesKeys[seriesId] ?? nil
    }

    /** Looks up the series behind any episodes so isOtherCopy can answer for them. */
    func learn(_ items: [BaseItem]) async {
        var missing: [String] = []
        for i in items where i.isEpisode {
            if let sid = i.seriesId, seriesKeys[sid] == nil, !missing.contains(sid) { missing.append(sid) }
        }
        if missing.isEmpty { return }
        guard let found = try? await emby.byIds(missing) else { return }
        for s in found { seriesKeys[s.id] = .some(Library.providerKey(s)) }
        for id in missing where seriesKeys[id] == nil { seriesKeys[id] = .some(nil) }
    }

    /**
     Drops entries whose progress belongs to the other copy of the title. When no copy has been
     chosen yet, only the first entry per title stays (Emby lists the one played last first).
     */
    func filterMine(_ items: [BaseItem]) async -> [BaseItem] {
        await learn(items)
        var seen = Set<String>()
        return items.filter { i in
            if isOtherCopy(i) { return false }
            guard let k = keyOf(i) else { return true }
            return seen.insert(k).inserted
        }
    }

    /** Called when playback starts: from now on this copy is the one the user watches. */
    func choose(_ key: String, ownerId: String) async {
        if chosen[key]?.id == ownerId { return }
        chosen[key] = Pick(id: ownerId, at: UserLists.now)
        saveLocal()
        await push()
    }

    /** Merges the server's choices with this device's; the newer choice per title wins. */
    func sync(force: Bool = false) async {
        if synced && !force { return }
        guard let remote = await readRemote() else { return }
        synced = true
        merge(remote)
        saveLocal()
        if chosen.contains(where: { remote[$0.key] != $0.value }) { await push() }
    }

    private func merge(_ other: [String: Pick]) {
        for (k, v) in other where (chosen[k]?.at ?? -1) < v.at { chosen[k] = v }
    }

    private func saveLocal() {
        if let d = try? JSONEncoder().encode(chosen) { UserDefaults.standard.set(d, forKey: "versions") }
    }

    private static func decode(_ custom: [String: Any]) -> [String: Pick]? {
        guard let raw = custom["versions"] as? String, let d = raw.data(using: .utf8) else { return nil }
        return try? JSONDecoder().decode([String: Pick].self, from: d)
    }

    private func readRemote() async -> [String: Pick]? {
        guard let doc = try? await emby.appPrefs() else { return nil }
        return Self.decode(doc["CustomPrefs"] as? [String: Any] ?? [:]) ?? [:]
    }

    /** Writes the merged choices back without touching anything else in the record. */
    private func push() async {
        guard var doc = try? await emby.appPrefs() else { return }
        var c = doc["CustomPrefs"] as? [String: Any] ?? [:]
        if let remote = Self.decode(c) { merge(remote) }
        guard let d = try? JSONEncoder().encode(chosen) else { return }
        c["versions"] = String(decoding: d, as: UTF8.self)
        doc["Id"] = "hftv"
        doc["Client"] = "hftv"
        doc["CustomPrefs"] = c
        try? await emby.saveAppPrefs(doc)
        saveLocal()
    }
}
