#if canImport(AppKit)
import AppKit
#endif
import Foundation
import UniformTypeIdentifiers

public struct AttachmentSource {
    public let provider: NSItemProvider
    public let itemIndex: Int
    public let attachmentIndex: Int
    public let fallbackTitle: String?

    public init(
        provider: NSItemProvider,
        itemIndex: Int,
        attachmentIndex: Int,
        fallbackTitle: String? = nil
    ) {
        self.provider = provider
        self.itemIndex = itemIndex
        self.attachmentIndex = attachmentIndex
        self.fallbackTitle = fallbackTitle
    }
}

public struct ImportedAttachment: Sendable {
    public let manifestItem: ManifestItem
    public let diagnostic: AttachmentDiagnostic
}

/// Copies one shared attachment into a staging batch.
///
/// Every rule here follows from one documented fact: the temporary file handed
/// to `loadFileRepresentation` is deleted the moment that completion handler
/// returns. The copy therefore happens *inside* the callback, and the only
/// things crossing the queue boundary are value types.
public enum AttachmentImporter {
    private struct CopiedFile: Sendable {
        let displayName: String
        let byteCount: Int64
    }

    enum Failure: Error, LocalizedError {
        case providerReturnedNothing

        var errorDescription: String? {
            switch self {
            case .providerReturnedNothing: return L10n.text("系统没有返回文件。")
            }
        }
    }

    public static func importAttachment(
        _ source: AttachmentSource,
        into staging: BatchStaging,
        itemID: UUID = UUID()
    ) async -> Result<ImportedAttachment, Error> {
        let provider = source.provider
        let registered = provider.registeredTypeIdentifiers
        let suggestedName = provider.suggestedName
        let suggestedExtension = (suggestedName as NSString?)?.pathExtension
        // Never probe `public.file-url` just for a name: it points into the
        // host's container and makes the sandboxed extension show the TCC
        // "access other apps' data" prompt on every share.
        let preferredName: String? = {
            if let suggestedName, !suggestedName.isEmpty { return suggestedName }
            if let fallbackTitle = source.fallbackTitle, !fallbackTitle.isEmpty { return fallbackTitle }
            return nil
        }()

        func diagnostic(
            selected: String?,
            strategy: LoadStrategy?,
            byteCount: Int64?,
            failure: String?
        ) -> AttachmentDiagnostic {
            AttachmentDiagnostic(
                itemIndex: source.itemIndex,
                attachmentIndex: source.attachmentIndex,
                registeredTypeIdentifiers: registered,
                hasSuggestedName: suggestedName?.isEmpty == false,
                suggestedNameExtension: suggestedExtension?.isEmpty == false ? suggestedExtension : nil,
                nameSource: preferredName != nil ? .suggested : (strategy == .fileURL ? .fileURL : .temporaryFile),
                selectedTypeIdentifier: selected,
                loadStrategy: strategy,
                byteCount: byteCount,
                failure: failure
            )
        }

        guard let representation = Representation.choose(from: registered) else {
            return .failure(
                ImportRejection(
                    error: InboxError.unsupportedAttachment(types: registered),
                    diagnostic: diagnostic(
                        selected: nil,
                        strategy: nil,
                        byteCount: nil,
                        failure: "\(InboxError.unsupportedAttachment(types: registered))"
                    )
                )
            )
        }

        do {
            let copied: CopiedFile
            switch representation.strategy {
            case .fileRepresentation:
                copied = try await loadFileRepresentation(
                    provider: provider,
                    typeIdentifier: representation.typeIdentifier,
                    preferredName: preferredName,
                    staging: staging,
                    itemID: itemID
                )
            case .fileURL:
                copied = try await loadFileURL(
                    provider: provider,
                    typeIdentifier: representation.typeIdentifier,
                    preferredName: preferredName,
                    staging: staging,
                    itemID: itemID
                )
            case .webURL:
                copied = try await loadWebURL(
                    provider: provider,
                    typeIdentifier: representation.typeIdentifier,
                    preferredName: preferredName,
                    staging: staging,
                    itemID: itemID
                )
            case .textData:
                copied = try await loadTextData(
                    provider: provider,
                    typeIdentifier: representation.typeIdentifier,
                    preferredName: preferredName,
                    staging: staging,
                    itemID: itemID
                )
            case .imageData:
                copied = try await loadImageData(
                    provider: provider,
                    typeIdentifier: representation.typeIdentifier,
                    preferredName: preferredName,
                    staging: staging,
                    itemID: itemID
                )
            }

            let manifestItem = ManifestItem(
                id: itemID,
                displayName: copied.displayName,
                relativePath: staging.relativePath(for: itemID, displayName: copied.displayName),
                contentType: representation.typeIdentifier,
                byteCount: copied.byteCount,
                itemIndex: source.itemIndex,
                attachmentIndex: source.attachmentIndex,
                loadStrategy: representation.strategy
            )
            return .success(
                ImportedAttachment(
                    manifestItem: manifestItem,
                    diagnostic: diagnostic(
                        selected: representation.typeIdentifier,
                        strategy: representation.strategy,
                        byteCount: copied.byteCount,
                        failure: nil
                    )
                )
            )
        } catch {
            return .failure(
                ImportRejection(
                    error: error,
                    diagnostic: diagnostic(
                        selected: representation.typeIdentifier,
                        strategy: representation.strategy,
                        byteCount: nil,
                        failure: "\(error)"
                    )
                )
            )
        }
    }

