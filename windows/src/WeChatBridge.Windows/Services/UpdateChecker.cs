using System.Net.Http;
using System.Reflection;
using System.Text.Json;

namespace WeChatBridge.Windows.Services;

/// <summary>
/// The GitHub Releases probe behind 检查更新… (audit T13). The decision
/// recorded there: the public repo's latest release is the update channel and
/// the app only ever links out — it never downloads or installs on its own,
/// so an update stays a conscious, inspectable step for the user.
///
/// <c>releases/latest</c> already excludes drafts and prereleases on GitHub's
/// side, so a nightly or beta tag never nags a stable build.
/// </summary>
public static class UpdateChecker
{
    /// <summary>The public repo's release endpoint — the same repo 访问项目 opens.</summary>
    public const string ReleasesApiUrl =
        "https://api.github.com/repos/freestylefly/WeChatBridge/releases/latest";

    public sealed record ReleaseInfo(string Tag, Version Version, string Url);

    /// <summary>This build's version: the leading X.Y.Z of InformationalVersion.</summary>
    public static Version Current { get; } = ReadCurrent();

    /// <summary>
    /// Fetches the latest published release. Returns null on any failure —
    /// offline, a private-repo 404, a malformed tag — because an update check
    /// must never be a startup dependency or an error dialog.
    /// </summary>
    public static async Task<ReleaseInfo?> CheckLatestAsync(CancellationToken ct = default)
    {
        try
        {
            using var http = new HttpClient();
            // GitHub's API rejects anonymous calls without a User-Agent.
            http.DefaultRequestHeaders.UserAgent.ParseAdd("WeChatBridge-Windows");
            http.Timeout = TimeSpan.FromSeconds(10);
            var json = await http.GetStringAsync(ReleasesApiUrl, ct).ConfigureAwait(false);
            return ParseRelease(json);
        }
        catch (Exception)
        {
            return null;
        }
    }

    /// <summary>
    /// The payload half of the check, split out so the tag/url rules are
    /// testable without a network. A release whose tag is not a plain version
    /// (e.g. "nightly-20261003") counts as no release rather than an update.
    /// </summary>
    public static ReleaseInfo? ParseRelease(string json)
    {
        try
        {
            using var doc = JsonDocument.Parse(json);
            var root = doc.RootElement;
            if (!root.TryGetProperty("tag_name", out var tagElement)
                || tagElement.GetString() is not { Length: > 0 } tag)
                return null;
            if (!root.TryGetProperty("html_url", out var urlElement)
                || urlElement.GetString() is not { Length: > 0 } url)
                return null;
            if (!Version.TryParse(tag.TrimStart('v', 'V'), out var version))
                return null;
            return new ReleaseInfo(tag, version, url);
        }
        catch (JsonException)
        {
            return null;
        }
    }

    public static bool IsNewer(ReleaseInfo release) => release.Version > Current;

    private static Version ReadCurrent()
    {
        var informational = Assembly.GetExecutingAssembly()
            .GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion;
        var plain = informational?.Split('+')[0];
        return Version.TryParse(plain, out var version) ? version : new Version(0, 0, 0);
    }
}
