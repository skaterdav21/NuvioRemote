import SwiftUI

/// Popular and featured rows, with a billboard on top and Continue Watching first when signed in.
struct HomeView: View {
    @EnvironmentObject var model: AppModel
    struct HomeRow: Identifiable { let title: String; let items: [Meta.Item]; var id: String { title } }
    @State private var rows: [HomeRow] = []

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 28) {
                if let hero = rows.first?.items.first { Billboard(item: hero) }
                if !model.continueRow.isEmpty {
                    RowHeader(title: "Continue Watching")
                    ScrollView(.horizontal, showsIndicators: false) {
                        LazyHStack(spacing: 14) {
                            ForEach(model.continueRow) { c in ContinueCard(c: c).frame(width: 280) }
                        }
                        .padding(.horizontal, 24)
                    }
                }
                ForEach(rows) { row in
                    RowHeader(title: row.title)
                    ScrollView(.horizontal, showsIndicators: false) {
                        LazyHStack(spacing: 12) {
                            ForEach(row.items) { item in
                                NavigationLink(value: item) { Poster(url: item.poster, title: item.name).frame(width: 140) }
                                    .buttonStyle(.plain)
                                    .contextMenu { ItemMenu(item: item) }
                            }
                        }
                        .padding(.horizontal, 24)
                    }
                }
            }
            .padding(.bottom, 40)
        }
        .navigationTitle("Home")
        .navigationBarTitleDisplayMode(.inline)
        .task {
            guard rows.isEmpty else { return }
            var out: [HomeRow] = []
            for (title, type, cat) in Meta.homeRows {
                let items = await Meta.catalog(type, cat)
                if !items.isEmpty { out.append(HomeRow(title: title, items: items)) }
                rows = out
            }
        }
        .refreshable { model.refreshContinue(force: true) }
    }
}

struct RowHeader: View {
    let title: String
    var body: some View {
        Text(title.uppercased()).font(Look.heading(26)).padding(.horizontal, 24).padding(.bottom, -14)
    }
}

/// Play on TV, open its page on TV: the long-press menu on any poster.
struct ItemMenu: View {
    @EnvironmentObject var model: AppModel
    let item: Meta.Item
    var body: some View {
        if !item.series {
            Button("Play on \(model.selected?.name ?? "TV")", systemImage: "play.fill") {
                model.play(TitleRef(imdbId: item.id, name: item.name, series: false))
            }
        }
        Button("Open its page on \(model.selected?.name ?? "TV")", systemImage: "tv") { model.openPage(item) }
    }
}

struct Billboard: View {
    @EnvironmentObject var model: AppModel
    let item: Meta.Item

    var body: some View {
        ZStack(alignment: .bottomLeading) {
            Poster(url: item.background ?? item.poster, ratio: 16.0 / 7.0)
                .overlay(LinearGradient(colors: [.clear, Look.background], startPoint: .center, endPoint: .bottom))
            VStack(alignment: .leading, spacing: 12) {
                if let logo = item.logo {
                    AsyncImage(url: URL(string: logo)) { img in img.resizable().scaledToFit() } placeholder: { Text(item.name).font(Look.heading(48)) }
                        .frame(maxWidth: 380, maxHeight: 110, alignment: .leading)
                } else {
                    Text(item.name).font(Look.heading(48))
                }
                Text(([item.year].compactMap { $0 } + item.genres).joined(separator: " · ")).font(Look.text(14)).foregroundStyle(Look.muted)
                HStack {
                    Button {
                        if item.series { model.openPage(item) } else { model.play(TitleRef(imdbId: item.id, name: item.name, series: false)) }
                    } label: { Label(item.series ? "Open on TV" : "Play on TV", systemImage: "play.fill").font(Look.text(15, .semibold)) }
                        .buttonStyle(.borderedProminent)
                    NavigationLink(value: item) { Label("More info", systemImage: "info.circle").font(Look.text(15, .semibold)) }
                        .buttonStyle(.bordered)
                }
            }
            .padding(28)
        }
    }
}

struct ContinueCard: View {
    @EnvironmentObject var model: AppModel
    let c: ContinueItem

