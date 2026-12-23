import Shared
import SwiftUI

enum Theme: String, CaseIterable {
    case system, light, dark

    static let key = "theme"

    var label: String {
        switch self {
        case .system: return "Same as the device"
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

struct AppearanceView: View {
    @AppStorage(Theme.key) private var theme = Theme.system
    /// The shared code reads this when the app starts.
    @AppStorage("startWithPhotos") private var startWithPhotos = false

    var body: some View {
        Page(title: "Appearance") {
            Form {
                Picker("Theme", selection: $theme) { ForEach(Theme.allCases, id: \.self) { Text($0.label) } }
                Picker("Start with", selection: $startWithPhotos) {
                    Text("Files").tag(false)
                    Text("Photos").tag(true)
                }
            }
        }
    }
}

/// Reachable without signing in, because problems and questions can come before that.
struct AboutView: View {
    private let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""

    var body: some View {
        Page(title: "About") {
            List {
                Section("Kuthuri \(version)") {
                    Text(disclosure)
                    Text("What you store depends on your Telegram account. If it is closed or restricted, or Telegram changes what it allows, you may lose access. Keep another copy of anything you cannot do without.")
                }
                NavigationLink("Privacy policy") { Document(title: "Privacy policy", name: "privacy-policy") }
                NavigationLink("Open source licenses") { Document(title: "Open source licenses", name: "licenses") }
                NavigationLink("Report a problem") { ReportView() }
            }
        }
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
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        Page(title: "Devices and sync") {
            List {
                if let now = overview.value {
                    Section {
                        Text(now.lastSyncedAt.map { "Last synced: \($0.asAge)" } ?? "Not synced yet")
                        if now.pendingChanges > 0 { Text("\(count(now.pendingChanges, "change")) waiting to be sent") }
                        if now.conflicts > 0 {
                            Button(now.conflicts == 1 ? "1 file needs you to choose a version" : "\(now.conflicts) files need you to choose a version") {
                                dismiss()
                                kuthuri.explorer.showConflicts()
                            }
                        }
                        Button("Sync now") {
                            dismiss()
                            kuthuri.explorer.syncNow()
                        }
                    }
                    Section("Devices") {
                        ForEach(Array(now.devices.enumerated()), id: \.offset) { _, device in
                            VStack(alignment: .leading) {
                                Text(device.name)
                                if device.isThisDevice {
                                    Note("This device")
                                } else if let seen = device.lastSeenAt {
                                    Note("Last change: \(seen.asAge)")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

struct StatisticsScreen: View {
    @StateObject private var view = Observed<StatisticsView>(kuthuri.statistics.view)
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        Page(title: "Storage") {
            List {
                if let now = view.value { sections(now.storage, now.local, now.backups) } else { ProgressView() }
            }
        }
    }

    @ViewBuilder private func sections(_ storage: StorageStatistics, _ local: LocalUsage, _ backups: [BackupStatus]) -> some View {
        Section {
            Line("Library", sum(Array(storage.byCategory.values)))
            ForEach(FileCategory.choices, id: \.1) { category, label in
                if let usage = storage.byCategory[category] { Line(label, usage) }
            }
            Line("Vault", storage.vault)
            Line("Trash", storage.trash)
            Line("Earlier versions", storage.oldVersions)
        } header: { Text("Your files") } footer: { Text("The size of the files themselves, wherever they are.") }
        Section {
            Line("Stored", storage.remote)
            Line("Not stored twice", storage.duplicates)
            Button("Check storage") {
                dismiss()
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

private struct Line: View {
    let label: String
    let usage: Usage

    init(_ label: String, _ usage: Usage) {
        self.label = label
        self.usage = usage
    }

    var body: some View { LabeledContent(label, value: "\(count(usage.count, "file")), \(usage.bytes.asSize)") }
}