    private static func loadFileRepresentation(
        provider: NSItemProvider,
        typeIdentifier: String,
        preferredName: String?,
        staging: BatchStaging,
        itemID: UUID
    ) async throws -> CopiedFile {
        try await withCheckedThrowingContinuation { continuation in
            provider.loadFileRepresentation(forTypeIdentifier: typeIdentifier) { temporaryURL, error in
                // Everything below runs before this closure returns. Dispatching
                // the copy elsewhere would race the system deleting the file.
                if let error {
                    continuation.resume(throwing: error)
                    return
                }
                guard let temporaryURL else {
                    continuation.resume(throwing: Failure.providerReturnedNothing)
                    return
                }
                do {
                    continuation.resume(returning: try copy(
                        from: temporaryURL,
                        preferredName: preferredName,
                        typeIdentifier: typeIdentifier,
                        staging: staging,
                        itemID: itemID,
                        coordinated: false
                    ))
                } catch {
                    continuation.resume(throwing: error)
                }
            }
        }
    }

    /// Fallback for a provider that only offers `public.file-url`.
    ///
    /// The URL points into the host's storage, so access is bracketed by a
    /// security scope (when one was granted) and taken through a file
    /// coordinator, which is what Apple requires for an in-place representation.
    private static func loadFileURL(
        provider: NSItemProvider,
        typeIdentifier: String,
        preferredName: String?,
        staging: BatchStaging,
        itemID: UUID
    ) async throws -> CopiedFile {
        try await withCheckedThrowingContinuation { continuation in
            _ = provider.loadObject(ofClass: NSURL.self) { object, error in
                if let error {
                    continuation.resume(throwing: error)
                    return
                }
                guard let url = object as? URL else {
                    continuation.resume(throwing: Failure.providerReturnedNothing)
                    return
                }
                do {
                    if url.isFileURL {
                        continuation.resume(returning: try copy(
                            from: url,
                            preferredName: preferredName ?? url.lastPathComponent,
                            typeIdentifier: typeIdentifier,
                            staging: staging,
                            itemID: itemID,
                            coordinated: true
                        ))
                    } else {
                        continuation.resume(returning: try writeWebURL(
                            url,
                            preferredName: preferredName,
                            staging: staging,
                            itemID: itemID
                        ))
                    }
                } catch {
                    continuation.resume(throwing: error)
                }
            }
        }
    }

