import AppKit
import WeChatBridgeCore
import Foundation

/// Notices that the extension published a batch.
///
/// Four independent triggers, because none of them is reliable alone:
/// distributed + Darwin notifications are fast when the app is already running;
/// the directory source catches a batch committed while the app was busy or a
/// notification was lost; wake/activate rescans cover sleep; and a lightweight
/// fallback poll catches lost notifications or a vanished directory descriptor.
/// All funnel into one debounced rescan, and the directory is always the answer.
@MainActor
final class InboxWatcher {
    private let inbox: Inbox
    private let onChange: () -> Void
    private let pollIntervalNanoseconds: UInt64
    private var source: DispatchSourceFileSystemObject?
    private var descriptor: CInt = -1
    private var debounce: Task<Void, Never>?
    private var pollTask: Task<Void, Never>?
    private var observers: [(NotificationCenter, NSObjectProtocol)] = []
    private var darwinObserverInstalled = false
    private var lastSnapshot: DirectorySnapshot?

    private struct DirectorySnapshot: Equatable {
        let readyEntries: Set<String>
        let failureEntries: Set<String>
    }

    init(
        inbox: Inbox,
        pollInterval: TimeInterval = 2.0,
        onChange: @escaping () -> Void
    ) {
        self.inbox = inbox
        self.pollIntervalNanoseconds = UInt64(max(0.2, pollInterval) * 1_000_000_000)
        self.onChange = onChange
    }

    deinit {
        source?.cancel()
        debounce?.cancel()
        pollTask?.cancel()
        for (center, observer) in observers {
            center.removeObserver(observer)
        }
        if darwinObserverInstalled {
            CFNotificationCenterRemoveEveryObserver(
                CFNotificationCenterGetDarwinNotifyCenter(),
                Unmanaged.passUnretained(self).toOpaque()
            )
        }
    }

    func start() {
        let distributed = DistributedNotificationCenter.default()
        observers.append((
            distributed,
            distributed.addObserver(
                forName: InboxSignal.didChange,
                object: nil,
                queue: .main
            ) { [weak self] _ in
                MainActor.assumeIsolated { self?.schedule() }
            }
        ))

        installDarwinObserver()

        for name in [
            NSApplication.didBecomeActiveNotification,
            NSWorkspace.didWakeNotification,
        ] {
            let center = name == NSWorkspace.didWakeNotification
                ? NSWorkspace.shared.notificationCenter
                : NotificationCenter.default
            observers.append((
                center,
                center.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
                    MainActor.assumeIsolated { self?.schedule() }
                }
            ))
        }

        lastSnapshot = captureSnapshot()
        startDirectorySource()
        startFallbackPolling()
        schedule()
    }

    private func installDarwinObserver() {
        guard !darwinObserverInstalled else { return }
        darwinObserverInstalled = true
        let pointer = Unmanaged.passUnretained(self).toOpaque()
        CFNotificationCenterAddObserver(
            CFNotificationCenterGetDarwinNotifyCenter(),
            pointer,
            { _, observer, _, _, _ in
                guard let observer else { return }
                let watcher = Unmanaged<InboxWatcher>.fromOpaque(observer).takeUnretainedValue()
                Task { @MainActor [weak watcher] in
                    watcher?.schedule()
                }
            },
            InboxSignal.didChange.rawValue as CFString,
            nil,
            .deliverImmediately
        )
    }

    /// Lightweight fallback when Darwin/Distributed notifications are dropped
    /// or the directory kqueue descriptor was invalidated. Only triggers a full
    /// reload when `Ready` or `Failures` contents actually changed (or when a
    /// pending intent is still sitting in `Ready`).
    private func startFallbackPolling() {
        pollTask?.cancel()
        let interval = pollIntervalNanoseconds
        pollTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: interval)
                guard !Task.isCancelled, let self else { break }
                if self.source == nil {
                    self.startDirectorySource()
                }
                let current = self.captureSnapshot()
                if current != self.lastSnapshot {
                    self.lastSnapshot = current
                    self.schedule()
                }
            }
        }
    }

    private func captureSnapshot() -> DirectorySnapshot {
        let fm = FileManager.default
        let ready = (try? fm.contentsOfDirectory(atPath: inbox.ready.path)) ?? []
        let failures = (try? fm.contentsOfDirectory(atPath: inbox.failures.path)) ?? []
        return DirectorySnapshot(
            readyEntries: Set(ready.filter { !$0.hasPrefix(".") }),
            failureEntries: Set(failures.filter { !$0.hasPrefix(".") })
        )
    }

    /// The watched descriptor is the `Ready` directory itself: committing a
    /// batch is a rename *into* it, which shows up as a write on the directory
    /// rather than on any file inside.
    private func startDirectorySource() {
        try? inbox.prepareDirectories()
        let descriptor = open(inbox.ready.path, O_EVTONLY)
        guard descriptor >= 0 else { return }
        self.descriptor = descriptor

        let source = DispatchSource.makeFileSystemObjectSource(
            fileDescriptor: descriptor,
            eventMask: [.write, .rename, .delete],
            queue: .main
        )
        source.setEventHandler { [weak self] in
            guard let self else { return }
            MainActor.assumeIsolated {
                // A deleted or renamed Ready directory (a user tidying the
                // container by hand) invalidates the descriptor; rebuild rather
                // than watching a vanished inode forever.
                let data = source.data
                if data.contains(.delete) || data.contains(.rename) {
                    self.restartDirectorySource()
                }
                self.schedule()
            }
        }
        source.setCancelHandler { [descriptor] in
            close(descriptor)
        }
        source.resume()
        self.source = source
    }

    private func restartDirectorySource() {
        source?.cancel()
        source = nil
        descriptor = -1
        startDirectorySource()
    }

    /// The extension writes a manifest and renames a directory; several events
    /// can arrive for one share. Coalescing keeps that to a single rescan.
    private func schedule() {
        debounce?.cancel()
        debounce = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 120_000_000)
            guard !Task.isCancelled, let self else { return }
            self.lastSnapshot = self.captureSnapshot()
            self.onChange()
        }
    }
}
