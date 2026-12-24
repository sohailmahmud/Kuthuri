import Shared
import SwiftUI

private let shortestPassword = 10

struct VaultView: View {
    @StateObject private var status = Observed<any VaultStatus>(kuthuri.vault.status)
    @StateObject private var contents = Observed<VaultContents>(kuthuri.vault.contents)
    @StateObject private var busy = Observed<Bool>(kuthuri.vault.isBusy)
    @StateObject private var recoveryKey = Observed<String>(kuthuri.vault.recoveryKey)
    @StateObject private var needsPassword = Observed<Bool>(kuthuri.vault.needsNewPassword)
    @StateObject private var messages = Observed<any Message>(kuthuri.vault.messages)
    @State private var isChangingPassword = false
    @State private var shown: VaultItem?

    private var vault: AppleVault { kuthuri.vault }
    private var isBusy: Bool { busy.value ?? false }

    var body: some View {
        Page(title: "Vault") {
            content
                .overlay(alignment: .top) { if isBusy { ProgressView().padding(8).background(.regularMaterial, in: Circle()) } }
                .messages(messages)
        }
        .sheet(isPresented: Binding(get: { recoveryKey.value != nil }, set: { _ in })) {
            RecoveryKeyView(key: recoveryKey.value ?? "")
        }
        .sheet(isPresented: $isChangingPassword) {
            Page(title: "Change password") {
                Form {
                    NewPassword(action: "Change password", isBusy: isBusy) {
                        vault.changePassword(password: $0)
                        isChangingPassword = false
                    }
                }
            }
            .hiddenInAppSwitcher()
        }
        .sheet(item: $shown) { item in ItemView(item: item, isBusy: busy, messages: messages).hiddenInAppSwitcher() }
        .hiddenInAppSwitcher()
        // Locked while something was open.
        .onReceive(status.$value) { now in
            if !(now is VaultStatusUnlocked) {
                shown = nil
                isChangingPassword = false
            }
        }
    }

    @ViewBuilder private var content: some View {
        switch status.value {
        case is VaultStatusNotSetUp:
            Form {
                Text("Files in the vault are encrypted on this device before they are sent. Telegram cannot read them or see their names. It still sees how many there are, their approximate sizes and when they were added.\n\nOnly your password or recovery key can open the vault. If you lose both, nobody can get the files back.")
                NewPassword(action: "Create vault", isBusy: isBusy) { vault.create(password: $0) }
            }
        case let locked as VaultStatusLocked:
            Unlock(vaultId: locked.vaultId, isBusy: isBusy)
        case let unlocked as VaultStatusUnlocked:
            if needsPassword.value ?? false {
                Form {
                    Text("Choose a new password for the vault.")
                    NewPassword(action: "Change password", isBusy: isBusy) { vault.changePassword(password: $0) }
                }
            } else {
                files.toolbar { bar(unlocked.vaultId) }
            }
        default: Color.clear
        }
    }

    @ViewBuilder private var files: some View {
        if let now = contents.value {
            if now.items.isEmpty && now.unreadable == 0 {
                EmptyMessage(text: "Files you add here are encrypted before they are sent.")
            } else {
                List {
                    if now.unreadable > 0 {
                        Problem(now.unreadable == 1
                            ? "1 file is damaged or belongs to another vault"
                            : "\(now.unreadable) files are damaged or belong to another vault")
                    }
                    ForEach(now.items) { item in
                        Button { shown = item } label: {
                            HStack(spacing: 12) {
                                SmallImage(item: item).frame(width: 44, height: 44).clipShape(RoundedRectangle(cornerRadius: 8))
                                VStack(alignment: .leading) {
                                    Text(item.info.name).lineLimit(1).truncationMode(.middle)
                                    if item.entry.isAvailable { Note(item.sizeBytes.asSize) } else {
                                        Problem("No longer in Telegram").font(.footnote)
                                    }
                                }
                            }
                        }
                        .foregroundStyle(Color.primary)
                    }
                }
                .listStyle(.plain)
            }
        } else {
            Color.clear
        }
    }

    @ToolbarContentBuilder private func bar(_ vaultId: String) -> some ToolbarContent {
        ToolbarItemGroup(placement: .navigationBarTrailing) {
            AddMenu { files, areCopies in vault.addFiles(files: files, areCopies: areCopies) }
            Menu {
                Button("Lock now", systemImage: "lock") { vault.lock() }
                Button("Change password", systemImage: "key") { isChangingPassword = true }
                Button("New recovery key", systemImage: "arrow.clockwise") { vault.replaceRecoveryKey() }
                if vault.canUseBiometrics {
                    let isOn = vault.usesBiometrics(vaultId: vaultId)
                    Button(isOn ? "Stop using \(biometryName)" : "Unlock with \(biometryName)", systemImage: "faceid") {
                        vault.setBiometrics(vaultId: vaultId, enabled: !isOn)
                    }
                }
            } label: { Label("More options", systemImage: "ellipsis.circle") }
        }
    }
}

private extension View {
    /// Keeps the vault out of the pictures that the app switcher shows.
    func hiddenInAppSwitcher() -> some View { modifier(Cover()) }
}

private struct Cover: ViewModifier {
    @State private var isActive = UIApplication.shared.applicationState != .background

