import Shared
import SwiftUI

final class AppDelegate: NSObject, UIApplicationDelegate {
    private(set) static var kuthuri: Kuthuri!
    /// A `ContinuedBackup`, where there is one.
    private var continued: AnyObject?

    func application(
        _ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        let info = Bundle.main.infoDictionary ?? [:]
        #if SAMPLE
        // Only in builds for ScreenTests.
        let telegram = SampleTelegram()
        #else
        let telegram = TdLibrary()
        #endif
        let kuthuri = Kuthuri(
            apiId: Int32(info["TelegramApiId"] as? String ?? "") ?? 0,
            apiHash: info["TelegramApiHash"] as? String ?? "",
            version: info["CFBundleShortVersionString"] as? String ?? "",
            tdlib: telegram,
            argon2id: Argon2()
        )
        kuthuri.start()
        Self.kuthuri = kuthuri
        if #available(iOS 26.0, *) { continued = ContinuedBackup() }
        return true
    }
}

@main
struct KuthuriApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @Environment(\.scenePhase) private var phase
    @AppStorage(Theme.key) private var theme = Theme.system

    var body: some Scene {
        WindowGroup { Root().tint(.brand).preferredColorScheme(theme.scheme) }
            .onChange(of: phase) { new in
                switch new {
                case .active: kuthuri.appeared()
                case .background: kuthuri.leftScreen()
                default: break
                }
            }
    }
}

private struct Root: View {
    @StateObject private var auth = Observed<any AuthState>(kuthuri.auth.state)
    @StateObject private var status = Observed<any StorageStatus>(kuthuri.coordinator.status)
    @State private var isShowingAbout = false

    var body: some View {
        if let problem = kuthuri.problem {
            Text(problem).padding(24)
        } else {
            switch auth.value {
            case nil, is AuthStateInitializing: Progress(text: "Connecting to Telegram…")
            case is AuthStateSigningOut: Progress(text: "Signing out…")
            case is AuthStateReady: storage
            default: SignInView()
            }
        }
    }

    @ViewBuilder private var storage: some View {
        switch status.value {
        case is StorageStatusReady: ExplorerView()
        case is StorageStatusBuildingIndex: Progress(text: "Reading your stored files…")
        case let failed as StorageStatusFailed:
            EmptyPage(title: "No connection to your files", text: failed.message) {
                Button("Try again") { kuthuri.coordinator.retry() }.buttonStyle(BigButton()).padding(.top, 12)
                Button("About") { isShowingAbout = true }.buttonStyle(BigButton(kind: .quiet))
            }
            .sheet(isPresented: $isShowingAbout) { Page(title: "About") { AboutView() } }
        default: Progress(text: "Finding your storage channel…")
        }
    }
}

private struct Progress: View {
    let text: String

    var body: some View {
        VStack(spacing: 24) {
            ProgressView()
            Text(text).foregroundStyle(.secondary)
        }
        .padding(24)
    }
}
