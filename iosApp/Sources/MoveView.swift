import Shared
import SwiftUI

/// Every folder, to choose where something goes.
struct MoveView: View {
    let isCopy: Bool
    let count: Int
    let forSelection: Bool
    let onChosen: (Folder?) -> Void
    @StateObject private var folders = Observed<[Folder]>(kuthuri.explorer.allFolders)
    @State private var isNaming = false
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        Page(title: "\(isCopy ? "Copy" : "Move") \(count) \(count == 1 ? "item" : "items")") {
            List {
                Section {
                    line("Files", symbol: "tray.full", depth: 0, target: nil)
                    ForEach(kuthuri.explorer.targets(folders: folders.value ?? [], forSelection: forSelection), id: \.folder.key) { row in
                        line(row.folder.name, symbol: "folder", depth: Int(row.depth) + 1, target: row.folder)
                    }
                }
                Button("New folder", systemImage: "plus") { isNaming = true }
                    .askForName("New folder", isShown: $isNaming) { kuthuri.explorer.createFolder(name: $0, parent: nil) }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func line(_ name: String, symbol: String, depth: Int, target: Folder?) -> some View {
        Button {
            onChosen(target)
            dismiss()
        } label: {
            Label { Text(name).foregroundStyle(Color.primary) } icon: { Image(systemName: symbol).foregroundStyle(.tint) }
                // Deeper levels stop moving right, or their names would have no room.
                .padding(.leading, CGFloat(min(depth, 6)) * 20)
        }
    }
}
