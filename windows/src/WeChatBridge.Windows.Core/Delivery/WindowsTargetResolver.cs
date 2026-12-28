using System.Diagnostics;
using System.Runtime.InteropServices;
using Microsoft.Win32;
using WeChatBridge.Windows.Core.Interop;

namespace WeChatBridge.Windows.Core.Delivery;

/// <summary>Snapshot of a running OS process used during target resolution.</summary>
public readonly record struct ProcessSnapshot(int ProcessId, string? ExePath, nint MainWindowHandle);

/// <summary>
/// OS seams for <see cref="WindowsTargetResolver"/> so multi-process lookup,
/// tray-hidden wakeup, stale-HWND refresh, cold-launch settle, and activation
/// retries are testable without spawning real processes or touching real windows.
/// </summary>
public sealed record TargetResolutionEnvironment
{
    public required Func<string, IReadOnlyList<ProcessSnapshot>> FindProcessesByName { get; init; }
    public required Func<IReadOnlySet<uint>, IReadOnlyList<WindowCandidate>> EnumerateWindows { get; init; }
    public required Func<WindowsForwardTarget, string?> FindExecutable { get; init; }
    public required Func<string, bool> IsRegisteredApplication { get; init; }
    public required Action<uint> AllowForeground { get; init; }
    public required Action<string?, string?> Launch { get; init; }
    public required Func<nint, bool> IsWindowValid { get; init; }
    public required Func<nint, bool> IsWindowVisible { get; init; }
    public required Func<nint, bool> IsChromiumWindow { get; init; }
    public required Func<nint, bool> HasChromiumRenderWidget { get; init; }
    /// <summary>
    /// Optional lightweight probe for cold-launched Chromium/Electron apps:
    /// returns true as soon as an editable composer is mounted in the UIA tree,
    /// replacing the blind 1800 ms <see cref="ColdLaunchChromiumSettle"/> sleep.
    /// </summary>
    public Func<nint, bool>? IsComposerReady { get; init; }
    public required Action<int, int> WaitForInputIdle { get; init; }
    public required Func<nint, (bool Success, string Diagnostic)> BringToForeground { get; init; }
    public required Func<nint> GetForegroundWindow { get; init; }
    public Func<TimeSpan, CancellationToken, Task> DelayAsync { get; init; } =
        (span, ct) => Task.Delay(span, ct);

    public TimeSpan? LaunchTimeout { get; init; }
    public TimeSpan? WakeupTimeout { get; init; }
    public TimeSpan? PollInterval { get; init; }
    public TimeSpan? ActivationRetryDelay { get; init; }
    public TimeSpan? ColdLaunchRenderWaitTimeout { get; init; }
    public TimeSpan? ColdLaunchChromiumSettle { get; init; }

    public static TargetResolutionEnvironment Live { get; } = new()
    {
        FindProcessesByName = WindowsTargetResolver.QueryProcessesByName,
        EnumerateWindows = Win32.EnumerateTopLevelWindows,
        FindExecutable = WindowsTargetResolver.FindExecutable,
        IsRegisteredApplication = WindowsTargetResolver.IsRegisteredApplication,
        AllowForeground = pid => Win32.AllowSetForegroundWindow(pid),
        Launch = WindowsTargetResolver.LaunchProcess,
        IsWindowValid = Win32.IsWindow,
        IsWindowVisible = Win32.IsWindowVisible,
        IsChromiumWindow = Win32.IsChromiumTopLevelWindow,
        HasChromiumRenderWidget = Win32.HasChromiumRenderWidget,
        WaitForInputIdle = WindowsTargetResolver.TryWaitForInputIdle,
        BringToForeground = hwnd =>
        {
            var ok = Win32.BringToForeground(hwnd, out var diag);
            return (ok, diag);
        },
        GetForegroundWindow = Win32.GetForegroundWindow,
    };
}

/// <summary>
/// Turns a <see cref="WindowsForwardTarget"/> into a <see cref="ResolvedTarget"/>:
/// a running process if one exists, otherwise an installed (or PATH-resolvable)
/// executable, otherwise an AUMID — and launches/foregrounds on demand.
///
/// The macOS original asked Launch Services for the bundle URL and called
/// <c>openApplication(activates: true)</c>. Windows has no equivalent registry of
/// identity → path, hence the candidate table: process-name match first (the app
/// may already be running), then install-path probing, then a bare exe name left
/// for the shell to resolve, then <c>shell:AppsFolder</c> for packaged apps.
/// </summary>
public static class WindowsTargetResolver
{
    /// <summary>
    /// How long a cold launch may take to show a window. Longer than the
    /// engine's foreground wait: launching is the expensive part, and the wait
    /// for frontmost only starts once the window exists.
    /// </summary>
    public static readonly TimeSpan LaunchTimeout = TimeSpan.FromSeconds(10);

