import Foundation
import UniformTypeIdentifiers
import XCTest
@testable import WeChatBridgeCore

final class AttachmentImporterTests: XCTestCase {
    private var sandbox: TemporaryInbox!

    override func setUpWithError() throws {
        sandbox = try TemporaryInbox()
    }

    override func tearDownWithError() throws {
        sandbox?.cleanUp()
    }

    func testImportsWebURLAsMarkdownFile() async throws {
        let staging = try BatchStaging.create(in: sandbox.inbox)
        let url = try XCTUnwrap(URL(string: "https://mp.weixin.qq.com/s/wechat-favorite-demo"))
        let provider = NSItemProvider(object: url as NSURL)
        let source = AttachmentSource(
            provider: provider,
            itemIndex: 0,
            attachmentIndex: 0,
            fallbackTitle: "一篇微信收藏文章"
        )

        let result = await AttachmentImporter.importAttachment(source, into: staging)
        let imported = try result.get()

        XCTAssertEqual(imported.manifestItem.loadStrategy, .webURL)
        XCTAssertEqual(imported.manifestItem.displayName, "一篇微信收藏文章.md")

        let fileURL = staging.directory.appendingPathComponent(imported.manifestItem.relativePath)
        let content = try String(contentsOf: fileURL, encoding: .utf8)
        XCTAssertTrue(content.contains("# 一篇微信收藏文章"))
        XCTAssertTrue(content.contains("https://mp.weixin.qq.com/s/wechat-favorite-demo"))
    }

    func testImportsPlainTextAsTextFile() async throws {
        let staging = try BatchStaging.create(in: sandbox.inbox)
        let provider = NSItemProvider(object: "微信收藏笔记标题\n正文内容第二行" as NSString)
        let source = AttachmentSource(provider: provider, itemIndex: 0, attachmentIndex: 0)

        let result = await AttachmentImporter.importAttachment(source, into: staging)
        let imported = try result.get()

        XCTAssertEqual(imported.manifestItem.loadStrategy, .textData)
        XCTAssertTrue(imported.manifestItem.displayName.hasSuffix(".txt"))

        let fileURL = staging.directory.appendingPathComponent(imported.manifestItem.relativePath)
        let content = try String(contentsOf: fileURL, encoding: .utf8)
        XCTAssertEqual(content, "微信收藏笔记标题\n正文内容第二行")
    }

    func testImportsHTMLDataAsHTMLFile() async throws {
        let staging = try BatchStaging.create(in: sandbox.inbox)
        let html = "<html><body><h1>收藏网页</h1></body></html>"
        let provider = NSItemProvider()
        provider.registerDataRepresentation(forTypeIdentifier: UTType.html.identifier, visibility: .all) { completion in
            completion(Data(html.utf8), nil)
            return nil
        }
        let source = AttachmentSource(
            provider: provider,
            itemIndex: 0,
            attachmentIndex: 0,
            fallbackTitle: "收藏网页"
        )

        let result = await AttachmentImporter.importAttachment(source, into: staging)
        let imported = try result.get()

        XCTAssertEqual(imported.manifestItem.loadStrategy, .textData)
        XCTAssertEqual(imported.manifestItem.displayName, "收藏网页.html")

        let fileURL = staging.directory.appendingPathComponent(imported.manifestItem.relativePath)
        XCTAssertEqual(try String(contentsOf: fileURL, encoding: .utf8), html)
    }

    func testImportsWebArchiveDataAsWebArchiveFile() async throws {
        let staging = try BatchStaging.create(in: sandbox.inbox)
        let payload = Data("bplist00-fake-webarchive".utf8)
        let provider = NSItemProvider()
        provider.registerDataRepresentation(forTypeIdentifier: UTType.webArchive.identifier, visibility: .all) { completion in
            completion(payload, nil)
            return nil
        }
        let source = AttachmentSource(provider: provider, itemIndex: 0, attachmentIndex: 0)

        let result = await AttachmentImporter.importAttachment(source, into: staging)
        let imported = try result.get()

        XCTAssertEqual(imported.manifestItem.loadStrategy, .textData)
        XCTAssertTrue(imported.manifestItem.displayName.hasSuffix(".webarchive"))

        let fileURL = staging.directory.appendingPathComponent(imported.manifestItem.relativePath)
        XCTAssertEqual(try Data(contentsOf: fileURL), payload)
    }

    func testImportsPNGImageDataAsPNGFile() async throws {
        let staging = try BatchStaging.create(in: sandbox.inbox)
        let pngHeader = Data([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A])
        let provider = NSItemProvider()
        provider.registerDataRepresentation(forTypeIdentifier: UTType.png.identifier, visibility: .all) { completion in
            completion(pngHeader, nil)
            return nil
        }
        let source = AttachmentSource(
            provider: provider,
            itemIndex: 0,
            attachmentIndex: 0,
            fallbackTitle: "收藏截图"
        )

        let result = await AttachmentImporter.importAttachment(source, into: staging)
        let imported = try result.get()

        XCTAssertEqual(imported.manifestItem.loadStrategy, .imageData)
        XCTAssertEqual(imported.manifestItem.displayName, "收藏截图.png")

        let fileURL = staging.directory.appendingPathComponent(imported.manifestItem.relativePath)
        XCTAssertEqual(try Data(contentsOf: fileURL), pngHeader)
    }

    func testExtractsURLFromUTF8AndPlistPayloads() throws {
        let utf8 = Data("https://example.com/article\n".utf8)
        XCTAssertEqual(AttachmentImporter.extractURL(from: utf8)?.absoluteString, "https://example.com/article")

        let weblocPlist = try PropertyListSerialization.data(
            fromPropertyList: ["URL": "https://example.com/webloc"],
            format: .xml,
            options: 0
        )
        XCTAssertEqual(AttachmentImporter.extractURL(from: weblocPlist)?.absoluteString, "https://example.com/webloc")

        let arrayPlist = try PropertyListSerialization.data(
            fromPropertyList: ["https://example.com/array", ""],
            format: .binary,
            options: 0
        )
        XCTAssertEqual(AttachmentImporter.extractURL(from: arrayPlist)?.absoluteString, "https://example.com/array")
    }
}
