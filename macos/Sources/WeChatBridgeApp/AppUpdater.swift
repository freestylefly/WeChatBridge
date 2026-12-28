import Combine
import Foundation
import Sparkle

/// Owns update checking for the status menu and the 关于 pane.
///
/// Two engines share this front:
/// - If a build explicitly embeds `SUFeedURL`, Sparkle runs its own appcast flow.
/// - Otherwise (including domestic distribution via cnb.cool Release), `ReleaseUpdateService`
///   runs a three-tier chain: Tencent cnb.cool Release (primary, in-app one-click download +
///   SHA-256 verification + atomic replace & relaunch) -> GitHub Releases (fallback 1) ->
///   蓝奏云 share folder (`LanzouUpdateChecker`, fallback 2).
@MainActor
final class AppUpdater: ObservableObject {
    @Published private(set) var canCheckForUpdates = false

    private let controller: SPUStandardUpdaterController
    private let isConfigured: Bool
    private var canCheckObserver: AnyCancellable?
    private var stateObserver: AnyCancellable?

    /// Multi-channel updater (cnb.cool primary -> GitHub fallback -> 蓝奏云 fallback).
    let releaseUpdater: ReleaseUpdateService

    /// Where a manual check shows its progress and result: the 关于 pane.
    /// The app delegate points this at `openMainWindow(.about)`.
    var showUpdatePane: (() -> Void)?

    private let defaults: UserDefaults
    static let automaticCheckKey = "UpdateCheckAutomatically"
    static let lastAutomaticCheckKey = "UpdateLastCheckAt"

    init(
        bundle: Bundle = .main,
        defaults: UserDefaults = .standard,
        releaseUpdater: ReleaseUpdateService? = nil
    ) {
        self.defaults = defaults
        self.releaseUpdater = releaseUpdater ?? ReleaseUpdateService(bundle: bundle)
        isConfigured = bundle.object(forInfoDictionaryKey: "SUFeedURL") != nil
        controller = SPUStandardUpdaterController(
            startingUpdater: isConfigured,
            updaterDelegate: nil,
            userDriverDelegate: nil
        )
        defaults.register(defaults: [Self.automaticCheckKey: false])

        if isConfigured {
            canCheckForUpdates = controller.updater.canCheckForUpdates
            canCheckObserver = controller.updater
                .publisher(for: \.canCheckForUpdates)
                .receive(on: RunLoop.main)
                .removeDuplicates()
                .sink { [weak self] canCheck in
                    self?.canCheckForUpdates = canCheck
                }
        } else {
            canCheckForUpdates = true
            stateObserver = self.releaseUpdater.$state
                .receive(on: RunLoop.main)
                .sink { [weak self] _ in
                    guard let self else { return }
                    self.canCheckForUpdates = !self.releaseUpdater.isBusy
                    self.objectWillChange.send()
                }
        }
    }

    /// Sparkle shows its own dialogs; the multi-channel updater surfaces status in 关于.
    var usesSparkleFeed: Bool { isConfigured }
    var updateState: ReleaseUpdateService.State { releaseUpdater.state }
    var availableUpdate: ReleaseUpdateService.UpdateRelease? {
        isConfigured ? nil : releaseUpdater.availableUpdate
    }

    var automaticallyChecksForUpdates: Bool {
        get {
            guard isConfigured else {
                return defaults.bool(forKey: Self.automaticCheckKey)
            }
            return controller.updater.automaticallyChecksForUpdates
        }
        set {
            guard isConfigured else {
                defaults.set(newValue, forKey: Self.automaticCheckKey)
                objectWillChange.send()
                return
            }
            objectWillChange.send()
            controller.updater.automaticallyChecksForUpdates = newValue
        }
    }

    func checkForUpdates() {
        guard isConfigured else {
            showUpdatePane?()
            Task { await releaseUpdater.check() }
            return
        }
        controller.checkForUpdates(nil)
    }

    func installAvailableUpdate() {
        guard !isConfigured, let release = releaseUpdater.availableUpdate else { return }
        showUpdatePane?()
        releaseUpdater.startInstall(release)
    }

    func cancelInstall() {
        releaseUpdater.cancelInstall()
    }

    /// The once-a-day quiet check, called at launch. A hit stays silent —
    /// the status menu turns into an update entry without popping a window over WeChat.
    func checkForUpdatesInBackgroundIfDue() {
        guard !isConfigured, automaticallyChecksForUpdates, !releaseUpdater.isBusy else { return }
        let lastCheck = defaults.object(forKey: Self.lastAutomaticCheckKey) as? Date ?? .distantPast
        let elapsed = Date().timeIntervalSince(lastCheck)
        guard elapsed < 0 || elapsed >= 24 * 60 * 60 else { return }
        if case .readyInFinder = releaseUpdater.state { return }
        defaults.set(Date(), forKey: Self.lastAutomaticCheckKey)
        Task { await releaseUpdater.check() }
    }
}