    /// <summary>
    /// How long single-instance relaunch gets to reveal a tray-hidden running
    /// app before falling back to showing its hidden top-level window directly.
    /// </summary>
    public static readonly TimeSpan WakeupTimeout = TimeSpan.FromSeconds(3.5);

    private static readonly TimeSpan PollInterval = TimeSpan.FromMilliseconds(15);
    private static readonly TimeSpan ActivationRetryDelay = TimeSpan.FromMilliseconds(20);
    private static readonly TimeSpan ColdLaunchRenderWaitTimeout = TimeSpan.FromSeconds(2);
    private static readonly TimeSpan ColdLaunchChromiumSettle = TimeSpan.FromMilliseconds(1800);
    private static readonly TimeSpan ColdLaunchComposerPoll = TimeSpan.FromMilliseconds(25);
    private const int MaxBringAttempts = 3;

    public static bool IsInstalled(WindowsForwardTarget spec) =>
        IsInstalled(spec, TargetResolutionEnvironment.Live);

    public static bool IsInstalled(WindowsForwardTarget spec, TargetResolutionEnvironment env)
    {
        // An explicit custom path must exist; an unrelated running app with
        // the same executable name is not evidence that this target exists.
        if (spec.ExeCandidates.Count > 0 && spec.ExeCandidates.All(candidate =>
            Path.IsPathRooted(Environment.ExpandEnvironmentVariables(candidate))))
            return env.FindExecutable(spec) is not null;
        return Resolve(spec, env) is not null;
    }

    /// <summary>Best resolution without launching anything.</summary>
    public static ResolvedTarget? Resolve(WindowsForwardTarget spec) =>
        Resolve(spec, TargetResolutionEnvironment.Live);

    public static ResolvedTarget? Resolve(WindowsForwardTarget spec, TargetResolutionEnvironment env)
    {
        var running = FindRunning(spec, env);
        if (running is not null)
            return running;
        var exe = env.FindExecutable(spec);
        if (exe is not null)
            return new ResolvedTarget(spec, null, 0, exe);
        if (spec.Aumid is not null && env.IsRegisteredApplication(spec.Aumid))
            return new ResolvedTarget(spec, null, 0, null);
        return null;
    }

    /// <summary>
    /// Brings the target forward and refreshes what we know about it: a cold
    /// launch returns with the process id and window handle filled in, a
    /// tray-hidden running instance is woken up cleanly, and stale handles from
    /// pre-resolution are refreshed before activation.
    /// </summary>
    public static Task<ResolvedTarget> ActivateAsync(
        ResolvedTarget target,
        CancellationToken ct,
        Action<string>? log = null) =>
        ActivateAsync(target, ct, log, TargetResolutionEnvironment.Live);

