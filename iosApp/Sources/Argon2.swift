import Foundation
import Shared
import argon2

/// Turns a vault password into a key, with the reference implementation of Argon2.
final class Argon2: Argon2id {
    func derive(
        password: KotlinByteArray, salt: KotlinByteArray, memoryKiB: Int32, iterations: Int32, parallelism: Int32, length: Int32
    ) -> KotlinByteArray {
        var secret = bytes(password)
        defer { memset_s(&secret, secret.count, 0, secret.count) }
        let salt = bytes(salt)
        var key = [UInt8](repeating: 0, count: Int(length))
        let result = argon2id_hash_raw(
            UInt32(iterations), UInt32(memoryKiB), UInt32(parallelism), secret, secret.count, salt, salt.count, &key, key.count
        )
        // Only wrong parameters, which the shared code has checked, or a lack of memory.
        precondition(result == ARGON2_OK.rawValue, "Argon2 failed: \(result)")
        let answer = KotlinByteArray(size: length)
        for (index, byte) in key.enumerated() { answer.set(index: Int32(index), value: Int8(bitPattern: byte)) }
        return answer
    }

    private func bytes(_ array: KotlinByteArray) -> [UInt8] {
        (0..<array.size).map { UInt8(bitPattern: array.get(index: $0)) }
    }
}
