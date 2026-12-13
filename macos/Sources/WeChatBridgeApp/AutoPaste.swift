import AppKit
import ApplicationServices
import WeChatBridgeCore

/// Activates another app and presses ⌘V in it.
///
/// This is the only part of WeChatBridge that reaches outside its own windows, and it
/// is gated by the system: synthesising a keystroke requires the Accessibility
/// permission, which only the user can grant. Everything here is written so that
/// a refusal degrades to "the files are on your clipboard, press ⌘V yourself"
/// rather than to a silent no-op.
enum AutoPaste {
    enum Failure: Error, LocalizedError {
        case notInstalled(name: String)
        case notTrusted
        case didNotBecomeActive(name: String)
        case inputNotFocused(name: String)
        case pasteInterrupted(name: String)
        case eventCreationFailed

        var errorDescription: String? {
            switch self {
            case .notInstalled(let name):
                return L10n.format("这台 Mac 上没有找到 %@。", name)
            case .notTrusted:
                return L10n.text("WeChatBridge 还没有「辅助功能」权限，没法代你按 ⌘V。")
            case .didNotBecomeActive(let name):
                return L10n.format("%@ 没有切到前台，已经放弃自动粘贴。", name)
            case .inputNotFocused(let name):
                return L10n.format("未能聚焦 %@ 的输入框，内容已在剪贴板，点击输入框按 ⌘V 即可。", name)
            case .pasteInterrupted(let name):
                return L10n.format("%@ 在粘贴时失去焦点，内容已在剪贴板，切回后按 ⌘V 即可。", name)
            case .eventCreationFailed:
                return L10n.text("系统没有接受这次按键事件。")
            }
        }
    }

    /// Synchronous, side-effect free and safe to call from anywhere, so the
    /// first frame of any UI that depends on it already shows the truth.
    static var isTrusted: Bool { AXIsProcessTrusted() }

    static func openAccessibilitySettings() {
        guard let url = URL(
            string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility"
        ) else { return }
        NSWorkspace.shared.open(url)
    }

    static func applicationURL(forBundleIdentifier identifier: String) -> URL? {
        NSWorkspace.shared.urlForApplication(withBundleIdentifier: identifier)
    }

    /// Brings the target forward and pastes into it.
    ///
    /// The wait is not decoration: `openApplication` returns as soon as the
    /// process is running, which on a cold launch is long before it has a window
    /// or a focused text field. Pressing ⌘V at that moment types into nothing.
    static func activateAndPaste(
        applicationAt url: URL,
        bundleIdentifier: String,
        displayName: String,
        plan: [PastePayload],
        requiresInputFocus: Bool = true
    ) async throws {
        let configuration = NSWorkspace.OpenConfiguration()
        configuration.activates = true
        configuration.addsToRecentItems = false

        let running = try await NSWorkspace.shared.openApplication(at: url, configuration: configuration)
        let pid = NSRunningApplication
            .runningApplications(withBundleIdentifier: bundleIdentifier)
            .first?
            .processIdentifier ?? running.processIdentifier
        // Raise the window the user last had focused before ⌘V goes anywhere
        // near it.
        restoreWindows(pid: pid)
        try await waitUntilFrontmost(bundleIdentifier: bundleIdentifier, displayName: displayName)
        // A short settle after the app is frontmost, so the window has had a
        // turn of its own run loop to focus its input field.
        try? await Task.sleep(nanoseconds: 350_000_000)

        guard isTrusted else { throw Failure.notTrusted }
        guard !plan.isEmpty else { return }

        if requiresInputFocus {
            try await ensureTextInputFocused(
                pid: pid,
                bundleIdentifier: bundleIdentifier,
                displayName: displayName
            )
            try? await Task.sleep(nanoseconds: focusSettle)
        } else {
            // Terminal-style apps (e.g. Ghostty, Alacritty) often render into a
            // custom GPU view with no AXTextArea; best-effort focus if present,
            // and still verify the app remains frontmost before pasting.
            _ = tryFocusTextInputOnce(pid: pid)
            try? await Task.sleep(nanoseconds: focusSettle)
        }

        for (index, payload) in plan.enumerated() {
            if index > 0 { try? await Task.sleep(nanoseconds: betweenPastes) }
            guard NSWorkspace.shared.frontmostApplication?.bundleIdentifier == bundleIdentifier else {
                throw Failure.pasteInterrupted(name: displayName)
            }
            guard FilePasteboard.write(payload) else { throw Failure.eventCreationFailed }
            try pressCommandV()
        }
    }

