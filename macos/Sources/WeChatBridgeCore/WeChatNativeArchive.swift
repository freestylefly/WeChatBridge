import Darwin
import Foundation
import zlib

/// Reads the original ZIP in memory, without extracting paths or launching a
/// helper. WeChat currently writes ordinary UTF-8, deflated ZIP entries. ZIP64,
/// encryption and unknown compression methods fail closed.
public enum WeChatNativeArchive {
    public struct Transcript: Sendable {
        public let path: String
        public let body: String
        public let records: [WeChatTranscriptRecord]?
        public let missingAttachments: [String]
        public var start: Date? { records?.map(\.date).min() }
        public var end: Date? { records?.map(\.date).max() }

        public init(
            path: String,
            body: String,
            records: [WeChatTranscriptRecord]?,
            missingAttachments: [String] = []
        ) {
            self.path = path
            self.body = body
            self.records = records
            self.missingAttachments = missingAttachments
        }
    }

    private static let fileTagRegex = try! NSRegularExpression(
        pattern: #"(?i)\[(?:文件|file)\]\s*([^\r\n]+?\.[A-Za-z0-9]{1,10})(?=$|[\s,，。;；\)）\]】"'`])"#
    )
    private static let xmlTitleRegex = try! NSRegularExpression(
        pattern: #"(?is)<title>\s*(?:<!\[CDATA\[)?\s*([^<\r\n]+?)\s*(?:\]\]>)?\s*</title>"#
    )
    private static let inlineDocumentRegex = try! NSRegularExpression(
        pattern: #"(?i)(?:^|[\s:：,，;；(（\[【])((?:[A-Za-z0-9_\-\.]+/)?[^\s/\\:*?"<>|\r\n]+?\.(?:pdf|docx?|xlsx?|pptx?|zip|rar|7z|csv|pages|numbers|key|epub))(?=$|[\s,，。;；)）\]】"'`])"#
    )
    private static let documentExtensions: Set<String> = [
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
        "zip", "rar", "7z", "csv", "pages", "numbers", "key", "epub", "txt", "md",
    ]

    /// Extracts file/PDF attachment names mentioned in a WeChat transcript
    /// (`[文件] xxx.pdf`, `<title>xxx.pdf</title>`, or inline document paths),
    /// deduplicated in first-seen order.
    public static func referencedFileAttachments(in text: String) -> [String] {
        let normalized = text.replacingOccurrences(of: "\r\n", with: "\n")
        let fullRange = NSRange(normalized.startIndex..<normalized.endIndex, in: normalized)
        var hits: [(location: Int, name: String)] = []

        func record(_ raw: String, at location: Int) {
            let trimmed = raw
                .trimmingCharacters(in: .whitespacesAndNewlines)
                .precomposedStringWithCanonicalMapping
            guard !trimmed.isEmpty else { return }
            let basename = (trimmed as NSString).lastPathComponent
                .trimmingCharacters(in: .whitespacesAndNewlines)
            guard !basename.isEmpty, !(basename as NSString).pathExtension.isEmpty else { return }
            hits.append((location, basename))
        }

        for match in fileTagRegex.matches(in: normalized, range: fullRange) {
            guard let range = Range(match.range(at: 1), in: normalized) else { continue }
            record(String(normalized[range]), at: match.range.location)
        }

        for match in xmlTitleRegex.matches(in: normalized, range: fullRange) {
            guard let range = Range(match.range(at: 1), in: normalized) else { continue }
            let candidate = String(normalized[range]).trimmingCharacters(in: .whitespacesAndNewlines)
            let ext = (candidate as NSString).pathExtension.lowercased()
            if documentExtensions.contains(ext) {
                record(candidate, at: match.range.location)
            }
        }

        var lineOffset = 0
        for line in normalized.components(separatedBy: "\n") {
            let lineUTF16Count = (line as NSString).length
            let loweredLine = line.lowercased()
            if !loweredLine.contains("http://") && !loweredLine.contains("https://") && !loweredLine.contains("www.") {
                let lineRange = NSRange(line.startIndex..<line.endIndex, in: line)
                for match in inlineDocumentRegex.matches(in: line, range: lineRange) {
                    guard let range = Range(match.range(at: 1), in: line) else { continue }
                    record(String(line[range]), at: lineOffset + match.range.location)
                }
            }
            lineOffset += lineUTF16Count + 1
        }

        var seen = Set<String>()
        var result: [String] = []
        for hit in hits.sorted(by: { $0.location < $1.location }) {
            let key = hit.name.lowercased()
            if seen.insert(key).inserted {
                result.append(hit.name)
            }
        }

        return result
    }

