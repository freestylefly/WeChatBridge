using System.Diagnostics;
using System.IO;

namespace WeChatBridge.Windows.Core;

/// <summary>
/// Latency probes for the share → popup path. Inert unless the environment sets
/// <c>WECHATBRIDGE_BENCH_TRACE=1</c>; then each mark appends
/// <c>qpcTicks|frequency|pid|stage|id</c> to <c>Inbox\Logs\bench-trace-&lt;pid&gt;.log</c>
/// (one file per process: concurrent appends from several processes would overwrite each other).
/// QPC is system-wide monotonic, so marks from different processes are comparable.
/// </summary>
public static class PerfTrace
{
    private static readonly StreamWriter? Sink = Open();

    public static bool Enabled => Sink is not null;

    public static void Mark(string stage, string? id = null)
    {
        if (Sink is null) return;
        var line = $"{Stopwatch.GetTimestamp()}|{Stopwatch.Frequency}|{Environment.ProcessId}|{stage}|{id}";
        lock (Sink) Sink.WriteLine(line);
    }

    private static StreamWriter? Open()
    {
        if (Environment.GetEnvironmentVariable("WECHATBRIDGE_BENCH_TRACE") != "1") return null;
        try
        {
            var logs = new InboxPaths().Logs;
            Directory.CreateDirectory(logs);
            var stream = new FileStream(Path.Combine(logs, $"bench-trace-{Environment.ProcessId}.log"),
                FileMode.Append, FileAccess.Write, FileShare.ReadWrite | FileShare.Delete);
            return new StreamWriter(stream) { AutoFlush = true };
        }
        catch { return null; }
    }
}