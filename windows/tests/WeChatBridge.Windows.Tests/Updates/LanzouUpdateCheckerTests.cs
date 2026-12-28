using System.Net;
using WeChatBridge.Windows.Core.Updates;

namespace WeChatBridge.Windows.Tests.Updates;

public sealed class LanzouUpdateCheckerTests
{
    private const string SampleShareHtml = """
        <!DOCTYPE html>
        <html>
        <head><title>微信流 Windows</title></head>
        <body>
        <script type="text/javascript">
          // var ib999 = 'wrong_commented_t';
          var ib123 = '1734091200';
          var k456 = 'abcdef1234567890';
          function file() {
            $.ajax({
              type : 'post',
              url : '/filemoreajax.php?file=10523984',
              data : { 'lx':2, 'fid':10523984, 'uid':'3298123', 'pg':pgs, 'rep':'0', 't':ib123, 'k':k456, 'up':1, 'ls':1, 'pwd':pwd },
              dataType : 'json',
              success: function(msg) {}
            });
          }
        </script>
        </body>
        </html>
        """;

    [Theory]
    [InlineData("WeChatBridge-1.1.18-Windows-Setup.exe", "1.1.18")]
    [InlineData("WeChatBridge-1.1.18-Windows.exe", "1.1.18")]
    [InlineData("WeChatBridge-1.1.18-Windows-Setup.zip", "1.1.18")]
    [InlineData("wechatbridge-1.1.18-windows.zip", "1.1.18")]
    [InlineData("WeChatBridge-1.2.0.1-Windows-Setup.exe", "1.2.0.1")]
    [InlineData("WeChatBridge-1.2.0-beta.1-Windows-Setup.exe", "1.2.0-beta.1")]
    public void ParsesSupportedWindowsPackageFileNames(string fileName, string expectedVersion)
    {
        Assert.True(LanzouUpdateChecker.TryParsePackageFileName(fileName, out var version));
        Assert.Equal(UpdateVersion.Parse(expectedVersion), version);
    }

    [Theory]
    [InlineData("WeChatBridge-1.1.18-macOS.dmg")]
    [InlineData("README.txt")]
    [InlineData("WeChatBridge-invalid-Windows-Setup.exe")]
    [InlineData("WeChatBridge-1.1.18-Windows-Setup.msi")]
    public void IgnoresUnrelatedOrUnsupportedFileNames(string fileName)
    {
        Assert.False(LanzouUpdateChecker.TryParsePackageFileName(fileName, out _));
    }

    [Fact]
    public async Task QueriesFileMoreAjaxWithPasswordAndSelectsHighestVersion()
    {
        string? capturedFormBody = null;
        string? capturedReferer = null;

        var handler = new StubHttpMessageHandler(async (req, ct) =>
        {
            if (req.Method == HttpMethod.Get && req.RequestUri!.AbsoluteUri == UpdateSourceConfig.DefaultLanzouShareUrl)
                return StubHttpMessageHandler.HtmlResponse(SampleShareHtml);

            if (req.Method == HttpMethod.Post && req.RequestUri!.AbsolutePath.EndsWith("/filemoreajax.php", StringComparison.Ordinal))
            {
                capturedFormBody = await req.Content!.ReadAsStringAsync(ct);
                capturedReferer = req.Headers.Referrer?.AbsoluteUri;
                return StubHttpMessageHandler.JsonResponse("""
                {
                  "zt": 1,
                  "info": "sucess",
                  "text": [
                    { "id": "f1", "name_all": "WeChatBridge-1.1.9-Windows-Setup.zip", "size": "15.1 M", "time": "2026-10-01" },
                    { "id": "f2", "name_all": "WeChatBridge-1.1.18-Windows.zip", "size": "18.0 M", "time": "2026-12-13" },
                    { "id": "f3", "name_all": "WeChatBridge-1.1.18-Windows-Setup.exe", "size": "18.4 M", "time": "2026-12-13" },
                    { "id": "f4", "name_all": "WeChatBridge-1.1.17-Windows-Setup.exe", "size": "17.9 M", "time": "2026-12-01" },
                    { "id": "f5", "name_all": "使用说明.pdf", "size": "1.2 M", "time": "2026-12-01" }
                  ]
                }
                """);
            }

            return new HttpResponseMessage(HttpStatusCode.NotFound);
        });

        using var checker = new LanzouUpdateChecker(handler);
        var result = await checker.CheckLatestAsync();

        Assert.True(result.Succeeded);
        Assert.Equal(UpdateVersion.Parse("1.1.18"), result.Version);
        Assert.Equal("WeChatBridge-1.1.18-Windows-Setup.exe", result.FileName);
        Assert.Equal(UpdateSourceConfig.DefaultLanzouShareUrl, result.SharePageUrl);
        Assert.Equal("向明", result.Password);
        Assert.Equal("f3", result.FileId);
        Assert.Equal("18.4 M", result.FileSizeText);
        Assert.Equal(4, result.MatchedFileNames.Count);

        Assert.Equal(UpdateSourceConfig.DefaultLanzouShareUrl, capturedReferer);
        Assert.NotNull(capturedFormBody);
        Assert.Contains("fid=10523984", capturedFormBody, StringComparison.Ordinal);
        Assert.Contains("uid=3298123", capturedFormBody, StringComparison.Ordinal);
        Assert.Contains("t=1734091200", capturedFormBody, StringComparison.Ordinal);
        Assert.Contains("k=abcdef1234567890", capturedFormBody, StringComparison.Ordinal);
        Assert.Contains("pwd=" + Uri.EscapeDataString("向明"), capturedFormBody, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public async Task DetectsWafChallengeCleanlyWithoutCrashing()
    {
        const string wafHtml = "<html><script>var arg1='95CAAC8ADA04D154';document.cookie='acw_sc__v2=test';</script></html>";
        var handler = new StubHttpMessageHandler(_ => StubHttpMessageHandler.HtmlResponse(wafHtml));

        using var checker = new LanzouUpdateChecker(handler);
        var result = await checker.CheckLatestAsync();

        Assert.False(result.Succeeded);
        Assert.True(result.BlockedByWaf);
        Assert.Equal(UpdateSourceConfig.DefaultLanzouShareUrl, result.SharePageUrl);
        Assert.Single(handler.Requests);
    }

    [Fact]
    public async Task ReturnsFailureWhenLanzouRejectsPassword()
    {
        var handler = new StubHttpMessageHandler(req =>
        {
            if (req.Method == HttpMethod.Get)
                return StubHttpMessageHandler.HtmlResponse(SampleShareHtml);

            return StubHttpMessageHandler.JsonResponse("""{"zt":2,"info":"密码不正确"}""");
        });

        using var checker = new LanzouUpdateChecker(handler);
        var result = await checker.CheckLatestAsync(password: "wrong");

        Assert.False(result.Succeeded);
        Assert.False(result.BlockedByWaf);
        Assert.Contains("密码不正确", result.ErrorMessage, StringComparison.Ordinal);
    }
}
