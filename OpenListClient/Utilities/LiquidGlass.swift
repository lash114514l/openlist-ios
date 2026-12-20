import SwiftUI

/// Subtle ambient backdrop so Liquid Glass and translucent surfaces have rich light & color to refract.
struct AmbientGlassBackground: View {
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        ZStack {
            Color(colorScheme == .dark ? .black : .systemGroupedBackground)

            RadialGradient(
                colors: [
                    Color(red: 0.14, green: 0.45, blue: 0.98).opacity(colorScheme == .dark ? 0.24 : 0.13),
                    .clear
                ],
                center: .topLeading,
                startRadius: 20,
                endRadius: 460
            )

            RadialGradient(
                colors: [
                    Color(red: 0.11, green: 0.78, blue: 0.80).opacity(colorScheme == .dark ? 0.18 : 0.11),
                    .clear
                ],
                center: .topTrailing,
                startRadius: 10,
                endRadius: 380
            )

            RadialGradient(
                colors: [
                    Color(red: 0.38, green: 0.34, blue: 0.96).opacity(colorScheme == .dark ? 0.14 : 0.06),
                    .clear
                ],
                center: .bottom,
                startRadius: 40,
                endRadius: 440
            )
        }
        .drawingGroup(opaque: true)
        .ignoresSafeArea()
    }
}

/// Groups adjacent Liquid Glass views so they refract and morph fluidly on iOS 26+.
struct AdaptiveGlassContainer<Content: View>: View {
    let spacing: CGFloat
    @ViewBuilder let content: () -> Content

    init(spacing: CGFloat = 12, @ViewBuilder content: @escaping () -> Content) {
        self.spacing = spacing
        self.content = content
    }

    var body: some View {
        if #available(iOS 26.0, *) {
            GlassEffectContainer(spacing: spacing) {
                content()
            }
        } else {
            content()
        }
    }
}

extension View {
    @ViewBuilder
    func adaptiveGlassCapsule(tint: Color? = nil, interactive: Bool = false, clear: Bool = false) -> some View {
        if #available(iOS 26.0, *) {
            let base: Glass = clear ? .clear : .regular
            let tinted: Glass = tint.map { base.tint($0) } ?? base
            let configured: Glass = interactive ? tinted.interactive() : tinted
            self.glassEffect(configured, in: .capsule)
        } else {
            self
                .background(
                    ZStack {
                        Capsule().fill(clear ? AnyShapeStyle(.ultraThinMaterial) : AnyShapeStyle(.regularMaterial))
                        if let tint {
                            Capsule().fill(tint.opacity(0.24))
                        }
                    }
                )
                .overlay(
                    Capsule().strokeBorder(
                        LinearGradient(
                            colors: [.white.opacity(0.45), .white.opacity(0.08)],
                            startPoint: .topLeading,
                            endPoint: .bottomTrailing
                        ),
                        lineWidth: 0.75
                    )
                )
                .clipShape(Capsule())
        }
    }

    @ViewBuilder
    func adaptiveGlassCircle(tint: Color? = nil, interactive: Bool = false, clear: Bool = false) -> some View {
        if #available(iOS 26.0, *) {
            let base: Glass = clear ? .clear : .regular
            let tinted: Glass = tint.map { base.tint($0) } ?? base
            let configured: Glass = interactive ? tinted.interactive() : tinted
            self.glassEffect(configured, in: .circle)
        } else {
            self
                .background(
                    ZStack {
                        Circle().fill(clear ? AnyShapeStyle(.ultraThinMaterial) : AnyShapeStyle(.regularMaterial))
                        if let tint {
                            Circle().fill(tint.opacity(0.22))
                        }
                    }
                )
                .overlay(
                    Circle().strokeBorder(
                        LinearGradient(
                            colors: [.white.opacity(0.45), .white.opacity(0.08)],
                            startPoint: .topLeading,
                            endPoint: .bottomTrailing
                        ),
                        lineWidth: 0.75
                    )
                )
                .clipShape(Circle())
        }
    }

    @ViewBuilder
    func adaptiveGlassRect(cornerRadius: CGFloat, tint: Color? = nil, interactive: Bool = false, clear: Bool = false) -> some View {
        if #available(iOS 26.0, *) {
            let base: Glass = clear ? .clear : .regular
            let tinted: Glass = tint.map { base.tint($0) } ?? base
            let configured: Glass = interactive ? tinted.interactive() : tinted
            self.glassEffect(configured, in: .rect(cornerRadius: cornerRadius))
        } else {
            self
                .background(
                    ZStack {
                        RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                            .fill(clear ? AnyShapeStyle(.ultraThinMaterial) : AnyShapeStyle(.regularMaterial))
                        if let tint {
                            RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                                .fill(tint.opacity(0.16))
                        }
                    }
                )
                .overlay(
                    RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                        .strokeBorder(
                            LinearGradient(
                                colors: [.white.opacity(0.38), .white.opacity(0.06)],
                                startPoint: .topLeading,
                                endPoint: .bottomTrailing
                            ),
                            lineWidth: 0.75
                        )
                )
                .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
        }
    }

    @ViewBuilder
    func adaptiveGlassEffectID<ID: Hashable & Sendable>(_ id: ID, in namespace: Namespace.ID) -> some View {
        if #available(iOS 26.0, *) {
            self.glassEffectID(id, in: namespace)
        } else {
            self
        }
    }

    @ViewBuilder
    func adaptiveTabBarMinimize() -> some View {
        if #available(iOS 26.0, *) {
            self.tabBarMinimizeBehavior(.onScrollDown)
        } else {
            self
        }
    }

    @ViewBuilder
    func adaptiveSoftScrollEdge() -> some View {
        if #available(iOS 26.0, *) {
            self.scrollEdgeEffectStyle(.soft, for: .all)
        } else {
            self
        }
    }

    @ViewBuilder
    func adaptiveGlassButton(prominent: Bool = false) -> some View {
        if #available(iOS 26.0, *) {
            if prominent {
                self.buttonStyle(.glassProminent)
            } else {
                self.buttonStyle(.glass)
            }
        } else {
            if prominent {
                self.buttonStyle(.borderedProminent)
            } else {
                self.buttonStyle(.bordered)
            }
        }
    }
}

/// Subtle specular card rim for media thumbnails & content panels (content layer, not heavy glass).
struct SpecularSurfaceCard: ViewModifier {
    let cornerRadius: CGFloat
    @Environment(\.colorScheme) private var colorScheme

    func body(content: Content) -> some View {
        content
            .background(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .fill(colorScheme == .dark ? Color.white.opacity(0.07) : Color.white.opacity(0.76))
            )
            .overlay(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .strokeBorder(
                        LinearGradient(
                            colors: [
                                Color.white.opacity(colorScheme == .dark ? 0.22 : 0.78),
                                Color.white.opacity(colorScheme == .dark ? 0.04 : 0.16)
                            ],
                            startPoint: .topLeading,
                            endPoint: .bottomTrailing
                        ),
                        lineWidth: 0.75
                    )
            )
            .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
            .shadow(
                color: Color.black.opacity(colorScheme == .dark ? 0.28 : 0.06),
                radius: 10,
                x: 0,
                y: 4
            )
    }
}

extension View {
    func specularCard(cornerRadius: CGFloat = 16) -> some View {
        modifier(SpecularSurfaceCard(cornerRadius: cornerRadius))
    }
}