    public static async Task<ResolvedTarget> ActivateAsync(
        ResolvedTarget target,
        CancellationToken ct,
        Action<string>? log,
        TargetResolutionEnvironment env)
    {
        // Pre-resolution (BeginResolve) runs before the Scene Picker; while the
        // user chooses a scene, the target may have opened, closed, or hidden to
        // the system tray. Refresh stale state before deciding how to activate.
        if (target.MainWindowHandle != 0
            && (!env.IsWindowValid(target.MainWindowHandle) || !env.IsWindowVisible(target.MainWindowHandle)))
        {
            var refreshed = FindRunning(target.Spec, env);
            log?.Invoke($"refresh-stale hwnd={target.MainWindowHandle} -> {(refreshed is null ? "not-running" : $"pid={refreshed.ProcessId} hwnd={refreshed.MainWindowHandle}")}");
            target = refreshed ?? (target with { ProcessId = null, MainWindowHandle = 0 });
        }
        else if (target.ProcessId is null && target.MainWindowHandle == 0)
        {
            if (FindRunning(target.Spec, env) is { } alreadyRunning)
            {
                log?.Invoke($"refresh-now-running pid={alreadyRunning.ProcessId} hwnd={alreadyRunning.MainWindowHandle}");
                target = alreadyRunning;
            }
        }

        var wasColdLaunch = target.ProcessId is null && target.MainWindowHandle == 0;
        var wasRunningWindowless = target.ProcessId is not null && target.MainWindowHandle == 0;

        if (wasColdLaunch)
        {
            env.AllowForeground(Win32.ASFW_ANY);
            var launchExe = target.ExePath ?? env.FindExecutable(target.Spec);
            env.Launch(launchExe, launchExe is null ? target.Spec.Aumid : null);
            log?.Invoke($"cold-launch exe={launchExe ?? "null"} aumid={(launchExe is null ? target.Spec.Aumid ?? "null" : "skipped")}");

            target = await WaitForWindow(target, env.LaunchTimeout ?? LaunchTimeout, env, ct).ConfigureAwait(false)
                ?? target;

            if (target.MainWindowHandle != 0)
                await WaitForColdLaunchReady(target, env, ct, log).ConfigureAwait(false);
        }
        else if (wasRunningWindowless)
        {
            // Electron/desktop apps closed to the system tray keep running with
            // no visible window. Re-invoking the launcher exe (or AUMID) triggers
            // Electron's second-instance handler to restore the window cleanly;
            // if that produces no visible window, fall back to surfacing a
            // strict hidden main-window candidate directly.
            if (target.ProcessId is { } existingPid)
                env.AllowForeground((uint)existingPid);
            env.AllowForeground(Win32.ASFW_ANY);

            var wakeupExe = env.FindExecutable(target.Spec) ?? target.ExePath;
            var wakeupAumid = wakeupExe is null ? target.Spec.Aumid : null;
            if (wakeupExe is not null || wakeupAumid is not null)
            {
                env.Launch(wakeupExe, wakeupAumid);
                log?.Invoke($"wakeup-running pid={target.ProcessId} exe={wakeupExe ?? "null"} aumid={wakeupAumid ?? "null"}");
                var woken = await WaitForWindow(target, env.WakeupTimeout ?? WakeupTimeout, env, ct).ConfigureAwait(false);
                if (woken is { MainWindowHandle: not 0 })
                    target = woken;
            }

            if (target.MainWindowHandle == 0 && FindHiddenRunning(target.Spec, env) is { MainWindowHandle: not 0 } hidden)
            {
                log?.Invoke($"wakeup-hidden-fallback pid={hidden.ProcessId} hwnd={hidden.MainWindowHandle}");
                target = hidden;
            }
        }

        if (target.MainWindowHandle != 0)
        {
            target = await BringWindowForwardWithRetry(target, env, ct, log).ConfigureAwait(false);
            if (!wasColdLaunch
                && !wasRunningWindowless
                && target.MainWindowHandle != 0
                && env.GetForegroundWindow() != target.MainWindowHandle)
            {
                // When Windows refuses every SetForegroundWindow/AttachThreadInput
                // call from a background relay (e.g. strict foreground lock held by
                // WeChat), re-invoking the target's single-instance launcher lets
                // the running app legally raise and focus its own window.
                if (target.ProcessId is { } existingPid)
                    env.AllowForeground((uint)existingPid);
                env.AllowForeground(Win32.ASFW_ANY);
                var wakeupExe = env.FindExecutable(target.Spec) ?? target.ExePath;
                var wakeupAumid = wakeupExe is null ? target.Spec.Aumid : null;
                if (wakeupExe is not null || wakeupAumid is not null)
                {
                    env.Launch(wakeupExe, wakeupAumid);
                    log?.Invoke($"foreground-lock-relaunch pid={target.ProcessId} exe={wakeupExe ?? "null"} aumid={wakeupAumid ?? "null"}");
                    await env.DelayAsync(env.ActivationRetryDelay ?? ActivationRetryDelay, ct).ConfigureAwait(false);
                    var (ok, diag) = env.BringToForeground(target.MainWindowHandle);
                    log?.Invoke($"bring-to-front post-relaunch hwnd={target.MainWindowHandle}: {diag} ok={ok}");
                }
            }
        }
        else if (target.ProcessId is { } pid)
        {
            log?.Invoke($"bring-to-front pid={pid}: no window");
        }
        return target;
    }

