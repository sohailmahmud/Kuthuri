import Shared
import SwiftUI

/// Folders and files, as a list, a grid or a timeline.
struct Files: View {
    let state: ExplorerState
    let listing: Listing?

    private var explorer: AppleExplorer { kuthuri.explorer }
    private var isSelecting: Bool { state.selection.size > 0 }

    var body: some View {
        if let listing {
            if listing.folders.isEmpty && listing.files.isEmpty {
                EmptyMessage(text: emptyText)
            } else if state.tab == .photos {
                timeline(listing.files)
            } else if state.grid {
                grid(listing)
            } else {
                list(listing)
            }
        } else {
            Color.clear
        }
    }

    private var emptyText: String {
        if state.isFiltered { return "No files match." }
        switch state.tab {
        case .photos: return "Photos and videos you store appear here, by the month they were taken."
        case .favorites: return "Files you mark as favorites appear here."
        case .trash: return "The trash is empty."
        default: return "Nothing here yet. Add a file to upload it to your private channel."
        }
    }

    // What touching something does.

    private func tap(_ file: FileEntry) {
        // Files in the trash can only be selected.
        if isSelecting || state.tab == .trash { explorer.toggleFile(file: file) } else { explorer.showFile(file: file) }
    }

    private func tap(_ folder: Folder) {
        if isSelecting || state.tab == .trash { explorer.toggleFolder(folder: folder) } else { explorer.openFolder(folder: folder) }
    }

    private func menu(isSelected: Bool, toggle: @escaping () -> Void) -> some View {
        Button(isSelected ? "Deselect" : "Select", systemImage: isSelected ? "circle" : "checkmark.circle", action: toggle)
    }

    private func more(_ file: FileEntry, _ all: [FileEntry]) {
        if file.key == all.last?.key { explorer.showMore() }
    }

    private func list(_ listing: Listing) -> some View {
        List {
            ForEach(listing.folders) { folder in
                let isSelected = explorer.isSelected(folder: folder)
                Button { tap(folder) } label: {
                    HStack(spacing: 12) {
                        Image(systemName: "folder.fill").foregroundStyle(.tint).frame(width: 44, height: 44)
                        Text(folder.name).lineLimit(1)
                        Spacer()
                        if isSelected { Check() }
                    }
                }
                .foregroundStyle(Color.primary)
                .accessibilityAddTraits(isSelected ? .isSelected : [])
                .contextMenu { menu(isSelected: isSelected) { explorer.toggleFolder(folder: folder) } }
            }
            ForEach(listing.files) { file in
                let isSelected = explorer.isSelected(file: file)
                Button { tap(file) } label: {
                    HStack(spacing: 12) {
                        FilePreview(version: file.version).frame(width: 44, height: 44).clipShape(RoundedRectangle(cornerRadius: 8))
                        VStack(alignment: .leading) {
                            Text(file.name).lineLimit(1).truncationMode(.middle)
                            if file.hasConflict {
                                Problem("Needs a choice").font(.footnote)
                            } else if file.isAvailable {
                                Note(file.version.sizeBytes.asSize)
                            } else {
                                Problem("No longer in Telegram").font(.footnote)
                            }
                        }
                        Spacer()
                        if file.isFavorite { Image(systemName: "star.fill").foregroundStyle(.yellow).accessibilityLabel("Favorite") }
                        if isSelected { Check() }
                    }
                }
                .foregroundStyle(Color.primary)
                .accessibilityAddTraits(isSelected ? .isSelected : [])
                .contextMenu { menu(isSelected: isSelected) { explorer.toggleFile(file: file) } }
                .onAppear { more(file, listing.files) }
            }
        }
        .listStyle(.plain)
    }

    private func grid(_ listing: Listing) -> some View {
        ScrollView {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 110), spacing: 12)], spacing: 16) {
                ForEach(listing.folders) { folder in
                    let isSelected = explorer.isSelected(folder: folder)
                    Button { tap(folder) } label: {
                        VStack {
                            Tile(isSelected: isSelected) { Image(systemName: "folder.fill").font(.largeTitle).foregroundStyle(.tint) }
                            Text(folder.name).font(.footnote).lineLimit(1)
                        }
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(isSelected ? .isSelected : [])
                    .contextMenu { menu(isSelected: isSelected) { explorer.toggleFolder(folder: folder) } }
                }
                ForEach(listing.files) { file in
                    let isSelected = explorer.isSelected(file: file)
                    Button { tap(file) } label: {
                        VStack {
                            Tile(isSelected: isSelected) { FilePreview(version: file.version) }
                            Text(file.name).font(.footnote).lineLimit(1).truncationMode(.middle)
                        }
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(isSelected ? .isSelected : [])
                    .contextMenu { menu(isSelected: isSelected) { explorer.toggleFile(file: file) } }
                    .onAppear { more(file, listing.files) }
                }
            }
            .padding()
        }
    }

    private func timeline(_ files: [FileEntry]) -> some View {
        let months = Months(files)
        // The month at the end of what is loaded may go on, so selecting it could silently leave some out.
        let unfinished = files.count >= Int(state.limit) ? months.all.last?.id : nil
        return ScrollView {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 96), spacing: 2)], spacing: 2) {
                ForEach(months.all) { month in
                    Section {
                        ForEach(month.files) { photo in
                            let isSelected = explorer.isSelected(file: photo)
                            Button { tap(photo) } label: { Tile(isSelected: isSelected, radius: 0) { FilePreview(version: photo.version) } }
                                .buttonStyle(.plain)
                                .accessibilityLabel(photo.name)
                                .accessibilityAddTraits(isSelected ? .isSelected : [])
                                .contextMenu { menu(isSelected: isSelected) { explorer.toggleFile(file: photo) } }
                                .onAppear { more(photo, files) }
                        }
                    } header: {
                        HStack {
                            Text(month.id.formatted(.dateTime.month(.wide).year())).font(.headline).accessibilityAddTraits(.isHeader)
                            Spacer()
                            if month.id != unfinished {
                                let all = month.files.allSatisfy { explorer.isSelected(file: $0) }
                                Button(all ? "Deselect" : "Select") { explorer.selectAll(files: month.files, selected: !all) }
                                    .font(.subheadline)
                            }
                        }
                        .padding(.horizontal)
                        .padding(.top, 16)
                        .padding(.bottom, 6)
                    }
                }
            }
        }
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

private struct Check: View {
    var body: some View { Image(systemName: "checkmark.circle.fill").foregroundStyle(.tint) }
}

/// A square.
private struct Tile<Content: View>: View {
    let isSelected: Bool
    var radius: CGFloat = 10
    @ViewBuilder let content: Content

    var body: some View {
        Color(.secondarySystemBackground)
            .aspectRatio(1, contentMode: .fit)
            .overlay { content }
            .clipShape(RoundedRectangle(cornerRadius: radius))
            .contentShape(Rectangle())
            .overlay(alignment: .bottomTrailing) { if isSelected { Check().font(.title2).background(.background, in: Circle()).padding(6) } }
            .opacity(isSelected ? 0.7 : 1)
    }
}
