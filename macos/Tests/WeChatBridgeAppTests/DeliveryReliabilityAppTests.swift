import AppKit
import Combine
import Foundation
import UserNotifications
import WeChatBridgeCore
import XCTest
@testable import WeChatBridgeApp

@MainActor
final class DeliveryReliabilityAppTests: XCTestCase {
    private var root: URL!
    private var inbox: Inbox!
    private var cancellables: Set<AnyCancellable> = []

    override func setUp() {
        super.setUp()
        root = FileManager.default.temporaryDirectory
            .appendingPathComponent("DeliveryReliabilityAppTests-\(UUID().uuidString)", isDirectory: true)
        inbox = Inbox(root: root)
        try? inbox.prepareDirectories()
    }

    override func tearDown() {
        cancellables.removeAll()
        try? FileManager.default.removeItem(at: root)
        super.tearDown()
    }

    func testColdLaunchRecoversBatchWithPendingIntentEvenAfterStateExists() throws {
        let staging = try BatchStaging.create(in: inbox)
        let itemID = UUID()
        let fileURL = try staging.destination(for: itemID, displayName: "聊天记录.zip")
        try Data("payload".utf8).write(to: fileURL)
        let manifest = BatchManifest(
            batchID: staging.batchID,
            createdAt: Date(),
            items: [
                ManifestItem(
                    id: itemID,
                    displayName: "聊天记录.zip",
                    relativePath: staging.relativePath(for: itemID, displayName: "聊天记录.zip"),
                    contentType: "public.zip-archive",
                    byteCount: 7,
                    itemIndex: 0,
                    attachmentIndex: 0,
                    loadStrategy: .fileRepresentation
                ),
            ],
            action: .codex
        )
        let intent = BatchIntent(action: .codex, requestedAt: Date())
        try staging.commit(manifest: manifest, diagnostics: nil, intent: intent, in: inbox)

        // Pre-initialize state.json without consuming intent.json (simulating
        // an interrupted prior run).
        let reader = InboxReader(inbox: inbox, removal: .delete)
        _ = reader.loadBatches()

        let suiteName = "DeliveryReliabilityAppTests-\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let model = AppModel(preferences: Preferences(defaults: defaults))
        var arrived: [ArrivedBatch] = []
        model.didArrive.sink { arrived.append($0) }.store(in: &cancellables)

        model.start(inbox: inbox, watch: false, removal: .delete)
        model.reload()

        XCTAssertEqual(arrived.count, 1)
        XCTAssertEqual(arrived.first?.action, .codex)
        XCTAssertFalse(model.batches.first?.hasPendingIntent ?? true)
    }

    func testAutoPasteFocusAndInterruptFailuresContainClipboardFallbackMessage() {
        let focusError = AutoPaste.Failure.inputNotFocused(name: "Codex").localizedDescription
        XCTAssertTrue(focusError.contains("Codex"))
        XCTAssertTrue(focusError.contains("⌘V"))

        let interruptError = AutoPaste.Failure.pasteInterrupted(name: "Claude").localizedDescription
        XCTAssertTrue(interruptError.contains("Claude"))
        XCTAssertTrue(interruptError.contains("⌘V"))
    }

    func testDeliveryNotifierFailurePostsUserNotification() async {
        final class FakeCenter: DeliveryNotificationCenter {
            var delegate: UNUserNotificationCenterDelegate?
            var requests: [UNNotificationRequest] = []
            func setNotificationCategories(_ categories: Set<UNNotificationCategory>) {}
            func requestAuthorization(options: UNAuthorizationOptions) async throws -> Bool { true }
            func add(_ request: UNNotificationRequest) async throws { requests.append(request) }
        }

        let center = FakeCenter()
        let notifier = DeliveryNotifier(center: center)
        await notifier.notifyFailure(title: "转发未自动粘贴", body: "未能聚焦 Codex 的输入框")

        XCTAssertEqual(center.requests.count, 1)
        XCTAssertEqual(center.requests.first?.content.title, "转发未自动粘贴")
        XCTAssertEqual(center.requests.first?.content.body, "未能聚焦 Codex 的输入框")
    }