    private static async Task WaitForColdLaunchReady(
        ResolvedTarget target,
        TargetResolutionEnvironment env,
        CancellationToken ct,
        Action<string>? log)
    {
        if (target.ProcessId is { } pid)
            env.WaitForInputIdle(pid, 1500);

        if (!env.IsChromiumWindow(target.MainWindowHandle))
            return;

        // Electron/Chromium creates its top-level Chrome_WidgetWin_1 before the
        // renderer creates Chrome_RenderWidgetHostHWND or mounts the composer.
        var poll = env.PollInterval ?? PollInterval;
        var renderTimeout = env.ColdLaunchRenderWaitTimeout ?? ColdLaunchRenderWaitTimeout;
        var deadline = Environment.TickCount64 + (long)renderTimeout.TotalMilliseconds;
        while (Environment.TickCount64 < deadline && !env.HasChromiumRenderWidget(target.MainWindowHandle))
        {
            ct.ThrowIfCancellationRequested();
            await env.DelayAsync(poll, ct).ConfigureAwait(false);
        }

        var settle = env.ColdLaunchChromiumSettle ?? ColdLaunchChromiumSettle;
        if (settle > TimeSpan.Zero)
        {
            if (env.IsComposerReady is not null)
            {
                var probeDeadline = Environment.TickCount64 + (long)settle.TotalMilliseconds;
                while (true)
                {
                    ct.ThrowIfCancellationRequested();
                    if (env.IsComposerReady(target.MainWindowHandle))
                    {
                        log?.Invoke($"cold-launch chromium composer-ready hwnd={target.MainWindowHandle}");
                        return;
                    }
                    if (Environment.TickCount64 >= probeDeadline)
                    {
                        log?.Invoke($"cold-launch chromium composer-probe timeout={settle.TotalMilliseconds:F0}ms hwnd={target.MainWindowHandle}");
                        return;
                    }
                    await env.DelayAsync(ColdLaunchComposerPoll, ct).ConfigureAwait(false);
                }
            }
            log?.Invoke($"cold-launch chromium settle={settle.TotalMilliseconds:F0}ms hwnd={target.MainWindowHandle}");
            await env.DelayAsync(settle, ct).ConfigureAwait(false);
        }
    }

    private static async Task<ResolvedTarget> BringWindowForwardWithRetry(
        ResolvedTarget target,
        TargetResolutionEnvironment env,
        CancellationToken ct,
        Action<string>? log)
    {
        var retryDelay = env.ActivationRetryDelay ?? ActivationRetryDelay;
        for (var attempt = 0; attempt < MaxBringAttempts; attempt++)
        {
            ct.ThrowIfCancellationRequested();
            var (ok, diag) = env.BringToForeground(target.MainWindowHandle);
            log?.Invoke($"bring-to-front attempt={attempt + 1} hwnd={target.MainWindowHandle}: {diag}");
            if (ok || env.GetForegroundWindow() == target.MainWindowHandle)
                return target;

            if (attempt + 1 < MaxBringAttempts)
            {
                await env.DelayAsync(retryDelay, ct).ConfigureAwait(false);
                if (!env.IsWindowValid(target.MainWindowHandle)
                    && FindRunning(target.Spec, env) is { MainWindowHandle: not 0 } replacement)
                {
                    target = replacement;
                }
            }
        }
        return target;
    }

    /// <summary>
    /// A running process beats a fresh install lookup: the user expects the app
    /// they already have open, and activation is cheaper than a cold start.
    /// Scans all matching processes in one <c>EnumWindows</c> pass so multi-process
    /// Electron apps always resolve to the real main window rather than whichever
    /// helper process happened to appear first.
    /// </summary>
    internal static ResolvedTarget? FindRunning(WindowsForwardTarget spec, TargetResolutionEnvironment env)
    {
        var snapshots = CollectRunningProcesses(spec, env);
        if (snapshots.Count == 0)
            return null;

        var pids = new HashSet<uint>(snapshots.Keys);
        var candidates = env.EnumerateWindows(pids);
        if (WindowSelector.SelectBestVisible(candidates) is { } bestVisible)
        {
            var snap = snapshots[bestVisible.ProcessId];
            return new ResolvedTarget(spec, (int)bestVisible.ProcessId, bestVisible.Hwnd, snap.ExePath);
        }

        // Fallback to Process.MainWindowHandle when EnumWindows yielded nothing
        // (e.g., unusual window station or minimal test stub), if it is visible.
        foreach (var snap in snapshots.Values)
        {
            if (snap.MainWindowHandle != 0
                && env.IsWindowValid(snap.MainWindowHandle)
                && env.IsWindowVisible(snap.MainWindowHandle))
            {
                return new ResolvedTarget(spec, snap.ProcessId, snap.MainWindowHandle, snap.ExePath);
            }
        }

        // No visible window (e.g., hidden to system tray). Prefer the process
        // that actually owns the hidden main window over arbitrary helper/GPU PIDs.
        if (WindowSelector.SelectBestHidden(candidates) is { } bestHidden)
        {
            var snap = snapshots[bestHidden.ProcessId];
            return new ResolvedTarget(spec, (int)bestHidden.ProcessId, 0, snap.ExePath);
        }

        var first = snapshots.Values.First();
        return new ResolvedTarget(spec, first.ProcessId, 0, first.ExePath);
    }

