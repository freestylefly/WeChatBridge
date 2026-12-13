using System.Diagnostics;
using System.Net;

namespace WeChatBridge.Windows.Core.Updates;

public enum UpdateSourceKind
{
    CustomFeed,
    Cnb,
    GitHub,
    Lanzou,
}

public enum UpdateCheckStatus
{
    UpdateAvailable,
    UpToDate,
    Failed,
}

public sealed record UpdateSourceAttempt(
    UpdateSourceKind Source,
    string Url,
    bool Succeeded,
    string? ErrorMessage,
    TimeSpan Elapsed);

public sealed record UpdateCheckResult
{
    public UpdateCheckStatus Status { get; init; }
    public UpdateSourceKind? Source { get; init; }
    public UpdateVersion CurrentVersion { get; init; }
    public UpdateVersion? AvailableVersion { get; init; }
    public UpdateManifest? Manifest { get; init; }
    public string? DownloadPageUrl { get; init; }
    public string? LanzouPassword { get; init; }
    public string? ReleaseNotes { get; init; }
    public bool CanDirectInstall { get; init; }
    public int? MinimumOsBuild { get; init; }
    public bool IsOsCompatible { get; init; } = true;
    public string? ErrorMessage { get; init; }
    public IReadOnlyList<UpdateSourceAttempt> AttemptedSources { get; init; } = [];
}

/// <summary>
/// Multi-source update manifest fetcher with deterministic priority and
/// graceful fallback:
/// <list type="number">
/// <item>Custom feed URL (<c>WECHATBRIDGE_UPDATE_FEED_URL</c> or explicit config)</item>
/// <item>Tencent CNB login-free direct manifest (<c>cnb.cool</c>)</item>
/// <item>GitHub Releases direct manifest</item>
/// <item>Lanzou shared folder fallback (<see cref="LanzouUpdateChecker"/>)</item>
/// </list>
/// </summary>
public sealed class UpdateFeedClient : IDisposable
{
    private const string ClientUserAgent = "WeChatBridge-Windows-Updater/1.0";

    private readonly UpdateSourceConfig _config;
    private readonly HttpClient _httpClient;
    private readonly bool _ownsHttpClient;
    private readonly LanzouUpdateChecker _lanzouChecker;
    private readonly bool _ownsLanzouChecker;

    public UpdateFeedClient(
        UpdateSourceConfig? config = null,
        HttpClient? httpClient = null,
        LanzouUpdateChecker? lanzouChecker = null)
    {
        _config = config ?? UpdateSourceConfig.Resolve();

        if (httpClient is not null)
        {
            _httpClient = httpClient;
            _ownsHttpClient = false;
        }
        else
        {
            var handler = new HttpClientHandler
            {
                AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate | DecompressionMethods.Brotli,
                AllowAutoRedirect = true,
            };
            _httpClient = new HttpClient(handler, disposeHandler: true);
            _ownsHttpClient = true;
        }

        if (lanzouChecker is not null)
        {
            _lanzouChecker = lanzouChecker;
            _ownsLanzouChecker = false;
        }
        else
        {
            _lanzouChecker = new LanzouUpdateChecker(_httpClient, _config.RequestTimeout);
            _ownsLanzouChecker = true;
        }
    }

    public UpdateFeedClient(UpdateSourceConfig? config, HttpMessageHandler handler)
    {
        ArgumentNullException.ThrowIfNull(handler);
        _config = config ?? UpdateSourceConfig.Resolve();
        _httpClient = new HttpClient(handler, disposeHandler: false);
        _ownsHttpClient = true;
        _lanzouChecker = new LanzouUpdateChecker(_httpClient, _config.RequestTimeout);
        _ownsLanzouChecker = true;
    }

    public UpdateSourceConfig Config => _config;

    public Task<UpdateCheckResult> CheckForUpdateAsync(
        string currentVersion,
        int? currentOsBuild = null,
        CancellationToken cancellationToken = default)
    {
        var parsed = UpdateVersion.Parse(currentVersion);
        return CheckForUpdateAsync(parsed, currentOsBuild, cancellationToken);
    }

