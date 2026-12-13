import WeChatBridgeCore
import Foundation
import XCTest

final class CodexArchiveDeliveryTests: XCTestCase {
    // Valid stored ZIP containing `聊天记录.txt` and `images/photo.png`
    // (same format WeChat produces for merged-forward chats with images).
    private let archiveWithImageBase64 = "UEsDBBQAAAgAAMBAJV0fGRySiQAAAIkAAAAQAAAA6IGK5aSp6K6w5b2VLnR4dMK355SyCjIwMjblubQ55pyINeaXpSAwODowNQrkvaDlpb0K56ys5LqM6KGMCgrCt+S5mQoyMDI25bm0OeaciDXml6UgMDg6MDUK5L2g5aW9CuesrOS6jOihjAoKwrfnlLIKMjAyNuW5tDnmnIg15pelIDA4OjA2CmltYWdlcy9waG90by5wbmcKUEsDBBQAAAAAAMBAJV2KfiaRIAAAACAAAAAQAAAAaW1hZ2VzL3Bob3RvLnBuZwABAgMEBQYHCAkKCwwNDg8QERITFBUWFxgZGhscHR4fUEsBAhQDFAAACAAAwEAlXR8ZHJKJAAAAiQAAABAAAAAAAAAAAAAAAIABAAAAAOiBiuWkqeiusOW9lS50eHRQSwECFAMUAAAAAADAQCVdin4mkSAAAAAgAAAAEAAAAAAAAAAAAAAAgAG3AAAAaW1hZ2VzL3Bob3RvLnBuZ1BLBQYAAAAAAgACAHwAAAAFAQAAAAA="

    private var sandbox: URL!

