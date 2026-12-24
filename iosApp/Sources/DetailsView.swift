import Shared
import SwiftUI

struct DetailsView: View {
    let messages: Observed<any Message>
    @StateObject private var details = Observed<FileDetails>(kuthuri.explorer.details)
    @State private var isRenaming = false
    @State private var isTagging = false
    @State private var isChoosing = false
    /// Whether the copy or the file itself is to go elsewhere.
    @State private var moving: Bool?

    private var explorer: AppleExplorer { kuthuri.explorer }

    var body: some View {
        Page(title: details.value?.entry.name ?? "") {
            List { if let now = details.value { sections(now, now.entry) } }
                .messages(messages)
        }
        .sheet(isPresented: Binding(get: { moving != nil }, set: { if !$0 { moving = nil } })) {
            let isCopy = moving ?? false
            MoveView(isCopy: isCopy, count: 1, forSelection: false) { target in
                if let file = details.value?.entry { explorer.putFile(file: file, target: target, isCopy: isCopy) }
            }
        }
    }

    @ViewBuilder private func sections(_ now: FileDetails, _ file: FileEntry) -> some View {
        let version = file.version
        let category = FileCategory.companion.of(mimeType: version.mimeType)
        Section {
            VStack(spacing: 14) {
                if category == .image || category == .video {
                    FilePreview(version: version, fits: true).frame(maxWidth: .infinity).frame(height: 210)
                        .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                }
                if file.hasConflict {
                    Problem("This file was changed on one device without knowing of a change or deletion on another. Nothing was lost. Choose the version to use; the others stay in the history.")
                }
                if !file.isAvailable { Problem("No longer in Telegram") }
                actions(file)
            }
            .listRowInsets(EdgeInsets(top: 0, leading: 0, bottom: 0, trailing: 0))
            .listRowBackground(Color.clear)
        }
        Section {
            Button { isRenaming = true } label: {
                LabeledContent("Name") { Text(file.name).multilineTextAlignment(.trailing) }.foregroundStyle(Color.primary)
            }
            .accessibilityHint("Renames the file")
            .askForName("Rename", isShown: $isRenaming, initial: file.name) { explorer.rename(file: file, name: $0) }
            LabeledContent("Location", value: (["Files"] + now.path.map { $0.name }).joined(separator: " › "))
            if let taken = version.media?.takenAt { LabeledContent("Taken", value: taken.asTime) }
            LabeledContent("Size", value: size(version))
            if let seconds = version.seconds?.doubleValue { LabeledContent("Duration", value: seconds.asLength) }
            LabeledContent("Type", value: version.mimeType)
            LabeledContent("Added", value: version.createdAt.asTime)
            if let modified = version.modifiedAt { LabeledContent("Modified", value: modified.asTime) }
        }
        Section("Tags") {
            ForEach(now.tags) { tag in
                HStack {
                    Text("#\(tag.name)")
                    Spacer()
                    Button("Remove tag \(tag.name)", systemImage: "xmark.circle.fill") { explorer.removeTag(file: file, tag: tag) }
                        .labelStyle(.iconOnly)
                        .buttonStyle(.borderless)
                }
            }
            Button("Add tag") { isTagging = true }
                .askForName("Add tag", isShown: $isTagging) { explorer.addTag(file: file, name: $0) }
        }
        Section {
            ForEach(now.versions) { stored in row(stored, file) }
            Button("Add new version") { isChoosing = true }
                .fileImporter(isPresented: $isChoosing, allowedContentTypes: [.item]) { result in
                    if case let .success(chosen) = result { explorer.addNewVersion(file: file, version: chosen) }
                }
        } header: { Text("Versions") } footer: { Text("Older versions are kept. Going back to one does not delete the others.") }
        Section { Button("Move to trash", role: .destructive) { explorer.trashFile(file: file) } }
    }

    private func size(_ version: FileVersion) -> String {
        guard let width = version.media?.width, let height = version.media?.height else { return version.sizeBytes.asSize }
        return "\(version.sizeBytes.asSize), \(width) × \(height)"
    }

    private func actions(_ file: FileEntry) -> some View {
        // In two rows if the text is too large for one.
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) { shareAndDownload(file); favoriteAndMove(file) }
            VStack(spacing: 8) {
                HStack(spacing: 8) { shareAndDownload(file) }
                HStack(spacing: 8) { favoriteAndMove(file) }
            }
        }
        .buttonStyle(Square())
    }

    @ViewBuilder private func shareAndDownload(_ file: FileEntry) -> some View {
        Button("Share", systemImage: "square.and.arrow.up") { explorer.shareFile(file: file) }.disabled(!file.isAvailable)
        Button("Download", systemImage: "arrow.down.circle") { explorer.download(version: file.version) }.disabled(!file.isAvailable)
    }

    @ViewBuilder private func favoriteAndMove(_ file: FileEntry) -> some View {
        Button("Favorite", systemImage: file.isFavorite ? "star.fill" : "star") { explorer.setFavorite(file: file, favorite: !file.isFavorite) }
            .accessibilityAddTraits(file.isFavorite ? .isSelected : [])
        Menu {
            Button("Move", systemImage: "folder") { moving = false }
            Button("Copy", systemImage: "doc.on.doc") { moving = true }
        } label: { Label("Move", systemImage: "folder") }
    }

    private func row(_ stored: StoredVersion, _ file: FileEntry) -> some View {
        let version = stored.version
        let isCurrent = version.key == file.version.key
        let state = stored.isCandidate ? "Choose one" : isCurrent ? "Current" : nil
        return VStack(alignment: .leading, spacing: 6) {
            Text(version.createdAt.asTime)
            Note([version.sizeBytes.asSize, stored.deviceName, state].compactMap { $0 }.joined(separator: " · "))
            // The current version's actions are at the top.
            if !isCurrent || stored.isCandidate {
                if stored.isAvailable {
                    HStack(spacing: 20) {
                        Button("Download") { explorer.download(version: version) }
                        Button("Use this version") { explorer.useVersion(file: file, version: version) }
                    }
                    .buttonStyle(.borderless)
                } else {
                    Problem("No longer in Telegram")
                }
            }
        }
    }
}

/// A symbol above its name.
private struct Square: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .labelStyle(Stacked())
            .foregroundStyle(.tint)
            .frame(maxWidth: .infinity, minHeight: 64)
            .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            .opacity(!isEnabled ? 0.4 : configuration.isPressed ? 0.6 : 1)
    }

    private struct Stacked: LabelStyle {
        func makeBody(configuration: Configuration) -> some View {
            VStack(spacing: 4) {
                configuration.icon.font(.title3)
                configuration.title.font(.caption.weight(.medium)).fixedSize()
            }
            .padding(.horizontal, 4)
        }
    }
}