    var body: some View {
        Button {
            model.play(TitleRef(imdbId: c.item.id, name: c.item.name, series: c.item.series, season: c.season, episode: c.episode))
        } label: {
            VStack(alignment: .leading, spacing: 6) {
                ZStack(alignment: .bottom) {
                    Poster(url: c.item.background ?? c.item.poster, title: c.item.name, ratio: 16.0 / 9.0)
                    Image(systemName: "play.circle.fill").font(.system(size: 44)).foregroundStyle(.white.opacity(0.9))
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                    if c.fraction > 0 {
                        GeometryReader { g in
                            ZStack(alignment: .leading) {
                                Rectangle().fill(.white.opacity(0.25))
                                Rectangle().fill(model.accent.color).frame(width: g.size.width * c.fraction)
                            }
                        }
                        .frame(height: 4)
                    }
                }
                .clipShape(RoundedRectangle(cornerRadius: 8))
                Text(c.item.name).font(Look.text(14, .semibold)).lineLimit(1)
                if c.item.series { Text("S\(c.season):E\(c.episode)").font(Look.text(12)).foregroundStyle(Look.muted) }
            }
        }
        .buttonStyle(.plain)
        .contextMenu {
            NavigationLink(value: c.item) { Label("Details", systemImage: "info.circle") }
            Button("Open its page on TV", systemImage: "tv") { model.openPage(c.item) }
        }
    }
}

/// Continue Watching from the Nuvio account, the same row Nuvio shows on the TV.
struct ContinueView: View {
    @EnvironmentObject var model: AppModel

    var body: some View {
        Group {
            if model.email == nil {
                ContentUnavailableView {
                    Label("Sign in to Nuvio", systemImage: "person.crop.circle")
                } description: {
                    Text("Your Continue Watching comes from the same account Nuvio on the TV uses.")
                } actions: {
                    NavigationLink("Sign in") { SettingsView() }.buttonStyle(.borderedProminent)
                }
            } else if model.continueRow.isEmpty {
                ContentUnavailableView(model.syncing ? "Loading…" : "Nothing in progress", systemImage: "play.circle")
            } else {
                ScrollView {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 260), spacing: 18)], spacing: 22) {
                        ForEach(model.continueRow) { ContinueCard(c: $0) }
                    }
                    .padding(24)
                }
            }
        }
        .navigationTitle("Continue Watching")
        .refreshable { model.refreshContinue(force: true) }
        .onAppear { model.refreshContinue() }
    }
}

/// Search Cinemeta on the iPad, or send the words to Nuvio's own search on the TV.
struct SearchView: View {
    @EnvironmentObject var model: AppModel
    @State private var query = ""
    @State private var results: [Meta.Item] = []
    @State private var searching = false

    var body: some View {
        ScrollView {
            if results.isEmpty && !query.isEmpty && !searching {
                ContentUnavailableView.search(text: query)
            }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 130), spacing: 14)], spacing: 18) {
                ForEach(results) { item in
                    NavigationLink(value: item) {
                        VStack(alignment: .leading, spacing: 4) {
                            Poster(url: item.poster, title: item.name)
                            Text(item.name).font(Look.text(13, .semibold)).lineLimit(1)
                            Text([item.series ? "Series" : "Movie", item.year ?? ""].filter { !$0.isEmpty }.joined(separator: " · "))
                                .font(Look.text(11)).foregroundStyle(Look.muted)
                        }
                    }
                    .buttonStyle(.plain)
                    .contextMenu { ItemMenu(item: item) }
                }
            }
            .padding(24)
        }
        .navigationTitle("Search")
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Movies and shows")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button("Search on TV", systemImage: "tv") { model.searchOnTv(query) }.disabled(query.isEmpty)
            }
        }
        .task(id: query) {
            let q = query
            guard !q.trimmingCharacters(in: .whitespaces).isEmpty else { results = []; return }
            try? await Task.sleep(nanoseconds: 350_000_000)
            if Task.isCancelled { return }
            searching = true
            let r = await Meta.search(q)
            if q == query { results = r }
            searching = false
        }
        .overlay { if searching && results.isEmpty { ProgressView() } }
    }
}

