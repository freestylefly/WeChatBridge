import CryptoKit
import Foundation
import XCTest
@testable import WeChatBridgeApp

private final class LockedURLs: @unchecked Sendable {
    private let lock = NSLock()
    private var storage: [URL] = []
    func append(_ url: URL) { lock.lock(); defer { lock.unlock() }; storage.append(url) }
    var values: [URL] { lock.lock(); defer { lock.unlock() }; return storage }
}

@MainActor
final class ReleaseUpdateServiceTests: XCTestCase {

    private func makeManifestData(
        version: String = "0.1.18",
        build: Int = 25,
        fileName: String = "WeChatBridge-0.1.18-macOS-universal.zip",
        sha256: String = String(repeating: "a", count: 64),
        downloadUrl: String = "https://cnb.cool/xiangming/WeChatBridge/-/releases/latest/download/WeChatBridge-0.1.18-macOS-universal.zip",
        fallbackUrls: [String] = ["https://github.com/freestylefly/WeChatBridge/releases/latest/download/WeChatBridge-0.1.18-macOS-universal.zip"],
        notes: String? = "新增国内高速更新通道"
    ) throws -> Data {
        let manifest = ReleaseManifest(
            version: version,
            build: build,
            platform: "macos",
            tag: "v\(version)",
            publishedAt: "2026-12-13T13:00:00Z",
            notes: notes,
            fileName: fileName,
            size: 12_345_678,
            sha256: sha256,
            downloadUrl: downloadUrl,
            fallbackUrls: fallbackUrls,
            lanzouUrl: "https://wwbsr.lanzout.com/b0umjur8h",
            lanzouPassword: "向明"
        )
        return try JSONEncoder().encode(manifest)
    }

    nonisolated private static func okResponse(url: URL, status: Int = 200) -> HTTPURLResponse {
        HTTPURLResponse(url: url, statusCode: status, httpVersion: nil, headerFields: nil)!
    }

    func testDistributionPolicyCompilesAndRejectsUnrelatedSignedExecutable() async throws {
        _ = try ReleaseUpdateService.distributionRequirement()
        XCTAssertThrowsError(try ReleaseUpdateService.validateDistributionSignature(URL(fileURLWithPath: "/usr/bin/true")))
    }

    func testRejectsInvalidDigestAndInsecureDownload() async throws {
        for data in [try makeManifestData(sha256: "bad"),
                     try makeManifestData(downloadUrl: "http://example.org/update.zip", fallbackUrls: [])] {
            let manifest = try JSONDecoder().decode(ReleaseManifest.self, from: data)
            XCTAssertThrowsError(try ReleaseUpdateService.makeRelease(from: manifest, channel: .cnb))
        }
    }

    func testPrimaryCNBFeedReportsNewerVersion() async throws {
        let cnbURL = URL(string: "https://cnb.cool/xiangming/WeChatBridge/-/releases/latest/download/macos-latest.json")!
        let ghURL = URL(string: "https://github.com/freestylefly/WeChatBridge/releases/latest/download/macos-latest.json")!
        let payload = try makeManifestData(version: "0.1.18", build: 25)
        let requested = LockedURLs()

        let service = ReleaseUpdateService(
            manifestFeeds: [(.cnb, cnbURL), (.github, ghURL)],
            currentVersion: [0, 1, 17],
            currentBuild: 24,
            fetchData: { url in
                requested.append(url)
                return (payload, Self.okResponse(url: url))
            }
        )

        await service.check()

        XCTAssertEqual(requested.values, [cnbURL])
        guard case .updateAvailable(let release) = service.state else {
            return XCTFail("Expected .updateAvailable, got \(service.state)")
        }
        XCTAssertEqual(release.versionLabel, "0.1.18")
        XCTAssertEqual(release.build, 25)
        XCTAssertEqual(release.channel, .cnb)
        XCTAssertTrue(release.supportsInAppInstall)
        XCTAssertEqual(release.downloadURLs.count, 2)
    }

