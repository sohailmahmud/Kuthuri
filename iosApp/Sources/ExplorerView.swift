import Shared
import SwiftUI

/// Screens and questions shown over the explorer.
private enum Over: String, Identifiable {
    case vault, backup, importing, sync, storage, appearance, about

    var id: String { rawValue }
}

private enum Prompt { case newFolder, rename, tag, deleteSelected, emptyTrash, signOut }

private let tabs: [(LibraryTab, String, String)] = [
    (.files, "Files", "folder"), (.photos, "Photos", "photo.on.rectangle"), (.favorites, "Favorites", "star"),
    (.trash, "Trash", "trash"), (.transfers, "Transfers", "arrow.up.arrow.down"),
]

struct ExplorerView: View {
    @StateObject private var state = Observed<ExplorerState>(kuthuri.explorer.state)
    @StateObject private var listing = Observed<Listing>(kuthuri.explorer.listing)
    @StateObject private var path = Observed<[Folder]>(kuthuri.explorer.path)
    @StateObject private var tags = Observed<[Tag]>(kuthuri.explorer.tags)
    @StateObject private var overview = Observed<SyncOverview>(kuthuri.explorer.overview)
    @StateObject private var sharing = Observed<Shareable>(kuthuri.explorer.sharing)
    @StateObject private var messages = Observed<any Message>(kuthuri.explorer.messages)
    @State private var over: Over?
    @State private var prompt: Prompt?
    @State private var shared: SharedItems?

    private var explorer: AppleExplorer { kuthuri.explorer }

    var body: some View {
        if let now = state.value {
            TabView(selection: Binding(get: { now.tab }, set: { explorer.open(tab: $0) })) {
                ForEach(tabs, id: \.1) { tab, label, symbol in
                    NavigationStack {
                        // All tabs show the same explorer, so only the one in sight has something to show.
                        if tab == now.tab { page(now) } else { Color.clear }
                    }
                    .tabItem { Label(label, systemImage: symbol) }
                    .tag(tab)
                }
            }
            .messages(messages)
            .sheet(item: $over, content: screen)
            .sheet(isPresented: Binding(get: { now.detailsOf != nil }, set: { if !$0 { explorer.showFile(file: nil) } })) {
                DetailsView(messages: messages)
            }
            .sheet(item: $shared) { ShareSheet(items: $0.items) }
            .onReceive(sharing.$value) { ready in
                guard let ready else { return }
                explorer.shared()
                shared = SharedItems(items: explorer.urls(shareable: ready))
            }
            .modifier(Prompts(prompt: $prompt))
        }
    }

    @ViewBuilder private func screen(_ over: Over) -> some View {
        switch over {
        case .vault: VaultView()
        case .backup: BackupsView()
        case .importing: ImportsView()
        case .sync: SyncView()
        case .storage: StatisticsScreen()
        case .appearance: AppearanceView()
        case .about: AboutView()
        }
    }

    private func page(_ now: ExplorerState) -> some View {
        content(now)
            .navigationTitle(title(now))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { bar(now) }
            .safeAreaInset(edge: .bottom) { if let carried = now.carried { carryBar(carried) } }
    }

    private var folder: Folder? { path.value?.last }

    private func isInFolder(_ now: ExplorerState) -> Bool { now.tab == .files && now.folderId != nil && !now.isFiltered }

    private func title(_ now: ExplorerState) -> String {
        if now.selection.size > 0 { return "\(now.selection.size) selected" }
        if isInFolder(now), let folder { return folder.name }
        return now.tab == .files ? "Kuthuri" : tabs.first { $0.0 == now.tab }?.1 ?? ""
    }

    @ViewBuilder private func content(_ now: ExplorerState) -> some View {
        if now.tab == .transfers {
            TransfersView()
        } else {
            VStack(spacing: 0) {
                if (now.tab == .files || now.tab == .photos) && now.selection.size == 0 && now.carried == nil { filters(now) }
                Files(state: now, listing: listing.value)
            }
            .searchable(text: Binding(
                get: { now.search ?? "" },
                set: { text in if text != now.search ?? "" { explorer.setSearch(text: text.isEmpty ? nil : text) } }
            ), prompt: "Search names and tags")
        }
    }

