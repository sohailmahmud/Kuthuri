import Shared
import SwiftUI

/// Shows the shared code's messages, one at a time, at the bottom of a screen.
struct Messages: ViewModifier {
    let latest: Observed<any Message>
    let resetWith: Bool
    @State private var text: String?

    func body(content: Content) -> some View {
        content
            .overlay(alignment: .bottom) {
                if let text {
                    Text(text)
                        .font(.callout)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 12)
                        .background(.thickMaterial, in: RoundedRectangle(cornerRadius: 14))
                        .shadow(radius: 4)
                        .padding(.horizontal, 24)
                        .padding(.bottom, 72)
                        .onTapGesture { self.text = nil }
                        .transition(.opacity)
                }
            }
            .animation(.default, value: text)
            // The first is what was shown before this screen came up.
            .onReceive(latest.$value.dropFirst()) { message in
                guard let new = message?.inWords else { return }
                text = new
                UIAccessibility.post(notification: .announcement, argument: new)
            }
            // What was said before no longer fits.
            .onChange(of: resetWith) { _ in text = nil }
            .task(id: text) {
                guard text != nil else { return }
                try? await Task.sleep(for: .seconds(4))
                if !Task.isCancelled { text = nil }
            }
    }
}

extension View {
    /// Each message reaches one observer only, so screens over others share theirs.
    func messages(_ latest: Observed<any Message>, resetWith: Bool = false) -> some View {
        modifier(Messages(latest: latest, resetWith: resetWith))
    }
}

private let unreadable = "The file could not be read"

private extension Message {
    var inWords: String {
        switch self {
        case let message as MessageText: return message.text
        case let message as MessageSimple: return message.notice.inWords
        case let message as MessageNotAdded: return "\(message.name): \(message.reason ?? unreadable)"
        case let message as MessageChecked:
            return "Checked. Objects found: \(message.entries). Newly missing: \(message.newlyMissing)."
        default: return ""
        }
    }
}

private extension Notice {
    var inWords: String {
        switch self {
        case .copying: return "Copying. The copies appear when Telegram has them."
        case .downloadStarted: return "Downloading. Find it under Activity."
        case .preparingShare: return "Downloading, then you can choose where to share"
        case .nothingToShare: return "These files are not available"
        case .versionChosen: return "This version becomes current once Telegram has it."
        case .synced: return "Up to date"
        case .invalidName: return "That name cannot be used"
        case .nameTaken: return "That name is already used here"
        case .folderIntoItself: return "A folder cannot be moved into itself"
        case .notFound: return "That item no longer exists"
        case .saved: return "Saved"
        case .saveFailed: return "The file could not be saved"
        case .unreadableFile: return unreadable
        case .noApp: return "No app on this device can open this file"
        case .wrongPassword: return "That password is not right"
        case .wrongRecoveryKey: return "That recovery key is not right"
        case .passwordChanged: return "Password changed"
        case .vaultAdded: return "Encrypted, and waiting to be sent. The originals are still on this device."
        case .vaultExists: return "There is already a vault. Unlock it with its password."
        case .vaultDamaged: return "This file is damaged or was changed, so it was not opened"
        case .vaultLockedMeanwhile: return "The vault was locked in the meantime"
        case .biometricsOn: return "You can now unlock the vault with \(biometryName)"
        case .biometricsReset: return "\(biometryName) on this device has changed. Use your password."
        default: return ""
        }
    }
}
