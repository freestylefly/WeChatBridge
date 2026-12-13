using WeChatBridge.Windows.Core.Updates;

namespace WeChatBridge.Windows.Tests.Updates;

public sealed class UpdateThrottleTests
{
    [Fact]
    public void EnforcesAutoCheckToggleAnd24HourDefaultInterval()
    {
        var now = new DateTimeOffset(2026, 12, 13, 12, 0, 0, TimeSpan.Zero);

        Assert.False(UpdateThrottle.ShouldAutoCheck(autoCheckEnabled: false, lastCheckUtc: null, nowUtc: now));
        Assert.False(UpdateThrottle.ShouldAutoCheck(autoCheckEnabled: false, lastCheckUtc: now - TimeSpan.FromDays(7), nowUtc: now));

        Assert.True(UpdateThrottle.ShouldAutoCheck(autoCheckEnabled: true, lastCheckUtc: null, nowUtc: now));
        Assert.False(UpdateThrottle.ShouldAutoCheck(autoCheckEnabled: true, lastCheckUtc: now - TimeSpan.FromHours(23).Add(TimeSpan.FromMinutes(59)), nowUtc: now));
        Assert.True(UpdateThrottle.ShouldAutoCheck(autoCheckEnabled: true, lastCheckUtc: now - TimeSpan.FromHours(24), nowUtc: now));
        Assert.True(UpdateThrottle.ShouldAutoCheck(autoCheckEnabled: true, lastCheckUtc: now - TimeSpan.FromHours(36), nowUtc: now));

        // Custom interval
        Assert.False(UpdateThrottle.ShouldAutoCheck(true, now - TimeSpan.FromMinutes(59), now, TimeSpan.FromHours(1)));
        Assert.True(UpdateThrottle.ShouldAutoCheck(true, now - TimeSpan.FromHours(1), now, TimeSpan.FromHours(1)));

        // NextAutoCheckUtc
        Assert.Null(UpdateThrottle.NextAutoCheckUtc(false, now, now));
        Assert.Equal(now, UpdateThrottle.NextAutoCheckUtc(true, null, now));
        Assert.Equal(now + TimeSpan.FromHours(24), UpdateThrottle.NextAutoCheckUtc(true, now, now));

        // Negative interval rejected
        Assert.Throws<ArgumentOutOfRangeException>(() =>
            UpdateThrottle.ShouldAutoCheck(true, now, now, TimeSpan.FromSeconds(-1)));
    }
}
