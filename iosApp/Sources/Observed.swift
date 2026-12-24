import Shared
import SwiftUI

/// The app without its screens.
@MainActor var kuthuri: Kuthuri { AppDelegate.kuthuri }

/// The newest value of one of the shared code's flows, for a view to follow. Nil until there is one.
@MainActor
final class Observed<Value>: ObservableObject {
    @Published private(set) var value: Value?
    private var subscription: Subscription?

    init(_ flow: Kotlinx_coroutines_coreFlow) {
        subscription = ForSwiftKt.subscribe(flow: flow) { [weak self] new in
            MainActor.assumeIsolated { self?.value = new as? Value }
        }
    }

    deinit { subscription?.end() }
}

extension FileEntry: @retroactive Identifiable { public var id: String { key } }
extension Folder: @retroactive Identifiable { public var id: String { key } }
extension Tag: @retroactive Identifiable { public var id: String { key } }
extension TransferJob: @retroactive Identifiable { public var id: String { key } }
extension StoredVersion: @retroactive Identifiable { public var id: String { key } }
extension VaultItem: @retroactive Identifiable { public var id: String { key } }
extension BackupView: @retroactive Identifiable { public var id: String { status.profile.key } }
extension BackupSource: @retroactive Identifiable { public var id: String { key } }

extension Int64 {
    var asSize: String { formatted(.byteCount(style: .file)) }
}

extension Double {
    /// Seconds, as 1:05.
    var asLength: String { Duration.seconds(self).formatted(.time(pattern: self < 3_600 ? .minuteSecond : .hourMinuteSecond)) }
}

extension KotlinInstant {
    var asTime: String { toDate().formatted(date: .abbreviated, time: .shortened) }
    var asAge: String { toDate().formatted(.relative(presentation: .named)) }
}

/// "1 file", "2 files"
func count(_ number: Int32, _ one: String, _ many: String? = nil) -> String {
    "\(number.formatted()) \(number == 1 ? one : many ?? one + "s")"
}
