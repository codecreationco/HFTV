import SwiftUI

@MainActor
final class DetailsModel: ObservableObject {
    @Published var item: BaseItem
    @Published var seasons: [BaseItem] = []
    @Published var seasonId: String?
    @Published var episodes: [String: [BaseItem]] = [:]
    @Published var nextUp: BaseItem?
    /** The user watches the other language copy, so the progress shown here is not theirs. */
    @Published var borrowed = false
    @Published var similar: [BaseItem] = []
    @Published var ready = false
    @Published var similarReady = false
    init(item: BaseItem) { self.item = item }

    func load() async {
        let id = item.isEpisode ? (item.seriesId ?? item.id) : item.id
        if let full = try? await Emby.shared.item(id) { item = full }
        var key = Library.providerKey(item)
        if item.isSeries { key = await Versions.shared.keyForSeries(id) }
        borrowed = Versions.shared.isOtherCopy(key: key, ownerId: id)
        async let sim = try? Emby.shared.similar(id, limit: 20)
        if item.isSeries {
            async let next = try? Emby.shared.nextUp(limit: 1, seriesId: id)
            let ss = ((try? await Emby.shared.seasons(id)) ?? []).sorted { ($0.indexNumber ?? 0) < ($1.indexNumber ?? 0) }
            // Specials last: most people start at season 1.
            seasons = ss.filter { ($0.indexNumber ?? 0) > 0 } + ss.filter { ($0.indexNumber ?? 0) == 0 }
            let n = await next?.first
            nextUp = borrowed ? nil : n
            let start = seasons.first { $0.id == nextUp?.seasonId } ?? seasons.first
            if let s = start {
                if nextUp != nil { ready = true }
                await pick(s.id)
            }
        }
        ready = true
        similar = Library.dedupe((await sim) ?? []).filter { !$0.played }
        similarReady = true
    }

    func pick(_ sid: String) async {
        seasonId = sid
        if episodes[sid] == nil {
            episodes[sid] = (try? await Emby.shared.episodes(item.id, seasonId: sid)) ?? []
        }
    }
}

struct DetailsView: View {
    @StateObject private var model: DetailsModel
    @EnvironmentObject var router: PlayerRouter
    @EnvironmentObject var lists: UserLists
    @EnvironmentObject var nav: Nav
    @State private var showAll = false

    init(item: BaseItem) { _model = StateObject(wrappedValue: DetailsModel(item: item)) }

