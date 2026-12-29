import AppKit
import Foundation
import Testing
@testable import WeChatBridgeApp

@MainActor
struct WeComClipboardTests {
    private let root = FileManager.default.temporaryDirectory.resolvingSymlinksInPath()
        .appendingPathComponent(UUID().uuidString, isDirectory: true)
    private var folder: URL { root.appendingPathComponent("chat-history", isDirectory: true) }

    private func makeZIP(_ name: String, source: String? = "wecom") throws -> URL {
        let fm = FileManager.default
        try fm.createDirectory(at: folder, withIntermediateDirectories: true)
        try Data("Alice: Hi\nBob: Hello".utf8).write(to: root.appendingPathComponent("聊天记录.txt"))
        let url = folder.appendingPathComponent(name).appendingPathExtension("zip")
        var entries = ["聊天记录.txt"]
        if let source {
            try JSONEncoder().encode(["source": source]).write(to: root.appendingPathComponent("source.json"))
            entries.append("source.json")
        }
        let zip = Process()
        zip.executableURL = URL(fileURLWithPath: "/usr/bin/zip")
        zip.currentDirectoryURL = root
        zip.arguments = ["-q", url.path] + entries
        try zip.run()
        zip.waitUntilExit()
        try #require(zip.terminationStatus == 0)
        return url
    }

    @Test func disabledByDefaultAndPersistsOptIn() throws {
        let suite = UUID().uuidString
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let settings = Preferences(defaults: defaults)
        #expect(!settings.copyWeComZIP)
        settings.copyWeComZIP = true
        #expect(Preferences(defaults: defaults).copyWeComZIP)
        settings.copyWeComZIP = false
        #expect(!Preferences(defaults: defaults).copyWeComZIP)
    }

    @Test func ignoresExistingAndUnrelatedFiles() async throws {
        defer { try? FileManager.default.removeItem(at: root) }
        let old = try makeZIP("old")
        let scanner = WeComArchiveScanner(folder: folder)
        #expect(await scanner.scan(changeCount: 1) == nil)
        _ = try makeZIP("personal", source: "wechat")
        _ = try makeZIP("unknown", source: nil)
        _ = try makeZIP("oversized", source: String(repeating: "x", count: 65536))
        try FileManager.default.createSymbolicLink(at: folder.appendingPathComponent("link.zip"), withDestinationURL: old)
        #expect(await scanner.scan(changeCount: 2) == nil)
        #expect(await scanner.scan(changeCount: 3) == nil)
        let url = try makeZIP("企微 记录")
        #expect(await scanner.scan(changeCount: 4) == nil)
        let next = await scanner.scan(changeCount: 5)
        #expect(next?.file.url == url)
        #expect(next?.changeCount == 4)
        #expect(await scanner.scan(changeCount: 6) == nil)
        let restarted = WeComArchiveScanner(folder: folder)
        #expect(await restarted.scan(changeCount: 7) == nil)
        #expect(await restarted.scan(changeCount: 8) == nil)
    }

    @Test func waitsForDirectoryAndCompleteZIP() async throws {
        defer { try? FileManager.default.removeItem(at: root) }
        let scanner = WeComArchiveScanner(folder: folder)
        #expect(await scanner.scan(changeCount: 0) == nil)
        #expect(!FileManager.default.fileExists(atPath: folder.path))
        let url = try makeZIP("partial")
        let complete = try Data(contentsOf: url)
        try complete.prefix(40).write(to: url)
        #expect(await scanner.scan(changeCount: 1) == nil)
        #expect(await scanner.scan(changeCount: 2) == nil)
        try complete.write(to: url)
        #expect(await scanner.scan(changeCount: 3) == nil)
        let next = await scanner.scan(changeCount: 4)
        #expect(next?.file.url == url)
        #expect(next?.changeCount == 1)
    }