    func testPrimaryFailureFallsBackToGitHubReleases() async throws {
        let cnbURL = URL(string: "https://cnb.cool/xiangming/WeChatBridge/-/releases/latest/download/macos-latest.json")!
        let ghURL = URL(string: "https://github.com/freestylefly/WeChatBridge/releases/latest/download/macos-latest.json")!
        let payload = try makeManifestData(version: "0.1.18", build: 25)
        let requested = LockedURLs()

        let service = ReleaseUpdateService(
            manifestFeeds: [(.cnb, cnbURL), (.github, ghURL)],
            currentVersion: [0, 1, 17],
            currentBuild: 24,
            fetchData: { url in
                requested.append(url)
                if url == cnbURL {
                    return (Data(), Self.okResponse(url: url, status: 404))
                }
                return (payload, Self.okResponse(url: url, status: 200))
            }
        )

        await service.check()

        XCTAssertEqual(requested.values, [cnbURL, ghURL])
        guard case .updateAvailable(let release) = service.state else {
            return XCTFail("Expected .updateAvailable via GitHub fallback, got \(service.state)")
        }
        XCTAssertEqual(release.channel, .github)
        XCTAssertEqual(release.versionLabel, "0.1.18")
    }

    func testSameVersionAndBuildReportsUpToDate() async throws {
        let cnbURL = URL(string: "https://cnb.cool/xiangming/WeChatBridge/-/releases/latest/download/macos-latest.json")!
        let payload = try makeManifestData(version: "0.1.17", build: 24)

        let service = ReleaseUpdateService(
            manifestFeeds: [(.cnb, cnbURL)],
            currentVersion: [0, 1, 17],
            currentBuild: 24,
            fetchData: { url in (payload, Self.okResponse(url: url)) }
        )

        await service.check()
        XCTAssertEqual(service.state, .upToDate)
    }

    func testSameVersionHigherBuildIsNewer() {
        XCTAssertTrue(ReleaseUpdateService.isNewer([0, 1, 17], 25, than: [0, 1, 17], 24))
        XCTAssertFalse(ReleaseUpdateService.isNewer([0, 1, 17], 24, than: [0, 1, 17], 24))
        XCTAssertFalse(ReleaseUpdateService.isNewer([0, 1, 16], 99, than: [0, 1, 17], 24))
    }

    func testSHA256MismatchAbortsInstall() async throws {
        let tmpZip = FileManager.default.temporaryDirectory
            .appendingPathComponent("test-tampered-\(UUID().uuidString).zip")
        try Data("tampered-payload".utf8).write(to: tmpZip)
        defer { try? FileManager.default.removeItem(at: tmpZip) }

        let release = try ReleaseUpdateService.makeRelease(
            from: ReleaseManifest(
                version: "0.1.18",
                build: 25,
                platform: "macos",
                tag: "v0.1.18",
                publishedAt: nil,
                notes: nil,
                fileName: "WeChatBridge-0.1.18-macOS-universal.zip",
                size: 16,
                sha256: String(repeating: "0", count: 64),
                downloadUrl: "https://cnb.cool/xiangming/WeChatBridge/-/releases/latest/download/WeChatBridge-0.1.18-macOS-universal.zip",
                fallbackUrls: nil,
                lanzouUrl: nil,
                lanzouPassword: nil
            ),
            channel: .cnb
        )

        var installerCalled = false
        let service = ReleaseUpdateService(
            manifestFeeds: [],
            currentVersion: [0, 1, 17],
            currentBuild: 24,
            downloadFile: { _, onProgress in
                onProgress(1.0)
                return tmpZip
            },
            installExtractedApp: { _, _ in
                installerCalled = true
                return .relaunching
            }
        )

        service.startInstall(release)
        // Wait briefly for the install task to settle.
        for _ in 0..<40 {
            if case .failed = service.state { break }
            try await Task.sleep(nanoseconds: 50_000_000)
        }

        XCTAssertFalse(installerCalled)
        guard case .failed(let msg) = service.state else {
            return XCTFail("Expected .failed on SHA-256 mismatch, got \(service.state)")
        }
        XCTAssertTrue(msg.contains("SHA-256"), "Unexpected error message: \(msg)")
    }

