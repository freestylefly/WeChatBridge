import Foundation
import WeChatBridgeCore
import XCTest
import zlib

final class AntigravityPayloadTests: XCTestCase {
    private var temporaryRoot: URL!

    override func setUpWithError() throws {
        try super.setUpWithError()
        temporaryRoot = FileManager.default.temporaryDirectory
            .appendingPathComponent("AntigravityPayloadTests-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: temporaryRoot, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        if let temporaryRoot {
            try? FileManager.default.removeItem(at: temporaryRoot)
        }
        try super.tearDownWithError()
    }

    func testSingleImageArchiveExtractsTranscriptAndImage() throws {
        let imageBytes = Data([0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10])
        let transcript = "·心安\n2026年12月2日 05:12\n[图片] 微信图片_1.jpg\n"
        let zipURL = try writeStoredZIP(
            named: "single.zip",
            entries: [
                ("聊天记录.txt", Data(transcript.utf8)),
                ("聊天记录内的图片、视频和文件/微信图片_1.jpg", imageBytes),
            ]
        )

        let extractionRoot = temporaryRoot.appendingPathComponent("extracted", isDirectory: true)
        let plan = try XCTUnwrap(
            AntigravityPayload.buildPlan(
                urls: [zipURL],
                scenePrompt: "请总结关键信息",
                extractionRoot: extractionRoot
            )
        )

        XCTAssertEqual(plan.count, 2)
        guard case .text(let text) = plan[0] else {
            return XCTFail("expected text payload first")
        }
        XCTAssertTrue(text.contains("请总结关键信息"))
        XCTAssertTrue(text.contains("·心安"))
        XCTAssertTrue(text.contains("微信图片_1.jpg"))

        guard case .files(let files) = plan[1] else {
            return XCTFail("expected files payload second")
        }
        XCTAssertEqual(files.count, 1)
        XCTAssertEqual(files[0].lastPathComponent, "微信图片_1.jpg")
        XCTAssertEqual(try Data(contentsOf: files[0]), imageBytes)
    }

    func testMultiImageArchivePreservesTranscriptAppearanceOrder() throws {
        let transcript = """
        ·甲
        2026年12月2日 05:10
        [图片] z_first.png
        [图片] a_second.png
        """
        let zipURL = try writeStoredZIP(
            named: "ordered.zip",
            entries: [
                ("聊天记录.txt", Data(transcript.utf8)),
                ("images/a_second.png", Data([0x89, 0x50, 0x4E, 0x47, 0x02])),
                ("images/z_first.png", Data([0x89, 0x50, 0x4E, 0x47, 0x01])),
            ]
        )

        let extractionRoot = temporaryRoot.appendingPathComponent("extracted-order", isDirectory: true)
        let plan = try XCTUnwrap(
            AntigravityPayload.buildPlan(
                urls: [zipURL],
                scenePrompt: nil,
                extractionRoot: extractionRoot
            )
        )

        XCTAssertEqual(plan.count, 2)
        guard case .files(let files) = plan[1] else {
            return XCTFail("expected files payload")
        }
        XCTAssertEqual(files.map(\.lastPathComponent), ["z_first.png", "a_second.png"])
    }

    func testTextOnlyArchiveProducesOnlyTextPayload() throws {
        let transcript = "·甲\n2026年12月2日 05:10\n只有文字消息\n"
        let zipURL = try writeStoredZIP(
            named: "textonly.zip",
            entries: [("聊天记录.txt", Data(transcript.utf8))]
        )

        let extractionRoot = temporaryRoot.appendingPathComponent("extracted-text", isDirectory: true)
        let plan = try XCTUnwrap(
            AntigravityPayload.buildPlan(
                urls: [zipURL],
                scenePrompt: nil,
                extractionRoot: extractionRoot
            )
        )

        XCTAssertEqual(plan, [.text("·甲\n2026年12月2日 05:10\n只有文字消息")])
    }

    func testOverflowImagesAndOtherAttachmentsReportExtractedFolder() throws {
        var entries: [(String, Data)] = [
            ("聊天记录.txt", Data("·甲\n2026年12月2日 05:10\n多附件测试\n".utf8)),
            ("docs/report.pdf", Data("%PDF-1.4".utf8)),
        ]
        for index in 1...12 {
            let name = String(format: "img_%02d.jpg", index)
            entries.append(("images/\(name)", Data([0xFF, 0xD8, UInt8(index)])))
        }
        let zipURL = try writeStoredZIP(named: "overflow.zip", entries: entries)

        let extractionRoot = temporaryRoot.appendingPathComponent("extracted-overflow", isDirectory: true)
        let plan = try XCTUnwrap(
            AntigravityPayload.buildPlan(
                urls: [zipURL],
                scenePrompt: nil,
                extractionRoot: extractionRoot
            )
        )

        XCTAssertEqual(plan.count, 2)
        guard case .text(let text) = plan[0], case .files(let files) = plan[1] else {
            return XCTFail("expected text and files payloads")
        }
        XCTAssertEqual(files.count, AntigravityPayload.maxInlineImages)
        // 2 overflow images + 1 PDF = 3 remaining attachments
        XCTAssertTrue(text.contains("其余 3 个附件已解压至："))
        XCTAssertTrue(text.contains(extractionRoot.path))
    }