    private func filters(_ now: ExplorerState) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack {
                let conflicts = overview.value?.conflicts ?? 0
                // Kept while selected, so that the filter can be switched off after the last conflict is settled.
                if now.tab == .files && (conflicts > 0 || now.conflictsOnly) {
                    Chip(label: "Needs a choice", isOn: now.conflictsOnly) { explorer.setConflictsOnly(only: !now.conflictsOnly) }
                }
                ForEach(now.tab == .photos ? Array(FileCategory.choices.prefix(2)) : FileCategory.choices, id: \.1) { category, label in
                    let isOn = now.category == category
                    Chip(label: label, isOn: isOn) { explorer.setCategory(category: isOn ? nil : category) }
                }
                if now.tab == .files {
                    ForEach(tags.value ?? []) { tag in
                        let isOn = explorer.isChosen(tag: tag)
                        Chip(label: "#\(tag.name)", isOn: isOn) { explorer.chooseTag(tag: isOn ? nil : tag) }
                    }
                }
            }
            .padding(.horizontal)
            .padding(.vertical, 8)
        }
    }

    private func carryBar(_ carried: Carried) -> some View {
        HStack {
            Button("Cancel") { explorer.dropCarried() }
            Spacer()
            Button(carried.isCopy ? "Copy here" : "Move here") { explorer.putDown() }.buttonStyle(.borderedProminent)
        }
        .padding()
        .background(.bar)
    }

    @ToolbarContentBuilder private func bar(_ now: ExplorerState) -> some ToolbarContent {
        ToolbarItemGroup(placement: .navigationBarLeading) {
            if now.selection.size > 0 {
                Button("Done") { explorer.clearSelection() }
            } else if isInFolder(now) {
                Button("Back", systemImage: "chevron.backward") { explorer.openParent() }
            }
        }
        ToolbarItemGroup(placement: .navigationBarTrailing) {
            if now.selection.size > 0 {
                selectionButtons(now)
            } else if now.tab == .trash {
                Button("Empty trash") { prompt = .emptyTrash }
            } else if now.tab == .transfers {
                Button("Clear finished") { explorer.clearFinished() }
            } else {
                if now.tab == .files && now.carried == nil && !now.isFiltered {
                    AddMenu(newFolder: { prompt = .newFolder }) { files, areCopies in explorer.addFiles(files: files, areCopies: areCopies) }
                } else if now.tab == .files && now.carried != nil {
                    Button("New folder", systemImage: "folder.badge.plus") { prompt = .newFolder }
                }
                mainMenu(now)
            }
        }
    }

    @ViewBuilder private func selectionButtons(_ now: ExplorerState) -> some View {
        if now.tab == .trash {
            Button("Restore") { explorer.restoreSelected() }
            Button("Delete forever", systemImage: "trash", role: .destructive) { prompt = .deleteSelected }
        } else {
            Button("Move to trash", systemImage: "trash") { explorer.trashSelected() }
            Menu {
                Button("Move", systemImage: "folder") { explorer.pickUpSelected(isCopy: false) }
                if now.selection.size == 1 { Button("Rename", systemImage: "pencil") { prompt = .rename } }
                // Folders cannot be copied, tagged or marked as favorites.
                if !explorer.hasSelectedFolders {
                    Button("Share", systemImage: "square.and.arrow.up") { explorer.shareSelected() }
                    Button("Copy", systemImage: "doc.on.doc") { explorer.pickUpSelected(isCopy: true) }
                    Button("Add tag", systemImage: "tag") { prompt = .tag }
                    let areFavorites = explorer.areSelectedFavorites
                    Button(areFavorites ? "Remove favorite" : "Favorite", systemImage: areFavorites ? "star.slash" : "star") {
                        explorer.favoriteSelected(favorite: !areFavorites)
                    }
                }
            } label: { Label("More options", systemImage: "ellipsis.circle") }
        }
    }

    private func mainMenu(_ now: ExplorerState) -> some View {
        Menu {
            // The timeline has an order and a layout of its own.
            if now.tab != .photos {
                Button(now.grid ? "List view" : "Grid view", systemImage: now.grid ? "list.bullet" : "square.grid.2x2") {
                    explorer.setGrid(grid: !now.grid)
                }
                Picker("Sort", selection: Binding(get: { now.sort }, set: { explorer.setSort(sort: $0) })) {
                    Text("Sort by name").tag(FileSort.name)
                    Text("Sort by newest").tag(FileSort.added)
                    Text("Sort by largest").tag(FileSort.size)
                }
                Divider()
            }
            Button("Vault", systemImage: "lock") { over = .vault }
            Button("Backup", systemImage: "arrow.clockwise.icloud") { over = .backup }
            Button("Import", systemImage: "square.and.arrow.down") { over = .importing }
            Divider()
            Button("Devices and sync", systemImage: "arrow.triangle.2.circlepath") { over = .sync }
            Button("Storage", systemImage: "chart.bar") { over = .storage }
            Button("Appearance", systemImage: "paintbrush") { over = .appearance }
            Button("About", systemImage: "info.circle") { over = .about }
            Button("Sign out", systemImage: "rectangle.portrait.and.arrow.right") { prompt = .signOut }
        } label: { Label("More options", systemImage: "ellipsis.circle") }
    }
}

private struct Prompts: ViewModifier {
    @Binding var prompt: Prompt?

    private func shows(_ one: Prompt) -> Binding<Bool> {
        Binding(get: { prompt == one }, set: { if !$0 && prompt == one { prompt = nil } })
    }

    func body(content: Content) -> some View {
        content
            .askForName("New folder", isShown: shows(.newFolder)) { kuthuri.explorer.createFolder(name: $0) }
            .askForName("Rename", isShown: shows(.rename), initial: kuthuri.explorer.selectedName ?? "") {
                kuthuri.explorer.renameSelected(name: $0)
            }
            .askForName("Add tag", isShown: shows(.tag)) { kuthuri.explorer.tagSelected(name: $0) }
            .confirm("Delete forever?", isShown: shows(.deleteSelected), action: "Delete forever", explanation: deleteExplanation) {
                kuthuri.explorer.deleteSelected()
            }
            .confirm("Delete forever?", isShown: shows(.emptyTrash), action: "Empty trash", explanation: deleteExplanation) {
                kuthuri.explorer.emptyTrash()
            }
            .confirm(
                "Sign out of Telegram?", isShown: shows(.signOut), action: "Sign out",
                explanation: "Your stored files stay in your Telegram account. So do folders, tags and favorites once they have synced."
            ) { kuthuri.explorer.signOut() }
    }
}

private let deleteExplanation =
    "This also deletes the content from your Telegram account, unless another file uses it. It cannot be undone."