    public async Task<UpdateCheckResult> CheckForUpdateAsync(
        UpdateVersion currentVersion,
        int? currentOsBuild = null,
        CancellationToken cancellationToken = default)
    {
        var attempts = new List<UpdateSourceAttempt>();

        // 1. Custom feed URL (highest priority when configured)
        if (!string.IsNullOrWhiteSpace(_config.CustomFeedUrl))
        {
            var customResult = await TryManifestSourceAsync(
                UpdateSourceKind.CustomFeed,
                _config.CustomFeedUrl,
                currentVersion,
                currentOsBuild,
                attempts,
                cancellationToken).ConfigureAwait(false);

            if (customResult is not null)
                return customResult;

            if (!_config.FallbackOnCustomFeedFailure)
                return BuildFailedResult(currentVersion, attempts);
        }

        // 2. Tencent CNB login-free manifest
        var cnbResult = await TryManifestSourceAsync(
            UpdateSourceKind.Cnb,
            _config.CnbManifestUrl,
            currentVersion,
            currentOsBuild,
            attempts,
            cancellationToken).ConfigureAwait(false);

        if (cnbResult is not null)
            return cnbResult;

        // 3. GitHub Releases manifest
        var githubResult = await TryManifestSourceAsync(
            UpdateSourceKind.GitHub,
            _config.GitHubManifestUrl,
            currentVersion,
            currentOsBuild,
            attempts,
            cancellationToken).ConfigureAwait(false);

        if (githubResult is not null)
            return githubResult;

        // 4. Lanzou fallback
        var lanzouSw = Stopwatch.StartNew();
        var lanzouResult = await _lanzouChecker.CheckLatestAsync(
            _config.LanzouShareUrl,
            _config.LanzouPassword,
            cancellationToken).ConfigureAwait(false);
        lanzouSw.Stop();

        if (lanzouResult.Succeeded && lanzouResult.Version is { } lanzouVersion)
        {
            attempts.Add(new UpdateSourceAttempt(
                UpdateSourceKind.Lanzou,
                _config.LanzouShareUrl,
                Succeeded: true,
                ErrorMessage: null,
                Elapsed: lanzouSw.Elapsed));

            var isNewer = lanzouVersion > currentVersion;
            return new UpdateCheckResult
            {
                Status = isNewer ? UpdateCheckStatus.UpdateAvailable : UpdateCheckStatus.UpToDate,
                Source = UpdateSourceKind.Lanzou,
                CurrentVersion = currentVersion,
                AvailableVersion = lanzouVersion,
                Manifest = null,
                DownloadPageUrl = lanzouResult.SharePageUrl,
                LanzouPassword = lanzouResult.Password,
                ReleaseNotes = lanzouResult.FileName is not null
                    ? $"蓝奏云网盘最新安装包：{lanzouResult.FileName}"
                    : null,
                CanDirectInstall = false,
                IsOsCompatible = true,
                AttemptedSources = attempts,
            };
        }

        attempts.Add(new UpdateSourceAttempt(
            UpdateSourceKind.Lanzou,
            _config.LanzouShareUrl,
            Succeeded: false,
            ErrorMessage: lanzouResult.ErrorMessage ?? "Lanzou check failed.",
            Elapsed: lanzouSw.Elapsed));

        return BuildFailedResult(currentVersion, attempts);
    }

    public void Dispose()
    {
        if (_ownsLanzouChecker)
            _lanzouChecker.Dispose();
        if (_ownsHttpClient)
            _httpClient.Dispose();
    }

