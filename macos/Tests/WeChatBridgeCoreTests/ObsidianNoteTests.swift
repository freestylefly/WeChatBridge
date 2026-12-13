import Foundation
import XCTest
@testable import WeChatBridgeCore

final class ObsidianNoteTests: XCTestCase {
    func testRendersFrontmatterAndTranscriptLinks() throws {
        let body = """
        ·甲
        2026年9月20日 09:10
        第一条

        ·乙
        2026年9月20日 09:11
        第二条
        """
        let transcript = WeChatNativeArchive.Transcript(
            path: "聊天记录.txt",
            body: body,
            records: try WeChatTranscriptRecord.parse(body, timeZone: TimeZone(secondsFromGMT: 0)!)
        )
        XCTAssertEqual(
            ObsidianNote.title(
                chatName: "项目群 (8)",
                transcript: transcript,
                archiveName: "Zip归档.zip"
            ),
            "项目群的聊天"
        )
        let note = ObsidianNote.render(
            title: "项目群的聊天",
            chatName: "项目群 (8)",
            sceneName: "项目周会",
            createdAt: Date(timeIntervalSince1970: 0),
            transcript: transcript,
            archiveName: "项目群.zip",
            timeZone: TimeZone(secondsFromGMT: 0)!
        )

        XCTAssertTrue(note.contains("title: \"项目群的聊天\""))
        XCTAssertTrue(note.contains("chat: \"项目群\""))
        XCTAssertTrue(note.contains("scene: \"项目周会\""))
        XCTAssertTrue(note.contains("archive: \"附件/项目群.zip\""))
        XCTAssertTrue(note.contains("[[附件/项目群.zip]]"))
        XCTAssertTrue(note.contains("**甲**"))
        XCTAssertTrue(note.contains("第一条"))
    }

    func testEmbedsAttachmentAtItsMessage() throws {
        let body = """
        ·甲
        2026年9月20日 09:10
        [图片] 微信图片_202609202355_1.jpg
        """
        let transcript = WeChatNativeArchive.Transcript(
            path: "聊天记录.txt",
            body: body,
            records: try WeChatTranscriptRecord.parse(body, timeZone: TimeZone(secondsFromGMT: 0)!)
        )
        let note = ObsidianNote.render(
            title: "项目群的聊天",
            chatName: "项目群",
            sceneName: nil,
            createdAt: Date(timeIntervalSince1970: 0),
            transcript: transcript,
            archiveName: "项目群.zip",
            attachments: ["微信图片_202609202355_1.jpg": "微信图片_202609202355_1.jpg"],
            timeZone: TimeZone(secondsFromGMT: 0)!
        )

        XCTAssertTrue(note.contains("""
        [图片] 微信图片_202609202355_1.jpg

        ![[附件/微信图片_202609202355_1.jpg]]
        """))
    }

    func testLongerAttachmentNameWinsWithoutAlsoMatchingASubstring() throws {
        let body = """
        ·甲
        2026年9月20日 09:10
        [图片] 微信图片_202609202355_11.jpg
        """
        let transcript = WeChatNativeArchive.Transcript(
            path: "聊天记录.txt",
            body: body,
            records: try WeChatTranscriptRecord.parse(body, timeZone: TimeZone(secondsFromGMT: 0)!)
        )
        let note = ObsidianNote.render(
            title: "项目群的聊天",
            chatName: "项目群",
            sceneName: nil,
            createdAt: Date(timeIntervalSince1970: 0),
            transcript: transcript,
            archiveName: "项目群.zip",
            attachments: [
                "微信图片_202609202355_1.jpg": "微信图片_202609202355_1.jpg",
                "微信图片_202609202355_11.jpg": "微信图片_202609202355_11.jpg",
            ],
            timeZone: TimeZone(secondsFromGMT: 0)!
        )

        XCTAssertTrue(note.contains("![[附件/微信图片_202609202355_11.jpg]]"))
        XCTAssertFalse(note.contains("![[附件/微信图片_202609202355_1.jpg]]"))
    }

    func testOCRTitleWinsOverTranscriptParticipants() {
        let body = """
        ·甲
        2026年9月20日 09:10
        第一条
        """
        let transcript = WeChatNativeArchive.Transcript(
            path: "聊天记录.txt",
            body: body,
            records: try! WeChatTranscriptRecord.parse(body, timeZone: TimeZone(secondsFromGMT: 0)!)
        )
        XCTAssertEqual(
            ObsidianNote.title(
                chatName: "AI先行者联盟",
                transcript: transcript,
                archiveName: "微信聊天记录.zip"
            ),
            "AI先行者联盟的聊天"
        )
    }

