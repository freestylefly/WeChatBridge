using System.Net;
using System.Text;
using WeChatBridge.Windows.Core.Updates;

namespace WeChatBridge.Windows.Tests.Updates;

public sealed class UpdateDownloaderTests
{
    [Fact]
    public async Task DownloadsStreamsProgressVerifiesSha256AndPeAndAtomicallyOverwrites()
    {
        var tempDir = Directory.CreateTempSubdirectory().FullName;
        try
        {
            var peBytes = TestUpdateHelpers.CreateMinimalPeBytes("v1.1.18-installer", paddingBytes: 4096);
            var expectedSha = TestUpdateHelpers.Sha256Hex(peBytes);
            var fileName = "WeChatBridge-1.1.18-Windows-Setup.exe";

            // Pre-existing older file at final target path should be overwritten atomically.
            var existingPath = Path.Combine(tempDir, fileName);
            File.WriteAllText(existingPath, "stale-old-file");

            var manifest = TestUpdateHelpers.CreateValidManifest(
                version: "1.1.18",
                fileName: fileName,
                size: peBytes.Length,
                sha256: expectedSha.ToUpperInvariant());

            var handler = new StubHttpMessageHandler(_ => StubHttpMessageHandler.BytesResponse(peBytes));
            using var downloader = new UpdateDownloader(handler, tempDir);

            var reports = new List<UpdateDownloadProgress>();
            var syncProgress = new SynchronousProgress<UpdateDownloadProgress>(reports.Add);

            var result = await downloader.DownloadAsync(manifest, syncProgress);

            Assert.True(result.Succeeded);
            Assert.Equal(existingPath, result.FilePath);
            Assert.Equal(expectedSha, result.ActualSha256);
            Assert.Equal(peBytes.Length, result.BytesDownloaded);
            Assert.Equal(manifest.Installer!.Urls[0], result.SourceUrl);
            Assert.False(File.Exists(existingPath + ".part"));
            Assert.Equal(peBytes, File.ReadAllBytes(existingPath));

            Assert.NotEmpty(reports);
            Assert.Equal(peBytes.Length, reports[^1].BytesReceived);
            Assert.Equal(100.0, reports[^1].Percentage);
        }
        finally
        {
            Directory.Delete(tempDir, recursive: true);
        }
    }

    [Fact]
    public async Task DeletesPartFileOnSha256MismatchAndFallsBackToSecondMirror()
    {
        var tempDir = Directory.CreateTempSubdirectory().FullName;
        try
        {
            var validPe = TestUpdateHelpers.CreateMinimalPeBytes("genuine-build");
            var tamperedPe = TestUpdateHelpers.CreateMinimalPeBytes("tampered-build");
            var expectedSha = TestUpdateHelpers.Sha256Hex(validPe);

            var cnbUrl = "https://cnb.cool/freestylefly/WeChatBridge-Releases/-/releases/download/v1.1.18/WeChatBridge-1.1.18-Windows-Setup.exe";
            var ghUrl = "https://github.com/freestylefly/WeChatBridge/releases/download/v1.1.18/WeChatBridge-1.1.18-Windows-Setup.exe";

            var manifest = TestUpdateHelpers.CreateValidManifest(
                version: "1.1.18",
                size: validPe.Length,
                sha256: expectedSha,
                urls: [cnbUrl, ghUrl]);

            var handler = new StubHttpMessageHandler(req =>
            {
                if (req.RequestUri!.AbsoluteUri == cnbUrl)
                    return StubHttpMessageHandler.BytesResponse(tamperedPe);
                if (req.RequestUri.AbsoluteUri == ghUrl)
                    return StubHttpMessageHandler.BytesResponse(validPe);
                return new HttpResponseMessage(HttpStatusCode.NotFound);
            });

            using var downloader = new UpdateDownloader(handler, tempDir);
            var result = await downloader.DownloadAsync(manifest);

            Assert.True(result.Succeeded);
            Assert.Equal(ghUrl, result.SourceUrl);
            Assert.Equal(2, result.Attempts.Count);
            Assert.False(result.Attempts[0].Succeeded);
            Assert.Contains("SHA-256 mismatch", result.Attempts[0].ErrorMessage, StringComparison.OrdinalIgnoreCase);
            Assert.True(result.Attempts[1].Succeeded);
            Assert.False(File.Exists(Path.Combine(tempDir, manifest.Installer!.FileName + ".part")));
        }
        finally
        {
            Directory.Delete(tempDir, recursive: true);
        }
    }

    [Fact]
    public async Task RejectsNonPeExecutableEvenWhenSha256MatchesAndCleansUpPartFile()
    {
        var tempDir = Directory.CreateTempSubdirectory().FullName;
        try
        {
            var fakeExeBytes = Encoding.UTF8.GetBytes("<html>Not a real Windows PE executable!</html>" + new string('x', 128));
            var matchingSha = TestUpdateHelpers.Sha256Hex(fakeExeBytes);
            var manifest = TestUpdateHelpers.CreateValidManifest(
                version: "1.1.18",
                fileName: "WeChatBridge-1.1.18-Windows-Setup.exe",
                size: fakeExeBytes.Length,
                sha256: matchingSha,
                urls: ["https://cnb.cool/freestylefly/WeChatBridge-Releases/-/releases/download/v1.1.18/WeChatBridge-1.1.18-Windows-Setup.exe"]);

            var handler = new StubHttpMessageHandler(_ => StubHttpMessageHandler.BytesResponse(fakeExeBytes));
            using var downloader = new UpdateDownloader(handler, tempDir);

            var result = await downloader.DownloadAsync(manifest);

            Assert.False(result.Succeeded);
            Assert.Contains("PE", result.ErrorMessage, StringComparison.OrdinalIgnoreCase);
            Assert.False(File.Exists(Path.Combine(tempDir, manifest.Installer!.FileName)));
            Assert.False(File.Exists(Path.Combine(tempDir, manifest.Installer.FileName + ".part")));
        }
        finally
        {
            Directory.Delete(tempDir, recursive: true);
        }
    }

    [Fact]
    public async Task CleansUpPartFileWhenCancelled()
    {
        var tempDir = Directory.CreateTempSubdirectory().FullName;
        try
        {
            var peBytes = TestUpdateHelpers.CreateMinimalPeBytes("cancel-me");
            var manifest = TestUpdateHelpers.CreateValidManifest(
                size: peBytes.Length,
                sha256: TestUpdateHelpers.Sha256Hex(peBytes));

            using var cts = new CancellationTokenSource();
            var handler = new StubHttpMessageHandler((_, ct) =>
            {
                cts.Cancel();
                ct.ThrowIfCancellationRequested();
                return Task.FromResult(StubHttpMessageHandler.BytesResponse(peBytes));
            });

            using var downloader = new UpdateDownloader(handler, tempDir);
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
                downloader.DownloadAsync(manifest, cancellationToken: cts.Token));

            Assert.False(File.Exists(Path.Combine(tempDir, manifest.Installer!.FileName + ".part")));
            Assert.False(File.Exists(Path.Combine(tempDir, manifest.Installer.FileName)));
        }
        finally
        {
            Directory.Delete(tempDir, recursive: true);
        }
    }

    private sealed class SynchronousProgress<T>(Action<T> callback) : IProgress<T>
    {
        public void Report(T value) => callback(value);
    }
}