    /// Loads a non-file web URL (`public.url`) and materializes it as a Markdown
    /// file so clipboard paste, AI forwarding, and Obsidian/folder delivery can
    /// consume it directly.
    private static func loadWebURL(
        provider: NSItemProvider,
        typeIdentifier: String,
        preferredName: String?,
        staging: BatchStaging,
        itemID: UUID
    ) async throws -> CopiedFile {
        if provider.canLoadObject(ofClass: NSURL.self),
           let url = try? await loadURLObject(provider: provider) {
            if url.isFileURL {
                return try copy(
                    from: url,
                    preferredName: preferredName ?? url.lastPathComponent,
                    typeIdentifier: typeIdentifier,
                    staging: staging,
                    itemID: itemID,
                    coordinated: true
                )
            }
            return try writeWebURL(url, preferredName: preferredName, staging: staging, itemID: itemID)
        }

        if let url = try? await loadItemAsURL(provider: provider, typeIdentifier: typeIdentifier) {
            if url.isFileURL {
                return try copy(
                    from: url,
                    preferredName: preferredName ?? url.lastPathComponent,
                    typeIdentifier: typeIdentifier,
                    staging: staging,
                    itemID: itemID,
                    coordinated: true
                )
            }
            return try writeWebURL(url, preferredName: preferredName, staging: staging, itemID: itemID)
        }

        let data = try await loadDataRepresentation(provider: provider, typeIdentifier: typeIdentifier)
        if let url = extractURL(from: data) {
            if url.isFileURL {
                return try copy(
                    from: url,
                    preferredName: preferredName ?? url.lastPathComponent,
                    typeIdentifier: typeIdentifier,
                    staging: staging,
                    itemID: itemID,
                    coordinated: true
                )
            }
            return try writeWebURL(url, preferredName: preferredName, staging: staging, itemID: itemID)
        }
        throw Failure.providerReturnedNothing
    }

    /// Loads plain text, HTML, WebArchive, or rich text. Tries file
    /// representation first (preserving real files with zero overhead), then
    /// falls back to data/item loading for in-memory text from WeChat Favorites.
    private static func loadTextData(
        provider: NSItemProvider,
        typeIdentifier: String,
        preferredName: String?,
        staging: BatchStaging,
        itemID: UUID
    ) async throws -> CopiedFile {
        if let copied = try? await loadFileRepresentation(
            provider: provider,
            typeIdentifier: typeIdentifier,
            preferredName: preferredName,
            staging: staging,
            itemID: itemID
        ), copied.byteCount > 0 {
            return copied
        }

        if let data = try? await loadDataRepresentation(provider: provider, typeIdentifier: typeIdentifier),
           !data.isEmpty {
            return try writeTextBytes(
                data,
                typeIdentifier: typeIdentifier,
                preferredName: preferredName,
                staging: staging,
                itemID: itemID
            )
        }

        if provider.canLoadObject(ofClass: NSString.self),
           let text = try? await loadStringObject(provider: provider),
           !text.isEmpty {
            return try writeTextBytes(
                Data(text.utf8),
                typeIdentifier: typeIdentifier,
                preferredName: preferredName,
                staging: staging,
                itemID: itemID
            )
        }

        return try await loadItemAsText(
            provider: provider,
            typeIdentifier: typeIdentifier,
            preferredName: preferredName,
            staging: staging,
            itemID: itemID
        )
    }