    func body(content: Content) -> some View {
        content
            .overlay {
                if !isActive {
                    ZStack {
                        Color(.systemBackground)
                        Image(systemName: "lock").font(.largeTitle).foregroundStyle(.secondary)
                    }
                    .ignoresSafeArea()
                }
            }
            .onReceive(NotificationCenter.default.publisher(for: UIApplication.willResignActiveNotification)) { _ in isActive = false }
            .onReceive(NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification)) { _ in isActive = true }
    }
}

private struct NewPassword: View {
    let action: String
    let isBusy: Bool
    let onChosen: (String) -> Void
    @State private var password = ""
    @State private var repeated = ""

    var body: some View {
        Section {
            SecureField("Password", text: $password).textContentType(.newPassword)
            SecureField("Repeat password", text: $repeated).textContentType(.newPassword)
            if !repeated.isEmpty && password != repeated { Problem("The passwords differ").font(.footnote) }
            Button(action) { onChosen(password) }
                .disabled(isBusy || password != repeated || password.count < shortestPassword)
        } footer: {
            Text("At least \(shortestPassword) characters. Several unrelated words are easier to remember and harder to guess.")
        }
    }
}

private struct Unlock: View {
    let vaultId: String
    let isBusy: Bool
    @State private var isRecovering = false
    @State private var password = ""
    @State private var key = ""

    var body: some View {
        Form {
            Section {
                if isRecovering {
                    Text("Enter the recovery key you kept when the vault was created.")
                    TextField("Recovery key", text: $key, axis: .vertical)
                        .textInputAutocapitalization(.characters)
                        .autocorrectionDisabled()
                } else {
                    Text("The vault is locked.")
                    SecureField("Password", text: $password).textContentType(.password).onSubmit(open)
                }
                Button("Unlock vault", action: open).disabled(isBusy || (isRecovering ? key : password).isEmpty)
            }
            Section {
                if !isRecovering && kuthuri.vault.usesBiometrics(vaultId: vaultId) {
                    Button("Use \(biometryName)") {
                        kuthuri.vault.unlockWithBiometrics(vaultId: vaultId, reason: "Unlock vault")
                    }
                    .disabled(isBusy)
                }
                Button(isRecovering ? "Use password" : "Forgot password") { isRecovering.toggle() }
            }
        }
    }

    private func open() {
        if isRecovering { kuthuri.vault.recover(key: key) } else { kuthuri.vault.unlock(password: password) }
    }
}

private struct RecoveryKeyView: View {
    let key: String
    @State private var isKept = false

    /// Four groups to a line, so that none is broken in the middle.
    private var lines: String {
        let all = Array(key)
        return stride(from: 0, to: all.count, by: 20).map { String(all[$0..<min($0 + 20, all.count)]) }.joined(separator: "\n")
    }

    var body: some View {
        NavigationStack {
            Form {
                Text("Write this down and keep it somewhere safe, away from this device. It opens the vault if you forget the password, and it is not shown again.")
                Text(lines).font(.body.monospaced())
                Toggle("I have kept it safe", isOn: $isKept)
            }
            .navigationTitle("Recovery key")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("OK") { kuthuri.vault.recoveryKeyKept() }.disabled(!isKept) }
            }
        }
        // Leaving by accident would lose the key.
        .interactiveDismissDisabled()
    }
}

private struct SmallImage: View {
    let item: VaultItem
    @State private var image: UIImage?

    var body: some View {
        Group {
            if let image { Image(uiImage: image).resizable().scaledToFill() } else {
                Image(systemName: FileCategory.companion.of(mimeType: item.info.mimeType).symbol)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .background(Color(.secondarySystemBackground))
            }
        }
        .accessibilityHidden(true)
        .task(id: item.id) { image = (try? await kuthuri.vault.smallImage(item: item)).flatMap { UIImage(data: $0) } }
    }
}

private struct ItemView: View {
    let item: VaultItem
    @ObservedObject var isBusy: Observed<Bool>
    let messages: Observed<any Message>
    @State private var image: UIImage?
    @State private var shared: SharedItems?
    @State private var isDeleting = false
    @Environment(\.dismiss) private var dismiss

    private var isImage: Bool { FileCategory.companion.of(mimeType: item.info.mimeType) == .image && item.entry.isAvailable }

    var body: some View {
        Page(title: item.info.name) {
            List {
                if isImage {
                    if let image {
                        Image(uiImage: image).resizable().scaledToFit().accessibilityLabel(item.info.name)
                    } else if isBusy.value ?? false {
                        ProgressView().frame(maxWidth: .infinity)
                    }
                }
                LabeledContent("Size", value: item.sizeBytes.asSize)
                Section {
                    if item.entry.isAvailable {
                        Button("Share or save", systemImage: "square.and.arrow.up") {
                            kuthuri.vault.openCopy(item: item) { shared = SharedItems(items: [$0]) }
                        }
                        .disabled(isBusy.value ?? false)
                    } else {
                        Problem("No longer in Telegram")
                    }
                    Button("Delete forever", systemImage: "trash", role: .destructive) { isDeleting = true }
                } footer: { Text("A saved copy is not encrypted. An app you open the file in can keep a copy too.") }
            }
            .messages(messages)
        }
        .task { if isImage { image = (try? await kuthuri.vault.image(item: item)).flatMap { UIImage(data: $0) } } }
        .sheet(item: $shared) { ShareSheet(items: $0.items) }
        .confirm(
            "Delete forever?", isShown: $isDeleting, action: "Delete forever",
            explanation: "This also deletes it from your Telegram account. It cannot be undone."
        ) {
            kuthuri.vault.delete(item: item)
            dismiss()
        }
    }
}
