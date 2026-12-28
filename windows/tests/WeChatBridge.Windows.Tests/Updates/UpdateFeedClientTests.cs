using System.Net;
using WeChatBridge.Windows.Core.Updates;

namespace WeChatBridge.Windows.Tests.Updates;

public sealed class UpdateFeedClientTests
{
    [Fact]
    public async Task CustomFeedHasHighestPriorityAndSkipsOtherSourcesOnSuccess()
    {
        var customUrl = "https://custom.example.com/windows-latest.json";
        var manifest = TestUpdateHelpers.CreateValidManifest(version: "1.1.19", notes: "Custom release");

        var handler = new StubHttpMessageHandler(req =>
        {
            if (req.RequestUri!.AbsoluteUri == customUrl)
                return StubHttpMessageHandler.JsonResponse(manifest.ToJson());

            throw new InvalidOperationException($"Unexpected fallback call to {req.RequestUri}");
        });

        var config = UpdateSourceConfig.Resolve(customFeedUrl: customUrl, getEnvironmentVariable: _ => null);
        using var client = new UpdateFeedClient(config, handler);

        var result = await client.CheckForUpdateAsync("1.1.17", currentOsBuild: 22631);

        Assert.Equal(UpdateCheckStatus.UpdateAvailable, result.Status);
        Assert.Equal(UpdateSourceKind.CustomFeed, result.Source);
        Assert.Equal(UpdateVersion.Parse("1.1.19"), result.AvailableVersion);
        Assert.True(result.CanDirectInstall);
        Assert.Equal("Custom release", result.ReleaseNotes);
        Assert.NotNull(result.Manifest);
        Assert.Single(result.AttemptedSources);
        Assert.True(result.AttemptedSources[0].Succeeded);
    }

    [Fact]
    public async Task CustomFeedFailureRespectsFallbackConfiguration()
    {
        var customUrl = "https://custom.example.com/windows-latest.json";
        var cnbManifest = TestUpdateHelpers.CreateValidManifest(version: "1.1.18");

        var handler = new StubHttpMessageHandler(req =>
        {
            if (req.RequestUri!.AbsoluteUri == customUrl)
                return new HttpResponseMessage(HttpStatusCode.NotFound);
            if (req.RequestUri.Host == "cnb.cool")
                return StubHttpMessageHandler.JsonResponse(cnbManifest.ToJson());
            return new HttpResponseMessage(HttpStatusCode.NotFound);
        });

        // Fallback disabled
        var noFallbackConfig = UpdateSourceConfig.Resolve(
            customFeedUrl: customUrl,
            getEnvironmentVariable: _ => null,
            fallbackOnCustomFeedFailure: false);
        using (var strictClient = new UpdateFeedClient(noFallbackConfig, handler))
        {
            var failed = await strictClient.CheckForUpdateAsync("1.1.17");
            Assert.Equal(UpdateCheckStatus.Failed, failed.Status);
            Assert.Single(failed.AttemptedSources);
            Assert.Equal(UpdateSourceKind.CustomFeed, failed.AttemptedSources[0].Source);
        }

        // Fallback enabled -> degrades to CNB
        var fallbackConfig = UpdateSourceConfig.Resolve(
            customFeedUrl: customUrl,
            getEnvironmentVariable: _ => null,
            fallbackOnCustomFeedFailure: true);
        using (var fallbackClient = new UpdateFeedClient(fallbackConfig, handler))
        {
            var ok = await fallbackClient.CheckForUpdateAsync("1.1.17");
            Assert.Equal(UpdateCheckStatus.UpdateAvailable, ok.Status);
            Assert.Equal(UpdateSourceKind.Cnb, ok.Source);
            Assert.Equal(2, ok.AttemptedSources.Count);
            Assert.False(ok.AttemptedSources[0].Succeeded);
            Assert.True(ok.AttemptedSources[1].Succeeded);
        }
    }

    [Fact]
    public async Task DegradesFromCnbToGitHubWhenCnbFails()
    {
        var githubManifest = TestUpdateHelpers.CreateValidManifest(version: "1.1.18", notes: "From GitHub");

        var handler = new StubHttpMessageHandler(req =>
        {
            if (req.RequestUri!.Host == "cnb.cool")
                return new HttpResponseMessage(HttpStatusCode.ServiceUnavailable);
            if (req.RequestUri.Host == "github.com")
                return StubHttpMessageHandler.JsonResponse(githubManifest.ToJson());
            return new HttpResponseMessage(HttpStatusCode.NotFound);
        });

        var config = UpdateSourceConfig.Resolve(getEnvironmentVariable: _ => null);
        using var client = new UpdateFeedClient(config, handler);

        var result = await client.CheckForUpdateAsync("1.1.17");

        Assert.Equal(UpdateCheckStatus.UpdateAvailable, result.Status);
        Assert.Equal(UpdateSourceKind.GitHub, result.Source);
        Assert.True(result.CanDirectInstall);
        Assert.Equal("https://github.com/freestylefly/WeChatBridge/releases/tag/v1.1.18", result.DownloadPageUrl);
        Assert.Equal(2, result.AttemptedSources.Count);
        Assert.Equal(UpdateSourceKind.Cnb, result.AttemptedSources[0].Source);
        Assert.False(result.AttemptedSources[0].Succeeded);
        Assert.Equal(UpdateSourceKind.GitHub, result.AttemptedSources[1].Source);
        Assert.True(result.AttemptedSources[1].Succeeded);
    }

