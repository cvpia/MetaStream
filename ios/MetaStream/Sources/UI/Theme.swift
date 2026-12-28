import SwiftUI
import UIKit

extension Color {
    init(hex: String, fallback: UIColor? = nil) {
        var s = hex.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.hasPrefix("#") { s.removeFirst() }
        if s.count == 6, let v = UInt64(s, radix: 16) {
            self.init(red: Double((v >> 16) & 0xFF) / 255.0, green: Double((v >> 8) & 0xFF) / 255.0, blue: Double(v & 0xFF) / 255.0)
            return
        }
        if s.count == 8, let v = UInt64(s, radix: 16) {
            self.init(red: Double((v >> 16) & 0xFF) / 255.0, green: Double((v >> 8) & 0xFF) / 255.0, blue: Double(v & 0xFF) / 255.0, opacity: Double((v >> 24) & 0xFF) / 255.0)
            return
        }
        if let fb = fallback {
            self.init(uiColor: fb)
        } else {
            self.init(red: 0, green: 0.78, blue: 0.63)
        }
    }
}

struct ThemeColors {
    let ui: UIState
    let accent: Color
    let accentHex: String
    let glass: Bool
    let light: Bool
    let bgColorHex: String

    static let accentOptions = ["#00c8a0", "#22b8cf", "#4c6ef5", "#7c5cff", "#e64980", "#ff7a45", "#f5b800", "#40c057"]
    static let ok = Color(red: 0x30/255, green: 0xA4/255, blue: 0x6C/255)
    static let warn = Color(red: 0xF5/255, green: 0xA5/255, blue: 0x24/255)
    static let danger = Color(red: 0xE5/255, green: 0x48/255, blue: 0x4D/255)

    init(ui: UIState) {
        self.ui = ui
        var acc = ui.accent.trimmingCharacters(in: .whitespaces)
        if !acc.hasPrefix("#") || acc.count != 7 { acc = "#00c8a0" }
        self.accent = Color(hex: acc)
        self.accentHex = acc
        self.glass = !(ui.bgImage ?? "").trimmingCharacters(in: .whitespaces).isEmpty

        let bgc = ui.bgColor?.trimmingCharacters(in: .whitespaces).lowercased() ?? ""
        self.bgColorHex = bgc.range(of: "^#[0-9a-f]{6}$", options: .regularExpression) != nil ? bgc : ""

        if glass {
            self.light = ui.theme == "light" ? true : (ui.theme == "dark" ? false : UITraitCollection.current.userInterfaceStyle == .light)
        } else if !self.bgColorHex.isEmpty {
            var v: UInt64 = 0
            Scanner(string: String(bgc.dropFirst())).scanHexInt64(&v)
            let r = Double((v >> 16) & 0xFF) / 255.0, g = Double((v >> 8) & 0xFF) / 255.0, b = Double(v & 0xFF) / 255.0
            self.light = (0.2126 * r + 0.7152 * g + 0.0722 * b) > 0.52
        } else {
            if ui.theme == "light" { self.light = true }
            else if ui.theme == "dark" { self.light = false }
            else { self.light = UITraitCollection.current.userInterfaceStyle == .light }
        }
    }

    var bg: Color {
        if glass { return Color.clear }
        if !bgColorHex.isEmpty { return Color(hex: bgColorHex) }
        return light ? Color(hex: "#F2F5F8") : Color(hex: "#0B0F14")
    }

    var panel: Color {
        if glass { return light ? Color.white.opacity(0.35) : Color(hex: "#141A26").opacity(0.28) }
        if !bgColorHex.isEmpty {
            return light ? Color.white.opacity(0.85) : Color(hex: "#141821").opacity(0.8)
        }
        return light ? .white : Color(hex: "#131A22")
    }

    var panel2: Color {
        if glass { return light ? Color.white.opacity(0.47) : Color.white.opacity(0.16) }
        return light ? Color(hex: "#E9EEF3") : Color(hex: "#1B2531")
    }

    var text: Color {
        if glass { return light ? Color(hex: "#0E1726") : Color(hex: "#F7F9FD") }
        if !bgColorHex.isEmpty { return light ? Color(hex: "#131A26") : Color(hex: "#EEF2F9") }
        return light ? Color(hex: "#111A22") : Color(hex: "#E9EEF4")
    }

    var muted: Color {
        if glass { return light ? Color(hex: "#47566F") : Color(hex: "#B6C0D2") }
        if !bgColorHex.isEmpty { return light ? Color(hex: "#64718A") : Color(hex: "#8390A5") }
        return light ? Color(hex: "#5D6B7A") : Color(hex: "#8A97A6")
    }

    var border: Color {
        if glass { return light ? Color.white.opacity(0.6) : Color.white.opacity(0.24) }
        if !bgColorHex.isEmpty { return light ? Color.black.opacity(0.08) : Color.white.opacity(0.09) }
        return light ? Color(hex: "#D5DDE6") : Color(hex: "#233040")
    }

    var ok: Color { ThemeColors.ok }
    var warn: Color { ThemeColors.warn }
    var danger: Color { ThemeColors.danger }

    var colorScheme: ColorScheme { light ? .light : .dark }
}

struct GlassCardModifier: ViewModifier {
    let theme: ThemeColors
    let radius: CGFloat
    let pad: CGFloat

    func body(content: Content) -> some View {
        content
            .padding(pad)
            .background(
                ZStack {
                    if theme.glass {
                        RoundedRectangle(cornerRadius: radius, style: .continuous)
                            .fill(.ultraThinMaterial)
                        RoundedRectangle(cornerRadius: radius, style: .continuous)
                            .fill(theme.panel)
                    } else {
                        RoundedRectangle(cornerRadius: radius, style: .continuous)
                            .fill(theme.panel)
                    }
                }
            )
            .overlay(
                RoundedRectangle(cornerRadius: radius, style: .continuous)
                    .stroke(theme.border, lineWidth: 1)
            )
    }
}

extension View {
    func glassCard(_ theme: ThemeColors, radius: CGFloat = 14, pad: CGFloat = 14) -> some View {
        modifier(GlassCardModifier(theme: theme, radius: radius, pad: pad))
    }
}

struct AppBackground: View {
    let theme: ThemeColors
    @State private var bgImageData: UIImage?

    var body: some View {
        GeometryReader { geo in
            ZStack {
                theme.bg.ignoresSafeArea()
                if theme.glass, let path = theme.ui.bgImage, !path.isEmpty {
                    CachedImageView(path: path, contentMode: .fill, showPlaceholder: false)
                        .frame(width: geo.size.width, height: geo.size.height)
                        .clipped()
                        .overlay(
                            LinearGradient(
                                colors: theme.light
                                    ? [Color.white.opacity(0.45), Color.white.opacity(0.58)]
                                    : [Color(hex: "#0B1016").opacity(0.62), Color(hex: "#0B1016").opacity(0.75)],
                                startPoint: .top, endPoint: .bottom
                            )
                        )
                }
                if theme.glass {
                    Circle()
                        .fill(theme.accent.opacity(0.16))
                        .frame(width: min(geo.size.width, geo.size.height) * 0.8)
                        .blur(radius: 90)
                        .position(x: geo.size.width * 0.85, y: 60)
                }
            }
        }
        .ignoresSafeArea()
    }
}
