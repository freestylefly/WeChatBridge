import XCTest
import Foundation
@testable import WeChatBridgeApp
import WeChatBridgeCore

final class ShareEntryAvailabilityTests: XCTestCase {
    @MainActor
    func testMissingAppsCannotEnableAndDoNotStartAnElection() {
        let probe = ShareEntryProbe(isAppInstalled: { _ in false }, customTargets: { [] })
        for action in ShareAction.allCases where action.targetBundleIdentifier != nil {
            probe.setEnabled(true, for: action)
            XCTAssertNotNil(probe.enablingFailure)
            XCTAssertFalse(probe.isOn(action))
            XCTAssertFalse(probe.isSwitching(action))
        }
    }

    @MainActor
    func testInstalledAppIsCheckedAgainAfterRemoval() {
        var installed = true
        let probe = ShareEntryProbe(isAppInstalled: { _ in installed })
        XCTAssertNil(probe.installationFailure(for: .obsidian))
        installed = false
        XCTAssertNotNil(probe.installationFailure(for: .obsidian))
    }

    @MainActor
    func testCustomEntryNeedsAnInstalledTarget() {
        var targets: [ForwardTarget] = []
        let probe = ShareEntryProbe(isAppInstalled: { $0 == "installed.app" }, customTargets: { targets })
        XCTAssertNotNil(probe.installationFailure(for: .custom))
        targets = [ForwardTarget(bundleIdentifier: "missing.app", displayName: "Missing", addedAt: Date())]
        XCTAssertNotNil(probe.installationFailure(for: .custom))
        targets.append(ForwardTarget(bundleIdentifier: "installed.app", displayName: "Installed", addedAt: Date()))
        XCTAssertNil(probe.installationFailure(for: .custom))
    }

    @MainActor
    func testLocalEntriesDoNotRequireAnApp() {
        let probe = ShareEntryProbe(isAppInstalled: { _ in XCTFail("Unexpected app check"); return false })
        for action in [ShareAction.folder, .collect, .clipboard] {
            XCTAssertNil(probe.installationFailure(for: action))
        }
    }

    func testLaunchWindowPolicyOpensOnExplicitLaunchAndActiveReopenOnly() {
        XCTAssertTrue(LaunchWindowPolicy.shouldOpenWindowOnLaunch(launchedInBackground: false, launchedAsLoginItem: false))
        XCTAssertFalse(LaunchWindowPolicy.shouldOpenWindowOnLaunch(launchedInBackground: true, launchedAsLoginItem: false))
        XCTAssertFalse(LaunchWindowPolicy.shouldOpenWindowOnLaunch(launchedInBackground: false, launchedAsLoginItem: true))

        XCTAssertTrue(LaunchWindowPolicy.shouldOpenWindowOnReopen(isActive: true, hasVisibleWindows: false))
        XCTAssertTrue(LaunchWindowPolicy.shouldOpenWindowOnReopen(isActive: true, hasVisibleWindows: true))
        XCTAssertFalse(LaunchWindowPolicy.shouldOpenWindowOnReopen(isActive: false, hasVisibleWindows: false))
        XCTAssertFalse(LaunchWindowPolicy.shouldOpenWindowOnReopen(isActive: false, hasVisibleWindows: true))

        let now = Date()
        XCTAssertFalse(LaunchWindowPolicy.shouldOpenWindowOnActivationAfterReopen(pendingReopenUntil: nil, now: now))
        XCTAssertTrue(LaunchWindowPolicy.shouldOpenWindowOnActivationAfterReopen(
            pendingReopenUntil: now.addingTimeInterval(0.5),
            now: now
        ))
        XCTAssertFalse(LaunchWindowPolicy.shouldOpenWindowOnActivationAfterReopen(
            pendingReopenUntil: now.addingTimeInterval(-0.1),
            now: now
        ))
    }

    @MainActor
    func testSettingsWindowReachabilityDetectsOffscreenSavedFrames() {
        let primary = NSRect(x: 0, y: 0, width: 1440, height: 900)
        XCTAssertTrue(SettingsWindowController.isFrameReachable(
            NSRect(x: 200, y: 120, width: 780, height: 560),
            on: [primary]
        ))
        XCTAssertFalse(SettingsWindowController.isFrameReachable(
            NSRect(x: 2200, y: 120, width: 780, height: 560),
            on: [primary]
        ))
    }

    func testRegisterExtensionsFallsBackToLSRegisterAndReprobes() throws {
        let appURL = URL(fileURLWithPath: NSTemporaryDirectory())
            .appendingPathComponent(UUID().uuidString)
            .appendingPathExtension("app")
        let plugIns = appURL.appendingPathComponent("Contents/PlugIns", isDirectory: true)
        let appex = plugIns.appendingPathComponent("ShareCodex.appex", isDirectory: true)
        try FileManager.default.createDirectory(at: appex, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: appURL) }

        let discovered = ShareEntryProbe.discoverAppexURLs(in: appURL)
        XCTAssertEqual(discovered.map(\.lastPathComponent), ["ShareCodex.appex"])

        let lock = NSLock()
        var commands: [(String, [String])] = []
        var registered = false
        let entries: [(ShareAction, String)] = [(.codex, "com.example.app.ShareCodex")]

        let states = ShareEntryProbe.registerExtensions(
            bundleURL: appURL,
            appexURLs: discovered,
            entries: entries
        ) { path, args in
            lock.lock()
            defer { lock.unlock() }
            commands.append((path, args))
            if path == ShareEntryProbe.lsregisterPath {
                registered = true
                return .init(status: 0, text: "")
            }
            if path == ShareEntryProbe.pluginkitPath, args.first == "-m" {
                return .init(status: 0, text: registered ? "     com.example.app.ShareCodex(1.0)\n" : "")
            }
            return .init(status: 0, text: "")
        }

        XCTAssertEqual(states[.codex], .disabled)
        let expectedAppexPath = discovered[0].path
        XCTAssertTrue(commands.contains { $0.0 == ShareEntryProbe.pluginkitPath && $0.1 == ["-a", expectedAppexPath] })
        XCTAssertTrue(commands.contains { $0.0 == ShareEntryProbe.lsregisterPath && $0.1 == ["-f", appURL.path] })
    }

    @MainActor
    func testReregisterReportsActionableMessageWhenStillUnregistered() async throws {
        let appURL = URL(fileURLWithPath: NSTemporaryDirectory())
            .appendingPathComponent(UUID().uuidString)
            .appendingPathExtension("app")
        try FileManager.default.createDirectory(
            at: appURL.appendingPathComponent("Contents/PlugIns", isDirectory: true),
            withIntermediateDirectories: true
        )
        defer { try? FileManager.default.removeItem(at: appURL) }

        let probe = ShareEntryProbe(
            bundleIdentifier: { "com.example.app" },
            bundleURL: { appURL },
            runTool: { _, _ in .init(status: 0, text: "") }
        )
        probe.reregister()
        try await Task.sleep(nanoseconds: 150_000_000)
        XCTAssertFalse(probe.isRegistering)
        XCTAssertTrue(probe.hasUnregisteredEntry)
        XCTAssertTrue(probe.registrationFailed)
        XCTAssertNotNil(probe.registrationMessage)
    }
}
