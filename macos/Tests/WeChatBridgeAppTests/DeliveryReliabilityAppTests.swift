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
}
