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
        memory.setObject(prepared, forKey: url as NSURL, cost: data.count)
        return prepared
    }
}

struct RemoteImage: View {
    let url: URL?
    var contentMode: ContentMode = .fill
    @State private var image: UIImage?

    var body: some View {
        ZStack {
            if let image {
                Image(uiImage: image).resizable().aspectRatio(contentMode: contentMode)
            } else {
                Rectangle().fill(Theme.card)
            }
        }
        .task(id: url) {
            guard let url else { return }
            if let cached = ImageCache.shared.memory.object(forKey: url as NSURL) { image = cached; return }
            image = await ImageCache.shared.load(url)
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
                RemoteImage(url: Library.posterUrl(item))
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
        [i.productionYear.map { "\($0)" }, i.communityRating.map { String(format: "★ %.1f", $0) }].compactMap { $0 }.joined(separator: " · ")
    }
}

/** A wide card for something in progress: the episode's still and how far the user got. */
struct ThumbCard: View {
    let item: BaseItem
    var width: CGFloat = 230
    @EnvironmentObject var nav: Nav
    @EnvironmentObject var router: PlayerRouter

    var body: some View {
        Button { openOrContinue(item, nav: nav, router: router) } label: {
            VStack(alignment: .leading, spacing: 5) {
                RemoteImage(url: Library.thumbUrl(item))
                    .frame(width: width, height: width * 9 / 16)
                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                    .overlay(alignment: .bottom) { ProgressLine(value: Versions.shared.progress(item)).padding(8) }
                    .overlay { Image(systemName: "play.fill").font(.system(size: 22)).foregroundStyle(.white.opacity(0.9)).shadow(radius: 6) }
                Text(item.isEpisode ? (item.seriesName ?? item.title) : item.title)
                    .font(.plex(13, .medium)).foregroundStyle(.white).lineLimit(1)
                if item.isEpisode {
                    Text("\(item.episodeLabel) · \(item.title)").font(.plex(11)).foregroundStyle(Theme.faint).lineLimit(1)
                }
            }
            .frame(width: width, alignment: .leading)
        }
        .buttonStyle(.plain)
        .contextMenu { TitleMenu(item: item, inResume: true) }
    }
}

struct ProgressLine: View {
    let value: Double
    var body: some View {
        GeometryReader { g in
            ZStack(alignment: .leading) {
                Capsule().fill(.white.opacity(0.25))
                Capsule().fill(Theme.ivory).frame(width: g.size.width * value)
            }
        }
        .frame(height: 3)
        .environment(\.layoutDirection, .leftToRight)
    }
}

struct RowHeader: View {
    let title: String
    var more: MoreLink? = nil
    @EnvironmentObject var nav: Nav

    var body: some View {
        HStack {
            Text(title).font(.plex(17, .bold)).foregroundStyle(.white)
            Spacer()
            if let more {
                Button("عرض الكل") { nav.push(more) }.font(.plex(13)).foregroundStyle(Theme.dim)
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
