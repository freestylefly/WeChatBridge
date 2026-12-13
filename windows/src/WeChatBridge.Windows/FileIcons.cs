using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Windows.Data;
using System.Windows.Media;
using WeChatBridge.Windows.Core;

namespace WeChatBridge.Windows;

/// <summary>
/// The real file icons the 记录 rows show — the Windows port of macOS
/// <c>IconCache</c> (Design/Components.swift), which asks Launch Services
/// (<c>NSWorkspace.icon(forFile:)</c>) for the Finder icon of a batch's first
/// file. Here the answer comes from <c>SHGetFileInfo</c> (via
/// <see cref="AppLogos.ShellIcon"/>): the shell icon for the path itself, so a
/// .zip draws the archive icon Explorer would.
///
/// Icons are cached in memory keyed by file extension — the same granularity
/// the macOS cache uses (<c>url.pathExtension</c>), which is what keeps every
/// 聊天记录.zip row identical and makes the lookup cheap after the first row.
/// </summary>
public static class FileIcons
{
    private static readonly ConcurrentDictionary<string, ImageSource?> Cache = new();

    /// <summary>The 32×32 icon the collapsed row shows for the batch's first file.</summary>
    public static ImageSource? LargeIcon(ReadyItem item) => Icon(item.FullPath, large: true);

    /// <summary>The 16×16 icon the expanded item list shows per file.</summary>
    public static ImageSource? SmallIcon(ReadyItem item) => Icon(item.FullPath, large: false);

    private static ImageSource? Icon(string path, bool large)
    {
        var key = (large ? "L:" : "S:") + Path.GetExtension(path).ToLowerInvariant();
        return Cache.GetOrAdd(key, _ => LoadIcon(path, large));
    }

    /// <summary>
    /// The real path first, so icons carried by the file itself (exe payloads,
    /// .lnk targets) come back right; the file is usually still on disk under
    /// Ready/. Already gone, an attribute-only query still answers for the
    /// extension — the icon a fresh file of that type would get.
    /// </summary>
    private static ImageSource? LoadIcon(string path, bool large)
    {
        var extension = Path.GetExtension(path);
        return AppLogos.ShellIcon(path, large)
            ?? (extension.Length > 0 ? AppLogos.ShellIcon("file" + extension, large, byExtension: true) : null)
            ?? AppLogos.ShellIcon("file", large, byExtension: true);
    }
}

/// <summary>
/// Binding glue between the row templates and <see cref="FileIcons"/>: a
/// <see cref="ReadyItem"/> — or the item list a <see cref="BatchRow"/> carries,
/// whose first item is the row's icon — becomes the shell icon.
/// ConverterParameter <c>"Small"</c> asks for the 16×16 detail icon; anything
/// else resolves the 32×32 row icon.
/// </summary>
public sealed class FileIconConverter : IValueConverter
{
    public object? Convert(object? value, Type targetType, object? parameter, CultureInfo culture)
    {
        var item = value switch
        {
            ReadyItem single => single,
            IEnumerable<ReadyItem> list => list.FirstOrDefault(),
            _ => null,
        };
        if (item is null)
            return null;
        var small = parameter is string text
            && string.Equals(text, "Small", StringComparison.OrdinalIgnoreCase);
        return small ? FileIcons.SmallIcon(item) : FileIcons.LargeIcon(item);
    }

    public object ConvertBack(object? value, Type targetType, object? parameter, CultureInfo culture) =>
        throw new NotSupportedException();
}
