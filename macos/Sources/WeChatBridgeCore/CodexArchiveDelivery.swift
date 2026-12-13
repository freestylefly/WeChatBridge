import Foundation

/// Prepares WeChat merged-forward ZIP archives for Codex (`com.openai.codex`).
///
/// Codex cannot visually inspect images packed inside a `.zip` attachment.
/// When a forwarded ZIP contains images alongside the chat transcript, this
/// unpacks the archive into a stable working directory using the safe
/// `WeChatNativeArchive.extract` reader and returns the transcript and image
/// files directly so Codex receives both the conversation text and real image
/// attachments it can inspect visually.
///
/// Archives without images are left untouched as `.zip` files.
public enum CodexArchiveDelivery {
    public struct Result: Sendable, Equatable {
        public let urls: [URL]
        public let promptAddition: String?
        public let extractedDirectories: [URL]
        public let imageURLs: [URL]
        public let totalImageCount: Int

        public var didExpandArchiveWithImages: Bool { totalImageCount > 0 }

        public init(
            urls: [URL],
            promptAddition: String?,
            extractedDirectories: [URL],
            imageURLs: [URL],
            totalImageCount: Int
        ) {
            self.urls = urls
            self.promptAddition = promptAddition
            self.extractedDirectories = extractedDirectories
            self.imageURLs = imageURLs
            self.totalImageCount = totalImageCount
        }
    }

    public static let imageExtensions: Set<String> = [
        "png", "jpg", "jpeg", "heic", "heif", "webp", "gif", "bmp", "tiff", "tif",
    ]

    public static let defaultMaxInlineImages = 20

    public static var defaultBaseDirectory: URL {
        FileManager.default.temporaryDirectory
            .appendingPathComponent("WeChatBridge-Codex", isDirectory: true)
    }

    /// Inspects `urls` and unpacks any `.zip` archive that contains images into
    /// a stable directory under `baseDirectory`.
    public static func prepare(
        urls: [URL],
        baseDirectory: URL = defaultBaseDirectory,
        maxInlineImages: Int = defaultMaxInlineImages,
        fileManager: FileManager = .default
    ) -> Result {
        guard urls.contains(where: { $0.pathExtension.lowercased() == "zip" }) else {
            return Result(
                urls: urls,
                promptAddition: nil,
                extractedDirectories: [],
                imageURLs: [],
                totalImageCount: 0
            )
        }

        let imageCap = max(1, maxInlineImages)
        var resolvedURLs: [URL] = []
        var extractedDirectories: [URL] = []
        var attachedImages: [URL] = []
        var totalImageCount = 0

        for url in urls {
            guard url.pathExtension.lowercased() == "zip" else {
                resolvedURLs.append(url)
                continue
            }

            guard let unpacked = unpackIfContainsImages(
                archiveURL: url,
                baseDirectory: baseDirectory,
                fileManager: fileManager
            ) else {
                resolvedURLs.append(url)
                continue
            }

            extractedDirectories.append(unpacked.directory)
            totalImageCount += unpacked.images.count

            let remainingCapacity = max(0, imageCap - attachedImages.count)
            let inlineImages = Array(unpacked.images.prefix(remainingCapacity))
            attachedImages.append(contentsOf: inlineImages)

            resolvedURLs.append(contentsOf: unpacked.transcripts)
            resolvedURLs.append(contentsOf: inlineImages)
            resolvedURLs.append(contentsOf: unpacked.otherFiles)
        }

        guard totalImageCount > 0 else {
            return Result(
                urls: urls,
                promptAddition: nil,
                extractedDirectories: [],
                imageURLs: [],
                totalImageCount: 0
            )
        }

        let promptAddition: String
        if totalImageCount > attachedImages.count {
            let paths = extractedDirectories.map(\.path).joined(separator: ", ")
            promptAddition = L10n.format(
                "以上合并转发共包含 %d 张图片，已附上其中 %d 张；完整解压目录位于 %@，请结合对话文本与图片一起阅读分析。",
                totalImageCount,
                attachedImages.count,
                paths
            )
        } else {
            promptAddition = L10n.format(
                "以上合并转发包含 %d 张图片，已自动解压并随聊天记录一并附上，请结合对话文本与图片内容一起阅读分析。",
                totalImageCount
            )
        }

        return Result(
            urls: resolvedURLs,
            promptAddition: promptAddition,
            extractedDirectories: extractedDirectories,
            imageURLs: attachedImages,
            totalImageCount: totalImageCount
        )
    }