    private async Task<UpdateCheckResult?> TryManifestSourceAsync(
        UpdateSourceKind source,
        string url,
        UpdateVersion currentVersion,
        int? currentOsBuild,
        List<UpdateSourceAttempt> attempts,
        CancellationToken cancellationToken)
    {
        var sw = Stopwatch.StartNew();

        if (!UpdateManifest.IsValidHttpUrl(url))
        {
            sw.Stop();
            attempts.Add(new UpdateSourceAttempt(source, url, false, $"Invalid manifest URL '{url}'.", sw.Elapsed));
            return null;
        }

        using var linkedCts = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        linkedCts.CancelAfter(_config.RequestTimeout);

        string body;
        try
        {
            using var request = new HttpRequestMessage(HttpMethod.Get, url);
            request.Headers.TryAddWithoutValidation("User-Agent", ClientUserAgent);
            request.Headers.TryAddWithoutValidation("Accept", "application/json");

            using var response = await _httpClient.SendAsync(request, linkedCts.Token).ConfigureAwait(false);
            if (!response.IsSuccessStatusCode)
            {
                sw.Stop();
                attempts.Add(new UpdateSourceAttempt(
                    source,
                    url,
                    false,
                    $"HTTP {(int)response.StatusCode} ({response.ReasonPhrase}).",
                    sw.Elapsed));
                return null;
            }

            body = await response.Content.ReadAsStringAsync(linkedCts.Token).ConfigureAwait(false);
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
            throw;
        }
        catch (OperationCanceledException)
        {
            sw.Stop();
            attempts.Add(new UpdateSourceAttempt(source, url, false, "Request timed out.", sw.Elapsed));
            return null;
        }
        catch (HttpRequestException ex)
        {
            sw.Stop();
            attempts.Add(new UpdateSourceAttempt(source, url, false, ex.Message, sw.Elapsed));
            return null;
        }

        if (!UpdateManifest.TryParse(body, out var manifest, out var parseError)
            || !manifest.TryGetVersion(out var availableVersion))
        {
            sw.Stop();
            attempts.Add(new UpdateSourceAttempt(
                source,
                url,
                false,
                parseError ?? "Failed to validate manifest.",
                sw.Elapsed));
            return null;
        }

        sw.Stop();
        attempts.Add(new UpdateSourceAttempt(source, url, true, null, sw.Elapsed));

        var isNewer = availableVersion > currentVersion;
        var isOsCompatible = !currentOsBuild.HasValue
            || !manifest.MinimumOsBuild.HasValue
            || currentOsBuild.Value >= manifest.MinimumOsBuild.Value;

        var downloadPageUrl = ResolveDownloadPageUrl(source, manifest);

        return new UpdateCheckResult
        {
            Status = isNewer ? UpdateCheckStatus.UpdateAvailable : UpdateCheckStatus.UpToDate,
            Source = source,
            CurrentVersion = currentVersion,
            AvailableVersion = availableVersion,
            Manifest = manifest,
            DownloadPageUrl = downloadPageUrl,
            ReleaseNotes = manifest.Notes,
            CanDirectInstall = manifest.HasExeInstaller && isOsCompatible,
            MinimumOsBuild = manifest.MinimumOsBuild,
            IsOsCompatible = isOsCompatible,
            AttemptedSources = attempts,
        };
    }

    private string? ResolveDownloadPageUrl(UpdateSourceKind source, UpdateManifest manifest) => source switch
    {
        UpdateSourceKind.Cnb => _config.CnbReleasesPageUrl,
        UpdateSourceKind.GitHub => UpdateSourceConfig.BuildGitHubTagPageUrl(manifest.Tag),
        UpdateSourceKind.CustomFeed => _config.CustomFeedUrl,
        _ => null,
    };

    private static UpdateCheckResult BuildFailedResult(
        UpdateVersion currentVersion,
        List<UpdateSourceAttempt> attempts)
    {
        var summary = string.Join(
            " | ",
            attempts.Select(a => $"{a.Source}: {a.ErrorMessage ?? "failed"}"));

        return new UpdateCheckResult
        {
            Status = UpdateCheckStatus.Failed,
            Source = null,
            CurrentVersion = currentVersion,
            AvailableVersion = null,
            Manifest = null,
            CanDirectInstall = false,
            ErrorMessage = string.IsNullOrEmpty(summary) ? "All update sources failed." : summary,
            AttemptedSources = attempts,
        };
    }
}
