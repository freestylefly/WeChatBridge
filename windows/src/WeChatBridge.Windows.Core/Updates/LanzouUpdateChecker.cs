using System.Net;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace WeChatBridge.Windows.Core.Updates;

/// <summary>
/// One file entry returned by Lanzou's <c>filemoreajax.php</c> endpoint.
/// </summary>
public sealed record LanzouFileEntry(
    string FileName,
    string? FileId = null,
    string? SizeText = null,
    string? TimeText = null);

/// <summary>
/// Parameters extracted from a Lanzou share folder HTML page for querying
/// <c>filemoreajax.php</c>.
/// </summary>
public sealed record LanzouAjaxParams(
    Uri AjaxUri,
    string Lx,
    string Fid,
    string Uid,
    string Rep,
    string T,
    string K,
    string Up,
    string Ls);

/// <summary>
/// Result of querying the Lanzou share folder fallback source.
/// </summary>
public sealed record LanzouCheckResult
{
    public bool Succeeded { get; init; }
    public UpdateVersion? Version { get; init; }
    public string? FileName { get; init; }
    public string SharePageUrl { get; init; } = UpdateSourceConfig.DefaultLanzouShareUrl;
    public string? Password { get; init; }
    public string? FileId { get; init; }
    public string? FileSizeText { get; init; }
    public string? PublishedTimeText { get; init; }
    public string? ErrorMessage { get; init; }
    public bool BlockedByWaf { get; init; }
    public IReadOnlyList<string> MatchedFileNames { get; init; } = [];
}

/// <summary>
/// Fallback update checker that reads a Lanzou shared folder (typically
/// password-protected) via its <c>filemoreajax.php</c> directory listing
/// endpoint and selects the highest Windows package version.
/// Never attempts to solve or bypass anti-bot/WAF challenges.
/// </summary>
public sealed partial class LanzouUpdateChecker : IDisposable
{
    private const int MaxPages = 5;
    private const int FullPageThreshold = 50;
    private const string BrowserUserAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private readonly HttpClient _httpClient;
    private readonly bool _ownsHttpClient;
    private readonly TimeSpan _timeout;

    public LanzouUpdateChecker(HttpClient? httpClient = null, TimeSpan? timeout = null)
    {
        _timeout = timeout ?? UpdateSourceConfig.DefaultRequestTimeout;
        if (_timeout <= TimeSpan.Zero)
            throw new ArgumentOutOfRangeException(nameof(timeout), "Timeout must be positive.");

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
    }

    public LanzouUpdateChecker(HttpMessageHandler handler, TimeSpan? timeout = null)
    {
        ArgumentNullException.ThrowIfNull(handler);
        _timeout = timeout ?? UpdateSourceConfig.DefaultRequestTimeout;
        if (_timeout <= TimeSpan.Zero)
            throw new ArgumentOutOfRangeException(nameof(timeout), "Timeout must be positive.");

        _httpClient = new HttpClient(handler, disposeHandler: false);
        _ownsHttpClient = true;
    }

