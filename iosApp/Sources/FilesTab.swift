import Shared
import SwiftUI

struct FilesTab: View {
    @ObservedObject var router: Router

    var body: some View {
        NavigationStack(path: $router.path) {
            FilesPage(router: router)
                .navigationDestination(for: Place.self) { PlacePage(area: .files, place: $0, router: router) }
        }
    }
}

/// The first page: places, folders, files that are in no folder, and tags.
private struct FilesPage: View {
    @ObservedObject var router: Router
    @StateObject private var counts = Observed<LibraryCounts>(kuthuri.explorer.counts)
    @StateObject private var overview = Observed<SyncOverview>(kuthuri.explorer.overview)
    @StateObject private var tags = Observed<[Tag]>(kuthuri.explorer.tags)
    @Environment(\.horizontalSizeClass) private var width

    private var touch: Touch { Touch(router: router, isInTrash: false) }

    var body: some View {
        Listed(area: .files, place: nil, router: router) { listing, state in
            List {
                // The sidebar has them on an iPad.
                if !router.isSelecting && width != .regular { places }
                if !router.isSelecting, let conflicts = overview.value?.conflicts, conflicts > 0 {
                    Section {
                        NavigationLink(value: Place.conflicts) {
                            Label {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text("Needs a choice")
                                    Note("\(count(conflicts, "file")) changed on two devices")
                                }
                            } icon: { Image(systemName: "exclamationmark.triangle").foregroundStyle(.orange) }
                        }
                    }
                }
                if let listing {
                    Section {
                        ForEach(listing.folders) { FolderLine(folder: $0, touch: touch) }
                        if listing.folders.isEmpty { Text("Folders you make appear here.").foregroundStyle(.secondary) }
                    } header: {
                        HeaderLine("Folders") {
                            if !router.isSelecting { Button("New folder") { router.prompt = .newFolder } }
                        }
                    }
                    if !listing.files.isEmpty {
                        Section {
                            ForEach(listing.files) { file in
                                FileLine(file: file, touch: touch)
                                    .onAppear { if file.key == listing.files.last?.key { kuthuri.explorer.showMore() } }
                            }
                        } header: { HeaderLine("Not in a folder") { EmptyView() } }
                    }
                }
                if !router.isSelecting && width != .regular, let tags = tags.value, !tags.isEmpty {
                    Section {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack { ForEach(tags) { tag in Chip(label: "#\(tag.name)", isOn: false) { router.path.append(.tag(tag)) } } }
                        }
                        .listRowInsets(EdgeInsets())
                        .listRowBackground(Color.clear)
                    } header: { HeaderLine("Tags") { EmptyView() } }
                }
            }
            .listStyle(.insetGrouped)
            .refreshable { kuthuri.explorer.syncNow() }
            .navigationTitle(router.isSelecting ? "\(state.selection.size) selected" : "Files")
            .navigationBarTitleDisplayMode(router.isSelecting ? .inline : .large)
            .toolbar {
                if !router.isSelecting {
                    ToolbarItemGroup(placement: .navigationBarTrailing) {
                        AddButton(router: router)
                        AccountButtons(router: router)
                    }
                }
            }
            .selectionBars(router, state, listing)
        }
    }

    private var places: some View {
        Section {
            place(.recent, nil)
            place(.favorites, counts.value?.favorites)
            place(.trash, counts.value?.trash)
        }
    }

    private func place(_ place: Place, _ number: Int32?) -> some View {
        NavigationLink(value: place) {
            LabeledContent {
                if let number, number > 0 { Text(number.formatted()) }
            } label: { Label(place.title, systemImage: place.symbol) }
        }
    }
}

/// A heading as large as in the system's own apps, with a button beside it.
struct HeaderLine<Action: View>: View {
    let title: String
    let action: Action

    init(_ title: String, @ViewBuilder action: () -> Action) {
        self.title = title
        self.action = action()
    }

    var body: some View {
        HStack(alignment: .firstTextBaseline) {
            Text(title).font(.title3.bold()).foregroundStyle(Color.primary).accessibilityAddTraits(.isHeader)
            Spacer()
            action.font(.body)
        }
        .textCase(nil)
        .padding(.horizontal, -12)
        .padding(.bottom, 4)
    }
}

/// Adds to the folder in sight.
struct AddButton: View {
    @ObservedObject var router: Router

    var body: some View {
        AddMenu(newFolder: { router.prompt = .newFolder }) { files, areCopies in kuthuri.explorer.addFiles(files: files, areCopies: areCopies) }
    }
}

/// What is in a folder, or in one of the other places.
struct PlacePage: View {
    let area: Area
    let place: Place
    @ObservedObject var router: Router

    private var isInTrash: Bool { place == .trash }
    private var isFolder: Bool { if case .folder = place { return true } else { return false } }
    private var touch: Touch { Touch(router: router, isInTrash: isInTrash) }

