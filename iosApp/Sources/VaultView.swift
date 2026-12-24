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
    @Environment(\.colorScheme) private var scheme
    @AppStorage("vaultGrid") private var isGrid = true
    @State private var isChangingPassword = false
    @State private var shown: VaultItem?

    private var vault: AppleVault { kuthuri.vault }
    private var isBusy: Bool { busy.value ?? false }

    private var isLocked: Bool { status.value is VaultStatusLocked }

    var body: some View {
        NavigationStack {
            content
                // The system's title stays black on an iPad, so the door has its own.
                .navigationTitle(isLocked ? "" : "Vault")
                .navigationBarTitleDisplayMode(isLocked ? .inline : .large)
                .overlay(alignment: .top) { if isBusy { ProgressView().padding(8).background(.regularMaterial, in: Circle()) } }
        }
        .messages(messages, resetWith: isLocked)
        // The other side of the door.
        .environment(\.colorScheme, isLocked ? .dark : scheme)
        .toolbarColorScheme(isLocked ? .dark : nil, for: .tabBar, .navigationBar)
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
                Section {
                    Image(systemName: "lock.shield").font(.system(size: 46)).foregroundStyle(.tint).frame(maxWidth: .infinity)
                        .listRowBackground(Color.clear).accessibilityHidden(true)
                }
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
                EmptyPage(title: "The vault is empty", text: "Files you add here are encrypted before they are sent.")
            } else if isGrid {
                ScrollView {
                    VStack(alignment: .leading, spacing: 20) {
                        damaged(now)
                        LazyVGrid(columns: [GridItem(.adaptive(minimum: 104), spacing: 14, alignment: .top)], spacing: 20) {
                            ForEach(now.items) { item in
                                Button { shown = item } label: {
                                    VStack(spacing: 2) {
                                        Tile(isSelecting: false, isSelected: false, radius: 18) { SmallImage(item: item) }.padding(.bottom, 5)
                                        Text(item.info.name).font(.footnote).lineLimit(2).truncationMode(.middle).multilineTextAlignment(.center)
                                        note(item)
                                    }
                                }
                                .buttonStyle(.plain)
                            }
                        }
                        footer.frame(maxWidth: .infinity)
                    }
                    .padding()
                }
                .background(Color(.systemGroupedBackground))
            } else {
                List {
                    Section {
                        damaged(now)
                        ForEach(now.items) { item in
                            Button { shown = item } label: {
                                HStack(spacing: 12) {
                                    SmallImage(item: item).frame(width: 44, height: 44).clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(item.info.name).lineLimit(1).truncationMode(.middle)
                                        note(item)
                                    }
                                }
                            }
                            .foregroundStyle(Color.primary)
                        }
                    } footer: { footer }
                }
            }
        } else {
            Color.clear
        }
    }

    private var footer: some View { Note("Encrypted. Locks by itself soon after you leave the app.") }

    @ViewBuilder private func damaged(_ now: VaultContents) -> some View {
        if now.unreadable > 0 {
            Problem(now.unreadable == 1 ? "1 file is damaged or belongs to another vault" : "\(now.unreadable) files are damaged or belong to another vault")
        }
    }

    @ViewBuilder private func note(_ item: VaultItem) -> some View {
        if item.entry.isAvailable { Note(item.sizeBytes.asSize) } else { Problem("No longer in Telegram").font(.footnote) }
    }

    @ToolbarContentBuilder private func bar(_ vaultId: String) -> some ToolbarContent {
        ToolbarItemGroup(placement: .navigationBarTrailing) {
            AddMenu { files, areCopies in vault.addFiles(files: files, areCopies: areCopies) }
            Button("Lock now", systemImage: "lock") { vault.lock() }
            Menu {
                Picker("View", selection: $isGrid) {
                    Label("Grid", systemImage: "square.grid.2x2").tag(true)
                    Label("List", systemImage: "list.bullet").tag(false)
                }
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

private extension View {
    /// Without the card that a form draws behind its lines.
    func asWholeRow() -> some View { frame(maxWidth: .infinity).listRowInsets(EdgeInsets()).listRowBackground(Color.clear) }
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
        } footer: {
            Text("At least \(shortestPassword) characters. Several unrelated words are easier to remember and harder to guess.")
        }
        Section {
            Button(action) { onChosen(password) }
                .buttonStyle(BigButton())
                .disabled(isBusy || password != repeated || password.count < shortestPassword)
                .asWholeRow()
        }
    }
}

private struct Unlock: View {
    let vaultId: String
    let isBusy: Bool
    @State private var isRecovering = false
    @State private var isTyping = false
    @State private var password = ""
    @State private var key = ""

    private var usesBiometrics: Bool { kuthuri.vault.usesBiometrics(vaultId: vaultId) }

    var body: some View {
        ZStack {
            Doorway(wall: Color(red: 0.059, green: 0.169, blue: 0.153), frame: Color(red: 0.086, green: 0.251, blue: 0.227), inside: Color(red: 0.043, green: 0.122, blue: 0.110))
            GeometryReader { space in
                ScrollView {
                    VStack(spacing: 14) {
                        Text("Vault").font(.largeTitle.bold()).foregroundStyle(.white).accessibilityAddTraits(.isHeader)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        Spacer(minLength: 24)
                        Image(systemName: "lock.fill").font(.system(size: 34)).foregroundStyle(Color.deep)
                            .frame(width: 84, height: 84).background(Color.cream, in: Circle()).accessibilityHidden(true)
                        Spacer(minLength: 24)
                        Text(isRecovering
                            ? "Enter the recovery key you kept when the vault was created."
                            : "Locked. Files in here are encrypted on this device before they are sent.")
                            .foregroundStyle(.white.opacity(0.85))
                        if usesBiometrics && !isTyping && !isRecovering {
                            Button("Unlock with \(biometryName)") {
                                kuthuri.vault.unlockWithBiometrics(vaultId: vaultId, reason: "Unlock vault")
                            }
                            .buttonStyle(BigButton(kind: .onDoor))
                            quiet("Use password") { isTyping = true }
                        } else {
                            field
                            Button("Unlock", action: open).buttonStyle(BigButton(kind: .onDoor)).disabled((isRecovering ? key : password).isEmpty)
                            quiet(isRecovering ? "Use password" : "Forgot password") {
                                isRecovering.toggle()
                                isTyping = true
                            }
                        }
                    }
                    .disabled(isBusy)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 24)
                    .padding(.bottom, 24)
                    .frame(maxWidth: 480, minHeight: space.size.height)
                    .frame(maxWidth: .infinity)
                }
            }
        }
    }

    @ViewBuilder private var field: some View {
        Group {
            if isRecovering {
                TextField("Recovery key", text: $key, prompt: hint("Recovery key"), axis: .vertical).textInputAutocapitalization(.characters).autocorrectionDisabled()
            } else {
                SecureField("Password", text: $password, prompt: hint("Password")).textContentType(.password).onSubmit(open)
            }
        }
        .padding(.horizontal, 20)
        .frame(minHeight: 50)
        .foregroundStyle(.white)
        .background(.white.opacity(0.14), in: RoundedRectangle(cornerRadius: 25, style: .continuous))
    }

    /// The system's own colour is hard to read on the door.
    private func hint(_ text: String) -> Text { Text(text).foregroundColor(.white.opacity(0.75)) }

    private func quiet(_ title: String, action: @escaping () -> Void) -> some View {
        Button(title, action: action).foregroundStyle(Color.cream).frame(minHeight: 44)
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
                Section {
                    VStack(spacing: 10) {
                        Image(systemName: "key").font(.system(size: 42)).foregroundStyle(.tint).accessibilityHidden(true)
                        Text("Write this down").font(.title2.bold())
                        Text("Keep it somewhere safe, away from this device. It opens the vault if you forget the password, and it is not shown again. Without both, nobody can get the files back.")
                            .foregroundStyle(.secondary)
                    }
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity)
                    .listRowBackground(Color.clear)
                }
                Section { Text(lines).font(.body.monospaced().weight(.semibold)).lineSpacing(8).frame(maxWidth: .infinity).padding(.vertical, 8) }
                Section { Toggle("I have kept it safe", isOn: $isKept) }
                Section {
                    Button("Continue") { kuthuri.vault.recoveryKeyKept() }.buttonStyle(BigButton()).disabled(!isKept).asWholeRow()
                }
            }
            .navigationTitle("Recovery key")
            .navigationBarTitleDisplayMode(.inline)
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
                    .background(Color(.tertiarySystemFill))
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
                            kuthuri.vault.openCopy(item: item) { share([$0]) }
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
        .confirm(
            "Delete forever?", isShown: $isDeleting, action: "Delete forever",
            explanation: "This also deletes it from your Telegram account. It cannot be undone."
        ) {
            kuthuri.vault.delete(item: item)
            dismiss()
        }
    }
}
