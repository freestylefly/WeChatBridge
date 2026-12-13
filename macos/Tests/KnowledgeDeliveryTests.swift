@testable import WeChatBridgeApp
import Foundation
import WeChatBridgeCore
import XCTest
import zlib

final class KnowledgeDeliveryTests: XCTestCase {
    /// 聊天记录.txt with three messages (甲 twice, 乙 once), the last one
    /// naming images/photo.png, plus that image — the same fixture
    /// WeChatNativeArchiveTests parses.
    private let storedZIP = "UEsDBBQAAAgAAMBAJV0fGRySiQAAAIkAAAAQAAAA6IGK5aSp6K6w5b2VLnR4dMK355SyCjIwMjblubQ55pyINeaXpSAwODowNQrkvaDlpb0K56ys5LqM6KGMCgrCt+S5mQoyMDI25bm0OeaciDXml6UgMDg6MDUK5L2g5aW9CuesrOS6jOihjAoKwrfnlLIKMjAyNuW5tDnmnIg15pelIDA4OjA2CmltYWdlcy9waG90by5wbmcKUEsDBBQAAAAAAMBAJV2KfiaRIAAAACAAAAAQAAAAaW1hZ2VzL3Bob3RvLnBuZwABAgMEBQYHCAkKCwwNDg8QERITFBUWFxgZGhscHR4fUEsBAhQDFAAACAAAwEAlXR8ZHJKJAAAAiQAAABAAAAAAAAAAAAAAAIABAAAAAOiBiuWkqeiusOW9lS50eHRQSwECFAMUAAAAAADAQCVdin4mkSAAAAAgAAAAEAAAAAAAAAAAAAAAgAG3AAAAaW1hZ2VzL3Bob3RvLnBuZ1BLBQYAAAAAAgACAHwAAAAFAQAAAAA="

    private var root: URL!
    private var destination: URL!
    private let fm = FileManager.default

