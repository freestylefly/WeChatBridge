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
                report(.unavailable, nil)
                return
            }
            let manual: () -> Void = { [weak self] in self?.copy(file) }
            // Check inside the same queue as Agent delivery, after any previous
            // launch/paste has finished. A manual copy is a fresh user gesture.
            if let automatic, automatic.multiple || board.changeCount != automatic.changeCount {
                report(.manual, manual)
            } else if FilePasteboard.write([file.url], to: board) {
                report(.copied, manual)
            } else {
                report(.unavailable, manual)
            }
        }
    }
}

struct WeComArchive: Equatable, Sendable {
    let url: URL
    let created: Int64
    private let inode: UInt64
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

    /// Only the root marker is needed. Do not expand transcripts or attachments.
    /// Bound both the output and the lifetime of the system ZIP reader.
    func source() -> Source {
        guard size > 22, isCurrent else { return .incomplete }
        let process = Process()
        let pipe = Pipe()
        process.executableURL = URL(fileURLWithPath: "/usr/bin/unzip")
        process.arguments = ["-p", url.path, "source.json"]
        process.environment = ["LANG": "C"]
        process.standardInput = FileHandle.nullDevice
        process.standardError = FileHandle.nullDevice
        process.standardOutput = pipe
        do { try process.run() } catch { return .incomplete }

        // unzip may trap SIGTERM while blocked on a full pipe.
        let stop: @Sendable () -> Void = {
            if process.isRunning && process.processIdentifier > 0 {
                _ = kill(process.processIdentifier, SIGKILL)
            }
        }
        let deadline = DispatchWorkItem(block: stop)
        DispatchQueue.global(qos: .utility).asyncAfter(deadline: .now() + 3, execute: deadline)
        defer { deadline.cancel() }

        let limit = 4096
        var data = Data()
        do {
            while let chunk = try pipe.fileHandleForReading.read(upToCount: limit + 1 - data.count), !chunk.isEmpty {
                data.append(chunk)
                if data.count > limit {
                    stop()
                    process.waitUntilExit()
                    return .other
                }
            }
        } catch {
            stop()
            process.waitUntilExit()
            return .incomplete
        }
        process.waitUntilExit()
        guard process.terminationReason == .exit, isCurrent else { return .incomplete }
        if process.terminationStatus == 11 { return .other } // No source.json.
        guard process.terminationStatus == 0 else { return .incomplete }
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
    }

    private struct Pending {
        var file: WeComArchive
        let changeCount: Int
        var attempts = 0
    }

    private let folder: URL
    private var known: Set<URL>?
    private var pending: [URL: Pending] = [:]
    private var lastDelivered: Int64 = 0
    private var directoryDate: Date?
    private var idleScans = 0

    init(folder: URL) { self.folder = folder }

    func scan(changeCount: Int) -> Arrival? {
        // A cheap stat when idle. Periodically rescan even if the directory
        // timestamp didn't advance. Never create a directory for WorkBuddy.
        let fm = FileManager.default
        let date = (try? fm.attributesOfItem(atPath: folder.path))?[.modificationDate] as? Date
        if known != nil, pending.isEmpty, directoryDate == date, idleScans < 15 {
            idleScans += 1
            return nil
        }
        let files: Set<URL>
        do {
            guard folder.resolvingSymlinksInPath().path == folder.path else { return nil }
            let names = try fm.contentsOfDirectory(atPath: folder.path)
            files = Set(names.lazy.filter { !$0.hasPrefix(".") && $0.lowercased().hasSuffix(".zip") }
                .map { [folder] in folder.appendingPathComponent($0, isDirectory: false) })
        } catch CocoaError.fileReadNoSuchFile {
            files = []
        } catch {
            return nil
        }
        idleScans = 0
        directoryDate = date
        let previous = known
        known = files
        guard let previous else { return nil } // Baseline on every launch and opt-in.

        var ready: [Arrival] = []
        for url in Array(pending.keys) {
            guard !Task.isCancelled else { return nil }
            guard var candidate = pending[url], files.contains(url),
                  let file = WeComArchive(url), file.created >= lastDelivered else {
                pending[url] = nil
                continue
            }
            if candidate.file != file {
                pending[url] = Pending(file: file, changeCount: candidate.changeCount)
                continue
            }
            switch file.source() {
            case .incomplete:
                candidate.attempts += 1
                pending[url] = candidate.attempts < 15 ? candidate : nil
            case .other:
                pending[url] = nil
            case .wecom:
                pending[url] = nil
                ready.append(Arrival(file: file, changeCount: candidate.changeCount))
            }
        }
        for url in files.subtracting(previous) {
            if let file = WeComArchive(url) {
                pending[url] = Pending(file: file, changeCount: changeCount)
            }
        }
        guard var newest = ready.max(by: { $0.file.created < $1.file.created }) else { return nil }
        newest.multiple = ready.count > 1
        lastDelivered = newest.file.created
        return newest
    }
}
