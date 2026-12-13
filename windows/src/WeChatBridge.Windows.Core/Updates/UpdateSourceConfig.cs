namespace WeChatBridge.Windows.Core.Updates;

/// <summary>
/// Multi-source update endpoint configuration with environment-variable and
/// settings overrides. CNB endpoints strictly use login-free <c>cnb.cool</c>
/// direct download URLs (never <c>api.cnb.cool</c>).
/// </summary>
public sealed record UpdateSourceConfig
{
    public const string DefaultCnbRepo = "freestylefly/WeChatBridge-Releases";
    public const string DefaultGitHubRepo = "freestylefly/WeChatBridge";
    public const string DefaultGitHubManifestUrl =
        "https://github.com/freestylefly/WeChatBridge/releases/latest/download/windows-latest.json";
    public const string DefaultGitHubReleasesPageUrl =
        "https://github.com/freestylefly/WeChatBridge/releases/latest";
    public const string DefaultLanzouShareUrl = "https://wwbsr.lanzout.com/b0umjur8h";
    public const string DefaultLanzouPassword = "向明";

    public const string FeedUrlEnvVar = "WECHATBRIDGE_UPDATE_FEED_URL";
    public const string CnbRepoEnvVar = "WECHATBRIDGE_CNB_REPO";

    public static readonly TimeSpan DefaultRequestTimeout = TimeSpan.FromSeconds(15);

    public string? CustomFeedUrl { get; init; }
    public string CnbRepo { get; init; } = DefaultCnbRepo;
    public string GitHubManifestUrl { get; init; } = DefaultGitHubManifestUrl;
    public string GitHubReleasesPageUrl { get; init; } = DefaultGitHubReleasesPageUrl;
    public string LanzouShareUrl { get; init; } = DefaultLanzouShareUrl;
    public string LanzouPassword { get; init; } = DefaultLanzouPassword;
    public bool FallbackOnCustomFeedFailure { get; init; } = true;
    public TimeSpan RequestTimeout { get; init; } = DefaultRequestTimeout;

    public string CnbManifestUrl => BuildCnbLatestManifestUrl(CnbRepo);
    public string CnbReleasesPageUrl => BuildCnbReleasesPageUrl(CnbRepo);

    /// <summary>
    /// Resolves effective update sources with precedence:
    /// <list type="bullet">
    /// <item>Custom feed URL: env <c>WECHATBRIDGE_UPDATE_FEED_URL</c> &gt; <paramref name="customFeedUrl"/>.</item>
    /// <item>CNB repo: env <c>WECHATBRIDGE_CNB_REPO</c> &gt; <paramref name="settingsCnbRepo"/> &gt; <see cref="DefaultCnbRepo"/>.</item>
    /// </list>
    /// </summary>
    public static UpdateSourceConfig Resolve(
        string? settingsCnbRepo = null,
        string? customFeedUrl = null,
        Func<string, string?>? getEnvironmentVariable = null,
        bool fallbackOnCustomFeedFailure = true,
        TimeSpan? requestTimeout = null)
    {
        var readEnv = getEnvironmentVariable ?? Environment.GetEnvironmentVariable;

        var resolvedCustomFeed = NormalizeOptionalUrl(readEnv(FeedUrlEnvVar))
            ?? NormalizeOptionalUrl(customFeedUrl);

        var resolvedCnbRepo = NormalizeRepo(readEnv(CnbRepoEnvVar))
            ?? NormalizeRepo(settingsCnbRepo)
            ?? DefaultCnbRepo;

        var timeout = requestTimeout ?? DefaultRequestTimeout;
        if (timeout <= TimeSpan.Zero)
            throw new ArgumentOutOfRangeException(nameof(requestTimeout), "Request timeout must be positive.");

        return new UpdateSourceConfig
        {
            CustomFeedUrl = resolvedCustomFeed,
            CnbRepo = resolvedCnbRepo,
            FallbackOnCustomFeedFailure = fallbackOnCustomFeedFailure,
            RequestTimeout = timeout,
        };
    }

    /// <summary>
    /// Login-free CNB latest manifest URL:
    /// <c>https://cnb.cool/{cnbRepo}/-/releases/latest/download/windows-latest.json</c>.
    /// </summary>
    public static string BuildCnbLatestManifestUrl(string cnbRepo)
    {
        var normalized = NormalizeRepo(cnbRepo)
            ?? throw new ArgumentException("CNB repository name must be in 'owner/repo' format.", nameof(cnbRepo));
        return $"https://cnb.cool/{normalized}/-/releases/latest/download/windows-latest.json";
    }

    /// <summary>
    /// Login-free CNB installer direct download URL:
    /// <c>https://cnb.cool/{cnbRepo}/-/releases/download/{tag}/{fileName}</c>.
    /// </summary>
    public static string BuildCnbInstallerUrl(string cnbRepo, string tag, string fileName)
    {
        var normalized = NormalizeRepo(cnbRepo)
            ?? throw new ArgumentException("CNB repository name must be in 'owner/repo' format.", nameof(cnbRepo));

        if (string.IsNullOrWhiteSpace(tag))
            throw new ArgumentException("Release tag must not be empty.", nameof(tag));

        if (!UpdateManifest.IsSafeFileName(fileName))
            throw new ArgumentException($"Invalid installer file name '{fileName}'.", nameof(fileName));

        return $"https://cnb.cool/{normalized}/-/releases/download/{Uri.EscapeDataString(tag.Trim())}/{Uri.EscapeDataString(fileName)}";
    }

    public static string BuildCnbReleasesPageUrl(string cnbRepo)
    {
        var normalized = NormalizeRepo(cnbRepo)
            ?? throw new ArgumentException("CNB repository name must be in 'owner/repo' format.", nameof(cnbRepo));
        return $"https://cnb.cool/{normalized}/-/releases";
    }

    public static string BuildGitHubTagPageUrl(string tag, string gitHubRepo = DefaultGitHubRepo)
    {
        var normalized = NormalizeRepo(gitHubRepo) ?? DefaultGitHubRepo;
        if (string.IsNullOrWhiteSpace(tag))
            return $"https://github.com/{normalized}/releases/latest";
        return $"https://github.com/{normalized}/releases/tag/{Uri.EscapeDataString(tag.Trim())}";
    }

    internal static string? NormalizeRepo(string? repo)
    {
        if (string.IsNullOrWhiteSpace(repo))
            return null;

        var trimmed = repo.Trim().Trim('/');
        if (trimmed.Length == 0 || trimmed.Contains("://", StringComparison.Ordinal))
            return null;

        var segments = trimmed.Split('/', StringSplitOptions.RemoveEmptyEntries);
        if (segments.Length < 2)
            return null;

        foreach (var segment in segments)
        {
            if (segment is "." or ".." || segment.Any(char.IsWhiteSpace))
                return null;
        }

        return string.Join('/', segments);
    }

    private static string? NormalizeOptionalUrl(string? url)
    {
        if (string.IsNullOrWhiteSpace(url))
            return null;
        return url.Trim();
    }
}