    /// Returns file/PDF attachments referenced in `text` that are not present
    /// among `archiveEntryNames`.
    public static func missingAttachments(
        in text: String,
        archiveEntryNames: [String]
    ) -> [String] {
        let referenced = referencedFileAttachments(in: text)
        guard !referenced.isEmpty else { return [] }

        var available = Set<String>()
        for entry in archiveEntryNames {
            let normalized = entry.precomposedStringWithCanonicalMapping.lowercased()
            available.insert(normalized)
            let basename = (entry as NSString).lastPathComponent
                .precomposedStringWithCanonicalMapping.lowercased()
            available.insert(basename)
            let sanitized = DisplayName.sanitize((entry as NSString).lastPathComponent)
                .precomposedStringWithCanonicalMapping.lowercased()
            available.insert(sanitized)
        }

        return referenced.filter { name in
            let lowered = name.precomposedStringWithCanonicalMapping.lowercased()
            let sanitized = DisplayName.sanitize(name).precomposedStringWithCanonicalMapping.lowercased()
            return !available.contains(lowered) && !available.contains(sanitized)
        }
    }

    /// Convenience helper for scanning a batch of archive URLs for missing
    /// file/PDF attachments, deduplicated in first-seen order.
    public static func missingAttachments(in urls: [URL]) -> [String] {
        var seen = Set<String>()
        var missing: [String] = []
        for url in urls where url.pathExtension.lowercased() == "zip" {
            guard let data = try? Data(contentsOf: url, options: .mappedIfSafe),
                  let transcript = try? transcript(data)
            else { continue }
            for name in transcript.missingAttachments {
                let key = name.precomposedStringWithCanonicalMapping.lowercased()
                if seen.insert(key).inserted {
                    missing.append(name)
                }
            }
        }
        return missing
    }

    /// Metadata is optional. A new text format can still be named and merged,
    /// and its original bytes remain available alongside the combined text.
    public static func transcript(_ data: Data, checkCancellation: () throws -> Void = {}) throws -> Transcript? {
        let entries = try directory(data)
        let presentFiles = entries
            .filter { !$0.name.hasSuffix("/") && $0.expanded > 0 }
            .map(\.name)

        var candidates: [Transcript] = []
        for entry in entries where entry.name.lowercased().hasSuffix(".txt") && entry.expanded <= 16_777_216 {
            try checkCancellation()
            let body = try read(entry, from: data, collect: true, checkCancellation: checkCancellation)
            guard let text = String(data: body, encoding: .utf8) else { continue }
            let records = try? WeChatTranscriptRecord.parse(text)
            let otherEntries = presentFiles.filter { $0 != entry.name }
            let missing = missingAttachments(in: text, archiveEntryNames: otherEntries)
            candidates.append(Transcript(
                path: entry.name,
                body: text,
                records: records,
                missingAttachments: missing
            ))
        }
        if let native = candidates.first(where: { ($0.path as NSString).lastPathComponent == "聊天记录.txt" }) { return native }
        return candidates.max { ($0.records?.count ?? 0) < ($1.records?.count ?? 0) }
    }

