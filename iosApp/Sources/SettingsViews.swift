import Shared
import SwiftUI

enum Theme: String, CaseIterable {
    case system, light, dark

    static let key = "theme"

    var label: String {
        switch self {
        case .system: return "Automatic"
        case .light: return "Light"
        case .dark: return "Dark"
        }
    }

    var scheme: ColorScheme? {
        switch self {
        case .system: return nil
        case .light: return .light
        case .dark: return .dark
        }
    }
}

/// Everything about the account and the app, in one place.
struct SettingsView: View {
    @StateObject private var overview = Observed<SyncOverview>(kuthuri.explorer.overview)
    @StateObject private var backups = Observed<[BackupView]>(kuthuri.backups.profiles)
    @AppStorage(Theme.key) private var theme = Theme.system
    @State private var isSigningOut = false

    private var backupState: String {
        guard let all = backups.value?.filter({ !$0.status.profile.isImport }) else { return "" }
        return all.contains { $0.status.profile.isEnabled } ? "On" : "Off"
    }

    var body: some View {
        Page(title: "Settings") {
            List {
                Section {
                    HStack(spacing: 14) {
                        AppMark().frame(width: 52, height: 52)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Your Telegram account").font(.headline)
                            Note(overview.value?.lastSyncedAt.map { "Last synced \($0.asAge)" } ?? "Not synced yet")
                        }
                    }
                    .padding(.vertical, 4)
                }
                Section {
                    link("Backup", "arrow.clockwise.icloud", .brandLight, value: backupState) { BackupsView() }
                    link("Import", "square.and.arrow.down", .blue) { ImportsView() }
                    link("Storage", "chart.pie", .orange) { StatisticsScreen() }
                    link("Devices", "iphone", .gray, value: overview.value.map { $0.devices.count.formatted() }) { SyncView() }
                }
                Section {
                    link("Appearance", "circle.lefthalf.filled", .plum, value: theme.label) { AppearanceView() }
                    link("About and privacy", "info", .gray) { AboutView() }
                }
                Section { Button("Sign out", role: .destructive) { isSigningOut = true } } footer: {
                    Text("Your files stay in your Telegram account.")
                }
            }
        }
        .confirm(
            "Sign out of Telegram?", isShown: $isSigningOut, action: "Sign out",
            explanation: "Your stored files stay in your Telegram account. So do folders, tags and favorites once they have synced."
        ) {
            Router.shared.reset()
            kuthuri.explorer.signOut()
        }
    }

    private func link(
        _ title: String, _ symbol: String, _ color: Color, value: String? = nil, @ViewBuilder page: @escaping () -> some View
    ) -> some View {
        NavigationLink(destination: page) {
            LabeledContent { if let value { Text(value) } } label: { SettingLabel(title, symbol, color) }
        }
    }
}

extension Color {
    static let brandLight = Color(red: 0.106, green: 0.420, blue: 0.365)
    static let plum = Color(red: 0.541, green: 0.227, blue: 0.420)
}

/// The app's icon.
struct AppMark: View {
    var body: some View {
        Image("Mark").resizable().scaledToFit().background(Color.door).clipShape(RoundedRectangle(cornerRadius: 13, style: .continuous))
            .accessibilityHidden(true)
    }
}

struct AppearanceView: View {
    @AppStorage(Theme.key) private var theme = Theme.system
    /// The shared code reads this when the app starts.
    @AppStorage("startWithPhotos") private var startWithPhotos = false

