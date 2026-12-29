import AppKit
import Testing
@testable import WeChatBridgeApp

@MainActor
struct WorkBuddyHandoffTests {
    private typealias App = WorkBuddyHandoff.Foreground
    @MainActor
    private final class Fixture {
        var foreground = App.weCom(10)
        var time: TimeInterval = 100
        var count = 7
        var requests: [[pid_t]] = []
        lazy var handoff = WorkBuddyHandoff(
            current: { [unowned self] in foreground },
            now: { [unowned self] in time },
            changeCount: { [unowned self] in count },
            returnFocus: { [unowned self] source, target in requests.append([source, target]) }
        )
        func activate(_ app: App) {
            let monitor = handoff
            foreground = app
            monitor.activated(app)
        }
        func copied() { handoff.copied(firstSeen: time - 1, changeCount: count) }
    }

    @Test func optInIsIndependentAndPersists() throws {
        let name = UUID().uuidString
        let defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let preferences = Preferences(defaults: defaults)
        #expect(!preferences.hideWorkBuddyAfterCopy)
        preferences.hideWorkBuddyAfterCopy = true
        #expect(!preferences.copyWeComZIP)
        #expect(Preferences(defaults: defaults).hideWorkBuddyAfterCopy)
        preferences.hideWorkBuddyAfterCopy = false
        #expect(!Preferences(defaults: defaults).hideWorkBuddyAfterCopy)
    }

    @Test func weComToBuddyConsumesOneAutomaticCopy() {
        let f = Fixture()
        f.activate(.workBuddy(11))
        f.activate(.workBuddy(11))
        #expect(f.requests.isEmpty)
        f.copied()
        f.copied()
        #expect(f.requests == [[10, 11]])
    }

    @Test func coldLaunchMayActivateJustAfterCopy() {
        let f = Fixture()
        f.copied()
        #expect(f.requests.isEmpty)
        f.time += 2
        f.activate(.workBuddy(12))
        f.copied()
        #expect(f.requests == [[10, 12]])
    }

    @Test func alreadyWorkingInBuddyAndUnrelatedSwitchesAreIgnored() {
        let f = Fixture()
        f.foreground = .workBuddy(11)
        f.copied()
        f.activate(.other)
        f.activate(.workBuddy(11))
        f.copied()
        f.activate(.weCom(10))
        f.activate(.workBuddy(11))
        f.activate(.other)
        f.copied()
        #expect(f.requests.isEmpty)
    }

    @Test func staleOrCancelledCopiesCannotHideAnything() {
        let f = Fixture()
        f.activate(.workBuddy(11))
        f.time += 16
        f.copied()
        f.activate(.weCom(10))
        f.activate(.workBuddy(11))
        f.handoff.copied(firstSeen: 80, changeCount: f.count)
        f.activate(.weCom(10))
        f.copied()
        f.time += 4
        f.activate(.workBuddy(11))
        f.activate(.weCom(10))
        f.copied()
        f.count += 1
        f.activate(.workBuddy(11))
        f.handoff.cancel()
        f.copied()
        f.activate(.weCom(10))
        f.copied()
        f.handoff.cancel()
        f.activate(.workBuddy(13))
        #expect(f.requests.isEmpty)
    }

    @Test func rechecksFrontmostProcessBeforeHiding() {
        let f = Fixture()
        f.activate(.workBuddy(11))
        f.foreground = .other
        f.copied()
        f.activate(.weCom(10))
        f.activate(.workBuddy(11))
        f.foreground = .workBuddy(22)
        f.copied()
        #expect(f.requests.isEmpty)
    }

    @Test func clipboardSuccessIsRequiredAndManualRetriesNeverHide() async throws {
        let root = FileManager.default.temporaryDirectory.resolvingSymlinksInPath()
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let url = root.appendingPathComponent("synthetic.zip")
        try Data([1, 2, 3]).write(to: url)
        let file = try #require(WeComArchive(url))
        let board = NSPasteboard.withUniqueName()
        defer { board.releaseGlobally() }
        var operation: (@MainActor () async -> Void)?
        var retry: (() -> Void)?
        var events: [WeComClipboard.Status] = []
        let monitor = WeComClipboard(board: board, enqueue: { operation = $0 }) {
            events.append($0)
            retry = $1
        }
        let f = Fixture()
        f.time = ProcessInfo.processInfo.systemUptime
        monitor.handoff = f.handoff
        f.activate(.workBuddy(11))
        monitor.receive(.init(file: file, changeCount: board.changeCount))
        #expect(f.requests.isEmpty)
        board.clearContents()
        board.setString("preserve", forType: .string)
        await operation?()
        #expect(events == [.manual])
        #expect(board.string(forType: .string) == "preserve")
        f.activate(.weCom(10))
        f.activate(.workBuddy(11))
        retry?()
        await operation?()
        #expect(events == [.manual, .copied])
        #expect(f.requests.isEmpty)
        f.activate(.weCom(10))
        f.activate(.workBuddy(11))
        monitor.receive(.init(file: file, changeCount: board.changeCount, multiple: true))
        await operation?()
        #expect(events.last == .manual)
        #expect(f.requests.isEmpty)
        f.activate(.weCom(10))
        f.activate(.workBuddy(11))
        monitor.receive(.init(file: file, changeCount: board.changeCount))
        await operation?()
        #expect(events.last == .copied)
        #expect(f.requests == [[10, 11]])
        f.activate(.weCom(10))
        f.activate(.workBuddy(12))
        monitor.receive(.init(file: file, changeCount: board.changeCount))
        try FileManager.default.removeItem(at: url)
        await operation?()
        #expect(events.last == .unavailable)
        #expect(f.requests == [[10, 11]])
    }
}
