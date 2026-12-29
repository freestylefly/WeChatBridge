import WeChatBridgeCore
import Foundation
import XCTest

final class DisplayNameTests: XCTestCase {
    func testKeepsAnOrdinaryChineseName() {
        XCTAssertEqual(DisplayName.sanitize("聊天记录 2026.zip"), "聊天记录 2026.zip")
    }

    func testTakesOnlyTheLastPathComponent() {
        XCTAssertEqual(DisplayName.sanitize("../../etc/passwd"), "passwd")
        XCTAssertEqual(DisplayName.sanitize("/tmp/聊天.zip"), "聊天.zip")
    }

    func testReplacesColonWhichFinderRendersAsASeparator() {
        XCTAssertEqual(DisplayName.sanitize("2026:09:05.zip"), "2026-09-05.zip")
    }

    func testStripsControlCharacters() {
        XCTAssertEqual(DisplayName.sanitize("chat\nlog.zip"), "chat log.zip")
    }

    func testFallsBackForNamesThatAreNotUsableFilenames() {
        for raw in ["", " ", ".", "..", nil] {
            let sanitized = DisplayName.sanitize(raw)
            XCTAssertTrue(sanitized.hasPrefix(DisplayName.fallbackBaseName), "unexpected: \(sanitized)")
        }
    }

    func testDoesNotProduceAHiddenFile() {
        XCTAssertFalse(DisplayName.sanitize(".zshrc").hasPrefix("."))
    }

    func testAddsTheFallbackExtensionOnlyWhenThereIsNone() {
        XCTAssertEqual(DisplayName.sanitize("聊天记录", fallbackExtension: "zip"), "聊天记录.zip")
        XCTAssertEqual(DisplayName.sanitize("聊天记录.txt", fallbackExtension: "zip"), "聊天记录.txt")
    }

    func testTruncationKeepsTheExtension() {
        let long = String(repeating: "记", count: 300) + ".zip"
        let sanitized = DisplayName.sanitize(long)
        XCTAssertTrue(sanitized.hasSuffix(".zip"))
        XCTAssertLessThanOrEqual(sanitized.utf8.count, 200)
        // A filename must survive as a filename: APFS rejects anything over 255
        // bytes, and the extension is what makes the file openable at all.
        XCTAssertTrue(sanitized.hasPrefix("记"))
    }

    func testSubfolderPathKeepsEveryLevelOfTheHierarchy() {
        // The reason this method exists: sanitize would collapse the value to
        // its last component, silently dropping the leading levels.
        XCTAssertEqual(DisplayName.subfolderPath("参考/微信流"), "参考/微信流")
        // Empty components collapse away.
        XCTAssertEqual(DisplayName.subfolderPath("a//b"), "a/b")
        XCTAssertEqual(DisplayName.subfolderPath("/a/b/"), "a/b")
        // Each level is sanitized on its own.
        XCTAssertEqual(DisplayName.subfolderPath("a:b/c"), "a-b/c")
        // No usable input, no folder.
        XCTAssertEqual(DisplayName.subfolderPath(""), "")
        XCTAssertEqual(DisplayName.subfolderPath(nil), "")
        // A single level behaves exactly as before.
        XCTAssertEqual(DisplayName.subfolderPath("微信流"), "微信流")
    }

    func testArchiveNameUsesChatNameOnlyForGenericWeChatArchives() {
        XCTAssertEqual(
            DisplayName.archiveName(for: "Zip归档.zip", chatName: "产品讨论组 (24)"),
            "产品讨论组.zip"
        )
        XCTAssertEqual(
            DisplayName.archiveName(for: "Zip Archive.zip", chatName: "客户对接群"),
            "客户对接群.zip"
        )
        // Custom/non-generic filenames and non-zip files must stay untouched.
        XCTAssertEqual(
            DisplayName.archiveName(for: "合同定稿.zip", chatName: "产品讨论组"),
            "合同定稿.zip"
        )
        XCTAssertEqual(
            DisplayName.archiveName(for: "Zip归档.pdf", chatName: "产品讨论组"),
            "Zip归档.pdf"
        )
        XCTAssertEqual(
            DisplayName.archiveName(for: "Zip归档.zip", chatName: "  "),
            "Zip归档.zip"
        )
        XCTAssertTrue(DisplayName.isGenericArchiveName("Zip归档.zip"))
        XCTAssertTrue(DisplayName.isGenericArchiveName("Zip Archive.zip"))
        XCTAssertTrue(DisplayName.isGenericArchiveName("聊天记录.zip"))
        XCTAssertFalse(DisplayName.isGenericArchiveName("合同定稿.zip"))
        XCTAssertFalse(DisplayName.isGenericArchiveName("Zip归档.pdf"))
    }

    func testNamedArchiveAliasRenamesGenericZipWithoutMutatingOriginal() throws {
        let tempRoot = FileManager.default.temporaryDirectory
            .appendingPathComponent("NamedArchiveAliasTests-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: tempRoot) }

        let inboxDir = tempRoot
            .appendingPathComponent("Ready/\(UUID().uuidString)/items/\(UUID().uuidString)", isDirectory: true)
        let aliasRoot = tempRoot.appendingPathComponent("Aliases", isDirectory: true)
        try FileManager.default.createDirectory(at: inboxDir, withIntermediateDirectories: true)

        let genericURL = inboxDir.appendingPathComponent("Zip归档.zip")
        let customURL = inboxDir.appendingPathComponent("合同定稿.zip")
        try Data("zip-bytes".utf8).write(to: genericURL)
        try Data("custom-bytes".utf8).write(to: customURL)

        let aliased = NamedArchiveAlias.aliases(
            for: [genericURL, customURL],
            chatName: "产品讨论组 (24)",
            root: aliasRoot
        )
        XCTAssertEqual(aliased.count, 2)
        XCTAssertEqual(aliased[0].lastPathComponent, "产品讨论组.zip")
        XCTAssertEqual(try Data(contentsOf: aliased[0]), Data("zip-bytes".utf8))
        XCTAssertTrue(FileManager.default.fileExists(atPath: genericURL.path))
        XCTAssertEqual(aliased[1], customURL)
    }
}