    public async Task<LanzouCheckResult> CheckLatestAsync(
        string shareUrl = UpdateSourceConfig.DefaultLanzouShareUrl,
        string? password = UpdateSourceConfig.DefaultLanzouPassword,
        CancellationToken cancellationToken = default)
    {
        if (!UpdateManifest.IsValidHttpUrl(shareUrl))
        {
            return Failure(shareUrl, password, $"Invalid Lanzou share URL '{shareUrl}'.");
        }

        var shareUri = new Uri(shareUrl.Trim(), UriKind.Absolute);

        using var linkedCts = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        linkedCts.CancelAfter(_timeout);

        string html;
        try
        {
            using var pageRequest = new HttpRequestMessage(HttpMethod.Get, shareUri);
            ApplyCommonHeaders(pageRequest);
            using var pageResponse = await _httpClient.SendAsync(pageRequest, linkedCts.Token).ConfigureAwait(false);
            if (!pageResponse.IsSuccessStatusCode)
            {
                return Failure(
                    shareUrl,
                    password,
                    $"Lanzou share page returned HTTP {(int)pageResponse.StatusCode} ({pageResponse.ReasonPhrase}).");
            }

            html = await pageResponse.Content.ReadAsStringAsync(linkedCts.Token).ConfigureAwait(false);
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
            throw;
        }
        catch (OperationCanceledException)
        {
            return Failure(shareUrl, password, "Timed out while requesting Lanzou share page.");
        }
        catch (HttpRequestException ex)
        {
            return Failure(shareUrl, password, $"Failed to reach Lanzou share page: {ex.Message}");
        }

        if (!TryExtractAjaxParams(html, shareUri, out var ajaxParams, out var blockedByWaf))
        {
            if (blockedByWaf)
            {
                return new LanzouCheckResult
                {
                    Succeeded = false,
                    SharePageUrl = shareUrl,
                    Password = password,
                    BlockedByWaf = true,
                    ErrorMessage = "Lanzou share page returned a WAF/anti-bot challenge; open the share page in a browser instead.",
                };
            }

            // Static HTML fallback when the page lists package names directly without filemoreajax.php.
            var staticMatches = ExtractFileNamesFromStaticHtml(html);
            if (staticMatches.Count > 0)
            {
                var bestStatic = SelectLatestPackage(staticMatches);
                if (bestStatic is not null)
                {
                    return new LanzouCheckResult
                    {
                        Succeeded = true,
                        Version = bestStatic.Value.Version,
                        FileName = bestStatic.Value.FileName,
                        SharePageUrl = shareUrl,
                        Password = password,
                        MatchedFileNames = staticMatches,
                    };
                }
            }

            return Failure(shareUrl, password, "Unable to extract filemoreajax.php parameters from Lanzou share page.");
        }

        var allEntries = new List<LanzouFileEntry>();
        var seenKeys = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        for (var page = 1; page <= MaxPages; page++)
        {
            var formFields = new List<KeyValuePair<string, string>>
            {
                new("lx", ajaxParams!.Lx),
                new("fid", ajaxParams.Fid),
                new("uid", ajaxParams.Uid),
                new("pg", page.ToString(System.Globalization.CultureInfo.InvariantCulture)),
                new("rep", ajaxParams.Rep),
                new("t", ajaxParams.T),
                new("k", ajaxParams.K),
                new("up", ajaxParams.Up),
                new("ls", ajaxParams.Ls),
                new("pwd", password ?? string.Empty),
            };

            string json;
            try
            {
                using var ajaxRequest = new HttpRequestMessage(HttpMethod.Post, ajaxParams.AjaxUri)
                {
                    Content = new FormUrlEncodedContent(formFields),
                };
                ApplyCommonHeaders(ajaxRequest);
                ajaxRequest.Headers.Referrer = shareUri;
                ajaxRequest.Headers.TryAddWithoutValidation("X-Requested-With", "XMLHttpRequest");

                using var ajaxResponse = await _httpClient.SendAsync(ajaxRequest, linkedCts.Token).ConfigureAwait(false);
                if (!ajaxResponse.IsSuccessStatusCode)
                {
                    return Failure(
                        shareUrl,
                        password,
                        $"Lanzou filemoreajax.php returned HTTP {(int)ajaxResponse.StatusCode} ({ajaxResponse.ReasonPhrase}).");
                }

                json = await ajaxResponse.Content.ReadAsStringAsync(linkedCts.Token).ConfigureAwait(false);
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                throw;
            }
            catch (OperationCanceledException)
            {
                return Failure(shareUrl, password, "Timed out while requesting Lanzou file list.");
            }
            catch (HttpRequestException ex)
            {
                return Failure(shareUrl, password, $"Failed to request Lanzou file list: {ex.Message}");
            }

            if (!TryParseFileListJson(json, out var pageEntries, out var parseError))
            {
                if (page == 1)
                    return Failure(shareUrl, password, parseError ?? "Lanzou file list returned an error.");
                break;
            }

            var addedThisPage = 0;
            foreach (var entry in pageEntries)
            {
                var key = $"{entry.FileId ?? string.Empty}|{entry.FileName}";
                if (seenKeys.Add(key))
                {
                    allEntries.Add(entry);
                    addedThisPage++;
                }
            }

            if (pageEntries.Count < FullPageThreshold || addedThisPage == 0)
                break;
        }

        var matchedEntries = allEntries
            .Where(e => TryParsePackageFileName(e.FileName, out _))
            .ToList();

        if (matchedEntries.Count == 0)
        {
            return Failure(shareUrl, password, "No WeChatBridge Windows installer packages found in Lanzou folder.");
        }

        var bestEntry = SelectLatestPackageEntry(matchedEntries);
        if (bestEntry is null || !TryParsePackageFileName(bestEntry.FileName, out var bestVersion))
        {
            return Failure(shareUrl, password, "Failed to resolve version from matched Lanzou package names.");
        }

        return new LanzouCheckResult
        {
            Succeeded = true,
            Version = bestVersion,
            FileName = bestEntry.FileName,
            SharePageUrl = shareUrl,
            Password = password,
            FileId = bestEntry.FileId,
            FileSizeText = bestEntry.SizeText,
            PublishedTimeText = bestEntry.TimeText,
            MatchedFileNames = matchedEntries.Select(e => e.FileName).ToList(),
        };
    }

