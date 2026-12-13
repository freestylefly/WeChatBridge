using System.Buffers.Binary;
using System.Diagnostics;
using System.Diagnostics.CodeAnalysis;
using System.Net;
using System.Security.Cryptography;

namespace WeChatBridge.Windows.Core.Updates;

public sealed record UpdateDownloadProgress(
    long BytesReceived,
    long? TotalBytes,
    double? Percentage,
    double BytesPerSecond,
    string CurrentUrl);

public sealed record UpdateDownloadAttempt(
    string Url,
    bool Succeeded,
    string? ErrorMessage);

public sealed record UpdateDownloadResult
{
    public bool Succeeded { get; init; }
    public string? FilePath { get; init; }
    public string? SourceUrl { get; init; }
    public string? ActualSha256 { get; init; }
    public long BytesDownloaded { get; init; }
    public string? ErrorMessage { get; init; }
    public IReadOnlyList<UpdateDownloadAttempt> Attempts { get; init; } = [];
}

/// <summary>
/// Downloads update installers from <see cref="UpdateManifest"/> mirrors in
/// priority order, streams to a <c>.part</c> staging file, enforces mandatory
/// SHA-256 and Windows PE header verification, and atomically promotes to the
/// final target path only after all checks pass.
/// </summary>
public sealed class UpdateDownloader : IDisposable
{
    private const int CopyBufferSize = 64 * 1024;
    private const string ClientUserAgent = "WeChatBridge-Windows-Updater/1.0";
    private static readonly TimeSpan DefaultDownloadTimeout = TimeSpan.FromMinutes(10);

    private readonly HttpClient _httpClient;
    private readonly bool _ownsHttpClient;
    private readonly TimeSpan _requestTimeout;

