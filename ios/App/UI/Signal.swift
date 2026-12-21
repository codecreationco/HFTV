import SwiftUI

/// The same 240 × 68 artwork is used at every size. The triangle is a knockout.
struct Wordmark: View, Animatable {
    var reveal: CGFloat = 1
    var animatableData: CGFloat {
        get { reveal }
        set { reveal = newValue }
    }

    private static let artwork: Path = {
        var path = Path()
        func polygon(_ coords: [CGFloat]) {
            path.move(to: CGPoint(x: coords[0], y: coords[1]))
            for i in stride(from: 2, to: coords.count, by: 2) {
                path.addLine(to: CGPoint(x: coords[i], y: coords[i+1]))
            }
            path.closeSubpath()
        }
        polygon([0,0,18,0,18,16,42,16,42,0,60,0,60,68,42,68,42,52,18,52,18,68,0,68])
        polygon([23,22,23,46,42,34])
        polygon([67,0,116,0,116,16,85,16,85,28,111,28,105,43,85,43,85,68,67,68])
        polygon([120,0,173,0,173,16,156,16,156,68,137,68,137,16,120,16])
        polygon([176,0,196,0,208,45,220,0,240,0,219,68,197,68])
        return path
    }()

    var body: some View {
        Canvas { context, size in
            context.scaleBy(x: size.width / 240, y: size.height / 68)
            context.translateBy(x: 90 * (1 - reveal), y: 0)
            context.clip(to: Path(CGRect(x: 0, y: 0, width: 61 + 179 * reveal, height: 68)))
            context.fill(Self.artwork, with: .color(Theme.signal), style: FillStyle(eoFill: true))
        }
        .aspectRatio(240.0 / 68, contentMode: .fit)
        .environment(\.layoutDirection, .leftToRight)
        .accessibilityLabel("HFTV")
    }
}

struct Opening: View {
    @Binding var visible: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var reveal: CGFloat = 0
    @State private var opacity = 1.0

    var body: some View {
        GeometryReader { geo in
            ZStack {
                RadialGradient(colors: [Theme.navy, Theme.deep], center: .center,
                               startRadius: 12, endRadius: max(geo.size.height, geo.size.width) * 0.7)
                Wordmark(reveal: reduceMotion ? 1 : reveal).frame(width: geo.size.width * 0.58)
            }
        }
        .ignoresSafeArea()
        .opacity(opacity)
        .task {
            // Only this overlay has a timeline. MainTabs and its requests are already live.
            if !reduceMotion {
                try? await Task.sleep(for: .milliseconds(365))
                guard !Task.isCancelled else { return }
                withAnimation(.timingCurve(0.32, 0, 0.13, 1, duration: 0.385)) { reveal = 1 }
                try? await Task.sleep(for: .milliseconds(715))
                withAnimation(.easeInOut(duration: 0.185)) { opacity = 0 }
                try? await Task.sleep(for: .milliseconds(185))
            } else {
                try? await Task.sleep(for: .milliseconds(350))
            }
            if !Task.isCancelled { visible = false }
        }
    }
}

struct Skeleton: View {
    var radius: CGFloat = 8
    var body: some View {
        RoundedRectangle(cornerRadius: radius, style: .continuous)
            .fill(LinearGradient(colors: [Theme.bone, Theme.card], startPoint: .topLeading, endPoint: .bottomTrailing))
            .accessibilityHidden(true)
    }
}

private struct Breathing: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var dim = false
    func body(content: Content) -> some View {
        content.opacity(dim && !reduceMotion ? 0.66 : 1)
            .onAppear {
                if !reduceMotion {
                    withAnimation(.easeInOut(duration: 0.78).repeatForever(autoreverses: true)) { dim = true }
                }
            }
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }
}

extension View {
    func breathing() -> some View { modifier(Breathing()) }
}

struct PosterSkeleton: View {
    var width: CGFloat = 118
    var ranked = false
    var body: some View {
        VStack(alignment: .leading, spacing: 9) {
            Skeleton().frame(width: width, height: width * 1.5)
            if !ranked {
                Skeleton().frame(width: width * 0.83, height: 10)
                Skeleton().frame(width: width * 0.48, height: 7)
            }
        }
        .frame(width: width + (ranked ? 38 : 0), alignment: .leading)
    }
}

struct GridSkeleton: View {
    var count = 12
    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 104), spacing: 12)], spacing: 18) {
            ForEach(0..<count, id: \.self) { _ in PosterSkeleton(width: 104) }
        }
        .padding(16).breathing()
    }
}

struct RowSkeleton: View {
    var ranked = false
    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 12) {
                ForEach(0..<4, id: \.self) { _ in PosterSkeleton(ranked: ranked) }
            }.padding(.horizontal, 16)
        }.breathing()
    }
}

struct EpisodeSkeleton: View {
    var body: some View {
        VStack(spacing: 14) {
            ForEach(0..<3, id: \.self) { _ in
                HStack(spacing: 12) {
                    Skeleton().frame(width: 140, height: 79)
                    VStack(alignment: .leading, spacing: 10) {
                        Skeleton().frame(width: 130, height: 13)
                        Skeleton().frame(height: 9)
                        Skeleton().frame(width: 96, height: 8)
                    }
                }
            }
        }.padding(.horizontal, 16).breathing()
    }
}

struct PlaybackSkeleton: View {
    var body: some View {
        ZStack {
            Theme.fade.ignoresSafeArea()
            Wordmark().frame(width: 135)
            VStack(alignment: .trailing, spacing: 12) {
                Spacer()
                Skeleton().frame(height: 5)
                HStack { ForEach(0..<5, id: \.self) { _ in Skeleton(radius: 17).frame(height: 34) } }
            }.padding(24).breathing()
        }.allowsHitTesting(false)
    }
}

/// A single soft fade on entry. No animation continues behind playback.
struct ScreenBackground: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var settled = false

    var body: some View {
        Theme.fade.overlay(Theme.navy.opacity(settled || reduceMotion ? 0 : 0.18))
            .ignoresSafeArea()
            .onAppear { withAnimation(.easeOut(duration: 0.23)) { settled = true } }
            .onDisappear { settled = false }
    }
}

/// The page's own background again, over what scrolls, as far down as the navigation bar reaches.
/// Posters fade out below the logo and the clock, and no edge shows while the page is at its top.
private struct SolidTop: ViewModifier {
    func body(content: Content) -> some View {
        content.overlay {
            GeometryReader { geo in
                Theme.fade
                    .mask {
                        VStack(spacing: 0) {
                            Rectangle().frame(height: geo.safeAreaInsets.top)
                            LinearGradient(colors: [.black, .clear], startPoint: .top, endPoint: .bottom).frame(height: 12)
                            Spacer(minLength: 0)
                        }
                    }
                    .ignoresSafeArea()
            }
            .allowsHitTesting(false)
            .accessibilityHidden(true)
        }
    }
}

extension View {
    func solidTop() -> some View { modifier(SolidTop()) }
}
