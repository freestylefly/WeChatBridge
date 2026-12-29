import AppKit
import Darwin
import WeChatBridgeCore

/// An opt-in source in the resident app. WorkBuddy owns the files. They never
/// become inbox batches, so they cannot trigger a scene or another forward.
@MainActor
final class WeComClipboard {
    enum Status { case copied, manual, unavailable }

    private let board: NSPasteboard
    private let enqueue: (@escaping @MainActor () async -> Void) -> Void
    private let report: (Status, (() -> Void)?) -> Void
    var handoff: WorkBuddyHandoff?
    private var latest: WeComArchive?
    private var task: Task<Void, Never>?

    init(
        board: NSPasteboard = .general,
        enqueue: @escaping (@escaping @MainActor () async -> Void) -> Void,
        report: @escaping (Status, (() -> Void)?) -> Void
    ) {
        self.board = board
        self.enqueue = enqueue
        self.report = report
    }

    func start(
        folder: URL = FileManager.default.homeDirectoryForCurrentUser.resolvingSymlinksInPath()
            .appendingPathComponent(".workbuddy/app/tmp/chat-history", isDirectory: true)
    ) {
        guard task == nil else { return }
        let scanner = WeComArchiveScanner(folder: folder)
        task = Task { [weak self, board] in
            while !Task.isCancelled {
                if let arrival = await scanner.scan(changeCount: board.changeCount) {
                    self?.receive(arrival)
                }
                try? await Task.sleep(nanoseconds: 1_000_000_000)
            }
        }
    }

    // Releasing the monitor on opt-out also invalidates queued writes and menu actions.
    deinit { task?.cancel() }

    func receive(_ arrival: WeComArchiveScanner.Arrival) {
        latest = arrival.file
        copy(arrival.file, automatic: arrival)
    }

    private func copy(_ file: WeComArchive, automatic: WeComArchiveScanner.Arrival? = nil) {
        enqueue { [weak self] in
            guard let self, latest == file else { return }
            guard file.isCurrent else {
                handoff?.cancel()
                report(.unavailable, nil)
                return
            }
            let manual: () -> Void = { [weak self] in self?.copy(file) }
            // Check inside the same queue as Agent delivery, after any previous
            // launch/paste has finished. A manual copy is a fresh user gesture.
            if let automatic, automatic.multiple || board.changeCount != automatic.changeCount {
                handoff?.cancel()
                report(.manual, manual)
            } else if FilePasteboard.write([file.url], to: board) {
                if let automatic {
                    handoff?.copied(firstSeen: automatic.firstSeen, changeCount: board.changeCount)
                } else {
                    handoff?.cancel()
                }
                report(.copied, manual)
            } else {
                handoff?.cancel()
                report(.unavailable, manual)
            }
        }
    }
}

struct WeComArchive: Equatable, Sendable {
    let url: URL
    let created: Int64
    fileprivate let inode: UInt64
    private let modified: Int64
    private let size: Int64

    init?(_ url: URL) {
        var info = stat()
        guard url.pathExtension.lowercased() == "zip", lstat(url.path, &info) == 0,
              info.st_mode & S_IFMT == S_IFREG, info.st_nlink == 1 else { return nil }
        self.url = url
        created = Int64(info.st_birthtimespec.tv_sec) * 1_000_000_000 + Int64(info.st_birthtimespec.tv_nsec)
        inode = UInt64(info.st_ino)
        modified = Int64(info.st_mtimespec.tv_sec) * 1_000_000_000 + Int64(info.st_mtimespec.tv_nsec)
        size = info.st_size
    }

    var isCurrent: Bool {
        url.resolvingSymlinksInPath().path == url.path && WeComArchive(url) == self
    }

    enum Source { case wecom, other, incomplete }

