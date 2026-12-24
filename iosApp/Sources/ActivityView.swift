import QuickLook
import Shared
import SwiftUI

/// What the app is sending and fetching, and what it did.
struct ActivityView: View {
    @StateObject private var jobs = Observed<[TransferJob]>(kuthuri.explorer.jobs)
    @StateObject private var backups = Observed<[BackupView]>(kuthuri.backups.profiles)
    @State private var opened: URL?

    private var explorer: AppleExplorer { kuthuri.explorer }
    private var working: [BackupView] { (backups.value ?? []).filter { $0.activity != nil && $0.status.profile.isEnabled } }

    var body: some View {
        let all = jobs.value ?? []
        let now = all.filter { $0.state == .queued || $0.state == .running }
        let failed = all.filter { $0.state == .failed }
        let done = all.filter { $0.state == .completed || $0.state == .cancelled }
        Page(title: "Activity") {
            Group {
                if all.isEmpty && working.isEmpty {
                    EmptyPage(title: "All quiet", text: "Uploads, downloads and backups appear here while they run.")
                } else {
                    List {
                        if !working.isEmpty {
                            Section { ForEach(working, content: backup) } footer: {
                                Text("Keep Kuthuri open until a first backup or an import has finished. iOS gives apps little time in the background.")
                            }
                        }
                        section("Now", now)
                        section("Failed", failed)
                        section("Done", done)
                    }
                }
            }
            .toolbar {
                ToolbarItem(placement: .navigationBarTrailing) { if !done.isEmpty { Button("Clear") { explorer.clearFinished() } } }
            }
            .quickLookPreview($opened)
        }
    }

    private func backup(_ view: BackupView) -> some View {
        NavigationLink { if view.status.profile.isImport { ImportsView() } else { BackupsView() } } label: {
            VStack(alignment: .leading, spacing: 6) {
                Text(view.status.profile.name).font(.headline)
                Text(view.inWords).font(.subheadline).foregroundStyle(.secondary)
                if let done = view.progress { Bar(done: done) }
            }
            .padding(.vertical, 4)
        }
    }

    @ViewBuilder private func section(_ title: String, _ jobs: [TransferJob]) -> some View {
        if !jobs.isEmpty { Section(title) { ForEach(jobs, content: row) } }
    }

    private func row(_ job: TransferJob) -> some View {
        // Its details are only readable in the vault.
        let isSealed = job.version.sealed != nil
        return HStack(spacing: 12) {
            Group {
                if isSealed { Image(systemName: "lock").foregroundStyle(.secondary) } else { FilePreview(version: job.version) }
            }
            .frame(width: 44, height: 44)
            .background(Color(.tertiarySystemFill))
            .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
            VStack(alignment: .leading, spacing: 3) {
                Text(isSealed ? "Vault file" : job.version.name).lineLimit(1).truncationMode(.middle)
                Text(describe(job)).font(.footnote).foregroundStyle(job.state == .failed ? Color.red : Color.secondary)
                if job.state == .running && job.version.sizeBytes > 0 { Bar(done: Double(job.bytesDone) / Double(job.version.sizeBytes)) }
            }
            Spacer()
            Group {
                switch job.state {
                case .queued, .running:
                    Button("Cancel", systemImage: "xmark") { explorer.cancelJob(job: job) }.labelStyle(.iconOnly).foregroundStyle(.secondary)
                        .frame(minWidth: 44, minHeight: 44)
                case .failed: Button("Try again") { explorer.retryJob(job: job) }
                case .completed where job.direction == .restore && !isSealed:
                    Button("Open") { opened = explorer.url(job: job) }
                    Button("Share or save", systemImage: "square.and.arrow.up") {
                        share([explorer.url(job: job)])
                    }
                    .labelStyle(.iconOnly)
                default: EmptyView()
                }
            }
            .buttonStyle(.borderless)
        }
    }

    private func describe(_ job: TransferJob) -> String {
        switch job.state {
        case .queued: return job.lastError.map { "Waiting to retry: \($0)" } ?? "Waiting"
        case .running:
            let verb = job.direction == .upload ? "Uploading" : "Downloading"
            return "\(verb) \(job.bytesDone.asSize) of \(job.version.sizeBytes.asSize)"
        case .failed: return job.lastError ?? "Failed"
        case .cancelled: return "Cancelled"
        default:
            switch job.outcome {
            case .some(.referenced): return "Added without uploading; same content was already stored"
            case .some(.alreadyStored): return "Already stored"
            case .some(.restored): return "Downloaded and checked"
            default: return "Uploaded"
            }
        }
    }
}

extension BackupView {
    /// From 0 to 1 while it is known.
    var progress: Double? {
        guard activity == .running, let run = status.lastRun, run.finishedAt == nil, run.total > 0 else { return nil }
        return Double(run.done + run.failed) / Double(run.total)
    }

    var inWords: String {
        let profile = status.profile
        guard profile.isEnabled else { return profile.isImport ? "Stopped" : "Off" }
        let run = status.lastRun
        switch activity {
        case .some(.running):
            if let run, run.finishedAt == nil, run.total > 0 {
                return "\(profile.isImport ? "Importing" : "Backing up") \((run.done + run.failed).formatted()) of \(run.total.formatted())"
            }
            return profile.isImport ? "Reading files" : "Looking for new files"
        case .some(.waiting): return profile.unmeteredOnly ? "Waiting for Wi-Fi" : "Waiting for a connection"
        default: break
        }
        if profile.isImport { return run?.message ?? (run?.outcome == .completed ? "Finished" : "Stopped") }
        guard let run else { return "Has not run yet" }
        return run.outcome == .completed ? "Last backup \((run.finishedAt ?? run.startedAt).asAge)" : "Interrupted. It continues by itself."
    }
}
