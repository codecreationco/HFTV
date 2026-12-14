import SwiftUI

struct SearchView: View {
    @State private var text = ""
    @State private var results: [BaseItem] = []
    @State private var searching = false

    var body: some View {
        ScrollView {
            if results.isEmpty && !text.isEmpty && !searching {
                Text("ما لقيت شي").font(.plex(14)).foregroundStyle(Theme.dim).padding(40)
            }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 104), spacing: 12)], spacing: 18) {
                ForEach(results) { PosterCard(item: $0, width: 104) }
            }
            .padding(16)
        }
        .background(Theme.base)
        .navigationTitle("بحث")
        .searchable(text: $text, placement: .navigationBarDrawer(displayMode: .always), prompt: "فلم، مسلسل…")
        .task(id: text) {
            let term = text.trimmingCharacters(in: .whitespaces)
            guard term.count >= 2 else { results = []; return }
            try? await Task.sleep(nanoseconds: 350_000_000)
            if Task.isCancelled { return }
            searching = true
            let found = (try? await Emby.shared.search(term)) ?? []
            if Task.isCancelled { return }
            // Arabic, Turkish and kids libraries are searched too: here the user asked by name.
            results = Library.dedupe(found)
            searching = false
        }
    }
}
