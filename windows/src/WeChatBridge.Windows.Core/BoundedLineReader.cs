using System.Text;

namespace WeChatBridge.Windows.Core;

/// <summary>
/// Reads one newline-terminated line from a stream with both a byte cap and a
/// deadline. <c>StreamReader.ReadLineAsync</c> has neither bound, which makes it
/// unsafe for protocol peers: a client that connects and stalls holds resources
/// forever, and one that never sends a newline grows a buffer without limit.
/// </summary>
public static class BoundedLineReader
{
    /// <summary>The stub share payload is a small JSON document of file paths; this is generous.</summary>
    public const int DefaultMaxBytes = 256 * 1024;

    public static readonly TimeSpan DefaultTimeout = TimeSpan.FromSeconds(15);

    /// <summary>
    /// Returns the line without its terminator, null on a clean empty stream,
    /// and throws <see cref="InboxValidationException"/> on a deadline miss or
    /// a peer that exceeds <paramref name="maxBytes"/> without a newline.
    /// </summary>
    public static async Task<string?> ReadAsync(
        Stream stream,
        int maxBytes = DefaultMaxBytes,
        TimeSpan? timeout = null,
        CancellationToken cancellationToken = default)
    {
        var buffer = new byte[8192];
        using var collected = new MemoryStream();
        using var deadline = new CancellationTokenSource(timeout ?? DefaultTimeout);
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(deadline.Token, cancellationToken);
        while (collected.Length <= maxBytes)
        {
            int read;
            try
            {
                read = await stream.ReadAsync(buffer, 0, buffer.Length, linked.Token).ConfigureAwait(false);
            }
            catch (OperationCanceledException) when (deadline.IsCancellationRequested && !cancellationToken.IsCancellationRequested)
            {
                throw new InboxValidationException("读取超时。");
            }
            if (read == 0)
                break;
            var newline = Array.IndexOf(buffer, (byte)'\n', 0, read);
            collected.Write(buffer, 0, newline >= 0 ? newline : read);
            if (newline >= 0)
                return Encoding.UTF8.GetString(collected.ToArray()).TrimEnd('\r');
        }
        if (collected.Length > maxBytes)
            throw new InboxValidationException("单行数据超过大小上限。");
        var tail = Encoding.UTF8.GetString(collected.ToArray()).TrimEnd('\r');
        return tail.Length == 0 ? null : tail;
    }
}
