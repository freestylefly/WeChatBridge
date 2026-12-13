import WeChatBridgeCore
import Foundation
import XCTest
import zlib

final class WeChatNativeArchiveTests: XCTestCase {
    // Independently generated with Python's zipfile: two repeated multiline
    // messages, a media reference, UTF-8 filenames, and an attachment CRC.
    private let storedZIP = "UEsDBBQAAAgAAMBAJV0fGRySiQAAAIkAAAAQAAAA6IGK5aSp6K6w5b2VLnR4dMK355SyCjIwMjblubQ55pyINeaXpSAwODowNQrkvaDlpb0K56ys5LqM6KGMCgrCt+S5mQoyMDI25bm0OeaciDXml6UgMDg6MDUK5L2g5aW9CuesrOS6jOihjAoKwrfnlLIKMjAyNuW5tDnmnIg15pelIDA4OjA2CmltYWdlcy9waG90by5wbmcKUEsDBBQAAAAAAMBAJV2KfiaRIAAAACAAAAAQAAAAaW1hZ2VzL3Bob3RvLnBuZwABAgMEBQYHCAkKCwwNDg8QERITFBUWFxgZGhscHR4fUEsBAhQDFAAACAAAwEAlXR8ZHJKJAAAAiQAAABAAAAAAAAAAAAAAAIABAAAAAOiBiuWkqeiusOW9lS50eHRQSwECFAMUAAAAAADAQCVdin4mkSAAAAAgAAAAEAAAAAAAAAAAAAAAgAG3AAAAaW1hZ2VzL3Bob3RvLnBuZ1BLBQYAAAAAAgACAHwAAAAFAQAAAAA="

    func testNativeArchiveStoredWithMedia() throws {
        let data = try XCTUnwrap(Data(base64Encoded: storedZIP))
        XCTAssertEqual(try WeChatNativeArchive.messageCount(data), 3)
    }

    func testNativeArchiveRejectsEmptyFilesAndArchives() throws {
        let fixtures = [
            Data(),
            try XCTUnwrap(Data(base64Encoded: "UEsFBgAAAAAAAAAAAAAAAAAAAAAAAA==")),
            try XCTUnwrap(Data(base64Encoded: "UEsDBBQAAAAIAAAAJ10AAAAAAgAAAAAAAAAOAAAAdHJhbnNjcmlwdC50eHQDAFBLAQIUAxQAAAAIAAAAJ10AAAAAAgAAAAAAAAAOAAAAAAAAAAAAAACAAQAAAAB0cmFuc2NyaXB0LnR4dFBLBQYAAAAAAQABADwAAAAuAAAAAAA=")),
        ]
        for data in fixtures {
            XCTAssertThrowsError(try WeChatNativeArchive.messageCount(data)) { error in
                XCTAssertEqual(error as? WeChatReadError, .invalidTranscript)
            }
        }
    }

    func testTranscriptParserKeepsMultilineBodiesAndRejectsUnrecognizedHeaders() throws {
        let body = "·甲\n2026年9月5日 08:05\n第一行\n第二行\n\n·甲\n2026年9月5日 08:06\n再见\n"
        let rows = try WeChatTranscriptRecord.parse(body)
        XCTAssertEqual(rows.map(\.text), ["第一行\n第二行", "再见"])
        XCTAssertThrowsError(try WeChatTranscriptRecord.parse("unrecognized text"))
    }

    func testDetectsMissingFileAndPDFAttachmentsAcrossWeChatFormats() {
        let transcript = """
        ·甲
        2026年9月20日 09:10
        [文件] 2026年度报告.pdf

        ·乙
        2026年9月20日 09:11
        <msg><appmsg><title>合同草案.pdf</title><type>6</type></appmsg></msg>

        ·丙
        2026年9月20日 09:12
        [文件] 已下载方案.pdf

        ·丁
        2026年9月20日 09:13
        https://example.com/online-guide.pdf
        files/报价单.xlsx
        """
        let referenced = WeChatNativeArchive.referencedFileAttachments(in: transcript)
        XCTAssertEqual(referenced, ["2026年度报告.pdf", "合同草案.pdf", "已下载方案.pdf", "报价单.xlsx"])

        let missing = WeChatNativeArchive.missingAttachments(
            in: transcript,
            archiveEntryNames: ["聊天记录.txt", "files/已下载方案.pdf"]
        )
        XCTAssertEqual(missing, ["2026年度报告.pdf", "合同草案.pdf", "报价单.xlsx"])
    }

    func testTranscriptPopulatesMissingAttachmentsFromArchive() throws {
        let text = """
        ·甲
        2026年9月20日 09:10
        [文件] 未下载报告.pdf

        ·乙
        2026年9月20日 09:11
        [文件] 已下载方案.pdf
        """
        let zip = Self.makeStoredZIP(entries: [
            ("聊天记录.txt", Data(text.utf8)),
            ("files/已下载方案.pdf", Data("%PDF-1.4\n".utf8)),
        ])
        let parsed = try XCTUnwrap(try WeChatNativeArchive.transcript(zip))
        XCTAssertEqual(parsed.missingAttachments, ["未下载报告.pdf"])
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