    override func setUp() {
        super.setUp()
        sandbox = FileManager.default.temporaryDirectory
            .appendingPathComponent("CodexArchiveDeliveryTests-\(UUID().uuidString)", isDirectory: true)
        try? FileManager.default.createDirectory(at: sandbox, withIntermediateDirectories: true)
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: sandbox)
        super.tearDown()
    }

    func testZipWithImagesExpandsTranscriptAndImagesForCodex() throws {
        let zipURL = sandbox.appendingPathComponent("聊天记录.zip")
        try XCTUnwrap(Data(base64Encoded: archiveWithImageBase64)).write(to: zipURL)
        let outputBase = sandbox.appendingPathComponent("out", isDirectory: true)

        let result = CodexArchiveDelivery.prepare(urls: [zipURL], baseDirectory: outputBase)

        XCTAssertTrue(result.didExpandArchiveWithImages)
        XCTAssertEqual(result.totalImageCount, 1)
        XCTAssertEqual(result.imageURLs.count, 1)
        XCTAssertEqual(result.imageURLs.first?.lastPathComponent, "photo.png")
        XCTAssertEqual(result.urls.map(\.lastPathComponent), ["聊天记录.txt", "photo.png"])
        XCTAssertTrue(result.urls.allSatisfy { FileManager.default.fileExists(atPath: $0.path) })
        XCTAssertNotNil(result.promptAddition)

        let plan = PastePlan.make(urls: result.urls, pathOnly: false, prompt: result.promptAddition)
        XCTAssertEqual(plan.count, 2)
        if case .text(let prompt) = plan[0] {
            XCTAssertTrue(prompt.contains("1"))
        } else {
            XCTFail("Expected prompt text payload first")
        }
        if case .files(let files) = plan[1] {
            XCTAssertEqual(files.map(\.lastPathComponent), ["聊天记录.txt", "photo.png"])
        } else {
            XCTFail("Expected extracted transcript and image files payload second")
        }
    }

    func testZipWithoutImagesStaysUnchanged() throws {
        let zipURL = sandbox.appendingPathComponent("纯文本.zip")
        let textOnlyZIP = makeStoredZIP(entries: [
            ("聊天记录.txt", Data("·甲\n2026年9月5日 08:05\n纯文本消息\n".utf8)),
        ])
        try textOnlyZIP.write(to: zipURL)
        let outputBase = sandbox.appendingPathComponent("out", isDirectory: true)

        let result = CodexArchiveDelivery.prepare(urls: [zipURL], baseDirectory: outputBase)

        XCTAssertFalse(result.didExpandArchiveWithImages)
        XCTAssertEqual(result.totalImageCount, 0)
        XCTAssertEqual(result.urls, [zipURL])
        XCTAssertNil(result.promptAddition)
        XCTAssertTrue(result.extractedDirectories.isEmpty)
    }

    func testNonZipFilesPassThroughUntouched() throws {
        let imageURL = sandbox.appendingPathComponent("screenshot.png")
        try Data([0x89, 0x50, 0x4E, 0x47]).write(to: imageURL)

        let result = CodexArchiveDelivery.prepare(urls: [imageURL], baseDirectory: sandbox)

        XCTAssertFalse(result.didExpandArchiveWithImages)
        XCTAssertEqual(result.urls, [imageURL])
        XCTAssertNil(result.promptAddition)
    }

    func testImageCapLimitsInlineAttachmentsAndIncludesDirectoryHint() throws {
        let zipURL = sandbox.appendingPathComponent("多图.zip")
        let multiImageZIP = makeStoredZIP(entries: [
            ("聊天记录.txt", Data("·甲\n2026年9月5日 08:05\n三张图\n".utf8)),
            ("images/1.png", Data([1, 2, 3, 4])),
            ("images/2.jpg", Data([5, 6, 7, 8])),
            ("images/3.webp", Data([9, 10, 11, 12])),
        ])
        try multiImageZIP.write(to: zipURL)
        let outputBase = sandbox.appendingPathComponent("out", isDirectory: true)

        let result = CodexArchiveDelivery.prepare(
            urls: [zipURL],
            baseDirectory: outputBase,
            maxInlineImages: 2
        )

        XCTAssertTrue(result.didExpandArchiveWithImages)
        XCTAssertEqual(result.totalImageCount, 3)
        XCTAssertEqual(result.imageURLs.count, 2)
        XCTAssertEqual(result.urls.map(\.lastPathComponent), ["聊天记录.txt", "1.png", "2.jpg"])
        let dirPath = try XCTUnwrap(result.extractedDirectories.first?.path)
        XCTAssertTrue(result.promptAddition?.contains(dirPath) == true)
    }

    func testCorruptedZipFallsBackToOriginalURL() throws {
        let badZIP = sandbox.appendingPathComponent("corrupted.zip")
        try Data("not-a-zip".utf8).write(to: badZIP)

        let result = CodexArchiveDelivery.prepare(urls: [badZIP], baseDirectory: sandbox)

        XCTAssertFalse(result.didExpandArchiveWithImages)
        XCTAssertEqual(result.urls, [badZIP])
        XCTAssertNil(result.promptAddition)
    }

    // Minimal uncompressed (method 0) ZIP builder with valid CRC32 for unit tests.
    private func makeStoredZIP(entries: [(String, Data)]) -> Data {
        var archive = Data()
        var centralDirectory = Data()
        for (name, content) in entries {
            let nameData = Data(name.utf8)
            let crc = crc32Value(content)
            let localOffset = UInt32(archive.count)

            archive.appendLE(UInt32(0x04034b50))
            archive.appendLE(UInt16(20))
            archive.appendLE(UInt16(0))
            archive.appendLE(UInt16(0))
            archive.appendLE(UInt16(0))
            archive.appendLE(UInt16(0))
            archive.appendLE(crc)
            archive.appendLE(UInt32(content.count))
            archive.appendLE(UInt32(content.count))
            archive.appendLE(UInt16(nameData.count))
            archive.appendLE(UInt16(0))
            archive.append(nameData)
            archive.append(content)

            centralDirectory.appendLE(UInt32(0x02014b50))
            centralDirectory.appendLE(UInt16(20))
            centralDirectory.appendLE(UInt16(20))
            centralDirectory.appendLE(UInt16(0))
            centralDirectory.appendLE(UInt16(0))
            centralDirectory.appendLE(UInt16(0))
            centralDirectory.appendLE(UInt16(0))
            centralDirectory.appendLE(crc)
            centralDirectory.appendLE(UInt32(content.count))
            centralDirectory.appendLE(UInt32(content.count))
            centralDirectory.appendLE(UInt16(nameData.count))
            centralDirectory.appendLE(UInt16(0))
            centralDirectory.appendLE(UInt16(0))
            centralDirectory.appendLE(UInt16(0))
            centralDirectory.appendLE(UInt16(0))
            centralDirectory.appendLE(UInt32(0))
            centralDirectory.appendLE(localOffset)
            centralDirectory.append(nameData)
        }
        let cdOffset = UInt32(archive.count)
        let cdSize = UInt32(centralDirectory.count)
        archive.append(centralDirectory)

        archive.appendLE(UInt32(0x06054b50))
        archive.appendLE(UInt16(0))
        archive.appendLE(UInt16(0))
        archive.appendLE(UInt16(entries.count))
        archive.appendLE(UInt16(entries.count))
        archive.appendLE(cdSize)
        archive.appendLE(cdOffset)
        archive.appendLE(UInt16(0))
        return archive
    }

    private func crc32Value(_ data: Data) -> UInt32 {
        var crc: UInt32 = 0xFFFF_FFFF
        for byte in data {
            crc ^= UInt32(byte)
            for _ in 0..<8 {
                crc = (crc & 1) != 0 ? (crc >> 1) ^ 0xEDB8_8320 : (crc >> 1)
            }
        }
        return ~crc
    }
}

private extension Data {
    mutating func appendLE(_ value: UInt16) {
        var le = value.littleEndian
        Swift.withUnsafeBytes(of: &le) { append(contentsOf: $0) }
    }

    mutating func appendLE(_ value: UInt32) {
        var le = value.littleEndian
        Swift.withUnsafeBytes(of: &le) { append(contentsOf: $0) }
    }
}
