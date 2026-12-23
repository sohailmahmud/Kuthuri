import QuickLook
import Shared
import SwiftUI

struct TransfersView: View {
    @StateObject private var jobs = Observed<[TransferJob]>(kuthuri.explorer.jobs)
    @State private var opened: URL?
    @State private var shared: SharedItems?

    private var explorer: AppleExplorer { kuthuri.explorer }

    var body: some View {
        if let all = jobs.value {
            if all.isEmpty { EmptyMessage(text: "No transfers.") } else {
                List(all, rowContent: row)
                    .listStyle(.plain)
                    .quickLookPreview($opened)
                    .sheet(item: $shared) { ShareSheet(items: $0.items) }
            }
        } else {
            Color.clear
        }
    }

    private func row(_ job: TransferJob) -> some View {
        // Its details are only readable in the vault.
        let isSealed = job.version.sealed != nil
        return HStack {
            VStack(alignment: .leading) {
                Text(isSealed ? "Vault file" : job.version.name).lineLimit(1).truncationMode(.middle)
                Text(describe(job)).font(.footnote).foregroundStyle(job.state == .failed ? Color.red : Color.secondary)
            }
            Spacer()
            Group {
                switch job.state {
                case .queued, .running: Button("Cancel") { explorer.cancelJob(job: job) }
                case .failed: Button("Try again") { explorer.retryJob(job: job) }
                case .completed where job.direction == .restore && !isSealed:
                    Button("Open") { opened = explorer.url(job: job) }
                    Button("Share or save", systemImage: "square.and.arrow.up") {
                        shared = SharedItems(items: [explorer.url(job: job)])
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
            let verb = job.direction == .upload ? "Uploading" : "Restoring"
            return "\(verb) \(job.bytesDone.asSize) of \(job.version.sizeBytes.asSize)"
        case .failed: return "Failed: \(job.lastError ?? "")"
        case .cancelled: return "Cancelled"
        default:
            switch job.outcome {
            case .some(.referenced): return "Added without uploading; same content was already stored"
            case .some(.alreadyStored): return "Already stored"
            case .some(.restored): return "Restored and verified"
            default: return "Uploaded"
            }
        }
    }
}
