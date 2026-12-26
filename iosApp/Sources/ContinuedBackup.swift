import BackgroundTasks
import Shared
import UIKit

/// Lets a backup or import that the user asked for carry on after they leave the app, from iOS 26. The system shows how far it is, with a
/// way to end this.
///
/// The work is not done here. `AutomaticWork` does it as always, and this only keeps the app running for it. If the system does not
/// agree, or ends it early, the rest is done the next time the app may work.
@available(iOS 26.0, *)
@MainActor
final class ContinuedBackup {
    /// Must be in Info.plist.
    nonisolated static let identifier = "app.kuthuri.now"

    private var task: BGContinuedProcessingTask?
    private var asked: AskedProgress?
    /// One request for each time the user asks. After it was ended, by them or by the system, it is not made again.
    private var hasRequested = false
    private var subscription: Subscription?

    /// Create one, while the app launches.
    init() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: Self.identifier, using: .main) { [weak self] task in
            MainActor.assumeIsolated {
                guard let self, let task = task as? BGContinuedProcessingTask else { return task.setTaskCompleted(success: false) }
                self.begin(task)
            }
        }
        subscription = ForSwiftKt.subscribe(flow: kuthuri.backups.asked) { [weak self] new in
            MainActor.assumeIsolated { self?.update(new as? AskedProgress) }
        }
    }

    private func update(_ new: AskedProgress?) {
        asked = new
        if let task {
            show(on: task)
        } else if let new, !new.isWaiting {
            request(new)
        } else {
            // Nothing to continue any more, if the system had not come to it yet.
            if hasRequested { BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: Self.identifier) }
            hasRequested = false
        }
    }

    private func request(_ asked: AskedProgress) {
        // The system accepts it only from an app on screen.
        guard !hasRequested, UIApplication.shared.applicationState == .active else { return }
        hasRequested = true
        let request = BGContinuedProcessingTaskRequest(identifier: Self.identifier, title: asked.title, subtitle: asked.subtitle)
        // Without it the app does what it does before iOS 26: it works while it is open, and when iOS wakes it.
        try? BGTaskScheduler.shared.submit(request)
    }

    private func begin(_ task: BGContinuedProcessingTask) {
        self.task = task
        task.progress.totalUnitCount = 1_000
        task.expirationHandler = { [weak self] in
            DispatchQueue.main.async { MainActor.assumeIsolated { self?.end(success: false) } }
        }
        show(on: task)
    }

    private func show(on task: BGContinuedProcessingTask) {
        guard let asked else { return end(success: true) }
        if task.title != asked.title || task.subtitle != asked.subtitle { task.updateTitle(asked.title, subtitle: asked.subtitle) }
        // Without Wi-Fi, for example. The system would end it anyway for getting nowhere.
        if asked.isWaiting { return end(success: false) }
        task.progress.completedUnitCount = Int64(asked.share * 1_000)
    }

    private func end(success: Bool) {
        task?.setTaskCompleted(success: success)
        task = nil
        // Allows the next request once these are finished, or were interrupted and can go on.
        if asked?.isWaiting ?? true { hasRequested = false }
    }
}

extension AskedProgress {
    var title: String { isImport ? "Import" : "Backup" }

    var subtitle: String {
        if isWaiting { return "Continues when it can" }
        return totalFiles == 0 ? "Looking for new files" : "\(files.formatted()) of \(totalFiles.formatted()) files"
    }
}
