import Shared
import SwiftUI
import XCTest
@testable import KuthuriApp

/// Opens the screens the way the app does, without an account. The pictures are for looking at; nothing compares them.
@MainActor
final class ScreenTests: XCTestCase {
    func testSignIn() async throws {
        try await picture("sign-in", SignInView())
        // The first page is only for someone who has not begun.
        try await picture("sign-in-large", large: true, SignInView())
    }

    func testExplorer() async throws {
        try await picture("explorer", ExplorerView())
        let router = Router.shared
        router.area = .photos
        try await picture("photos", dark: true, ExplorerView())
        router.area = .search
        try await picture("search", ExplorerView())
        router.path = [.trash]
        router.area = .files
        try await picture("trash", ExplorerView())
        router.reset()
    }

    func testOtherScreens() async throws {
        try await picture("settings", SettingsView())
        try await picture("settings-large", large: true, SettingsView())
        try await picture("activity", ActivityView())
        try await picture("backup", Page(title: "") { BackupsView() })
        try await picture("import", Page(title: "") { ImportsView() })
        try await picture("appearance", dark: true, Page(title: "") { AppearanceView() })
        try await picture("about", Page(title: "") { AboutView() })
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
        try await picture("backup-editor", Page(title: "") { BackupsView() })
        backups.closeEditor()
        XCTAssertNil(draft.value)
    }

    /// Going somewhere tells the shared code what to list.
    func testTheRouterChoosesWhatIsListed() {
        let router = Router.shared
        let state = Observed<ExplorerState>(kuthuri.explorer.state)
        router.reset()
        router.area = .files
        router.show(.favorites)
        XCTAssertEqual(state.value?.tab, .favorites)
        router.path = []
        XCTAssertEqual(state.value?.tab, .files)
        router.searchText = "sun"
        XCTAssertNil(state.value?.search)
        router.area = .search
        XCTAssertEqual(state.value?.search, "sun")
        router.category = .image
        XCTAssertEqual(state.value?.category, .image)
        // What was searched for is still there after a look elsewhere.
        router.area = .photos
        XCTAssertNil(state.value?.search)
        router.area = .search
        XCTAssertEqual(state.value?.search, "sun")
        router.show(.conflicts)
        XCTAssertEqual(state.value?.conflictsOnly, true)
        XCTAssertNil(state.value?.search)
        router.reset()
        router.area = .files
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
