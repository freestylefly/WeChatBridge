import Foundation
import UniformTypeIdentifiers

/// Which representation of an attachment WeChatBridge asks the host for.
public struct Representation: Sendable, Hashable {
    public let typeIdentifier: String
    public let strategy: LoadStrategy

    public init(typeIdentifier: String, strategy: LoadStrategy) {
        self.typeIdentifier = typeIdentifier
        self.strategy = strategy
    }

    /// Picks the representation that loses the least information.
    ///
    /// Registered identifiers arrive most-specific first by convention, so the
    /// first match in each tier wins.
    ///
    /// Priority:
    /// 1. ZIP archives (`public.zip-archive`) — WeChat chat exports.
    /// 2. Other non-URL archives (`public.archive`).
    /// 3. Images (concrete image UTIs like `public.png`/`public.jpeg` before abstract `public.image`).
    /// 4. Rich web content (`com.apple.webarchive`, then `public.html`).
    /// 5. Other concrete non-URL, non-text file data (PDF, Office, audio, video, etc.).
    /// 6. Non-file web URLs (`public.url`) when no `public.file-url` is present.
    /// 7. Text (`markdown`/`rtf`/etc. > `public.utf8-plain-text` > `public.plain-text` > `public.text`).
    /// 8. Local file URLs (`public.file-url`) — kept below file/data/text tiers to avoid TCC prompts.
    public static func choose(from identifiers: [String]) -> Representation? {
        let types = identifiers.compactMap { identifier in UTType(identifier).map { (identifier, $0) } }
        let hasFileURL = types.contains { $0.1.conforms(to: .fileURL) }

        if let zip = types.first(where: { $0.1 == .zip }) {
            return Representation(typeIdentifier: zip.0, strategy: .fileRepresentation)
        }
        if let archive = types.first(where: { $0.1.conforms(to: .archive) && !$0.1.conforms(to: .url) }) {
            return Representation(typeIdentifier: archive.0, strategy: .fileRepresentation)
        }
        if let concreteImage = types.first(where: { $0.1.conforms(to: .image) && $0.1 != .image }) {
            return Representation(typeIdentifier: concreteImage.0, strategy: .imageData)
        }
        if let genericImage = types.first(where: { $0.1 == .image }) {
            return Representation(typeIdentifier: genericImage.0, strategy: .imageData)
        }
        if let webArchive = types.first(where: { $0.1.conforms(to: .webArchive) }) {
            return Representation(typeIdentifier: webArchive.0, strategy: .textData)
        }
        if let html = types.first(where: { $0.1.conforms(to: .html) }) {
            return Representation(typeIdentifier: html.0, strategy: .textData)
        }
        if let data = types.first(where: {
            $0.1.conforms(to: .data) && !$0.1.conforms(to: .url) && !$0.1.conforms(to: .text)
        }) {
            return Representation(typeIdentifier: data.0, strategy: .fileRepresentation)
        }
        if !hasFileURL, let webURL = types.first(where: { $0.1.conforms(to: .url) && !$0.1.conforms(to: .fileURL) }) {
            return Representation(typeIdentifier: webURL.0, strategy: .webURL)
        }
        if let specificText = types.first(where: {
            $0.1.conforms(to: .text)
                && !$0.1.conforms(to: .url)
                && $0.1 != .utf8PlainText
                && $0.1 != .plainText
                && $0.1 != .text
        }) {
            return Representation(typeIdentifier: specificText.0, strategy: .textData)
        }
        if let utf8Text = types.first(where: { $0.1 == .utf8PlainText }) {
            return Representation(typeIdentifier: utf8Text.0, strategy: .textData)
        }
        if let plainText = types.first(where: { $0.1.conforms(to: .plainText) }) {
            return Representation(typeIdentifier: plainText.0, strategy: .textData)
        }
        if let anyText = types.first(where: { $0.1.conforms(to: .text) && !$0.1.conforms(to: .url) }) {
            return Representation(typeIdentifier: anyText.0, strategy: .textData)
        }
        if let fileURL = types.first(where: { $0.1.conforms(to: .fileURL) }) {
            return Representation(typeIdentifier: fileURL.0, strategy: .fileURL)
        }
        return nil
    }

    /// The name the user should see in history.
    ///
    /// Measured on macOS 15: the temporary file `loadFileRepresentation` vends
    /// is named after the *type* — "Zip归档.zip" — so it is a reliable source of
    /// an extension and a terrible source of a name. A name recovered from the
    /// provider wins; the temporary file only fills in what is missing.
    public static func displayName(
        preferredName: String?,
        temporaryURL: URL,
        typeIdentifier: String
    ) -> String {
        let raw = (preferredName?.isEmpty == false) ? preferredName : temporaryURL.lastPathComponent
        let fallbackExtension = temporaryURL.pathExtension.isEmpty
            ? UTType(typeIdentifier)?.preferredFilenameExtension
            : temporaryURL.pathExtension
        return DisplayName.sanitize(raw, fallbackExtension: fallbackExtension)
    }
}