    override func setUpWithError() throws {
        root = fm.temporaryDirectory.appendingPathComponent("wechatbridge-knowledge-tests-" + UUID().uuidString, isDirectory: true)
        destination = root.appendingPathComponent("Notes", isDirectory: true)
        try fm.createDirectory(at: destination, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws { try fm.removeItem(at: root) }

    private func source() throws -> URL {
        let url = root.appendingPathComponent("聊天记录.zip")
        try XCTUnwrap(Data(base64Encoded: storedZIP)).write(to: url)
        return url
    }

    /// The folder entry's shape, the same as the Obsidian entry's: the note
    /// and its 附件/ sit in a 微信流 subfolder of the chosen folder, never
    /// directly in the folder itself.
    func testFolderDeliveryWritesNoteAndAttachmentsIntoAWeChatFlowSubfolder() throws {
        let notes = try KnowledgeDelivery.deliver(
            urls: [try source()],
            folderPath: destination.path,
            subfolder: "",
            chatName: "项目群",
            sceneName: nil
        )
        let flow = destination.appendingPathComponent("微信流", isDirectory: true)
        let note = flow.appendingPathComponent("项目群的聊天.md")
        XCTAssertEqual(notes, [note])
        XCTAssertEqual(try fm.contentsOfDirectory(atPath: destination.path), ["微信流"])
        XCTAssertEqual(try fm.contentsOfDirectory(atPath: flow.path).sorted(), ["附件", "项目群的聊天.md"])

        let markdown = try String(contentsOf: note, encoding: .utf8)
        XCTAssertTrue(markdown.contains("# 项目群的聊天"))
        XCTAssertTrue(markdown.contains("甲"))
        XCTAssertTrue(markdown.contains("[[附件/聊天记录.zip]]"))
        XCTAssertTrue(markdown.contains("![[附件/photo.png]]"))

        let attachments = try fm.contentsOfDirectory(atPath: flow.appendingPathComponent("附件").path).sorted()
        XCTAssertEqual(attachments, ["photo.png", "聊天记录.zip"])
    }

    /// A folder the user has not got (deleted, unmounted) is a failure, not a
    /// silently recreated directory — the subfolder never brings it back.
    func testFolderDeliveryRejectsAMissingDestinationFolder() throws {
        let archive = try source()
        let missing = root.appendingPathComponent("gone", isDirectory: true)
        XCTAssertThrowsError(
            try KnowledgeDelivery.deliver(urls: [archive], folderPath: missing.path, subfolder: "", chatName: nil, sceneName: nil)
        )
        XCTAssertFalse(fm.fileExists(atPath: missing.path))
        XCTAssertEqual(try fm.contentsOfDirectory(atPath: destination.path), [])
    }

    /// A same-named note WeChatBridge did not write is never touched; the new
    /// note takes the next free number instead.
    func testFolderDeliveryNumbersANoteItDidNotWrite() throws {
        let flow = destination.appendingPathComponent("微信流", isDirectory: true)
        let existing = flow.appendingPathComponent("项目群的聊天.md")
        try fm.createDirectory(at: flow, withIntermediateDirectories: true)
        try Data("user's own note".utf8).write(to: existing)
        let notes = try KnowledgeDelivery.deliver(
            urls: [try source()],
            folderPath: destination.path,
            subfolder: "",
            chatName: "项目群",
            sceneName: nil
        )
        XCTAssertEqual(notes, [flow.appendingPathComponent("项目群的聊天 2.md")])
        XCTAssertEqual(try String(contentsOf: existing, encoding: .utf8), "user's own note")
    }

    /// A subfolder the user named is honoured level by level, the same way the
    /// Obsidian entry honours one inside the vault.
    func testFolderDeliveryHonoursACustomSubfolder() throws {
        let notes = try KnowledgeDelivery.deliver(
            urls: [try source()],
            folderPath: destination.path,
            subfolder: "参考/微信流",
            chatName: "项目群",
            sceneName: nil
        )
        XCTAssertEqual(notes, [destination.appendingPathComponent("参考/微信流/项目群的聊天.md")])
        XCTAssertEqual(try fm.contentsOfDirectory(atPath: destination.path), ["参考"])
        XCTAssertTrue(fm.fileExists(atPath: destination.appendingPathComponent("参考/微信流/附件/聊天记录.zip").path))
    }

    /// The Obsidian entry keeps its own landing place: the note goes into the
    /// 微信流 subfolder (or the one the user named), not the vault root.
    func testObsidianDeliveryKeepsItsSubfolder() throws {
        let vault = root.appendingPathComponent("Vault", isDirectory: true)
        try fm.createDirectory(at: vault, withIntermediateDirectories: true)
        let notes = try KnowledgeDelivery.deliver(
            urls: [try source()],
            vaultPath: vault.path,
            subfolder: "参考/微信流",
            chatName: "项目群",
            sceneName: nil
        )
        XCTAssertEqual(notes, [vault.appendingPathComponent("参考/微信流/项目群的聊天.md")])
        XCTAssertEqual(try fm.contentsOfDirectory(atPath: vault.path), ["参考"])
        XCTAssertTrue(fm.fileExists(atPath: vault.appendingPathComponent("参考/微信流/附件/聊天记录.zip").path))
    }

    func testKnowledgeDeliveryMergesSameGroupDespiteMemberCountAndNoise() throws {
        let firstZIP = root.appendingPathComponent("batch1.zip")
        try Self.makeStoredZIP(entries: [
            ("聊天记录.txt", Data("·甲\n2026年9月20日 09:10\n第一条消息\n".utf8)),
        ]).write(to: firstZIP)

        let secondZIP = root.appendingPathComponent("batch2.zip")
        try Self.makeStoredZIP(entries: [
            ("聊天记录.txt", Data("·甲\n2026年9月20日 09:10\n第一条消息\n\n·乙\n2026年9月20日 09:15\n第二条消息\n".utf8)),
        ]).write(to: secondZIP)

        let firstNotes = try KnowledgeDelivery.deliver(
            urls: [firstZIP],
            folderPath: destination.path,
            subfolder: "",
            chatName: "项目群 (8)",
            sceneName: nil
        )
        let secondNotes = try KnowledgeDelivery.deliver(
            urls: [secondZIP],
            folderPath: destination.path,
            subfolder: "",
            chatName: "项目群（9） 🔕",
            sceneName: nil
        )

        let flow = destination.appendingPathComponent("微信流", isDirectory: true)
        let expectedNote = flow.appendingPathComponent("项目群的聊天.md")
        XCTAssertEqual(firstNotes, [expectedNote])
        XCTAssertEqual(secondNotes, [expectedNote])
        let mdFiles = try fm.contentsOfDirectory(atPath: flow.path).filter { $0.hasSuffix(".md") }
        XCTAssertEqual(mdFiles, ["项目群的聊天.md"])

        let markdown = try String(contentsOf: expectedNote, encoding: .utf8)
        XCTAssertEqual(markdown.components(separatedBy: "第一条消息").count - 1, 1)
        XCTAssertEqual(markdown.components(separatedBy: "第二条消息").count - 1, 1)
        XCTAssertTrue(markdown.contains("messages: 2"))
    }

    func testKnowledgeDeliveryReportsMissingPDFAttachmentsInResultAndNote() throws {
        let archiveURL = root.appendingPathComponent("missing-pdf.zip")
        let body = """
        ·甲
        2026年9月20日 10:00
        [文件] 未下载合同.pdf
        """
        try Self.makeStoredZIP(entries: [
            ("聊天记录.txt", Data(body.utf8)),
        ]).write(to: archiveURL)

        let result = try KnowledgeDelivery.deliverWithResult(
            urls: [archiveURL],
            folderPath: destination.path,
            subfolder: "",
            chatName: "法务群",
            sceneName: nil
        )
        XCTAssertEqual(result.missingAttachments, ["未下载合同.pdf"])
        let noteURL = try XCTUnwrap(result.notes.first)
        let markdown = try String(contentsOf: noteURL, encoding: .utf8)
        XCTAssertTrue(markdown.contains("未下载合同.pdf"))
        XCTAssertTrue(markdown.contains("请先在微信中点击下载"))
    }

    private static func makeStoredZIP(entries: [(name: String, data: Data)]) -> Data {
        func appendLE(_ target: inout Data, _ value: UInt32, bytes: Int) {
            for shift in 0..<bytes {
                target.append(UInt8((value >> (shift * 8)) & 0xFF))
            }
        }
        var archive = Data()
        var central = Data()
        for entry in entries {
            let nameData = Data(entry.name.utf8)
            let crc = entry.data.withUnsafeBytes { ptr -> UInt32 in
                guard let base = ptr.bindMemory(to: Bytef.self).baseAddress else { return 0 }
                return UInt32(crc32(0, base, uInt(entry.data.count)))
            }
            let localOffset = UInt32(archive.count)
            appendLE(&archive, 0x04034b50, bytes: 4)
            appendLE(&archive, 20, bytes: 2)
            appendLE(&archive, 0, bytes: 2)
            appendLE(&archive, 0, bytes: 2)
            appendLE(&archive, 0, bytes: 2)
            appendLE(&archive, 0, bytes: 2)
            appendLE(&archive, crc, bytes: 4)
            appendLE(&archive, UInt32(entry.data.count), bytes: 4)
            appendLE(&archive, UInt32(entry.data.count), bytes: 4)
            appendLE(&archive, UInt32(nameData.count), bytes: 2)
            appendLE(&archive, 0, bytes: 2)
            archive.append(nameData)
            archive.append(entry.data)

            appendLE(&central, 0x02014b50, bytes: 4)
            appendLE(&central, 20, bytes: 2)
            appendLE(&central, 20, bytes: 2)
            appendLE(&central, 0, bytes: 2)
            appendLE(&central, 0, bytes: 2)
            appendLE(&central, 0, bytes: 2)
            appendLE(&central, 0, bytes: 2)
            appendLE(&central, crc, bytes: 4)
            appendLE(&central, UInt32(entry.data.count), bytes: 4)
            appendLE(&central, UInt32(entry.data.count), bytes: 4)
            appendLE(&central, UInt32(nameData.count), bytes: 2)
            appendLE(&central, 0, bytes: 2)
            appendLE(&central, 0, bytes: 2)
            appendLE(&central, 0, bytes: 2)
            appendLE(&central, 0, bytes: 2)
            appendLE(&central, 0, bytes: 4)
            appendLE(&central, localOffset, bytes: 4)
            central.append(nameData)
        }
        let centralOffset = UInt32(archive.count)
        archive.append(central)
        appendLE(&archive, 0x06054b50, bytes: 4)
        appendLE(&archive, 0, bytes: 2)
        appendLE(&archive, 0, bytes: 2)
        appendLE(&archive, UInt32(entries.count), bytes: 2)
        appendLE(&archive, UInt32(entries.count), bytes: 2)
        appendLE(&archive, UInt32(central.count), bytes: 4)
        appendLE(&archive, centralOffset, bytes: 4)
        appendLE(&archive, 0, bytes: 2)
        return archive
    }
}
