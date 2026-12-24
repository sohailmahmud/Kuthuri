import Shared
import SwiftUI

/// Gives [content] what is in one place, also while another is in sight, so that going back shows it at once.
struct Listed<Content: View>: View {
    let area: Area
    let place: Place?
    @ObservedObject var router: Router
    @ViewBuilder let content: (Listing?, ExplorerState) -> Content
    @StateObject private var listing = Observed<Listing>(kuthuri.explorer.listing)
    @StateObject private var state = Observed<ExplorerState>(kuthuri.explorer.state)
    @State private var shown: Listing?

    var body: some View {
        Group { if let now = state.value { content(shown, now) } }
            .onReceive(listing.$value) { new in
                if let new, router.isInSight(area, place), kuthuri.explorer.isCurrent(listing: new) { shown = new }
            }
    }
}

/// What touching files and folders does, wherever they are shown.
@MainActor
struct Touch {
    let router: Router
    let isInTrash: Bool
    /// A line is only drawn again if something it was given has changed, and the router is always the same.
    let isSelecting: Bool
    private let state: ExplorerState?

    init(router: Router, state: ExplorerState? = nil, isInTrash: Bool = false) {
        self.router = router
        self.isInTrash = isInTrash
        self.state = state
        isSelecting = router.isSelecting
    }

    private var explorer: AppleExplorer { kuthuri.explorer }

    func tap(_ file: FileEntry) {
        if router.isSelecting { return explorer.toggleFile(file: file) }
        // Files in the trash are not opened.
        if isInTrash { return }
        let category = FileCategory.companion.of(mimeType: file.version.mimeType)
        if (category == .image || category == .video) && !file.hasConflict { router.viewed = file } else { explorer.showFile(file: file) }
    }

    func tap(_ folder: Folder) {
        if router.isSelecting { explorer.toggleFolder(folder: folder) } else if !isInTrash { router.open(folder) }
    }

    @ViewBuilder func menu(_ file: FileEntry) -> some View {
        if isInTrash {
            Button("Restore", systemImage: "arrow.uturn.backward") { explorer.restoreFile(file: file) }
        } else {
            Button("Details", systemImage: "info.circle") { explorer.showFile(file: file) }
            if file.isAvailable { Button("Share", systemImage: "square.and.arrow.up") { explorer.shareFile(file: file) } }
            Button(file.isFavorite ? "Remove favorite" : "Favorite", systemImage: file.isFavorite ? "star.slash" : "star") {
                explorer.setFavorite(file: file, favorite: !file.isFavorite)
            }
            Button("Rename", systemImage: "pencil") { router.prompt = .renameFile(file) }
        }
        select { explorer.toggleFile(file: file) }
        if !isInTrash {
            Divider()
            Button("Move to trash", systemImage: "trash", role: .destructive) { explorer.trashFile(file: file) }
        }
    }

    @ViewBuilder func menu(_ folder: Folder) -> some View {
        if isInTrash {
            Button("Restore", systemImage: "arrow.uturn.backward") { explorer.restoreFolder(folder: folder) }
        } else {
            Button("Rename", systemImage: "pencil") { router.prompt = .renameFolder(folder) }
        }
        select { explorer.toggleFolder(folder: folder) }
        if !isInTrash {
            Divider()
            Button("Move to trash", systemImage: "trash", role: .destructive) { explorer.trashFolder(folder: folder) }
        }
    }

    @ViewBuilder private func select(_ toggle: @escaping () -> Void) -> some View {
        if !router.isSelecting {
            Button("Select", systemImage: "checkmark.circle") {
                router.isSelecting = true
                toggle()
            }
        }
    }
}

struct FolderLine: View {
    let folder: Folder
    let touch: Touch
    @StateObject private var counts = Observed<LibraryCounts>(kuthuri.explorer.counts)

    var body: some View {
        let isSelected = kuthuri.explorer.isSelected(folder: folder)
        Button { touch.tap(folder) } label: {
            HStack(spacing: 12) {
                if touch.isSelecting { Mark(isSelected: isSelected) }
                Image(systemName: "folder.fill").font(.title2).foregroundStyle(.tint).frame(width: 44, height: 44)
                VStack(alignment: .leading, spacing: 2) {
                    Text(folder.name).lineLimit(1)
                    if !touch.isInTrash && counts.value != nil { Note(count(kuthuri.explorer.filesIn(folder: folder), "file")) }
                }
                Spacer()
                if touch.isInTrash && !touch.isSelecting {
                    Button("Restore") { kuthuri.explorer.restoreFolder(folder: folder) }.buttonStyle(.borderless).foregroundStyle(Color.accentColor)
                } else if !touch.isSelecting {
                    Image(systemName: "chevron.forward").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary).accessibilityHidden(true)
                }
            }
            .contentShape(Rectangle())
        }
        .foregroundStyle(Color.primary)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .contextMenu { touch.menu(folder) }
    }
}