/// A title's page: play on TV, open its page on TV, and for a series every episode by season.
struct TitleView: View {
    @EnvironmentObject var model: AppModel
    let item: Meta.Item
    @State private var details: Meta.Details?
    @State private var season = 1

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                ZStack(alignment: .bottomLeading) {
                    Poster(url: item.background ?? item.poster, title: item.name, ratio: 16.0 / 7.0)
                        .overlay(LinearGradient(colors: [.clear, Look.background], startPoint: .center, endPoint: .bottom))
                    Text(item.name).font(Look.heading(52)).padding(24)
                }
                VStack(alignment: .leading, spacing: 14) {
                    Text(meta).font(Look.text(14)).foregroundStyle(Look.muted)
                    HStack(spacing: 12) {
                        Button {
                            model.play(firstRef)
                        } label: {
                            Label(item.series ? "Play S\(firstRef.season):E\(firstRef.episode) on TV" : "Play on TV", systemImage: "play.fill")
                                .font(Look.text(16, .semibold)).padding(.horizontal, 6)
                        }
                        .buttonStyle(.borderedProminent)
                        .disabled(model.busy)
                        Button { model.openPage(item) } label: { Label("Open page on TV", systemImage: "tv").font(Look.text(16, .semibold)) }
                            .buttonStyle(.bordered)
                        if model.busy { ProgressView() }
                    }
                    if let d = details?.description { Text(d).font(Look.text(15)).frame(maxWidth: 720, alignment: .leading) }
                    if let cast = details?.cast, !cast.isEmpty {
                        Text("Starring " + cast.joined(separator: ", ")).font(Look.text(13)).foregroundStyle(Look.muted)
                    }
                    if let d = details, !d.episodes.isEmpty { episodes(d) }
                }
                .padding(.horizontal, 24)
            }
            .padding(.bottom, 40)
        }
        .navigationTitle(item.name)
        .navigationBarTitleDisplayMode(.inline)
        .task {
            details = await Meta.details(item.id, series: item.series)
            if let c = model.continueRow.first(where: { $0.item.id == item.id }), c.season > 0 { season = c.season }
            else if let s = details?.seasons.first { season = s }
        }
    }

    private var meta: String {
        ([item.series ? "Series" : "Movie", item.year, details?.runtime, item.rating.map { "IMDb \($0)" }].compactMap { $0 } + item.genres)
            .joined(separator: " · ")
    }

    /// Where to start: Continue Watching's episode, else the first one.
    private var firstRef: TitleRef {
        if let c = model.continueRow.first(where: { $0.item.id == item.id }), item.series {
            return TitleRef(imdbId: item.id, name: item.name, series: true, season: c.season, episode: c.episode)
        }
        let e = details?.episodes.first { $0.season > 0 } ?? details?.episodes.first
        return TitleRef(imdbId: item.id, name: item.name, series: item.series, season: e?.season ?? 1, episode: e?.episode ?? 1)
    }

    @ViewBuilder private func episodes(_ d: Meta.Details) -> some View {
        Picker("Season", selection: $season) {
            ForEach(d.seasons, id: \.self) { s in Text(s == 0 ? "Specials" : "Season \(s)").tag(s) }
        }
        .pickerStyle(.menu)
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 300), spacing: 16)], spacing: 16) {
            ForEach(d.episodes.filter { $0.season == season }) { e in
                Button {
                    model.play(TitleRef(imdbId: item.id, name: item.name, series: true, season: e.season, episode: e.episode))
                } label: {
                    HStack(alignment: .top, spacing: 12) {
                        Poster(url: e.thumbnail, title: "E\(e.episode)", ratio: 16.0 / 9.0).frame(width: 140)
                        VStack(alignment: .leading, spacing: 4) {
                            Text("\(e.episode). \(e.name)").font(Look.text(14, .semibold)).lineLimit(2)
                            if let o = e.overview { Text(o).font(Look.text(12)).foregroundStyle(Look.muted).lineLimit(3) }
                            if !e.aired { Text("Not out yet").font(Look.text(11, .semibold)).foregroundStyle(model.accent.color) }
                        }
                        Spacer(minLength: 0)
                    }
                    .padding(10)
                    .background(RoundedRectangle(cornerRadius: 12).fill(Look.surface))
                }
                .buttonStyle(.plain)
            }
        }
    }
}
