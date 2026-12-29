import Foundation

/// Exposes generic WeChat archives (`Zip归档.zip`, `Zip Archive.zip`, etc.)
/// under `<chatName>.zip` inside a temporary directory without mutating inbox
/// originals, so receiving apps and clipboard pastes see the conversation name.
public enum NamedArchiveAlias {
    public static var defaultRoot: URL {
        FileManager.default.temporaryDirectory
            .appendingPathComponent("WeChatBridge-Named", isDirectory: true)
    }

    public static func aliases(
        for urls: [URL],
        chatName: String?,
        root: URL = defaultRoot,
        fileManager: FileManager = .default
    ) -> [URL] {
        aliases(
            for: urls,
            chatNameForURL: { _ in chatName },
            root: root,
            fileManager: fileManager
        )
    }

    public static func aliases(
        for urls: [URL],
        chatNameForURL: (URL) -> String?,
        root: URL = defaultRoot,
        fileManager: FileManager = .default
    ) -> [URL] {
        var ensuredRoot = false
        return urls.enumerated().map { index, url in
            guard let rawChatName = chatNameForURL(url) else { return url }
            let targetName = DisplayName.archiveName(for: url.lastPathComponent, chatName: rawChatName)
            guard targetName != url.lastPathComponent else { return url }

            if !ensuredRoot {
                try? fileManager.createDirectory(at: root, withIntermediateDirectories: true)
                ensuredRoot = true
            }

            let components = url.pathComponents
            let readyIndex = components.lastIndex(of: "Ready")
            let batchID = readyIndex.flatMap { i in
                components.indices.contains(i + 1) ? components[i + 1] : nil
            } ?? UUID().uuidString
            let shortID = String(batchID.replacingOccurrences(of: "-", with: "").prefix(8))
            let bucket = root.appendingPathComponent("\(shortID)-\(index)", isDirectory: true)
            let alias = bucket.appendingPathComponent(targetName, isDirectory: false)
            do {
                try fileManager.createDirectory(at: bucket, withIntermediateDirectories: true)
                if fileManager.fileExists(atPath: alias.path) {
                    try fileManager.removeItem(at: alias)
                }
                do {
                    try fileManager.linkItem(at: url, to: alias)
                } catch {
                    try fileManager.copyItem(at: url, to: alias)
                }
                return alias
            } catch {
                return url
            }
        }
    }
}