    private static ResolvedTarget? FindHiddenRunning(WindowsForwardTarget spec, TargetResolutionEnvironment env)
    {
        var snapshots = CollectRunningProcesses(spec, env);
        if (snapshots.Count == 0)
            return null;
        var candidates = env.EnumerateWindows(new HashSet<uint>(snapshots.Keys));
        if (WindowSelector.SelectBestHidden(candidates) is { } hidden)
        {
            var snap = snapshots[hidden.ProcessId];
            return new ResolvedTarget(spec, (int)hidden.ProcessId, hidden.Hwnd, snap.ExePath);
        }
        return null;
    }

    private static Dictionary<uint, ProcessSnapshot> CollectRunningProcesses(
        WindowsForwardTarget spec,
        TargetResolutionEnvironment env)
    {
        var snapshots = new Dictionary<uint, ProcessSnapshot>();
        foreach (var name in spec.ProcessNames)
        {
            var stem = Path.GetFileNameWithoutExtension(name);
            IReadOnlyList<ProcessSnapshot> found;
            try
            {
                found = env.FindProcessesByName(stem);
            }
            catch
            {
                continue;
            }
            foreach (var snap in found)
            {
                if (snap.ProcessId > 0)
                    snapshots.TryAdd((uint)snap.ProcessId, snap);
            }
        }
        return snapshots;
    }

    internal static IReadOnlyList<ProcessSnapshot> QueryProcessesByName(string processName)
    {
        var results = new List<ProcessSnapshot>();
        Process[] processes;
        try
        {
            processes = Process.GetProcessesByName(processName);
        }
        catch
        {
            return results;
        }
        foreach (var process in processes)
        {
            using (process)
            {
                string? path = null;
                try { path = process.MainModule?.FileName; }
                catch
                {
                    // Elevated or protected process — the PID and window handles still work.
                }
                nint mainHwnd = 0;
                try { mainHwnd = process.MainWindowHandle; }
                catch { /* Process exited or no accessible handle. */ }
                results.Add(new ProcessSnapshot(process.Id, path, mainHwnd));
            }
        }
        return results;
    }

    internal static string? TryGetProcessName(uint pid)
    {
        if (pid == 0)
            return null;
        try
        {
            using var process = Process.GetProcessById((int)pid);
            return process.ProcessName;
        }
        catch
        {
            return null;
        }
    }

    internal static void TryWaitForInputIdle(int pid, int timeoutMs)
    {
        try
        {
            using var process = Process.GetProcessById(pid);
            if (!process.HasExited)
                process.WaitForInputIdle(timeoutMs);
        }
        catch
        {
            // Non-GUI, protected, or exited process — best effort only.
        }
    }

    internal static string? FindExecutable(WindowsForwardTarget spec)
    {
        foreach (var candidate in spec.ExeCandidates)
        {
            var expanded = Environment.ExpandEnvironmentVariables(candidate);
            if (Path.IsPathRooted(expanded))
            {
                if (File.Exists(expanded))
                    return Path.GetFullPath(expanded);
                continue;
            }
            // Verify both PATH and App Paths before advertising availability.
            var found = SearchPath(expanded) ?? SearchAppPaths(expanded);
            if (found is not null)
                return found;
        }
        return null;
    }

