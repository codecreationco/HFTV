import Foundation

/** Rules that shape the library the way this app shows it (same as the TV). */
enum Library {

    /** 4K libraries hold second copies of titles that already exist in 1080p, so they stay out of browsing. */
    static func isUhdView(_ v: BaseItem) -> Bool { v.title.range(of: "4K", options: .caseInsensitive) != nil }

    static func is4K(_ i: BaseItem) -> Bool {
        if i.videoHeight >= 2000 { return true }
        guard let p = i.path else { return false }
        return p.range(of: "(^|[/_ .-])4K([/_ .-]|$)|2160p", options: [.regularExpression, .caseInsensitive]) != nil
    }

    /** Identity of a movie or series across libraries: its TMDB, IMDB or TVDB id. */
    static func providerKey(_ i: BaseItem) -> String? {
        if let v = i.provider("Tmdb") { return "tmdb:\(v)" }
        if let v = i.provider("Imdb") { return "imdb:\(v)" }
        if let v = i.provider("Tvdb") { return "tvdb:\(v)" }
        return nil
    }

    static func dedupeKey(_ i: BaseItem) -> String {
        if i.isEpisode { return "ep|\(i.seriesName ?? "")|\(i.parentIndexNumber ?? -1)|\(i.indexNumber ?? -1)" }
        return providerKey(i) ?? "name|\(i.kind)|\(i.title)|\(i.productionYear ?? 0)"
    }

    /** One entry per title, the 1080p copy before the 4K one. Order is kept. */
    static func dedupe(_ items: [BaseItem]) -> [BaseItem] {
        var order: [String] = []
        var chosen: [String: BaseItem] = [:]
        for i in items {
            let k = dedupeKey(i)
            if let cur = chosen[k] {
                if is4K(cur) && !is4K(i) { chosen[k] = i }
            } else {
                order.append(k)
                chosen[k] = i
            }
        }
        return order.compactMap { chosen[$0] }
    }

    // ---------------------------------------------------------------- images

    private static var emby: Emby { Emby.shared }

    static func posterUrl(_ i: BaseItem) -> URL? {
        if i.isEpisode, let sid = i.seriesId, let t = i.seriesPrimaryImageTag {
            return emby.imageUrl(sid, "Primary", tag: t, maxHeight: 420)
        }
        if let t = i.tag("Primary") { return emby.imageUrl(i.id, "Primary", tag: t, maxHeight: 420) }
        return nil
    }

    static func thumbUrl(_ i: BaseItem) -> URL? {
        if i.isEpisode, let t = i.tag("Primary") { return emby.imageUrl(i.id, "Primary", tag: t, maxWidth: 560) }
        if let t = i.tag("Thumb") { return emby.imageUrl(i.id, "Thumb", tag: t, maxWidth: 560) }
        if let pid = i.parentThumbItemId, let t = i.parentThumbImageTag { return emby.imageUrl(pid, "Thumb", tag: t, maxWidth: 560) }
        return backdropUrl(i, width: 560) ?? posterUrl(i)
    }

    static func backdropUrl(_ i: BaseItem, width: Int = 1280) -> URL? {
        if let t = i.backdropImageTags?.first { return emby.imageUrl(i.id, "Backdrop", tag: t, maxWidth: width, index: 0) }
        if let pid = i.parentBackdropItemId, let t = i.parentBackdropImageTags?.first {
            return emby.imageUrl(pid, "Backdrop", tag: t, maxWidth: width, index: 0)
        }
        return nil
    }

    static func logoUrl(_ i: BaseItem) -> URL? {
        if !i.isEpisode, let t = i.tag("Logo") { return emby.imageUrl(i.id, "Logo", tag: t, maxWidth: 640) }
        if let pid = i.parentLogoItemId, let t = i.parentLogoImageTag { return emby.imageUrl(pid, "Logo", tag: t, maxWidth: 640) }
        return nil
    }
}

/** What makes a title good enough for a general row, and how rows are ranked (same as the TV). */
enum Quality {

    static func passes(_ i: BaseItem) -> Bool {
        guard let y = i.productionYear, let r = i.communityRating else { return false }
        switch y {
        case 2015...: return r >= 6.5
        case 2000...: return r >= 7.0
        case 1990...: return r >= 7.5
        default: return false
        }
    }

    static func classic(_ i: BaseItem) -> Bool { (i.productionYear ?? 9999) < 1990 && (i.communityRating ?? 0) >= 8.0 }

    static func premiere(_ i: BaseItem) -> Date? {
        guard let s = i.premiereDate?.prefix(10) else { return nil }
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd"
        return f.date(from: String(s))
    }