    [Fact]
    public async Task DegradesToLanzouWhenCnbAndGitHubFailAndDisablesDirectInstall()
    {
        const string lanzouHtml = """
            <script>
              var t1 = '1700000001';
              var k1 = 'abc999';
              $.ajax({ url: '/filemoreajax.php', data: { 'lx':2, 'fid':12345, 'uid':'9988', 't':t1, 'k':k1, 'rep':'0', 'up':1, 'ls':1, 'pwd':pwd } });
            </script>
            """;

        var handler = new StubHttpMessageHandler(req =>
        {
            if (req.RequestUri!.Host == "cnb.cool")
                return new HttpResponseMessage(HttpStatusCode.NotFound);
            if (req.RequestUri.Host == "github.com")
                throw new HttpRequestException("Connection reset");
            if (req.RequestUri.Host.EndsWith("lanzout.com", StringComparison.OrdinalIgnoreCase))
            {
                if (req.Method == HttpMethod.Get)
                    return StubHttpMessageHandler.HtmlResponse(lanzouHtml);
                return StubHttpMessageHandler.JsonResponse("""
                {
                  "zt": 1,
                  "text": [
                    { "id": "a1", "name_all": "WeChatBridge-1.1.20-Windows-Setup.exe" }
                  ]
                }
                """);
            }

            return new HttpResponseMessage(HttpStatusCode.NotFound);
        });

        var config = UpdateSourceConfig.Resolve(getEnvironmentVariable: _ => null);
        using var client = new UpdateFeedClient(config, handler);

        var result = await client.CheckForUpdateAsync("1.1.17");

        Assert.Equal(UpdateCheckStatus.UpdateAvailable, result.Status);
        Assert.Equal(UpdateSourceKind.Lanzou, result.Source);
        Assert.Equal(UpdateVersion.Parse("1.1.20"), result.AvailableVersion);
        Assert.Null(result.Manifest);
        Assert.False(result.CanDirectInstall);
        Assert.Equal(UpdateSourceConfig.DefaultLanzouShareUrl, result.DownloadPageUrl);
        Assert.Equal("向明", result.LanzouPassword);
        Assert.Equal(3, result.AttemptedSources.Count);
    }

    [Fact]
    public async Task ReportsUpToDateAndMinimumOsBuildIncompatibility()
    {
        var manifest = TestUpdateHelpers.CreateValidManifest(version: "1.1.18", minimumOsBuild: 22000);
        var handler = new StubHttpMessageHandler(_ => StubHttpMessageHandler.JsonResponse(manifest.ToJson()));
        var config = UpdateSourceConfig.Resolve(getEnvironmentVariable: _ => null);
        using var client = new UpdateFeedClient(config, handler);

        var upToDate = await client.CheckForUpdateAsync("1.1.18.0");
        Assert.Equal(UpdateCheckStatus.UpToDate, upToDate.Status);
        Assert.Equal(UpdateSourceKind.Cnb, upToDate.Source);

        var oldOs = await client.CheckForUpdateAsync("1.1.17", currentOsBuild: 19041);
        Assert.Equal(UpdateCheckStatus.UpdateAvailable, oldOs.Status);
        Assert.False(oldOs.IsOsCompatible);
        Assert.False(oldOs.CanDirectInstall);
        Assert.Equal(22000, oldOs.MinimumOsBuild);
    }

    [Fact]
    public async Task ReturnsFailedWithAllAttemptedSourcesWhenEverySourceFails()
    {
        var handler = new StubHttpMessageHandler(_ => new HttpResponseMessage(HttpStatusCode.BadGateway));
        var config = UpdateSourceConfig.Resolve(getEnvironmentVariable: _ => null);
        using var client = new UpdateFeedClient(config, handler);

        var result = await client.CheckForUpdateAsync("1.1.17");

        Assert.Equal(UpdateCheckStatus.Failed, result.Status);
        Assert.Null(result.Source);
        Assert.False(result.CanDirectInstall);
        Assert.Equal(3, result.AttemptedSources.Count);
        Assert.False(string.IsNullOrWhiteSpace(result.ErrorMessage));
    }
}