struct FileLine: View {
    let file: FileEntry
    let touch: Touch
    @ScaledMetric private var side = 44

    var body: some View {
        let isSelected = kuthuri.explorer.isSelected(file: file)
        Button { touch.tap(file) } label: {
            HStack(spacing: 12) {
                if touch.isSelecting { Mark(isSelected: isSelected) }
                FilePreview(version: file.version).frame(width: side, height: side).clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
                VStack(alignment: .leading, spacing: 2) {
                    Text(file.name).lineLimit(1).truncationMode(.middle)
                    FileNote(file: file)
                }
                Spacer()
                if touch.isInTrash && !touch.isSelecting {
                    Button("Restore") { kuthuri.explorer.restoreFile(file: file) }.buttonStyle(.borderless).foregroundStyle(Color.accentColor)
                } else if file.isFavorite {
                    Image(systemName: "star.fill").font(.footnote).foregroundStyle(.yellow).accessibilityLabel("Favorite")
                }
            }
            .contentShape(Rectangle())
        }
        .foregroundStyle(Color.primary)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .contextMenu { touch.menu(file) }
        .swipeActions {
            if !touch.isInTrash && !touch.isSelecting {
                Button("Move to trash", systemImage: "trash", role: .destructive) { kuthuri.explorer.trashFile(file: file) }
            }
        }
    }
}

private struct FileNote: View {
    let file: FileEntry

    var body: some View {
        if file.hasConflict { Problem("Needs a choice").font(.footnote) }
        else if file.isAvailable { Note(file.version.sizeBytes.asSize) }
        else { Problem("No longer in Telegram").font(.footnote) }
    }
}

/// Folders and files as pictures with their names below.
struct FileGrid: View {
    let listing: Listing
    let touch: Touch
    @ScaledMetric private var side = 104

    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: side), spacing: 14, alignment: .top)], spacing: 20) {
            ForEach(listing.folders) { folder in
                let isSelected = kuthuri.explorer.isSelected(folder: folder)
                cell(folder.name, isSelected: isSelected, action: { touch.tap(folder) }) {
                    Image(systemName: "folder.fill").font(.system(size: 46)).foregroundStyle(.tint)
                } note: { Note("Folder") }
                .contextMenu { touch.menu(folder) }
            }
            ForEach(listing.files) { file in
                let isSelected = kuthuri.explorer.isSelected(file: file)
                cell(file.name, isSelected: isSelected, action: { touch.tap(file) }) {
                    FilePreview(version: file.version, size: .largeTitle)
                } note: { FileNote(file: file) }
                .contextMenu { touch.menu(file) }
                .onAppear { if file.key == listing.files.last?.key { kuthuri.explorer.showMore() } }
            }
        }
    }

    private func cell(
        _ name: String, isSelected: Bool, action: @escaping () -> Void, @ViewBuilder picture: () -> some View, @ViewBuilder note: () -> some View
    ) -> some View {
        Button(action: action) {
            VStack(spacing: 2) {
                Tile(isSelecting: touch.isSelecting, isSelected: isSelected, radius: 18, content: picture).padding(.bottom, 5)
                Text(name).font(.footnote).lineLimit(2).truncationMode(.middle).multilineTextAlignment(.center)
                note()
            }
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }
}

/// Files by the month they were taken, in the order they come in, which is newest first.
struct Months {
    struct Month: Identifiable {
        /// Its first moment.
        let id: Date
        var files: [FileEntry]
    }

    private(set) var all: [Month] = []

    init(_ files: [FileEntry], calendar: Calendar = .current) {
        for file in files {
            let taken = file.shownOn
            let month = calendar.dateInterval(of: .month, for: taken)?.start ?? taken
            if all.last?.id == month { all[all.count - 1].files.append(file) } else { all.append(Month(id: month, files: [file])) }
        }
    }
}

/// Whether something is selected, while selecting.
struct Mark: View {
    let isSelected: Bool

