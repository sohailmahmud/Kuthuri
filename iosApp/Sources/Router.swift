import Shared
import SwiftUI

/// The places people go every day. Each has a tab, or a line in the sidebar.
enum Area: Hashable { case photos, files, vault, search }

/// What can be opened inside Files.
enum Place: Hashable {
    case recent, favorites, trash, conflicts
    case tag(Tag)
    case folder(Folder)

    var title: String {
        switch self {
        case .recent: return "Recents"
        case .favorites: return "Favorites"
        case .trash: return "Trash"
        case .conflicts: return "Needs a choice"
        case let .tag(tag): return "#\(tag.name)"
        case let .folder(folder): return folder.name
        }
    }

    var symbol: String {
        switch self {
        case .recent: return "clock"
        case .favorites: return "star"
        case .trash: return "trash"
        case .conflicts: return "exclamationmark.triangle"
        case .tag: return "tag"
        case .folder: return "folder"
        }
    }
}

/// Screens shown over the main ones.
enum Sheet: Identifiable {
    case activity, settings
    /// Choosing where the selected items go.
    case moving(isCopy: Bool)

    var id: String {
        switch self {
        case .activity: return "activity"
        case .settings: return "settings"
        case let .moving(isCopy): return "moving \(isCopy)"
        }
    }
}

enum Prompt: Equatable {
    case newFolder, rename, tag, deleteSelected, emptyTrash
    case renameFile(FileEntry)
    case renameFolder(Folder)
}

/// Where the user is. The shared code lists files for one place at a time, and this tells it which.
@MainActor
final class Router: ObservableObject {
    static let shared = Router()

    @Published var area: Area { didSet { if area != oldValue { arrived() } } }
    @Published var path: [Place] = [] { didSet { if path != oldValue { arrived() } } }
    /// Folders opened from search results.
    @Published var searchPath: [Place] = [] { didSet { if searchPath != oldValue { arrived() } } }
    @Published var searchText = "" { didSet { if searchText != oldValue { search() } } }
    @Published var category: FileCategory? { didSet { if category != oldValue { search() } } }
    @Published var sheet: Sheet?
    @Published var prompt: Prompt?
    @Published var isSelecting = false
    /// The photo or video shown full screen.
    @Published var viewed: FileEntry?

    private var explorer: AppleExplorer { kuthuri.explorer }

    private init() {
        area = UserDefaults.standard.bool(forKey: "startWithPhotos") ? .photos : .files
    }

    /// The place in sight, or nil for the first page of an area.
    var place: Place? {
        switch area {
        case .files: return path.last
        case .search: return searchPath.last
        default: return nil
        }
    }

    var isSearching: Bool { !searchText.trimmingCharacters(in: .whitespaces).isEmpty || category != nil }

    func isInSight(_ area: Area, _ place: Place?) -> Bool { self.area == area && self.place == place }

    /// Opens a place in Files from anywhere.
    func show(_ place: Place) {
        sheet = nil
        path = [place]
        area = .files
    }

    func open(_ folder: Folder) {
        if area == .search { searchPath.append(.folder(folder)) } else { path.append(.folder(folder)) }
    }

    func endSelecting() {
        explorer.clearSelection()
        isSelecting = false
    }

    func reset() {
        (sheet, prompt, viewed, isSelecting) = (nil, nil, nil, false)
        (path, searchPath, searchText, category) = ([], [], "", nil)
    }

    private func search() { if area == .search && searchPath.isEmpty { arrived() } }

    private func arrived() {
        isSelecting = false
        switch area {
        case .photos: explorer.open(tab: .photos)
        case .vault: explorer.clearSelection()
        case .files, .search:
            switch place {
            case .recent: explorer.open(tab: .recent)
            case .favorites: explorer.open(tab: .favorites)
            case .trash: explorer.open(tab: .trash)
            case .conflicts: explorer.showConflicts()
            case let .folder(folder): explorer.openFolder(folder: folder)
            case let .tag(tag):
                explorer.openFolder(folder: nil)
                explorer.chooseTag(tag: tag)
            case nil:
                explorer.openFolder(folder: nil)
                if area == .search {
                    explorer.setSearch(text: searchText.isEmpty ? nil : searchText)
                    explorer.setCategory(category: category)
                }
            }
        }
    }
}
