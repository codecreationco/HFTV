import Foundation
import Security

struct EmbyError: LocalizedError {
    let code: Int
    let message: String
    var errorDescription: String? { message }
}

struct Session: Codable {
    var server: String
    var userId: String
    var token: String
    var userName: String
}

/** Any string as a coding key: lets the decoder rename "SeriesId" to "seriesId". */
struct AnyKey: CodingKey {
    var stringValue: String
    var intValue: Int?
    init(_ s: String) { stringValue = s }
    init?(stringValue: String) { self.stringValue = stringValue }
    init?(intValue: Int) { stringValue = "\(intValue)"; self.intValue = intValue }
}

/** Thin client for the parts of the Emby REST API this app uses. */
final class Emby: @unchecked Sendable {
    static let shared = Emby()

    private(set) var session: Session?
    let deviceId: String
    let decoder: JSONDecoder
    private let http: URLSession

    static let heroFields = "Overview,Genres,CommunityRating,OfficialRating,ProductionYear,ProviderIds,Path"
    static let shelfFields = heroFields + ",OriginalTitle,PremiereDate,CriticRating,ChildCount,ProductionLocations,Status"

    private init() {
        let d = UserDefaults.standard
        if let id = d.string(forKey: "deviceId") {
            deviceId = id
        } else {
            let id = UUID().uuidString
            d.set(id, forKey: "deviceId")
            deviceId = id
        }
        let dec = JSONDecoder()
        dec.keyDecodingStrategy = .custom { keys in
            let k = keys.last!.stringValue
            return AnyKey(k.prefix(1).lowercased() + k.dropFirst())
        }
        decoder = dec
        let cfg = URLSessionConfiguration.default
        cfg.timeoutIntervalForRequest = 40
        http = URLSession(configuration: cfg)
        session = Keychain.load()
    }

    var userId: String { session?.userId ?? "" }
    var token: String { session?.token ?? "" }

    private var authHeader: String {
        "Emby UserId=\"\(userId)\", Client=\"HFTV\", Device=\"iPhone\", DeviceId=\"\(deviceId)\", Version=\"0.1\""
    }

    func url(_ path: String, _ query: [String: Any?] = [:], server: String? = nil) -> URL {
        var base = server ?? session?.server ?? ""
        while base.hasSuffix("/") { base.removeLast() }
        var c = URLComponents(string: base + "/emby" + path)!
        let items = query.compactMap { k, v -> URLQueryItem? in
            guard let v else { return nil }
            return URLQueryItem(name: k, value: "\(v)")
        }.sorted { $0.name < $1.name }
        if !items.isEmpty { c.queryItems = (c.queryItems ?? []) + items }
        return c.url!
    }

    /** A server path that came back from Emby ("/videos/…") as a full URL the player can open. */
    func absolute(_ path: String) -> URL? {
        var base = session?.server ?? ""
        while base.hasSuffix("/") { base.removeLast() }
        let p = path.lowercased().hasPrefix("/emby") ? path : "/emby" + path
        return URL(string: base + p)
    }

    /** Headers for our own server, for the player's requests. */
    var headers: [String: String] { ["X-Emby-Authorization": authHeader, "X-Emby-Token": token] }

    private func send(_ req: URLRequest) async throws -> Data {
        var r = req
        r.setValue(authHeader, forHTTPHeaderField: "X-Emby-Authorization")
        if let t = session?.token { r.setValue(t, forHTTPHeaderField: "X-Emby-Token") }
        r.setValue("application/json", forHTTPHeaderField: "Accept")
        let (data, resp) = try await http.data(for: r)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(code) else {
            throw EmbyError(code: code, message: "HTTP \(code): " + String(decoding: data.prefix(200), as: UTF8.self))
        }
        return data
    }

    func get<T: Decodable>(_ path: String, _ q: [String: Any?] = [:], server: String? = nil) async throws -> T {
        try decoder.decode(T.self, from: try await send(URLRequest(url: url(path, q, server: server))))
    }

    @discardableResult
    func post(_ path: String, _ q: [String: Any?] = [:], json: Any? = nil, server: String? = nil) async throws -> Data {
        var r = URLRequest(url: url(path, q, server: server))
        r.httpMethod = "POST"
        r.setValue("application/json", forHTTPHeaderField: "Content-Type")
        r.httpBody = try JSONSerialization.data(withJSONObject: json ?? [String: Any]())
        return try await send(r)
    }