    func testInboxWatcherFallbackPollDetectsNewBatchWithoutSignal() async throws {
        let expectation = XCTestExpectation(description: "Watcher fallback poll fires")
        var callCount = 0
        let watcher = InboxWatcher(inbox: inbox, pollInterval: 0.25) {
            callCount += 1
            if callCount >= 2 {
                expectation.fulfill()
            }
        }
        watcher.start()

        try await Task.sleep(nanoseconds: 250_000_000)

        let staging = try BatchStaging.create(in: inbox)
        let itemID = UUID()
        let fileURL = try staging.destination(for: itemID, displayName: "poll.zip")
        try Data("poll".utf8).write(to: fileURL)
        let manifest = BatchManifest(
            batchID: staging.batchID,
            createdAt: Date(),
            items: [
                ManifestItem(
                    id: itemID,
                    displayName: "poll.zip",
                    relativePath: staging.relativePath(for: itemID, displayName: "poll.zip"),
                    contentType: "public.zip-archive",
                    byteCount: 4,
                    itemIndex: 0,
                    attachmentIndex: 0,
                    loadStrategy: .fileRepresentation
                ),
            ],
            action: .codex
        )
        try staging.commit(manifest: manifest, diagnostics: nil, intent: nil, in: inbox)

        await fulfillment(of: [expectation], timeout: 2.0)
    }

    func testFreshClipboardGenericArchiveAnnouncesOnceAndUpgradesPasteboardName() async throws {
        let staging = try BatchStaging.create(in: inbox)
        let itemID = UUID()
        let fileURL = try staging.destination(for: itemID, displayName: "Zip归档.zip")
        try Data("zip-content".utf8).write(to: fileURL)
        let manifest = BatchManifest(
            batchID: staging.batchID,
            createdAt: Date(),
            items: [
                ManifestItem(
                    id: itemID,
                    displayName: "Zip归档.zip",
                    relativePath: staging.relativePath(for: itemID, displayName: "Zip归档.zip"),
                    contentType: "public.zip-archive",
                    byteCount: 11,
                    itemIndex: 0,
                    attachmentIndex: 0,
                    loadStrategy: .fileRepresentation
                ),
            ],
            action: .clipboard
        )
        let committed = try staging.commit(manifest: manifest, diagnostics: nil, intent: nil, in: inbox)
        let originalURL = committed.appendingPathComponent(manifest.items[0].relativePath)

        let suiteName = "ClipboardRenameTests-\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let preferences = Preferences(defaults: defaults)
        let model = AppModel(preferences: preferences)

        let pasteboard = NSPasteboard.withUniqueName()
        defer { pasteboard.releaseGlobally() }
        // Simulate the share extension writing the raw file URL before the app reacts.
        XCTAssertTrue(FilePasteboard.write([originalURL], to: pasteboard))

        let aliasRoot = root.appendingPathComponent("Aliases", isDirectory: true)
        let runner = ActionRunner(
            model: model,
            authorization: AccessibilityAuthorization(),
            targets: ForwardTargets(),
            preferences: preferences,
            sceneCoordinator: SceneCoordinator(preferences: preferences),
            skills: SkillLibrary(),
            pasteboard: pasteboard,
            readChatTitle: { "架构讨论群 (18)" },
            namedAliasRoot: aliasRoot
        )

        var arrived: [ArrivedBatch] = []
        model.didArrive.sink { batch in
            arrived.append(batch)
            runner.handle(batch)
        }.store(in: &cancellables)

        model.start(inbox: inbox, watch: false, removal: .delete)
        model.reload()
        // A second reload must never re-announce the same clipboard batch.
        model.reload()

        XCTAssertEqual(arrived.count, 1)
        XCTAssertEqual(arrived.first?.action, .clipboard)
        XCTAssertEqual(arrived.first?.capturesGroupName, true)

        let upgraded = XCTestExpectation(description: "Pasteboard upgraded to chat-named ZIP")
        Task {
            for _ in 0..<40 {
                if FilePasteboard.fileURLs(from: pasteboard).first?.lastPathComponent == "架构讨论群.zip" {
                    upgraded.fulfill()
                    return
                }
                try? await Task.sleep(nanoseconds: 25_000_000)
            }
        }
        await fulfillment(of: [upgraded], timeout: 2.0)

        let pastedURL = try XCTUnwrap(FilePasteboard.fileURLs(from: pasteboard).first)
        XCTAssertEqual(pastedURL.lastPathComponent, "架构讨论群.zip")
        XCTAssertEqual(try Data(contentsOf: pastedURL), Data("zip-content".utf8))
        // Inbox original stays untouched.
        XCTAssertTrue(FileManager.default.fileExists(atPath: originalURL.path))
        XCTAssertEqual(originalURL.lastPathComponent, "Zip归档.zip")
        XCTAssertEqual(model.batchConversation(staging.batchID), "架构讨论群 (18)")

        // Re-copying from history reuses the saved chatName even when capturesGroupName is false.
        FilePasteboard.writeText("user copied something else", to: pasteboard)
        runner.handle(ArrivedBatch(action: .clipboard, urls: [originalURL], capturesGroupName: false))
        let recopied = XCTestExpectation(description: "History clipboard re-copy uses saved chat name")
        Task {
            for _ in 0..<40 {
                if FilePasteboard.fileURLs(from: pasteboard).first?.lastPathComponent == "架构讨论群.zip" {
                    recopied.fulfill()
                    return
                }
                try? await Task.sleep(nanoseconds: 25_000_000)
            }
        }
        await fulfillment(of: [recopied], timeout: 2.0)
    }