    func testQuotesYamlSpecialCharacters() {
        XCTAssertEqual(
            ObsidianNote.title(chatName: nil, transcript: nil, archiveName: "Zip归档.zip"),
            "Zip归档"
        )
        let note = ObsidianNote.render(
            title: "a \"quoted\" title",
            chatName: nil,
            sceneName: nil,
            createdAt: Date(timeIntervalSince1970: 0),
            transcript: nil,
            archiveName: "chat.zip"
        )
        XCTAssertTrue(note.contains("title: \"a \\\"quoted\\\" title\""))
        XCTAssertTrue(note.contains("未能从原始归档中解析聊天文本"))
    }

    func testRendersFallbackBodyAndEmbeddedImageForNonArchiveFavorites() {
        let textNote = ObsidianNote.render(
            title: "收藏文章",
            chatName: nil,
            sceneName: nil,
            createdAt: Date(timeIntervalSince1970: 0),
            transcript: nil,
            archiveName: "收藏文章.md",
            fallbackBody: "# 收藏文章\n\nhttps://example.com"
        )
        XCTAssertTrue(textNote.contains("https://example.com"))
        XCTAssertFalse(textNote.contains("原始 ZIP 已保留"))

        let imageNote = ObsidianNote.render(
            title: "收藏截图",
            chatName: nil,
            sceneName: nil,
            createdAt: Date(timeIntervalSince1970: 0),
            transcript: nil,
            archiveName: "收藏截图.png"
        )
        XCTAssertTrue(imageNote.contains("![[附件/收藏截图.png]]"))
        XCTAssertFalse(imageNote.contains("原始 ZIP 已保留"))
    }

    func testMergeKeepsOneNoteAndAppendsOnlyNewMessages() throws {
        let zone = TimeZone(secondsFromGMT: 0)!
        func transcript(_ body: String) throws -> WeChatNativeArchive.Transcript {
            WeChatNativeArchive.Transcript(
                path: "聊天记录.txt",
                body: body,
                records: try WeChatTranscriptRecord.parse(body, timeZone: zone)
            )
        }
        let first = try transcript("·甲\n2026年9月20日 09:10\n在吗\n")
        let second = try transcript("·甲\n2026年9月20日 09:10\n在吗\n\n·甲\n2026年9月20日 09:10\n看到了吗\n")
        let third = try transcript("·甲\n2026年9月20日 09:10\n在吗\n\n·甲\n2026年9月20日 09:10\n看到了吗\n\n·乙\n2026年9月20日 09:11\n看到了\n")
        let original = ObsidianNote.render(
            title: "群的聊天",
            chatName: nil,
            sceneName: nil,
            createdAt: Date(timeIntervalSince1970: 0),
            transcript: first,
            archiveName: "a.zip",
            timeZone: zone
        )

        guard case .merged(let twice) = ObsidianNote.merge(
            existingMarkdown: original,
            transcript: second,
            archiveName: "b.zip",
            chatName: "群",
            sceneName: "项目周会",
            mergedAt: Date(timeIntervalSince1970: 60),
            timeZone: zone
        ), case .merged(let thrice) = ObsidianNote.merge(
            existingMarkdown: twice,
            transcript: third,
            archiveName: "c.zip",
            chatName: "群",
            sceneName: "项目周会",
            mergedAt: Date(timeIntervalSince1970: 120),
            timeZone: zone
        ) else { return XCTFail("应连续续写同一篇笔记") }

        XCTAssertEqual(thrice.components(separatedBy: "在吗").count - 1, 1)
        XCTAssertEqual(thrice.components(separatedBy: "看到了吗").count - 1, 1)
        XCTAssertTrue(thrice.contains("\n---\n# 群的聊天"))
        XCTAssertTrue(thrice.contains("messages: 3"))
        XCTAssertTrue(thrice.contains("chat: \"群\""))
        XCTAssertTrue(thrice.contains("scene: \"项目周会\""))
        XCTAssertTrue(thrice.contains("[[附件/c.zip]]"))
    }

    func testMergeLeavesUnrelatedAndUnchangedNotesAlone() throws {
        let zone = TimeZone(secondsFromGMT: 0)!
        let body = "·甲\n2026年9月20日 09:10\n第一条\n"
        let transcript = WeChatNativeArchive.Transcript(
            path: "聊天记录.txt",
            body: body,
            records: try WeChatTranscriptRecord.parse(body, timeZone: zone)
        )
        let generated = ObsidianNote.render(
            title: "群的聊天",
            chatName: "群",
            sceneName: nil,
            createdAt: Date(timeIntervalSince1970: 0),
            transcript: transcript,
            archiveName: "a.zip",
            timeZone: zone
        )

        XCTAssertEqual(
            ObsidianNote.merge(
                existingMarkdown: generated,
                transcript: transcript,
                archiveName: "b.zip",
                chatName: "群",
                sceneName: nil,
                mergedAt: Date(),
                timeZone: zone
            ),
            .nothingNew
        )
        XCTAssertEqual(
            ObsidianNote.merge(
                existingMarkdown: "---\ntitle: \"群的聊天\"\n---\n# 用户笔记\n",
                transcript: transcript,
                archiveName: "b.zip",
                chatName: "群",
                sceneName: nil,
                mergedAt: Date(),
                timeZone: zone
            ),
            .notApplicable
        )
    }

