import AppKit
import CryptoKit
import Security
import Foundation
import WeChatBridgeCore

/// JSON manifest hosted on Tencent cnb.cool Release (primary) and GitHub Releases (fallback).
struct ReleaseManifest: Codable, Equatable {
    let version: String
    let build: Int?
    let platform: String?
    let tag: String?
    let publishedAt: String?
    let notes: String?
    let fileName: String
    let size: Int64?
    let sha256: String
    let downloadUrl: String
    let fallbackUrls: [String]?
    let lanzouUrl: String?
    let lanzouPassword: String?
}

/// Multi-channel self-updater for macOS:
/// 1. Primary: Tencent cnb.cool Release (`macos-latest.json` + universal `.zip` + SHA-256)
/// 2. Fallback 1: GitHub Releases (`macos-latest.json` + universal `.zip` + SHA-256)
/// 3. Fallback 2: 蓝奏云 folder checker (`LanzouUpdateChecker`)
///
/// When a release comes from a JSON manifest with a verified SHA-256, `install(_:)`
/// downloads the ZIP in-app with live progress, verifies SHA-256, unpacks and validates
/// the bundle identifier, then atomically swaps the running `.app` and relaunches.
@MainActor
final class ReleaseUpdateService: ObservableObject {
    nonisolated static let defaultCNBRepo = "xiangming-ai/WeChatBridge"
    nonisolated static let defaultGitHubRepo = "freestylefly/WeChatBridge"
    nonisolated static let manifestFileName = "macos-latest.json"

    enum Channel: Equatable {
        case cnb
        case github
        case lanzou

        var displayName: String {
            switch self {
            case .cnb: L10n.text("国内高速通道 (cnb.cool)")
            case .github: L10n.text("GitHub Releases")
            case .lanzou: L10n.text("蓝奏云")
            }
        }
    }

    struct UpdateRelease: Equatable {
        let fileName: String
        let version: [Int]
        let build: Int
        let sizeText: String
        let notes: String?
        let channel: Channel
        let downloadURLs: [URL]
        let sha256: String?
        let pageURL: URL
        let lanzouPassword: String?

        var versionLabel: String { version.map(String.init).joined(separator: ".") }
        var supportsInAppInstall: Bool { !downloadURLs.isEmpty && !(sha256 ?? "").isEmpty }
    }

    enum State: Equatable {
        case idle
        case checking
        case upToDate
        case updateAvailable(UpdateRelease)
        case downloading(UpdateRelease, progress: Double)
        case installing(UpdateRelease)
        case readyInFinder(UpdateRelease, URL)
        case failed(String)
    }

    enum UpdateError: LocalizedError {
        case badResponse(Int)
        case invalidManifest
        case noDownloadURL
        case sha256Mismatch(expected: String, actual: String)
        case extractFailed
        case invalidBundle(String)
        case installFailed(String)

        var errorDescription: String? {
            switch self {
            case .badResponse(let code):
                L10n.format("更新服务器返回 HTTP %d", code)
            case .invalidManifest:
                L10n.text("无法解析更新清单")
            case .noDownloadURL:
                L10n.text("更新清单缺少有效的下载地址")
            case .sha256Mismatch:
                L10n.text("安装包 SHA-256 校验未通过，已自动中止安装。")
            case .extractFailed:
                L10n.text("无法解压更新包，请重试或手动下载。")
            case .invalidBundle(let detail):
                L10n.format("更新包结构无效：%@", detail)
            case .installFailed(let detail):
                L10n.format("安装更新失败：%@", detail)
            }
        }
    }

    @Published private(set) var state: State = .idle

    var isBusy: Bool {
        switch state {
        case .checking, .downloading, .installing: true
        default: false
        }
    }

    var availableUpdate: UpdateRelease? {
        switch state {
        case .updateAvailable(let release),
             .downloading(let release, _),
             .installing(let release),
             .readyInFinder(let release, _):
            return release
        default:
            return nil
        }
    }

    typealias DataFetcher = @Sendable (URL) async throws -> (Data, URLResponse)
    typealias FileDownloader = @Sendable (URL, @escaping @Sendable (Double) -> Void) async throws -> URL
    typealias BundleInstaller = @MainActor (URL, UpdateRelease) throws -> InstallOutcome

    enum InstallOutcome: Equatable {
        case relaunching
        case revealedInFinder(URL)
    }

