import SwiftUI
import AVKit
import AVFoundation

/** The video itself, in a layer that picture-in-picture can take over. */
final class PlayerUIView: UIView {
    override class var layerClass: AnyClass { AVPlayerLayer.self }
    var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
}

struct VideoSurface: UIViewRepresentable {
    let model: PlayerModel

    func makeUIView(context: Context) -> PlayerUIView {
        let v = PlayerUIView()
        v.backgroundColor = .black
        v.playerLayer.player = model.player
        v.playerLayer.videoGravity = .resizeAspect
        if AVPictureInPictureController.isPictureInPictureSupported() {
            let pip = AVPictureInPictureController(playerLayer: v.playerLayer)
            pip?.canStartPictureInPictureAutomaticallyFromInline = true
            model.pip = pip
        }
        return v
    }

    func updateUIView(_ v: PlayerUIView, context: Context) {}
}

struct AirPlayButton: UIViewRepresentable {
    func makeUIView(context: Context) -> AVRoutePickerView {
        let v = AVRoutePickerView()
        v.tintColor = .white
        v.activeTintColor = UIColor(Theme.ivory)
        v.prioritizesVideoDevices = true
        return v
    }
    func updateUIView(_ v: AVRoutePickerView, context: Context) {}
}

struct PlayerView: View {
    let request: PlayRequest
    @StateObject private var model = PlayerModel()
    @Environment(\.dismiss) private var dismiss
    @State private var controls = true
    @State private var hideTask: Task<Void, Never>?
    @State private var scrubbing: Double?
    @State private var flash: (side: Int, id: UUID)?
    @State private var fill = false

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            VideoSurface(model: model)
                .ignoresSafeArea()
                .scaleEffect(fill ? 1.18 : 1)
                .clipped()
            gestures
            subtitles
            if controls { overlay.transition(.opacity) }
            cards
            if model.buffering && model.error == nil { ProgressView().tint(.white).scaleEffect(1.3).allowsHitTesting(false) }
            if let e = model.error { errorView(e) }
        }
        .statusBarHidden(true)
        .persistentSystemOverlays(.hidden)
        .task { await model.start(request) }
        .onAppear {
            AppDelegate.lock(.landscape, rotateTo: .landscapeRight)
            UIApplication.shared.isIdleTimerDisabled = true
            bump()
        }
        .onDisappear {
            model.close()
            UIApplication.shared.isIdleTimerDisabled = false
            AppDelegate.lock(.portrait, rotateTo: .portrait)
        }
        .onChange(of: model.finished) { _, done in if done { dismiss() } }
        .onChange(of: model.playing) { _, _ in bump() }
    }

    // ---------------------------------------------------------------- touch

    /** One tap shows or hides the controls; two taps on a side go 10 seconds back or forward. */
    private var gestures: some View {
        GeometryReader { g in
            Color.clear
                .contentShape(Rectangle())
                .onTapGesture(count: 2, coordinateSpace: .local) { p in
                    let third = g.size.width / 3
                    if p.x < third { jump(-10, side: -1) } else if p.x > 2 * third { jump(10, side: 1) } else { model.togglePlay() }
                }
                .onTapGesture(count: 1) {
                    withAnimation(.easeOut(duration: 0.2)) { controls.toggle() }
                    if controls { bump() }
                }
                .overlay {
                    if let f = flash {
                        HStack {
                            if f.side > 0 { Spacer() }
                            Label(f.side > 0 ? "+10" : "-10", systemImage: f.side > 0 ? "goforward.10" : "gobackward.10")
                                .labelStyle(.iconOnly)
                                .font(.system(size: 34, weight: .semibold))
                                .foregroundStyle(.white)
                                .padding(26)
                                .background(.black.opacity(0.35), in: Circle())
                                .padding(.horizontal, 60)
                            if f.side < 0 { Spacer() }
                        }
                        .allowsHitTesting(false)
                        .transition(.opacity)
                    }
                }
        }
    }

    private func jump(_ d: Double, side: Int) {
        model.skip(d)
        let id = UUID()
        withAnimation(.easeOut(duration: 0.15)) { flash = (side, id) }
        Task {
            try? await Task.sleep(nanoseconds: 600_000_000)
            if flash?.id == id { withAnimation { flash = nil } }
        }
    }

    /** Controls hide by themselves a few seconds after the last touch, while playing. */
    private func bump() {
        hideTask?.cancel()
        hideTask = Task {
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            if Task.isCancelled { return }
            if model.playing && scrubbing == nil { withAnimation(.easeOut(duration: 0.3)) { controls = false } }
        }
    }

    // ---------------------------------------------------------------- subtitles

    private var subtitles: some View {
        VStack {
            Spacer()
            if let t = model.subtitleText {
                Text(t)
                    .font(.plex(20 * model.subtitleSize, .medium))
                    .foregroundStyle(.white)
                    .multilineTextAlignment(.center)
                    .shadow(color: .black, radius: 2)
                    .shadow(color: .black.opacity(0.8), radius: 6)
                    .padding(.horizontal, 10).padding(.vertical, 3)
                    .background(.black.opacity(0.25), in: RoundedRectangle(cornerRadius: 6))
                    .environment(\.layoutDirection, .rightToLeft)
            }
        }
        .padding(.bottom, controls ? 96 : 22)
        .padding(.horizontal, 60)
        .allowsHitTesting(false)
        .animation(.easeOut(duration: 0.2), value: controls)
    }

    // ---------------------------------------------------------------- controls

    private var title: String {
        guard let i = model.item else { return "" }
        if i.isEpisode { return "\(i.seriesName ?? "")  ·  \(i.episodeLabel)  ·  \(i.title)" }
        return i.title
    }

    private var overlay: some View {
        ZStack {
            LinearGradient(colors: [.black.opacity(0.65), .clear, .clear, .black.opacity(0.75)], startPoint: .top, endPoint: .bottom)
                .ignoresSafeArea()
                .allowsHitTesting(false)
            VStack(spacing: 0) {
                topBar
                Spacer()
                centerButtons
                Spacer()
                bottomBar
            }
            .padding(.horizontal, 22)
            .padding(.vertical, 14)
        }
    }

    private var topBar: some View {
        HStack(spacing: 18) {
            Button { dismiss() } label: { icon("xmark") }
            Text(title).font(.plex(15, .medium)).foregroundStyle(.white).lineLimit(1)
                .environment(\.layoutDirection, .rightToLeft)
            Spacer()
            Button { fill.toggle(); bump() } label: { icon(fill ? "arrow.down.right.and.arrow.up.left" : "arrow.up.left.and.arrow.down.right") }
            if model.pip != nil {
                Button { model.pip?.startPictureInPicture() } label: { icon("pip.enter") }
            }
            AirPlayButton().frame(width: 30, height: 30)
        }
    }

    private var centerButtons: some View {
        HStack(spacing: 70) {
            Button { model.skip(-10); bump() } label: { Image(systemName: "gobackward.10").font(.system(size: 30)) }
            Button { model.togglePlay(); bump() } label: {
                Image(systemName: model.playing ? "pause.fill" : "play.fill").font(.system(size: 44))
            }
            Button { model.skip(10); bump() } label: { Image(systemName: "goforward.10").font(.system(size: 30)) }
        }
        .foregroundStyle(.white)
        .opacity(model.buffering ? 0 : 1)
    }

    private var bottomBar: some View {
        VStack(spacing: 10) {
            Timeline(model: model, scrubbing: $scrubbing, onTouch: bump)
            HStack(spacing: 8) {
                if model.neighbour(-1) != nil {
                    barButton("الحلقة السابقة", "backward.end.fill") { Task { await model.playPrevious() } }
                }
                if model.next != nil {
                    barButton("الحلقة الجاية", "forward.end.fill") { Task { await model.playNext() } }
                }
                Spacer()
                subtitlesMenu
                audioMenu
                qualityMenu
            }
            .environment(\.layoutDirection, .rightToLeft)
        }
    }

    private var subtitlesMenu: some View {
        Menu {
            Section("الترجمة") {
                Button { model.chooseSubtitle(nil); bump() } label: { check("بدون ترجمة", model.subtitleIndex == nil) }
                ForEach(model.subtitleChoices()) { c in
                    Button { model.chooseSubtitle(c.index); bump() } label: { check(c.label, model.subtitleIndex == c.index) }
                }
            }
            Section("حجم الخط") {
                ForEach(SubSize.all) { s in
                    Button { model.setSubtitleSize(s.scale) } label: { check(s.name, abs(model.subtitleSize - s.scale) < 0.01) }
                }
            }
        } label: { chip("الترجمة", "captions.bubble") }
    }

    private var audioMenu: some View {
        Menu {
            ForEach(model.audioChoices()) { c in
                Button { model.chooseAudio(c.index); bump() } label: { check(c.label, model.audioIndex == c.index) }
            }
        } label: { chip("الصوت", "speaker.wave.2") }
    }

    private var qualityMenu: some View {
        Menu {
            Button { model.chooseReduced(nil); bump() } label: { check("الأصلية · \(model.sourceQuality)", model.reduced == nil) }
            if model.hasOtherCopy {
                Button { model.switchCopy(); bump() } label: {
                    Text(model.usingUHD ? "نسخة 1080p" : "نسخة 4K")
                }
            }
            Section("أخف على النت") {
                ForEach(reducedLevels, id: \.height) { r in
                    Button { model.chooseReduced(r); bump() } label: { check(r.label, model.reduced == r) }
                }
            }
        } label: { chip("الجودة", "dial.medium") }
    }

    private func check(_ text: String, _ on: Bool) -> some View {
        if on { return AnyView(Label(text, systemImage: "checkmark")) }
        return AnyView(Text(text))
    }

    private func icon(_ name: String) -> some View {
        Image(systemName: name).font(.system(size: 18, weight: .semibold)).foregroundStyle(.white).frame(width: 30, height: 30)
    }

    private func chip(_ text: String, _ symbol: String) -> some View {
        HStack(spacing: 5) {
            Image(systemName: symbol).font(.system(size: 13, weight: .semibold))
            Text(text).font(.plex(13, .medium))
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 12).padding(.vertical, 7)
        .background(.white.opacity(0.14), in: Capsule())
    }

    private func barButton(_ text: String, _ symbol: String, action: @escaping () -> Void) -> some View {
        Button { action(); bump() } label: { chip(text, symbol) }
    }

    // ---------------------------------------------------------------- skip intro, next episode, notes

    private var cards: some View {
        VStack {
            if let n = model.note {
                Text(n).font(.plex(13)).foregroundStyle(.white)
                    .padding(.horizontal, 14).padding(.vertical, 8)
                    .background(.black.opacity(0.7), in: Capsule())
                    .padding(.top, 60)
                    .environment(\.layoutDirection, .rightToLeft)
                    .task {
                        try? await Task.sleep(nanoseconds: 5_000_000_000)
                        model.note = nil
                    }
            }
            Spacer()
            HStack {
                Spacer()
                if let c = model.countdown, let next = model.next {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("الحلقة الجاية بعد \(c)").font(.plex(13)).foregroundStyle(Theme.dim)
                        Text("\(next.episodeLabel) · \(next.title)").font(.plex(15, .medium)).foregroundStyle(.white).lineLimit(1)
                        HStack(spacing: 8) {
                            PillButton(title: "شغّلها الحين", icon: "play.fill", primary: true) { Task { await model.playNext() } }
                            PillButton(title: "إلغاء") { model.cancelCountdown() }
                        }
                    }
                    .padding(16)
                    .frame(width: 330)
                    .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 14))
                    .environment(\.layoutDirection, .rightToLeft)
                } else if model.skipVisible {
                    Button { model.skipIntro() } label: {
                        HStack(spacing: 6) {
                            Text("تخطّي المقدمة").font(.plex(15, .medium))
                            Image(systemName: "forward.fill")
                        }
                        .foregroundStyle(Theme.onInk)
                        .padding(.horizontal, 18).padding(.vertical, 11)
                        .background(Theme.ivory, in: Capsule())
                    }
                }
            }
            .padding(.trailing, 30)
            .padding(.bottom, controls ? 110 : 30)
        }
        .animation(.easeOut(duration: 0.2), value: model.countdown != nil)
        .animation(.easeOut(duration: 0.2), value: controls)
    }

    private func errorView(_ e: String) -> some View {
        VStack(spacing: 14) {
            Text(e).font(.plex(15)).foregroundStyle(.white).multilineTextAlignment(.center)
            PillButton(title: "رجوع") { dismiss() }
        }
        .padding(26)
        .background(Theme.surface, in: RoundedRectangle(cornerRadius: 14))
        .environment(\.layoutDirection, .rightToLeft)
    }
}