    var body: some View {
        Listed(area: area, place: place, router: router) { listing, state in
            Group {
                if let listing {
                    if listing.folders.isEmpty && listing.files.isEmpty { empty } else if state.grid && !isInTrash {
                        ScrollView { FileGrid(listing: listing, touch: touch).padding() }
                    } else {
                        list(listing)
                    }
                } else {
                    Color.clear
                }
            }
            .background(Color(.systemGroupedBackground))
            .navigationTitle(router.isSelecting ? "\(state.selection.size) selected" : place.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { if !router.isSelecting { bar(listing, state) } }
            .selectionBars(router, state, listing, isInTrash: isInTrash)
        }
    }

    private func list(_ listing: Listing) -> some View {
        List {
            Section {
                ForEach(listing.folders) { FolderLine(folder: $0, touch: touch) }
                ForEach(listing.files) { file in
                    FileLine(file: file, touch: touch)
                        .onAppear { if file.key == listing.files.last?.key { kuthuri.explorer.showMore() } }
                }
            } footer: {
                if isInTrash { Text("Files stay here until you delete them. Deleting one here also removes it from your Telegram account.") }
            }
        }
        .listStyle(.insetGrouped)
    }

    @ViewBuilder private var empty: some View {
        switch place {
        case .recent: EmptyPage(title: "Nothing new", text: "The files you added last appear here.")
        case .favorites: EmptyPage(title: "No favorites", text: "Touch and hold a file to mark it as a favorite.")
        case .trash: EmptyPage(title: "The trash is empty", text: "Files you delete wait here until you delete them for good.")
        case .conflicts: EmptyPage(title: "All settled", text: "No file is waiting for you to choose a version.")
        case .tag: EmptyPage(title: "No files", text: "No file has this tag.")
        case .folder: EmptyPage(title: "This folder is empty", text: "Add files, or move some here.") { AddButton(router: router).buttonStyle(BigButton()) }
        }
    }

    @ToolbarContentBuilder private func bar(_ listing: Listing?, _ state: ExplorerState) -> some ToolbarContent {
        ToolbarItemGroup(placement: .navigationBarTrailing) {
            if isInTrash {
                Button("Empty") { router.prompt = .emptyTrash }.disabled(listing.map { $0.files.isEmpty && $0.folders.isEmpty } ?? true)
            }
            if isFolder { AddButton(router: router) }
            Menu {
                Button("Select", systemImage: "checkmark.circle") { router.isSelecting = true }
                if isFolder { Button("New folder", systemImage: "folder.badge.plus") { router.prompt = .newFolder } }
                if !isInTrash {
                    Picker("View", selection: Binding(get: { state.grid }, set: { kuthuri.explorer.setGrid(grid: $0) })) {
                        Label("Grid", systemImage: "square.grid.2x2").tag(true)
                        Label("List", systemImage: "list.bullet").tag(false)
                    }
                    if place != .recent {
                        Picker("Sort", selection: Binding(get: { state.sort }, set: { kuthuri.explorer.setSort(sort: $0) })) {
                            Text("Sort by name").tag(FileSort.name)
                            Text("Sort by newest").tag(FileSort.added)
                            Text("Sort by largest").tag(FileSort.size)
                        }
                    }
                }
            } label: { Label("More", systemImage: "ellipsis.circle") }
        }
    }
}

struct SearchTab: View {
    @ObservedObject var router: Router
    @StateObject private var tags = Observed<[Tag]>(kuthuri.explorer.tags)

    private var touch: Touch { Touch(router: router, isInTrash: false) }

    var body: some View {
        NavigationStack(path: $router.searchPath) {
            Listed(area: .search, place: nil, router: router) { listing, state in
                Group { if router.isSearching { results(listing) } else { suggestions } }
                    .safeAreaInset(edge: .top, spacing: 0) { if router.isSearching { kinds } }
                    .background(Color(.systemGroupedBackground))
                    .navigationTitle(router.isSelecting ? "\(state.selection.size) selected" : "Search")
                    .selectionBars(router, state, listing)
            }
            .navigationDestination(for: Place.self) { PlacePage(area: .search, place: $0, router: router) }
            .searchable(text: $router.searchText, placement: .navigationBarDrawer(displayMode: .always), prompt: "Names and tags")
            .autocorrectionDisabled()
        }
    }

    private var kinds: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack {
                Chip(label: "All", isOn: router.category == nil) { router.category = nil }
                ForEach(FileCategory.choices, id: \.1) { category, label in
                    Chip(label: label, isOn: router.category == category) { router.category = category }
                }
            }
            .padding(.horizontal)
            .padding(.vertical, 8)
        }
        .background(Color(.systemGroupedBackground))
    }

    private var suggestions: some View {
        List {
            Section {
                ForEach(FileCategory.choices, id: \.1) { category, label in
                    Button { router.category = category } label: {
                        Label { Text(label).foregroundStyle(Color.primary) } icon: { Image(systemName: category.symbol) }
                    }
                }
            } header: { HeaderLine("Browse") { EmptyView() } }
            if let tags = tags.value, !tags.isEmpty {
                Section {
                    ForEach(tags) { tag in NavigationLink(value: Place.tag(tag)) { Label(tag.name, systemImage: "tag") } }
                } header: { HeaderLine("Tags") { EmptyView() } }
            }
            Section {} footer: { Text("Searches names and tags. Vault files never appear here.") }
        }
        .listStyle(.insetGrouped)
    }

    @ViewBuilder private func results(_ listing: Listing?) -> some View {
        if let listing {
            if listing.files.isEmpty && listing.folders.isEmpty {
                EmptyPage(title: "Nothing found", text: "Try another word, or part of one.")
            } else {
                List {
                    if !listing.folders.isEmpty {
                        Section { ForEach(listing.folders) { FolderLine(folder: $0, touch: touch) } } header: { HeaderLine("Folders") { EmptyView() } }
                    }
                    if !listing.files.isEmpty {
                        Section {
                            ForEach(listing.files) { file in
                                FileLine(file: file, touch: touch)
                                    .onAppear { if file.key == listing.files.last?.key { kuthuri.explorer.showMore() } }
                            }
                        } header: { HeaderLine("Files") { EmptyView() } }
                    }
                }
                .listStyle(.insetGrouped)
            }
        } else {
            Color.clear
        }
    }
}
