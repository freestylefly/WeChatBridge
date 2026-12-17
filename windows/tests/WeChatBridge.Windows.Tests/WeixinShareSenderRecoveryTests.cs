using System.IO.Compression;
using WeChatBridge.Windows.Core;

namespace WeChatBridge.Windows.Tests;

public sealed class WeixinShareSenderRecoveryTests : IDisposable
{
    private readonly string _root;

    public WeixinShareSenderRecoveryTests()
    {
        _root = Path.Combine(Path.GetTempPath(), $"wcb-recovery-{Guid.NewGuid():N}");
        Directory.CreateDirectory(_root);
    }

    public void Dispose()
    {
        try
        {
            if (Directory.Exists(_root))
                Directory.Delete(_root, recursive: true);
        }
        catch
        {
        }
    }

    [Fact]
    public void IsSampleFallbackPayloadDetectsExactSampleTextAndMetadata()
    {
        Assert.True(WeixinShareSenderRecovery.IsSampleFallbackPayload(
            null, null, WeixinShareSenderRecovery.SampleText));
        Assert.True(WeixinShareSenderRecovery.IsSampleFallbackPayload(
            WeixinShareSenderRecovery.SampleTitle,
            WeixinShareSenderRecovery.SampleDescription,
            null));
        Assert.False(WeixinShareSenderRecovery.IsSampleFallbackPayload(
            WeixinShareSenderRecovery.SampleTitle,
            "Different description",
            "User text"));
        Assert.False(WeixinShareSenderRecovery.IsSampleFallbackPayload(
            "Article title",
            "Some page",
            "https://example.com"));
        Assert.False(WeixinShareSenderRecovery.IsSampleFallbackPayload(null, null, null));
    }

    [Fact]
    public void DiscoverWeChatFilesRootsParsesDefaultAndCustomIniPaths()
    {
        var appData = Path.Combine(_root, "Roaming");
        var docs = Path.Combine(_root, "Documents");
        var customParent = Path.Combine(_root, "CustomData");
        var defaultFiles = Path.Combine(docs, "xwechat_files");
        var customFiles = Path.Combine(customParent, "xwechat_files");
        var configDir = Path.Combine(appData, "Tencent", "xwechat", "config");
        Directory.CreateDirectory(defaultFiles);
        Directory.CreateDirectory(customFiles);
        Directory.CreateDirectory(configDir);

        File.WriteAllText(Path.Combine(configDir, "default.ini"), "MyDocument:\n");
        File.WriteAllText(Path.Combine(configDir, "custom.ini"), customParent + "\n");
        File.WriteAllText(Path.Combine(configDir, "missing.ini"), Path.Combine(_root, "DoesNotExist") + "\n");

        var roots = WeixinShareSenderRecovery.DiscoverWeChatFilesRoots(appData, docs);

        Assert.Contains(defaultFiles, roots, StringComparer.OrdinalIgnoreCase);
        Assert.Contains(customFiles, roots, StringComparer.OrdinalIgnoreCase);
    }

    [Fact]
    public void FindRecentTempArchiveReturnsNewestValidZipWithinWindow()
    {
        var filesRoot = Path.Combine(_root, "xwechat_files");
        var tmpRecords = Path.Combine(filesRoot, "wxid_demo", "temp", "tmp_records");
        Directory.CreateDirectory(tmpRecords);

        var now = new DateTimeOffset(2026, 12, 8, 1, 20, 0, TimeSpan.Zero);
        var staleZip = CreateValidZip(Path.Combine(tmpRecords, "聊天记录_stale.zip"), now.AddSeconds(-45));
        var olderFreshZip = CreateValidZip(Path.Combine(tmpRecords, "聊天记录_older.zip"), now.AddSeconds(-6));
        var newestFreshZip = CreateValidZip(Path.Combine(tmpRecords, "聊天记录_newest.zip"), now.AddSeconds(-2));
        var corruptZip = Path.Combine(tmpRecords, "聊天记录_corrupt.zip");
        File.WriteAllText(corruptZip, "not-a-valid-zip-payload-at-all");
        File.SetLastWriteTimeUtc(corruptZip, now.AddSeconds(-1).UtcDateTime);

        var found = WeixinShareSenderRecovery.FindRecentTempArchive([filesRoot], now);

        Assert.Equal(newestFreshZip, found);
        Assert.NotEqual(staleZip, found);
        Assert.NotEqual(olderFreshZip, found);
    }

    [Fact]
    public void FindRecentTempArchiveReturnsNullWhenOnlyStaleArchivesExist()
    {
        var filesRoot = Path.Combine(_root, "xwechat_files");
        var tmpRecords = Path.Combine(filesRoot, "wxid_demo", "temp", "tmp_records");
        Directory.CreateDirectory(tmpRecords);

        var now = new DateTimeOffset(2026, 12, 8, 1, 20, 0, TimeSpan.Zero);
        CreateValidZip(Path.Combine(tmpRecords, "聊天记录_old.zip"), now.AddSeconds(-30));

        var found = WeixinShareSenderRecovery.FindRecentTempArchive([filesRoot], now);

        Assert.Null(found);
    }

    [Fact]
    public void IsOfficialWeixinShareSenderPathOnlyMatchesPluginLocation()
    {
        Assert.True(WeixinShareSenderRecovery.IsOfficialWeixinShareSenderPath(
            @"C:\Users\demo\AppData\Roaming\Tencent\xwechat\xplugin\plugins\WinWeixinShare\2007\extracted\shareSender.exe"));
        Assert.True(WeixinShareSenderRecovery.IsOfficialWeixinShareSenderPath(
            @"D:/Data/Tencent/xwechat/xplugin/plugins/WinWeixinShare/2008/extracted/SHARESENDER.EXE"));
        Assert.False(WeixinShareSenderRecovery.IsOfficialWeixinShareSenderPath(
            @"C:\Temp\shareSender.exe"));
        Assert.False(WeixinShareSenderRecovery.IsOfficialWeixinShareSenderPath(
            @"C:\Users\demo\AppData\Roaming\Tencent\xwechat\xplugin\plugins\WinWeixinShare\2007\extracted\WeixinShare.exe"));
        Assert.False(WeixinShareSenderRecovery.IsOfficialWeixinShareSenderPath(null));
    }

    private static string CreateValidZip(string path, DateTimeOffset writeTimeUtc)
    {
        using (var archive = ZipFile.Open(path, ZipArchiveMode.Create))
        {
            var entry = archive.CreateEntry("聊天记录.txt");
            using var writer = new StreamWriter(entry.Open());
            writer.WriteLine("demo chat line");
        }
        File.SetLastWriteTimeUtc(path, writeTimeUtc.UtcDateTime);
        return path;
    }
}
