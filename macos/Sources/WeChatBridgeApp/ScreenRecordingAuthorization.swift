import AppKit
import Combine
import CoreGraphics
import Foundation

@MainActor
final class ScreenRecordingAuthorization: ObservableObject {
    @Published private(set) var isGranted: Bool
    private let preflight: @MainActor () -> Bool
    private let requestAccess: @MainActor () -> Bool
    private let openSettings: @MainActor () -> Void
    private let relaunchApp: @MainActor () -> Void

    init(
        preflight: @escaping @MainActor () -> Bool = { CGPreflightScreenCaptureAccess() },
        requestAccess: @escaping @MainActor () -> Bool = { CGRequestScreenCaptureAccess() },
        openSettings: @escaping @MainActor () -> Void = ScreenRecordingAuthorization.openSystemSettingsDefault,
        relaunchApp: @escaping @MainActor () -> Void = ScreenRecordingAuthorization.relaunchCurrentApp
    ) {
        self.preflight = preflight
        self.requestAccess = requestAccess
        self.openSettings = openSettings
        self.relaunchApp = relaunchApp
        self.isGranted = preflight()
    }

    func refresh() {
        let value = preflight()
        if value != isGranted { isGranted = value }
    }

    func request() {
        guard !isGranted else { return }
        _ = requestAccess()
        refresh()
    }

    func openSystemSettings() {
        openSettings()
    }

    /// Screen Recording permission on macOS is cached per-process by TCC; after
    /// toggling it on in System Settings, the app must relaunch to observe it.
    func relaunch() {
        relaunchApp()
    }

    private static func openSystemSettingsDefault() {
        guard let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_ScreenCapture") else { return }
        NSWorkspace.shared.open(url)
    }

    /// Waits for the current process to exit before reopening the bundle so the
    /// single-instance check in `AppDelegate` never terminates the fresh launch.
    private static func relaunchCurrentApp() {
        let pid = ProcessInfo.processInfo.processIdentifier
        let bundlePath = Bundle.main.bundleURL.path
        let process = Process()
        process.executableURL = URL(fileURLWithPath: "/bin/sh")
        process.arguments = [
            "-c",
            "pid=$1; app=$2; i=0; while kill -0 \"$pid\" 2>/dev/null && [ $i -lt 50 ]; do sleep 0.1; i=$((i+1)); done; open \"$app\"",
            "relaunch",
            String(pid),
            bundlePath
        ]
        try? process.run()
        NSApp.terminate(nil)
    }
}
