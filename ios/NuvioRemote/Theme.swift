import SwiftUI

/// Notflix Launcher's six theme colours (red by default), as in the Android app.
enum Accent: String, CaseIterable, Identifiable {
    case red, blue, green, purple, orange, pink
    var id: String { rawValue }
    var label: String { rawValue.capitalized }
    var color: Color {
        switch self {
        case .red: return Color(hex: 0xE50914)
        case .blue: return Color(hex: 0x2D7FF9)
        case .green: return Color(hex: 0x1DB954)
        case .purple: return Color(hex: 0x8B5CF6)
        case .orange: return Color(hex: 0xF5761A)
        case .pink: return Color(hex: 0xE5197F)
        }
    }
}

/// The Notflix look: near-black, the accent, Inter for text and Bebas Neue for headings.
enum Look {
    static let background = Color(hex: 0x0B0B0D)
    static let surface = Color(hex: 0x18181D)
    static let surfaceHigh = Color(hex: 0x24242D)
    static let muted = Color.white.opacity(0.6)
    static var accent: Color { (Accent(rawValue: UserDefaults.standard.string(forKey: "accent") ?? "") ?? .red).color }

    static func heading(_ size: CGFloat) -> Font { .custom("Bebas Neue", size: size) }
    static func text(_ size: CGFloat, _ weight: Font.Weight = .regular) -> Font { .custom("Inter", size: size).weight(weight) }
}

extension Color {
    init(hex: UInt32) {
        self.init(red: Double((hex >> 16) & 0xff) / 255, green: Double((hex >> 8) & 0xff) / 255, blue: Double(hex & 0xff) / 255)
    }
}

/// A round, filled remote button.
struct PadButton: View {
    let symbol: String
    var size: CGFloat = 64
    var tint: Color = Look.surfaceHigh
    var label: String? = nil
    let action: () -> Void

    var body: some View {
        Button(action: {
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            action()
        }) {
            VStack(spacing: 4) {
                Image(systemName: symbol)
                    .font(.system(size: size * 0.36, weight: .semibold))
                    .frame(width: size, height: size)
                    .background(Circle().fill(tint))
                if let label {
                    Text(label).font(Look.text(11, .medium)).foregroundStyle(Look.muted)
                }
            }
        }
        .buttonStyle(.plain)
        .foregroundStyle(.white)
        .accessibilityLabel(label ?? symbol)
    }
}

/// A poster from a link, with a placeholder while it loads.
struct Poster: View {
    let url: String?
    var title: String = ""
    var ratio: CGFloat = 2.0 / 3.0

    var body: some View {
        Color.clear
            .aspectRatio(ratio, contentMode: .fit)
            .overlay {
                AsyncImage(url: url.flatMap(URL.init(string:))) { phase in
                    switch phase {
                    case .success(let img): img.resizable().scaledToFill()
                    default:
                        ZStack {
                            Look.surfaceHigh
                            Text(title).font(Look.text(13, .semibold)).multilineTextAlignment(.center).padding(8).foregroundStyle(Look.muted)
                        }
                    }
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
    }
}