    private let manifestFeeds: [(Channel, URL)]
    private let lanzou: LanzouUpdateChecker
    private let currentVersion: [Int]
    private let currentBuild: Int
    private let fetchData: DataFetcher
    private let downloadFile: FileDownloader
    private let installExtractedApp: BundleInstaller
    private let expectedBundleID: String
    private var installTask: Task<Void, Never>?

    init(
        bundle: Bundle = .main,
        manifestFeeds: [(Channel, URL)]? = nil,
        lanzou: LanzouUpdateChecker? = nil,
        session: URLSession = .shared,
        currentVersion: [Int] = AppVersion.components,
        currentBuild: Int = AppVersion.buildNumber,
        fetchData: DataFetcher? = nil,
        downloadFile: FileDownloader? = nil,
        installExtractedApp: BundleInstaller? = nil
    ) {
        self.manifestFeeds = manifestFeeds ?? Self.defaultFeeds(bundle: bundle)
        self.lanzou = lanzou ?? LanzouUpdateChecker(
            session: session,
            currentVersion: currentVersion,
            currentBuild: currentBuild
        )
        self.currentVersion = currentVersion
        self.currentBuild = currentBuild
        let bundleID = bundle.bundleIdentifier
        self.expectedBundleID = (bundleID?.hasPrefix("com.xiangming.") == true ? bundleID : nil)
            ?? "com.xiangming.wechatbridge"

        self.fetchData = fetchData ?? { url in
            var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 12)
            req.setValue("WeChatBridge-macOS/\(AppVersion.short)", forHTTPHeaderField: "User-Agent")
            return try await session.data(for: req)
        }

        self.downloadFile = downloadFile ?? { url, onProgress in
            try await Self.streamDownload(url: url, session: session, onProgress: onProgress)
        }

