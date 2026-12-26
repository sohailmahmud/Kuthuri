import Shared
import SwiftUI

/// The two screens share one model, because an import is a backup that runs once.
@MainActor private var backups: AppleBackups { kuthuri.backups }

struct BackupsView: View {
    @StateObject private var profiles = Observed<[BackupView]>(backups.profiles)
    @StateObject private var draft = Observed<BackupProfile>(backups.draft)
    @State private var access = kuthuri.photos.access()
    @Environment(\.scenePhase) private var phase

    private var shown: [BackupView] { (profiles.value ?? []).filter { !$0.status.profile.isImport } }

    var body: some View {
        List {
            Section { summary }
            if shown.contains(where: { $0.status.profile.sources.contains { $0.kind == .photos } }) && access != .all { accessNotice }
            Section {
                ForEach(shown) { line($0) }
                Button("Add a backup", systemImage: "plus") { backups.create(name: "Photos") }
            } header: { if !shown.isEmpty { Text("Backups") } } footer: {
                Text("Deleting a file on this device never deletes its copy. Copies are not encrypted, and photos keep the place they were taken.\n\niOS decides when an app may work in the background, mostly at night while charging, and never after you close the app from the app switcher. \(firstBackup) This does not back up apps, messages or settings.")
            }
        }
        .navigationTitle("Backup")
        .navigationBarTitleDisplayMode(.inline)
        // Changed in Settings, perhaps.
        .onChange(of: phase) { _ in access = kuthuri.photos.access() }
        .sheet(isPresented: editing(draft, isImport: false)) { if let profile = draft.value { BackupEditor(first: profile) } }
    }

    /// See `ContinuedBackup`.
    private var firstBackup: String {
        if #available(iOS 26.0, *) {
            return "What you start with Back up now can go on after you leave the app, until iOS ends it. For the first backup of a large library, open the app again from time to time."
        }
        return "Keep the app open for the first backup of a large library."
    }

    private var active: [BackupView] { shown.filter { $0.status.profile.isEnabled } }

    /// The state first: is everything safe?
    private var summary: some View {
        let running = active.first { $0.activity == .running }
        let failed = active.reduce(0) { $0 + $1.status.failed }
        let stored = shown.reduce(0) { $0 + $1.status.stored }
        return VStack(spacing: 8) {
            Image(systemName: running != nil ? "arrow.clockwise.icloud" : active.isEmpty ? "icloud.slash" : failed > 0 ? "exclamationmark.icloud" : "checkmark.icloud")
                .font(.system(size: 46)).foregroundStyle(active.isEmpty ? AnyShapeStyle(.secondary) : AnyShapeStyle(.tint)).accessibilityHidden(true)
            Text(running?.inWords ?? (active.isEmpty ? "Backup is off" : failed > 0 ? "\(count(failed, "file")) could not be backed up" : active[0].inWords))
                .font(.title3.bold())
            if let done = running?.progress { Bar(done: done).padding(.vertical, 4) }
            Text(shown.isEmpty
                ? "New and changed photos and files are copied to your Telegram account on a schedule."
                : "\(count(stored, "file")) backed up")
                .font(.subheadline).foregroundStyle(.secondary)
            if !active.isEmpty {
                Button("Back up now") { active.forEach { backups.runNow(profile: $0.status.profile) } }
                    .buttonStyle(BigButton()).disabled(running != nil).padding(.top, 8)
            }
        }
        .multilineTextAlignment(.center)
        .frame(maxWidth: .infinity)
        .padding(.vertical, 10)
    }

    private var accessNotice: some View {
        Section {
            Problem(access == .selected
                ? "You gave access to some photos only, so only those are backed up."
                : "Kuthuri needs access to your photos and videos to back them up.")
            Button("Change access") { openSettings() }
        }
    }

    private func line(_ view: BackupView) -> some View {
        let profile = view.status.profile
        let isPhotos = profile.sources.contains { $0.kind == .photos }
        return NavigationLink { BackupPage(key: profile.key) } label: {
            LabeledContent { Text(profile.isEnabled ? "On" : "Off") } label: {
                SettingLabel(
                    profile.name, isPhotos ? "photo" : "folder", isPhotos ? .orange : .blue,
                    note: "\(profile.sources.map { $0.name }.joined(separator: ", ")) · \(often(profile.hours).lowercased())"
                )
            }
        }
    }
}

/// One backup: whether it runs, how it went, and its settings.
private struct BackupPage: View {
    let key: String
    @StateObject private var profiles = Observed<[BackupView]>(backups.profiles)
    @StateObject private var history = Observed<BackupHistory>(backups.history)
    @Environment(\.dismiss) private var dismiss

    private var view: BackupView? { profiles.value?.first { $0.status.profile.key == key } }

