using WeChatBridge.Windows.Core.Updates;

namespace WeChatBridge.Windows.Tests.Updates;

public sealed class UpdateVersionTests
{
    [Theory]
    [InlineData("1.1.17", 1, 1, 17, 0, null, null)]
    [InlineData("v1.1.17", 1, 1, 17, 0, null, null)]
    [InlineData("V1.1.17", 1, 1, 17, 0, null, null)]
    [InlineData("1.1.17.0", 1, 1, 17, 0, null, null)]
    [InlineData("1.1.17.4", 1, 1, 17, 4, null, null)]
    [InlineData("1.1.17+abc1234", 1, 1, 17, 0, null, "abc1234")]
    [InlineData("1.1.17-beta.1", 1, 1, 17, 0, "beta.1", null)]
    [InlineData("v1.1.17.0-rc.2+sha.9f8e", 1, 1, 17, 0, "rc.2", "sha.9f8e")]
    public void ParsesValidVersions(
        string raw,
        int major,
        int minor,
        int patch,
        int revision,
        string? preRelease,
        string? buildMetadata)
    {
        Assert.True(UpdateVersion.TryParse(raw, out var version));
        Assert.Equal(major, version.Major);
        Assert.Equal(minor, version.Minor);
        Assert.Equal(patch, version.Patch);
        Assert.Equal(revision, version.Revision);
        Assert.Equal(preRelease, version.PreRelease);
        Assert.Equal(buildMetadata, version.BuildMetadata);
        Assert.Equal(preRelease is not null, version.IsPreRelease);
    }

    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData("   ")]
    [InlineData("v")]
    [InlineData("1")]
    [InlineData("1.1")]
    [InlineData("1.2.3.4.5")]
    [InlineData("1.x.0")]
    [InlineData("1.-1.0")]
    [InlineData("1.1.17-")]
    [InlineData("1.1.17+")]
    [InlineData("1.1.17-beta..1")]
    [InlineData("nightly-20261213")]
    public void RejectsInvalidVersions(string? raw)
    {
        Assert.False(UpdateVersion.TryParse(raw, out _));
        if (raw is not null)
            Assert.Throws<FormatException>(() => UpdateVersion.Parse(raw));
    }

    [Fact]
    public void ThreeAndFourSegmentZeroRevisionAreEqual()
    {
        var three = UpdateVersion.Parse("1.1.17");
        var four = UpdateVersion.Parse("1.1.17.0");
        var withBuild = UpdateVersion.Parse("v1.1.17+abc1234");

        Assert.Equal(three, four);
        Assert.True(three == four);
        Assert.False(three != four);
        Assert.Equal(0, three.CompareTo(four));
        Assert.Equal(three.GetHashCode(), four.GetHashCode());

        Assert.Equal(three, withBuild);
        Assert.Equal(three.GetHashCode(), withBuild.GetHashCode());
        Assert.Equal("1.1.17", four.ToString());
        Assert.Equal("1.1.17+abc1234", withBuild.ToFullString());
    }

    [Fact]
    public void NumericVersionOrderingIsStrict()
    {
        var v119 = UpdateVersion.Parse("1.1.9");
        var v1117 = UpdateVersion.Parse("1.1.17");
        var v11171 = UpdateVersion.Parse("1.1.17.1");
        var v1118 = UpdateVersion.Parse("1.1.18");
        var v120 = UpdateVersion.Parse("1.2.0");

        Assert.True(v1118 > v1117);
        Assert.True(v1117 > v119);
        Assert.True(v11171 > v1117);
        Assert.True(v1118 > v11171);
        Assert.True(v120 > v1118);
        Assert.True(v119 < v1117);
        Assert.True(v1117 <= UpdateVersion.Parse("1.1.17.0"));
        Assert.True(v1117 >= UpdateVersion.Parse("1.1.17.0"));
    }

    [Fact]
    public void StableVersionRanksHigherThanPreReleaseAndPreReleaseOrderFollowsSemVer()
    {
        var ordered = new[]
        {
            UpdateVersion.Parse("1.1.17-1"),
            UpdateVersion.Parse("1.1.17-alpha"),
            UpdateVersion.Parse("1.1.17-alpha.1"),
            UpdateVersion.Parse("1.1.17-beta.2"),
            UpdateVersion.Parse("1.1.17-beta.10"),
            UpdateVersion.Parse("1.1.17-rc.1"),
            UpdateVersion.Parse("1.1.17"),
            UpdateVersion.Parse("1.1.18-alpha.1"),
        };

        for (var i = 0; i < ordered.Length - 1; i++)
        {
            Assert.True(ordered[i] < ordered[i + 1], $"Expected {ordered[i]} < {ordered[i + 1]}");
            Assert.True(ordered[i + 1] > ordered[i], $"Expected {ordered[i + 1]} > {ordered[i]}");
        }
    }

    [Fact]
    public void ConvertsFromSystemVersion()
    {
        var v3 = UpdateVersion.FromSystemVersion(new Version(1, 1, 17));
        Assert.Equal(UpdateVersion.Parse("1.1.17"), v3);

        var v4 = UpdateVersion.FromSystemVersion(new Version(1, 1, 17, 3));
        Assert.Equal(UpdateVersion.Parse("1.1.17.3"), v4);
        Assert.Equal("1.1.17.3", v4.ToString());
    }
}
