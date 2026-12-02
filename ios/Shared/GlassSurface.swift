import SwiftUI

/// Groups neighboring Liquid Glass controls so they share a fluid optical container on iOS 26+,
/// while remaining a transparent passthrough on iOS 17–18.
public struct BridgeGlassGroup<Content: View>: View {
    private let spacing: CGFloat?
    private let content: () -> Content

    public init(spacing: CGFloat? = nil, @ViewBuilder content: @escaping () -> Content) {
        self.spacing = spacing
        self.content = content
    }

    public var body: some View {
        if #available(iOS 26, *) {
            GlassEffectContainer(spacing: spacing) {
                content()
            }
        } else {
            content()
        }
    }
}

/// Applies Apple Liquid Glass on iOS 26+, and a high-craft specular frosted glass
/// fallback on iOS 17–18, with automatic Reduce Transparency handling.
private struct BridgeGlassModifier<S: InsettableShape>: ViewModifier {
    let shape: S
    let tint: Color?
    let interactive: Bool
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorScheme) private var colorScheme

    func body(content: Content) -> some View {
        if reduceTransparency {
            content
                .background(tint ?? BridgeColor.surface, in: shape)
                .overlay(shape.strokeBorder(BridgeColor.hairline, lineWidth: 1))
                .shadow(color: .black.opacity(colorScheme == .dark ? 0.35 : 0.08), radius: 10, y: 4)
        } else if #available(iOS 26, *) {
            content.glassEffect(resolvedGlass, in: shape)
        } else {
            content
                .background {
                    ZStack {
                        shape.fill(.ultraThinMaterial)
                        if let tint {
                            shape.fill(tint.opacity(colorScheme == .dark ? 0.24 : 0.16))
                        } else {
                            shape.fill(Color.white.opacity(colorScheme == .dark ? 0.04 : 0.45))
                        }
                    }
                }
                .overlay {
                    shape.strokeBorder(
                        LinearGradient(
                            colors: [
                                Color.white.opacity(colorScheme == .dark ? 0.28 : 0.85),
                                Color.white.opacity(colorScheme == .dark ? 0.06 : 0.22),
                            ],
                            startPoint: .topLeading,
                            endPoint: .bottomTrailing
                        ),
                        lineWidth: 0.85
                    )
                }
                .shadow(color: .black.opacity(colorScheme == .dark ? 0.38 : 0.10), radius: 14, y: 6)
        }
    }

    @available(iOS 26, *)
    private var resolvedGlass: Glass {
        var glass = Glass.regular
        if let tint {
            glass = glass.tint(tint)
        }
        if interactive {
            glass = glass.interactive()
        }
        return glass
    }
}

/// Crisp opaque card container for content layers (never glass, keeping content readable).
private struct BridgeCardModifier: ViewModifier {
    let cornerRadius: CGFloat
    let fill: Color
    let borderColor: Color
    @Environment(\.colorScheme) private var colorScheme

    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        content
            .background(fill, in: shape)
            .overlay(shape.strokeBorder(borderColor, lineWidth: 0.75))
            .shadow(
                color: Color.black.opacity(colorScheme == .dark ? 0 : 0.035),
                radius: 8,
                y: 2
            )
    }
}

/// Primary brand-green capsule button with tactile spring feedback and Liquid Glass polish.
public struct BridgePrimaryCapsuleButtonStyle: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    public init() {}

    public func makeBody(configuration: Configuration) -> some View {
        let pressed = configuration.isPressed
        configuration.label
            .font(.body.weight(.semibold))
            .foregroundStyle(Color.white)
            .padding(.horizontal, 18)
            .padding(.vertical, 13)
            .background {
                Capsule()
                    .fill(
                        LinearGradient(
                            colors: [
                                BridgeColor.brand,
                                BridgeColor.brand.opacity(0.92),
                            ],
                            startPoint: .top,
                            endPoint: .bottom
                        )
                    )
                    .overlay {
                        Capsule()
                            .strokeBorder(
                                LinearGradient(
                                    colors: [Color.white.opacity(0.42), Color.white.opacity(0.05)],
                                    startPoint: .top,
                                    endPoint: .bottom
                                ),
                                lineWidth: 0.8
                            )
                    }
            }
            .shadow(color: BridgeColor.brand.opacity(isEnabled ? 0.28 : 0), radius: 10, y: 4)
            .opacity(isEnabled ? (pressed ? 0.88 : 1.0) : 0.45)
            .scaleEffect(pressed && !reduceMotion ? 0.975 : 1.0)
            .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.75), value: pressed)
    }
}

/// Secondary glass capsule button for floating toolbars and sheets.
public struct BridgeGlassCapsuleButtonStyle: ButtonStyle {
    var tint: Color?
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    public init(tint: Color? = nil) {
        self.tint = tint
    }

    public func makeBody(configuration: Configuration) -> some View {
        let pressed = configuration.isPressed
        configuration.label
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(tint == nil ? Color.primary : BridgeColor.brandDeep)
            .padding(.horizontal, 16)
            .padding(.vertical, 11)
            .bridgeGlassCapsule(tint: tint, interactive: true)
            .opacity(isEnabled ? (pressed ? 0.85 : 1.0) : 0.45)
            .scaleEffect(pressed && !reduceMotion ? 0.97 : 1.0)
            .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.75), value: pressed)
    }
}

/// Multi-layered ambient green-white backdrop so Liquid Glass controls
/// always have soft emerald light to refract instead of flat white.
public struct BridgeAmbientBackdrop: View {
    @Environment(\.colorScheme) private var colorScheme

    public init() {}

    public var body: some View {
        ZStack(alignment: .top) {
            BridgeColor.canvas.ignoresSafeArea()
            RadialGradient(
                colors: [
                    BridgeColor.brand.opacity(colorScheme == .dark ? 0.24 : 0.16),
                    BridgeColor.jade.opacity(colorScheme == .dark ? 0.10 : 0.06),
                    BridgeColor.brand.opacity(0),
                ],
                center: .init(x: 0.18, y: 0.02),
                startRadius: 12,
                endRadius: 360
            )
            .ignoresSafeArea()
            RadialGradient(
                colors: [
                    BridgeColor.jade.opacity(colorScheme == .dark ? 0.18 : 0.11),
                    BridgeColor.brand.opacity(0),
                ],
                center: .init(x: 0.88, y: 0.10),
                startRadius: 10,
                endRadius: 280
            )
            .ignoresSafeArea()
        }
    }
}

public extension View {
    /// Floating Liquid Glass capsule for controls, filter pills, and action bars.
    func bridgeGlassCapsule(tint: Color? = nil, interactive: Bool = false) -> some View {
        modifier(BridgeGlassModifier(shape: Capsule(), tint: tint, interactive: interactive))
    }

    /// Floating Liquid Glass rounded surface for sheets, toasts, and Share Extension receipts.
    func bridgeGlassCard(
        cornerRadius: CGFloat = BridgeRadius.floatingSheet,
        tint: Color? = nil,
        interactive: Bool = false
    ) -> some View {
        modifier(
            BridgeGlassModifier(
                shape: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous),
                tint: tint,
                interactive: interactive
            )
        )
    }

    /// Crisp opaque card for content rows and sections.
    func bridgeCard(
        cornerRadius: CGFloat = BridgeRadius.card,
        fill: Color = BridgeColor.surface,
        borderColor: Color = BridgeColor.hairline
    ) -> some View {
        modifier(BridgeCardModifier(cornerRadius: cornerRadius, fill: fill, borderColor: borderColor))
    }
}