    // ---------------------------------------------------------------- auth

    func login(server: String, user: String, password: String) async throws {
        var base = server.trimmingCharacters(in: .whitespacesAndNewlines)
        if !base.lowercased().hasPrefix("http") { base = "https://" + base }
        while base.hasSuffix("/") { base.removeLast() }
        let data = try await post("/Users/AuthenticateByName", json: ["Username": user, "Pw": password], server: base)
        struct U: Decodable { var id: String; var name: String? }
        struct R: Decodable { var user: U; var accessToken: String }
        let r = try decoder.decode(R.self, from: data)
        let s = Session(server: base, userId: r.user.id, token: r.accessToken, userName: r.user.name ?? user)
        session = s
        Keychain.save(s)
    }

    func logout() {
        let s = session
        session = nil
        Keychain.clear()
        if s != nil { Task { try? await post("/Sessions/Logout") } }
    }

    // ---------------------------------------------------------------- browsing

    func views() async throws -> [BaseItem] {
        let r: ItemsResult = try await get("/Users/\(userId)/Views")
        return r.items
    }

    func resume() async throws -> [BaseItem] {
        let r: ItemsResult = try await get("/Users/\(userId)/Items/Resume", [
            "Limit": 30, "MediaTypes": "Video", "Fields": Emby.heroFields + ",MediaSources", "ImageTypeLimit": 1,
        ])
        return r.items
    }

    /** Titles by id, with what a "continue watching" card needs. */
    func resumeByIds(_ ids: [String]) async throws -> [BaseItem] {
        if ids.isEmpty { return [] }
        let r: ItemsResult = try await get("/Users/\(userId)/Items", [
            "Ids": ids.joined(separator: ","), "Fields": Emby.heroFields + ",MediaSources", "ImageTypeLimit": 1,
        ])
        return r.items
    }

    func nextUp(limit: Int = 30, seriesId: String? = nil) async throws -> [BaseItem] {
        let r: ItemsResult = try await get("/Shows/NextUp", [
            "UserId": userId, "Limit": limit, "SeriesId": seriesId, "Fields": Emby.heroFields + ",MediaSources", "ImageTypeLimit": 1,
        ])
        return r.items
    }

    func latest(parentId: String, limit: Int = 40) async throws -> [BaseItem] {
        try await get("/Users/\(userId)/Items/Latest", [
            "ParentId": parentId, "Limit": limit, "Fields": Emby.shelfFields, "ImageTypeLimit": 1,
        ])
    }

    func shelfItems(_ q: [String: Any?]) async throws -> [BaseItem] {
        var p: [String: Any?] = [
            "Recursive": true, "ImageTypeLimit": 1, "EnableUserData": true, "Fields": Emby.shelfFields,
        ]
        for (k, v) in q { p[k] = v }
        let r: ItemsResult = try await get("/Users/\(userId)/Items", p)
        return r.items
    }

    /** A part of every movie and series there is, with only what Catalog needs; raw, as it is a lot to decode. */
    func catalogPage(start: Int, limit: Int) async throws -> Data {
        try await send(URLRequest(url: url("/Users/\(userId)/Items", [
            "Recursive": true, "IncludeItemTypes": "Movie,Series", "StartIndex": start, "Limit": limit,
            "SortBy": "DateCreated", "SortOrder": "Descending", "EnableImages": false, "EnableUserData": false,
            "Fields": "ProviderIds,Path,Genres,CriticRating,ProductionYear,OriginalTitle,ProductionLocations",
        ])))
    }

    /** What tells titles apart and where they are from, for comparing whole libraries. */
    func titles(_ parentId: String, type: String) async throws -> [BaseItem] {
        try await shelfItems([
            "ParentId": parentId, "IncludeItemTypes": type, "Fields": "ProviderIds,Path,OriginalTitle,Genres",
            "EnableImages": false, "EnableUserData": false, "Limit": 6000,
        ])
    }