    var body: some View {
        List {
            if let view {
                let profile = view.status.profile
                Section {
                    Toggle("Back up", isOn: Binding(get: { profile.isEnabled }, set: { backups.setEnabled(profile: profile, enabled: $0) }))
                    LabeledContent("Status", value: view.inWords)
                    if let done = view.progress { Bar(done: done) }
                    LabeledContent("Backed up", value: count(view.status.stored, "file"))
                    if view.status.failed > 0 { Problem("\(count(view.status.failed, "file")) could not be backed up") }
                }
                Section {
                    if profile.isEnabled { Button("Back up now") { backups.runNow(profile: profile) }.disabled(view.activity == .running) }
                    Button("Edit") { backups.edit(profile: profile) }
                    Button("History") { backups.showRuns(profile: profile) }
                }
            }
        }
        .navigationTitle(view?.status.profile.name ?? "Backup")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: showingHistory(history)) { HistoryView() }
        // Deleted in the editor.
        .onChange(of: view == nil) { isGone in if isGone && profiles.value != nil { dismiss() } }
    }
}

private func often(_ hours: Int32) -> String {
    switch hours {
    case 1: return "Every hour"
    case 24: return "Every day"
    default: return "Every \(hours) hours"
    }
}

@MainActor private func editing(_ draft: Observed<BackupProfile>, isImport: Bool) -> Binding<Bool> {
    Binding(get: { draft.value.map { $0.isImport == isImport } ?? false }, set: { if !$0 { backups.closeEditor() } })
}

@MainActor private func showingHistory(_ history: Observed<BackupHistory>) -> Binding<Bool> {
    Binding(get: { history.value != nil }, set: { if !$0 { backups.showRuns(profile: nil) } })
}

@MainActor private func openSettings() {
    if let settings = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(settings) }
}

private let noAccess = "The app that has this does not give lasting access to it. Copy it to this device first."

private struct BackupEditor: View {
    let first: BackupProfile
    @StateObject private var draft = Observed<BackupProfile>(backups.draft)
    @StateObject private var profiles = Observed<[BackupView]>(backups.profiles)
    @StateObject private var albums = Observed<[Album]>(backups.albums)
    @State private var name = ""
    @State private var included = ""
    @State private var excluded = ""
    @State private var isDeleting = false
    @State private var isExplaining = false
    @State private var isChoosingFolder = false
    @State private var problem: String?

