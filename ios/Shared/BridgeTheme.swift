import SwiftUI
import UIKit

/// Unified green-and-white design tokens for WeChatBridge iOS (App + Share Extensions).
/// Follows Apple's Liquid Glass principle: crisp opaque surfaces for content,
/// adaptive translucent glass reserved strictly for floating control layers.
public enum BridgeColor {
    /// Brand green matching Assets.xcassets AccentColor (#07C160 light / #28CE75 dark).
    /// Defined programmatically so Share Extensions render the exact same brand green
    /// without bundling the app's AccentColor asset.
    public static let brand = Color(uiColor: UIColor { traits in
        if traits.userInterfaceStyle == .dark {
            return UIColor(red: 0.157, green: 0.808, blue: 0.459, alpha: 1.0)
        }
        return UIColor(red: 0.027, green: 0.757, blue: 0.376, alpha: 1.0)
    })

    /// Deeper forest emerald for high-contrast text/icons on light green tints.
    public static let brandDeep = Color(uiColor: UIColor { traits in
        if traits.userInterfaceStyle == .dark {
            return UIColor(red: 0.35, green: 0.88, blue: 0.58, alpha: 1.0)
        }
        return UIColor(red: 0.02, green: 0.55, blue: 0.27, alpha: 1.0)
    })

    /// Soft green wash for tinted badges, selected pills, and subtle highlights.
    public static let brandSoft = brand.opacity(0.12)

    /// Barely-there green mist for ambient headers or active collection cards.
    public static let brandMist = Color(uiColor: UIColor { traits in
        if traits.userInterfaceStyle == .dark {
            return UIColor(red: 0.157, green: 0.808, blue: 0.459, alpha: 0.10)
        }
        return UIColor(red: 0.027, green: 0.757, blue: 0.376, alpha: 0.07)
    })

    /// Harmonious teal-jade secondary accent (used for links / secondary semantics).
    public static let jade = Color(uiColor: UIColor { traits in
        if traits.userInterfaceStyle == .dark {
            return UIColor(red: 0.24, green: 0.78, blue: 0.68, alpha: 1.0)
        }
        return UIColor(red: 0.05, green: 0.58, blue: 0.50, alpha: 1.0)
    })

    /// Soft neutral-green canvas background for main scrolling screens.
    public static let canvas = Color(uiColor: UIColor { traits in
        if traits.userInterfaceStyle == .dark {
            return UIColor.systemGroupedBackground
        }
        return UIColor(red: 0.957, green: 0.969, blue: 0.961, alpha: 1.0)
    })

    /// Crisp opaque card surface for content layers.
    public static let surface = Color(uiColor: UIColor { traits in
        if traits.userInterfaceStyle == .dark {
            return UIColor.secondarySystemGroupedBackground
        }
        return UIColor.white
    })

    /// Elevated subtle surface for nested elements (bubbles, prompt editors, inner tiles).
    public static let surfaceSecondary = Color(uiColor: UIColor { traits in
        if traits.userInterfaceStyle == .dark {
            return UIColor.tertiarySystemGroupedBackground
        }
        return UIColor(red: 0.965, green: 0.976, blue: 0.969, alpha: 1.0)
    })

    /// Hairline border for crisp card separation on light/dark backgrounds.
    public static let hairline = Color(uiColor: UIColor { traits in
        if traits.userInterfaceStyle == .dark {
            return UIColor.white.withAlphaComponent(0.08)
        }
        return UIColor.black.withAlphaComponent(0.055)
    })

    /// Warm amber for gentle warnings (e.g., 100-message WeChat forward limit).
    public static let amber = Color(uiColor: UIColor { traits in
        if traits.userInterfaceStyle == .dark {
            return UIColor(red: 0.98, green: 0.72, blue: 0.30, alpha: 1.0)
        }
        return UIColor(red: 0.84, green: 0.50, blue: 0.04, alpha: 1.0)
    })

    public static let amberSoft = amber.opacity(0.12)

    /// Refined, low-saturation sender palette so group chat names stay readable and calm.
    private static let senderPalette: [Color] = [
        Color(red: 0.05, green: 0.56, blue: 0.35), // Forest Green
        Color(red: 0.09, green: 0.52, blue: 0.55), // Deep Teal
        Color(red: 0.22, green: 0.46, blue: 0.70), // Slate Blue
        Color(red: 0.44, green: 0.40, blue: 0.68), // Muted Indigo
        Color(red: 0.68, green: 0.43, blue: 0.22), // Warm Ochre
        Color(red: 0.72, green: 0.35, blue: 0.38), // Soft Terracotta
        Color(red: 0.33, green: 0.54, blue: 0.38), // Sage
        Color(red: 0.52, green: 0.38, blue: 0.54), // Dusty Plum
    ]

    /// Stable per-sender color across launches.
    public static func senderColor(for name: String) -> Color {
        let seed = name.unicodeScalars.reduce(UInt32(5381)) { ($0 &* 33) &+ $1.value }
        return senderPalette[Int(seed) % senderPalette.count]
    }
}

public enum BridgeRadius {
    public static let card: CGFloat = 18
    public static let innerCard: CGFloat = 12
    public static let badge: CGFloat = 11
    public static let floatingSheet: CGFloat = 24
}

public enum BridgeSpacing {
    public static let xs: CGFloat = 6
    public static let sm: CGFloat = 10
    public static let md: CGFloat = 16
    public static let lg: CGFloat = 20
    public static let xl: CGFloat = 24
}
