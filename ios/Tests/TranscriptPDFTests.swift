import UIKit
import WeChatBridgeCore
import XCTest
@testable import WeChatBridgeiOS

final class TranscriptPDFTests: XCTestCase {
    private var root: URL!

    override func setUpWithError() throws {
        root = FileManager.default.temporaryDirectory
            .appendingPathComponent("transcript-pdf-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: root)
    }

    private func writeSolidPNG(name: String, width: Int, height: Int, color: UIColor) throws -> URL {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let data = UIGraphicsImageRenderer(size: CGSize(width: width, height: height), format: format).pngData { context in
            color.setFill()
            context.fill(CGRect(x: 0, y: 0, width: width, height: height))
        }
        let url = root.appendingPathComponent(name)
        try data.write(to: url, options: .atomic)
        return url
    }

    func testLoadDownsampledImageBoundsLargeImageDimensions() throws {
        let largeURL = try writeSolidPNG(name: "large-4k.png", width: 3200, height: 2400, color: .systemTeal)
        let image = try XCTUnwrap(TranscriptPDF.loadDownsampledImage(at: largeURL, maxPixelSize: 1030))
        let cgImage = try XCTUnwrap(image.cgImage)
        XCTAssertLessThanOrEqual(max(cgImage.width, cgImage.height), 1030)
        XCTAssertGreaterThan(cgImage.width, 0)
        XCTAssertGreaterThan(cgImage.height, 0)
    }

    func testMakeRendersLargeAndMultipleImagesIntoValidPDF() throws {
        let img1 = try writeSolidPNG(name: "wide.png", width: 3000, height: 2000, color: .systemGreen)
        let img2 = try writeSolidPNG(name: "tall.png", width: 1200, height: 3600, color: .systemBlue)
        let img3 = try writeSolidPNG(name: "unreferenced.png", width: 2400, height: 2400, color: .systemOrange)

        let transcript = root.appendingPathComponent("聊天记录.txt")
        let body = """
        ·甲
        2026年12月13日 09:00
        [图片] wide.png

        ·乙
        2026年12月13日 09:01
        [图片] tall.png
        """
        try body.write(to: transcript, atomically: true, encoding: .utf8)

        let (pdfURL, drawn) = try TranscriptPDF.make(transcript: transcript, images: [img1, img2, img3])
        XCTAssertEqual(drawn, [img1, img2, img3])
        let pdfData = try Data(contentsOf: pdfURL)
        XCTAssertGreaterThan(pdfData.count, 0)
        let document = try XCTUnwrap(CGPDFDocument(pdfURL as CFURL))
        XCTAssertGreaterThanOrEqual(document.numberOfPages, 1)
    }

    func testMakeSkipsCorruptedImageAndStillRendersValidOnes() throws {
        let corrupt = root.appendingPathComponent("broken.png")
        try Data("not an image".utf8).write(to: corrupt, options: .atomic)
        let valid = try writeSolidPNG(name: "valid.png", width: 1600, height: 1200, color: .systemIndigo)

        let transcript = root.appendingPathComponent("混合记录.txt")
        let body = "[图片] broken.png\n[图片] valid.png\n"
        try body.write(to: transcript, atomically: true, encoding: .utf8)

        let (pdfURL, drawn) = try TranscriptPDF.make(transcript: transcript, images: [corrupt, valid])
        XCTAssertEqual(drawn, [valid])
        let document = try XCTUnwrap(CGPDFDocument(pdfURL as CFURL))
        XCTAssertGreaterThanOrEqual(document.numberOfPages, 1)
    }

    func testCollectInfoPlistActivationRuleIncludesWebURLAndText() throws {
        let plistURL = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent() // Tests
            .deletingLastPathComponent() // ios
            .appendingPathComponent("Config/Collect-Info.plist")
        let data = try Data(contentsOf: plistURL)
        let plist = try XCTUnwrap(
            PropertyListSerialization.propertyList(from: data, format: nil) as? [String: Any]
        )
        let extensionDict = try XCTUnwrap(plist["NSExtension"] as? [String: Any])
        let attributes = try XCTUnwrap(extensionDict["NSExtensionAttributes"] as? [String: Any])
        let rule = try XCTUnwrap(attributes["NSExtensionActivationRule"] as? [String: Any])

        XCTAssertGreaterThan(rule["NSExtensionActivationSupportsFileWithMaxCount"] as? Int ?? 0, 0)
        XCTAssertGreaterThan(rule["NSExtensionActivationSupportsImageWithMaxCount"] as? Int ?? 0, 0)
        XCTAssertGreaterThan(rule["NSExtensionActivationSupportsMovieWithMaxCount"] as? Int ?? 0, 0)
        XCTAssertGreaterThanOrEqual(rule["NSExtensionActivationSupportsWebURLWithMaxCount"] as? Int ?? 0, 1)
        XCTAssertEqual(rule["NSExtensionActivationSupportsText"] as? Bool, true)
    }

    func testDiagnosticsLogExporterReturnsNilWhenEmptyAndExportsRecords() throws {
        let inbox = Inbox(root: root.appendingPathComponent("Inbox", isDirectory: true))
        let exportDir = root.appendingPathComponent(DiagnosticsLogExporter.exportDirectoryName, isDirectory: true)
        XCTAssertNil(try DiagnosticsLogExporter.makeExportFile(in: inbox, appVersion: "0.1.0", exportDirectory: exportDir))

        let batchID = UUID()
        let record = ImportDiagnostics(
            batchID: batchID,
            createdAt: Date(),
            extensionVersion: "4",
            action: .collect,
            inputItemCount: 1,
            succeeded: false,
            attachments: []
        )
        DiagnosticsLog.record(record, in: inbox)

        let exportURL = try XCTUnwrap(
            DiagnosticsLogExporter.makeExportFile(in: inbox, appVersion: "0.1.0", exportDirectory: exportDir)
        )
        XCTAssertEqual(exportURL.deletingLastPathComponent().standardizedFileURL, exportDir.standardizedFileURL)
        let text = try String(contentsOf: exportURL, encoding: .utf8)
        XCTAssertTrue(text.contains(batchID.uuidString))
        XCTAssertTrue(text.contains("0.1.0"))
    }

    func testDiagnosticsLogExporterPrunesStaleExportsAndKeepsRecentOnes() throws {
        let inbox = Inbox(root: root.appendingPathComponent("Inbox", isDirectory: true))
        let exportDir = root.appendingPathComponent(DiagnosticsLogExporter.exportDirectoryName, isDirectory: true)
        try FileManager.default.createDirectory(at: exportDir, withIntermediateDirectories: true)

        let now = Date()
        let staleFile = exportDir.appendingPathComponent("stale.json")
        let recentFile = exportDir.appendingPathComponent("recent.json")
        try Data("{}".utf8).write(to: staleFile, options: .atomic)
        try Data("{}".utf8).write(to: recentFile, options: .atomic)
        try FileManager.default.setAttributes(
            [.modificationDate: now.addingTimeInterval(-(DiagnosticsLogExporter.staleExportAge + 60))],
            ofItemAtPath: staleFile.path
        )
        try FileManager.default.setAttributes(
            [.modificationDate: now.addingTimeInterval(-30)],
            ofItemAtPath: recentFile.path
        )

        let record = ImportDiagnostics(
            batchID: UUID(),
            createdAt: now,
            extensionVersion: "4",
            action: .collect,
            inputItemCount: 1,
            succeeded: true,
            attachments: []
        )
        DiagnosticsLog.record(record, in: inbox)

        let newExport = try XCTUnwrap(
            DiagnosticsLogExporter.makeExportFile(in: inbox, appVersion: "0.1.0", exportDirectory: exportDir, now: now)
        )
        XCTAssertFalse(FileManager.default.fileExists(atPath: staleFile.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: recentFile.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: newExport.path))
    }
}