    var body: some View {
        NavigationStack {
            Form { if let now = draft.value { sections(now) } }
                .navigationTitle("Backup")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Cancel") { backups.closeEditor() } }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Save") { backups.save() }.disabled(name.isBlank || (draft.value?.sources.isEmpty ?? true))
                    }
                }
        }
        .interactiveDismissDisabled()
        .onAppear {
            name = first.name
            included = first.filter.include.joined(separator: "\n")
            excluded = first.filter.exclude.joined(separator: "\n")
        }
        .onChange(of: name) { backups.rename(name: $0) }
        .onChange(of: included) { backups.setIncluded(text: $0) }
        .onChange(of: excluded) { backups.setExcluded(text: $0) }
        .sheet(isPresented: Binding(get: { albums.value != nil }, set: { if !$0 { backups.setAlbums(chosen: nil) } })) {
            AlbumsView(albums: albums.value ?? [], chosen: chosenAlbums)
        }
        .alert("Access to your photos", isPresented: $isExplaining) {
            Button("Cancel", role: .cancel) {}
            Button("Next") { Task { await requestAccess() } }
        } message: {
            Text("Kuthuri reads the photos and videos in the albums you choose, including where they were taken, and sends copies to the private channel in your Telegram account. It does this on a schedule, also while the app is closed.\n\nThe copies are not encrypted, so Telegram can technically read them. Nobody else gets them. You can stop at any time by turning the backup off.")
        }
        .confirm(
            "Delete this backup?", isShown: $isDeleting, action: "Delete",
            explanation: "New files are no longer copied. Files already backed up stay in your library."
        ) { backups.delete(profile: draft.value ?? first) }
    }

    @ViewBuilder private func sections(_ now: BackupProfile) -> some View {
        Section { TextField("Name", text: $name) }
        Section {
            ForEach(now.sources) { source in
                HStack {
                    Text(source.name)
                    Spacer()
                    Button("Remove \(source.name)", systemImage: "xmark.circle.fill") { backups.removeSource(source: source) }
                        .labelStyle(.iconOnly)
                        .buttonStyle(.borderless)
                }
            }
            Button("Photo albums", systemImage: "photo.on.rectangle") {
                if kuthuri.photos.access() == .notAsked { isExplaining = true } else { chooseAlbums() }
            }
            Button("Folder", systemImage: "folder") { isChoosingFolder = true }
                .fileImporter(isPresented: $isChoosingFolder, allowedContentTypes: [.folder]) { result in
                    if case let .success(folder) = result { problem = backups.addFolder(folder: folder) ? nil : noAccess }
                }
            if let problem {
                Problem(problem)
                if kuthuri.photos.access() == .none { Button("Change access") { openSettings() } }
            }
        } header: { Text("What to back up") }
        Section {
            ForEach(FileCategory.choices, id: \.1) { category, label in
                let isOn = now.filter.categories.contains(category)
                Button { backups.toggleCategory(category: category) } label: {
                    HStack {
                        Text(label).foregroundStyle(Color.primary)
                        Spacer()
                        if isOn { Image(systemName: "checkmark") }
                    }
                }
                .accessibilityAddTraits(isOn ? .isSelected : [])
            }
        } header: { Text("Types") } footer: { Text("All types, unless you choose some.") }
        Section {
            TextField("Only files named", text: $included, axis: .vertical)
            TextField("Skip files and folders named", text: $excluded, axis: .vertical)
        } header: { Text("Names") } footer: {
            Text(verbatim: "First the files to include, then what to skip. One per line. * stands for any text, as in *.pdf. The pattern .* skips hidden files.")
        }
        .textInputAutocapitalization(.never)
        .autocorrectionDisabled()
        Section("When") {
            Picker("How often", selection: Binding(get: { now.hours }, set: { backups.setHours(hours: $0) })) {
                ForEach([1, 6, 24] as [Int32], id: \.self) { Text(often($0)).tag($0) }
            }
            Toggle("Only on Wi-Fi without a data limit", isOn: Binding(
                get: { now.unmeteredOnly }, set: { backups.setUnmeteredOnly(only: $0) }
            ))
            Toggle("Only while charging", isOn: Binding(get: { now.chargingOnly }, set: { backups.setChargingOnly(only: $0) }))
        }
        if (profiles.value ?? []).contains(where: { $0.status.profile.key == now.key }) {
            Section { Button("Delete", role: .destructive) { isDeleting = true } }
        }
    }

    private var chosenAlbums: Set<String> {
        Set((draft.value?.sources ?? []).filter { $0.kind == .photos }.map { $0.locator })
    }

    private func requestAccess() async {
        _ = try? await kuthuri.photos.requestAccess()
        chooseAlbums()
    }

    private func chooseAlbums() {
        let access = kuthuri.photos.access()
        problem = access == .none ? "Kuthuri needs access to your photos and videos to back them up." : nil
        if access == .all || access == .selected { backups.chooseAlbums() }
    }
}

private struct AlbumsView: View {
    let albums: [Album]
    @State var chosen: Set<String>

    var body: some View {
        NavigationStack {
            List {
                if albums.isEmpty { Text("No photos found") }
                ForEach(albums, id: \.id) { album in
                    Toggle("\(album.name) (\(album.count))", isOn: Binding(
                        get: { chosen.contains(album.id) },
                        set: { if $0 { chosen.insert(album.id) } else { chosen.remove(album.id) } }
                    ))
                }
            }
            .navigationTitle("Photo albums")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { backups.setAlbums(chosen: nil) } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("OK") { backups.setAlbums(chosen: Set(albums.filter { chosen.contains($0.id) })) }
                }
            }
        }
    }
}

private struct HistoryView: View {
    @StateObject private var history = Observed<BackupHistory>(backups.history)

    var body: some View {
        Page(title: "History") {
            List {
                if let now = history.value {
                    if !now.failed.isEmpty {
                        Section("Not backed up") {
                            ForEach(Array(now.failed.enumerated()), id: \.offset) { _, item in
                                VStack(alignment: .leading) {
                                    Text(item.name)
                                    Problem(item.error).font(.footnote)
                                }
                            }
                            Button("Try again") { backups.retryAllFailed(history: now) }
                        }
                    }
                    Section {
                        if now.runs.isEmpty { Text("Has not run yet") }
                        ForEach(Array(now.runs.enumerated()), id: \.offset) { _, run in
                            VStack(alignment: .leading) {
                                Text(run.startedAt.asTime)
                                Note(describe(run))
                            }
                        }
                    }
                }
            }
        }
    }

    private func describe(_ run: BackupRun) -> String {
        var result = "Nothing new"
        if run.total > 0 || run.outcome != .completed {
            result = "\(run.done) of \(count(run.total, "file")), \(run.bytes.asSize)"
            if run.failed > 0 { result += ". \(run.failed) failed." }
        }
        return [result, run.outcome == .stopped ? "Interrupted" : nil, run.message].compactMap { $0 }.joined(separator: "\n")
    }
}