    func byIds(_ ids: [String]) async throws -> [BaseItem] {
        if ids.isEmpty { return [] }
        var out: [BaseItem] = []
        for chunk in stride(from: 0, to: ids.count, by: 80).map({ Array(ids[$0..<min($0 + 80, ids.count)]) }) {
            out += try await shelfItems(["Ids": chunk.joined(separator: ",")])
        }
        return out
    }

    func similar(_ id: String, limit: Int = 24) async throws -> [BaseItem] {
        let r: ItemsResult = try await get("/Items/\(id)/Similar", [
            "UserId": userId, "Limit": limit, "ImageTypeLimit": 1, "Fields": Emby.shelfFields,
        ])
        return r.items
    }

    func item(_ id: String) async throws -> BaseItem {
        try await get("/Users/\(userId)/Items/\(id)")
    }

    func seasons(_ seriesId: String) async throws -> [BaseItem] {
        let r: ItemsResult = try await get("/Shows/\(seriesId)/Seasons", ["UserId": userId])
        return r.items
    }

    func episodes(_ seriesId: String, seasonId: String? = nil) async throws -> [BaseItem] {
        let r: ItemsResult = try await get("/Shows/\(seriesId)/Episodes", [
            "UserId": userId, "SeasonId": seasonId, "Fields": "Overview,Path,Chapters",
        ])
        return r.items
    }

    /** Every copy of a title across libraries (1080p, 4K, dubbed), by a provider key such as "tmdb:70523". */
    func copies(_ providerKey: String, type: String) async throws -> [BaseItem] {
        let r: ItemsResult = try await get("/Users/\(userId)/Items", [
            "AnyProviderIdEquals": providerKey.replacingOccurrences(of: ":", with: "."), "IncludeItemTypes": type,
            "Recursive": true, "Fields": "Path,ProviderIds,MediaSources",
        ])
        return r.items
    }

    func search(_ term: String) async throws -> [BaseItem] {
        try await shelfItems(["SearchTerm": term, "IncludeItemTypes": "Movie,Series", "Limit": 60])
    }

    // ---------------------------------------------------------------- the app's record in the user's display preferences

    func appPrefs() async throws -> [String: Any] {
        let data = try await send(URLRequest(url: url("/DisplayPreferences/hftv", ["UserId": userId, "Client": "hftv"])))
        return (try JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:]
    }

    func saveAppPrefs(_ doc: [String: Any]) async throws {
        try await post("/DisplayPreferences/hftv", ["UserId": userId, "Client": "hftv"], json: doc)
    }

    // ---------------------------------------------------------------- playback

    /** What this iPhone plays as it is, and how the server should repackage the rest (MKV → HLS). */
    static let deviceProfile: [String: Any] = [
        "MaxStreamingBitrate": 120_000_000,
        "MaxStaticBitrate": 120_000_000,
        "DirectPlayProfiles": [
            ["Container": "mp4,m4v,mov", "Type": "Video", "VideoCodec": "h264,hevc", "AudioCodec": "aac,ac3,eac3,mp3,alac"],
        ],
        "TranscodingProfiles": [
            [
                "Container": "ts", "Type": "Video", "Protocol": "hls", "Context": "Streaming",
                "VideoCodec": "h264", "AudioCodec": "aac,ac3,eac3", "MaxAudioChannels": "6",
                "MinSegments": 1, "BreakOnNonKeyFrames": true,
            ],
        ],
        "CodecProfiles": [
            // 10-bit H.264 has no hardware decoder on the iPhone.
            ["Type": "Video", "Codec": "h264", "Conditions": [
                ["Condition": "LessThanEqual", "Property": "VideoBitDepth", "Value": "8", "IsRequired": false],
            ]],
        ],
        "SubtitleProfiles": [
            ["Format": "vtt", "Method": "Hls"],
        ],
        "ContainerProfiles": [],
    ]

    func playbackInfo(_ itemId: String, startTicks: Int64, isPlayback: Bool) async throws -> PlaybackInfo {
        let data = try await post("/Items/\(itemId)/PlaybackInfo", [
            "UserId": userId, "StartTimeTicks": startTicks, "IsPlayback": isPlayback,
            "AutoOpenLiveStream": isPlayback, "MaxStreamingBitrate": 120_000_000,
        ], json: ["DeviceProfile": Emby.deviceProfile])
        return try decoder.decode(PlaybackInfo.self, from: data)
    }

