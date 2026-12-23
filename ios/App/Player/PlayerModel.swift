import Foundation
import AVFoundation
import AVKit
import Combine

/** A lighter picture made by the server: plain 8-bit H.264 at this size and rate. */
struct Reduced: Equatable {
    let height: Int
    let bitrate: Int
    let label: String
}

let reducedLevels = [
    Reduced(height: 1080, bitrate: 8_000_000, label: "1080p · خفيفة"),
    Reduced(height: 720, bitrate: 4_000_000, label: "720p"),
    Reduced(height: 480, bitrate: 1_500_000, label: "480p · أخف شي"),
]

let speeds: [Float] = [1, 1.25, 1.5, 1.75, 2, 2.25, 2.5]

/** 1.5 → "1.5×", 2.0 → "2×" */
func speedLabel(_ v: Float) -> String { String(format: "%g×", Double(v)) }

struct TrackChoice: Identifiable, Hashable {
    let index: Int
    let label: String
    var id: Int { index }
}

@MainActor
final class PlayerModel: NSObject, ObservableObject {
    let player = AVPlayer()

    @Published var item: BaseItem?
    @Published var position: Double = 0
    @Published var duration: Double = 0
    @Published var playing = false
    @Published var buffering = true
    @Published var error: String?
    @Published var note: String?
    @Published var intro: ClosedRange<Double>?
    @Published var credits: Double?
    @Published var countdown: Int?
    @Published var subtitleText: String?
    @Published var subtitleSize: Double = UserDefaults.standard.object(forKey: "subSize") as? Double ?? 1.0
    /** Subtitles show this many seconds later (negative: earlier); kept on this phone per file and subtitle. */
    @Published private(set) var subtitleDelay: Double = 0
    /** Back to 1 every time a title is opened; stays from one episode to the next. */
    @Published private(set) var speed: Float = 1
    @Published var audioIndex: Int?
    @Published var subtitleIndex: Int?
    @Published var reduced: Reduced?
    @Published var usingUHD = false
    @Published var finished = false

    private(set) var source: MediaSource?
    private var playSession = ""
    private var method = "DirectStream"
    private var cues: [Cue] = []
    private var episodes: [BaseItem] = []
    private var hd: BaseItem?
    private var uhd: BaseItem?
    private var reducedKey = ""
    private var startAt: Double = 0
    private var triedFallback = false
    private var countdownFrom: Date?
    private var countdownCancelled = false
    private var timeObserver: Any?
    private var statusObservation: NSKeyValueObservation?
    private var endObserver: NSObjectProtocol?
    private var progressTask: Task<Void, Never>?
    var pip: AVPictureInPictureController?

    private var emby: Emby { Emby.shared }

