using System.Diagnostics.CodeAnalysis;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace WeChatBridge.Windows.Core.Updates;

/// <summary>
/// Installer asset metadata embedded inside <c>windows-latest.json</c>.
/// </summary>
public sealed record UpdateInstallerAsset
{
    public string FileName { get; init; } = string.Empty;
    public long Size { get; init; }
    public string Sha256 { get; init; } = string.Empty;
    public IReadOnlyList<string> Urls { get; init; } = [];
}

/// <summary>
/// Parsed representation of <c>windows-latest.json</c>.
/// Uses camelCase JSON serialization and case-insensitive deserialization.
/// </summary>
public sealed record UpdateManifest
{
    public const int CurrentSchemaVersion = 1;

    public static JsonSerializerOptions JsonOptions { get; } = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
        WriteIndented = true,
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
    };

    public int SchemaVersion { get; init; }
    public string Version { get; init; } = string.Empty;
    public string Tag { get; init; } = string.Empty;
    public DateTimeOffset? PublishedAt { get; init; }
    public string? Notes { get; init; }
    public int? MinimumOsBuild { get; init; }
    public UpdateInstallerAsset? Installer { get; init; }

    [JsonIgnore]
    public bool HasExeInstaller =>
        Installer is { FileName.Length: > 0 }
        && IsSafeFileName(Installer.FileName)
        && Installer.FileName.EndsWith(".exe", StringComparison.OrdinalIgnoreCase);

    public bool TryGetVersion(out UpdateVersion version) =>
        UpdateVersion.TryParse(Version, out version);

    public IReadOnlyList<string> Validate()
    {
        var errors = new List<string>();

        if (SchemaVersion != CurrentSchemaVersion)
            errors.Add($"Unsupported schemaVersion '{SchemaVersion}'; expected {CurrentSchemaVersion}.");

        if (string.IsNullOrWhiteSpace(Version) || !UpdateVersion.TryParse(Version, out _))
            errors.Add($"Invalid or missing version '{Version}'.");

        if (string.IsNullOrWhiteSpace(Tag))
            errors.Add("Missing tag.");

        if (MinimumOsBuild is <= 0)
            errors.Add($"Invalid minimumOsBuild '{MinimumOsBuild}'.");

        if (Installer is null)
        {
            errors.Add("Missing installer metadata.");
            return errors;
        }

        if (!IsSafeFileName(Installer.FileName))
            errors.Add($"Invalid or unsafe installer fileName '{Installer.FileName}'.");

        if (Installer.Size <= 0)
            errors.Add($"Invalid installer size '{Installer.Size}'.");

        if (!IsValidSha256(Installer.Sha256))
            errors.Add("Invalid installer sha256; expected 64 hexadecimal characters.");

        if (Installer.Urls is null || Installer.Urls.Count == 0)
        {
            errors.Add("Installer urls must contain at least one http/https URL.");
        }
        else
        {
            var validUrlCount = 0;
            foreach (var url in Installer.Urls)
            {
                if (!IsValidHttpUrl(url))
                    errors.Add($"Invalid installer URL '{url}'; only http/https absolute URLs are allowed.");
                else
                    validUrlCount++;
            }

            if (validUrlCount == 0)
                errors.Add("Installer urls must contain at least one valid http/https URL.");
        }

        return errors;
    }

    public bool TryValidate([NotNullWhen(false)] out string? error)
    {
        var errors = Validate();
        if (errors.Count == 0)
        {
            error = null;
            return true;
        }

        error = string.Join(" ", errors);
        return false;
    }

    public static bool TryParse(
        string? json,
        [NotNullWhen(true)] out UpdateManifest? manifest,
        [NotNullWhen(false)] out string? error)
    {
        manifest = null;
        if (string.IsNullOrWhiteSpace(json))
        {
            error = "Update manifest JSON is empty.";
            return false;
        }

        UpdateManifest? parsed;
        try
        {
            parsed = JsonSerializer.Deserialize<UpdateManifest>(json, JsonOptions);
        }
        catch (JsonException ex)
        {
            error = $"Failed to parse update manifest JSON: {ex.Message}";
            return false;
        }

        if (parsed is null)
        {
            error = "Update manifest JSON deserialized to null.";
            return false;
        }

        if (!parsed.TryValidate(out error))
            return false;

        manifest = parsed;
        return true;
    }

    public static UpdateManifest Parse(string json)
    {
        if (!TryParse(json, out var manifest, out var error))
            throw new InvalidDataException(error);
        return manifest;
    }

    public string ToJson() => JsonSerializer.Serialize(this, JsonOptions);

    public static bool IsValidSha256(string? sha256)
    {
        if (string.IsNullOrEmpty(sha256) || sha256.Length != 64)
            return false;

        foreach (var ch in sha256)
        {
            var isHex = ch is (>= '0' and <= '9') or (>= 'a' and <= 'f') or (>= 'A' and <= 'F');
            if (!isHex)
                return false;
        }

        return true;
    }

    public static bool IsValidHttpUrl(string? url)
    {
        if (string.IsNullOrWhiteSpace(url))
            return false;

        if (!Uri.TryCreate(url.Trim(), UriKind.Absolute, out var uri))
            return false;

        return uri.Scheme.Equals(Uri.UriSchemeHttps, StringComparison.OrdinalIgnoreCase)
            || uri.Scheme.Equals(Uri.UriSchemeHttp, StringComparison.OrdinalIgnoreCase);
    }

    public static bool IsSafeFileName(string? fileName)
    {
        if (string.IsNullOrWhiteSpace(fileName))
            return false;

        var trimmed = fileName.Trim();
        if (!string.Equals(trimmed, fileName, StringComparison.Ordinal))
            return false;

        if (trimmed is "." or "..")
            return false;

        if (trimmed.Contains('/', StringComparison.Ordinal)
            || trimmed.Contains('\\', StringComparison.Ordinal)
            || trimmed.Contains("..", StringComparison.Ordinal)
            || Path.IsPathRooted(trimmed))
        {
            return false;
        }

        var invalidChars = Path.GetInvalidFileNameChars();
        if (trimmed.IndexOfAny(invalidChars) >= 0)
            return false;

        return string.Equals(Path.GetFileName(trimmed), trimmed, StringComparison.Ordinal);
    }
}
