using WeChatBridge.Windows.Core.Updates;

namespace WeChatBridge.Windows.Tests.Updates;

public sealed class UpdateSourceConfigTests
{
    [Fact]
    public void DefaultEndpointsUseLoginFreeCnbAndExpectedDefaults()
    {
        var config = UpdateSourceConfig.Resolve(getEnvironmentVariable: _ => null);

        Assert.Null(config.CustomFeedUrl);
        Assert.Equal("freestylefly/WeChatBridge-Releases", config.CnbRepo);
        Assert.Equal(
            "https://cnb.cool/freestylefly/WeChatBridge-Releases/-/releases/latest/download/windows-latest.json",
            config.CnbManifestUrl);
        Assert.DoesNotContain("api.cnb.cool", config.CnbManifestUrl, StringComparison.OrdinalIgnoreCase);

        Assert.Equal(
            "https://github.com/freestylefly/WeChatBridge/releases/latest/download/windows-latest.json",
            config.GitHubManifestUrl);
        Assert.Equal("https://wwbsr.lanzout.com/b0umjur8h", config.LanzouShareUrl);
        Assert.Equal("向明", config.LanzouPassword);

        var installerUrl = UpdateSourceConfig.BuildCnbInstallerUrl(
            config.CnbRepo,
            "v1.1.18",
            "WeChatBridge-1.1.18-Windows-Setup.exe");
        Assert.Equal(
            "https://cnb.cool/freestylefly/WeChatBridge-Releases/-/releases/download/v1.1.18/WeChatBridge-1.1.18-Windows-Setup.exe",
            installerUrl);
        Assert.DoesNotContain("api.cnb.cool", installerUrl, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void ResolvesPrecedenceEnvOverSettingsOverDefault()
    {
        // Settings overrides default
        var fromSettings = UpdateSourceConfig.Resolve(
            settingsCnbRepo: "myorg/custom-releases",
            customFeedUrl: "https://mirror.example.com/latest.json",
            getEnvironmentVariable: _ => null);

        Assert.Equal("myorg/custom-releases", fromSettings.CnbRepo);
        Assert.Equal(
            "https://cnb.cool/myorg/custom-releases/-/releases/latest/download/windows-latest.json",
            fromSettings.CnbManifestUrl);
        Assert.Equal("https://mirror.example.com/latest.json", fromSettings.CustomFeedUrl);

        // Environment overrides settings
        var env = new Dictionary<string, string?>
        {
            [UpdateSourceConfig.CnbRepoEnvVar] = "/envorg/env-releases/",
            [UpdateSourceConfig.FeedUrlEnvVar] = "https://env.example.com/windows-latest.json",
        };
        var fromEnv = UpdateSourceConfig.Resolve(
            settingsCnbRepo: "myorg/custom-releases",
            customFeedUrl: "https://mirror.example.com/latest.json",
            getEnvironmentVariable: key => env.TryGetValue(key, out var val) ? val : null);

        Assert.Equal("envorg/env-releases", fromEnv.CnbRepo);
        Assert.Equal("https://env.example.com/windows-latest.json", fromEnv.CustomFeedUrl);

        // Invalid env repo falls back cleanly to settings
        var badEnv = new Dictionary<string, string?>
        {
            [UpdateSourceConfig.CnbRepoEnvVar] = "not-a-repo",
        };
        var fallback = UpdateSourceConfig.Resolve(
            settingsCnbRepo: "myorg/custom-releases",
            getEnvironmentVariable: key => badEnv.TryGetValue(key, out var val) ? val : null);

        Assert.Equal("myorg/custom-releases", fallback.CnbRepo);
    }
}
