import Shared
import SwiftUI

/// The main screen: tabs on an iPhone, a sidebar on an iPad.
struct ExplorerView: View {
    @StateObject private var messages = Observed<any Message>(kuthuri.explorer.messages)
    @StateObject private var state = Observed<ExplorerState>(kuthuri.explorer.state)
    @StateObject private var sharing = Observed<Shareable>(kuthuri.explorer.sharing)
    @ObservedObject private var router = Router.shared
    @Environment(\.horizontalSizeClass) private var width

    private var explorer: AppleExplorer { kuthuri.explorer }

    /// The photo viewer shows a file's details itself.
    private var showsDetails: Binding<Bool> {
        Binding(get: { state.value?.detailsOf != nil && router.viewed == nil }, set: { if !$0 { explorer.showFile(file: nil) } })
    }

    var body: some View {
        Group { if width == .regular { Sidebar(router: router) } else { tabs } }
            .messages(messages)
            .sheet(item: $router.sheet) { sheet in
                switch sheet {
                case .activity: ActivityView().messages(messages)
                case .settings: SettingsView().messages(messages)
                case let .moving(isCopy):
                    MoveView(isCopy: isCopy, count: Int(state.value?.selection.size ?? 0), forSelection: true) { target in
                        explorer.putSelected(target: target, isCopy: isCopy)
                        router.isSelecting = false
                    }
                    .messages(messages)
                }
            }
            .sheet(isPresented: showsDetails) { DetailsView(messages: messages) }
            .fullScreenCover(item: $router.viewed) { PhotoViewer(first: $0, messages: messages) }
            .modifier(Prompts(router: router))
            .onReceive(sharing.$value) { ready in
                guard let ready else { return }
                explorer.shared()
                share(explorer.urls(shareable: ready))
            }
    }

    @ViewBuilder private var tabs: some View {
        if #available(iOS 18, *) {
            TabView(selection: $router.area) {
                Tab("Photos", systemImage: "photo.on.rectangle", value: Area.photos) { PhotosTab(router: router) }
                Tab("Files", systemImage: "folder", value: Area.files) { FilesTab(router: router) }
                Tab("Vault", systemImage: "lock", value: Area.vault) { VaultView() }
                Tab("Search", systemImage: "magnifyingglass", value: Area.search, role: .search) { SearchTab(router: router) }
            }
        } else {
            TabView(selection: $router.area) {
                PhotosTab(router: router).tabItem { Label("Photos", systemImage: "photo.on.rectangle") }.tag(Area.photos)
                FilesTab(router: router).tabItem { Label("Files", systemImage: "folder") }.tag(Area.files)
                VaultView().tabItem { Label("Vault", systemImage: "lock") }.tag(Area.vault)
                SearchTab(router: router).tabItem { Label("Search", systemImage: "magnifyingglass") }.tag(Area.search)
            }
        }
    }
}

private struct Sidebar: View {
    private enum Line: Hashable {
        case area(Area)
        case place(Place)
    }

    @ObservedObject var router: Router
    @StateObject private var folders = Observed<[Folder]>(kuthuri.explorer.allFolders)
    @StateObject private var tags = Observed<[Tag]>(kuthuri.explorer.tags)

    private var chosen: Line {
        if router.area == .files, let place = router.path.first { return .place(place) }
        return .area(router.area)
    }

    private func choose(_ line: Line) {
        switch line {
        case let .area(area):
            if area == .files { router.path = [] }
            router.area = area
        case let .place(place): router.show(place)
        }
    }

    var body: some View {
        NavigationSplitView {
            // Not a list with a selection: changing that empties the path of the stack beside it.
            List {
                line("Photos", "photo.on.rectangle", .area(.photos))
                line("Vault", "lock", .area(.vault))
                line("Search", "magnifyingglass", .area(.search))
                Section("Files") {
                    line("All files", "tray.full", .area(.files))
                    ForEach([Place.recent, .favorites, .trash], id: \.self, content: line)
                }
                let top = (folders.value ?? []).filter { $0.parentId == nil }
                if !top.isEmpty { Section("Folders") { ForEach(top.map(Place.folder), id: \.self, content: line) } }
                if let tags = tags.value, !tags.isEmpty { Section("Tags") { ForEach(tags.map(Place.tag), id: \.self, content: line) } }
            }
            .listStyle(.sidebar)
            .navigationTitle("Kuthuri")
        } detail: {
            switch router.area {
            case .photos: PhotosTab(router: router)
            case .files: FilesTab(router: router)
            case .vault: VaultView()
            case .search: SearchTab(router: router)
            }
        }
    }