    var body: some View {
        Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
            .symbolRenderingMode(.palette)
            .foregroundStyle(isSelected ? Color.onBrand : Color(.tertiaryLabel), Color.accentColor)
            .font(.title2)
            .accessibilityHidden(true)
    }
}

/// A square.
struct Tile<Content: View>: View {
    let isSelecting: Bool
    let isSelected: Bool
    var radius: CGFloat = 0
    @ViewBuilder let content: Content

    var body: some View {
        Color(.secondarySystemGroupedBackground)
            .aspectRatio(1, contentMode: .fit)
            .overlay { content }
            .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
            .contentShape(Rectangle())
            .overlay(alignment: .bottomTrailing) {
                if isSelecting {
                    Mark(isSelected: isSelected)
                        .background { Circle().fill(.black.opacity(isSelected ? 0 : 0.25)).padding(1) }
                        .padding(6)
                }
            }
            .opacity(isSelected ? 0.75 : 1)
    }
}

/// What can be done while selecting. The tabs make room for it.
struct SelectionBars: ViewModifier {
    @ObservedObject var router: Router
    let state: ExplorerState
    let listing: Listing?
    let isInTrash: Bool

    private var explorer: AppleExplorer { kuthuri.explorer }
    private var size: Int { Int(state.selection.size) }

    /// Only once everything has been loaded, or it would silently leave some out.
    private var canSelectAll: Bool { listing.map { !$0.files.isEmpty && $0.files.count < Int(state.limit) } ?? false }

    func body(content: Content) -> some View {
        content
            .toolbar(router.isSelecting ? .hidden : .automatic, for: .tabBar)
            .toolbar(router.isSelecting ? .visible : .automatic, for: .bottomBar)
            .navigationBarBackButtonHidden(router.isSelecting)
            .toolbar {
                if router.isSelecting {
                    ToolbarItem(placement: .navigationBarLeading) {
                        if canSelectAll, let files = listing?.files {
                            let all = files.allSatisfy { explorer.isSelected(file: $0) }
                            Button(all ? "Select none" : "Select all") { explorer.selectAll(files: files, selected: !all) }
                        }
                    }
                    ToolbarItem(placement: .navigationBarTrailing) { Button("Done") { router.endSelecting() }.fontWeight(.semibold) }
                    ToolbarItemGroup(placement: .bottomBar) { if isInTrash { trashActions } else { actions } }
                }
            }
    }

    @ViewBuilder private var trashActions: some View {
        Button("Restore") {
            explorer.restoreSelected()
            router.isSelecting = false
        }
        .disabled(size == 0)
        Spacer()
        Button("Delete forever", role: .destructive) { router.prompt = .deleteSelected }.tint(.red).disabled(size == 0)
    }

    @ViewBuilder private var actions: some View {
        // Folders cannot be copied, shared, tagged or marked as favorites.
        let onlyFiles = size > 0 && !explorer.hasSelectedFolders
        Button("Share", systemImage: "square.and.arrow.up") {
            explorer.shareSelected()
            router.isSelecting = false
        }
        .disabled(!onlyFiles)
        Spacer()
        Button("Move", systemImage: "folder") { router.sheet = .moving(isCopy: false) }.disabled(size == 0)
        Spacer()
        let areFavorites = onlyFiles && explorer.areSelectedFavorites
        Button(areFavorites ? "Remove favorite" : "Favorite", systemImage: areFavorites ? "star.slash" : "star") {
            explorer.favoriteSelected(favorite: !areFavorites)
            router.isSelecting = false
        }
        .disabled(!onlyFiles)
        Spacer()
        Menu {
            Button("Copy", systemImage: "doc.on.doc") { router.sheet = .moving(isCopy: true) }.disabled(!onlyFiles)
            Button("Add tag", systemImage: "tag") { router.prompt = .tag }.disabled(!onlyFiles)
            Button("Rename", systemImage: "pencil") { router.prompt = .rename }.disabled(size != 1)
        } label: { Label("More", systemImage: "ellipsis.circle") }
        .disabled(size == 0)
        Spacer()
        Button("Move to trash", systemImage: "trash") {
            explorer.trashSelected()
            router.isSelecting = false
        }
        .disabled(size == 0)
    }
}

extension View {
    func selectionBars(_ router: Router, _ state: ExplorerState, _ listing: Listing?, isInTrash: Bool = false) -> some View {
        modifier(SelectionBars(router: router, state: state, listing: listing, isInTrash: isInTrash))
    }
}