    public static string DefaultDownloadDirectory => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "WeChatBridge",
        "Updates");

    public UpdateDownloader(
        string? downloadDirectory = null,
        HttpClient? httpClient = null,
        TimeSpan? requestTimeout = null)
    {
        DownloadDirectory = string.IsNullOrWhiteSpace(downloadDirectory)
            ? DefaultDownloadDirectory
            : downloadDirectory;

        _requestTimeout = requestTimeout ?? DefaultDownloadTimeout;
        if (_requestTimeout <= TimeSpan.Zero)
            throw new ArgumentOutOfRangeException(nameof(requestTimeout), "Timeout must be positive.");

        if (httpClient is not null)
        {
            _httpClient = httpClient;
            _ownsHttpClient = false;
        }
        else
        {
            var handler = new HttpClientHandler
            {
                AutomaticDecompression = DecompressionMethods.None,
                AllowAutoRedirect = true,
            };
            _httpClient = new HttpClient(handler, disposeHandler: true);
            _ownsHttpClient = true;
        }
    }

    public UpdateDownloader(
        HttpMessageHandler handler,
        string? downloadDirectory = null,
        TimeSpan? requestTimeout = null)
    {
        ArgumentNullException.ThrowIfNull(handler);
        DownloadDirectory = string.IsNullOrWhiteSpace(downloadDirectory)
            ? DefaultDownloadDirectory
            : downloadDirectory;

        _requestTimeout = requestTimeout ?? DefaultDownloadTimeout;
        if (_requestTimeout <= TimeSpan.Zero)
            throw new ArgumentOutOfRangeException(nameof(requestTimeout), "Timeout must be positive.");

        _httpClient = new HttpClient(handler, disposeHandler: false);
        _ownsHttpClient = true;
    }

    public string DownloadDirectory { get; }

    public async Task<UpdateDownloadResult> DownloadAsync(
        UpdateManifest manifest,
        IProgress<UpdateDownloadProgress>? progress = null,
        CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(manifest);

        if (!manifest.TryValidate(out var validationError) || manifest.Installer is null)
        {
            return new UpdateDownloadResult
            {
                Succeeded = false,
                ErrorMessage = $"Manifest validation failed: {validationError}",
            };
        }

        var installer = manifest.Installer;
        var safeFileName = installer.FileName;
        var expectedSha256 = installer.Sha256.Trim();
        var requirePe = safeFileName.EndsWith(".exe", StringComparison.OrdinalIgnoreCase);

        Directory.CreateDirectory(DownloadDirectory);
        var finalPath = Path.Combine(DownloadDirectory, safeFileName);
        var partPath = finalPath + ".part";

        var attempts = new List<UpdateDownloadAttempt>();

        foreach (var url in installer.Urls)
        {
            cancellationToken.ThrowIfCancellationRequested();

            if (!UpdateManifest.IsValidHttpUrl(url))
            {
                attempts.Add(new UpdateDownloadAttempt(url, false, "URL is not a valid http/https address."));
                continue;
            }

            TryDeleteFile(partPath);

            try
            {
                using var linkedCts = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
                linkedCts.CancelAfter(_requestTimeout);

                using var request = new HttpRequestMessage(HttpMethod.Get, url);
                request.Headers.TryAddWithoutValidation("User-Agent", ClientUserAgent);

                using var response = await _httpClient.SendAsync(
                    request,
                    HttpCompletionOption.ResponseHeadersRead,
                    linkedCts.Token).ConfigureAwait(false);

                if (!response.IsSuccessStatusCode)
                {
                    attempts.Add(new UpdateDownloadAttempt(
                        url,
                        false,
                        $"HTTP {(int)response.StatusCode} ({response.ReasonPhrase})."));
                    continue;
                }

                long? totalBytes = response.Content.Headers.ContentLength
                    ?? (installer.Size > 0 ? installer.Size : null);

                long bytesReceived = 0;
                string actualSha256;

                using (var hasher = IncrementalHash.CreateHash(HashAlgorithmName.SHA256))
                await using (var remoteStream = await response.Content.ReadAsStreamAsync(linkedCts.Token).ConfigureAwait(false))
                await using (var fileStream = new FileStream(
                    partPath,
                    FileMode.Create,
                    FileAccess.Write,
                    FileShare.None,
                    CopyBufferSize,
                    FileOptions.Asynchronous | FileOptions.SequentialScan))
                {
                    var buffer = new byte[CopyBufferSize];
                    var sw = Stopwatch.StartNew();
                    var lastReportTicks = 0L;

                    while (true)
                    {
                        var read = await remoteStream.ReadAsync(buffer.AsMemory(), linkedCts.Token).ConfigureAwait(false);
                        if (read == 0)
                            break;

                        await fileStream.WriteAsync(buffer.AsMemory(0, read), linkedCts.Token).ConfigureAwait(false);
                        hasher.AppendData(buffer, 0, read);
                        bytesReceived += read;

                        var elapsedTicks = sw.ElapsedTicks;
                        if (progress is not null
                            && (lastReportTicks == 0
                                || (elapsedTicks - lastReportTicks) >= Stopwatch.Frequency / 10))
                        {
                            lastReportTicks = elapsedTicks;
                            ReportProgress(progress, bytesReceived, totalBytes, sw.Elapsed.TotalSeconds, url);
                        }
                    }

                    await fileStream.FlushAsync(linkedCts.Token).ConfigureAwait(false);
                    actualSha256 = Convert.ToHexString(hasher.GetHashAndReset()).ToLowerInvariant();

                    if (progress is not null)
                        ReportProgress(progress, bytesReceived, totalBytes ?? bytesReceived, sw.Elapsed.TotalSeconds, url);
                }

                if (bytesReceived <= 0)
                {
                    TryDeleteFile(partPath);
                    attempts.Add(new UpdateDownloadAttempt(url, false, "Downloaded file was empty."));
                    continue;
                }

                if (!string.Equals(actualSha256, expectedSha256, StringComparison.OrdinalIgnoreCase))
                {
                    TryDeleteFile(partPath);
                    attempts.Add(new UpdateDownloadAttempt(
                        url,
                        false,
                        $"SHA-256 mismatch: expected {expectedSha256.ToLowerInvariant()}, got {actualSha256}."));
                    continue;
                }

                if (requirePe && !IsValidPeFile(partPath))
                {
                    TryDeleteFile(partPath);
                    attempts.Add(new UpdateDownloadAttempt(
                        url,
                        false,
                        "Downloaded .exe failed Windows PE header verification (MZ + PE\\0\\0)."));
                    continue;
                }

                File.Move(partPath, finalPath, overwrite: true);
                attempts.Add(new UpdateDownloadAttempt(url, true, null));

                return new UpdateDownloadResult
                {
                    Succeeded = true,
                    FilePath = finalPath,
                    SourceUrl = url,
                    ActualSha256 = actualSha256,
                    BytesDownloaded = bytesReceived,
                    Attempts = attempts,
                };
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                TryDeleteFile(partPath);
                throw;
            }
            catch (OperationCanceledException)
            {
                TryDeleteFile(partPath);
                attempts.Add(new UpdateDownloadAttempt(url, false, "Download timed out."));
            }
            catch (Exception ex) when (ex is HttpRequestException or IOException or UnauthorizedAccessException)
            {
                TryDeleteFile(partPath);
                attempts.Add(new UpdateDownloadAttempt(url, false, ex.Message));
            }
        }

        var errorSummary = string.Join(" | ", attempts.Select(a => $"{a.Url}: {a.ErrorMessage ?? "failed"}"));
        return new UpdateDownloadResult
        {
            Succeeded = false,
            ErrorMessage = string.IsNullOrEmpty(errorSummary)
                ? "All download mirrors failed."
                : $"All download mirrors failed: {errorSummary}",
            Attempts = attempts,
        };
    }

    public static string ComputeSha256Hex(string filePath)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(filePath);
        using var stream = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.Read);
        var hash = SHA256.HashData(stream);
        return Convert.ToHexString(hash).ToLowerInvariant();
    }

    public static bool IsValidPeFile(string filePath)
    {
        if (string.IsNullOrWhiteSpace(filePath) || !File.Exists(filePath))
            return false;

        try
        {
            using var stream = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.Read);
            return IsValidPeStream(stream);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            return false;
        }
    }

    /// <summary>
    /// Validates a minimal Windows PE executable header:
    /// file size &gt;= 64 bytes, DOS magic <c>MZ</c> at offset 0, <c>e_lfanew</c>
    /// at offset <c>0x3C</c> pointing within the file, and NT signature
    /// <c>PE\0\0</c> at offset <c>e_lfanew</c>.
    /// </summary>
    public static bool IsValidPeStream(Stream stream)
    {
        ArgumentNullException.ThrowIfNull(stream);
        if (!stream.CanSeek || !stream.CanRead || stream.Length < 0x40)
            return false;

        stream.Seek(0, SeekOrigin.Begin);
        Span<byte> dosHeader = stackalloc byte[0x40];
        if (!ReadExact(stream, dosHeader))
            return false;

        if (dosHeader[0] != (byte)'M' || dosHeader[1] != (byte)'Z')
            return false;

        var eLfaNew = BinaryPrimitives.ReadInt32LittleEndian(dosHeader[0x3C..]);
        if (eLfaNew < 0x40 || (long)eLfaNew + 4 > stream.Length)
            return false;

        stream.Seek(eLfaNew, SeekOrigin.Begin);
        Span<byte> peSig = stackalloc byte[4];
        if (!ReadExact(stream, peSig))
            return false;

        return peSig[0] == (byte)'P'
            && peSig[1] == (byte)'E'
            && peSig[2] == 0
            && peSig[3] == 0;
    }

    public static bool VerifyDownloadedFile(
        string filePath,
        string expectedSha256,
        bool requirePeIfExe,
        out string? actualSha256,
        [NotNullWhen(false)] out string? error)
    {
        actualSha256 = null;

        if (string.IsNullOrWhiteSpace(filePath) || !File.Exists(filePath))
        {
            error = "Installer file does not exist.";
            return false;
        }

        if (!UpdateManifest.IsValidSha256(expectedSha256))
        {
            error = "Expected SHA-256 hash is invalid.";
            return false;
        }

        var fileInfo = new FileInfo(filePath);
        if (fileInfo.Length <= 0)
        {
            error = "Installer file is empty.";
            return false;
        }

        actualSha256 = ComputeSha256Hex(filePath);
        if (!string.Equals(actualSha256, expectedSha256.Trim(), StringComparison.OrdinalIgnoreCase))
        {
            error = $"SHA-256 mismatch: expected {expectedSha256.Trim().ToLowerInvariant()}, got {actualSha256}.";
            return false;
        }

        if (requirePeIfExe
            && filePath.EndsWith(".exe", StringComparison.OrdinalIgnoreCase)
            && !IsValidPeFile(filePath))
        {
            error = "Installer .exe failed Windows PE header verification (MZ + PE\\0\\0).";
            return false;
        }

        error = null;
        return true;
    }

    public void Dispose()
    {
        if (_ownsHttpClient)
            _httpClient.Dispose();
    }

    private static void ReportProgress(
        IProgress<UpdateDownloadProgress> progress,
        long bytesReceived,
        long? totalBytes,
        double elapsedSeconds,
        string currentUrl)
    {
        double? percentage = null;
        if (totalBytes is > 0)
            percentage = Math.Clamp(bytesReceived * 100.0 / totalBytes.Value, 0.0, 100.0);

        var speed = elapsedSeconds > 0.001 ? bytesReceived / elapsedSeconds : 0.0;
        progress.Report(new UpdateDownloadProgress(bytesReceived, totalBytes, percentage, speed, currentUrl));
    }

    private static bool ReadExact(Stream stream, Span<byte> destination)
    {
        var totalRead = 0;
        while (totalRead < destination.Length)
        {
            var read = stream.Read(destination[totalRead..]);
            if (read == 0)
                return false;
            totalRead += read;
        }

        return true;
    }

    private static void TryDeleteFile(string path)
    {
        try
        {
            if (File.Exists(path))
                File.Delete(path);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            // Best-effort cleanup of partial staging file.
        }
    }
}
