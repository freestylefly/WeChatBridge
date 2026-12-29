import Foundation

/// Turns an `NSItemProvider.suggestedName` into something safe to write to disk.
///
/// A suggested name is host-supplied text, not a path: it may contain
/// separators, be empty, be `..`, or be long enough to exceed the 255-byte
/// filename limit. Storage safety does not depend on this — every file lands in
/// its own UUID directory — but the sanitised name is what the user sees and
/// what the receiving app gets on drop, so it still has to be well formed.
public enum DisplayName {
    public static let fallbackBaseName = "共享文件"

    /// APFS allows almost anything except NUL and `/`, but Finder renders a
    /// stored `:` as `/`, which makes a name look like a path it is not.
    private static let forbidden = CharacterSet(charactersIn: "/:\0")
    private static let invisibleScalars: Set<UInt32> = [
        0x00AD, // soft hyphen
        0x200B, // zero width space
        0x200C, // zero width non-joiner
        0x200D, // zero width joiner
        0x2060, // word joiner
        0xFEFF, // BOM / zero width no-break space
    ]

    public static func sanitize(_ raw: String?, fallbackExtension: String? = nil) -> String {
        var name = ((raw as NSString?)?.lastPathComponent ?? "")
            .precomposedStringWithCanonicalMapping
        name = String(name.unicodeScalars.compactMap { scalar -> Character? in
            if invisibleScalars.contains(scalar.value) { return nil }
            if forbidden.contains(scalar) { return "-" }
            // Control characters (including newlines a host might smuggle in)
            // have no place in a filename shown in a list.
            if scalar.properties.generalCategory == .control { return " " }
            return Character(scalar)
        })
        name = name.trimmingCharacters(in: .whitespacesAndNewlines)

        // "." and ".." are directory entries, and a leading dot hides the file
        // from Finder — none of which the sharer asked for.
        if name.isEmpty || name == "." || name == ".." || name.hasPrefix(".") {
            name = fallbackBaseName + name
        }

        if (name as NSString).pathExtension.isEmpty,
           let fallbackExtension, !fallbackExtension.isEmpty {
            name = "\(name).\(fallbackExtension)"
        }
        return truncate(name)
    }

    /// A subfolder path, each component sanitized as a name and rejoined with
    /// "/" so a multi-level value such as 「参考/微信流」 keeps its hierarchy.
    /// Empty input or input with no usable components yields "".
    public static func subfolderPath(_ raw: String?) -> String {
        let components = (raw ?? "")
            .split(separator: "/", omittingEmptySubsequences: true)
            .map { sanitize(String($0)) }
            .filter { !$0.isEmpty }
        return components.joined(separator: "/")
    }

    private static let genericArchiveStems: Set<String> = [
        "zip归档",
        "zip archive",
        "archive",
        "聊天记录",
    ]

    /// Whether `originalName` is one of WeChat's generic archive names
    /// (`Zip归档.zip`, `Zip Archive.zip`, `Archive.zip`, `聊天记录.zip`).
    public static func isGenericArchiveName(_ originalName: String) -> Bool {
        let sanitizedOriginal = sanitize(originalName)
        guard (sanitizedOriginal as NSString).pathExtension.lowercased() == "zip" else {
            return false
        }
        let stem = (sanitizedOriginal as NSString).deletingPathExtension
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
        return genericArchiveStems.contains(stem)
    }

    /// Replaces WeChat's generic archive filename (`Zip归档.zip`, `Zip Archive.zip`,
    /// etc.) with `<chatName>.zip` when a non-empty chat name is known; keeps
    /// specific user-named files untouched.
    public static func archiveName(for originalName: String, chatName: String?) -> String {
        let sanitizedOriginal = sanitize(originalName)
        guard isGenericArchiveName(sanitizedOriginal),
              let rawChat = chatName
        else {
            return sanitizedOriginal
        }
        let canonical = GroupName.canonicalize(rawChat)
        guard !canonical.isEmpty else { return sanitizedOriginal }
        return sanitize(canonical, fallbackExtension: "zip")
    }

    /// Keeps the extension attached: a 260-character Chinese name truncated
    /// naively becomes an extensionless file that no app knows how to open.
    static func truncate(_ name: String, limit: Int = 200) -> String {
        guard name.utf8.count > limit else { return name }
        let ext = (name as NSString).pathExtension
        let suffix = ext.isEmpty ? "" : ".\(ext)"
        var base = (name as NSString).deletingPathExtension
        let budget = max(1, limit - suffix.utf8.count)
        while base.utf8.count > budget, !base.isEmpty {
            base.removeLast()
        }
        if base.isEmpty { base = fallbackBaseName }
        return base + suffix
    }
}
