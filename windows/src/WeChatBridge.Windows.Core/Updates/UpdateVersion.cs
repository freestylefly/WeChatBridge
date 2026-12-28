using System.Globalization;
using System.Text;

namespace WeChatBridge.Windows.Core.Updates;

/// <summary>
/// Strict semantic version supporting 3-segment (e.g. <c>1.1.17</c>) and
/// 4-segment (e.g. <c>1.1.17.0</c>) versions, optional leading <c>v</c>/<c>V</c>,
/// prerelease labels (<c>-beta.1</c>), and ignored build metadata (<c>+abc1234</c>).
/// </summary>
public readonly struct UpdateVersion : IComparable<UpdateVersion>, IComparable, IEquatable<UpdateVersion>
{
    public UpdateVersion(
        int major,
        int minor,
        int patch,
        int revision = 0,
        string? preRelease = null,
        string? buildMetadata = null)
    {
        ArgumentOutOfRangeException.ThrowIfNegative(major);
        ArgumentOutOfRangeException.ThrowIfNegative(minor);
        ArgumentOutOfRangeException.ThrowIfNegative(patch);
        ArgumentOutOfRangeException.ThrowIfNegative(revision);

        if (preRelease is not null && !IsValidPreRelease(preRelease))
            throw new FormatException($"Invalid prerelease label '{preRelease}'.");

        if (buildMetadata is not null && !IsValidBuildMetadata(buildMetadata))
            throw new FormatException($"Invalid build metadata '{buildMetadata}'.");

        Major = major;
        Minor = minor;
        Patch = patch;
        Revision = revision;
        PreRelease = string.IsNullOrEmpty(preRelease) ? null : preRelease;
        BuildMetadata = string.IsNullOrEmpty(buildMetadata) ? null : buildMetadata;
    }

    public int Major { get; }
    public int Minor { get; }
    public int Patch { get; }
    public int Revision { get; }
    public string? PreRelease { get; }
    public string? BuildMetadata { get; }
    public bool IsPreRelease => PreRelease is not null;

    public static UpdateVersion Parse(string input)
    {
        if (!TryParse(input, out var version))
            throw new FormatException($"Invalid version string '{input}'.");
        return version;
    }

    public static bool TryParse(string? input, out UpdateVersion version)
    {
        version = default;
        if (string.IsNullOrWhiteSpace(input))
            return false;

        var span = input.AsSpan().Trim();
        if (span.Length > 0 && (span[0] == 'v' || span[0] == 'V'))
            span = span[1..];

        if (span.IsEmpty)
            return false;

        string? buildMetadata = null;
        var plusIndex = span.IndexOf('+');
        if (plusIndex >= 0)
        {
            var buildSpan = span[(plusIndex + 1)..];
            if (!IsValidIdentifierList(buildSpan))
                return false;
            buildMetadata = buildSpan.ToString();
            span = span[..plusIndex];
        }

        string? preRelease = null;
        var dashIndex = span.IndexOf('-');
        if (dashIndex >= 0)
        {
            var preSpan = span[(dashIndex + 1)..];
            if (!IsValidIdentifierList(preSpan))
                return false;
            preRelease = preSpan.ToString();
            span = span[..dashIndex];
        }

        if (span.IsEmpty)
            return false;

        Span<int> parts = stackalloc int[4];
        var partCount = 0;
        var remaining = span;

        while (true)
        {
            var dotIndex = remaining.IndexOf('.');
            var segment = dotIndex >= 0 ? remaining[..dotIndex] : remaining;
            if (segment.IsEmpty || partCount >= 4 || !TryParseNonNegativeAsciiInt(segment, out var value))
                return false;

            parts[partCount++] = value;
            if (dotIndex < 0)
                break;

            remaining = remaining[(dotIndex + 1)..];
        }

        if (partCount is not (3 or 4))
            return false;

        version = new UpdateVersion(
            parts[0],
            parts[1],
            parts[2],
            partCount == 4 ? parts[3] : 0,
            preRelease,
            buildMetadata);
        return true;
    }

    public static UpdateVersion FromSystemVersion(Version version)
    {
        ArgumentNullException.ThrowIfNull(version);
        var major = Math.Max(0, version.Major);
        var minor = Math.Max(0, version.Minor);
        var patch = Math.Max(0, version.Build);
        var revision = Math.Max(0, version.Revision);
        return new UpdateVersion(major, minor, patch, revision);
    }

    public static bool TryParseInformationalVersion(string? informationalVersion, out UpdateVersion version) =>
        TryParse(informationalVersion, out version);

    public int CompareTo(UpdateVersion other)
    {
        var cmp = Major.CompareTo(other.Major);
        if (cmp != 0) return cmp;

        cmp = Minor.CompareTo(other.Minor);
        if (cmp != 0) return cmp;

        cmp = Patch.CompareTo(other.Patch);
        if (cmp != 0) return cmp;

        cmp = Revision.CompareTo(other.Revision);
        if (cmp != 0) return cmp;

        return ComparePreRelease(PreRelease, other.PreRelease);
    }

    public int CompareTo(object? obj)
    {
        if (obj is null) return 1;
        if (obj is UpdateVersion other) return CompareTo(other);
        throw new ArgumentException($"Object must be of type {nameof(UpdateVersion)}.", nameof(obj));
    }

    public bool Equals(UpdateVersion other) => CompareTo(other) == 0;

    public override bool Equals(object? obj) => obj is UpdateVersion other && Equals(other);

    public override int GetHashCode()
    {
        var hash = new HashCode();
        hash.Add(Major);
        hash.Add(Minor);
        hash.Add(Patch);
        hash.Add(Revision);

        if (PreRelease is not null)
        {
            foreach (var identifier in PreRelease.Split('.'))
            {
                if (TryParseNonNegativeAsciiInt(identifier.AsSpan(), out var numeric))
                    hash.Add(numeric);
                else
                    hash.Add(identifier, StringComparer.Ordinal);
            }
        }

        return hash.ToHashCode();
    }

    /// <summary>
    /// Canonical version string without build metadata (omits trailing <c>.0</c> revision).
    /// </summary>
    public override string ToString()
    {
        var sb = new StringBuilder();
        sb.Append(Major.ToString(CultureInfo.InvariantCulture))
          .Append('.')
          .Append(Minor.ToString(CultureInfo.InvariantCulture))
          .Append('.')
          .Append(Patch.ToString(CultureInfo.InvariantCulture));
        if (Revision != 0)
            sb.Append('.').Append(Revision.ToString(CultureInfo.InvariantCulture));
        if (PreRelease is not null)
            sb.Append('-').Append(PreRelease);
        return sb.ToString();
    }

    /// <summary>
    /// Full version string including build metadata when present.
    /// </summary>
    public string ToFullString() =>
        BuildMetadata is null ? ToString() : $"{ToString()}+{BuildMetadata}";

    public static bool operator ==(UpdateVersion left, UpdateVersion right) => left.Equals(right);
    public static bool operator !=(UpdateVersion left, UpdateVersion right) => !left.Equals(right);
    public static bool operator <(UpdateVersion left, UpdateVersion right) => left.CompareTo(right) < 0;
    public static bool operator <=(UpdateVersion left, UpdateVersion right) => left.CompareTo(right) <= 0;
    public static bool operator >(UpdateVersion left, UpdateVersion right) => left.CompareTo(right) > 0;
    public static bool operator >=(UpdateVersion left, UpdateVersion right) => left.CompareTo(right) >= 0;

    private static int ComparePreRelease(string? left, string? right)
    {
        if (left is null && right is null) return 0;
        // Stable release always has higher precedence than any prerelease of the same version core.
        if (left is null) return 1;
        if (right is null) return -1;

        var leftParts = left.Split('.');
        var rightParts = right.Split('.');
        var count = Math.Min(leftParts.Length, rightParts.Length);

        for (var i = 0; i < count; i++)
        {
            var l = leftParts[i];
            var r = rightParts[i];
            var lIsNum = TryParseNonNegativeAsciiInt(l.AsSpan(), out var lNum);
            var rIsNum = TryParseNonNegativeAsciiInt(r.AsSpan(), out var rNum);

            int cmp;
            if (lIsNum && rIsNum)
                cmp = lNum.CompareTo(rNum);
            else if (lIsNum)
                cmp = -1; // Per SemVer 2.0.0: numeric identifiers have lower precedence than non-numeric.
            else if (rIsNum)
                cmp = 1;
            else
                cmp = string.CompareOrdinal(l, r);

            if (cmp != 0)
                return cmp;
        }

        return leftParts.Length.CompareTo(rightParts.Length);
    }

    private static bool TryParseNonNegativeAsciiInt(ReadOnlySpan<char> segment, out int value)
    {
        value = 0;
        if (segment.IsEmpty)
            return false;

        foreach (var ch in segment)
        {
            if (ch is < '0' or > '9')
                return false;
        }

        return int.TryParse(segment, NumberStyles.None, CultureInfo.InvariantCulture, out value);
    }

    private static bool IsValidPreRelease(string value) =>
        value.Length == 0 || IsValidIdentifierList(value.AsSpan());

    private static bool IsValidBuildMetadata(string value) =>
        value.Length == 0 || IsValidIdentifierList(value.AsSpan());

    private static bool IsValidIdentifierList(ReadOnlySpan<char> span)
    {
        if (span.IsEmpty)
            return false;

        var remaining = span;
        while (true)
        {
            var dotIndex = remaining.IndexOf('.');
            var segment = dotIndex >= 0 ? remaining[..dotIndex] : remaining;
            if (segment.IsEmpty)
                return false;

            foreach (var ch in segment)
            {
                if (!IsAsciiAlphaNumericOrDash(ch))
                    return false;
            }

            if (dotIndex < 0)
                return true;

            remaining = remaining[(dotIndex + 1)..];
        }
    }

    private static bool IsAsciiAlphaNumericOrDash(char ch) =>
        ch is (>= '0' and <= '9') or (>= 'a' and <= 'z') or (>= 'A' and <= 'Z') or '-';
}