    /** The file as it is, for MP4 files the iPhone plays directly. */
    func staticUrl(_ itemId: String, source: MediaSource, session: String) -> URL {
        let container = (source.container ?? "mp4").components(separatedBy: ",").first ?? "mp4"
        return url("/Videos/\(itemId)/stream.\(container)", [
            "Static": true, "MediaSourceId": source.id, "PlaySessionId": session, "DeviceId": deviceId, "api_key": token,
        ])
    }

    /**
     * The picture kept as it is, the sound made AAC, repackaged by the server as HLS: no re-encoding of the
     * video, so it is light on the server. HEVC goes in fMP4 segments, which is what the iPhone accepts.
     */
    func remuxUrl(_ itemId: String, source: MediaSource, session: String, audioIndex: Int?, hevc: Bool) -> URL {
        url("/Videos/\(itemId)/master.m3u8", [
            "MediaSourceId": source.id, "PlaySessionId": session, "DeviceId": deviceId, "api_key": token,
            "VideoCodec": hevc ? "hevc,h264" : "h264", "AudioCodec": "aac", "AudioStreamIndex": audioIndex,
            "MaxAudioChannels": 6, "TranscodingMaxAudioChannels": 6,
            "AllowVideoStreamCopy": true, "AllowAudioStreamCopy": false,
            "SegmentContainer": hevc ? "mp4" : "ts", "MinSegments": 1, "BreakOnNonKeyFrames": true,
        ])
    }

    /** The picture made again by the server at a lower size and rate, as plain 8-bit H.264. */
    func repackUrl(_ itemId: String, source: MediaSource, session: String, audioIndex: Int?, maxHeight: Int, bitrate: Int) -> URL {
        url("/Videos/\(itemId)/master.m3u8", [
            "MediaSourceId": source.id, "PlaySessionId": session, "DeviceId": deviceId, "api_key": token,
            "VideoCodec": "h264", "AudioCodec": "aac", "AudioStreamIndex": audioIndex,
            "MaxAudioChannels": 2, "TranscodingMaxAudioChannels": 2, "AudioBitrate": 192_000,
            "MaxHeight": maxHeight, "MaxWidth": maxHeight * 16 / 9, "VideoBitrate": bitrate,
            "AllowVideoStreamCopy": false, "AllowAudioStreamCopy": false,
            "SegmentContainer": "ts", "MinSegments": 1, "BreakOnNonKeyFrames": true,
        ])
    }

    /** event: "" (start), "/Progress" or "/Stopped". Failures are ignored: playback must not stop for this. */
    func report(_ event: String, _ body: [String: Any]) async {
        _ = try? await post("/Sessions/Playing" + event, json: body)
    }

    func stopEncoding(_ playSessionId: String) async {
        var r = URLRequest(url: url("/Videos/ActiveEncodings", ["DeviceId": deviceId, "PlaySessionId": playSessionId]))
        r.httpMethod = "DELETE"
        _ = try? await send(r)
    }

    func imageUrl(_ itemId: String, _ type: String, tag: String?, maxHeight: Int? = nil, maxWidth: Int? = nil, index: Int? = nil) -> URL {
        url("/Items/\(itemId)/Images/\(type)" + (index.map { "/\($0)" } ?? ""), [
            "tag": tag, "maxHeight": maxHeight, "maxWidth": maxWidth, "quality": 85,
        ])
    }
}

/** The session token lives in the Keychain, never in the app's files. */
enum Keychain {
    private static let account = "hftv.session"

    static func save(_ s: Session) {
        guard let data = try? JSONEncoder().encode(s) else { return }
        clear()
        let q: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword, kSecAttrAccount as String: account,
            kSecValueData as String: data, kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlock,
        ]
        SecItemAdd(q as CFDictionary, nil)
    }

    static func load() -> Session? {
        let q: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword, kSecAttrAccount as String: account,
            kSecReturnData as String: true, kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var out: AnyObject?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let data = out as? Data else { return nil }
        return try? JSONDecoder().decode(Session.self, from: data)
    }

    static func clear() {
        SecItemDelete([kSecClass as String: kSecClassGenericPassword, kSecAttrAccount as String: account] as CFDictionary)
    }
}
