import Shared
import XCTest
@testable import KuthuriApp

/// What the shared code's own tests cannot reach, because the app brings it.
final class BridgeTests: XCTestCase {
    private func bytes(_ text: String) -> KotlinByteArray {
        let array = KotlinByteArray(size: Int32(text.utf8.count))
        for (index, byte) in text.utf8.enumerated() { array.set(index: Int32(index), value: Int8(bitPattern: byte)) }
        return array
    }

    /// The Argon2 reference implementation: argon2id, v=19, t=2, m=65536, p=1. The Android app is tested with the same one.
    func testArgon2MatchesThePublishedTestVector() {
        let key = Argon2().derive(
            password: bytes("password"), salt: bytes("somesalt"), memoryKiB: 65_536, iterations: 2, parallelism: 1, length: 32
        )
        let hex = (0..<key.size).map { String(format: "%02x", UInt8(bitPattern: key.get(index: $0))) }.joined()
        XCTAssertEqual(hex, "09316115d5cf24ed5a15a31a3ba326e5cf32edc24702987c02b6566f61913cf7")
    }

    /// Launching opened the database, the Keychain and TDLib, and TDLib asks who is there. Needs no account.
    func testTheAppReachesSignIn() {
        let ready = expectation(for: NSPredicate { _, _ in
            String(describing: AppDelegate.kuthuri.auth.state.value).contains("WaitPhoneNumber")
        }, evaluatedWith: nil)
        wait(for: [ready], timeout: 30)
    }

    /// What the system shows of a backup that goes on after the user left the app.
    @available(iOS 26.0, *)
    func testAContinuedBackupIsPutIntoWords() {
        func words(_ files: Int32, _ total: Int32, isImport: Bool = false, isWaiting: Bool = false) -> [String] {
            let asked = AskedProgress(share: 0, files: files, totalFiles: total, isImport: isImport, isWaiting: isWaiting)
            return [asked.title, asked.subtitle]
        }
        XCTAssertEqual(words(0, 0), ["Backup", "Looking for new files"])
        XCTAssertEqual(words(3, 20, isImport: true), ["Import", "3 of 20 files"])
        XCTAssertEqual(words(3, 20, isWaiting: true), ["Backup", "Continues when it can"])
        XCTAssertTrue((Bundle.main.object(forInfoDictionaryKey: "BGTaskSchedulerPermittedIdentifiers") as? [String] ?? []).contains(ContinuedBackup.identifier))
    }
}
