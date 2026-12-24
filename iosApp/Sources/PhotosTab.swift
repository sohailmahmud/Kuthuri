import Shared
import SwiftUI

/// Photos and videos of all folders, by month.
struct PhotosTab: View {
    @ObservedObject var router: Router
    @StateObject private var backups = Observed<[BackupView]>(kuthuri.backups.profiles)
    @State private var isSettingUpBackup = false

    private var touch: Touch { Touch(router: router, isInTrash: false) }

    var body: some View {
        NavigationStack {
            Listed(area: .photos, place: nil, router: router) { listing, state in
                Group {
                    if let listing {
                        if listing.files.isEmpty { empty } else { timeline(listing.files, limit: Int(state.limit)) }
                    } else {
                        Color.clear
                    }
                }
                .navigationTitle(router.isSelecting ? "\(state.selection.size) selected" : "Photos")
                .navigationBarTitleDisplayMode(router.isSelecting ? .inline : .large)
                .toolbar {
                    if !router.isSelecting {
                        ToolbarItemGroup(placement: .navigationBarTrailing) {
                            if listing?.files.isEmpty == false { Button("Select") { router.isSelecting = true } }
                            AccountButtons(router: router)
                        }
                    }
                }
                .selectionBars(router, state, listing)
            }
        }
        .sheet(isPresented: $isSettingUpBackup) { Page(title: "Backup") { BackupsView() } }
    }

    private var empty: some View {
        EmptyPage(title: "Room for your photos", text: "Back up this device, or add single photos. They go to your own Telegram account.") {
            Button("Set up backup") { isSettingUpBackup = true }.buttonStyle(BigButton()).padding(.top, 12)
            AddMenu { files, areCopies in kuthuri.explorer.addFiles(files: files, areCopies: areCopies) } label: { Text("Add photos") }
                .buttonStyle(BigButton(kind: .quiet))
        }
    }

    /// Only while there is something to follow.
    @ViewBuilder private var backupLine: some View {
        if let running = (backups.value ?? []).first(where: { $0.activity == .running }) {
            Button { router.sheet = .activity } label: {
                HStack(spacing: 14) {
                    Image(systemName: "arrow.clockwise.icloud").foregroundStyle(.tint)
                    VStack(alignment: .leading, spacing: 6) {
                        Text(running.inWords).font(.subheadline)
                        if let done = running.progress { Bar(done: done) }
                    }
                }
                .padding(14)
                .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                .padding(.horizontal)
            }
            .buttonStyle(.plain)
        }
    }

    private func timeline(_ files: [FileEntry], limit: Int) -> some View {
        let months = Months(files)
        // The month at the end of what is loaded may go on, so selecting it could silently leave some out.
        let unfinished = files.count >= limit ? months.all.last?.id : nil
        return ScrollView {
            if !router.isSelecting { backupLine }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 90), spacing: 2)], spacing: 2) {
                ForEach(months.all) { month in
                    Section {
                        ForEach(month.files) { photo in
                            let isSelected = kuthuri.explorer.isSelected(file: photo)
                            Button { touch.tap(photo) } label: {
                                Tile(isSelecting: router.isSelecting, isSelected: isSelected) { FilePreview(version: photo.version) }
                                    .overlay(alignment: .bottomTrailing) { if !router.isSelecting { length(photo) } }
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(photo.name)
                            .accessibilityAddTraits(isSelected ? .isSelected : [])
                            .contextMenu { touch.menu(photo) }
                            .onAppear { if photo.key == files.last?.key { kuthuri.explorer.showMore() } }
                        }
                    } header: {
                        HStack(alignment: .firstTextBaseline) {
                            Text(month.id.formatted(.dateTime.month(.wide).year())).font(.title3.bold()).accessibilityAddTraits(.isHeader)
                            Spacer()
                            if router.isSelecting && month.id != unfinished {
                                let all = month.files.allSatisfy { kuthuri.explorer.isSelected(file: $0) }
                                Button(all ? "Deselect" : "Select") { kuthuri.explorer.selectAll(files: month.files, selected: !all) }
                            }
                        }
                        .padding(.horizontal)
                        .padding(.top, 20)
                        .padding(.bottom, 8)
                    }
                }
            }
        }
    }

    @ViewBuilder private func length(_ video: FileEntry) -> some View {
        if let seconds = video.version.seconds?.doubleValue {
            Text(seconds.asLength).font(.caption.weight(.semibold)).foregroundStyle(.white).shadow(radius: 2).padding(5)
        }
    }
}