    /// <summary>
    /// Matches supported Windows package names:
    /// <c>WeChatBridge-&lt;ver&gt;-Windows-Setup.exe</c>,
    /// <c>WeChatBridge-&lt;ver&gt;-Windows.exe</c>,
    /// <c>WeChatBridge-&lt;ver&gt;-Windows-Setup.zip</c>,
    /// <c>WeChatBridge-&lt;ver&gt;-Windows.zip</c> (case-insensitive).
    /// </summary>
    public static bool TryParsePackageFileName(string? fileName, out UpdateVersion version)
    {
        version = default;
        if (string.IsNullOrWhiteSpace(fileName))
            return false;

        var match = WindowsPackageNameRegex().Match(fileName.Trim());
        if (!match.Success)
            return false;

        return UpdateVersion.TryParse(match.Groups["ver"].Value, out version);
    }

    /// <summary>
    /// Selects the file with the highest semantic version among matching Windows
    /// packages. On version ties, prefers <c>-Setup.exe</c> &gt; <c>.exe</c> &gt;
    /// <c>-Setup.zip</c> &gt; <c>.zip</c>.
    /// </summary>
    public static (string FileName, UpdateVersion Version)? SelectLatestPackage(IEnumerable<string> fileNames)
    {
        ArgumentNullException.ThrowIfNull(fileNames);
        var best = SelectLatestPackageEntry(fileNames.Select(n => new LanzouFileEntry(n)));
        if (best is null || !TryParsePackageFileName(best.FileName, out var version))
            return null;
        return (best.FileName, version);
    }

    public static bool TryExtractAjaxParams(
        string? html,
        Uri baseUri,
        out LanzouAjaxParams? ajaxParams,
        out bool blockedByWaf)
    {
        ArgumentNullException.ThrowIfNull(baseUri);
        ajaxParams = null;
        blockedByWaf = false;

        if (string.IsNullOrWhiteSpace(html))
            return false;

        var hasAjaxEndpoint = html.Contains("filemoreajax.php", StringComparison.OrdinalIgnoreCase);
        if (!hasAjaxEndpoint)
        {
            if (html.Contains("acw_sc__v2", StringComparison.OrdinalIgnoreCase)
                || html.Contains("arg1=", StringComparison.OrdinalIgnoreCase))
            {
                blockedByWaf = true;
            }
            return false;
        }

        // Remove JS single-line comments without breaking http:// or https:// URLs.
        var cleaned = StripJsSingleLineComments(html);

        // Extract JS string variables (e.g., var ib123 = '1700000000';)
        var jsVars = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (Match varMatch in JsVarAssignmentRegex().Matches(cleaned))
        {
            jsVars[varMatch.Groups["name"].Value] = varMatch.Groups["value"].Value;
        }

        var urlMatch = AjaxUrlRegex().Match(cleaned);
        var rawUrl = urlMatch.Success ? urlMatch.Groups["url"].Value : "/filemoreajax.php";
        if (!Uri.TryCreate(baseUri, rawUrl, out var ajaxUri))
            return false;

        // Scope data extraction to the filemoreajax.php block when available.
        var searchScope = cleaned;
        var ajaxPos = cleaned.IndexOf("filemoreajax.php", StringComparison.OrdinalIgnoreCase);
        if (ajaxPos >= 0)
        {
            var endPos = Math.Min(cleaned.Length, ajaxPos + 2000);
            searchScope = cleaned[ajaxPos..endPos];
        }

        var lx = ResolveField(searchScope, "lx", jsVars) ?? "2";
        var fid = ResolveField(searchScope, "fid", jsVars);
        var uid = ResolveField(searchScope, "uid", jsVars);
        var rep = ResolveField(searchScope, "rep", jsVars) ?? "0";
        var t = ResolveField(searchScope, "t", jsVars);
        var k = ResolveField(searchScope, "k", jsVars);
        var up = ResolveField(searchScope, "up", jsVars) ?? "1";
        var ls = ResolveField(searchScope, "ls", jsVars) ?? "1";

        if (string.IsNullOrWhiteSpace(fid)
            || string.IsNullOrWhiteSpace(uid)
            || string.IsNullOrWhiteSpace(t)
            || string.IsNullOrWhiteSpace(k))
        {
            return false;
        }

        ajaxParams = new LanzouAjaxParams(ajaxUri, lx, fid, uid, rep, t, k, up, ls);
        return true;
    }

