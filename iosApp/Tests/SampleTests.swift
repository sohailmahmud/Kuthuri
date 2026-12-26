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
        throw Missing(what: "\(what), at \(Router.shared.area) \(Router.shared.path.map(\.title))")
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

    /// Files can be ready while something else is just opening or closing.
    func testFilesAreSharedWhileAnotherSheetIsMoving() async throws {
        let window = UIWindow(windowScene: try scene)
        window.rootViewController = UIViewController()
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        let file = try write("note.txt", Data("Hello".utf8))
        let other = UIViewController()
        window.rootViewController?.present(other, animated: true)
        share([file])
        try await wait("the share sheet over one that was opening") { self.top(window) is UIActivityViewController }
        top(window)?.dismiss(animated: false)
        try await wait("the share sheet to go") { self.top(window) === other }
        // A slow phone has not put it on the screen yet. The system then drops whatever is to be shown over it.
        let place = try XCTUnwrap(other.view.superview)
        other.view.removeFromSuperview()
        other.present(UIViewController(), animated: false)
        XCTAssertNil(other.presentedViewController)
        share([file])
        try await Task.sleep(for: .seconds(1))
        XCTAssertNil(other.presentedViewController)
        place.addSubview(other.view)
        try await wait("the share sheet over one that was not on the screen") { self.top(window) is UIActivityViewController }
        top(window)?.dismiss(animated: false)
        try await wait("the share sheet to go again") { self.top(window) === other }
        other.dismiss(animated: true)
        share([file])
        try await wait("the share sheet after one that was closing") { self.top(window) is UIActivityViewController }
    }

    func testFromSigningInToAFullLibrary() async throws {
        let app = try XCTUnwrap(try scene.windows.first)
        let router = Router.shared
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
        try await picture("3-files", of: app)

        router.sheet = nil
        router.isSelecting = true
        explorer.toggleFile(file: try file("beach.jpg"))
        explorer.toggleFile(file: try file("notes.txt"))
        try await picture("4-selection", of: app)
        let holiday = try XCTUnwrap(listing.value?.folders.first { $0.name == "Holiday" })
        router.sheet = .moving(isCopy: false)
        try await picture("5-move", of: app)
        explorer.putSelected(target: holiday, isCopy: false)
        router.sheet = nil
        router.isSelecting = false
        try await wait("the files to go") { listing.value?.files.count == 3 }
        router.open(holiday)
        try await wait("the moved files") { listing.value?.files.count == 2 }
        let notes = try file("notes.txt")
        try await picture("6-folder-list", of: app)
        explorer.setGrid(grid: true)
        try await picture("6-folder-grid", of: app)

        router.area = .photos
        try await wait("the photos") { listing.value?.files.count == 3 }
        try await picture("7-photos", of: app)
        router.isSelecting = true
        try await picture("7-photos-selecting", of: app)
        router.isSelecting = false
        let jobs = Observed<[TransferJob]>(explorer.jobs)
        let before = jobs.value?.count
        router.viewed = try file("beach.jpg")
        try await picture("8-viewer", of: app)
        explorer.showFile(file: try file("beach.jpg"))
        try await picture("9-details", of: app)
        // Over the details, which stay open.
        explorer.shareFile(file: try file("beach.jpg"))
        try await wait("the share sheet") { self.top(app) is UIActivityViewController }
        try await picture("9b-share", of: app)
        top(app)?.dismiss(animated: false)
        explorer.showFile(file: nil)
        try await Task.sleep(for: .seconds(1))
        router.viewed = nil
        try await wait("what was only looked at to go") { jobs.value?.count == before }

        explorer.download(version: try file("beach.jpg").version)
        try await wait("the download") { jobs.value?.contains { $0.direction == .restore && $0.state == .completed } == true }
        router.sheet = .activity
        try await picture("10-activity", of: app)
        router.sheet = .settings
        try await picture("11-settings", of: app)
        router.sheet = nil
        router.searchText = "h"
        router.area = .search
        // Also in "rather".
        try await wait("what was searched for") { listing.value?.files.count == 2 && listing.value?.folders.count == 1 }
        try await picture("12-search", of: app)
        router.area = .files
        router.show(.trash)
        explorer.trashFile(file: notes)
        try await wait("the trash") { listing.value?.files.count == 1 }
        try await picture("13-trash", of: app)
        try await picture("14-sync", Page(title: "") { SyncView() })
        try await picture("15-storage", dark: true, Page(title: "") { StatisticsScreen() })

        let vault = kuthuri.vault
        let vaultStatus = Observed<any VaultStatus>(vault.status)
        try await wait("the vault") { vaultStatus.value is VaultStatusNotSetUp }
        router.area = .vault
        try await picture("16-vault-new", of: app)
        vault.create(password: "correct horse battery")
        let key = Observed<String>(vault.recoveryKey)
        try await wait("the recovery key") { key.value != nil }
        try await picture("17-recovery-key", of: app)
        vault.recoveryKeyKept()
        vault.addFiles(files: [try photo("passport.jpg", .systemPurple)], areCopies: true)
        let contents = Observed<VaultContents>(vault.contents)
        try await wait("the vault's file") { contents.value?.items.count == 1 }
        XCTAssertEqual(contents.value?.items.first?.info.name, "passport.jpg")
        try await picture("18-vault", of: app)
        let image = try await vault.image(item: XCTUnwrap(contents.value?.items.first))
        XCTAssertNotNil(image.flatMap { UIImage(data: $0) })
        vault.lock()
        try await wait("the locked vault") { vaultStatus.value is VaultStatusLocked }
        try await picture("19-vault-locked", of: app)
        router.reset()
    }
}
#endif
