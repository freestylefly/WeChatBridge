import Foundation
import UniformTypeIdentifiers

/// Unpacks WeChat chat-archive ZIPs for Antigravity and produces a paste plan
/// with the chat transcript (and optional scene prompt) followed by the
/// extracted image files, so the user sees text + image attachments straight
/// inside the chat composer.
public enum AntigravityPayload {
    public static let maxInlineImages = 10
    public static let maxInlineCharacters = 20_000
    private static let staleAge: TimeInterval = 24 * 60 * 60

    public static func buildPlan(
        urls: [URL],
        scenePrompt: String?,
        extractionRoot: URL = URL(fileURLWithPath: "/tmp/wxbridge/extracted", isDirectory: true),
        maxInlineImages: Int = maxInlineImages,
        maxInlineCharacters: Int = maxInlineCharacters
    ) -> [PastePayload]? {
        guard !urls.isEmpty else { return nil }
        let fileManager = FileManager.default
        pruneStaleExtractions(in: extractionRoot, fileManager: fileManager)

        let batchDir = makeBatchDirectory(for: urls, under: extractionRoot, fileManager: fileManager)
        var transcripts: [String] = []
        var transcriptURLs: [URL] = []
        var imageURLs: [URL] = []
        var otherFiles: [URL] = []

        for (index, url) in urls.enumerated() {
            if url.pathExtension.lowercased() == "zip" {
                let subDir = urls.count == 1
                    ? batchDir
                    : batchDir.appendingPathComponent("batch-\(index + 1)", isDirectory: true)
                do {
                    try fileManager.createDirectory(at: subDir, withIntermediateDirectories: true)
                    let data = try Data(contentsOf: url, options: .mappedIfSafe)
                    let transcript = try? WeChatNativeArchive.transcript(data)
                    let extractedNames = try WeChatNativeArchive.extract(data, to: subDir)

                    if let transcript {
                        let trimmed = transcript.body.trimmingCharacters(in: .whitespacesAndNewlines)
                        if !trimmed.isEmpty {
                            transcripts.append(trimmed)
                        }
                        let txtURL = subDir.appendingPathComponent(transcript.path)
                        if fileManager.fileExists(atPath: txtURL.path) {
                            transcriptURLs.append(txtURL)
                        }
                    }

                    var archiveImages: [(name: String, url: URL)] = []
                    for name in extractedNames where name != transcript?.path {
                        let fileURL = subDir.appendingPathComponent(name)
                        if isImageFile(fileURL) {
                            archiveImages.append((name: name, url: fileURL))
                        } else {
                            otherFiles.append(fileURL)
                        }
                    }

                    let body = transcript?.body ?? ""
                    archiveImages.sort { lhs, rhs in
                        let lhsOrder = transcriptOrder(for: lhs.name, fileURL: lhs.url, in: body)
                        let rhsOrder = transcriptOrder(for: rhs.name, fileURL: rhs.url, in: body)
                        if lhsOrder != rhsOrder { return lhsOrder < rhsOrder }
                        return lhs.name < rhs.name
                    }
                    imageURLs.append(contentsOf: archiveImages.map(\.url))
                } catch {
                    otherFiles.append(url)
                }
            } else if isImageFile(url) {
                imageURLs.append(url)
            } else {
                otherFiles.append(url)
            }
        }

        var textSections: [String] = []
        if let prompt = scenePrompt?.trimmingCharacters(in: .whitespacesAndNewlines), !prompt.isEmpty {
            textSections.append(prompt)
        }

        let combinedTranscript = transcripts.joined(separator: "\n\n---\n\n")
        if !combinedTranscript.isEmpty {
            if combinedTranscript.count > maxInlineCharacters {
                textSections.append(String(combinedTranscript.prefix(maxInlineCharacters)) + "\n…")
                if !transcriptURLs.isEmpty {
                    let paths = FilePasteboard.shellLine(for: transcriptURLs)
                        .trimmingCharacters(in: .whitespaces)
                    textSections.append(L10n.format("聊天记录过长已截断，完整内容见：%@", paths))
                }
            } else {
                textSections.append(combinedTranscript)
            }
        }

        let overflowImages = max(0, imageURLs.count - maxInlineImages)
        let extraCount = overflowImages + otherFiles.count
        if extraCount > 0 {
            textSections.append(
                L10n.format(
                    "其余 %d 个附件已解压至：%@",
                    extraCount,
                    FilePasteboard.shellQuoted(batchDir.path)
                )
            )
        }

        var payloads: [PastePayload] = []
        let finalText = textSections.joined(separator: "\n\n")
        if !finalText.isEmpty {
            payloads.append(.text(finalText))
        }
        let inlineImages = Array(imageURLs.prefix(maxInlineImages))
        if !inlineImages.isEmpty {
            payloads.append(.files(inlineImages))
        }
        return payloads.isEmpty ? nil : payloads
    }

    private static func isImageFile(_ url: URL) -> Bool {
        guard let type = UTType(filenameExtension: url.pathExtension) else { return false }
        return type.conforms(to: .image)
    }

    private static func transcriptOrder(for name: String, fileURL: URL, in body: String) -> Int {
        guard !body.isEmpty else { return Int.max }
        let fileName = fileURL.lastPathComponent
        if let range = body.range(of: fileName) ?? body.range(of: name) {
            return body.distance(from: body.startIndex, to: range.lowerBound)
        }
        return Int.max
    }

    private static func makeBatchDirectory(
        for urls: [URL],
        under root: URL,
        fileManager: FileManager
    ) -> URL {
        let readyPrefix = urls.lazy.compactMap { url -> String? in
            let components = url.pathComponents
            guard let readyIndex = components.lastIndex(of: "Ready"),
                  components.indices.contains(readyIndex + 1) else { return nil }
            let raw = components[readyIndex + 1].replacingOccurrences(of: "-", with: "")
            return raw.isEmpty ? nil : String(raw.prefix(8))
        }.first ?? "batch"
        let unique = String(UUID().uuidString.replacingOccurrences(of: "-", with: "").prefix(6))
        let directory = root.appendingPathComponent("\(readyPrefix)-\(unique)", isDirectory: true)
        try? fileManager.createDirectory(at: directory, withIntermediateDirectories: true)
        return directory
    }

    private static func pruneStaleExtractions(in root: URL, fileManager: FileManager) {
        guard let children = try? fileManager.contentsOfDirectory(
            at: root,
            includingPropertiesForKeys: [.contentModificationDateKey],
            options: [.skipsHiddenFiles]
        ) else { return }
        let cutoff = Date().addingTimeInterval(-staleAge)
        for child in children {
            let modified = (try? child.resourceValues(forKeys: [.contentModificationDateKey]))?
                .contentModificationDate ?? .distantPast
            if modified < cutoff {
                try? fileManager.removeItem(at: child)
            }
        }
    }
}