    @Test func simultaneousArrivalsRequireConfirmation() async throws {
        defer { try? FileManager.default.removeItem(at: root) }
        let scanner = WeComArchiveScanner(folder: folder)
        _ = await scanner.scan(changeCount: 0)
        _ = try makeZIP("first")
        let last = try makeZIP("second")
        _ = await scanner.scan(changeCount: 1)
        let next = await scanner.scan(changeCount: 1)
        #expect(next?.multiple == true)
        #expect(next?.file.url == last)
        #expect(await scanner.scan(changeCount: 1) == nil)
    }

    @Test func autoCopiesOneFileAndLeavesOriginalUntouched() async throws {
        defer { try? FileManager.default.removeItem(at: root) }
        let board = NSPasteboard.withUniqueName()
        defer { board.releaseGlobally() }
        let scanner = WeComArchiveScanner(folder: folder)
        _ = await scanner.scan(changeCount: board.changeCount)
        let url = try makeZIP("chat")
        let original = try Data(contentsOf: url)
        _ = await scanner.scan(changeCount: board.changeCount)
        let result = await scanner.scan(changeCount: board.changeCount)
        var operations: [@MainActor () async -> Void] = []
        var statuses: [WeComClipboard.Status] = []
        let monitor = WeComClipboard(board: board, enqueue: { operations.append($0) }) { status, _ in
            statuses.append(status)
        }
        monitor.receive(try #require(result))
        try #require(operations.count == 1)
        await operations.removeFirst()()
        #expect(statuses == [.copied])
        #expect(board.pasteboardItems?.count == 1)
        #expect(board.types?.contains(.fileURL) == true)
        #expect(board.types?.contains(.string) == false)
        let after = try Data(contentsOf: url)
        #expect(original == after)
        #expect(await scanner.scan(changeCount: board.changeCount) == nil)
    }

    @Test func rechecksClipboardInsideQueueAndOffersManualCopy() async throws {
        defer { try? FileManager.default.removeItem(at: root) }
        let board = NSPasteboard.withUniqueName()
        defer { board.releaseGlobally() }
        let url = try makeZIP("test")
        let file = try #require(WeComArchive(url))
        var operations: [@MainActor () async -> Void] = []
        var manual: (() -> Void)?
        var statuses: [WeComClipboard.Status] = []
        let monitor = WeComClipboard(board: board, enqueue: { operations.append($0) }) {
            statuses.append($0)
            manual = $1
        }
        monitor.receive(.init(file: file, changeCount: board.changeCount))
        board.clearContents()
        board.setString("other copy", forType: .string)
        try #require(operations.count == 1)
        await operations.removeFirst()()
        #expect(board.string(forType: .string) == "other copy")
        #expect(statuses == [.manual])
        manual?()
        try #require(operations.count == 1)
        await operations.removeFirst()()
        #expect(statuses == [.manual, .copied])
        let urls = board.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true]) as? [URL]
        #expect(urls == [url])
        try FileManager.default.removeItem(at: url)
        let before = board.changeCount
        manual?()
        try #require(operations.count == 1)
        await operations.removeFirst()()
        #expect(board.changeCount == before)
        #expect(statuses.last == .unavailable)
    }

    @Test func optOutCancelsQueuedDelivery() async throws {
        defer { try? FileManager.default.removeItem(at: root) }
        let board = NSPasteboard.withUniqueName()
        defer { board.releaseGlobally() }
        let file = try #require(WeComArchive(try makeZIP("queued")))
        var queued: (@MainActor () async -> Void)?
        let before = board.changeCount
        var monitor: WeComClipboard? = WeComClipboard(board: board, enqueue: { queued = $0 }) { _, _ in
            Issue.record("Opt-out should discard pending deliveries")
        }
        monitor?.start(folder: folder)
        monitor?.receive(.init(file: file, changeCount: before))
        monitor = nil
        let operation = try #require(queued)
        await operation()
        #expect(board.changeCount == before)
    }
}
