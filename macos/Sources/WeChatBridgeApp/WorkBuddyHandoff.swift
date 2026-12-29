import AppKit
import Combine
import WeChatBridgeCore

/// A successful automatic copy and a direct WeCom → WorkBuddy activation can
/// arrive in either order. Never hide an already active WorkBuddy session.
@MainActor
final class WorkBuddyHandoff {
    enum Foreground: Equatable {
        case weCom(pid_t)
        case workBuddy(pid_t)
        case other
    }

    private struct Transition {
        let source: pid_t
        let target: pid_t
        let time: TimeInterval
    }

    private let current: () -> Foreground
    private let now: () -> TimeInterval
    private let changeCount: () -> Int
    private let returnFocus: (pid_t, pid_t) -> Void
    private var foreground: Foreground
    private var transition: Transition?
    private var waiting: (time: TimeInterval, changeCount: Int)?
    private var observer: AnyCancellable?

    init(
        current: @escaping () -> Foreground,
        now: @escaping () -> TimeInterval,
        changeCount: @escaping () -> Int,
        returnFocus: @escaping (pid_t, pid_t) -> Void
    ) {
        self.current = current
        self.now = now
        self.changeCount = changeCount
        self.returnFocus = returnFocus
        self.foreground = current()
    }

    convenience init(
        weComID: String = "com.tencent.WeWorkMac",
        workBuddyIDs: [String] = AgentID.workBuddy.bundleIdentifiers
    ) {
        let workspace = NSWorkspace.shared
        func identify(_ app: NSRunningApplication?) -> Foreground {
            guard let app, let id = app.bundleIdentifier else { return .other }
            if id == weComID { return .weCom(app.processIdentifier) }
            if workBuddyIDs.contains(id) { return .workBuddy(app.processIdentifier) }
            return .other
        }
        self.init(
            current: { identify(workspace.frontmostApplication) },
            now: { ProcessInfo.processInfo.systemUptime },
            changeCount: { NSPasteboard.general.changeCount }
        ) { source, target in
            // Recheck both live processes immediately before the request. Never
            // launch an app, quit a running task, or activate over a third app.
            guard let previous = NSRunningApplication(processIdentifier: source),
                  identify(previous) == .weCom(source), !previous.isTerminated,
                  let buddy = workspace.frontmostApplication,
                  identify(buddy) == .workBuddy(target), buddy.isActive, !buddy.isHidden else { return }
            // On macOS a hide request may take effect asynchronously even
            // when hide() returns false. Ask once, then yield to any new focus.
            buddy.hide()
            if let active = workspace.frontmostApplication, active != buddy { return }
            previous.activate(options: [])
        }
        observer = workspace.notificationCenter.publisher(for: NSWorkspace.didActivateApplicationNotification)
            .receive(on: RunLoop.main)
            .sink { [weak self] notification in
                let app = notification.userInfo?[NSWorkspace.applicationUserInfoKey] as? NSRunningApplication
                self?.activated(identify(app))
            }
    }

    func activated(_ app: Foreground) {
        guard app != foreground else { return }
        let previous = foreground
        foreground = app
        transition = nil
        defer { waiting = nil }
        guard case let .weCom(source) = previous, case let .workBuddy(target) = app else { return }
        if let waiting, now() - waiting.time <= 3, changeCount() == waiting.changeCount,
           current() == app {
            returnFocus(source, target)
        } else {
            transition = Transition(source: source, target: target, time: now())
        }
    }

    /// A first observation predating the switch by a long time may be a
    /// stalled write. A slow queue must not pull focus back minutes later.
    func copied(firstSeen: TimeInterval, changeCount: Int) {
        let time = now()
        defer { transition = nil }
        waiting = nil
        guard time - firstSeen <= 20, current() == foreground else { return }
        if let transition, time - transition.time <= 15,
           foreground == .workBuddy(transition.target) {
            returnFocus(transition.source, transition.target)
        } else if case .weCom = foreground {
            // A cold launch can put WorkBuddy in front just after the ZIP arrives.
            waiting = (time, changeCount)
        }
    }

    func cancel() {
        transition = nil
        waiting = nil
    }
}