    func testCanonicalizesChatNameAndSortsParticipantsDeterministically() throws {
        let zone = TimeZone(secondsFromGMT: 0)!
        let bodyAB = "·甲\n2026年9月20日 09:10\n你好\n\n·乙\n2026年9月20日 09:11\n收到\n"
        let bodyBA = "·乙\n2026年9月20日 09:12\n继续\n\n·甲\n2026年9月20日 09:13\n好的\n"
        let transcriptAB = WeChatNativeArchive.Transcript(
            path: "聊天记录.txt",
            body: bodyAB,
            records: try WeChatTranscriptRecord.parse(bodyAB, timeZone: zone)
        )
        let transcriptBA = WeChatNativeArchive.Transcript(
            path: "聊天记录.txt",
            body: bodyBA,
            records: try WeChatTranscriptRecord.parse(bodyBA, timeZone: zone)
        )

        for variant in ["项目群 (8)", "项目群（128）", "项目群  🔕", "项目群 (42) 🔇", "项目群 [3条]"] {
            XCTAssertEqual(
                ObsidianNote.title(chatName: variant, transcript: transcriptAB, archiveName: "a.zip"),
                "项目群的聊天"
            )
        }

        XCTAssertEqual(
            ObsidianNote.title(chatName: nil, transcript: transcriptAB, archiveName: "a.zip"),
            ObsidianNote.title(chatName: nil, transcript: transcriptBA, archiveName: "b.zip")
        )
    }

    func testDeduplicatesIntraBatchAndPreservesDedupAcrossMissingAttachmentWarnings() throws {
        let zone = TimeZone(secondsFromGMT: 0)!
        let body = """
        ·甲
        2026年9月20日 09:10
        [文件] 2026年度报告.pdf

        ·甲
        2026年9月20日 09:10
        [文件] 2026年度报告.pdf
        """
        let transcript = WeChatNativeArchive.Transcript(
            path: "聊天记录.txt",
            body: body,
            records: try WeChatTranscriptRecord.parse(body, timeZone: zone),
            missingAttachments: ["2026年度报告.pdf"]
        )

        let note = ObsidianNote.render(
            title: "项目群的聊天",
            chatName: "项目群 (12)",
            sceneName: nil,
            createdAt: Date(timeIntervalSince1970: 0),
            transcript: transcript,
            archiveName: "a.zip",
            timeZone: zone
        )
        XCTAssertTrue(note.contains("messages: 1"))
        XCTAssertTrue(note.contains("以下附件未包含在转发包中"))
        XCTAssertTrue(note.contains("`2026年度报告.pdf`"))
        XCTAssertTrue(note.contains("请先在微信中点击下载该文件后再转发"))

        XCTAssertEqual(
            ObsidianNote.merge(
                existingMarkdown: note,
                transcript: transcript,
                archiveName: "b.zip",
                chatName: "项目群 (13)",
                sceneName: nil,
                mergedAt: Date(timeIntervalSince1970: 60),
                timeZone: zone
            ),
            .nothingNew
        )

        let nextBody = """
        ·甲
        2026年9月20日 09:10
        [文件] 2026年度报告.pdf

        ·乙
        2026年9月20日 09:15
        [文件] 补充协议.pdf

        ·乙
        2026年9月20日 09:15
        [文件] 补充协议.pdf
        """
        let nextTranscript = WeChatNativeArchive.Transcript(
            path: "聊天记录.txt",
            body: nextBody,
            records: try WeChatTranscriptRecord.parse(nextBody, timeZone: zone),
            missingAttachments: ["2026年度报告.pdf", "补充协议.pdf"]
        )
        guard case .merged(let merged) = ObsidianNote.merge(
            existingMarkdown: note,
            transcript: nextTranscript,
            archiveName: "c.zip",
            chatName: "项目群 (13)",
            sceneName: nil,
            mergedAt: Date(timeIntervalSince1970: 120),
            timeZone: zone
        ) else { return XCTFail("应只追加一条新消息并附带缺失附件提示") }

        XCTAssertTrue(merged.contains("messages: 2"))
        XCTAssertEqual(merged.components(separatedBy: "**乙** · 2026-09-20 09:15").count - 1, 1)
        XCTAssertTrue(merged.contains("补充协议.pdf"))
        XCTAssertEqual(
            ObsidianNote.merge(
                existingMarkdown: merged,
                transcript: nextTranscript,
                archiveName: "d.zip",
                chatName: "项目群",
                sceneName: nil,
                mergedAt: Date(timeIntervalSince1970: 180),
                timeZone: zone
            ),
            .nothingNew
        )
    }
}
