import CoreImage.CIFilterBuiltins
import Shared
import SwiftUI

let disclosure = """
Kuthuri uses the Telegram API and needs a Telegram account. It is an independent app, not made by Telegram.

Your files are kept in a private channel in your own Telegram account. They are not end-to-end encrypted: Telegram can \
technically read them. Kuthuri has no server of its own.
"""

struct SignInView: View {
    @StateObject private var state = Observed<any AuthState>(kuthuri.signIn.state)
    @StateObject private var busy = Observed<Bool>(kuthuri.signIn.busy)
    @StateObject private var failure = Observed<SignInModel.StepError>(kuthuri.signIn.error)
    @State private var isShowingAbout = false

    private var isBusy: Bool { busy.value ?? false }

    /// An error belongs to the step that caused it.
    private var error: String? {
        guard let failure = failure.value, let state = state.value, (failure.step as? NSObject)?.isEqual(state) == true else { return nil }
        return failure.message
    }

    var body: some View {
        NavigationStack {
            Form {
                Section { step } footer: { if let error { Problem(error) } }
                Section {
                    if !(state.value is AuthStateWaitPhoneNumber) {
                        Button("Start over") { kuthuri.signIn.startOver() }.disabled(isBusy)
                    }
                    Button("About") { isShowingAbout = true }
                }
            }
            .navigationTitle("Sign in with Telegram")
            .navigationBarTitleDisplayMode(.inline)
        }
        .sheet(isPresented: $isShowingAbout) { AboutView() }
    }

    @ViewBuilder private var step: some View {
        switch state.value {
        case let step as AuthStateWaitPhoneNumber:
            if step.sessionWasRevoked {
                Problem("Your Telegram session was ended, for example from another device. Sign in again to continue. Files waiting to upload are still here.")
            }
            Text(disclosure)
            Entry(label: "Phone number with country code", type: .telephoneNumber, keyboard: .phonePad, isBusy: isBusy) {
                kuthuri.signIn.sendPhoneNumber(text: $0)
            }
            Button("Sign in with a QR code") { kuthuri.signIn.useQrCode() }.disabled(isBusy)
        case let step as AuthStateWaitCode:
            Text("Enter the code Telegram sent for \(step.phoneNumber).")
            Entry(label: "Code", type: .oneTimeCode, keyboard: .numberPad, isBusy: isBusy) { kuthuri.signIn.sendCode(text: $0) }
        case let step as AuthStateWaitPassword:
            Text("This account has two-step verification.")
            if !step.hint.isEmpty { Text("Hint: \(step.hint)") }
            Entry(label: "Password", type: .password, keyboard: .default, isBusy: isBusy) { kuthuri.signIn.sendPassword(text: $0) }
        case is AuthStateWaitEmailAddress:
            Text("Telegram needs an email address for sign-in codes.")
            Entry(label: "Email address", type: .emailAddress, keyboard: .emailAddress, isBusy: isBusy) {
                kuthuri.signIn.sendEmailAddress(text: $0)
            }
        case let step as AuthStateWaitEmailCode:
            Text("Enter the code sent to \(step.emailPattern).")
            Entry(label: "Code", type: .oneTimeCode, keyboard: .numberPad, isBusy: isBusy) { kuthuri.signIn.sendEmailCode(text: $0) }
        case let step as AuthStateWaitQrScan:
            Text("On a phone that is signed in to Telegram, open Settings, then Devices, then Link Desktop Device, and scan this code.")
            QrCode(text: step.link)
        case let step as AuthStateFailed:
            if error == nil { Problem(step.message) }
        default: ProgressView()
        }
    }
}

private struct Entry: View {
    let label: String
    let type: UITextContentType
    let keyboard: UIKeyboardType
    let isBusy: Bool
    let onSubmit: (String) -> Void
    @State private var text = ""

    /// Spaces are only meaningful in passwords.
    private var entered: String { type == .password ? text : text.filter { !$0.isWhitespace } }

    var body: some View {
        Group {
            if type == .password { SecureField(label, text: $text) } else { TextField(label, text: $text) }
        }
        .textContentType(type)
        .keyboardType(keyboard)
        .textInputAutocapitalization(.never)
        .autocorrectionDisabled()
        .onSubmit(submit)
        Button("Next", action: submit).disabled(entered.isEmpty || isBusy)
    }

    private func submit() {
        if !entered.isEmpty && !isBusy { onSubmit(entered) }
    }
}

private struct QrCode: View {
    let text: String

    var body: some View {
        if let image {
            Image(decorative: image, scale: 1)
                .interpolation(.none)
                .resizable()
                .scaledToFit()
                .frame(maxWidth: 260)
                .padding(16)
                .background(.white)
                .frame(maxWidth: .infinity)
                .accessibilityElement()
                .accessibilityLabel("Telegram sign-in QR code")
        }
    }

    private var image: CGImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        return filter.outputImage.flatMap { CIContext().createCGImage($0, from: $0.extent) }
    }
}