    func testVerifiedZipDownloadFallsBackToSecondURLAndInstalls() async throws {
        // Build a minimal valid zip containing a fake 微信流.app with matching bundle ID.
        let fm = FileManager.default
        let staging = fm.temporaryDirectory.appendingPathComponent("wcb-upd-test-\(UUID().uuidString)", isDirectory: true)
        let fakeApp = staging.appendingPathComponent("微信流.app", isDirectory: true)
        let contents = fakeApp.appendingPathComponent("Contents", isDirectory: true)
        try fm.createDirectory(at: contents, withIntermediateDirectories: true)
        let plist = """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
        <plist version="1.0"><dict>
            <key>CFBundleIdentifier</key><string>com.xiangming.wechatbridge</string>
            <key>CFBundleShortVersionString</key><string>0.1.18</string>
        </dict></plist>
        """
        try plist.write(to: contents.appendingPathComponent("Info.plist"), atomically: true, encoding: .utf8)

        let zipURL = staging.appendingPathComponent("WeChatBridge-0.1.18-macOS-universal.zip")
        let ditto = Process()
        ditto.executableURL = URL(fileURLWithPath: "/usr/bin/ditto")
        ditto.arguments = ["-c", "-k", "--keepParent", fakeApp.path, zipURL.path]
        try ditto.run()
        ditto.waitUntilExit()
        XCTAssertEqual(ditto.terminationStatus, 0)
        defer { try? fm.removeItem(at: staging) }

        let sha = try ReleaseUpdateService.sha256Hex(of: zipURL)
        let primaryURL = URL(string: "https://cnb.cool/xiangming/WeChatBridge/-/releases/latest/download/test.zip")!
        let fallbackURL = URL(string: "https://github.com/freestylefly/WeChatBridge/releases/latest/download/test.zip")!

        let release = try ReleaseUpdateService.makeRelease(
            from: ReleaseManifest(
                version: "0.1.18",
                build: 25,
                platform: "macos",
                tag: "v0.1.18",
                publishedAt: nil,
                notes: nil,
                fileName: "WeChatBridge-0.1.18-macOS-universal.zip",
                size: 1024,
                sha256: sha,
                downloadUrl: primaryURL.absoluteString,
                fallbackUrls: [fallbackURL.absoluteString],
                lanzouUrl: nil,
                lanzouPassword: nil
            ),
            channel: .cnb
        )

        let triedURLs = LockedURLs()
        let dest = staging.appendingPathComponent("Installed.app")
        let copyForDownload = staging.appendingPathComponent("dl.zip")
        try fm.copyItem(at: zipURL, to: copyForDownload)

        let service = ReleaseUpdateService(
            manifestFeeds: [],
            currentVersion: [0, 1, 17],
            currentBuild: 24,
            downloadFile: { url, onProgress in
                triedURLs.append(url)
                if url == primaryURL {
                    throw ReleaseUpdateService.UpdateError.badResponse(502)
                }
                onProgress(1.0)
                return copyForDownload
            },
            installExtractedApp: { extractedApp, _ in
                XCTAssertEqual(extractedApp.lastPathComponent, "微信流.app")
                return .revealedInFinder(dest)
            }
        )

        service.startInstall(release)
        for _ in 0..<60 {
            if case .readyInFinder = service.state { break }
            if case .failed = service.state { break }
            try await Task.sleep(nanoseconds: 50_000_000)
        }

        XCTAssertEqual(triedURLs.values, [primaryURL, fallbackURL])
        XCTAssertEqual(service.state, .readyInFinder(release, dest))
    }
}