    /// Between the two pastes of a prompt-plus-files plan. The target has to
    /// take the first one — attach the file, insert the text — before the
    /// pasteboard is rewritten under it; a chat app that is still reading a
    /// file URL when the text lands drops one or the other.
    private static let betweenPastes: UInt64 = 450_000_000

    /// After `focusTextInput`, so the renderer has moved its DOM focus before
    /// the ⌘V arrives. Short: the target is already up and frontmost.
    private static let focusSettle: UInt64 = 150_000_000

    /// Raises the target's focused window, and takes it out of the Dock only
    /// when the app has nothing else on screen.
    ///
    /// Belt and braces behind `activate`, and deliberately timid. Restoring
    /// *every* minimized window is the obvious reading of 「还原目标」 and is
    /// wrong twice: it reopens windows the user put away on purpose, and —
    /// measured 2026-09-06 with TextEdit, window A focused and window B in the
    /// Dock — deminiaturizing makes a window key, so B ends up focused and ⌘V
    /// lands in the window the user was not looking at. WeChat pays the same
    /// price: a popped-out chat coming back reads as wrongChat.
    ///
    /// So the focused window is read *before* anything is touched, that one is
    /// the only window ever unminimized, and only when there is no other way to
    /// see the app — the case LaunchServices already covers, kept as the
    /// fallback for when it does not. Every error is ignored on purpose: this
    /// backs up a foreground change that has already been asked for, and an app
    /// that exposes no AX windows (one still launching) is the ordinary case,
    /// not a failure.
    static func restoreWindows(pid: pid_t) {
        guard isTrusted else { return }
        let application = AXUIElementCreateApplication(pid)
        // One second, so an app that has stopped answering cannot freeze
        // WeChatBridge's own windows.
        AXUIElementSetMessagingTimeout(application, 1)
        guard let windows = attribute(application, kAXWindowsAttribute) as? [AXUIElement],
              !windows.isEmpty,
              let raise = focusedWindow(of: application) else { return }
        if windows.allSatisfy(isMinimized) {
            AXUIElementSetAttributeValue(raise, kAXMinimizedAttribute as CFString, kCFBooleanFalse)
        }
        AXUIElementPerformAction(raise, kAXRaiseAction as CFString)
    }