    func testClipboardUpgradeDoesNotOverwriteNewerUserCopy() async throws {
        let staging = try BatchStaging.create(in: inbox)
        let itemID = UUID()
        let fileURL = try staging.destination(for: itemID, displayName: "Zip归档.zip")
        try Data("zip-content".utf8).write(to: fileURL)
        let manifest = BatchManifest(
            batchID: staging.batchID,
            createdAt: Date(),
            items: [
                ManifestItem(
                    id: itemID,
                    displayName: "Zip归档.zip",
                    relativePath: staging.relativePath(for: itemID, displayName: "Zip归档.zip"),
                    contentType: "public.zip-archive",
                    byteCount: 11,
                    itemIndex: 0,
                    attachmentIndex: 0,
                    loadStrategy: .fileRepresentation
                ),
            ],
            action: .clipboard
        )
        let committed = try staging.commit(manifest: manifest, diagnostics: nil, intent: nil, in: inbox)
        let originalURL = committed.appendingPathComponent(manifest.items[0].relativePath)

        let suiteName = "ClipboardGuardTests-\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let preferences = Preferences(defaults: defaults)
        let model = AppModel(preferences: preferences)

        let pasteboard = NSPasteboard.withUniqueName()
        defer { pasteboard.releaseGlobally() }
        // User copied text before the app got around to upgrading the file name.
        XCTAssertTrue(FilePasteboard.writeText("newer clipboard text", to: pasteboard))

        let aliasRoot = root.appendingPathComponent("Aliases", isDirectory: true)
        let runner = ActionRunner(
            model: model,
            authorization: AccessibilityAuthorization(),
            targets: ForwardTargets(),
            preferences: preferences,
            sceneCoordinator: SceneCoordinator(preferences: preferences),
            skills: SkillLibrary(),
            pasteboard: pasteboard,
            readChatTitle: { "客户群" },
            namedAliasRoot: aliasRoot
        )

        model.didArrive.sink { runner.handle($0) }.store(in: &cancellables)
        model.start(inbox: inbox, watch: false, removal: .delete)
        model.reload()

        let recorded = XCTestExpectation(description: "Chat name still recorded in history")
        Task {
            for _ in 0..<40 {
                if model.batchConversation(staging.batchID) == "客户群" {
                    recorded.fulfill()
                    return
                }
                try? await Task.sleep(nanoseconds: 25_000_000)
            }
        }
        await fulfillment(of: [recorded], timeout: 2.0)

        XCTAssertEqual(pasteboard.string(forType: .string), "newer clipboard text")
        XCTAssertTrue(FilePasteboard.fileURLs(from: pasteboard).isEmpty)
        XCTAssertTrue(FileManager.default.fileExists(atPath: originalURL.path))
    }
}
