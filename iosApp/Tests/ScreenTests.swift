import Shared
import SwiftUI
import XCTest
@testable import KuthuriApp

/// Opens the screens the way the app does, without an account. The pictures are for looking at; nothing compares them.
@MainActor
final class ScreenTests: XCTestCase {
    private func show(_ name: String, dark: Bool = false, large: Bool = false, _ view: some View) async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: view.dynamicTypeSize(large ? .accessibility3 : .large))
        window.overrideUserInterfaceStyle = dark ? .dark : .light
        window.makeKeyAndVisible()
        try await Task.sleep(for: .seconds(1))
        let picture = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
            window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        window.isHidden = true
        if let directory = ProcessInfo.processInfo.environment["SCREENSHOTS"] {
            try FileManager.default.createDirectory(atPath: directory, withIntermediateDirectories: true)
            try XCTUnwrap(picture.pngData()).write(to: URL(fileURLWithPath: "\(directory)/\(name).png"))
        }
    }

    func testSignIn() async throws {
        try await show("sign-in", SignInView())
        try await show("sign-in-large", large: true, SignInView())
    }

    func testExplorer() async throws {
        try await show("explorer", ExplorerView())
        kuthuri.explorer.open(tab: .photos)
        try await show("photos", dark: true, ExplorerView())
        kuthuri.explorer.open(tab: .files)
    }

    func testOtherScreens() async throws {
        try await show("vault", VaultView())
        try await show("backup", BackupsView())
        try await show("import", ImportsView())
        try await show("sync", SyncView())
        try await show("storage", StatisticsScreen())
        try await show("appearance", dark: true, AppearanceView())
        try await show("about", AboutView())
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
        try await show("backup-editor", BackupsView())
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