    /// Loads an image attachment. Tries file representation first, then falls
    /// back to raw data or `NSImage` (converted to PNG) for in-memory images
    /// from WeChat Favorites.
    private static func loadImageData(
        provider: NSItemProvider,
        typeIdentifier: String,
        preferredName: String?,
        staging: BatchStaging,
        itemID: UUID
    ) async throws -> CopiedFile {
        if let copied = try? await loadFileRepresentation(
            provider: provider,
            typeIdentifier: typeIdentifier,
            preferredName: preferredName,
            staging: staging,
            itemID: itemID
        ), copied.byteCount > 0 {
            return copied
        }

        if let data = try? await loadDataRepresentation(provider: provider, typeIdentifier: typeIdentifier),
           !data.isEmpty {
            let ext = UTType(typeIdentifier)?.preferredFilenameExtension ?? "png"
            let rawName = preferredName ?? "微信收藏图片"
            let displayName = DisplayName.sanitize(rawName, fallbackExtension: ext)
            return try writeData(data, displayName: displayName, staging: staging, itemID: itemID)
        }

        return try await loadItemAsImage(
            provider: provider,
            typeIdentifier: typeIdentifier,
            preferredName: preferredName,
            staging: staging,
            itemID: itemID
        )
    }

    private static func loadDataRepresentation(
        provider: NSItemProvider,
        typeIdentifier: String
    ) async throws -> Data {
        try await withCheckedThrowingContinuation { continuation in
            _ = provider.loadDataRepresentation(forTypeIdentifier: typeIdentifier) { data, error in
                if let error {
                    continuation.resume(throwing: error)
                    return
                }
                guard let data else {
                    continuation.resume(throwing: Failure.providerReturnedNothing)
                    return
                }
                continuation.resume(returning: data)
            }
        }
    }

    private static func loadURLObject(provider: NSItemProvider) async throws -> URL {
        try await withCheckedThrowingContinuation { continuation in
            _ = provider.loadObject(ofClass: NSURL.self) { object, error in
                if let error {
                    continuation.resume(throwing: error)
                    return
                }
                guard let url = object as? URL else {
                    continuation.resume(throwing: Failure.providerReturnedNothing)
                    return
                }
                continuation.resume(returning: url)
            }
        }
    }

    private static func loadStringObject(provider: NSItemProvider) async throws -> String {
        try await withCheckedThrowingContinuation { continuation in
            _ = provider.loadObject(ofClass: NSString.self) { object, error in
                if let error {
                    continuation.resume(throwing: error)
                    return
                }
                guard let text = object as? String else {
                    continuation.resume(throwing: Failure.providerReturnedNothing)
                    return
                }
                continuation.resume(returning: text)
            }
        }
    }

    private static func loadItemAsURL(
        provider: NSItemProvider,
        typeIdentifier: String
    ) async throws -> URL {
        try await withCheckedThrowingContinuation { continuation in
            provider.loadItem(forTypeIdentifier: typeIdentifier, options: nil) { item, error in
                if let error {
                    continuation.resume(throwing: error)
                    return
                }
                if let url = item as? URL {
                    continuation.resume(returning: url)
                    return
                }
                if let nsURL = item as? NSURL, let url = nsURL as URL? {
                    continuation.resume(returning: url)
                    return
                }
                if let text = item as? String, let url = parseWebURLString(text) {
                    continuation.resume(returning: url)
                    return
                }
                if let data = item as? Data, let url = extractURL(from: data) {
                    continuation.resume(returning: url)
                    return
                }
                continuation.resume(throwing: Failure.providerReturnedNothing)
            }
        }
    }

    private static func loadItemAsText(
        provider: NSItemProvider,
        typeIdentifier: String,
        preferredName: String?,
        staging: BatchStaging,
        itemID: UUID
    ) async throws -> CopiedFile {
        try await withCheckedThrowingContinuation { continuation in
            provider.loadItem(forTypeIdentifier: typeIdentifier, options: nil) { item, error in
                if let error {
                    continuation.resume(throwing: error)
                    return
                }
                do {
                    if let url = item as? URL, url.isFileURL {
                        continuation.resume(returning: try copy(
                            from: url,
                            preferredName: preferredName ?? url.lastPathComponent,
                            typeIdentifier: typeIdentifier,
                            staging: staging,
                            itemID: itemID,
                            coordinated: true
                        ))
                        return
                    }
                    let data: Data
                    if let raw = item as? Data {
                        data = raw
                    } else if let text = item as? String {
                        data = Data(text.utf8)
                    } else if let attributed = item as? NSAttributedString {
                        data = Data(attributed.string.utf8)
                    } else {
                        continuation.resume(throwing: Failure.providerReturnedNothing)
                        return
                    }
                    guard !data.isEmpty else {
                        continuation.resume(throwing: Failure.providerReturnedNothing)
                        return
                    }
                    continuation.resume(returning: try writeTextBytes(
                        data,
                        typeIdentifier: typeIdentifier,
                        preferredName: preferredName,
                        staging: staging,
                        itemID: itemID
                    ))
                } catch {
                    continuation.resume(throwing: error)
                }
            }
        }
    }

