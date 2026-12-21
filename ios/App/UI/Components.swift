import SwiftUI
import UIKit

/** Images kept in memory while the app runs, on top of the disk cache. */
final class ImageCache: @unchecked Sendable {
    static let shared = ImageCache()
    let memory: NSCache<NSURL, UIImage> = {
        let c = NSCache<NSURL, UIImage>()
        c.totalCostLimit = 120 << 20
        return c
    }()

    func load(_ url: URL) async -> UIImage? {
        if let i = memory.object(forKey: url as NSURL) { return i }
        guard let (data, _) = try? await URLSession.shared.data(from: url), let img = UIImage(data: data) else { return nil }
        let prepared = await img.byPreparingForDisplay() ?? img
        let cost = prepared.cgImage.map { $0.bytesPerRow * $0.height } ?? data.count
        memory.setObject(prepared, forKey: url as NSURL, cost: cost)
        return prepared
    }
}

struct RemoteImage: View {
    let url: URL?
    var contentMode: ContentMode = .fill
    var fallback: String? = nil
    @State private var image: UIImage?
    @State private var failed = false

    var body: some View {
        ZStack {
            if let image {
                Image(uiImage: image).resizable().aspectRatio(contentMode: contentMode)
            } else if failed || url == nil {
                if let fallback {
                    Text(fallback).font(.plex(15, .medium)).foregroundStyle(Theme.ink).multilineTextAlignment(.center).lineLimit(3).padding(5)
                } else { Theme.fade }
            } else {
                Skeleton().breathing()
            }
        }
        .task(id: url) {
            failed = false
            guard let url else { image = nil; return }
            if let cached = ImageCache.shared.memory.object(forKey: url as NSURL) { image = cached; return }
            image = nil
            let loaded = await ImageCache.shared.load(url)
            guard !Task.isCancelled else { return }
            image = loaded
            failed = loaded == nil
        }
    }
}

/** What a tap on a title does: continue what is started, play what is new, otherwise open its page. */
@MainActor
func openOrContinue(_ item: BaseItem, nav: Nav, router: PlayerRouter) {
    // The user watches the other language copy: show this one's page rather than resume borrowed progress.
    if Versions.shared.isOtherCopy(item) { nav.push(item); return }
    if let jump = Shelves.shared.jumpTo[item.id] { router.play(jump.id, from: 0); return }
    if item.isEpisode { router.play(item.id); return }
    if !item.isSeries && item.positionTicks > 0 { router.play(item.id); return }
    if item.isSeries && ((item.userData?.playedPercentage ?? 0) > 0 || item.positionTicks > 0) {
        Task {
            if let next = try? await Emby.shared.nextUp(limit: 1, seriesId: item.id).first {
                router.play(next.id, from: next.positionTicks > 0 ? nil : 0)
            } else {
                nav.push(item)
            }
        }
        return
    }
    nav.push(item)
}

/** Long press on any title: open its page, add it to / take it off the list, hide it, or take it off "continue watching". */
struct TitleMenu: View {
    let item: BaseItem
    var inResume = false
    @EnvironmentObject var nav: Nav
    @EnvironmentObject var lists: UserLists

    var body: some View {
        let target = item.isEpisode ? (item.seriesId ?? item.id) : item.id
        Button { nav.push(item) } label: { Label("التفاصيل", systemImage: "info.circle") }
        Button {
            Task { await lists.toggleMine(target) }
        } label: {
            if lists.inMine(target) { Label("شيله من قائمتي", systemImage: "bookmark.slash") }
            else { Label("أضفه لقائمتي", systemImage: "bookmark") }
        }
        if inResume {
            Button { Task { await lists.dismiss(item) } } label: { Label("إزالة من أكمل المشاهدة", systemImage: "xmark.circle") }
        }
        let hidden = lists.isHidden(item)
        Button { Task { await lists.setHidden(item, !hidden) } } label: {
            if hidden { Label("إظهار بالقوائم", systemImage: "eye") }
            else { Label("إخفاء من القوائم", systemImage: "eye.slash") }
        }
    }
}

struct PosterCard: View {
    let item: BaseItem
    var width: CGFloat = 118
    var badge: String? = nil
    @EnvironmentObject var nav: Nav
    @EnvironmentObject var router: PlayerRouter