    public static bool TryParseFileListJson(
        string? json,
        out IReadOnlyList<LanzouFileEntry> entries,
        out string? error)
    {
        entries = [];
        error = null;

        if (string.IsNullOrWhiteSpace(json))
        {
            error = "Lanzou file list response was empty.";
            return false;
        }

        try
        {
            using var doc = JsonDocument.Parse(json);
            var root = doc.RootElement;
            if (root.ValueKind != JsonValueKind.Object)
            {
                error = "Lanzou file list JSON root is not an object.";
                return false;
            }

            if (!TryReadInt(root, "zt", out var zt) || zt != 1)
            {
                var info = root.TryGetProperty("info", out var infoProp) && infoProp.ValueKind == JsonValueKind.String
                    ? infoProp.GetString()
                    : null;
                error = string.IsNullOrWhiteSpace(info)
                    ? $"Lanzou file list returned status zt={zt}."
                    : $"Lanzou file list rejected request (zt={zt}): {info}";
                return false;
            }

            if (!root.TryGetProperty("text", out var textProp) || textProp.ValueKind != JsonValueKind.Array)
            {
                error = "Lanzou file list response missing 'text' array.";
                return false;
            }

            var list = new List<LanzouFileEntry>();
            foreach (var item in textProp.EnumerateArray())
            {
                if (item.ValueKind != JsonValueKind.Object)
                    continue;

                var fileName = TryReadString(item, "name_all") ?? TryReadString(item, "name");
                if (string.IsNullOrWhiteSpace(fileName))
                    continue;

                list.Add(new LanzouFileEntry(
                    fileName.Trim(),
                    TryReadString(item, "id"),
                    TryReadString(item, "size"),
                    TryReadString(item, "time")));
            }

            entries = list;
            return true;
        }
        catch (JsonException ex)
        {
            error = $"Failed to parse Lanzou file list JSON: {ex.Message}";
            return false;
        }
    }

    public void Dispose()
    {
        if (_ownsHttpClient)
            _httpClient.Dispose();
    }

    private static LanzouFileEntry? SelectLatestPackageEntry(IEnumerable<LanzouFileEntry> entries)
    {
        LanzouFileEntry? bestEntry = null;
        UpdateVersion bestVersion = default;
        var bestRank = -1;

        foreach (var entry in entries)
        {
            if (!TryParsePackageFileName(entry.FileName, out var version))
                continue;

            var rank = PackagePreferenceRank(entry.FileName);
            if (bestEntry is null
                || version > bestVersion
                || (version == bestVersion && rank > bestRank))
            {
                bestEntry = entry;
                bestVersion = version;
                bestRank = rank;
            }
        }

        return bestEntry;
    }