    /// Open the literal path once and validate the same file before and after
    /// reading. A partially written ZIP will be retried on the next scan.
    func source() -> Source {
        guard size > 22, isCurrent else { return .incomplete }
        let fd = open(url.path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK)
        guard fd >= 0 else { return .incomplete }
        let handle = FileHandle(fileDescriptor: fd, closeOnDealloc: true)
        defer { try? handle.close() }
        var info = stat()
        guard fstat(fd, &info) == 0, info.st_ino == inode, info.st_nlink == 1,
              info.st_mode & S_IFMT == S_IFREG, info.st_size == size else { return .incomplete }

        let data: Data?
        do {
            data = try WeChatNativeArchive.rootFile(named: "source.json", in: handle, limit: 4096)
        } catch { return .incomplete }
        guard isCurrent else { return .incomplete }
        guard let data else { return .other }
        struct Marker: Decodable { let source: String }
        let marker = try? JSONDecoder().decode(Marker.self, from: data)
        return marker?.source == "wecom" ? .wecom : .other
    }
}

/// WorkBuddy writes the final ZIP in place. Unlike the shared inbox's atomic
/// rename into Ready, a directory event alone cannot tell us it is complete.
actor WeComArchiveScanner {
    struct Arrival: Sendable {
        let file: WeComArchive
        let changeCount: Int
        var multiple = false
        var firstSeen = ProcessInfo.processInfo.systemUptime
    }

    private struct Pending {
        let file: WeComArchive
        let changeCount: Int
        var firstSeen = ProcessInfo.processInfo.systemUptime
        var attempts = 0
        // Stop parsing unchanged partial data, but keep the original clipboard
        // generation if the writer resumes after a long pause.
        var waitingForChange: Bool { attempts >= 15 }
    }

    private let folder: URL
    // Creation order need not match completion order. A replacement at the
    // same path is a new arrival, but growing the same file is not.
    private var known: [URL: UInt64]?
    private var pending: [URL: Pending] = [:]
    private var directoryDate: Date?
    private var idleScans = 0

    init(folder: URL) { self.folder = folder }

    func scan(changeCount: Int) -> Arrival? {
        // A cheap stat when idle. Periodically rescan even if the directory
        // timestamp didn't advance. Never create a directory for WorkBuddy.
        let fm = FileManager.default
        let date = (try? fm.attributesOfItem(atPath: folder.path))?[.modificationDate] as? Date
        if known != nil, pending.values.allSatisfy(\.waitingForChange), directoryDate == date, idleScans < 15 {
            idleScans += 1
            return nil
        }
        var files: [URL: WeComArchive] = [:]
        var identities: [URL: UInt64] = [:]
        do {
            guard folder.resolvingSymlinksInPath().path == folder.path else { return nil }
            let names = try fm.contentsOfDirectory(atPath: folder.path)
            for name in names where !name.hasPrefix(".") && name.lowercased().hasSuffix(".zip") {
                let url = folder.appendingPathComponent(name, isDirectory: false)
                let file = WeComArchive(url)
                files[url] = file
                // A temporary hard link must not turn an old ZIP into a new
                // arrival when the extra link is removed.
                identities[url] = file?.inode ?? known?[url]
            }
        } catch CocoaError.fileReadNoSuchFile {
            // An absent folder is an empty baseline until WorkBuddy creates it.
        } catch {
            return nil
        }
        idleScans = 0
        directoryDate = date
        let previous = known
        known = identities
        guard let previous else { return nil } // Baseline on every launch and opt-in.

        var ready: [Arrival] = []
        pending = pending.filter { files[$0.key] != nil }
        for (url, file) in files {
            guard !Task.isCancelled else { return nil }
            guard var candidate = pending[url] else {
                if previous[url] != file.inode {
                    pending[url] = Pending(file: file, changeCount: changeCount)
                }
                continue
            }
            if candidate.file != file {
                pending[url] = Pending(file: file, changeCount: candidate.changeCount, firstSeen: candidate.firstSeen)
                continue
            }
            guard !candidate.waitingForChange else { continue }
            switch file.source() {
            case .incomplete:
                candidate.attempts += 1
                pending[url] = candidate
            case .other:
                pending[url] = nil
            case .wecom:
                pending[url] = nil
                ready.append(Arrival(file: file, changeCount: candidate.changeCount, firstSeen: candidate.firstSeen))
            }
        }
        guard var newest = ready.max(by: { $0.file.created < $1.file.created }) else { return nil }
        newest.multiple = ready.count > 1
        return newest
    }
}
