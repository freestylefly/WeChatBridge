using System.IO.Pipes;
using System.Text;
using WeChatBridge.Windows.Core;

namespace WeChatBridge.Windows.Tests;

/// <summary>
/// The keeper's pipe framing must survive hostile or wedged peers: an unbounded
/// line is a memory sink and a silent peer must not stall the accept loop.
/// </summary>
public sealed class BoundedLineReaderTests
{
    [Fact]
    public async Task ReadAsyncReturnsTheLineWithoutItsTerminator()
    {
        var stream = new MemoryStream(Encoding.UTF8.GetBytes("{\"items\":[]}\nignored-second-line\n"));

        var line = await BoundedLineReader.ReadAsync(stream);

        Assert.Equal("{\"items\":[]}", line);
    }

    [Fact]
    public async Task ReadAsyncReturnsNullOnAnEmptyStream()
    {
        Assert.Null(await BoundedLineReader.ReadAsync(new MemoryStream()));
    }

    [Fact]
    public async Task ReadAsyncTrimsACarriageReturnBeforeTheNewline()
    {
        var stream = new MemoryStream(Encoding.UTF8.GetBytes("line\r\n"));

        Assert.Equal("line", await BoundedLineReader.ReadAsync(stream));
    }

    [Fact]
    public async Task ReadAsyncRejectsALineLongerThanTheCap()
    {
        var stream = new MemoryStream(Encoding.UTF8.GetBytes(new string('x', 300)));

        await Assert.ThrowsAsync<InboxValidationException>(
            () => BoundedLineReader.ReadAsync(stream, maxBytes: 64));
    }

    [Fact]
    public async Task ReadAsyncRejectsAStreamThatNeverTerminatesWithinTheCap()
    {
        // Five bounded chunks without a newline must not accumulate forever.
        var stream = new MemoryStream(Encoding.UTF8.GetBytes(new string('x', 5 * 8192)));

        await Assert.ThrowsAsync<InboxValidationException>(
            () => BoundedLineReader.ReadAsync(stream, maxBytes: 1024));
    }

    [Fact]
    public async Task ReadAsyncTimesOutOnASilentPeer()
    {
        var name = "wcb-test-" + Guid.NewGuid().ToString("N");
        await using var server = new NamedPipeServerStream(
            name, PipeDirection.InOut, 1, PipeTransmissionMode.Byte, PipeOptions.Asynchronous);
        await using var client = new NamedPipeClientStream(".", name, PipeDirection.InOut);
        var connect = server.WaitForConnectionAsync();
        client.Connect();
        await connect;

        // Connected but never writes: the deadline, not the peer, ends the wait.
        await Assert.ThrowsAsync<InboxValidationException>(
            () => BoundedLineReader.ReadAsync(server, timeout: TimeSpan.FromMilliseconds(250)));
    }

    [Fact]
    public async Task ReadAsyncHonoursCallerCancellation()
    {
        var name = "wcb-test-" + Guid.NewGuid().ToString("N");
        await using var server = new NamedPipeServerStream(
            name, PipeDirection.InOut, 1, PipeTransmissionMode.Byte, PipeOptions.Asynchronous);
        await using var client = new NamedPipeClientStream(".", name, PipeDirection.InOut);
        var connect = server.WaitForConnectionAsync();
        client.Connect();
        await connect;

        using var cts = new CancellationTokenSource(TimeSpan.FromMilliseconds(100));
        await Assert.ThrowsAnyAsync<OperationCanceledException>(
            () => BoundedLineReader.ReadAsync(
                server, timeout: TimeSpan.FromMinutes(1), cancellationToken: cts.Token));
    }
}
