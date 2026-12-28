import AppKit
import SwiftUI
import XCTest
@testable import WeChatBridgeApp

/// Issue #54: on macOS 14 the first-run guide's window and its content fed
/// each other's height until AppKit threw and the app exited at launch. The
/// guide's size must depend on the step showing, never on the size offered.
final class OnboardingFrameTests: XCTestCase {
    /// A stand-in with the guide's shape: content of a fixed height inside a
    /// pane that stretches with `maxHeight: .infinity`.
    private func stretchingContent(height: CGFloat) -> some View {
        VStack(spacing: 0) {
            Color.clear.frame(height: height)
            Spacer(minLength: 0)
        }
        .frame(maxHeight: .infinity)
    }

    @MainActor
    func testTallStepKeepsItsOwnHeightWhateverItIsOffered() {
        let host = NSHostingController(rootView: OnboardingFrame(width: 920, minHeight: 600) {
            stretchingContent(height: 740)
        })
        for offered in [300.0, 600, 740, 2000] {
            let size = host.sizeThatFits(in: CGSize(width: 920, height: offered))
            XCTAssertEqual(size.width, 920, "offered \(offered)")
            XCTAssertEqual(size.height, 740, "offered \(offered)")
        }
    }

    @MainActor
    func testShortStepFillsTheDesignHeight() {
        let host = NSHostingController(rootView: OnboardingFrame(width: 920, minHeight: 600) {
            stretchingContent(height: 420)
        })
        for offered in [300.0, 600, 2000] {
            XCTAssertEqual(host.sizeThatFits(in: CGSize(width: 920, height: offered)).height, 600, "offered \(offered)")
        }
    }

    /// The shape the guide had before: its height follows the offer, which is
    /// the feedback the window was looping on.
    @MainActor
    func testTheOldFrameFollowedTheOfferedHeight() {
        let host = NSHostingController(rootView: stretchingContent(height: 420).frame(width: 920))
        let small = host.sizeThatFits(in: CGSize(width: 920, height: 600)).height
        let large = host.sizeThatFits(in: CGSize(width: 920, height: 2000)).height
        XCTAssertNotEqual(small, large)
    }

    @MainActor
    func testOnboardingWindowSizingClampsToCompactScreenVisibleFrame() {
        let compact = NSRect(x: 0, y: 0, width: 1280, height: 700)
        let sizing = OnboardingWindowController.windowSizing(for: compact)
        XCTAssertLessThanOrEqual(sizing.initialSize.height, compact.height - 40)
        XCTAssertLessThanOrEqual(sizing.maxSize.height, compact.height - 40)
        XCTAssertLessThanOrEqual(sizing.minSize.height, sizing.initialSize.height)
        XCTAssertLessThanOrEqual(sizing.initialSize.width, compact.width - 40)
        XCTAssertLessThanOrEqual(sizing.minSize.width, sizing.initialSize.width)
    }

    @MainActor
    func testOnboardingWindowSizingUsesDesignDefaultsOnLargeScreen() {
        let large = NSRect(x: 0, y: 0, width: 2560, height: 1400)
        let sizing = OnboardingWindowController.windowSizing(for: large)
        XCTAssertEqual(sizing.initialSize.width, Metrics.onboardingWidth)
        XCTAssertEqual(sizing.initialSize.height, Metrics.onboardingDefaultHeight)
        XCTAssertEqual(sizing.minSize.width, Metrics.onboardingMinWidth)
        XCTAssertEqual(sizing.minSize.height, Metrics.onboardingMinHeight)
        XCTAssertEqual(sizing.maxSize.height, large.height - 40)
    }

    @MainActor
    func testOnboardingFlowAllStepsFitCompactWindowHeightWithoutClipping() {
        let suiteName = "OnboardingFrameTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let preferences = Preferences(defaults: defaults)
        let authorization = AccessibilityAuthorization()
        let compactSize = CGSize(width: 780, height: 380)

        for rawStep in [0, 1, 2] {
            preferences.onboardingStep = rawStep
            let host = NSHostingController(
                rootView: OnboardingFlow(
                    preferences: preferences,
                    authorization: authorization,
                    finish: {}
                )
            )
            host.view.frame = NSRect(origin: .zero, size: compactSize)
            host.view.layoutSubtreeIfNeeded()
            XCTAssertEqual(host.view.frame.width, compactSize.width)
            XCTAssertEqual(host.view.frame.height, compactSize.height)
        }
    }
}
