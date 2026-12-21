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
        v.activeTintColor = UIColor(Theme.signal)
        v.prioritizesVideoDevices = true
        return v
    }
    func updateUIView(_ v: AVRoutePickerView, context: Context) {}
}

enum PlayerPanel {
    case subtitles, audio, quality, speed

    var title: String {
        switch self {
        case .subtitles: return "الترجمة"
        case .audio: return "الصوت"
        case .quality: return "الجودة"
        case .speed: return "السرعة"
        }
    }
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
    @State private var panel: PlayerPanel?
    @State private var hasStarted = false

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            VideoSurface(model: model)
                .ignoresSafeArea()
                .scaleEffect(fill ? 1.18 : 1)
                .clipped()
            gestures
            subtitles
            if model.buffering && model.error == nil && panel == nil && !hasStarted {
                PlaybackSkeleton()
                VStack { topBar; Spacer() }.padding(.horizontal, 22).padding(.top, 14)
            } else if controls && panel == nil { overlay.transition(.opacity) }
            if panel == nil { cards }
            if let p = panel { panelView(p).transition(.move(edge: .leading).combined(with: .opacity)) }
            if model.buffering && model.error == nil && hasStarted && panel == nil {
                Capsule().fill(Theme.signal).frame(width: 88, height: 4).breathing()
            }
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
        .onChange(of: model.playing) { _, active in
            if active { hasStarted = true }
            bump()
        }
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
            if model.playing && scrubbing == nil && panel == nil { withAnimation(.easeOut(duration: 0.3)) { controls = false } }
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
        .frame(maxWidth: .infinity)
        .padding(.bottom, controls && panel == nil ? 96 : 22)
        // Beside the open panel, so a change of timing or size shows right away.
        .padding(.leading, panel == nil ? 60 : Self.panelWidth + 16)
        .padding(.trailing, panel == nil ? 60 : 16)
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
            LinearGradient(colors: [Theme.deep.opacity(0.85), .clear, .clear, Theme.base.opacity(0.94)], startPoint: .top, endPoint: .bottom)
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
                Image(systemName: model.playing ? "pause.fill" : "play.fill").font(.system(size: 35))
                    .foregroundStyle(Theme.signal).frame(width: 72, height: 72).background(Theme.base.opacity(0.72), in: Circle())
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
                barButton("الترجمة", "captions.bubble") { openPanel(.subtitles) }
                barButton("الصوت", "speaker.wave.2") { openPanel(.audio) }
                barButton("الجودة", "dial.medium") { openPanel(.quality) }
                barButton(model.speed == 1 ? "السرعة" : speedLabel(model.speed), "speedometer") { openPanel(.speed) }
            }
            .environment(\.layoutDirection, .rightToLeft)
        }
    }

    // ---------------------------------------------------------------- side panel

    /**
     * The choices open in a panel of our own: a system menu is rebuilt with every tick of the clock,
     * which throws its scrolling back to the start.
     */
    private func panelView(_ p: PlayerPanel) -> some View {
        HStack(spacing: 0) {
            VStack(spacing: 0) {
                HStack {
                    Text(p.title).font(.plex(16, .medium)).foregroundStyle(.white)
                    Spacer()
                    Button { closePanel() } label: { icon("xmark") }
                }
                .padding(.horizontal, 16).padding(.top, 12).padding(.bottom, 6)
                ScrollView {
                    VStack(alignment: .leading, spacing: 2) {
                        switch p {
                        case .subtitles: subtitleRows
                        case .audio: audioRows
                        case .quality: qualityRows
                        case .speed: speedRows
                        }
                    }
                    .padding(.horizontal, 10).padding(.bottom, 14)
                }
            }
            .environment(\.layoutDirection, .rightToLeft)
            .frame(width: Self.panelWidth)
            .frame(maxHeight: .infinity)
            .background(Theme.surface.opacity(0.96), in: RoundedRectangle(cornerRadius: 18, style: .continuous))
            .padding(.vertical, 12)
            // A touch anywhere else closes it.
            Color.clear.contentShape(Rectangle()).onTapGesture { closePanel() }
        }
    }

    private static let panelWidth: CGFloat = 310

    private func openPanel(_ p: PlayerPanel) {
        hideTask?.cancel()
        withAnimation(.easeOut(duration: 0.2)) { panel = p }
    }

    private func closePanel() {
        withAnimation(.easeOut(duration: 0.2)) { panel = nil }
        bump()
    }

    @ViewBuilder private var subtitleRows: some View {
        if model.subtitleIndex != nil {
            heading("توقيت الترجمة")
            HStack(spacing: 6) {
                delayButton("−1", -1)
                delayButton("−¼", -0.25)
                Button { model.changeSubtitleDelay(to: 0) } label: {
                    Text(delayLabel).font(.system(size: 14, weight: .semibold).monospacedDigit())
                        .foregroundStyle(model.subtitleDelay == 0 ? Theme.dim : Theme.signal)
                        .frame(maxWidth: .infinity, minHeight: 38)
                }
                delayButton("+¼", 0.25)
                delayButton("+1", 1)
            }
            .buttonStyle(.plain)
            .environment(\.layoutDirection, .leftToRight)
            .padding(.horizontal, 6)
            HStack {
                Text("تطلع قبل")
                Spacer()
                if model.subtitleDelay != 0 { Text("اضغط الرقم يرجع صفر") }
                Spacer()
                Text("تطلع بعد")
            }
            .font(.plex(11)).foregroundStyle(Theme.faint)
            .environment(\.layoutDirection, .leftToRight)
            .padding(.horizontal, 8)
        }
        heading("حجم الخط")
        HStack(spacing: 6) {
            ForEach(SubSize.all) { s in
                let on = abs(model.subtitleSize - s.scale) < 0.01
                Button { model.setSubtitleSize(s.scale) } label: {
                    Text(s.name).font(.plex(12, .medium)).lineLimit(1).minimumScaleFactor(0.8)
                        .foregroundStyle(on ? Theme.onInk : .white)
                        .frame(maxWidth: .infinity, minHeight: 34)
                        .background(on ? Theme.signal : Color.white.opacity(0.1), in: Capsule())
                }
                .buttonStyle(.plain)
            }
        }
        .padding(.horizontal, 6)
        heading("اللغة")
        row("بدون ترجمة", model.subtitleIndex == nil) { model.chooseSubtitle(nil) }
        ForEach(model.subtitleChoices()) { c in
            row(c.label, model.subtitleIndex == c.index) { model.chooseSubtitle(c.index) }
        }
    }

    private var delayLabel: String {
        let d = model.subtitleDelay
        if d == 0 { return "0" }
        return (d > 0 ? "+" : "−") + String(format: "%g", abs(d))
    }

    private func delayButton(_ text: String, _ step: Double) -> some View {
        Button { model.changeSubtitleDelay(to: model.subtitleDelay + step) } label: {
            Text(text).font(.system(size: 14, weight: .semibold)).foregroundStyle(.white)
                .frame(width: 46, height: 38)
                .background(.white.opacity(0.12), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        }
    }

    private var audioRows: some View {
        ForEach(model.audioChoices()) { c in
            row(c.label, model.audioIndex == c.index) { model.chooseAudio(c.index); closePanel() }
        }
    }

    @ViewBuilder private var qualityRows: some View {
        row("الأصلية · \(model.sourceQuality)", model.reduced == nil) { model.chooseReduced(nil); closePanel() }
        if model.hasOtherCopy {
            row(model.usingUHD ? "نسخة 1080p" : "نسخة 4K", false) { model.switchCopy(); closePanel() }
        }
        heading("أخف على النت")
        ForEach(reducedLevels, id: \.height) { r in
            row(r.label, model.reduced == r) { model.chooseReduced(r); closePanel() }
        }
    }

    private var speedRows: some View {
        ForEach(speeds, id: \.self) { v in
            row(v == 1 ? "عادي" : speedLabel(v), model.speed == v) { model.setSpeed(v); closePanel() }
        }
    }

    private func heading(_ text: String) -> some View {
        Text(text).font(.plex(12)).foregroundStyle(Theme.dim).padding(.horizontal, 8).padding(.top, 10).padding(.bottom, 4)
    }

    private func row(_ text: String, _ on: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 10) {
                Text(text).font(.plex(14, on ? .medium : .regular)).foregroundStyle(.white)
                    .lineLimit(2).multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                if on { Image(systemName: "checkmark").font(.system(size: 13, weight: .semibold)).foregroundStyle(Theme.signal) }
            }
            .padding(.horizontal, 10)
            .frame(minHeight: 42)
            .background(on ? Color.white.opacity(0.1) : .clear, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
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
                        .background(Theme.signal, in: Capsule())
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
                    Capsule().fill(Theme.signal).frame(width: w * min(shown / total, 1), height: 4)
                    Circle().fill(.white).frame(width: scrubbing == nil ? 13 : 20, height: scrubbing == nil ? 13 : 20)
                        .offset(x: w * min(shown / total, 1) - (scrubbing == nil ? 6.5 : 10))
                    if let s = scrubbing {
                        Text(clock(s)).font(.system(size: 13, weight: .semibold).monospacedDigit())
                            .foregroundStyle(Theme.onInk)
                            .padding(.horizontal, 8).padding(.vertical, 4)
                            .background(Theme.signal, in: Capsule())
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
