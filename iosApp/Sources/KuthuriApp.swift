import Shared
import SwiftUI

final class AppDelegate: NSObject, UIApplicationDelegate {
    private(set) static var kuthuri: Kuthuri!

    func application(
        _ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        let info = Bundle.main.infoDictionary ?? [:]
        let kuthuri = Kuthuri(
            apiId: Int32(info["TelegramApiId"] as? String ?? "") ?? 0,
            apiHash: info["TelegramApiHash"] as? String ?? "",
            version: info["CFBundleShortVersionString"] as? String ?? "",
            tdlib: TdLibrary(),
            argon2id: Argon2()
        )
        kuthuri.start()
        Self.kuthuri = kuthuri
        return true
    }
}

/// A stand-in that shows that everything below the screens is running. The screens themselves are not built yet.
@main
struct KuthuriApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            TimelineView(.periodic(from: .now, by: 1)) { _ in
                VStack(spacing: 12) {
                    Text("Kuthuri").font(.largeTitle)
                    Text(String(describing: AppDelegate.kuthuri.auth.state.value))
                    Text(String(describing: AppDelegate.kuthuri.coordinator.status.value))
                }
                .padding()
            }
        }
        .onChange(of: phase) { new in
            if new == .background { AppDelegate.kuthuri.background.leftScreen() }
        }
    }
}