    static func score(_ i: BaseItem) -> Double {
        guard let r = i.communityRating else { return 0 }
        var q: Double
        if let c = i.criticRating { q = 0.75 * r + 0.25 * c / 10 }
        else if i.isSeries { q = r }
        else { q = min(r, 7.4) - 0.3 }
        if r >= 9.3 { q = min(q, 6.9) }
        if let p = premiere(i), p > Date().addingTimeInterval(-270 * 86400) { q = min(q, 7.6) }
        if i.tag("Thumb") == nil { q -= 0.5 }
        if i.tag("Logo") == nil { q -= 0.5 }
        if i.isSeries {
            switch i.childCount ?? 1 {
            case 1: break
            case 2: q += 0.15
            default: q += 0.25
            }
        }
        let y = Double(i.productionYear ?? 2000)
        return q + min(max((y - 2012) * 0.06, -0.6), 0.8)
    }

    static func isLatin(_ i: BaseItem) -> Bool {
        (i.originalTitle ?? "").unicodeScalars.allSatisfy { s in
            s.value <= 0x024F || (0x1E00...0x1EFF).contains(s.value) || (0x2000...0x206F).contains(s.value)
        }
    }

    static func isKids(_ i: BaseItem) -> Bool {
        let rating = i.officialRating ?? ""
        if rating.range(of: "^(TV-Y7?|TV-G|G|[0-9]|1[0-2]|U|PG)$", options: [.regularExpression, .caseInsensitive]) != nil { return true }
        return i.genreList.contains { ["Family", "Children", "Kids"].contains($0) }
    }

    static func allowedPath(_ i: BaseItem) -> Bool {
        (i.path ?? "").range(of: "/(Movies_Hollywood|Movies_4K|Movies_Asian|TVShows_[A-Za-z0-9]+|Anime_TV|Anime_Movies|AAKT/Asian)/", options: .regularExpression) != nil
    }

    static func asianPath(_ i: BaseItem) -> Bool {
        (i.path ?? "").range(of: "/(Anime_TV|Anime_Movies|AAKT/Asian|Movies_Asian)/", options: .regularExpression) != nil
    }

    /** In the libraries that mix every country: the only series worth comparing with the Asian library. */
    static func mixedSeries(_ i: BaseItem) -> Bool { i.isSeries && (i.path ?? "").contains("/TvShows/") }

    /**
     * An Asian series, wherever the server keeps it: the 4K library mixes them in, some under an English
     * name. asianIds: provider ids of the Asian library. Anime is a kind of its own, not "Asian".
     */
    static func asianSeries(_ i: BaseItem, _ asianIds: Set<String>) -> Bool {
        guard i.isSeries else { return false }
        if (i.path ?? "").contains("/AAKT/Asian/") { return true }
        guard mixedSeries(i) else { return false }
        if providerIds(i).contains(where: { asianIds.contains($0) }) { return true }
        return hasAsianLetters(i.originalTitle ?? "") && !i.genreList.contains { $0 == "Animation" || $0 == "Anime" }
    }

    static func providerIds(_ i: BaseItem) -> [String] {
        ["Tmdb", "Imdb", "Tvdb"].compactMap { n in i.provider(n).map { "\(n.lowercased()):\($0)" } }
    }

    /** Letters of the languages the "TV - Asian" library is made of, Indian ones included as the server files them. */
    private static let asianLetters: [ClosedRange<UInt32>] = [
        0x0900...0x109F, 0x1100...0x11FF, 0x1780...0x17FF, 0x3040...0x30FF, 0x3130...0x318F, 0x3400...0x9FFF, 0xAC00...0xD7AF,
    ]
    private static func hasAsianLetters(_ s: String) -> Bool {
        s.unicodeScalars.contains { c in asianLetters.contains { $0.contains(c.value) } }
    }

    private static let europe: Set<String> = [
        "France", "Germany", "Spain", "Italy", "Denmark", "Sweden", "Norway", "Finland", "Iceland", "Belgium",
        "Netherlands", "Poland", "Austria", "Switzerland", "Portugal", "Czech Republic", "Czechia", "Greece",
        "Hungary", "Romania", "Luxembourg",
    ]

    static func european(_ i: BaseItem) -> Bool { i.productionLocations?.first.map { europe.contains($0) } ?? false }

    static func dubbed(_ i: BaseItem) -> Bool {
        (i.path ?? "").range(of: "/AAKT/Arabic|dubbed|مدبلج", options: [.regularExpression, .caseInsensitive]) != nil
    }
}
