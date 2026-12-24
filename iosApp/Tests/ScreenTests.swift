import Shared
import SwiftUI
import XCTest
@testable import KuthuriApp

/// Opens the screens the way the app does, without an account. The pictures are for looking at; nothing compares them.
@MainActor
final class ScreenTests: XCTestCase {
    func testSignIn() async throws {
        try await picture("sign-in", SignInView())
        try await picture("sign-in-large", large: true, SignInView())
    }

    func testExplorer() async throws {
        try await picture("explorer", ExplorerView())
        kuthuri.explorer.open(tab: .photos)
        try await picture("photos", dark: true, ExplorerView())
        kuthuri.explorer.open(tab: .files)
    }

    func testOtherScreens() async throws {
        try await picture("vault", VaultView())
        try await picture("backup", BackupsView())
        try await picture("import", ImportsView())
        try await picture("sync", SyncView())
        try await picture("storage", StatisticsScreen())
        try await picture("appearance", dark: true, AppearanceView())
        try await picture("about", AboutView())
    }

    /// The choices reach the shared draft, and Swift sees it change.
    func testABackupCanBeEdited() async throws {
        let backups = kuthuri.backups
        let draft = Observed<BackupProfile>(backups.draft)
        XCTAssertNil(draft.value)
        backups.create(name: "Photos")
        XCTAssertEqual(draft.value?.name, "Photos")
        backups.rename(name: "Camera")
        backups.setHours(hours: 24)
        backups.toggleCategory(category: .image)
        backups.setExcluded(text: ".*\n\n *.tmp ")
        XCTAssertEqual(draft.value?.name, "Camera")
        XCTAssertEqual(draft.value?.hours, 24)
        XCTAssertEqual(draft.value?.filter.categories, [.image])
        XCTAssertEqual(draft.value?.filter.exclude, [".*", "*.tmp"])
        try await picture("backup-editor", BackupsView())
        backups.closeEditor()
        XCTAssertNil(draft.value)
    }

    /// The names of the shared code's types are only checked when a screen first looks at them.
    func testSwiftRecognisesWhatFlowsHold() {
        XCTAssertNotNil(Observed<any AuthState>(kuthuri.auth.state).value)
        XCTAssertNotNil(Observed<any StorageStatus>(kuthuri.coordinator.status).value)
        XCTAssertNotNil(Observed<ExplorerState>(kuthuri.explorer.state).value)
        XCTAssertEqual(Observed<Bool>(kuthuri.vault.isBusy).value, false)
    }

    func testTheLegalTextsAreInTheApp() {
        for name in ["privacy-policy", "licenses"] { XCTAssertNotNil(Bundle.main.url(forResource: name, withExtension: "md")) }
    }
}