struct SubSize: Identifiable {
    let scale: Double
    let name: String
    var id: Double { scale }
    static let all = [SubSize(scale: 0.8, name: "صغير"), SubSize(scale: 1.0, name: "عادي"),
                      SubSize(scale: 1.25, name: "كبير"), SubSize(scale: 1.5, name: "كبير جداً")]
}

/** Where the video is, with a bubble while dragging; light marks for the intro and the credits. */
struct Timeline: View {
    @ObservedObject var model: PlayerModel
    @Binding var scrubbing: Double?
    var onTouch: () -> Void

    var body: some View {
        let shown = scrubbing ?? model.position
        let total = max(model.duration, 1)
        HStack(spacing: 12) {
            Text(clock(shown)).font(.system(size: 12, weight: .medium).monospacedDigit()).foregroundStyle(.white)
            GeometryReader { g in
                let w = g.size.width
                ZStack(alignment: .leading) {
                    Capsule().fill(.white.opacity(0.25)).frame(height: 4)
                    if let r = model.intro {
                        Capsule().fill(.white.opacity(0.35))
                            .frame(width: max(2, w * (r.upperBound - r.lowerBound) / total), height: 4)
                            .offset(x: w * r.lowerBound / total)
                    }
                    if let c = model.credits {
                        Capsule().fill(.white.opacity(0.35)).frame(width: max(2, w * (total - c) / total), height: 4).offset(x: w * c / total)
                    }
                    Capsule().fill(Theme.ivory).frame(width: w * min(shown / total, 1), height: 4)
                    Circle().fill(.white).frame(width: scrubbing == nil ? 13 : 20, height: scrubbing == nil ? 13 : 20)
                        .offset(x: w * min(shown / total, 1) - (scrubbing == nil ? 6.5 : 10))
                    if let s = scrubbing {
                        Text(clock(s)).font(.system(size: 13, weight: .semibold).monospacedDigit())
                            .foregroundStyle(Theme.onInk)
                            .padding(.horizontal, 8).padding(.vertical, 4)
                            .background(Theme.ivory, in: Capsule())
                            .fixedSize()
                            .offset(x: min(max(w * s / total - 28, 0), w - 56), y: -26)
                    }
                }
                .frame(height: 24)
                .contentShape(Rectangle())
                .gesture(
                    DragGesture(minimumDistance: 0)
                        .onChanged { v in
                            scrubbing = min(max(v.location.x / w, 0), 1) * total
                            onTouch()
                        }
                        .onEnded { v in
                            model.seek(to: min(max(v.location.x / w, 0), 1) * total)
                            scrubbing = nil
                            onTouch()
                        }
                )
            }
            .frame(height: 24)
            Text("-" + clock(max(total - shown, 0))).font(.system(size: 12, weight: .medium).monospacedDigit()).foregroundStyle(Theme.dim)
        }
    }
}
