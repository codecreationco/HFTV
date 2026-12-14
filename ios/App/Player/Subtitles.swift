import Foundation

/** One line of subtitles and when it shows. */
struct Cue {
    let start: Double
    let end: Double
    let text: String
}

/**
 * Subtitles are fetched from the server as WebVTT and drawn by the app, so their size can change
 * and they look the same whatever the stream is.
 */
enum Subtitles {

    static func isText(_ s: MediaStream) -> Bool {
        let c = (s.codec ?? "").lowercased()
        return !["pgssub", "pgs", "dvdsub", "dvbsub", "dvb_subtitle", "hdmv_pgs_subtitle", "vobsub"].contains(c)
    }

    static func url(itemId: String, sourceId: String, index: Int) -> URL {
        Emby.shared.url("/Videos/\(itemId)/\(sourceId)/Subtitles/\(index)/Stream.vtt", ["api_key": Emby.shared.token])
    }

    static func load(itemId: String, sourceId: String, index: Int) async -> [Cue] {
        var r = URLRequest(url: url(itemId: itemId, sourceId: sourceId, index: index))
        for (k, v) in Emby.shared.headers { r.setValue(v, forHTTPHeaderField: k) }
        r.timeoutInterval = 60
        guard let (data, _) = try? await URLSession.shared.data(for: r) else { return [] }
        return parse(String(decoding: data, as: UTF8.self))
    }

    static func parse(_ vtt: String) -> [Cue] {
        var cues: [Cue] = []
        let blocks = vtt.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
            .components(separatedBy: "\n\n")
        for block in blocks {
            let lines = block.split(separator: "\n", omittingEmptySubsequences: false).map(String.init)
            guard let ti = lines.firstIndex(where: { $0.contains("-->") }) else { continue }
            let parts = lines[ti].components(separatedBy: "-->")
            guard parts.count == 2, let a = time(parts[0]), let b = time(parts[1]) else { continue }
            let text = lines[(ti + 1)...].map(clean).filter { !$0.isEmpty }.joined(separator: "\n")
            if !text.isEmpty { cues.append(Cue(start: a, end: b, text: text)) }
        }
        return cues.sorted { $0.start < $1.start }
    }

    /** "01:02:03.456" or "02:03.456" (and "," as the decimal mark) → seconds. */
    private static func time(_ s: String) -> Double? {
        let token = s.trimmingCharacters(in: .whitespaces).split(separator: " ").first.map(String.init) ?? ""
        let f = token.replacingOccurrences(of: ",", with: ".").split(separator: ":").map(String.init)
        guard f.count >= 2 else { return nil }
        var total = 0.0
        for p in f {
            guard let v = Double(p) else { return nil }
            total = total * 60 + v
        }
        return total
    }

    private static func clean(_ line: String) -> String {
        var s = line
        // Styling tags (<i>, <c.x>, {\an8}) are dropped; the words stay.
        s = s.replacingOccurrences(of: "<[^>]+>", with: "", options: .regularExpression)
        s = s.replacingOccurrences(of: "\\{[^}]*\\}", with: "", options: .regularExpression)
        s = s.replacingOccurrences(of: "&amp;", with: "&").replacingOccurrences(of: "&lt;", with: "<")
            .replacingOccurrences(of: "&gt;", with: ">").replacingOccurrences(of: "&nbsp;", with: " ")
        return s.trimmingCharacters(in: .whitespaces)
    }

    /** The cue showing at time t; cues are sorted by start. */
    static func at(_ t: Double, in cues: [Cue]) -> String? {
        var lo = 0, hi = cues.count - 1, found = -1
        while lo <= hi {
            let mid = (lo + hi) / 2
            if cues[mid].start <= t { found = mid; lo = mid + 1 } else { hi = mid - 1 }
        }
        guard found >= 0 else { return nil }
        // Overlapping cues: show every one still on screen.
        var lines: [String] = []
        var i = found
        while i >= 0 && i > found - 4 {
            if cues[i].start <= t && t < cues[i].end { lines.insert(cues[i].text, at: 0) }
            i -= 1
        }
        return lines.isEmpty ? nil : lines.joined(separator: "\n")
    }
}
