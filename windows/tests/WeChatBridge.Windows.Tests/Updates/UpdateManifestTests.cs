using WeChatBridge.Windows.Core.Updates;

namespace WeChatBridge.Windows.Tests.Updates;

public sealed class UpdateManifestTests
{
    [Fact]
    public void ParsesCamelCaseAndCaseInsensitiveManifestJson()
    {
        const string json = """
        {
          "schemaVersion": 1,
          "version": "1.1.18",
          "tag": "v1.1.18",
          "publishedAt": "2026-12-13T12:00:00Z",
          "notes": "新增自动更新支持",
          "minimumOsBuild": 19041,
          "installer": {
            "fileName": "WeChatBridge-1.1.18-Windows-Setup.exe",
            "size": 12345678,
            "sha256": "0123456789ABCDEF0123456789abcdef0123456789abcdef0123456789abcdef",
            "urls": [
              "https://cnb.cool/freestylefly/WeChatBridge-Releases/-/releases/download/v1.1.18/WeChatBridge-1.1.18-Windows-Setup.exe",
              "https://github.com/freestylefly/WeChatBridge/releases/download/v1.1.18/WeChatBridge-1.1.18-Windows-Setup.exe"
            ]
          }
        }
        """;

        var manifest = UpdateManifest.Parse(json);
        Assert.Equal(1, manifest.SchemaVersion);
        Assert.Equal("1.1.18", manifest.Version);
        Assert.Equal("v1.1.18", manifest.Tag);
        Assert.Equal(new DateTimeOffset(2026, 12, 13, 12, 0, 0, TimeSpan.Zero), manifest.PublishedAt);
        Assert.Equal("新增自动更新支持", manifest.Notes);
        Assert.Equal(19041, manifest.MinimumOsBuild);
        Assert.True(manifest.HasExeInstaller);
        Assert.True(manifest.TryGetVersion(out var ver));
        Assert.Equal(UpdateVersion.Parse("1.1.18"), ver);
        Assert.Equal(2, manifest.Installer!.Urls.Count);

        // Round-trip
        var serialized = manifest.ToJson();
        Assert.Contains("\"schemaVersion\"", serialized, StringComparison.Ordinal);
        var roundTripped = UpdateManifest.Parse(serialized);
        Assert.Equal(manifest.Version, roundTripped.Version);
        Assert.Equal(manifest.Installer.Sha256, roundTripped.Installer!.Sha256);

        // Case-insensitive keys
        var pascalJson = serialized
            .Replace("\"schemaVersion\"", "\"SchemaVersion\"", StringComparison.Ordinal)
            .Replace("\"fileName\"", "\"FileName\"", StringComparison.Ordinal)
            .Replace("\"sha256\"", "\"SHA256\"", StringComparison.Ordinal);
        var parsedPascal = UpdateManifest.Parse(pascalJson);
        Assert.Equal("1.1.18", parsedPascal.Version);
        Assert.Equal("WeChatBridge-1.1.18-Windows-Setup.exe", parsedPascal.Installer!.FileName);
    }

    [Fact]
    public void RejectsInvalidSchemaVersionVersionSha256FileNameAndUrls()
    {
        var valid = TestUpdateHelpers.CreateValidManifest();

        Assert.False((valid with { SchemaVersion = 2 }).TryValidate(out _));
        Assert.False((valid with { Version = "not-a-version" }).TryValidate(out _));
        Assert.False((valid with { Tag = "   " }).TryValidate(out _));
        Assert.False((valid with { MinimumOsBuild = 0 }).TryValidate(out _));
        Assert.False((valid with { Installer = null }).TryValidate(out _));
        Assert.False((valid with { Installer = valid.Installer! with { Size = 0 } }).TryValidate(out _));
        Assert.False((valid with { Installer = valid.Installer! with { Sha256 = "abc123" } }).TryValidate(out _));
        Assert.False((valid with { Installer = valid.Installer! with { Sha256 = new string('z', 64) } }).TryValidate(out _));
        Assert.False((valid with { Installer = valid.Installer! with { Urls = [] } }).TryValidate(out _));
        Assert.False((valid with { Installer = valid.Installer! with { Urls = ["ftp://example.com/a.exe"] } }).TryValidate(out _));
        Assert.False((valid with { Installer = valid.Installer! with { Urls = ["file:///C:/setup.exe"] } }).TryValidate(out _));
        Assert.False((valid with { Installer = valid.Installer! with { FileName = "..\\evil.exe" } }).TryValidate(out _));
        Assert.False((valid with { Installer = valid.Installer! with { FileName = "sub/setup.exe" } }).TryValidate(out _));

        Assert.Throws<InvalidDataException>(() => UpdateManifest.Parse("{ not json"));
        Assert.Throws<InvalidDataException>(() => UpdateManifest.Parse(""));
    }

    [Fact]
    public void HasExeInstallerIsFalseForZipPackage()
    {
        var zipManifest = TestUpdateHelpers.CreateValidManifest(fileName: "WeChatBridge-1.1.18-Windows-Setup.zip");
        Assert.True(zipManifest.TryValidate(out _));
        Assert.False(zipManifest.HasExeInstaller);
    }
}