    var body: some View {
        Form {
            Section {
                HStack(alignment: .top, spacing: 14) { ForEach(Theme.allCases, id: \.self, content: choice) }.padding(.vertical, 8)
            }
            Section {
                Picker("Open with", selection: $startWithPhotos) {
                    Text("Files").tag(false)
                    Text("Photos").tag(true)
                }
            } footer: { Text("Text size and contrast follow the settings of your device.") }
        }
        .navigationTitle("Appearance")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func choice(_ one: Theme) -> some View {
        Button { theme = one } label: {
            VStack(spacing: 8) {
                HStack(spacing: 0) {
                    if one != .dark { Color(white: 0.95) }
                    if one != .light { Color(white: 0.11) }
                }
                .frame(height: 110)
                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                .overlay {
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .strokeBorder(theme == one ? Color.accentColor : Color(.separator), lineWidth: theme == one ? 3 : 1)
                }
                Text(one.label).font(.subheadline)
            }
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(theme == one ? .isSelected : [])
    }
}

/// Reachable without signing in, because problems and questions can come before that.
struct AboutView: View {
    private let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""

    var body: some View {
        List {
            Section {
                VStack(spacing: 6) {
                    AppMark().frame(width: 92, height: 92).clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
                    Text("Kuthuri \(version)").font(.title2.bold())
                    Text("An independent app, not made by Telegram").font(.subheadline).foregroundStyle(.secondary)
                }
                .multilineTextAlignment(.center)
                .frame(maxWidth: .infinity)
                .listRowBackground(Color.clear)
            }
            Section("Where your files are") {
                Text(disclosure)
                Text("What you store depends on your Telegram account. If it is closed or restricted, or Telegram changes what it allows, you may lose access. Keep another copy of anything you cannot do without.")
            }
            NavigationLink("Privacy policy") { Document(title: "Privacy policy", name: "privacy-policy") }
            NavigationLink("Open source licenses") { Document(title: "Open source licenses", name: "licenses") }
            NavigationLink("Report a problem") { ReportView() }
        }
        .navigationTitle("About")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// One of the texts in docs/legal, which are built into the app. Only headings are marked up.
private struct Document: View {
    let title: String
    let name: String

    private var paragraphs: [String] {
        guard let file = Bundle.main.url(forResource: name, withExtension: "md"),
              let text = try? String(contentsOf: file, encoding: .utf8) else { return [] }
        return text.components(separatedBy: "\n\n")
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty && !$0.hasPrefix("# ") }
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 12) {
                ForEach(Array(paragraphs.enumerated()), id: \.offset) { _, paragraph in
                    if paragraph.hasPrefix("## ") {
                        Text(paragraph.dropFirst(3)).font(.headline).accessibilityAddTraits(.isHeader)
                    } else {
                        // Lines are wrapped in the file; only list entries begin new ones.
                        Text(paragraph.replacingOccurrences(of: "\n(?!- )\\s*", with: " ", options: .regularExpression))
                    }
                }
            }
            .padding()
        }
        .navigationTitle(title)
    }
}

private struct ReportView: View {
    @State private var report: String?

    var body: some View {
        List {
            Text("Kuthuri sends no reports by itself. If something went wrong, you can share the text below with the developer, at the address on the app's store page. It holds no names of files, folders or accounts. Read it first, and add what you were doing.")
            if let report {
                ShareLink("Share this text", item: report)
                Text(report).font(.caption.monospaced()).textSelection(.enabled)
            }
        }
        .navigationTitle("Report a problem")
        .task { report = try? await kuthuri.report() }
    }
}

struct SyncView: View {
    @StateObject private var overview = Observed<SyncOverview>(kuthuri.explorer.overview)

    var body: some View {
        List {
            if let now = overview.value {
                Section {
                    ForEach(Array(now.devices.enumerated()), id: \.offset) { _, device in
                        Label {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(device.name)
                                if device.isThisDevice {
                                    Note("This device")
                                } else if let seen = device.lastSeenAt {
                                    Note("Last change \(seen.asAge)")
                                }
                            }
                        } icon: { Image(systemName: "iphone").foregroundStyle(.tint) }
                    }
                }
                Section {
                    Text(now.lastSyncedAt.map { "Last synced \($0.asAge)" } ?? "Not synced yet")
                    if now.pendingChanges > 0 { Text("\(count(now.pendingChanges, "change")) waiting to be sent") }
                    if now.conflicts > 0 {
                        Button(now.conflicts == 1 ? "1 file needs you to choose a version" : "\(now.conflicts) files need you to choose a version") {
                            Router.shared.show(.conflicts)
                        }
                    }
                    Button("Sync now") {
                        kuthuri.explorer.syncNow()
                    }
                } footer: { Text("Folders, names, tags and favorites are the same on all your devices.") }
            }
        }
        .navigationTitle("Devices")
        .navigationBarTitleDisplayMode(.inline)
    }
}

struct StatisticsScreen: View {
    @StateObject private var view = Observed<StatisticsView>(kuthuri.statistics.view)

    var body: some View {
        List {
            if let now = view.value { sections(now.storage, now.local, now.backups) } else { ProgressView() }
        }
        .navigationTitle("Storage")
        .navigationBarTitleDisplayMode(.inline)
    }

