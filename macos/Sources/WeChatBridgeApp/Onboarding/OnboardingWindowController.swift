import AppKit
import SwiftUI

/// The window the first-run guide lives in.
///
/// AppKit rather than a SwiftUI scene for the same reason the settings window
/// is: a scene orders itself on screen during a plain `open WeChatBridge.app`, before
/// the delegate has decided whether the guide is even wanted. An `NSWindow`
/// nobody has ordered in simply is not there.
///
/// The window is rebuilt on every `show()` rather than kept: the guide reads its
/// starting step once, when its view is created, so a kept window would reopen
/// on 完成 forever after the first run — which is exactly what
/// 重新运行设置向导 must not do.
@MainActor
final class OnboardingWindowController: NSObject, NSWindowDelegate {
    private let content: () -> OnboardingFlow
    private var window: NSWindow?

    init(content: @escaping () -> OnboardingFlow) {
        self.content = content
    }

    var isVisible: Bool { window?.isVisible ?? false }

    struct WindowSizing: Equatable {
        let initialSize: NSSize
        let minSize: NSSize
        let maxSize: NSSize
    }

    static func windowSizing(for visibleFrame: NSRect) -> WindowSizing {
        let screenMargin: CGFloat = 40
        let availableWidth = max(320, visibleFrame.width - screenMargin)
        let availableHeight = max(360, visibleFrame.height - screenMargin)

        let minWidth = min(Metrics.onboardingMinWidth, availableWidth)
        let minHeight = min(Metrics.onboardingMinHeight, availableHeight)
        let maxHeight = max(minHeight, availableHeight)
        let initialWidth = min(max(Metrics.onboardingWidth, minWidth), availableWidth)
        let initialHeight = min(max(Metrics.onboardingDefaultHeight, minHeight), maxHeight)

        return WindowSizing(
            initialSize: NSSize(width: initialWidth, height: initialHeight),
            minSize: NSSize(width: minWidth, height: minHeight),
            maxSize: NSSize(width: max(initialWidth, visibleFrame.width), height: maxHeight)
        )
    }

    func show() {
        // An accessory app is never activated by the system on its own, so a
        // window ordered in without this appears behind whatever the user is
        // looking at.
        NSApp.activate(ignoringOtherApps: true)

        if let window {
            if window.isMiniaturized { window.deminiaturize(nil) }
            window.makeKeyAndOrderFront(nil)
            return
        }

        let controller = NSHostingController(rootView: content())
        // Let the resizable NSWindow own the frame (just like
        // `SettingsWindowController`), avoiding both macOS 14's constraint
        // feedback loop (issue #54) and tall steps pushing the footer off
        // shorter laptop screens (B-13).
        controller.sizingOptions = []
        controller.view.translatesAutoresizingMaskIntoConstraints = true
        controller.view.autoresizingMask = [.width, .height]
        let window = NSWindow(contentViewController: controller)
        window.title = ""
        window.titleVisibility = .hidden
        window.titlebarAppearsTransparent = true
        window.styleMask = [.titled, .closable, .resizable, .fullSizeContentView]
        window.isMovableByWindowBackground = true
        window.isReleasedWhenClosed = false
        // The permission step sends the user to System Settings, which macOS may
        // open on another Space. The guide has to follow them there.
        window.collectionBehavior = [.canJoinAllSpaces]
        window.delegate = self

        let visibleFrame = NSScreen.main?.visibleFrame
            ?? NSScreen.screens.first?.visibleFrame
            ?? NSRect(x: 0, y: 0, width: 1440, height: 900)
        let sizing = Self.windowSizing(for: visibleFrame)
        window.contentMinSize = sizing.minSize
        window.contentMaxSize = sizing.maxSize
        // `fullSizeContentView` puts the content view over the whole frame, so
        // use `setFrame` rather than adding a title bar back through
        // `setContentSize`.
        window.setFrame(NSRect(origin: .zero, size: sizing.initialSize), display: false)
        window.center()
        self.window = window

        window.makeKeyAndOrderFront(nil)
    }

    func close() {
        window?.close()
    }

    /// Covers the red button as well as `close()`: either way the next `show()`
    /// has to build a fresh view, so the reference goes here rather than in
    /// `close()`.
    ///
    /// The content controller is dropped first. `isReleasedWhenClosed` is false,
    /// so once this reference goes nothing releases the window — and the whole
    /// SwiftUI tree hanging off it would stay subscribed to
    /// `didBecomeActiveNotification` and fork nine `pluginkit` children on every
    /// activation, once per abandoned run of the guide.
    func windowWillClose(_ notification: Notification) {
        window?.contentViewController = nil
        window = nil
    }
}