    /// Only called for the optional merge. The destination is an empty, private
    /// staging directory, and each entry is streamed with its size/CRC checked.
    /// No ZIP path or symlink is passed to an external extraction tool.
    public static func extract(_ data: Data, to destination: URL, checkCancellation: () throws -> Void = {}) throws -> [String] {
        let entries = try directory(data)
        guard try FileManager.default.contentsOfDirectory(atPath: destination.path).isEmpty else { throw WeChatReadError.invalidTranscript }
        var seen: [String: String] = [:]
        for entry in entries {
            try checkCancellation()
            let path = entry.name.hasSuffix("/") ? String(entry.name.dropLast()) : entry.name
            let parts = path.split(separator: "/", omittingEmptySubsequences: false)
            guard !parts.isEmpty, parts.allSatisfy({ !$0.isEmpty && $0 != "." && $0 != ".." }),
                  !path.contains("\\"), !path.contains(":"),
                  !path.unicodeScalars.contains(where: { $0.properties.generalCategory == .control }),
                  entry.fileType == 0 || entry.fileType == (entry.name.hasSuffix("/") ? 0o040000 : 0o100000) else {
                throw WeChatReadError.invalidTranscript
            }
            // Catch case/normalization aliases in parent directories too.
            for end in 1...parts.count {
                let prefix = parts.prefix(end).joined(separator: "/")
                let key = prefix.precomposedStringWithCanonicalMapping.lowercased()
                if let prior = seen[key], !prior.utf8.elementsEqual(prefix.utf8) { throw WeChatReadError.invalidTranscript }
                seen[key] = prefix
            }
        }
        for entry in entries {
            try checkCancellation()
            let output = destination.appendingPathComponent(entry.name)
            if entry.name.hasSuffix("/") {
                guard entry.expanded == 0 else { throw WeChatReadError.invalidTranscript }
                try FileManager.default.createDirectory(at: output, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
            } else {
                try FileManager.default.createDirectory(at: output.deletingLastPathComponent(), withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
                let descriptor = output.withUnsafeFileSystemRepresentation { Darwin.open($0!, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0o600) }
                guard descriptor >= 0 else { throw WeChatReadError.invalidTranscript }
                let file = FileHandle(fileDescriptor: descriptor, closeOnDealloc: true)
                defer { try? file.close() }
                _ = try read(entry, from: data, collect: false, checkCancellation: checkCancellation) { try file.write(contentsOf: $0) }
                try file.close()
            }
        }
        return entries.filter { !$0.name.hasSuffix("/") }.map(\.name)
    }

    /// Checks the complete ZIP and estimates its message count when a native
    /// TXT is recognizable. Bodies, card types, dates and the selected count
    /// do not decide whether the original archive can be delivered.
    ///
    /// A future TXT format (or an attachment-only archive) has no estimate;
    /// callers can report the number selected in WeChat instead. Multiple
    /// recognizable TXT files use the largest count rather than summing
    /// attached or duplicate transcripts.
    public static func messageCount(_ data: Data, checkCancellation: () throws -> Void = {}) throws -> Int? {
        try checkCancellation()
        let entries = try directory(data)
        guard entries.contains(where: { !$0.name.hasSuffix("/") && $0.expanded > 0 }) else { throw WeChatReadError.invalidTranscript }
        var count: Int?
        for entry in entries where !entry.name.hasSuffix("/") {
            try checkCancellation()
            // Large TXT files still receive the same streaming CRC check.
            // Estimating a count must not require collecting them in memory.
            let isText = entry.name.lowercased().hasSuffix(".txt") && entry.expanded <= 16_777_216
            let body = try read(entry, from: data, collect: isText, checkCancellation: checkCancellation)
            guard isText, let text = String(data: body, encoding: .utf8), let records = try? WeChatTranscriptRecord.parse(text) else { continue }
            count = max(count ?? 0, records.count)
        }
        try checkCancellation()
        return count
    }

    #if os(macOS)
    /// Inspect a small root file in a ZIP that may still be growing. Read bounded
    /// windows instead of mapping the writer's file or loading the attachments.
    package static func rootFile(named name: String, in file: FileHandle, limit: Int) throws -> Data? {
        guard (1...16_777_216).contains(limit) else { throw WeChatReadError.invalidTranscript }
        let size = Int(try file.seekToEnd())
        func bytes(at offset: Int, count: Int) throws -> Data {
            guard offset >= 0, count > 0, offset <= size - count else { throw WeChatReadError.invalidTranscript }
            try file.seek(toOffset: UInt64(offset))
            guard let data = try file.read(upToCount: count), data.count == count else { throw WeChatReadError.invalidTranscript }
            return data
        }

        // The end record is 22 bytes plus an optional 16-bit comment.
        var tail = try bytes(at: size - 22, count: 22)
        if try number(tail, 0, 4) != 0x06054b50 || number(tail, 20, 2) != 0 {
            let length = min(size, 65_557)
            tail = try bytes(at: size - length, count: length)
        }
        let end = try endRecord(tail)
        let directorySize = try number(tail, end + 12, 4)
        guard directorySize <= 4 * 1024 * 1024 else { throw WeChatReadError.invalidTranscript }
        let offset = size - tail.count + end - directorySize
        let index = try bytes(at: offset, count: size - offset)
        let entries = try directory(index, baseOffset: offset)
        guard !name.contains("/"), let entry = entries.first(where: { $0.name == name }),
              entry.fileType == 0 || entry.fileType == 0o100000,
              entry.expanded <= limit, entry.compressed <= limit + 1024 else { return nil }

        let header = try bytes(at: entry.offset, count: 30)
        let nameLength = try number(header, 26, 2)
        let length = try 30 + nameLength + number(header, 28, 2) + entry.compressed
        guard nameLength == name.utf8.count, entry.offset + length <= offset,
              try number(header, 6, 2) & 1 == 0 else { throw WeChatReadError.invalidTranscript }
        let local = try bytes(at: entry.offset, count: length)
        guard local[30..<30 + nameLength].elementsEqual(name.utf8) else { throw WeChatReadError.invalidTranscript }
        return try read(entry, from: local, baseOffset: entry.offset, collect: true, checkCancellation: {})
    }
    #endif

    private struct Entry {
        let name: String
        let method: Int
        let crc: UInt32
        let compressed: Int
        let expanded: Int
        let offset: Int
        let fileType: Int
    }
    private static func number(_ data: Data, _ offset: Int, _ bytes: Int) throws -> Int {
        guard offset >= 0, offset <= data.count - bytes else { throw WeChatReadError.invalidTranscript }
        return (0..<bytes).reduce(0) { $0 | (Int(data[offset + $1]) << ($1 * 8)) }
    }
    private static func endRecord(_ data: Data) throws -> Int {
        guard data.count >= 22 else { throw WeChatReadError.invalidTranscript }
        let lowerBound = max(0, data.count - 65_557)
        let end = try stride(from: data.count - 22, through: lowerBound, by: -1).first { offset -> Bool in
            guard data[offset] == 0x50 else { return false }
            guard try number(data, offset, 4) == 0x06054b50 else { return false }
            let commentLength = try number(data, offset + 20, 2)
            return offset + 22 + commentLength == data.count
        }
        guard let end, try number(data, end + 4, 2) == 0, try number(data, end + 6, 2) == 0 else { throw WeChatReadError.invalidTranscript }
        return end
    }
    private static func directory(_ data: Data, baseOffset: Int = 0) throws -> [Entry] {
        let end = try endRecord(data)
        let count = try number(data, end + 10, 2)
        let size = try number(data, end + 12, 4)
        let start = try number(data, end + 16, 4)
        // ZIP offsets refer to the whole archive, even when data contains
        // just the central directory or a single local entry.
        var cursor = start - baseOffset
        guard (1...1000).contains(count), try number(data, end + 8, 2) == count, cursor + size == end else { throw WeChatReadError.invalidTranscript }
        var entries: [Entry] = [], seen = Set<String>(), total = 0
        for _ in 0..<count {
            guard try number(data, cursor, 4) == 0x02014b50 else { throw WeChatReadError.invalidTranscript }
            let flags = try number(data, cursor + 8, 2), method = try number(data, cursor + 10, 2)
            let nameLength = try number(data, cursor + 28, 2), extra = try number(data, cursor + 30, 2), comment = try number(data, cursor + 32, 2)
            guard flags & 1 == 0, [0, 8].contains(method), try number(data, cursor + 34, 2) == 0,
                  cursor + 46 + nameLength + extra + comment <= end else { throw WeChatReadError.invalidTranscript }
            let rawName = data.subdata(in: cursor + 46..<cursor + 46 + nameLength)
            guard let name = String(data: rawName, encoding: .utf8), !name.isEmpty, seen.insert(name).inserted else { throw WeChatReadError.invalidTranscript }
            let entry = Entry(name: name, method: method, crc: UInt32(try number(data, cursor + 16, 4)),
                              compressed: try number(data, cursor + 20, 4), expanded: try number(data, cursor + 24, 4), offset: try number(data, cursor + 42, 4),
                              fileType: try (number(data, cursor + 38, 4) >> 16) & 0o170000)
            total += entry.expanded
            guard total <= 1_073_741_824, entry.offset < start else { throw WeChatReadError.invalidTranscript }
            entries.append(entry)
            cursor += 46 + nameLength + extra + comment
        }
        guard cursor == end else { throw WeChatReadError.invalidTranscript }
        return entries
    }
    private static func read(_ entry: Entry, from data: Data, baseOffset: Int = 0, collect: Bool, checkCancellation: () throws -> Void, write: ((Data) throws -> Void)? = nil) throws -> Data {
        let offset = entry.offset - baseOffset
        guard !collect || entry.expanded <= 16_777_216,
              try number(data, offset, 4) == 0x04034b50,
              try number(data, offset + 8, 2) == entry.method else { throw WeChatReadError.invalidTranscript }
        let start = try offset + 30 + number(data, offset + 26, 2) + number(data, offset + 28, 2)
        guard start <= data.count, entry.compressed <= data.count - start else { throw WeChatReadError.invalidTranscript }
        var result = Data(), crc = crc32(0, nil, 0), expanded = 0
        if collect { result.reserveCapacity(entry.expanded) }
        try data.withUnsafeBytes { (input: UnsafeRawBufferPointer) in
            let source = input.bindMemory(to: Bytef.self).baseAddress!.advanced(by: start)
            if entry.method == 0 {
                guard entry.expanded == entry.compressed else { throw WeChatReadError.invalidTranscript }
                for offset in stride(from: 0, to: entry.compressed, by: 65_536) {
                    try checkCancellation()
                    let count = min(65_536, entry.compressed - offset)
                    crc = crc32(crc, source.advanced(by: offset), uInt(count))
                    if collect { result.append(source.advanced(by: offset), count: count) }
                    if let write { try write(Data(bytes: source.advanced(by: offset), count: count)) }
                }
                expanded = entry.compressed
            } else {
                var stream = z_stream()
                guard inflateInit2_(&stream, -MAX_WBITS, ZLIB_VERSION, Int32(MemoryLayout<z_stream>.size)) == Z_OK else { throw WeChatReadError.invalidTranscript }
                defer { inflateEnd(&stream) }
                stream.next_in = UnsafeMutablePointer(mutating: source)
                stream.avail_in = uInt(entry.compressed)
                var buffer = [UInt8](repeating: 0, count: min(65_536, entry.expanded + 1))
                var status: Int32 = Z_OK
                repeat {
                    try checkCancellation()
                    let produced: Int = try buffer.withUnsafeMutableBufferPointer { output in
                        stream.next_out = output.baseAddress!
                        stream.avail_out = uInt(output.count)
                        status = inflate(&stream, Z_NO_FLUSH)
                        let count = output.count - Int(stream.avail_out)
                        guard count <= entry.expanded - expanded else { throw WeChatReadError.invalidTranscript }
                        crc = crc32(crc, output.baseAddress!, uInt(count))
                        if collect { result.append(output.baseAddress!, count: count) }
                        if let write, count > 0 { try write(Data(bytes: output.baseAddress!, count: count)) }
                        return count
                    }
                    expanded += produced
                    guard status == Z_OK || status == Z_STREAM_END,
                          produced > 0 || status == Z_STREAM_END else { throw WeChatReadError.invalidTranscript }
                } while status != Z_STREAM_END
                guard stream.avail_in == 0 else { throw WeChatReadError.invalidTranscript }
            }
        }
        guard expanded == entry.expanded, UInt32(crc) == entry.crc else { throw WeChatReadError.invalidTranscript }
        return result
    }
}