    private static func loadItemAsImage(
        provider: NSItemProvider,
        typeIdentifier: String,
        preferredName: String?,
        staging: BatchStaging,
        itemID: UUID
    ) async throws -> CopiedFile {
        try await withCheckedThrowingContinuation { continuation in
            provider.loadItem(forTypeIdentifier: typeIdentifier, options: nil) { item, error in
                if let error {
                    continuation.resume(throwing: error)
                    return
                }
                do {
                    if let url = item as? URL, url.isFileURL {
                        continuation.resume(returning: try copy(
                            from: url,
                            preferredName: preferredName ?? url.lastPathComponent,
                            typeIdentifier: typeIdentifier,
                            staging: staging,
                            itemID: itemID,
                            coordinated: true
                        ))
                        return
                    }
                    if let data = item as? Data, !data.isEmpty {
                        let ext = UTType(typeIdentifier)?.preferredFilenameExtension ?? "png"
                        let displayName = DisplayName.sanitize(preferredName ?? "微信收藏图片", fallbackExtension: ext)
                        continuation.resume(returning: try writeData(data, displayName: displayName, staging: staging, itemID: itemID))
                        return
                    }
                    #if canImport(AppKit)
                    if let image = item as? NSImage,
                       let tiff = image.tiffRepresentation {
                        let pngData = NSBitmapImageRep(data: tiff)?.representation(using: .png, properties: [:])
                        let payload = pngData ?? tiff
                        let ext = pngData != nil ? "png" : "tiff"
                        let displayName = DisplayName.sanitize(preferredName ?? "微信收藏图片", fallbackExtension: ext)
                        continuation.resume(returning: try writeData(payload, displayName: displayName, staging: staging, itemID: itemID))
                        return
                    }
                    #endif
                    continuation.resume(throwing: Failure.providerReturnedNothing)
                } catch {
                    continuation.resume(throwing: error)
                }
            }
        }
    }

    private static func writeWebURL(
        _ url: URL,
        preferredName: String?,
        staging: BatchStaging,
        itemID: UUID
    ) throws -> CopiedFile {
        let trimmedTitle = preferredName?.trimmingCharacters(in: .whitespacesAndNewlines)
        let title = (trimmedTitle?.isEmpty == false) ? trimmedTitle! : (url.host ?? "网页链接")
        let baseName = title.lowercased().hasSuffix(".md") ? title : "\(title).md"
        let displayName = DisplayName.sanitize(baseName, fallbackExtension: "md")
        let markdown = renderWebURLMarkdown(url: url, title: trimmedTitle)
        return try writeData(Data(markdown.utf8), displayName: displayName, staging: staging, itemID: itemID)
    }

    private static func writeTextBytes(
        _ data: Data,
        typeIdentifier: String,
        preferredName: String?,
        staging: BatchStaging,
        itemID: UUID
    ) throws -> CopiedFile {
        let ext = defaultTextExtension(for: typeIdentifier)
        let rawName: String
        if let preferredName, !preferredName.isEmpty {
            rawName = preferredName
        } else if UTType(typeIdentifier)?.conforms(to: .plainText) == true,
                  let text = String(data: data, encoding: .utf8),
                  let derived = derivedTitle(from: text) {
            rawName = derived
        } else if UTType(typeIdentifier)?.conforms(to: .html) == true
                    || UTType(typeIdentifier)?.conforms(to: .webArchive) == true {
            rawName = "微信收藏网页"
        } else {
            rawName = "微信收藏文本"
        }
        let displayName = DisplayName.sanitize(rawName, fallbackExtension: ext)
        return try writeData(data, displayName: displayName, staging: staging, itemID: itemID)
    }