    var body: some View {
        Button { openOrContinue(item, nav: nav, router: router) } label: {
            VStack(alignment: .leading, spacing: 5) {
                RemoteImage(url: Library.posterUrl(item), fallback: item.title)
                    .frame(width: width, height: width * 1.5)
                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                    .overlay(alignment: .bottom) {
                        if Versions.shared.progress(item) > 0.01 { ProgressLine(value: Versions.shared.progress(item)).padding(6) }
                    }
                    .overlay(alignment: .topLeading) {
                        if let badge {
                            Text(badge).font(.plex(10, .bold)).foregroundStyle(Theme.onInk)
                                .padding(.horizontal, 6).padding(.vertical, 2)
                                .background(Theme.ivory, in: Capsule()).padding(6)
                        }
                    }
                Text(item.title).font(.plex(12, .medium)).foregroundStyle(.white).lineLimit(1)
                Text(metaShort(item)).font(.plex(10)).foregroundStyle(Theme.faint).lineLimit(1)
            }
            .frame(width: width, alignment: .leading)
        }
        .buttonStyle(.plain)
        .contextMenu { TitleMenu(item: item) }
    }

    private func metaShort(_ i: BaseItem) -> String {
        [i.productionYear.map { "\($0)" }, shownRating(i)].compactMap { $0 }.joined(separator: " · ")
    }
}

private struct TicketShape: Shape {
    func path(in rect: CGRect) -> Path {
        var p = Path(roundedRect: rect, cornerRadius: 10)
        let y = rect.maxY - 77
        p.addEllipse(in: CGRect(x: -8, y: y - 8, width: 16, height: 16))
        p.addEllipse(in: CGRect(x: rect.maxX - 8, y: y - 8, width: 16, height: 16))
        return p
    }
}

struct TicketSkeleton: View {
    let width: CGFloat
    var body: some View {
        VStack(spacing: 0) {
            Skeleton(radius: 0).frame(height: width / 1.72)
            HStack(spacing: 12) {
                Circle().fill(Theme.bone).frame(width: 34, height: 34)
                VStack(alignment: .leading, spacing: 10) {
                    Skeleton().frame(width: 95, height: 10)
                    Skeleton().frame(width: 65, height: 7)
                }
                Spacer()
                Skeleton().frame(width: 66, height: 30)
            }.padding(.horizontal, 14).frame(height: 77).background(Theme.surface)
        }
        .frame(width: width)
        .clipShape(TicketShape(), style: FillStyle(eoFill: true))
    }
}

struct ThumbCard: View {
    let item: BaseItem
    let width: CGFloat
    @EnvironmentObject var nav: Nav
    @EnvironmentObject var router: PlayerRouter
    @EnvironmentObject var lists: UserLists

    private var title: String { item.seriesName ?? item.title }
    private var duration: Double { Double(item.runTimeTicks ?? 0) / ticksPerSecond }
    private var elapsed: Double { duration * Versions.shared.progress(item) }
    private var chapter: String {
        if !item.isEpisode { return "فيلم" }
        return "الموسم \(item.parentIndexNumber ?? 1) · الحلقة \(item.indexNumber ?? 1)"
    }

    private var artwork: some View {
        Color.clear.frame(width: width, height: width / 1.72)
            .overlay { RemoteImage(url: Library.thumbUrl(item), fallback: title) }
            .clipped()
            .overlay(LinearGradient(colors: [.clear, .black.opacity(0.52)], startPoint: .center, endPoint: .bottom))
            .overlay(alignment: .bottomTrailing) {
                if let logo = Library.logoUrl(item) {
                    RemoteImage(url: logo, contentMode: .fit, fallback: title)
                        .frame(width: width * 0.49, height: 58).padding(15)
                } else {
                    Text(title).font(.plex(19, .bold)).foregroundStyle(.white).lineLimit(2).padding(15)
                }
            }
            .overlay(alignment: .bottom) {
                if elapsed > 0 { ProgressLine(value: Versions.shared.progress(item)) }
            }
    }

    private var barcode: some View {
        VStack(spacing: 4) {
            Canvas { context, size in
                let unit = size.width / 44
                for n in 0..<44 {
                    let bar = CGRect(x: CGFloat(n) * unit, y: 0, width: unit * (n % 3 == 0 ? 0.88 : 0.46), height: size.height)
                    let opacity = Double(n) / 44 < (duration > 0 ? elapsed / duration : 0) ? 0.95 : 0.38
                    context.fill(Path(bar), with: .color(Theme.onInk.opacity(opacity)))
                }
            }.frame(height: 22)
            Text(duration > 0 ? "\(clock(elapsed)) / \(clock(duration))" : "—")
                .font(.system(size: 9, weight: .medium, design: .monospaced)).lineLimit(1).minimumScaleFactor(0.7)
        }.frame(width: 81).environment(\.layoutDirection, .leftToRight)
    }

