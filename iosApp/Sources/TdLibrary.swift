import Shared
import TDJson

/// Passes the shared code's calls on to TDLib.
final class TdLibrary: TdJson {
    func createClient() -> Int32 { td_create_client_id() }

    func send(clientId: Int32, request: String) { td_send(clientId, request) }

    // TDLib keeps an answer only until the next call from the same thread. String makes a copy.
    func receive(timeoutSeconds: Double) -> String? { td_receive(timeoutSeconds).map { String(cString: $0) } }

    func execute(request: String) -> String? { td_execute(request).map { String(cString: $0) } }
}