    func testLongTranscriptIsTruncatedWithFullFilePath() throws {
        let longBody = "·甲\n2026年12月2日 05:10\n" + String(repeating: "长内容测试。", count: 30)
        let zipURL = try writeStoredZIP(
            named: "long.zip",
            entries: [("聊天记录.txt", Data(longBody.utf8))]
        )

        let extractionRoot = temporaryRoot.appendingPathComponent("extracted-long", isDirectory: true)
        let plan = try XCTUnwrap(
            AntigravityPayload.buildPlan(
                urls: [zipURL],
                scenePrompt: nil,
                extractionRoot: extractionRoot,
                maxInlineCharacters: 40
            )
        )

        XCTAssertEqual(plan.count, 1)
        guard case .text(let text) = plan[0] else {
            return XCTFail("expected text payload")
        }
        XCTAssertTrue(text.contains("…"))
        XCTAssertTrue(text.contains("聊天记录过长已截断，完整内容见："))
        XCTAssertTrue(text.contains("聊天记录.txt"))
    }

    // MARK: - Minimal uncompressed ZIP builder

    private func writeStoredZIP(named name: String, entries: [(String, Data)]) throws -> URL {
        let zipURL = temporaryRoot.appendingPathComponent(name)
        var archive = Data()
        var centralDirectory = Data()

        for (entryName, payload) in entries {
            let nameData = Data(entryName.utf8)
            let crc = payload.withUnsafeBytes { buffer -> UInt32 in
                guard let base = buffer.bindMemory(to: Bytef.self).baseAddress else { return 0 }
                return UInt32(crc32(0, base, uInt(payload.count)))
            }
            let localHeaderOffset = UInt32(archive.count)

            appendUInt32(0x04034B50, to: &archive)
            appendUInt16(20, to: &archive)
            appendUInt16(0x0800, to: &archive) // UTF-8
            appendUInt16(0, to: &archive)      // stored
            appendUInt16(0, to: &archive)
            appendUInt16(0, to: &archive)
            appendUInt32(crc, to: &archive)
            appendUInt32(UInt32(payload.count), to: &archive)
            appendUInt32(UInt32(payload.count), to: &archive)
            appendUInt16(UInt16(nameData.count), to: &archive)
            appendUInt16(0, to: &archive)
            archive.append(nameData)
            archive.append(payload)

            appendUInt32(0x02014B50, to: &centralDirectory)
            appendUInt16(20, to: &centralDirectory)
            appendUInt16(20, to: &centralDirectory)
            appendUInt16(0x0800, to: &centralDirectory)
            appendUInt16(0, to: &centralDirectory)
            appendUInt16(0, to: &centralDirectory)
            appendUInt16(0, to: &centralDirectory)
            appendUInt32(crc, to: &centralDirectory)
            appendUInt32(UInt32(payload.count), to: &centralDirectory)
            appendUInt32(UInt32(payload.count), to: &centralDirectory)
            appendUInt16(UInt16(nameData.count), to: &centralDirectory)
            appendUInt16(0, to: &centralDirectory)
            appendUInt16(0, to: &centralDirectory)
            appendUInt16(0, to: &centralDirectory)
            appendUInt16(0, to: &centralDirectory)
            appendUInt32(0, to: &centralDirectory)
            appendUInt32(localHeaderOffset, to: &centralDirectory)
            centralDirectory.append(nameData)
        }

        let centralOffset = UInt32(archive.count)
        let centralSize = UInt32(centralDirectory.count)
        archive.append(centralDirectory)

        appendUInt32(0x06054B50, to: &archive)
        appendUInt16(0, to: &archive)
        appendUInt16(0, to: &archive)
        appendUInt16(UInt16(entries.count), to: &archive)
        appendUInt16(UInt16(entries.count), to: &archive)
        appendUInt32(centralSize, to: &archive)
        appendUInt32(centralOffset, to: &archive)
        appendUInt16(0, to: &archive)

        try archive.write(to: zipURL)
        return zipURL
    }

    private func appendUInt16(_ value: UInt16, to data: inout Data) {
        var le = value.littleEndian
        withUnsafeBytes(of: &le) { data.append(contentsOf: $0) }
    }

    private func appendUInt32(_ value: UInt32, to data: inout Data) {
        var le = value.littleEndian
        withUnsafeBytes(of: &le) { data.append(contentsOf: $0) }
    }
}