    private static func writeData(
        _ data: Data,
        displayName: String,
        staging: BatchStaging,
        itemID: UUID
    ) throws -> CopiedFile {
        let destination = try staging.destination(for: itemID, displayName: displayName)
        try data.write(to: destination, options: .atomic)
        return CopiedFile(displayName: displayName, byteCount: Int64(data.count))
    }

    static func renderWebURLMarkdown(url: URL, title: String?) -> String {
        let cleaned = title?.trimmingCharacters(in: .whitespacesAndNewlines)
        let heading = (cleaned?.isEmpty == false) ? cleaned! : (url.host ?? url.absoluteString)
        return "# \(heading)\n\n\(url.absoluteString)\n"
    }

    static func extractURL(from data: Data) -> URL? {
        if let plist = try? PropertyListSerialization.propertyList(from: data, options: [], format: nil) {
            if let dict = plist as? [String: Any],
               let raw = dict["URL"] as? String,
               let url = parseWebURLString(raw) {
                return url
            }
            if let array = plist as? [Any] {
                for element in array {
                    if let raw = element as? String, let url = parseWebURLString(raw) {
                        return url
                    }
                }
            }
        }
        if let text = String(data: data, encoding: .utf8),
           let url = parseWebURLString(text) {
            return url
        }
        return nil
    }

    private static func parseWebURLString(_ raw: String) -> URL? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, let url = URL(string: trimmed), let scheme = url.scheme, !scheme.isEmpty else {
            return nil
        }
        return url
    }

    private static func defaultTextExtension(for typeIdentifier: String) -> String {
        if let type = UTType(typeIdentifier) {
            if type.conforms(to: .webArchive) { return "webarchive" }
            if type.conforms(to: .html) { return "html" }
            if let preferred = type.preferredFilenameExtension, !preferred.isEmpty {
                return preferred
            }
        }
        return "txt"
    }

    private static func derivedTitle(from text: String) -> String? {
        let firstLine = text
            .components(separatedBy: .newlines)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .first(where: { !$0.isEmpty })
        guard let firstLine, !firstLine.isEmpty else { return nil }
        return String(firstLine.prefix(40))
    }

    private static func copy(
        from source: URL,
        preferredName: String?,
        typeIdentifier: String,
        staging: BatchStaging,
        itemID: UUID,
        coordinated: Bool
    ) throws -> CopiedFile {
        let displayName = Representation.displayName(
            preferredName: preferredName,
            temporaryURL: source,
            typeIdentifier: typeIdentifier
        )
        let destination = try staging.destination(for: itemID, displayName: displayName)

        let scoped = source.startAccessingSecurityScopedResource()
        defer { if scoped { source.stopAccessingSecurityScopedResource() } }

        if coordinated {
            var coordinatorError: NSError?
            var copyError: Error?
            NSFileCoordinator().coordinate(
                readingItemAt: source,
                options: [.withoutChanges],
                error: &coordinatorError
            ) { url in
                do {
                    try FileManager.default.copyItem(at: url, to: destination)
                } catch {
                    copyError = error
                }
            }
            if let coordinatorError { throw coordinatorError }
            if let copyError { throw copyError }
        } else {
            try FileManager.default.copyItem(at: source, to: destination)
        }

        let size = (try? destination.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
        return CopiedFile(displayName: displayName, byteCount: Int64(size))
    }

}

/// Carries the redacted diagnostic alongside the failure so a rejected batch
/// still explains itself in the P0 report.
public struct ImportRejection: Error, LocalizedError {
    public let error: Error
    public let diagnostic: AttachmentDiagnostic

    public var errorDescription: String? {
        (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
    }
}