    private var item: BaseItem { model.item }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                header
                VStack(alignment: .leading, spacing: 14) {
                    Text(metaLine(item)).font(.plex(13)).foregroundStyle(Theme.dim)
                    if let r = ratingDetail { Text(r).font(.plex(12)).foregroundStyle(Theme.faint) }
                    if let why = Shelves.shared.reasons[item.id] {
                        Text(why).font(.plex(12, .medium)).foregroundStyle(Theme.ivory)
                            .padding(.horizontal, 10).padding(.vertical, 4)
                            .background(Theme.ivory.opacity(0.12), in: Capsule())
                    }
                    if model.ready { actions }
                    else {
                        Skeleton(radius: 21).frame(height: 44).breathing()
                        Skeleton().frame(height: 11)
                        Skeleton().frame(width: 182, height: 11)
                    }
                    if let o = item.overview, !o.isEmpty {
                        Text(o).font(.plex(14)).foregroundStyle(.white.opacity(0.85)).lineSpacing(4)
                            .lineLimit(showAll ? nil : 4)
                            .onTapGesture { withAnimation { showAll.toggle() } }
                    }
                    if !item.genreList.isEmpty {
                        Text(item.genreList.prefix(4).joined(separator: " · ")).font(.plex(12)).foregroundStyle(Theme.faint)
                    }
                }
                .padding(.horizontal, 16)
                if item.isSeries { seasonsAndEpisodes }
                if !model.similarReady {
                    RowHeader(title: "يشبهه")
                    RowSkeleton()
                } else if !model.similar.isEmpty {
                    VStack(alignment: .leading, spacing: 10) {
                        RowHeader(title: "يشبهه")
                        ScrollView(.horizontal, showsIndicators: false) {
                            LazyHStack(alignment: .top, spacing: 12) {
                                ForEach(model.similar.filter { !UserLists.shared.isHidden($0) }) { PosterCard(item: $0, width: 104) }
                            }
                            .padding(.horizontal, 16)
                        }
                    }
                    .padding(.top, 10)
                }
            }
            .padding(.bottom, 30)
        }
        .background(ScreenBackground())
        .ignoresSafeArea(edges: .top)
        .navigationBarTitleDisplayMode(.inline)
        .task { await model.load() }
    }

    /** What our rating is made of, in English; the marks around it keep it left to right inside the Arabic page. */
    private var ratingDetail: String? {
        guard let e = Catalog.shared.entry(item.isEpisode ? (item.seriesId ?? item.id) : item.id) else { return nil }
        var parts: [String] = []
        if let r = e.imdb, let v = e.votes { parts.append(String(format: "IMDb %.1f", r) + " (\(votesLabel(v)) votes)") }
        if let c = e.critic { parts.append("Critics \(c)%") }
        if e.score == nil { parts.insert("Not enough votes", at: 0) }
        return "\u{2066}" + parts.joined(separator: "  ·  ") + "\u{2069}"
    }

    private var header: some View {
        ZStack(alignment: .bottomLeading) {
            // A filled image reports its own (wider) size; an overlay on a clear box keeps the page at screen width.
            Color.clear
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .overlay { RemoteImage(url: Library.backdropUrl(item) ?? Library.posterUrl(item)) }
                .clipped()
            LinearGradient(colors: [.clear, Theme.base.opacity(0.6), Theme.base], startPoint: .center, endPoint: .bottom)
            HStack {
                if let logo = Library.logoUrl(item) {
                    RemoteImage(url: logo, contentMode: .fit, fallback: item.title).frame(maxWidth: 220, maxHeight: 80, alignment: .leading)
                } else {
                    Text(item.title).font(.plex(28, .bold)).foregroundStyle(.white).lineLimit(2)
                }
                Spacer()
            }
            .padding(16)
        }
        .frame(height: 300)
    }

    // ---------------------------------------------------------------- buttons

    @ViewBuilder private var actions: some View {
        HStack(spacing: 10) {
            playButton
        }
        HStack(spacing: 10) {
            PillButton(title: lists.inMine(item.id) ? "بقائمتي" : "قائمتي", icon: lists.inMine(item.id) ? "checkmark" : "plus") {
                Task { await lists.toggleMine(item.id) }
            }
            if item.isSeries {
                let waiting = lists.isWaiting(item.id)
                PillButton(title: waiting ? "ناطر الجديد" : "شفته كله، ناطر الجديد", icon: waiting ? "bell.fill" : "bell") {
                    Task {
                        if waiting { await lists.setWaiting(nil, for: item.id) } else { await lists.markCaughtUp(item.id) }
                    }
                }
            }
        }
    }

    @ViewBuilder private var playButton: some View {
        if item.isSeries {
            let first = model.seasonId.flatMap { model.episodes[$0]?.first }
            let next = model.nextUp ?? first
            let resuming = !model.borrowed && (next?.positionTicks ?? 0) > 0
            let label: String = {
                guard let n = next else { return "تشغيل" }
                return resuming ? "أكمل \(n.episodeLabel) من \(clock(Double(n.positionTicks) / ticksPerSecond))" : "شغّل \(n.episodeLabel)"
            }()
            PillButton(title: label, icon: "play.fill", primary: true) {
                if let n = next { router.play(n.id, from: resuming ? nil : 0) }
            }
        } else if !model.borrowed && item.positionTicks > 0 && !item.played {
            PillButton(title: "أكمل من \(clock(Double(item.positionTicks) / ticksPerSecond))", icon: "play.fill", primary: true) {
                router.play(item.id)
            }
            PillButton(title: "من البداية", icon: "arrow.counterclockwise") { router.play(item.id, from: 0) }
        } else {
            PillButton(title: "تشغيل", icon: "play.fill", primary: true) { router.play(item.id, from: 0) }
        }
    }

    // ---------------------------------------------------------------- episodes

    private var seasonsAndEpisodes: some View {
        VStack(alignment: .leading, spacing: 12) {
            if model.seasons.count > 1 {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(model.seasons) { s in
                            let on = s.id == model.seasonId
                            Button { Task { await model.pick(s.id) } } label: {
                                Text(s.title).font(.plex(13, .medium))
                                    .padding(.horizontal, 14).padding(.vertical, 7)
                                    .foregroundStyle(on ? Theme.onInk : .white)
                                    .background(on ? AnyShapeStyle(Theme.ivory) : AnyShapeStyle(.white.opacity(0.1)), in: Capsule())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.horizontal, 16)
                }
            }
            if model.seasonId.flatMap({ model.episodes[$0] }) == nil && (!model.ready || model.seasonId != nil) {
                EpisodeSkeleton()
            }
            LazyVStack(alignment: .leading, spacing: 14) {
                ForEach(model.seasonId.flatMap { model.episodes[$0] } ?? []) { ep in
                    EpisodeRow(ep: ep) { router.play(ep.id, from: (ep.played || model.borrowed) ? 0 : nil) }
                }
            }
            .padding(.horizontal, 16)
        }
        .padding(.top, 6)
    }
}

struct EpisodeRow: View {
    let ep: BaseItem
    let play: () -> Void

    var body: some View {
        Button(action: play) {
            HStack(alignment: .top, spacing: 12) {
                RemoteImage(url: Library.thumbUrl(ep))
                    .frame(width: 140, height: 79)
                    .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                    .overlay(alignment: .bottom) {
                        let progress = Versions.shared.progress(ep)
                        if progress > 0.01 { ProgressLine(value: progress).padding(5) }
                    }
                    .overlay(alignment: .topLeading) {
                        if ep.played {
                            Image(systemName: "checkmark.circle.fill").foregroundStyle(Theme.ivory).padding(5)
                        }
                    }
                VStack(alignment: .leading, spacing: 4) {
                    Text("\(ep.indexNumber ?? 0). \(ep.title)").font(.plex(14, .medium)).foregroundStyle(.white).lineLimit(2)
                    if let t = ep.runTimeTicks {
                        Text("\(Int(Double(t) / ticksPerSecond / 60)) دقيقة").font(.plex(11)).foregroundStyle(Theme.faint)
                    }
                    if let o = ep.overview {
                        Text(o).font(.plex(12)).foregroundStyle(Theme.dim).lineLimit(2)
                    }
                }
                Spacer(minLength: 0)
            }
        }
        .buttonStyle(.plain)
    }
}
