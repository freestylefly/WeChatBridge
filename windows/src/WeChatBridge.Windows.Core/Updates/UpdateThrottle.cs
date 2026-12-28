namespace WeChatBridge.Windows.Core.Updates;

/// <summary>
/// Pure 24-hour throttling helper for automatic background update checks.
/// </summary>
public static class UpdateThrottle
{
    public static readonly TimeSpan DefaultInterval = TimeSpan.FromHours(24);

    public static bool ShouldAutoCheck(
        bool autoCheckEnabled,
        DateTimeOffset? lastCheckUtc,
        DateTimeOffset nowUtc,
        TimeSpan? interval = null)
    {
        var effectiveInterval = interval ?? DefaultInterval;
        if (effectiveInterval < TimeSpan.Zero)
            throw new ArgumentOutOfRangeException(nameof(interval), "Throttle interval must be non-negative.");

        if (!autoCheckEnabled)
            return false;

        if (lastCheckUtc is null)
            return true;

        return (nowUtc - lastCheckUtc.Value) >= effectiveInterval;
    }

    public static DateTimeOffset? NextAutoCheckUtc(
        bool autoCheckEnabled,
        DateTimeOffset? lastCheckUtc,
        DateTimeOffset nowUtc,
        TimeSpan? interval = null)
    {
        var effectiveInterval = interval ?? DefaultInterval;
        if (effectiveInterval < TimeSpan.Zero)
            throw new ArgumentOutOfRangeException(nameof(interval), "Throttle interval must be non-negative.");

        if (!autoCheckEnabled)
            return null;

        if (lastCheckUtc is null)
            return nowUtc;

        return lastCheckUtc.Value + effectiveInterval;
    }
}
