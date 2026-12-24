import SwiftUI
import XCTest

/// Pictures are for looking at. Nothing compares them.
@MainActor
extension XCTestCase {
    var scene: UIWindowScene {
        get throws { try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first) }
    }

    /// Shows a screen on its own, the way the app does.
    func picture(_ name: String, dark: Bool = false, large: Bool = false, _ view: some View) async throws {
        let window = UIWindow(windowScene: try scene)
        window.rootViewController = UIHostingController(rootView: view.dynamicTypeSize(large ? .accessibility3 : .large))
        window.overrideUserInterfaceStyle = dark ? .dark : .light
        window.makeKeyAndVisible()
        try await picture(name, of: window)
        window.isHidden = true
    }

    func picture(_ name: String, of window: UIWindow) async throws {
        // Until it has loaded and stopped moving.
        try await Task.sleep(for: .seconds(1.5))
        let picture = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
            window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        guard let directory = ProcessInfo.processInfo.environment["SCREENSHOTS"] else { return }
        try FileManager.default.createDirectory(atPath: directory, withIntermediateDirectories: true)
        try XCTUnwrap(picture.pngData()).write(to: URL(fileURLWithPath: "\(directory)/\(name).png"))
    }
}