    override init() {
        super.init()
        player.allowsExternalPlayback = true
        timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.25, preferredTimescale: 600), queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.tick() }
        }
    }

    // ---------------------------------------------------------------- starting

    func start(_ req: PlayRequest) async {
        do {
            let asked = try await emby.item(req.itemId)
            var owner = asked
            if asked.isEpisode, let sid = asked.seriesId { owner = try await emby.item(sid) }
            let key = Library.providerKey(owner)
            await findCopies(owner, key)
            var item = asked
            if let hd, hd.id != owner.id, let m = await matching(asked, hd) { item = m }
            if item.chapters == nil, let full = try? await emby.item(item.id) { item = full }
            // Dubbed and original copies share progress on the server. If the user watches the other
            // copy, this one's position is not theirs: start at the beginning, and make this the copy.
            // The 1080p and 4K copies count as one copy.
            let versions = Versions.shared
            let mine = hd ?? owner
            let borrowed = versions.isOtherCopy(key: key, ownerId: mine.id)
                && (uhd == nil || versions.isOtherCopy(key: key, ownerId: uhd!.id))
            if let key { Task { await versions.choose(key, ownerId: mine.id) } }
            // Playing a title puts it back in "continue watching".
            Task { await UserLists.shared.undismiss(owner.id, key) }
            let resume = borrowed ? 0 : (item.positionTicks > 0 ? item.positionTicks : asked.positionTicks)
            let ticks = req.startTicks ?? ((item.played && !borrowed) ? 0 : resume)
            reducedKey = "reduced:" + (key ?? owner.id)
            let h = UserDefaults.standard.integer(forKey: reducedKey)
            reduced = reducedLevels.first { $0.height == h }
            if item.isEpisode, let sid = item.seriesId { episodes = (try? await emby.episodes(sid)) ?? [] }
            await load(item, at: Double(ticks) / ticksPerSecond)
            startProgressLoop()
        } catch {
            self.error = "تعذّر التشغيل\n\(error.localizedDescription)"
        }
    }

    private func findCopies(_ owner: BaseItem, _ key: String?) async {
        if Quality.dubbed(owner) { hd = owner; uhd = nil; return }
        var all: [BaseItem] = []
        if let key { all = ((try? await emby.copies(key, type: owner.kind)) ?? []).filter { !Quality.dubbed($0) } }
        all.append(owner)
        let nonUHD = all.filter { !Library.is4K($0) }
        let uhds = all.filter(Library.is4K)
        hd = nonUHD.first { $0.id == owner.id } ?? nonUHD.first
        uhd = uhds.first { $0.id == owner.id } ?? uhds.first
    }

    /** The same episode in another copy of the series (or the movie itself). */
    private func matching(_ item: BaseItem, _ owner: BaseItem) async -> BaseItem? {
        if !item.isEpisode { return owner }
        if item.seriesId == owner.id { return item }
        let eps = (try? await emby.episodes(owner.id)) ?? []
        return eps.first { $0.parentIndexNumber == item.parentIndexNumber && $0.indexNumber == item.indexNumber }
    }

    var hasOtherCopy: Bool { hd != nil && uhd != nil && hd?.id != uhd?.id }

    // ---------------------------------------------------------------- loading a stream

    /** Replaces what is playing with item from the given second, keeping the chosen languages. */
    private func load(_ item: BaseItem, at seconds: Double, keep: Bool = false) async {
        await stopReporting()
        self.item = item
        error = nil
        countdown = nil
        countdownFrom = nil
        countdownCancelled = false
        finished = false
        intro = Self.introOf(item)
        credits = Self.creditsOf(item)
        cues = []
        subtitleText = nil
        buffering = true
        do {
            let info = try await emby.playbackInfo(item.id, startTicks: Int64(seconds * ticksPerSecond), isPlayback: true)
            guard let src = info.mediaSources?.first else { throw EmbyError(code: 0, message: "الملف غير متوفر على السيرفر") }
            source = src
            playSession = info.playSessionId ?? UUID().uuidString.replacingOccurrences(of: "-", with: "")
            pickTracks(src, keep: keep)
            let url = streamUrl(item, src)
            let asset = AVURLAsset(url: url, options: ["AVURLAssetHTTPHeaderFieldsKey": emby.headers])
            let pi = AVPlayerItem(asset: asset)
            pi.preferredForwardBufferDuration = 30
            pi.audioTimePitchAlgorithm = .timeDomain
            startAt = seconds
            observe(pi)
            player.replaceCurrentItem(with: pi)
            duration = Double(item.runTimeTicks ?? 0) / ticksPerSecond
            position = seconds
            await loadSubtitles()
            await report("", paused: false)
        } catch {
            self.error = "تعذّر التشغيل\n\(error.localizedDescription)"
        }
    }

    private var videoCodec: String { (source?.mediaStreams?.first { $0.type == "Video" }?.codec ?? "").lowercased() }

    private func streamUrl(_ item: BaseItem, _ src: MediaSource) -> URL {
        if let r = reduced {
            method = "Transcode"
            return emby.repackUrl(item.id, source: src, session: playSession, audioIndex: audioIndex, maxHeight: r.height, bitrate: r.bitrate)
        }
        let container = (src.container ?? "").lowercased()
        let audio = (source?.mediaStreams?.first { $0.index == audioIndex }?.codec ?? "").lowercased()
        // MP4 files the iPhone plays as they are.
        if ["mp4", "m4v", "mov"].contains(container), ["h264", "hevc", "h265"].contains(videoCodec),
           ["aac", "ac3", "eac3", "mp3", "alac"].contains(audio) {
            method = "DirectPlay"
            return emby.staticUrl(item.id, source: src, session: playSession)
        }
        // Everything else: the picture as it is, repackaged as HLS (fMP4 for HEVC).
        method = "DirectStream"
        return emby.remuxUrl(item.id, source: src, session: playSession, audioIndex: audioIndex, hevc: videoCodec == "hevc" || videoCodec == "h265")
    }

    private func observe(_ pi: AVPlayerItem) {
        statusObservation = pi.observe(\.status, options: [.new]) { [weak self] it, _ in
            let status = it.status
            let message = it.error?.localizedDescription
            Task { @MainActor in self?.statusChanged(status, message) }
        }
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        endObserver = NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: pi, queue: .main) { [weak self] _ in
            Task { @MainActor in await self?.ended() }
        }
    }

    private func statusChanged(_ status: AVPlayerItem.Status, _ message: String?) {
        switch status {
        case .readyToPlay:
            if startAt > 1 {
                let t = CMTime(seconds: startAt, preferredTimescale: 600)
                startAt = 0
                player.seek(to: t, toleranceBefore: .zero, toleranceAfter: CMTime(seconds: 1, preferredTimescale: 600)) { [weak self] _ in
                    Task { @MainActor in self?.player.play() }
                }
            } else {
                startAt = 0
                player.play()
            }
        case .failed:
            // The picture as it is did not play here: let the server make a lighter one instead.
            if reduced == nil && !triedFallback, let item {
                triedFallback = true
                reduced = reducedLevels[0]
                note = "الجودة الأصلية ما اشتغلت على الآيفون، حوّلتها 1080p"
                let at = max(position, startAt)
                Task { await load(item, at: at, keep: true) }
            } else {
                error = "تعذّر التشغيل\n\(message ?? "")"
            }
        default:
            break
        }
    }

    // ---------------------------------------------------------------- tracks

    func audioChoices() -> [TrackChoice] {
        (source?.mediaStreams ?? []).filter { $0.type == "Audio" }.compactMap { s in
            s.index.map { TrackChoice(index: $0, label: Self.label(s)) }
        }
    }

    func subtitleChoices() -> [TrackChoice] {
        (source?.mediaStreams ?? []).filter { $0.type == "Subtitle" && Subtitles.isText($0) }.compactMap { s in
            s.index.map { TrackChoice(index: $0, label: Self.label(s)) }
        }
    }

    static func label(_ s: MediaStream) -> String {
        if let lang = s.language, !lang.isEmpty, lang != "und" {
            let name = Locale(identifier: "ar").localizedString(forLanguageCode: lang) ?? lang
            let extra = (s.title ?? "").isEmpty ? "" : " · \(s.title!)"
            return name + extra
        }
        return s.displayTitle ?? s.title ?? "مسار \(s.index ?? 0)"
    }

    /**
     * Keeps the user's languages from one episode to the next; Arabic subtitles by default.
     * keep: the same title again (another quality): the tracks chosen stay as they are.
     */
    private func pickTracks(_ src: MediaSource, keep: Bool) {
        let streams = src.mediaStreams ?? []
        let audios = streams.filter { $0.type == "Audio" }
        let subs = streams.filter { $0.type == "Subtitle" && Subtitles.isText($0) }
        if keep, audioIndex == nil || audios.contains(where: { $0.index == audioIndex }),
           subtitleIndex == nil || subs.contains(where: { $0.index == subtitleIndex }) { return }
        let wantAudio = UserDefaults.standard.string(forKey: "audioLang")
        audioIndex = (audios.first { wantAudio != nil && $0.language == wantAudio } ?? audios.first { $0.isDefault == true } ?? audios.first)?.index
        let wantSub = UserDefaults.standard.string(forKey: "subLang") ?? "ara"
        if wantSub == "off" {
            subtitleIndex = nil
        } else {
            subtitleIndex = (subs.first { $0.language == wantSub } ?? subs.first { $0.isDefault == true })?.index
        }
    }

    private var delayKey: String? {
        guard let item, let i = subtitleIndex else { return nil }
        return "subDelay:\(item.id):\(i)"
    }

    func changeSubtitleDelay(to seconds: Double) {
        guard let k = delayKey else { return }
        subtitleDelay = min(max(seconds, -300), 300)
        if subtitleDelay == 0 { UserDefaults.standard.removeObject(forKey: k) } else { UserDefaults.standard.set(subtitleDelay, forKey: k) }
        tick()
    }

    func setSpeed(_ v: Float) {
        speed = v
        // play() starts at this rate from now on.
        player.defaultRate = v
        if player.timeControlStatus != .paused { player.rate = v }
    }

    private func loadSubtitles() async {
        subtitleDelay = delayKey.map { UserDefaults.standard.double(forKey: $0) } ?? 0
        guard let idx = subtitleIndex, let item, let sid = source?.id else { cues = []; return }
        let c = await Subtitles.load(itemId: item.id, sourceId: sid, index: idx)
        if self.item?.id == item.id && subtitleIndex == idx { cues = c }
    }

    func chooseSubtitle(_ index: Int?) {
        subtitleIndex = index
        let lang = index.flatMap { i in source?.mediaStreams?.first { $0.index == i }?.language }
        UserDefaults.standard.set(index == nil ? "off" : (lang ?? "ara"), forKey: "subLang")
        cues = []
        subtitleText = nil
        Task { await loadSubtitles() }
    }

    func setSubtitleSize(_ v: Double) {
        subtitleSize = v
        UserDefaults.standard.set(v, forKey: "subSize")
    }

    func chooseAudio(_ index: Int) {
        guard index != audioIndex, let item else { return }
        let lang = source?.mediaStreams?.first { $0.index == index }?.language
        UserDefaults.standard.set(lang, forKey: "audioLang")
        audioIndex = index
        let at = position
        Task { await load(item, at: at, keep: true) }
    }

    // ---------------------------------------------------------------- quality

    var sourceQuality: String {
        let h = source?.videoHeight ?? 0
        let codec = videoCodec == "hevc" || videoCodec == "h265" ? "HEVC" : videoCodec.uppercased()
        let size = h >= 2000 ? "4K" : (h >= 1000 ? "1080p" : (h >= 700 ? "720p" : (h > 0 ? "\(h)p" : "")))
        return [size, codec].filter { !$0.isEmpty }.joined(separator: " ")
    }

    func chooseReduced(_ r: Reduced?) {
        guard let item else { return }
        reduced = r
        triedFallback = r != nil
        UserDefaults.standard.set(r?.height ?? 0, forKey: reducedKey)
        let at = position
        Task { await load(item, at: at, keep: true) }
    }

    /** Switches between the 1080p and the 4K copy, at the same moment. */
    func switchCopy() {
        guard let item, let other = (usingUHD ? hd : uhd) else { return }
        let at = position
        Task {
            guard let target = await matching(item, other) else { return }
            usingUHD.toggle()
            reduced = nil
            triedFallback = false
            await load(target, at: at)
        }
    }

    // ---------------------------------------------------------------- time, intro, next episode

    private func tick() {
        guard let pi = player.currentItem else { return }
        let t = player.currentTime().seconds
        if t.isFinite && startAt == 0 { position = t }
        let d = pi.duration.seconds
        if d.isFinite && d > 0 { duration = d }
        playing = player.timeControlStatus == .playing
        buffering = player.timeControlStatus == .waitingToPlayAtSpecifiedRate || pi.status == .unknown
        subtitleText = cues.isEmpty ? nil : Subtitles.at(position - subtitleDelay, in: cues)
        updateCountdown()
    }

    var skipVisible: Bool {
        guard let r = intro else { return false }
        return r.contains(position) && r.upperBound - position > 2
    }

    func skipIntro() {
        guard let r = intro else { return }
        seek(to: r.upperBound)
    }

    private func updateCountdown() {
        guard duration > 0, next != nil, !countdownCancelled, !finished else { countdown = nil; return }
        let trigger = credits ?? (duration - 10)
        if position >= trigger && position < duration {
            if countdownFrom == nil { countdownFrom = Date() }
            let left = 10 - Int(Date().timeIntervalSince(countdownFrom!))
            countdown = max(left, 0)
            if left <= 0 { countdownFrom = nil; Task { await playNext() } }
        } else {
            countdownFrom = nil
            countdown = nil
        }
    }

    func cancelCountdown() {
        countdownCancelled = true
        countdown = nil
    }

    /** Regular episodes only, unless the user is watching the specials. */
    private var playable: [BaseItem] {
        let special = (item?.parentIndexNumber ?? 1) == 0
        return episodes.filter { special || ($0.parentIndexNumber ?? 1) > 0 }
    }

    func neighbour(_ step: Int) -> BaseItem? {
        guard let item, item.isEpisode else { return nil }
        let list = playable
        guard let i = list.firstIndex(where: { $0.id == item.id || ($0.parentIndexNumber == item.parentIndexNumber && $0.indexNumber == item.indexNumber) }) else { return nil }
        let j = i + step
        return list.indices.contains(j) ? list[j] : nil
    }

    var next: BaseItem? { neighbour(1) }

    func playNext() async {
        guard let n = next else { return }
        countdown = nil
        await load(n, at: 0)
    }

    func playPrevious() async {
        guard let p = neighbour(-1) else { return }
        await load(p, at: 0)
    }

    private func ended() async {
        if next != nil && !countdownCancelled {
            await playNext()
            return
        }
        finished = true
        // The last episode there is of a series still running: wait for what comes next.
        if let item, item.isEpisode, let sid = item.seriesId, next == nil,
           let s = try? await emby.item(sid), s.status == "Continuing" {
            await UserLists.shared.markCaughtUp(sid)
        }
    }

    // ---------------------------------------------------------------- controls

    func togglePlay() {
        if player.timeControlStatus == .playing { player.pause() } else { player.play() }
        Task { await report("/Progress", paused: player.timeControlStatus != .playing) }
    }

    func seek(to seconds: Double) {
        let s = min(max(seconds, 0), max(duration - 1, 0))
        position = s
        player.seek(to: CMTime(seconds: s, preferredTimescale: 600), toleranceBefore: CMTime(seconds: 0.5, preferredTimescale: 600),
                    toleranceAfter: CMTime(seconds: 0.5, preferredTimescale: 600))
        if s < (credits ?? duration - 10) { countdownCancelled = false }
    }

    func skip(_ delta: Double) { seek(to: position + delta) }

    // ---------------------------------------------------------------- reporting to the server

    private func body(paused: Bool) -> [String: Any] {
        [
            "ItemId": item?.id ?? "", "MediaSourceId": source?.id ?? "", "PlaySessionId": playSession,
            "PositionTicks": Int64(max(position, 0) * ticksPerSecond), "IsPaused": paused, "CanSeek": true,
            "PlayMethod": method, "AudioStreamIndex": audioIndex ?? -1, "EventName": "TimeUpdate",
        ]
    }

    private func report(_ event: String, paused: Bool) async {
        guard item != nil else { return }
        await emby.report(event, body(paused: paused))
    }

    private func startProgressLoop() {
        progressTask?.cancel()
        progressTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 10_000_000_000)
                guard let self else { return }
                if self.playing { await self.report("/Progress", paused: false) }
            }
        }
    }

    /** Tells the server this stream is over, and stops its conversion. */
    private func stopReporting() async {
        guard let stopped = item, source != nil else { return }
        let b = body(paused: true)
        let at = b["PositionTicks"] as? Int64 ?? 0
        Task { await UserLists.shared.noteStop(stopped, at) }
        let session = playSession
        let converted = method != "DirectPlay"
        await emby.report("/Stopped", b)
        if converted { await emby.stopEncoding(session) }
    }

    func close() {
        progressTask?.cancel()
        player.pause()
        let b = body(paused: true)
        let session = playSession
        let converted = method != "DirectPlay"
        let had = item != nil && source != nil
        if had, let stopped = item {
            let at = b["PositionTicks"] as? Int64 ?? 0
            Task { await UserLists.shared.noteStop(stopped, at) }
        }
        player.replaceCurrentItem(with: nil)
        if let timeObserver { player.removeTimeObserver(timeObserver) }
        timeObserver = nil
        statusObservation = nil
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        if had {
            Task.detached {
                await Emby.shared.report("/Stopped", b)
                if converted { await Emby.shared.stopEncoding(session) }
            }
        }
    }

    // ---------------------------------------------------------------- chapters

    static func introOf(_ i: BaseItem) -> ClosedRange<Double>? {
        let ch = i.chapters ?? []
        let s = ch.first { $0.markerType == "IntroStart" }?.startPositionTicks
        let e = ch.first { $0.markerType == "IntroEnd" }?.startPositionTicks
        if let s, let e, e > s { return Double(s) / ticksPerSecond...Double(e) / ticksPerSecond }
        // An "Intro" chapter, up to the next chapter.
        if let k = ch.firstIndex(where: { ($0.name ?? "").range(of: "intro|opening|مقدمة", options: [.regularExpression, .caseInsensitive]) != nil }),
           k + 1 < ch.count, let a = ch[k].startPositionTicks, let b = ch[k + 1].startPositionTicks, b > a {
            return Double(a) / ticksPerSecond...Double(b) / ticksPerSecond
        }
        return nil
    }

    /** Where the credits start, when a chapter says so (late enough to be the end of the episode). */
    static func creditsOf(_ i: BaseItem) -> Double? {
        let run = Double(i.runTimeTicks ?? 0) / ticksPerSecond
        guard run > 0 else { return nil }
        for c in i.chapters ?? [] {
            let named = (c.name ?? "").range(of: "credits|ending|outro|نهاية", options: [.regularExpression, .caseInsensitive]) != nil
            if named || c.markerType == "CreditsStart", let t = c.startPositionTicks {
                let s = Double(t) / ticksPerSecond
                if s >= run * 0.75 && run - s > 10 { return s }
            }
        }
        return nil
    }
}