    @ViewBuilder private func sections(_ storage: StorageStatistics, _ local: LocalUsage, _ backups: [BackupStatus]) -> some View {
        Section { Meter(total: storage.remote, parts: parts(storage)) } footer: { Text("The parts are the size of the files themselves, wherever they are.") }
        Section {
            Line("Stored", storage.remote)
            Line("Not stored twice", storage.duplicates)
            Button("Check storage") {
                kuthuri.explorer.checkStorage()
            }
        } header: { Text("In your Telegram account") } footer: {
            Text("An estimate from what this device knows. Identical content is stored once.")
        }
        Section {
            Line("Previews", local.previews)
            Line("Downloaded", local.downloads)
            Line("Waiting to be sent", local.waiting)
        } header: { Text("On this device") } footer: { Text("Clearing finished transfers removes downloaded files from here.") }
        Section {
            transfers("Last 30 days", storage.days, 30)
            transfers("Last year", storage.days, 365)
        } header: { Text("Transfers") } footer: { Text("Only from this device, counted since this version was installed.") }
        if !backups.isEmpty {
            Section("Backup") {
                ForEach(backups, id: \.profile.key) { backup in
                    VStack(alignment: .leading) {
                        Text(backup.profile.name)
                        Note("\(count(backup.stored, "file")) backed up")
                        if let run = backup.lastRun { Note("Last backup: \((run.finishedAt ?? run.startedAt).asAge)") }
                    }
                }
            }
        }
    }

    private func parts(_ storage: StorageStatistics) -> [Meter.Part] {
        let colors: [Color] = [.brandLight, .orange, .blue, .teal, .gray]
        let categories = zip(FileCategory.choices, colors).compactMap { choice, color in
            storage.byCategory[choice.0].map { Meter.Part(name: choice.1, usage: $0, color: color) }
        }
        return categories + [
            Meter.Part(name: "Vault", usage: storage.vault, color: .plum), Meter.Part(name: "Trash", usage: storage.trash, color: .red),
            Meter.Part(name: "Earlier versions", usage: storage.oldVersions, color: .secondary),
        ]
    }

    @ViewBuilder private func transfers(_ title: String, _ days: [TransferDay], _ length: Double) -> some View {
        let recent = days.filter { $0.day.toDate() > Date.now.addingTimeInterval(-length * 86_400) }
        Text(title).font(.subheadline.bold())
        Line("Uploaded", sum(recent.map { $0.uploaded }))
        Line("Downloaded", sum(recent.map { $0.downloaded }))
    }

    private func sum(_ all: [Usage]) -> Usage {
        Usage(count: all.reduce(0) { $0 + $1.count }, bytes: all.reduce(0) { $0 + $1.bytes })
    }
}

/// How much there is of what, as one bar and in words.
private struct Meter: View {
    struct Part: Identifiable {
        let name: String
        let usage: Usage
        let color: Color
        var id: String { name }
    }

    let total: Usage
    let parts: [Part]

    private var sum: Int64 { max(1, parts.reduce(0) { $0 + $1.usage.bytes }) }

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(total.bytes.asSize).font(.title.bold())
            Text("in your Telegram account, estimated").font(.subheadline).foregroundStyle(.secondary)
            GeometryReader { space in
                HStack(spacing: 2) {
                    ForEach(parts.filter { $0.usage.bytes > 0 }) { part in
                        part.color.frame(width: max(3, (space.size.width - 16) * CGFloat(part.usage.bytes) / CGFloat(sum)))
                    }
                    Spacer(minLength: 0)
                }
            }
            .frame(height: 24)
            .background(Color(.tertiarySystemFill))
            .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
            .padding(.top, 10)
            .accessibilityHidden(true)
        }
        .padding(.vertical, 6)
        ForEach(parts.filter { $0.usage.count > 0 }) { part in
            LabeledContent {
                Text("\(count(part.usage.count, "file")), \(part.usage.bytes.asSize)")
            } label: {
                HStack(spacing: 10) {
                    Circle().fill(part.color).frame(width: 10, height: 10).accessibilityHidden(true)
                    Text(part.name)
                }
            }
        }
    }
}

private struct Line: View {
    let label: String
    let usage: Usage

    init(_ label: String, _ usage: Usage) {
        self.label = label
        self.usage = usage
    }

    var body: some View { LabeledContent(label, value: "\(count(usage.count, "file")), \(usage.bytes.asSize)") }
}
