package app.kuthuri.domain

import kotlinx.coroutines.flow.StateFlow

sealed interface AuthState {
    data object Initializing : AuthState

    data class WaitPhoneNumber(
        /** True when the previous session was ended from outside this app, for example revoked on another device. */
        val sessionWasRevoked: Boolean = false,
    ) : AuthState

    data class WaitCode(val phoneNumber: String) : AuthState

    data class WaitPassword(val hint: String) : AuthState

    data object WaitEmailAddress : AuthState

    data class WaitEmailCode(val emailPattern: String) : AuthState

    /** The [link] must be shown as a QR code and scanned from an already signed-in device. */
    data class WaitQrScan(val link: String) : AuthState

    data object Ready : AuthState

    data object SigningOut : AuthState

    data class Failed(val message: String) : AuthState
}

class AuthException(message: String) : Exception(message)

/** Sign-in steps. Each call throws [AuthException] when rejected; progress is reported through [state]. */
interface AuthGateway {
    val state: StateFlow<AuthState>

    suspend fun submitPhoneNumber(phoneNumber: String)

    suspend fun submitCode(code: String)

    suspend fun submitPassword(password: String)

    suspend fun submitEmailAddress(address: String)

    suspend fun submitEmailCode(code: String)

    suspend fun requestQrSignIn()

    /** Ends the session, or abandons an unfinished sign-in. Either way the first step follows. */
    suspend fun signOut()
}