    private struct UnpackedArchive {
        let directory: URL
        let transcripts: [URL]
        let images: [URL]
        let otherFiles: [URL]
    }

    private static func unpackIfContainsImages(
        archiveURL: URL,
        baseDirectory: URL,
        fileManager: FileManager
    ) -> UnpackedArchive? {
        guard let data = try? Data(contentsOf: archiveURL) else { return nil }

        do {
            try fileManager.createDirectory(at: baseDirectory, withIntermediateDirectories: true)
        } catch {
            return nil
        }

        let stagingDirectory = baseDirectory.appendingPathComponent(
            ".staging-\(UUID().uuidString)",
            isDirectory: true
        )
        do {
            try fileManager.createDirectory(at: stagingDirectory, withIntermediateDirectories: true)
        } catch {
            return nil
        }

        let extractedRelativePaths: [String]
        do {
            extractedRelativePaths = try WeChatNativeArchive.extract(data, to: stagingDirectory)
        } catch {
            try? fileManager.removeItem(at: stagingDirectory)
            return nil
        }

        let visiblePaths = extractedRelativePaths
            .filter { !isIgnoredArchiveEntry($0) }
            .sorted { $0.localizedStandardCompare($1) == .orderedAscending }

        let imagePaths = visiblePaths.filter {
            imageExtensions.contains(($0 as NSString).pathExtension.lowercased())
        }
        guard !imagePaths.isEmpty else {
            try? fileManager.removeItem(at: stagingDirectory)
            return nil
        }

        let finalDirectory = stableDirectoryURL(for: archiveURL, under: baseDirectory)
        if fileManager.fileExists(atPath: finalDirectory.path) {
            try? fileManager.removeItem(at: finalDirectory)
        }
        let targetDirectory: URL
        do {
            try fileManager.moveItem(at: stagingDirectory, to: finalDirectory)
            targetDirectory = finalDirectory
        } catch {
            targetDirectory = stagingDirectory
        }

        var transcripts: [URL] = []
        var images: [URL] = []
        var otherFiles: [URL] = []

        for relativePath in visiblePaths {
            let fileURL = targetDirectory.appendingPathComponent(relativePath)
            guard fileManager.fileExists(atPath: fileURL.path) else { continue }
            let ext = fileURL.pathExtension.lowercased()
            if imageExtensions.contains(ext) {
                images.append(fileURL)
            } else if ext == "txt" || ext == "md" {
                transcripts.append(fileURL)
            } else {
                otherFiles.append(fileURL)
            }
        }

        transcripts.sort { left, right in
            let leftIsNative = left.lastPathComponent == "聊天记录.txt"
            let rightIsNative = right.lastPathComponent == "聊天记录.txt"
            if leftIsNative != rightIsNative { return leftIsNative }
            return left.path.localizedStandardCompare(right.path) == .orderedAscending
        }

        return UnpackedArchive(
            directory: targetDirectory,
            transcripts: transcripts,
            images: images,
            otherFiles: otherFiles
        )
    }

    private static func isIgnoredArchiveEntry(_ relativePath: String) -> Bool {
        let components = relativePath.split(separator: "/")
        return components.contains(where: { $0 == "__MACOSX" || $0.hasPrefix(".") })
    }

    private static func stableDirectoryURL(for archiveURL: URL, under baseDirectory: URL) -> URL {
        let components = archiveURL.pathComponents
        let readyIndex = components.lastIndex(of: "Ready")
        let batchID = readyIndex.flatMap { index in
            components.indices.contains(index + 1) ? components[index + 1] : nil
        } ?? UUID().uuidString
        let shortID = String(batchID.replacingOccurrences(of: "-", with: "").prefix(8))
        let stem = archiveURL.deletingPathExtension().lastPathComponent
        let sanitizedStem = stem.isEmpty ? "archive" : stem
        return baseDirectory.appendingPathComponent("\(shortID)-\(sanitizedStem)", isDirectory: true)
    }
}
