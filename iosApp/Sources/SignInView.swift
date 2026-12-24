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
    /// Past the first page, which explains what the app does.
    @State private var hasBegun = false

    private var isBusy: Bool { busy.value ?? false }

    /// An error belongs to the step that caused it.
    private var error: String? {
        guard let failure = failure.value, let state = state.value, (failure.step as? NSObject)?.isEqual(state) == true else { return nil }
        return failure.message
    }

    var body: some View {
        Group {
            if let first = state.value as? AuthStateWaitPhoneNumber, !hasBegun, !first.sessionWasRevoked { welcome } else { steps }
        }
        .sheet(isPresented: $isShowingAbout) { Page(title: "About") { AboutView() } }
    }

    private var welcome: some View {
        ZStack {
            Doorway(wall: .deep, frame: .door, inside: .cream)
            GeometryReader { space in
                ScrollView {
                    VStack(spacing: 0) {
                        Spacer(minLength: space.size.height * 0.3)
                        VStack(spacing: 14) {
                            Text("Your files, in a room of your own").font(.title.bold()).accessibilityAddTraits(.isHeader)
                            Text(disclosure).font(.callout).foregroundStyle(.white.opacity(0.85))
                            Button("Continue with Telegram") { hasBegun = true }.buttonStyle(BigButton(kind: .onDoor)).padding(.top, 6)
                            HStack(spacing: 28) {
                                Button("Use a QR code") {
                                    hasBegun = true
                                    kuthuri.signIn.useQrCode()
                                }
                                .disabled(isBusy)
                                Button("About") { isShowingAbout = true }
                            }
                            .foregroundStyle(Color.cream)
                            .frame(minHeight: 44)
                        }
                        .padding(.horizontal, 24)
                        .padding(.top, 70)
                        .padding(.bottom, 12)
                        .frame(maxWidth: .infinity)
                        .background {
                            LinearGradient(stops: [.init(color: .deep.opacity(0), location: 0), .init(color: .deep, location: 0.16)], startPoint: .top, endPoint: .bottom)
                                .padding(.bottom, -200)
                        }
                    }
                    .foregroundStyle(.white)
                    .multilineTextAlignment(.center)
                    .frame(minHeight: space.size.height)
                }
            }
        }
        .preferredColorScheme(.dark)
    }

    private var steps: some View {
        NavigationStack {
            Form {
                step
                if let error { Section { Problem(error) } }
                Section {
                    if state.value is AuthStateWaitPhoneNumber {
                        Button("Use a QR code") { kuthuri.signIn.useQrCode() }.disabled(isBusy)
                    } else {
                        Button("Start over") { kuthuri.signIn.startOver() }.disabled(isBusy)
                    }
                    Button("About") { isShowingAbout = true }
                }
            }
            .navigationTitle(title)
        }
    }

    private var title: String {
        switch state.value {
        case is AuthStateWaitPhoneNumber: return "Your number"
        case is AuthStateWaitCode, is AuthStateWaitEmailCode: return "Enter the code"
        case is AuthStateWaitPassword: return "Your password"
        case is AuthStateWaitEmailAddress: return "Your email"
        case is AuthStateWaitQrScan: return "Scan to sign in"
        default: return "Sign in"
        }
    }

    @ViewBuilder private var step: some View {
        switch state.value {
        case let step as AuthStateWaitPhoneNumber:
            if step.sessionWasRevoked {
                Section { Problem("Your Telegram session was ended, for example from another device. Sign in again to continue. Files waiting to upload are still here.") }
            }
            Entry(
                explanation: "Telegram sends a code to your other devices, or by SMS. The number goes to Telegram only. Kuthuri has no server of its own.",
                label: "Phone number with country code", type: .telephoneNumber, keyboard: .phonePad, isBusy: isBusy
            ) { kuthuri.signIn.sendPhoneNumber(text: $0) }
        case let step as AuthStateWaitCode:
            Entry(explanation: "Telegram sent it for \(step.phoneNumber).", label: "Code", type: .oneTimeCode, keyboard: .numberPad, isBusy: isBusy) {
                kuthuri.signIn.sendCode(text: $0)
            }
        case let step as AuthStateWaitPassword:
            Entry(
                explanation: "This account has two-step verification.\(step.hint.isEmpty ? "" : " Hint: \(step.hint)")",
                label: "Password", type: .password, keyboard: .default, isBusy: isBusy
            ) { kuthuri.signIn.sendPassword(text: $0) }
        case is AuthStateWaitEmailAddress:
            Entry(explanation: "Telegram needs an email address for sign-in codes.", label: "Email address", type: .emailAddress, keyboard: .emailAddress, isBusy: isBusy) {
                kuthuri.signIn.sendEmailAddress(text: $0)
            }
        case let step as AuthStateWaitEmailCode:
            Entry(explanation: "It was sent to \(step.emailPattern).", label: "Code", type: .oneTimeCode, keyboard: .numberPad, isBusy: isBusy) {
                kuthuri.signIn.sendEmailCode(text: $0)
            }
        case let step as AuthStateWaitQrScan:
            Section { QrCode(text: step.link) } footer: {
                Text("On a phone that is signed in to Telegram, open Settings, then Devices, then Link Desktop Device, and scan this code.")
            }
        case let step as AuthStateFailed:
            if error == nil { Section { Problem(step.message) } }
        default: Section { ProgressView().frame(maxWidth: .infinity) }
        }
    }
}

private struct Entry: View {
    let explanation: String
    let label: String
    let type: UITextContentType
    let keyboard: UIKeyboardType
    let isBusy: Bool
    let onSubmit: (String) -> Void
    @State private var text = ""

    /// Spaces are only meaningful in passwords.
    private var entered: String { type == .password ? text : text.filter { !$0.isWhitespace } }

    var body: some View {
        Section {
            Group {
                if type == .password { SecureField(label, text: $text) } else { TextField(label, text: $text) }
            }
            .font(.title3)
            .textContentType(type)
            .keyboardType(keyboard)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .onSubmit(submit)
        } footer: { Text(explanation) }
        Section {
            Button("Continue", action: submit).buttonStyle(BigButton()).disabled(entered.isEmpty || isBusy).frame(maxWidth: .infinity)
                .listRowInsets(EdgeInsets())
                .listRowBackground(Color.clear)
        }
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