    /// Ensures keyboard focus is inside an editable field of the target app
    /// before pressing ⌘V, retrying briefly while Electron/WebView renderers
    /// finish mounting their accessibility tree.
    ///
    /// Never silently swallows a focus failure: if no editable input can be
    /// focused before the timeout, throws `Failure.inputNotFocused` so the
    /// caller records `.failed` and notifies the user (keeping the clipboard
    /// fallback intact) instead of falsely recording 「已送达」.
    private static func ensureTextInputFocused(
        pid: pid_t,
        bundleIdentifier: String,
        displayName: String,
        timeout: TimeInterval = 2.0
    ) async throws {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            guard NSWorkspace.shared.frontmostApplication?.bundleIdentifier == bundleIdentifier else {
                throw Failure.pasteInterrupted(name: displayName)
            }
            if tryFocusTextInputOnce(pid: pid) {
                return
            }
            try? await Task.sleep(nanoseconds: 150_000_000)
        }
        throw Failure.inputNotFocused(name: displayName)
    }

    /// Single attempt to verify or move focus into the target's composer.
    ///
    /// Electron / Chromium apps often keep their DOM accessibility tree
    /// unpopulated until `AXManualAccessibility` is set on the application
    /// element. Once populated, we check if focus is already inside an editable
    /// control; otherwise we find the bottom-most visible editable element and
    /// focus it via AX attribute, AXPress, or a fallback click on its center.
    private static func tryFocusTextInputOnce(pid: pid_t) -> Bool {
        guard isTrusted else { return false }
        let application = AXUIElementCreateApplication(pid)
        // The same one-second leash `restoreWindows` uses.
        AXUIElementSetMessagingTimeout(application, 1)
        // Opt Electron / Chromium / WebView apps into exposing their DOM AX tree.
        _ = AXUIElementSetAttributeValue(application, "AXManualAccessibility" as CFString, kCFBooleanTrue)

        if isFocusedElementEditable(in: application) {
            return true
        }

        guard let window = focusedWindow(of: application),
              let candidate = editableElements(in: window)
                  .max(by: { $0.frame.maxY < $1.frame.maxY })
        else { return false }

        if AXUIElementSetAttributeValue(candidate.element, kAXFocusedAttribute as CFString, kCFBooleanTrue) == .success,
           isFocused(candidate.element, in: application) {
            return true
        }

        if AXUIElementPerformAction(candidate.element, kAXPressAction as CFString) == .success,
           isFocused(candidate.element, in: application) {
            return true
        }

        // Last resort for WebView / Electron composers whose AXFocused setter
        // is ignored: click the center of the visible composer rect.
        if clickElementCenter(candidate.frame) {
            usleep(80_000)
            if isFocused(candidate.element, in: application) || isFocusedElementEditable(in: application) {
                return true
            }
        }
        return false
    }

    private static func isFocusedElementEditable(in application: AXUIElement) -> Bool {
        guard let raw = attribute(application, kAXFocusedUIElementAttribute),
              CFGetTypeID(raw) == AXUIElementGetTypeID()
        else { return false }
        let focused = raw as! AXUIElement
        return isEditableControl(focused)
    }

    private static func isFocused(_ element: AXUIElement, in application: AXUIElement) -> Bool {
        if (attribute(element, kAXFocusedAttribute) as? Bool) == true {
            return true
        }
        if let raw = attribute(application, kAXFocusedUIElementAttribute),
           CFGetTypeID(raw) == AXUIElementGetTypeID() {
            let focused = raw as! AXUIElement
            if CFEqual(focused, element) || isEditableControl(focused) {
                return true
            }
        }
        return false
    }

    private static func isEditableControl(_ element: AXUIElement) -> Bool {
        guard (attribute(element, kAXEnabledAttribute) as? Bool) ?? true else { return false }
        let role = attribute(element, kAXRoleAttribute) as? String
        if role == kAXTextAreaRole || role == kAXTextFieldRole || role == kAXComboBoxRole {
            return true
        }
        let subrole = attribute(element, kAXSubroleAttribute) as? String
        if subrole == kAXSearchFieldSubrole {
            return true
        }
        if (attribute(element, "AXEditable") as? Bool) == true {
            return true
        }
        return false
    }

    private static func clickElementCenter(_ frame: CGRect) -> Bool {
        guard frame.width > 4, frame.height > 4 else { return false }
        let point = CGPoint(x: frame.midX, y: frame.midY)
        let source = CGEventSource(stateID: .combinedSessionState)
        guard
            let down = CGEvent(
                mouseEventSource: source,
                mouseType: .leftMouseDown,
                mouseCursorPosition: point,
                mouseButton: .left
            ),
            let up = CGEvent(
                mouseEventSource: source,
                mouseType: .leftMouseUp,
                mouseCursorPosition: point,
                mouseButton: .left
            )
        else { return false }
        down.setIntegerValueField(.mouseEventClickState, value: 1)
        up.setIntegerValueField(.mouseEventClickState, value: 1)
        down.post(tap: .cghidEventTap)
        usleep(35_000)
        up.post(tap: .cghidEventTap)
        return true
    }

    /// The window the app itself calls key, or its first window for an app
    /// that answers with nothing — one still building its window, which is
    /// what the fallback is for.
    private static func focusedWindow(of application: AXUIElement) -> AXUIElement? {
        guard let windows = attribute(application, kAXWindowsAttribute) as? [AXUIElement],
              !windows.isEmpty else { return nil }
        // The type check before the cast: an AX attribute is a `CFTypeRef` and
        // a forced cast on the wrong kind traps rather than returning nil.
        if let focused = attribute(application, kAXFocusedWindowAttribute),
           CFGetTypeID(focused) == AXUIElementGetTypeID() {
            return (focused as! AXUIElement)
        }
        return windows[0]
    }

    private struct EditableElement {
        let element: AXUIElement
        let frame: CGRect
    }

    /// Every visible editable text area / text field in the window that would
    /// accept focus.
    ///
    /// Breadth-first with a cap: Electron / WebView DOMs can be deep, so we
    /// skip menu bars and allow up to 2,500 visited nodes while filtering out
    /// hidden zero-sized elements.
    private static func editableElements(in root: AXUIElement, limit: Int = 2_500) -> [EditableElement] {
        var queue = [root]
        var found: [EditableElement] = []
        var index = 0
        while index < queue.count && index < limit {
            let element = queue[index]
            index += 1
            let role = attribute(element, kAXRoleAttribute) as? String
            if role == kAXMenuBarRole || role == kAXMenuRole {
                continue
            }
            if isEditableControl(element),
               let frame = frame(of: element),
               frame.width > 4, frame.height > 4,
               isSettable(element, kAXFocusedAttribute) || role == kAXTextAreaRole || role == kAXTextFieldRole {
                found.append(EditableElement(element: element, frame: frame))
            }
            queue.append(contentsOf: (attribute(element, kAXChildrenAttribute) as? [AXUIElement]) ?? [])
        }
        return found
    }

    private static func attribute(_ element: AXUIElement, _ key: String) -> CFTypeRef? {
        var value: CFTypeRef?
        guard AXUIElementCopyAttributeValue(element, key as CFString, &value) == .success else { return nil }
        return value
    }

    private static func isSettable(_ element: AXUIElement, _ key: String) -> Bool {
        var settable = DarwinBoolean(false)
        guard AXUIElementIsAttributeSettable(element, key as CFString, &settable) == .success else { return false }
        return settable.boolValue
    }

    private static func frame(of element: AXUIElement) -> CGRect? {
        guard let position = attribute(element, kAXPositionAttribute),
              let size = attribute(element, kAXSizeAttribute),
              CFGetTypeID(position) == AXValueGetTypeID(),
              CFGetTypeID(size) == AXValueGetTypeID() else { return nil }
        var origin = CGPoint.zero
        var dimensions = CGSize.zero
        guard AXValueGetValue(position as! AXValue, .cgPoint, &origin),
              AXValueGetValue(size as! AXValue, .cgSize, &dimensions) else { return nil }
        return CGRect(origin: origin, size: dimensions)
    }

    private static func isMinimized(_ window: AXUIElement) -> Bool {
        var minimized: CFTypeRef?
        guard AXUIElementCopyAttributeValue(window, kAXMinimizedAttribute as CFString, &minimized) == .success else { return false }
        return (minimized as? Bool) == true
    }

    private static func waitUntilFrontmost(
        bundleIdentifier: String,
        displayName: String,
        timeout: TimeInterval = 4
    ) async throws {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if NSWorkspace.shared.frontmostApplication?.bundleIdentifier == bundleIdentifier {
                return
            }
            try? await Task.sleep(nanoseconds: 60_000_000)
        }
        throw Failure.didNotBecomeActive(name: displayName)
    }

    /// `kVK_ANSI_V` is a physical key position, not the letter "V", so this
    /// works on Dvorak and on non-Latin layouts where a character-based lookup
    /// would send the wrong key.
    private static let virtualKeyV: CGKeyCode = 0x09

    private static func pressCommandV() throws {
        let source = CGEventSource(stateID: .combinedSessionState)
        guard
            let keyDown = CGEvent(keyboardEventSource: source, virtualKey: virtualKeyV, keyDown: true),
            let keyUp = CGEvent(keyboardEventSource: source, virtualKey: virtualKeyV, keyDown: false)
        else { throw Failure.eventCreationFailed }

        keyDown.flags = .maskCommand
        keyUp.flags = .maskCommand
        // The HID tap posts as if the key were physically pressed, which is what
        // reaches an app that is not listening for annotated session events.
        keyDown.post(tap: .cghidEventTap)
        keyUp.post(tap: .cghidEventTap)
    }
}
