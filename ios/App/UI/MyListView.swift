import SwiftUI

/** "قائمتي": what the user wants to watch, and the series they are waiting on. */
struct MyListView: View {
    var onLogout: () -> Void
    @EnvironmentObject var lists: UserLists
    @State private var mine: [BaseItem] = []
    @State private var waitingItems: [BaseItem] = []
    @State private var news: [String: News] = [:]
    @State private var loading = true
    @StateObject private var model = BrowseModel(page: .lists)

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 24) {
                VStack(alignment: .leading, spacing: 10) {
                    RowHeader(title: "قائمتي", row: mine.isEmpty ? nil : RowLink(title: "قائمتي", items: mine))
                    if loading && mine.isEmpty { RowSkeleton() }
                    else if mine.allSatisfy({ lists.isHidden($0) }) {
                        Text("اضغط مطوّل على أي فلم أو مسلسل، أو زر «قائمتي» بصفحته، ويطلع هني.")
                            .font(.plex(13)).foregroundStyle(Theme.dim).padding(.horizontal, 16)
                    } else {
                        ScrollView(.horizontal, showsIndicators: false) {
                            LazyHStack(alignment: .top, spacing: 12) {
                                ForEach(mine.filter { !lists.isHidden($0) }) { PosterCard(item: $0) }
                            }.padding(.horizontal, 16)
                        }
                    }
                }
                BrowseRows(model: model)
                if loading && waitingItems.isEmpty && !lists.waiting.isEmpty { RowSkeleton() }
                if !news.isEmpty {
                    section("نزل جديد") {
                        ForEach(waitingItems.filter { news[$0.id] != nil && !lists.isHidden($0) }) { PosterCard(item: $0, badge: news[$0.id]?.label) }
                    }
                }
                let quiet = waitingItems.filter { news[$0.id] == nil && !lists.isHidden($0) }
                if !quiet.isEmpty {
                    section("ناطر الجديد") {
                        ForEach(quiet) { PosterCard(item: $0) }
                    }
                }
            }
            .padding(.vertical, 12)
        }
        .background(ScreenBackground())
        .navigationTitle("قوائمي")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarLeading) { Wordmark().frame(width: 96) }
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    if let s = Emby.shared.session { Text(s.userName) }
                    Button(role: .destructive, action: onLogout) { Label("تسجيل خروج", systemImage: "rectangle.portrait.and.arrow.right") }
                } label: { Image(systemName: "person.crop.circle") }
            }
        }
        .refreshable { await reload(force: true) }
        .task(id: lists.mine.count * 1000 + lists.waiting.count) { await reload() }
    }

    private func section<C: View>(_ title: String, @ViewBuilder _ content: () -> C) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            RowHeader(title: title)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 12) { content() }.padding(.horizontal, 16)
            }
        }
    }

    private func reload(force: Bool = false) async {
        await model.prepare(force: force)
        guard !Task.isCancelled else { return }
        await model.retryFailed()
        let p = lists.personal
        let ids = p.mine.map(\.id)
        let found = Dictionary(((try? await Emby.shared.byIds(ids)) ?? []).map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        guard !Task.isCancelled else { return }
        mine = ids.compactMap { found[$0] }.filter { !$0.played }
        let w = p.waiting
        let ws = Dictionary(((try? await Emby.shared.byIds(w.map(\.id))) ?? []).map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        waitingItems = w.sorted { ($0.at ?? 0) > ($1.at ?? 0) }.compactMap { ws[$0.id] }
        var n: [String: News] = [:]
        for (id, x) in await parallel(w, { wt in (wt.id, await UserLists.news(wt)) }) {
            if let x {
                n[id] = x
                Shelves.shared.jumpTo[id] = x.first
            } else {
                Shelves.shared.jumpTo[id] = nil
            }
        }
        guard !Task.isCancelled else { return }
        news = n
        loading = false
        // A series that has ended and has nothing new left: no need to wait for it any more.
        for i in waitingItems where i.status == "Ended" && n[i.id] == nil {
            await lists.setWaiting(nil, for: i.id)
        }
    }
}
