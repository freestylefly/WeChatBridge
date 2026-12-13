import WeChatBridgeCore
import Foundation
import XCTest

final class RepresentationTests: XCTestCase {
    func testPrefersZipOverTheFileURLTheSameProviderAlsoOffers() {
        // Measured shape of a Finder / NSSharingService provider for a .zip.
        let choice = Representation.choose(from: [
            "public.zip-archive", "public.file-url", "public.url",
        ])
        XCTAssertEqual(choice, Representation(typeIdentifier: "public.zip-archive", strategy: .fileRepresentation))
    }

    func testFallsBackToAnyArchiveType() {
        let choice = Representation.choose(from: ["org.gnu.gnu-tar-archive", "public.file-url"])
        XCTAssertEqual(choice?.typeIdentifier, "org.gnu.gnu-tar-archive")
        XCTAssertEqual(choice?.strategy, .fileRepresentation)
    }

    func testFallsBackToAConcreteDataType() {
        let choice = Representation.choose(from: ["com.adobe.pdf", "public.file-url"])
        XCTAssertEqual(choice, Representation(typeIdentifier: "com.adobe.pdf", strategy: .fileRepresentation))
    }

    func testUsesTheURLStrategyOnlyWhenNothingElseIsOffered() {
        let choice = Representation.choose(from: ["public.file-url", "public.url"])
        XCTAssertEqual(choice, Representation(typeIdentifier: "public.file-url", strategy: .fileURL))
    }

    func testNeverAsksForAFileRepresentationOfAURLType() {
        // public.url conforms to public.data. Asking for its file
        // representation yields a file *containing the URL*, not a materialized
        // link note. Instead it must route to the dedicated `.webURL` strategy.
        let choice = Representation.choose(from: ["public.url"])
        XCTAssertEqual(choice, Representation(typeIdentifier: "public.url", strategy: .webURL))
    }

    func testSelectsWebURLOverPlainTextWhenNoFileURLIsPresent() {
        let choice = Representation.choose(from: ["public.url", "public.utf8-plain-text", "public.plain-text"])
        XCTAssertEqual(choice, Representation(typeIdentifier: "public.url", strategy: .webURL))
    }

    func testSelectsUTF8PlainTextAndPlainText() {
        XCTAssertEqual(
            Representation.choose(from: ["public.utf8-plain-text", "public.plain-text"]),
            Representation(typeIdentifier: "public.utf8-plain-text", strategy: .textData)
        )
        XCTAssertEqual(
            Representation.choose(from: ["public.plain-text"]),
            Representation(typeIdentifier: "public.plain-text", strategy: .textData)
        )
    }

    func testSelectsPlainTextOverFileURLToAvoidTCCPrompt() {
        let choice = Representation.choose(from: ["public.plain-text", "public.file-url"])
        XCTAssertEqual(choice, Representation(typeIdentifier: "public.plain-text", strategy: .textData))
    }

    func testSelectsHTMLAndWebArchiveOverPlainTextAndURL() {
        XCTAssertEqual(
            Representation.choose(from: ["com.apple.webarchive", "public.html", "public.url"]),
            Representation(typeIdentifier: "com.apple.webarchive", strategy: .textData)
        )
        XCTAssertEqual(
            Representation.choose(from: ["public.html", "public.utf8-plain-text", "public.url"]),
            Representation(typeIdentifier: "public.html", strategy: .textData)
        )
    }

    func testSelectsConcreteImageOverGenericImage() {
        XCTAssertEqual(
            Representation.choose(from: ["public.image", "public.jpeg"]),
            Representation(typeIdentifier: "public.jpeg", strategy: .imageData)
        )
        XCTAssertEqual(
            Representation.choose(from: ["public.png", "public.tiff", "public.image"]),
            Representation(typeIdentifier: "public.png", strategy: .imageData)
        )
        XCTAssertEqual(
            Representation.choose(from: ["public.image"]),
            Representation(typeIdentifier: "public.image", strategy: .imageData)
        )
    }

    func testPreservesSpecificTextTypeOverGenericPlainText() {
        let choice = Representation.choose(from: ["net.daringfireball.markdown", "public.utf8-plain-text"])
        XCTAssertEqual(choice, Representation(typeIdentifier: "net.daringfireball.markdown", strategy: .textData))
    }

    func testRejectsWhatItCannotSaveAsAFile() {
        XCTAssertNil(Representation.choose(from: ["public.plain-text-not-a-real-uti"]))
        XCTAssertNil(Representation.choose(from: []))
    }

    func testDisplayNamePrefersTheProviderNameOverTheGenericTemporaryFile() {
        let name = Representation.displayName(
            preferredName: "聊天记录 测试.zip",
            temporaryURL: URL(fileURLWithPath: "/tmp/x/Zip归档.zip"),
            typeIdentifier: "public.zip-archive"
        )
        XCTAssertEqual(name, "聊天记录 测试.zip")
    }

    func testDisplayNameBorrowsTheTemporaryFileExtensionWhenTheNameHasNone() {
        let name = Representation.displayName(
            preferredName: "聊天记录",
            temporaryURL: URL(fileURLWithPath: "/tmp/x/Zip归档.zip"),
            typeIdentifier: "public.zip-archive"
        )
        XCTAssertEqual(name, "聊天记录.zip")
    }

    func testDisplayNameFallsBackToTheTemporaryFileWhenTheProviderNamedNothing() {
        let name = Representation.displayName(
            preferredName: nil,
            temporaryURL: URL(fileURLWithPath: "/tmp/x/Zip归档.zip"),
            typeIdentifier: "public.zip-archive"
        )
        XCTAssertEqual(name, "Zip归档.zip")
    }
}