    private func line(_ place: Place) -> some View { line(place.title, place.symbol, .place(place)) }

    private func line(_ title: String, _ symbol: String, _ line: Line) -> some View {
        let isOn = chosen == line
        return Button { choose(line) } label: {
            Label {
                Text(title).foregroundStyle(isOn ? Color.onBrand : Color.primary)
            } icon: {
                Image(systemName: symbol).foregroundStyle(isOn ? Color.onBrand : Color.accentColor)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
        }
        .listRowBackground(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(isOn ? Color.accentColor : Color.clear).padding(.horizontal, 8))
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }
}

/// In every tab, because both concern the whole app.
struct AccountButtons: View {
    @ObservedObject var router: Router
    @StateObject private var jobs = Observed<[TransferJob]>(kuthuri.explorer.jobs)
    @StateObject private var backups = Observed<[BackupView]>(kuthuri.backups.profiles)

    private var isBusy: Bool {
        (jobs.value ?? []).contains { $0.state == .queued || $0.state == .running } || (backups.value ?? []).contains { $0.activity == .running }
    }

    private var hasFailed: Bool { (jobs.value ?? []).contains { $0.state == .failed } }

    var body: some View {
        Button { router.sheet = .activity } label: {
            Label("Activity", systemImage: hasFailed ? "exclamationmark.icloud" : isBusy ? "arrow.clockwise.icloud" : "checkmark.icloud")
        }
        .accessibilityValue(hasFailed ? "Something failed" : isBusy ? "Transferring" : "Up to date")
        Button("Settings", systemImage: "person.crop.circle") { router.sheet = .settings }
    }
}

private struct Prompts: ViewModifier {
    @ObservedObject var router: Router

    private func shows(_ matches: @escaping (Prompt) -> Bool) -> Binding<Bool> {
        Binding(get: { router.prompt.map(matches) ?? false }, set: { if !$0, router.prompt.map(matches) ?? false { router.prompt = nil } })
    }

    private var isRenaming: Binding<Bool> {
        shows {
            switch $0 {
            case .rename, .renameFile, .renameFolder: return true
            default: return false
            }
        }
    }

    private var oldName: String {
        switch router.prompt {
        case let .renameFile(file): return file.name
        case let .renameFolder(folder): return folder.name
        default: return kuthuri.explorer.selectedName ?? ""
        }
    }

    func body(content: Content) -> some View {
        // Read now: the prompt is gone by the time its answer comes.
        let prompt = router.prompt
        return content
            .askForName("New folder", isShown: shows { $0 == .newFolder }) { kuthuri.explorer.createFolder(name: $0) }
            .askForName("Rename", isShown: isRenaming, initial: oldName) { name in
                switch prompt {
                case let .renameFile(file): kuthuri.explorer.rename(file: file, name: name)
                case let .renameFolder(folder): kuthuri.explorer.renameFolder(folder: folder, name: name)
                default:
                    kuthuri.explorer.renameSelected(name: name)
                    router.isSelecting = false
                }
            }
            .askForName("Add tag", isShown: shows { $0 == .tag }) {
                kuthuri.explorer.tagSelected(name: $0)
                router.isSelecting = false
            }
            .confirm("Delete forever?", isShown: shows { $0 == .deleteSelected }, action: "Delete forever", explanation: deleteExplanation) {
                kuthuri.explorer.deleteSelected()
                router.isSelecting = false
            }
            .confirm("Delete forever?", isShown: shows { $0 == .emptyTrash }, action: "Empty trash", explanation: deleteExplanation) {
                kuthuri.explorer.emptyTrash()
            }
    }
}

private let deleteExplanation =
    "This also deletes the content from your Telegram account, unless another file uses it. It cannot be undone."
