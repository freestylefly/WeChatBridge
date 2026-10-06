using System.Text.Json;
using WeChatBridge.Windows.Core;

namespace WeChatBridge.Windows.Tests;

/// <summary>
/// manifest.json lives in a same-user-writable directory, so a forged
/// <c>relativePath</c> must never let the app treat files outside the batch
/// directory as shared items — they would be copyable, deliverable and
/// deletable through the history UI.
/// </summary>
public sealed class InboxConfinementTests
{
    [Fact]
    public async Task ReadyBatchSkipsManifestItemsWhosePathsEscapeTheBatchDirectory()
    {
        using var fixture = new TempInbox();
        var source = fixture.WriteSource("聊天记录.zip", "zip");
        var committed = await InboxWriter.CommitAsync(
            fixture.Paths,
            [new InboxSourceFile(source, "聊天记录.zip", "application/zip", 0, 0)]);

        // Forge a manifest: one legitimate item plus four escape attempts that
        // all point at a file which exists outside the batch directory.
        var outside = Path.Combine(fixture.Root, "outside.txt");
        await File.WriteAllTextAsync(outside, "outside");
        var forged = committed.Manifest with
        {
            Items = committed.Manifest.Items.Concat(
            [
                new ManifestItem(Guid.NewGuid(), "escape-a", "../../outside.txt", "text/plain", 7, 1, 0),
                new ManifestItem(Guid.NewGuid(), "escape-b", "..\\..\\outside.txt", "text/plain", 7, 2, 0),
                new ManifestItem(Guid.NewGuid(), "escape-c", "files/../../outside.txt", "text/plain", 7, 3, 0),
                new ManifestItem(Guid.NewGuid(), "escape-d", outside.Replace('\\', '/'), "text/plain", 7, 4, 0),
            ]).ToList(),
        };
        await File.WriteAllTextAsync(
            Path.Combine(committed.BatchDirectory, "manifest.json"),
            JsonSerializer.Serialize(forged, BatchManifest.JsonOptions));

        var batch = new InboxReader(fixture.Paths).LoadBatches().Single();

        var item = Assert.Single(batch.Items);
        Assert.Equal("聊天记录.zip", item.DisplayName);
        Assert.StartsWith(committed.BatchDirectory, item.FullPath, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public async Task ReadyBatchDropsEntirelyWhenOnlyTraversingItemsRemain()
    {
        using var fixture = new TempInbox();
        var source = fixture.WriteSource("聊天记录.zip", "zip");
        var committed = await InboxWriter.CommitAsync(
            fixture.Paths,
            [new InboxSourceFile(source, "聊天记录.zip", "application/zip", 0, 0)]);

        var forged = committed.Manifest with
        {
            Items = [new ManifestItem(Guid.NewGuid(), "escape", "../../outside.txt", "text/plain", 1, 0, 0)],
        };
        await File.WriteAllTextAsync(
            Path.Combine(committed.BatchDirectory, "manifest.json"),
            JsonSerializer.Serialize(forged, BatchManifest.JsonOptions));

        // A batch whose every item resolves outside is skipped like an unreadable one.
        Assert.Empty(new InboxReader(fixture.Paths).LoadBatches());
    }

    [Theory]
    [InlineData("files/a.zip", true)]
    [InlineData("files/sub/dir/a.zip", true)]
    [InlineData("a.zip", true)]
    [InlineData("../a.zip", false)]
    [InlineData("..\\a.zip", false)]
    [InlineData("files/../../a.zip", false)]
    [InlineData("files/./../a.zip", true)] // files/a.zip after normalisation
    [InlineData("", false)]               // resolves to the directory itself
    public void TryResolveItemPathConfinesToTheBatchDirectory(string relative, bool inside)
    {
        var batchDir = Path.Combine(Path.GetTempPath(), "wcb-confine-" + Guid.NewGuid().ToString("N"));

        var resolved = InboxReader.TryResolveItemPath(batchDir, relative);

        Assert.Equal(inside, resolved is not null);
        if (resolved is not null)
            Assert.StartsWith(
                Path.GetFullPath(batchDir) + Path.DirectorySeparatorChar,
                resolved,
                StringComparison.OrdinalIgnoreCase);
    }
}