        self.installExtractedApp = installExtractedApp ?? { extractedApp, release in
            try Self.defaultInstallApp(extractedApp: extractedApp, release: release, runningBundleURL: bundle.bundleURL)
        }
    }

    static func defaultFeeds(bundle: Bundle = .main) -> [(Channel, URL)] {
        var feeds: [(Channel, URL)] = []
        if let custom = (bundle.object(forInfoDictionaryKey: "WBUpdateFeedURL") as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines),
           !custom.isEmpty,
           let url = URL(string: custom) {
            feeds.append((.cnb, url))
        } else {
            let repo = ((bundle.object(forInfoDictionaryKey: "WBUpdateCNBRepo") as? String)?
                .trimmingCharacters(in: .whitespacesAndNewlines))
                .flatMap { $0.isEmpty ? nil : $0 }
                ?? defaultCNBRepo
            if let cnbURL = URL(string: "https://cnb.cool/\(repo)/-/releases/latest/download/\(manifestFileName)") {
                feeds.append((.cnb, cnbURL))
            }
        }
        if let ghURL = URL(string: "https://github.com/\(defaultGitHubRepo)/releases/latest/download/\(manifestFileName)") {
            feeds.append((.github, ghURL))
        }
        return feeds
    }

    func check() async {
        guard !isBusy else { return }
        state = .checking

        var lastError: String?
        for (channel, feedURL) in manifestFeeds {
            do {
                let manifest = try await fetchManifest(from: feedURL)
                let release = try Self.makeRelease(from: manifest, channel: channel)
                if Self.isNewer(release.version, release.build, than: currentVersion, currentBuild) {
                    state = .updateAvailable(release)
                } else {
                    state = .upToDate
                }
                return
            } catch {
                lastError = error.localizedDescription
            }
        }

        // All JSON feeds unreachable — fall back seamlessly to 蓝奏云 folder checker.
        await lanzou.check()
        switch lanzou.state {
        case .updateAvailable(let lz):
            state = .updateAvailable(UpdateRelease(
                fileName: lz.fileName,
                version: lz.version,
                build: lz.build,
                sizeText: lz.size,
                notes: nil,
                channel: .lanzou,
                downloadURLs: [],
                sha256: nil,
                pageURL: lz.pageURL,
                lanzouPassword: LanzouUpdateChecker.sharePassword
            ))
        case .upToDate:
            state = .upToDate
        case .failed(let lzError):
            state = .failed(lastError ?? lzError)
        default:
            state = .failed(lastError ?? L10n.text("无法连接到更新服务器"))
        }
    }

    func startInstall(_ release: UpdateRelease) {
        guard release.supportsInAppInstall else {
            AppLinks.open(release.pageURL.absoluteString)
            return
        }
        guard !isBusy else { return }
        state = .downloading(release, progress: 0)
        installTask = Task { [weak self] in
            await self?.performInstall(release)
        }
    }

    func cancelInstall() {
        guard case .downloading = state else { return }
        installTask?.cancel()
        installTask = nil
        if case .downloading(let release, _) = state {
            state = .updateAvailable(release)
        }
    }

    private func performInstall(_ release: UpdateRelease) async {
        var downloadedZip: URL?
        var lastError: Error?

        for url in release.downloadURLs {
            if Task.isCancelled { return }
            do {
                let fileURL = try await downloadFile(url) { [weak self] fraction in
                    Task { @MainActor [weak self] in
                        guard let self, case .downloading(let current, _) = self.state, current == release else { return }
                        self.state = .downloading(release, progress: min(max(fraction, 0), 1))
                    }
                }
                downloadedZip = fileURL
                break
            } catch {
                lastError = error
            }
        }

        guard !Task.isCancelled else {
            if let downloadedZip { try? FileManager.default.removeItem(at: downloadedZip) }
            return
        }

        guard let zipURL = downloadedZip else {
            state = .failed(lastError?.localizedDescription ?? UpdateError.noDownloadURL.localizedDescription)
            return
        }

        state = .installing(release)
        let workDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("WeChatBridge-Update-\(UUID().uuidString)", isDirectory: true)
        do {
            let actualHash = try Self.sha256Hex(of: zipURL)
            let expectedHash = (release.sha256 ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            guard !expectedHash.isEmpty, actualHash == expectedHash else {
                try? FileManager.default.removeItem(at: zipURL)
                throw UpdateError.sha256Mismatch(expected: expectedHash, actual: actualHash)
            }

            try FileManager.default.createDirectory(at: workDir, withIntermediateDirectories: true)
            let extractedApp = try await Task.detached(priority: .userInitiated) {
                try Self.extractAndValidateApp(
                    zipURL: zipURL,
                    into: workDir,
                    expectedBundleID: self.expectedBundleID
                )
            }.value

            try? FileManager.default.removeItem(at: zipURL)
            let outcome = try installExtractedApp(extractedApp, release)
            switch outcome {
            case .relaunching:
                // Detached updater script waits for us to terminate, swaps .app, and relaunches.
                NSApp.terminate(nil)
            case .revealedInFinder(let destination):
                try? FileManager.default.removeItem(at: workDir)
                state = .readyInFinder(release, destination)
            }
        } catch {
            try? FileManager.default.removeItem(at: zipURL)
            try? FileManager.default.removeItem(at: workDir)
            state = .failed(error.localizedDescription)
        }
    }

    // MARK: - Networking & Parsing

    private func fetchManifest(from url: URL) async throws -> ReleaseManifest {
        let (data, response) = try await fetchData(url)
        if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            throw UpdateError.badResponse(http.statusCode)
        }
        guard let manifest = try? JSONDecoder().decode(ReleaseManifest.self, from: data),
              !manifest.version.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !manifest.fileName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw UpdateError.invalidManifest
        }
        return manifest
    }

    static func makeRelease(from manifest: ReleaseManifest, channel: Channel) throws -> UpdateRelease {
        let components = parseVersion(manifest.version)
        guard !components.isEmpty,
              manifest.platform?.lowercased() ?? "macos" == "macos",
              manifest.sha256.range(of: "^[0-9a-fA-F]{64}$", options: .regularExpression) != nil else { throw UpdateError.invalidManifest }

        var urls: [URL] = []
        if let primary = URL(string: manifest.downloadUrl), primary.scheme == "https", primary.host != nil {
            urls.append(primary)
        }
        for extra in manifest.fallbackUrls ?? [] {
            if let u = URL(string: extra), u.scheme == "https", u.host != nil, !urls.contains(u) {
                urls.append(u)
            }
        }
        guard let primaryURL = urls.first else { throw UpdateError.noDownloadURL }

        let pageURL = manifest.lanzouUrl.flatMap(URL.init(string:)).flatMap { $0.scheme == "https" ? $0 : nil } ?? primaryURL
        let sizeText = manifest.size.map {
            ByteCountFormatter.string(fromByteCount: $0, countStyle: .file)
        } ?? ""

        return UpdateRelease(
            fileName: manifest.fileName,
            version: components,
            build: manifest.build ?? 0,
            sizeText: sizeText,
            notes: manifest.notes?.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty,
            channel: channel,
            downloadURLs: urls,
            sha256: manifest.sha256.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
            pageURL: pageURL,
            lanzouPassword: manifest.lanzouPassword
        )
    }

    static func parseVersion(_ raw: String) -> [Int] {
        let cleaned = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: #"^[vV]"#, with: "", options: .regularExpression)
        let numericHead = cleaned.split(separator: "-", maxSplits: 1).first.map(String.init) ?? cleaned
        return numericHead.split(separator: ".").compactMap { Int($0) }
    }

    static func isNewer(
        _ lhsVersion: [Int], _ lhsBuild: Int,
        than rhsVersion: [Int], _ rhsBuild: Int
    ) -> Bool {
        for idx in 0..<max(lhsVersion.count, rhsVersion.count) {
            let l = idx < lhsVersion.count ? lhsVersion[idx] : 0
            let r = idx < rhsVersion.count ? rhsVersion[idx] : 0
            if l != r { return l > r }
        }
        return lhsBuild > rhsBuild
    }

    nonisolated static func sha256Hex(of fileURL: URL) throws -> String {
        let handle = try FileHandle(forReadingFrom: fileURL)
        defer { try? handle.close() }
        var hasher = SHA256()
        while true {
            let chunk = try handle.read(upToCount: 1024 * 1024) ?? Data()
            if chunk.isEmpty { break }
            hasher.update(data: chunk)
        }
        return hasher.finalize().map { String(format: "%02x", $0) }.joined()
    }

    nonisolated private static func streamDownload(
        url: URL,
        session: URLSession,
        onProgress: @escaping @Sendable (Double) -> Void
    ) async throws -> URL {
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 120)
        request.setValue("WeChatBridge-macOS", forHTTPHeaderField: "User-Agent")
        let (bytes, response) = try await session.bytes(for: request)
        if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            throw UpdateError.badResponse(http.statusCode)
        }
        let expected = response.expectedContentLength
        let tmp = FileManager.default.temporaryDirectory
            .appendingPathComponent("WeChatBridge-Download-\(UUID().uuidString).zip")
        FileManager.default.createFile(atPath: tmp.path, contents: nil)
        let handle = try FileHandle(forWritingTo: tmp)
        defer { try? handle.close() }

        var buffer = Data()
        buffer.reserveCapacity(128 * 1024)
        var received: Int64 = 0
        var lastReported: Double = -1

        do {
            for try await byte in bytes {
                try Task.checkCancellation()
                buffer.append(byte)
                received += 1
                if buffer.count >= 64 * 1024 {
                    try handle.write(contentsOf: buffer)
                    buffer.removeAll(keepingCapacity: true)
                    if expected > 0 {
                        let frac = Double(received) / Double(expected)
                        if frac - lastReported >= 0.01 {
                            lastReported = frac
                            onProgress(frac)
                        }
                    }
                }
            }
            if !buffer.isEmpty {
                try handle.write(contentsOf: buffer)
            }
            onProgress(1.0)
            return tmp
        } catch {
            try? FileManager.default.removeItem(at: tmp)
            throw error
        }
    }

    nonisolated static func extractAndValidateApp(
        zipURL: URL,
        into workDir: URL,
        expectedBundleID: String
    ) throws -> URL {
        let proc = Process()
        proc.executableURL = URL(fileURLWithPath: "/usr/bin/ditto")
        proc.arguments = ["-xk", zipURL.path, workDir.path]
        try proc.run()
        proc.waitUntilExit()
        guard proc.terminationStatus == 0 else {
            throw UpdateError.extractFailed
        }

        let fm = FileManager.default
        guard let enumerator = fm.enumerator(
            at: workDir,
            includingPropertiesForKeys: [.isDirectoryKey],
            options: [.skipsHiddenFiles]
        ) else {
            throw UpdateError.invalidBundle("empty archive")
        }

        var foundApp: URL?
        for case let candidate as URL in enumerator {
            if candidate.pathExtension == "app" {
                foundApp = candidate
                enumerator.skipDescendants()
                break
            }
        }
        guard let appURL = foundApp else {
            throw UpdateError.invalidBundle("missing .app bundle")
        }
        guard let bundle = Bundle(url: appURL),
              bundle.bundleIdentifier == expectedBundleID else {
            throw UpdateError.invalidBundle("unexpected bundle identifier")
        }
        return appURL
    }

    // Allow Developer ID renewal and migration from legacy builds of this app.
    nonisolated static func distributionRequirement() throws -> SecRequirement {
        let policy = """
        identifier "com.xiangming.wechatbridge" and anchor apple generic and
        certificate 1[field.1.2.840.113635.100.6.2.6] exists and
        certificate leaf[field.1.2.840.113635.100.6.1.13] exists and
        certificate leaf[subject.OU] = "P89PUAA7AV" and notarized
        """
        var requirement: SecRequirement?
        guard SecRequirementCreateWithString(policy as CFString, [], &requirement) == errSecSuccess,
              let requirement else { throw UpdateError.invalidBundle("Developer ID policy") }
        return requirement
    }

    nonisolated static func validateDistributionSignature(_ app: URL) throws {
        var candidate: SecStaticCode?
        let requirement = try distributionRequirement()
        let checks = SecCSFlags(rawValue: kSecCSCheckAllArchitectures | kSecCSCheckNestedCode)
        guard SecStaticCodeCreateWithPath(app as CFURL, [], &candidate) == errSecSuccess,
              let candidate,
              SecStaticCodeCheckValidity(candidate, checks, requirement) == errSecSuccess else {
            throw UpdateError.invalidBundle("Developer ID / notarization")
        }
    }

    @MainActor
    private static func defaultInstallApp(
        extractedApp: URL,
        release: UpdateRelease,
        runningBundleURL: URL
    ) throws -> InstallOutcome {
        let fm = FileManager.default
        try validateDistributionSignature(extractedApp)
        guard let bundle = Bundle(url: extractedApp),
              let version = bundle.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String,
              parseVersion(version) == release.version,
              release.build == 0 || Int(bundle.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "") == release.build else {
            throw UpdateError.invalidBundle("signature or version mismatch")
        }
        let isRealApp = runningBundleURL.pathExtension == "app"
        let parentDir = runningBundleURL.deletingLastPathComponent()
        let isReadOnlyMount = runningBundleURL.path.hasPrefix("/Volumes/")
            || runningBundleURL.path.contains("/AppTranslocation/")
        let canReplaceInPlace = isRealApp
            && !isReadOnlyMount
            && fm.isWritableFile(atPath: parentDir.path)

        if !canReplaceInPlace {
            let downloads = fm.urls(for: .downloadsDirectory, in: .userDomainMask).first
                ?? fm.temporaryDirectory
            let destName = "微信流-\(release.versionLabel).app"
            let dest = downloads.appendingPathComponent(destName)
            if fm.fileExists(atPath: dest.path) {
                try? fm.removeItem(at: dest)
            }
            try fm.copyItem(at: extractedApp, to: dest)
            NSWorkspace.shared.activateFileViewerSelecting([dest])
            return .revealedInFinder(dest)
        }

        let pid = ProcessInfo.processInfo.processIdentifier
        let scriptURL = fm.temporaryDirectory
            .appendingPathComponent("wechatbridge-apply-update-\(UUID().uuidString).sh")
        let workDir = extractedApp.deletingLastPathComponent()

        let script = """
        #!/bin/sh
        set -eu
        OLD_PID="$1"
        TARGET_APP="$2"
        NEW_APP="$3"
        WORK_DIR="$4"
        BACKUP_APP="${TARGET_APP}.backup-$$"

        # Wait up to 15s for the current process to exit cleanly.
        COUNT=0
        while kill -0 "$OLD_PID" 2>/dev/null; do
            sleep 0.2
            COUNT=$((COUNT + 1))
            if [ "$COUNT" -ge 75 ]; then
                exit 1
            fi
        done

        mv "$TARGET_APP" "$BACKUP_APP"
        if mv "$NEW_APP" "$TARGET_APP" && /usr/bin/open -n "$TARGET_APP"; then
            rm -rf "$BACKUP_APP"
        else
            if [ -e "$TARGET_APP" ]; then mv "$TARGET_APP" "$NEW_APP"; fi
            mv "$BACKUP_APP" "$TARGET_APP"
            /usr/bin/open -n "$TARGET_APP"
        fi
        rm -rf "$WORK_DIR" "$0"
        """

        try script.write(to: scriptURL, atomically: true, encoding: .utf8)
        try fm.setAttributes([.posixPermissions: 0o700], ofItemAtPath: scriptURL.path)

        let proc = Process()
        proc.executableURL = URL(fileURLWithPath: "/bin/sh")
        proc.arguments = [scriptURL.path, String(pid), runningBundleURL.path, extractedApp.path, workDir.path]
        proc.standardInput = FileHandle.nullDevice
        proc.standardOutput = FileHandle.nullDevice
        proc.standardError = FileHandle.nullDevice
        try proc.run()
        return .relaunching
    }
}

private extension String {
    var nilIfEmpty: String? { isEmpty ? nil : self }
}