struct ImportsView: View {
    @StateObject private var profiles = Observed<[BackupView]>(backups.profiles)
    @StateObject private var history = Observed<BackupHistory>(backups.history)
    var body: some View {
        List {
            Section {
                NavigationLink {
                    Guide(title: "Google Photos", text: "Ask for your photos at takeout.google.com, download the ZIP files to this device, and choose all of them together. Albums become folders, and photos get the date they were taken. Descriptions, people and places that Google keeps in separate files are not imported.", offersFolder: false)
                } label: { SettingLabel("From Google Photos", "photo.on.rectangle", .orange, note: "All ZIP files from Google Takeout") }
                NavigationLink {
                    Guide(title: "Telegram chat", text: "Export the chat with Telegram Desktop in JSON format, with files included, and choose its folder or a ZIP of it. Each chat becomes a folder.", offersFolder: true)
                } label: { SettingLabel("From a Telegram chat", "bubble.left", .blue, note: "An export made with Telegram Desktop") }
                NavigationLink {
                    Guide(title: "ZIP files or a folder", text: "Copies everything in a ZIP file or folder into Imports, once. Folders, names and dates are kept.", offersFolder: true)
                } label: { SettingLabel("ZIP files or a folder", "doc.zipper", .gray, note: "Keeps folders, names and dates") }
            } footer: { Text("Imported files appear in Files, in the folder Imports.") }
            ForEach((profiles.value ?? []).filter { $0.status.profile.isImport }) { card($0) }
        }
        .navigationTitle("Import")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: showingHistory(history)) { HistoryView() }
    }

    private func card(_ view: BackupView) -> some View {
        let profile = view.status.profile
        return Section {
            VStack(alignment: .leading, spacing: 4) {
                Text(profile.name).font(.headline)
                Text(view.inWords)
                if let done = view.progress { Bar(done: done) }
                Text("\(count(view.status.stored, "file")) imported")
                if view.status.failed > 0 { Problem("\(count(view.status.failed, "file")) could not be imported") }
            }
            if view.activity != nil && profile.isEnabled {
                Button("Stop") { backups.setEnabled(profile: profile, enabled: false) }
            } else {
                Button("Import again") { backups.setEnabled(profile: profile, enabled: true) }
                Button("Remove from this list") { backups.delete(profile: profile) }
            }
            Button("History") { backups.showRuns(profile: profile) }
        }
    }
}

/// Says where the files come from, and lets the user choose them.
private struct Guide: View {
    let title: String
    let text: String
    let offersFolder: Bool
    @StateObject private var draft = Observed<BackupProfile>(backups.draft)
    @State private var isChoosingZips = false
    @State private var isChoosingFolder = false
    @State private var problem: String?
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        List {
            Section { Text(text) }
            Section {
                Button("Choose ZIP files", systemImage: "doc.zipper") { isChoosingZips = true }
                    .fileImporter(isPresented: $isChoosingZips, allowedContentTypes: [.zip], allowsMultipleSelection: true) { result in
                        if case let .success(files) = result, !files.isEmpty { problem = backups.importZips(files: files) ? nil : noAccess }
                    }
                if offersFolder {
                    Button("Choose folder", systemImage: "folder") { isChoosingFolder = true }
                        .fileImporter(isPresented: $isChoosingFolder, allowedContentTypes: [.folder]) { result in
                            if case let .success(folder) = result { problem = backups.importFolder(folder: folder) ? nil : noAccess }
                        }
                }
                if let problem { Problem(problem) }
            }
        }
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: editing(draft, isImport: true)) { if let profile = draft.value { NewImport(first: profile) { dismiss() } } }
    }
}

private struct NewImport: View {
    let first: BackupProfile
    let onStarted: () -> Void
    @State private var name = ""
    @State private var unmeteredOnly = true

    var body: some View {
        NavigationStack {
            Form {
                Section { TextField("Name", text: $name) } footer: {
                    Text("Files go to Imports / \(name.trimmingCharacters(in: .whitespaces)).")
                }
                Section { Toggle("Only on Wi-Fi without a data limit", isOn: $unmeteredOnly) } footer: {
                    Text("Keep the ZIP files or folder until the import has finished. Nothing in them is changed.")
                }
            }
            .navigationTitle("Import")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { backups.closeEditor() } }
                ToolbarItem(placement: .confirmationAction) { 
                    Button("Start import") {
                        backups.save()
                        onStarted()
                    }
                    .disabled(name.isBlank)
                }
            }
        }
        .interactiveDismissDisabled()
        .onAppear {
            name = first.name
            unmeteredOnly = first.unmeteredOnly
        }
        .onChange(of: name) { backups.renameImport(name: $0) }
        .onChange(of: unmeteredOnly) { backups.setUnmeteredOnly(only: $0) }
    }
}

private extension String {
    var isBlank: Bool { trimmingCharacters(in: .whitespaces).isEmpty }
}