    private static string? SearchAppPaths(string fileName)
    {
        if (!OperatingSystem.IsWindows()) return null;
        foreach (var hive in new[] { RegistryHive.CurrentUser, RegistryHive.LocalMachine })
        foreach (var view in new[] { RegistryView.Registry64, RegistryView.Registry32 })
        {
            try
            {
                using var root = RegistryKey.OpenBaseKey(hive, view);
                using var key = root.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\App Paths\" + fileName);
                if (key?.GetValue(null) is string value)
                {
                    var path = Environment.ExpandEnvironmentVariables(value).Trim('"');
                    if (File.Exists(path)) return path;
                }
            }
            catch { /* Inaccessible registration is not installation evidence. */ }
        }
        return null;
    }

    /// <summary>Both MSIX and Win32 AUMIDs must actually appear in AppsFolder.</summary>
    public static bool IsRegisteredApplication(string aumid)
    {
        if (!OperatingSystem.IsWindows()) return false;
        object? shell = null, folder = null, items = null;
        try
        {
            var type = Type.GetTypeFromProgID("Shell.Application");
            if (type is null) return false;
            shell = Activator.CreateInstance(type);
            folder = ((dynamic)shell!).NameSpace("shell:AppsFolder");
            if (folder is null) return false;
            items = ((dynamic)folder).Items();
            for (var i = 0; i < (int)((dynamic)items).Count; i++)
            {
                object? item = null;
                try
                {
                    item = ((dynamic)items).Item(i);
                    string? id = ((dynamic)item!).ExtendedProperty("System.AppUserModel.ID") as string;
                    if (string.Equals(id, aumid, StringComparison.OrdinalIgnoreCase)) return true;
                }
                finally { if (item is not null && Marshal.IsComObject(item)) Marshal.FinalReleaseComObject(item); }
            }
        }
        catch { /* Do not enable an entry whose registration cannot be verified. */ }
        finally
        {
            foreach (var value in new[] { items, folder, shell })
                if (value is not null && Marshal.IsComObject(value)) Marshal.FinalReleaseComObject(value);
        }
        return false;
    }

    private static string? SearchPath(string fileName)
    {
        var path = Environment.GetEnvironmentVariable("PATH");
        if (string.IsNullOrEmpty(path))
            return null;
        foreach (var directory in path.Split(Path.PathSeparator, StringSplitOptions.RemoveEmptyEntries))
        {
            try
            {
                var candidate = Path.Combine(directory.Trim(), fileName);
                if (File.Exists(candidate))
                    return candidate;
            }
            catch
            {
                // A malformed PATH entry is the user's problem, not ours.
            }
        }
        return null;
    }

    internal static void LaunchProcess(string? exePath, string? aumid)
    {
        try
        {
            if (exePath is not null)
            {
                // UseShellExecute = false launches directly without shell overhead.
                Process.Start(new ProcessStartInfo { FileName = exePath, UseShellExecute = false });
            }
            else if (aumid is not null)
            {
                // The documented way to launch a packaged app by AUMID.
                Process.Start(new ProcessStartInfo
                {
                    FileName = "explorer.exe",
                    Arguments = $"shell:AppsFolder\\{aumid}",
                    UseShellExecute = true,
                });
            }
        }
        catch
        {
            // A launch that never started is reported by the caller's foreground
            // timeout — the files are already on the clipboard.
        }
    }

    /// <summary>
    /// Polls for the launched (or tray-woken) target to show a visible window,
    /// refreshing the resolved target once it does.
    /// </summary>
    private static async Task<ResolvedTarget?> WaitForWindow(
        ResolvedTarget target,
        TimeSpan timeout,
        TargetResolutionEnvironment env,
        CancellationToken ct)
    {
        var poll = env.PollInterval ?? PollInterval;
        var deadline = Environment.TickCount64 + (long)timeout.TotalMilliseconds;
        while (true)
        {
            ct.ThrowIfCancellationRequested();
            // A launcher or App-execution-alias stub (WorkBuddy.exe → WorkBuddy-app.exe,
            // C:\Windows\notepad.exe, shell:AppsFolder) exits or hands the window to a
            // different real pid. Scan all of the spec's process names in one pass and
            // accept only a match that actually owns a visible window.
            if (FindRunning(target.Spec, env) is { MainWindowHandle: not 0 } windowed)
                return windowed;
            if (Environment.TickCount64 >= deadline)
                return null;
            await env.DelayAsync(poll, ct).ConfigureAwait(false);
        }
    }
}
