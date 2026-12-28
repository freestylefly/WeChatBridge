using WeChatBridge.Windows.Services;

namespace WeChatBridge.Windows.AppTests;

/// <summary>T13: the release-metadata rules — parsing, versions, comparisons.</summary>
public class UpdateCheckerTests
{
    [Fact]
    public void ParseRelease_ValidPayload_ReadsTagAndUrl()
    {
        var release = UpdateChecker.ParseRelease(
            """{"tag_name":"v1.2.3","html_url":"https://github.com/freestylefly/WeChatBridge/releases/tag/v1.2.3"}""");

        Assert.NotNull(release);
        Assert.Equal("v1.2.3", release.Tag);
        Assert.Equal(new Version(1, 2, 3), release.Version);
        Assert.EndsWith("/releases/tag/v1.2.3", release.Url);
    }

    [Fact]
    public void ParseRelease_BareVersionTag_ParsesToo()
    {
        var release = UpdateChecker.ParseRelease(
            """{"tag_name":"1.2.3","html_url":"https://example.com/r"}""");

        Assert.NotNull(release);
        Assert.Equal(new Version(1, 2, 3), release.Version);
    }

    [Theory]
    [InlineData("not json")]
    [InlineData("{}")]
    [InlineData("""{"tag_name":"v1.2.3"}""")]
    [InlineData("""{"html_url":"https://example.com"}""")]
    [InlineData("""{"tag_name":"","html_url":"https://example.com"}""")]
    [InlineData("""{"tag_name":"nightly-20261003","html_url":"https://example.com"}""")]
    public void ParseRelease_MalformedPayload_ReturnsNull(string json) =>
        Assert.Null(UpdateChecker.ParseRelease(json));

    [Fact]
    public void IsNewer_ComparesAgainstCurrentBuild()
    {
        var current = UpdateChecker.Current;
        Assert.True(UpdateChecker.IsNewer(
            new UpdateChecker.ReleaseInfo("v-next", new Version(current.Major, current.Minor, current.Build + 1), "u")));
        Assert.False(UpdateChecker.IsNewer(
            new UpdateChecker.ReleaseInfo("v-same", current, "u")));
        Assert.False(UpdateChecker.IsNewer(
            new UpdateChecker.ReleaseInfo("v-old", new Version(0, 0, 0), "u")));
    }
}
