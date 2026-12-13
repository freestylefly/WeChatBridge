import WeChatBridgeCore
import Foundation
import XCTest

final class DeliveryReliabilityCoreTests: XCTestCase {
    private var temporary: TemporaryInbox!

    override func setUp() {
        super.setUp()
        temporary = TemporaryInbox()
    }

    override func tearDown() {
        temporary.tearDown()
        super.tearDown()
    }

    func testHasPendingIntentRemainsTrueWhenStateExistsWithoutConsumingIntent() throws {
        let intent = BatchIntent(action: .codex, requestedAt: Date())
        try temporary.commitBatch(names: ["chat.zip"], action: .codex, intent: intent)

        let firstLoad = try XCTUnwrap(temporary.reader.loadBatches().first)
        XCTAssertTrue(firstLoad.isFirstSeen)
        XCTAssertTrue(firstLoad.hasPendingIntent)

        // Simulate a cold relaunch where state.json was already written,
        // but intent.json was not yet consumed.
        let secondLoad = try XCTUnwrap(temporary.reader.loadBatches().first)
        XCTAssertFalse(secondLoad.isFirstSeen)
        XCTAssertTrue(secondLoad.hasPendingIntent)

        // Once consumed, hasPendingIntent becomes false.
        let consumed = temporary.reader.consumeIntent(forBatch: secondLoad.id)
        if case .ready(let decoded) = consumed {
            XCTAssertEqual(decoded.action, .codex)
        } else {
            XCTFail("Expected pending intent to be ready")
        }
        let thirdLoad = try XCTUnwrap(temporary.reader.loadBatches().first)
        XCTAssertFalse(thirdLoad.hasPendingIntent)
    }

    func testFreshnessWindowAllowsColdLaunchDelayAndExpiresStaleIntent() throws {
        let now = Date()
        let coldLaunchIntent = BatchIntent(
            action: .claude,
            requestedAt: now.addingTimeInterval(-120)
        )
        let staleIntent = BatchIntent(
            action: .claude,
            requestedAt: now.addingTimeInterval(-BatchIntent.freshnessWindow - 5)
        )

        XCTAssertTrue(coldLaunchIntent.isFresh(now: now))
        XCTAssertFalse(staleIntent.isFresh(now: now))
    }
}
