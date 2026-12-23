import Shared
import SwiftUI

struct DetailsView: View {
    let messages: Observed<any Message>
    @StateObject private var details = Observed<FileDetails>(kuthuri.explorer.details)
    @State private var isRenaming = false
    @State private var isTagging = false
    @State private var isChoosing = false

    private var explorer: AppleExplorer { kuthuri.explorer }

    var body: some View {
        Page(title: details.value?.entry.name ?? "") {
            List { if let now = details.value { sections(now, now.entry) } }
                .messages(messages)
        }
    }

    @ViewBuilder private func sections(_ now: FileDetails, _ file: FileEntry) -> some View {
        let version = file.version
        let category = FileCategory.companion.of(mimeType: version.mimeType)
        Section {
            Text(file.name).font(.headline).textSelection(.enabled)
            if file.hasConflict {
                Problem("This file was changed on one device without knowing of a change or deletion on another. Nothing was lost. Choose the version to use; the others stay in the history.")
            }
            if category == .image || category == .video {
                FilePreview(version: version, fits: true).frame(maxWidth: .infinity).frame(height: 220)
            }
        }
        Section {
            if file.isAvailable {
                Button("Download", systemImage: "arrow.down.circle") { explorer.download(version: version) }
                Button("Share", systemImage: "square.and.arrow.up") { explorer.shareFile(file: file) }
            } else {
                Problem("No longer in Telegram")
            }
            Button(file.isFavorite ? "Remove favorite" : "Favorite", systemImage: file.isFavorite ? "star.slash" : "star") {
                explorer.setFavorite(file: file, favorite: !file.isFavorite)
            }
            Button("Rename", systemImage: "pencil") { isRenaming = true }
                .askForName("Rename", isShown: $isRenaming, initial: file.name) { explorer.rename(file: file, name: $0) }
            Button("Move", systemImage: "folder") { explorer.pickUpFile(file: file, isCopy: false) }
            Button("Copy", systemImage: "doc.on.doc") { explorer.pickUpFile(file: file, isCopy: true) }
            Button("Move to trash", systemImage: "trash", role: .destructive) { explorer.trashFile(file: file) }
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
            LabeledContent("Location", value: (["Files"] + now.path.map { $0.name }).joined(separator: " / "))
            LabeledContent("Size", value: version.sizeBytes.asSize)
            LabeledContent("Type", value: version.mimeType)
            LabeledContent("Added", value: version.createdAt.asTime)
            if let modified = version.modifiedAt { LabeledContent("Modified", value: modified.asTime) }
            if let taken = version.media?.takenAt { LabeledContent("Taken", value: taken.asTime) }
            if let width = version.media?.width, let height = version.media?.height {
                LabeledContent("Dimensions", value: "\(width) × \(height)")
            }
            if let seconds = version.seconds?.doubleValue {
                LabeledContent("Duration", value: Duration.seconds(seconds).formatted(.time(pattern: seconds < 3_600 ? .minuteSecond : .hourMinuteSecond)))
            }
        }
        Section("Versions") {
            ForEach(now.versions) { stored in row(stored, file) }
            Button("Add new version") { isChoosing = true }
                .fileImporter(isPresented: $isChoosing, allowedContentTypes: [.item]) { result in
                    if case let .success(chosen) = result { explorer.addNewVersion(file: file, version: chosen) }
                }
        }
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
