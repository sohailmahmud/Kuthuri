#if SAMPLE
import Shared
import SwiftUI
import XCTest
@testable import KuthuriApp

/// The app from signing in to a filled library, with a pretend Telegram. See `SampleTelegram`.
@MainActor
final class SampleTests: XCTestCase {
    private var explorer: AppleExplorer { kuthuri.explorer }

    private func wait(_ what: String, until isTrue: () -> Bool) async throws {
        for _ in 0..<300 {
            if isTrue() { return }
            try await Task.sleep(for: .milliseconds(100))
        }
        throw Missing(what: what)
    }

    private struct Missing: LocalizedError {
        let what: String
        var errorDescription: String? { "Waited in vain for \(what)" }
    }

    private func photo(_ name: String, _ color: UIColor, size: CGSize = CGSize(width: 1200, height: 900)) throws -> URL {
        let picture = UIGraphicsImageRenderer(size: size).image { context in
            color.setFill()
            context.fill(CGRect(origin: .zero, size: size))
            UIColor.white.withAlphaComponent(0.6).setFill()
            context.cgContext.fillEllipse(in: CGRect(x: 300, y: 200, width: 500, height: 500))
        }
        return try write(name, XCTUnwrap(picture.jpegData(compressionQuality: 0.8)))
    }

    private func write(_ name: String, _ content: Data) throws -> URL {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let file = directory.appendingPathComponent(name)
        try content.write(to: file)
        return file
    }

    private func top(_ window: UIWindow) -> UIViewController? {
        var top = window.rootViewController
        while let next = top?.presentedViewController { top = next }
        return top
    }

    func testFromSigningInToAFullLibrary() async throws {
        let app = try XCTUnwrap(try scene.windows.first)
        let auth = Observed<any AuthState>(kuthuri.auth.state)
        try await wait("the phone number step") { auth.value is AuthStateWaitPhoneNumber }
        kuthuri.signIn.sendPhoneNumber(text: "+49123")
        try await wait("the code step") { auth.value is AuthStateWaitCode }
        kuthuri.signIn.sendCode(text: "22222")
        let error = Observed<SignInModel.StepError>(kuthuri.signIn.error)
        try await wait("an error for the wrong code") { error.value != nil }
        try await picture("1-wrong-code", of: app)
        kuthuri.signIn.sendCode(text: "11111")
        try await wait("the password step") { auth.value is AuthStateWaitPassword }
        kuthuri.signIn.sendPassword(text: "rex")
        let status = Observed<any StorageStatus>(kuthuri.coordinator.status)
        try await wait("the storage channel") { status.value is StorageStatusReady }

        let listing = Observed<Listing>(explorer.listing)
        try await wait("the empty library") { listing.value != nil }
        try await picture("2-empty", of: app)
        explorer.createFolder(name: "Holiday")
        explorer.createFolder(name: "Documents")
        explorer.addFiles(files: [
            try photo("beach.jpg", .systemTeal), try photo("forest.jpg", .systemGreen, size: CGSize(width: 900, height: 1200)),
            try photo("sunset.jpg", .systemOrange), try write("notes.txt", Data("Milk".utf8)),
            try write("a rather long name for a report about something.pdf", Data(repeating: 1, count: 300_000)),
        ], areCopies: true)
        try await wait("5 files and 2 folders") { listing.value?.files.count == 5 && listing.value?.folders.count == 2 }
        func file(_ name: String) throws -> FileEntry { try XCTUnwrap(listing.value?.files.first { $0.name == name }) }
        XCTAssertEqual(try file("beach.jpg").version.mimeType, "image/jpeg")
        XCTAssertEqual(try file("notes.txt").version.mimeType, "text/plain")
        let preview = try await explorer.previewFile(version: file("beach.jpg").version)
        XCTAssertNotNil(preview.flatMap { UIImage(contentsOfFile: $0) })
        explorer.setFavorite(file: try file("beach.jpg"), favorite: true)
        explorer.addTag(file: try file("beach.jpg"), name: "summer")
        try await wait("the favorite") { listing.value?.files.first { $0.name == "beach.jpg" }?.isFavorite == true }
        try await picture("3-list", of: app)
        explorer.setGrid(grid: true)
        try await picture("4-grid", of: app)
        explorer.setGrid(grid: false)

        explorer.toggleFile(file: try file("beach.jpg"))
        explorer.toggleFile(file: try file("notes.txt"))
        try await picture("5-selection", of: app)
        explorer.pickUpSelected(isCopy: false)
        explorer.openFolder(folder: try XCTUnwrap(listing.value?.folders.first { $0.name == "Holiday" }))
        try await wait("the empty folder") { listing.value?.files.isEmpty == true }
        try await picture("6-moving", of: app)
        explorer.putDown()
        try await wait("the moved files") { listing.value?.files.count == 2 }
        try await picture("7-folder", of: app)
        explorer.showFile(file: try file("beach.jpg"))
        try await picture("8-details", of: app)
        // Over the details, which stay open.
        explorer.shareFile(file: try file("beach.jpg"))
        try await wait("the share sheet") { self.top(app) is UIActivityViewController }
        try await picture("8b-share", of: app)
        top(app)?.dismiss(animated: false)
        explorer.download(version: try file("beach.jpg").version)
        explorer.showFile(file: nil)
        let jobs = Observed<[TransferJob]>(explorer.jobs)
        try await wait("the download") { jobs.value?.contains { $0.direction == .restore && $0.state == .completed } == true }
        explorer.open(tab: .transfers)
        try await picture("9-transfers", of: app)
        explorer.open(tab: .photos)
        try await wait("the photos") { listing.value?.files.count == 3 }
        try await picture("10-photos", of: app)
        explorer.open(tab: .files)
        try await picture("11-sync", SyncView())
        try await picture("12-storage", StatisticsScreen())

        let vault = kuthuri.vault
        let vaultStatus = Observed<any VaultStatus>(vault.status)
        try await wait("the vault") { vaultStatus.value is VaultStatusNotSetUp }
        try await picture("13-vault-new", VaultView())
        vault.create(password: "correct horse battery")
        let key = Observed<String>(vault.recoveryKey)
        try await wait("the recovery key") { key.value != nil }
        try await picture("14-recovery-key", VaultView())
        vault.recoveryKeyKept()
        vault.addFiles(files: [try photo("passport.jpg", .systemPurple)], areCopies: true)
        let contents = Observed<VaultContents>(vault.contents)
        try await wait("the vault's file") { contents.value?.items.count == 1 }
        XCTAssertEqual(contents.value?.items.first?.info.name, "passport.jpg")
        try await picture("15-vault", VaultView())
        let image = try await vault.image(item: XCTUnwrap(contents.value?.items.first))
        XCTAssertNotNil(image.flatMap { UIImage(data: $0) })
        vault.lock()
        try await wait("the locked vault") { vaultStatus.value is VaultStatusLocked }
        try await picture("16-vault-locked", VaultView())
    }
}
#endif