    private static int PackagePreferenceRank(string fileName)
    {
        if (fileName.EndsWith("-Windows-Setup.exe", StringComparison.OrdinalIgnoreCase)) return 4;
        if (fileName.EndsWith("-Windows.exe", StringComparison.OrdinalIgnoreCase)) return 3;
        if (fileName.EndsWith("-Windows-Setup.zip", StringComparison.OrdinalIgnoreCase)) return 2;
        if (fileName.EndsWith("-Windows.zip", StringComparison.OrdinalIgnoreCase)) return 1;
        return 0;
    }

    private static List<string> ExtractFileNamesFromStaticHtml(string html)
    {
        var matches = new List<string>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (Match match in InlinePackageNameRegex().Matches(html))
        {
            var value = match.Value;
            if (TryParsePackageFileName(value, out _) && seen.Add(value))
                matches.Add(value);
        }

        return matches;
    }

    private static string StripJsSingleLineComments(string input) =>
        JsLineCommentRegex().Replace(input, string.Empty);

    private static string? ResolveField(string scope, string fieldName, Dictionary<string, string> jsVars)
    {
        var pattern = $@"(?:['""]{Regex.Escape(fieldName)}['""]|\b{Regex.Escape(fieldName)})\s*:\s*(?:['""](?<lit>[^'""]*)['""]|(?<num>\d+)|(?<var>[A-Za-z_$][A-Za-z0-9_$]*))";
        var match = Regex.Match(scope, pattern, RegexOptions.Singleline);
        if (!match.Success)
            return null;

        if (match.Groups["lit"].Success)
            return match.Groups["lit"].Value;
        if (match.Groups["num"].Success)
            return match.Groups["num"].Value;
        if (match.Groups["var"].Success)
        {
            var varName = match.Groups["var"].Value;
            return jsVars.TryGetValue(varName, out var resolved) ? resolved : null;
        }

        return null;
    }

    private static bool TryReadInt(JsonElement obj, string propertyName, out int value)
    {
        value = 0;
        if (!obj.TryGetProperty(propertyName, out var prop))
            return false;

        if (prop.ValueKind == JsonValueKind.Number && prop.TryGetInt32(out value))
            return true;

        if (prop.ValueKind == JsonValueKind.String
            && int.TryParse(prop.GetString(), System.Globalization.NumberStyles.Integer, System.Globalization.CultureInfo.InvariantCulture, out value))
            return true;

        return false;
    }

    private static string? TryReadString(JsonElement obj, string propertyName)
    {
        if (!obj.TryGetProperty(propertyName, out var prop))
            return null;
        return prop.ValueKind == JsonValueKind.String ? prop.GetString() : null;
    }

    private static void ApplyCommonHeaders(HttpRequestMessage request)
    {
        request.Headers.TryAddWithoutValidation("User-Agent", BrowserUserAgent);
        request.Headers.TryAddWithoutValidation("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
    }

    private static LanzouCheckResult Failure(string shareUrl, string? password, string error) =>
        new()
        {
            Succeeded = false,
            SharePageUrl = shareUrl,
            Password = password,
            ErrorMessage = error,
        };

    [GeneratedRegex(
        @"^WeChatBridge-(?<ver>[0-9]+(?:\.[0-9]+){2,3}(?:-[0-9A-Za-z.-]+)?)-Windows(?:-Setup)?\.(?:exe|zip)$",
        RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex WindowsPackageNameRegex();

    [GeneratedRegex(
        @"WeChatBridge-[0-9]+(?:\.[0-9]+){2,3}(?:-[0-9A-Za-z.-]+)?-Windows(?:-Setup)?\.(?:exe|zip)",
        RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex InlinePackageNameRegex();

    [GeneratedRegex(
        @"url\s*:\s*['""](?<url>[^'""]*filemoreajax\.php[^'""]*)['""]",
        RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex AjaxUrlRegex();

    [GeneratedRegex(
        @"(?:var|let|const)\s+(?<name>[A-Za-z_$][A-Za-z0-9_$]*)\s*=\s*['""](?<value>[^'""]*)['""]\s*;",
        RegexOptions.CultureInvariant)]
    private static partial Regex JsVarAssignmentRegex();

    [GeneratedRegex(@"(?<!:)//[^\r\n]*", RegexOptions.CultureInvariant)]
    private static partial Regex JsLineCommentRegex();
}