    private var stub: some View {
        HStack(spacing: 10) {
            Image(systemName: "play.fill").font(.system(size: 14)).foregroundStyle(Theme.signal)
                .frame(width: 36, height: 36).background(Theme.onInk, in: Circle())
            VStack(alignment: .leading, spacing: 3) {
                Text(chapter).font(.plex(14, .medium)).lineLimit(1).minimumScaleFactor(0.78)
                Text(elapsed > 0 ? "باقي \(Int(ceil((duration - elapsed) / 60))) دقيقة" : "من البداية")
                    .font(.plex(12)).opacity(0.75)
            }
            Spacer(minLength: 0)
            barcode
        }
        .padding(.horizontal, 15).frame(height: 77)
        .foregroundStyle(Theme.onInk).background(Theme.ivory)
        .overlay(alignment: .top) {
            Path { p in p.move(to: .zero); p.addLine(to: CGPoint(x: width, y: 0)) }
                .stroke(Theme.onInk.opacity(0.3), style: StrokeStyle(lineWidth: 1, dash: [4, 4])).frame(height: 1)
        }
    }

    var body: some View {
        Button { openOrContinue(item, nav: nav, router: router) } label: {
            VStack(spacing: 0) { artwork; stub }
                .frame(width: width)
                .clipShape(TicketShape(), style: FillStyle(eoFill: true))
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(title)، \(chapter)")
        .contextMenu { TitleMenu(item: item, inResume: true) }
        .overlay(alignment: .topTrailing) {
            Button { nav.push(item) } label: {
                Image(systemName: "ellipsis").foregroundStyle(.white)
                    .frame(width: 34, height: 34).background(.black.opacity(0.52), in: Circle())
                    .frame(width: 48, height: 48)
            }.accessibilityLabel("تفاصيل \(title)")
        }
    }
}

struct RankedCard: View {
    let item: BaseItem
    let rank: Int
    @EnvironmentObject var nav: Nav
    @EnvironmentObject var router: PlayerRouter

    var body: some View {
        Button { openOrContinue(item, nav: nav, router: router) } label: {
            RemoteImage(url: Library.posterUrl(item), fallback: item.title)
                .frame(width: 118, height: 177).clipShape(RoundedRectangle(cornerRadius: 8))
                .frame(width: 156, alignment: .leading)
                .overlay(alignment: .bottomTrailing) {
                    Text(String(rank)).font(.system(size: rank < 10 ? 92 : 62, weight: .black)).fontWidth(.compressed)
                        .foregroundStyle(Theme.ivory).monospacedDigit().offset(y: 9)
                }
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(rank)، \(item.title)")
        .contextMenu { TitleMenu(item: item) }
    }
}

struct ProgressLine: View {
    let value: Double
    var body: some View {
        GeometryReader { g in
            ZStack(alignment: .leading) {
                Capsule().fill(.white.opacity(0.25))
                Capsule().fill(Theme.signal).frame(width: g.size.width * value)
            }
        }
        .frame(height: 3)
        .environment(\.layoutDirection, .leftToRight)
    }
}

struct RowHeader: View {
    let title: String
    var more: MoreLink? = nil
    var row: RowLink? = nil
    @EnvironmentObject var nav: Nav

    var body: some View {
        HStack {
            Text(title).font(.plex(17, .bold)).foregroundStyle(.white)
            Spacer()
            if let more {
                Button("عرض الكل") { nav.push(more) }.font(.plex(13)).foregroundStyle(Theme.ivory)
            } else if let row {
                Button("عرض الكل") { nav.push(row) }.font(.plex(13)).foregroundStyle(Theme.ivory)
            }
        }
        .padding(.horizontal, 16)
    }
}

struct PillButton: View {
    let title: String
    var icon: String? = nil
    var primary = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 6) {
                if let icon { Image(systemName: icon).font(.system(size: 13, weight: .semibold)) }
                Text(title).font(.plex(14, .medium)).lineLimit(1)
            }
            .padding(.horizontal, 16).padding(.vertical, 10)
            .frame(maxWidth: primary ? .infinity : nil)
            .foregroundStyle(primary ? Theme.onInk : .white)
            .background(primary ? AnyShapeStyle(Theme.ivory) : AnyShapeStyle(.white.opacity(0.12)), in: Capsule())
        }
        .buttonStyle(.plain)
    }
}
