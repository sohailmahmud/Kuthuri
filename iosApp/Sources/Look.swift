import SwiftUI

extension Color {
    /// The green of the app's icon. Also the accent color in Assets.xcassets.
    static let brand = Color("AccentColor")
    /// On top of `brand`.
    static let onBrand = Color(light: .white, dark: UIColor(red: 0.02, green: 0.13, blue: 0.11, alpha: 1))
    static let door = Color(red: 0.122, green: 0.294, blue: 0.271)
    static let deep = Color(red: 0.078, green: 0.220, blue: 0.196)
    static let cream = Color(red: 0.953, green: 0.890, blue: 0.722)

    init(light: UIColor, dark: UIColor) {
        self.init(uiColor: UIColor { $0.userInterfaceStyle == .dark ? dark : light })
    }
}

/// The one action that matters most on a screen, or one less important beside it.
struct BigButton: ButtonStyle {
    enum Kind { case main, quiet, onDoor }
    var kind = Kind.main
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.body.weight(kind == .quiet ? .medium : .semibold))
            .multilineTextAlignment(.center)
            .padding(.horizontal, 20)
            .padding(.vertical, 8)
            .frame(maxWidth: 440, minHeight: 50)
            .foregroundStyle(kind == .main ? Color.onBrand : kind == .onDoor ? Color.deep : Color.accentColor)
            .background(kind == .main ? Color.accentColor : kind == .onDoor ? Color.cream : Color.clear, in: Capsule())
            .contentShape(Capsule())
            .opacity(!isEnabled ? 0.4 : configuration.isPressed ? 0.7 : 1)
    }
}

/// A white symbol on a colored square, as in the system's settings.
struct SettingLabel: View {
    let title: String
    let symbol: String
    let color: Color
    var note: String?

    init(_ title: String, _ symbol: String, _ color: Color, note: String? = nil) {
        (self.title, self.symbol, self.color, self.note) = (title, symbol, color, note)
    }

    var body: some View {
        Label {
            VStack(alignment: .leading, spacing: 2) {
                Text(title).foregroundStyle(Color.primary)
                if let note { Note(note) }
            }
        } icon: {
            Image(systemName: symbol)
                .font(.system(size: 15, weight: .medium))
                .foregroundStyle(.white)
                .frame(width: 30, height: 30)
                .background(color, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
        }
    }
}

/// A doorway with rounded top: the app's mark, drawn large.
struct Arch: Shape {
    func path(in rect: CGRect) -> Path {
        let radius = rect.width / 2
        return Path { path in
            path.move(to: CGPoint(x: rect.minX, y: rect.maxY))
            path.addLine(to: CGPoint(x: rect.minX, y: rect.minY + radius))
            path.addArc(center: CGPoint(x: rect.midX, y: rect.minY + radius), radius: radius, startAngle: .degrees(180), endAngle: .degrees(0), clockwise: false)
            path.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY))
            path.closeSubpath()
        }
    }
}

/// Behind the welcome screen and the locked vault.
struct Doorway: View {
    let wall: Color
    let frame: Color
    let inside: Color

    var body: some View {
        GeometryReader { space in
            let width = min(space.size.width * 0.72, 340)
            ZStack(alignment: .top) {
                Arch().fill(frame).frame(width: width, height: space.size.height * 0.72).padding(.top, space.size.height * 0.2)
                Arch().fill(inside)
                    .frame(width: width * 0.72, height: space.size.height * 0.72 - width * 0.14)
                    .padding(.top, space.size.height * 0.2 + width * 0.14)
            }
            .frame(maxWidth: .infinity)
        }
        // The sides stay clear of an iPad's sidebar, so that the door is behind what is written on it.
        .ignoresSafeArea(edges: .vertical)
        .background { wall.ignoresSafeArea() }
        .accessibilityHidden(true)
    }
}

/// Shown where there is nothing yet, with what to do about it.
struct EmptyPage<Actions: View>: View {
    let title: String
    let text: String
    @ViewBuilder let actions: Actions

    var body: some View {
        // Scrolls, because large text may need more than the screen.
        GeometryReader { space in
            ScrollView {
                VStack(spacing: 12) {
                    ZStack(alignment: .bottom) {
                        Arch().fill(Color.accentColor.opacity(0.18)).frame(width: 84, height: 98)
                        Arch().fill(Color.accentColor).frame(width: 48, height: 64)
                    }
                    .padding(.bottom, 8)
                    .accessibilityHidden(true)
                    Text(title).font(.title2.bold()).accessibilityAddTraits(.isHeader)
                    Text(text).foregroundStyle(.secondary)
                    actions
                }
                .multilineTextAlignment(.center)
                .padding(32)
                .frame(maxWidth: .infinity, minHeight: space.size.height)
            }
        }
    }
}

extension EmptyPage where Actions == EmptyView {
    init(title: String, text: String) { self.init(title: title, text: text) { EmptyView() } }
}

struct Bar: View {
    let done: Double
    var body: some View { ProgressView(value: min(max(done, 0), 1)).tint(.accentColor) }
}
