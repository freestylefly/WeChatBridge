using WeChatBridge.Windows.Core;
using WeChatBridge.Windows.Core.Delivery;

namespace WeChatBridge.Windows.Tests;

public sealed class WorkBuddyDeliverySpecTests
{
    [Fact]
    public void WorkBuddySpecMatchesWorkBuddyAppAndLegacyWorkBuddyProcessNames()
    {
        var spec = WindowsForwardTargets.For(ShareAction.WorkBuddy);
        Assert.NotNull(spec);
        Assert.Contains("WorkBuddy-app", spec!.ProcessNames);
        Assert.Contains("WorkBuddy", spec.ProcessNames);

        Assert.True(spec.MatchesProcessName("WorkBuddy-app"));
        Assert.True(spec.MatchesProcessName("WorkBuddy-app.exe"));
        Assert.True(spec.MatchesProcessName("workbuddy-app"));
        Assert.True(spec.MatchesProcessName("WorkBuddy"));
        Assert.False(spec.MatchesProcessName("WorkBuddyUpdateService"));
        Assert.False(spec.MatchesProcessName("Weixin"));
        Assert.False(spec.MatchesProcessName(null));
        Assert.False(spec.MatchesProcessName(""));
    }

    [Fact]
    public void OwnsForegroundRejectsWeChatWhenProcessNameLookupIsAvailable()
    {
        var spec = WindowsForwardTargets.For(ShareAction.WorkBuddy)!;
        // Even if launcher-stub activation left ProcessId=null and MainWindowHandle=0,
        // WeChat remaining in the foreground must NEVER be mistaken for WorkBuddy.
        var unresolved = new ResolvedTarget(spec, ProcessId: null, MainWindowHandle: 0, ExePath: @"C:\Program Files\WorkBuddy\WorkBuddy.exe");
        Assert.False(unresolved.OwnsForeground(hwnd: 0x1001, processId: 5364, ownProcessId: 999, processName: "Weixin", hasProcessNameLookup: true));
        Assert.False(unresolved.OwnsForeground(hwnd: 0x1001, processId: 5364, ownProcessId: 999, processName: null, hasProcessNameLookup: true));
        Assert.True(unresolved.OwnsForeground(hwnd: 0x2002, processId: 9600, ownProcessId: 999, processName: "WorkBuddy-app", hasProcessNameLookup: true));
    }

    [Fact]
    public void OwnsForegroundAcceptsSiblingProcessOfSameMultiProcessApp()
    {
        var spec = WindowsForwardTargets.For(ShareAction.WorkBuddy)!;
        var resolved = new ResolvedTarget(spec, ProcessId: 4160, MainWindowHandle: 0, ExePath: null);
        Assert.True(resolved.OwnsForeground(hwnd: 0x9001, processId: 9600, ownProcessId: 999, processName: "WorkBuddy-app", hasProcessNameLookup: true));
        Assert.False(resolved.OwnsForeground(hwnd: 0x9002, processId: 5364, ownProcessId: 999, processName: "Weixin", hasProcessNameLookup: true));
    }
}

public sealed class DeliveryWindowSelectorTests
{
    private static WindowCandidate MakeWindow(
        nint hwnd,
        uint pid,
        bool visible = true,
        bool iconic = false,
        bool cloaked = false,
        bool titled = true,
        bool tool = false,
        bool owned = false,
        bool appFrame = true,
        bool foreground = false,
        int width = 1280,
        int height = 800,
        string className = "Chrome_WidgetWin_1") =>
        new(hwnd, pid, visible, iconic, cloaked, titled, tool, owned, appFrame, foreground, width, height, className);

    [Fact]
    public void SelectsMainChatWindowAcrossMultiProcessElectronApp()
    {
        var candidates = new[]
        {
            MakeWindow(0x100, pid: 4160, titled: false, width: 1, height: 1, className: "Chrome_WidgetWin_0"),
            MakeWindow(0x101, pid: 6324, tool: true, width: 320, height: 180),
            MakeWindow(0x102, pid: 9600, width: 1360, height: 860),
            MakeWindow(0x103, pid: 10140, owned: true, width: 500, height: 400),
        };

        var best = WindowSelector.SelectBestVisible(candidates);
        Assert.NotNull(best);
        Assert.Equal((nint)0x102, best!.Value.Hwnd);
        Assert.Equal(9600u, best.Value.ProcessId);
    }

    [Fact]
    public void MinimizedMainWindowUsingRestoredSizeBeatsVisibleHelperWidget()
    {
        var candidates = new[]
        {
            // Floating visible widget (52x52 or 300x200)
            MakeWindow(0x201, pid: 9600, iconic: false, tool: false, width: 300, height: 200),
            // Real main window minimized to taskbar, measured via rcNormalPosition (1400x900)
            MakeWindow(0x202, pid: 9600, iconic: true, tool: false, width: 1400, height: 900),
        };

        var best = WindowSelector.SelectBestVisible(candidates);
        Assert.NotNull(best);
        Assert.Equal((nint)0x202, best!.Value.Hwnd);
    }

    [Fact]
    public void PrefersAlreadyForegroundMainWindowAmongMultipleAppWindows()
    {
        var candidates = new[]
        {
            MakeWindow(0x301, pid: 9600, foreground: false, width: 1920, height: 1080),
            MakeWindow(0x302, pid: 9600, foreground: true, width: 1200, height: 800),
        };

        var best = WindowSelector.SelectBestVisible(candidates);
        Assert.NotNull(best);
        Assert.Equal((nint)0x302, best!.Value.Hwnd);
    }

    [Fact]
    public void PrefersUncloakedAndTitledWindowsOverCloakedOrUntitledOnes()
    {
        var candidates = new[]
        {
            MakeWindow(0x401, pid: 9600, cloaked: true, width: 1920, height: 1080),
            MakeWindow(0x402, pid: 9600, cloaked: false, titled: false, width: 1920, height: 1080),
            MakeWindow(0x403, pid: 9600, cloaked: false, titled: true, width: 1280, height: 800),
        };

        var best = WindowSelector.SelectBestVisible(candidates);
        Assert.NotNull(best);
        Assert.Equal((nint)0x403, best!.Value.Hwnd);
    }

    [Fact]
    public void SelectBestHiddenFindsTrayHiddenChromeWindowAndIgnoresHelpers()
    {
        var candidates = new[]
        {
            MakeWindow(0x501, pid: 9600, visible: false, titled: false, width: 1280, height: 800, className: "Chrome_WidgetWin_0"),
            MakeWindow(0x502, pid: 9600, visible: false, titled: true, tool: true, width: 1280, height: 800),
            MakeWindow(0x503, pid: 9600, visible: false, titled: true, owned: true, width: 1280, height: 800),
            MakeWindow(0x504, pid: 9600, visible: false, titled: true, width: 100, height: 80),
            MakeWindow(0x505, pid: 9600, visible: false, titled: true, width: 1280, height: 800, className: "Chrome_WidgetWin_1"),
        };

        var hidden = WindowSelector.SelectBestHidden(candidates);
        Assert.NotNull(hidden);
        Assert.Equal((nint)0x505, hidden!.Value.Hwnd);
    }
}

public sealed class WorkBuddyDeliveryResolverTests
{
    private const string WorkBuddyLauncher = @"C:\Program Files\WorkBuddy\WorkBuddy.exe";
    private const string WorkBuddyAppExe = @"C:\Program Files\WorkBuddy\versions\5.12.3\WorkBuddy-app.exe";

    private static TargetResolutionEnvironment BaseEnv(
        Func<string, IReadOnlyList<ProcessSnapshot>> findProcesses,
        Func<IReadOnlySet<uint>, IReadOnlyList<WindowCandidate>> enumWindows,
        List<string> ops,
        Func<nint, (bool, string)>? bringToFront = null,
        Func<nint>? getForeground = null,
        Func<nint, bool>? isWindowValid = null,
        Func<nint, bool>? isWindowVisible = null,
        Func<nint, bool>? isChromium = null,
        Func<nint, bool>? hasRenderWidget = null,
        Action<string?, string?>? onLaunch = null) => new()
        {
            FindProcessesByName = findProcesses,
            EnumerateWindows = enumWindows,
            FindExecutable = _ => WorkBuddyLauncher,
            IsRegisteredApplication = _ => true,
            AllowForeground = pid => ops.Add($"allow-fg:{pid}"),
            Launch = (exe, aumid) =>
            {
                ops.Add($"launch:{exe ?? aumid ?? "none"}");
                onLaunch?.Invoke(exe, aumid);
            },
            IsWindowValid = isWindowValid ?? (h => h != 0),
            IsWindowVisible = isWindowVisible ?? (h => h != 0),
            IsChromiumWindow = isChromium ?? (_ => false),
            HasChromiumRenderWidget = hasRenderWidget ?? (_ => true),
            WaitForInputIdle = (pid, _) => ops.Add($"wait-idle:{pid}"),
            BringToForeground = bringToFront ?? (h => { ops.Add($"bring:{h}"); return (true, "ok"); }),
            GetForegroundWindow = getForeground ?? (() => 0),
            DelayAsync = (_, _) => Task.CompletedTask,
            LaunchTimeout = TimeSpan.FromMilliseconds(25),
            WakeupTimeout = TimeSpan.FromMilliseconds(25),
            PollInterval = TimeSpan.FromMilliseconds(1),
            ActivationRetryDelay = TimeSpan.FromMilliseconds(1),
            ColdLaunchRenderWaitTimeout = TimeSpan.FromMilliseconds(20),
            ColdLaunchChromiumSettle = TimeSpan.Zero,
        };

    [Fact]
    public async Task RunningMultiProcessWorkBuddyWithZeroMainWindowHandlesResolvesAndActivatesWithoutRelaunch()
    {
        var spec = WindowsForwardTargets.For(ShareAction.WorkBuddy)!;
        var ops = new List<string>();
        const nint mainHwnd = 0x77001;

        var processes = new[]
        {
            // Mirrors live WorkBuddy 5.12.3: 6 WorkBuddy-app processes, all with MainWindowHandle == 0
            // on Process, while PID 9600 owns the Chrome_WidgetWin_1 top-level window.
            new ProcessSnapshot(4160, WorkBuddyAppExe, 0),
            new ProcessSnapshot(6324, WorkBuddyAppExe, 0),
            new ProcessSnapshot(9600, WorkBuddyAppExe, 0),
            new ProcessSnapshot(10140, WorkBuddyAppExe, 0),
            new ProcessSnapshot(34336, WorkBuddyAppExe, 0),
            new ProcessSnapshot(34404, WorkBuddyAppExe, 0),
        };

        var env = BaseEnv(
            name => name == "WorkBuddy-app" ? processes : [],
            pids => pids.Contains(9600u)
                ? [new WindowCandidate(mainHwnd, 9600, true, false, false, true, false, false, true, false, 1280, 800, "Chrome_WidgetWin_1")]
                : [],
            ops,
            getForeground: () => mainHwnd);

        var resolved = WindowsTargetResolver.Resolve(spec, env);
        Assert.NotNull(resolved);
        Assert.Equal(9600, resolved!.ProcessId);
        Assert.Equal(mainHwnd, resolved.MainWindowHandle);

        var activated = await WindowsTargetResolver.ActivateAsync(resolved, CancellationToken.None, null, env);
        Assert.Equal(9600, activated.ProcessId);
        Assert.Equal(mainHwnd, activated.MainWindowHandle);
        Assert.DoesNotContain(ops, op => op.StartsWith("launch:", StringComparison.Ordinal));
        Assert.Contains($"bring:{mainHwnd}", ops);
    }

    [Fact]
    public async Task TrayHiddenRunningWorkBuddyWakesUpViaSingleInstanceLaunchAndActivates()
    {
        var spec = WindowsForwardTargets.For(ShareAction.WorkBuddy)!;
        var ops = new List<string>();
        const nint mainHwnd = 0x88001;
        var isVisibleNow = false;

        var processes = new[]
        {
            new ProcessSnapshot(4160, WorkBuddyAppExe, 0),
            new ProcessSnapshot(9600, WorkBuddyAppExe, 0),
        };

        var env = BaseEnv(
            name => name == "WorkBuddy-app" ? processes : [],
            pids => pids.Contains(9600u)
                ? [new WindowCandidate(mainHwnd, 9600, IsVisible: isVisibleNow, false, false, true, false, false, true, false, 1280, 800, "Chrome_WidgetWin_1")]
                : [],
            ops,
            getForeground: () => isVisibleNow ? mainHwnd : 0,
            onLaunch: (_, _) => isVisibleNow = true);

        // Initial resolve sees the running process with no visible window — preferring
        // PID 9600 (owner of the hidden main window) over PID 4160 (GPU process).
        var resolved = WindowsTargetResolver.Resolve(spec, env);
        Assert.NotNull(resolved);
        Assert.Equal(9600, resolved!.ProcessId);
        Assert.Equal(0, resolved.MainWindowHandle);

        // ActivateAsync wakes the single-instance app via WorkBuddy.exe, detects the
        // revealed window, and brings it to foreground.
        var activated = await WindowsTargetResolver.ActivateAsync(resolved, CancellationToken.None, null, env);
        Assert.Equal(9600, activated.ProcessId);
        Assert.Equal(mainHwnd, activated.MainWindowHandle);
        Assert.Contains($"launch:{WorkBuddyLauncher}", ops);
        Assert.Contains($"bring:{mainHwnd}", ops);
    }

    [Fact]
    public async Task TrayHiddenWorkBuddyFallsBackToHiddenWindowWhenSingleInstanceLaunchDoesNotReveal()
    {
        var spec = WindowsForwardTargets.For(ShareAction.WorkBuddy)!;
        var ops = new List<string>();
        const nint hiddenHwnd = 0x88002;

        var processes = new[]
        {
            new ProcessSnapshot(9600, WorkBuddyAppExe, 0),
        };

        var env = BaseEnv(
            name => name == "WorkBuddy-app" ? processes : [],
            pids => pids.Contains(9600u)
                ? [new WindowCandidate(hiddenHwnd, 9600, IsVisible: false, false, false, true, false, false, true, false, 1280, 800, "Chrome_WidgetWin_1")]
                : [],
            ops,
            getForeground: () => hiddenHwnd);

        var resolved = WindowsTargetResolver.Resolve(spec, env)!;
        Assert.Equal(0, resolved.MainWindowHandle);

        var activated = await WindowsTargetResolver.ActivateAsync(resolved, CancellationToken.None, null, env);
        Assert.Equal(hiddenHwnd, activated.MainWindowHandle);
        Assert.Contains($"launch:{WorkBuddyLauncher}", ops);
        Assert.Contains($"bring:{hiddenHwnd}", ops);
    }

    [Fact]
    public async Task StaleHwndFromPreResolveIsRefreshedBeforeActivation()
    {
        var spec = WindowsForwardTargets.For(ShareAction.WorkBuddy)!;
        var ops = new List<string>();
        const nint staleHwnd = 0x1111;
        const nint freshHwnd = 0x2222;

        var preResolved = new ResolvedTarget(spec, ProcessId: 9000, MainWindowHandle: staleHwnd, ExePath: WorkBuddyAppExe);

        var env = BaseEnv(
            name => name == "WorkBuddy-app" ? [new ProcessSnapshot(9600, WorkBuddyAppExe, 0)] : [],
            pids => pids.Contains(9600u)
                ? [new WindowCandidate(freshHwnd, 9600, true, false, false, true, false, false, true, false, 1280, 800, "Chrome_WidgetWin_1")]
                : [],
            ops,
            isWindowValid: h => h == freshHwnd,
            isWindowVisible: h => h == freshHwnd,
            getForeground: () => freshHwnd);

        var activated = await WindowsTargetResolver.ActivateAsync(preResolved, CancellationToken.None, null, env);
        Assert.Equal(9600, activated.ProcessId);
        Assert.Equal(freshHwnd, activated.MainWindowHandle);
        Assert.DoesNotContain($"bring:{staleHwnd}", ops);
        Assert.Contains($"bring:{freshHwnd}", ops);
    }

    [Fact]
    public async Task ColdLaunchLaunchesLauncherStubWaitsForWorkBuddyAppAndChromiumReadiness()
    {
        var spec = WindowsForwardTargets.For(ShareAction.WorkBuddy)!;
        var ops = new List<string>();
        var delays = new List<TimeSpan>();
        const nint coldHwnd = 0x99001;
        var launched = false;
        var renderChecks = 0;

        var env = BaseEnv(
            name => launched && name == "WorkBuddy-app" ? [new ProcessSnapshot(9600, WorkBuddyAppExe, 0)] : [],
            pids => launched && pids.Contains(9600u)
                ? [new WindowCandidate(coldHwnd, 9600, true, false, false, true, false, false, true, false, 1280, 800, "Chrome_WidgetWin_1")]
                : [],
            ops,
            isChromium: h => h == coldHwnd,
            hasRenderWidget: _ => ++renderChecks >= 2,
            getForeground: () => coldHwnd,
            onLaunch: (_, _) => launched = true) with
        {
            ColdLaunchChromiumSettle = TimeSpan.FromMilliseconds(1200),
            DelayAsync = (span, _) => { delays.Add(span); return Task.CompletedTask; },
        };

        var resolved = WindowsTargetResolver.Resolve(spec, env)!;
        Assert.Null(resolved.ProcessId);
        Assert.Equal(0, resolved.MainWindowHandle);
        Assert.Equal(WorkBuddyLauncher, resolved.ExePath);

        var activated = await WindowsTargetResolver.ActivateAsync(resolved, CancellationToken.None, null, env);
        Assert.Equal(9600, activated.ProcessId);
        Assert.Equal(coldHwnd, activated.MainWindowHandle);
        Assert.Contains($"launch:{WorkBuddyLauncher}", ops);
        Assert.Contains("wait-idle:9600", ops);
        Assert.Contains(TimeSpan.FromMilliseconds(1200), delays);
        Assert.Contains($"bring:{coldHwnd}", ops);
    }

    [Fact]
    public async Task BringToForegroundRetriesWhenFirstAttemptIsBlocked()
    {
        var spec = WindowsForwardTargets.For(ShareAction.WorkBuddy)!;
        var ops = new List<string>();
        const nint mainHwnd = 0x77009;
        var attempts = 0;

        var env = BaseEnv(
            name => name == "WorkBuddy-app" ? [new ProcessSnapshot(9600, WorkBuddyAppExe, 0)] : [],
            pids => pids.Contains(9600u)
                ? [new WindowCandidate(mainHwnd, 9600, true, false, false, true, false, false, true, false, 1280, 800, "Chrome_WidgetWin_1")]
                : [],
            ops,
            bringToFront: h =>
            {
                attempts++;
                ops.Add($"bring:{h}#{attempts}");
                return (attempts >= 2, $"attempt={attempts}");
            },
            getForeground: () => attempts >= 2 ? mainHwnd : 0x5364);

        var resolved = new ResolvedTarget(spec, 9600, mainHwnd, WorkBuddyAppExe);
        var activated = await WindowsTargetResolver.ActivateAsync(resolved, CancellationToken.None, null, env);
        Assert.Equal(mainHwnd, activated.MainWindowHandle);
        Assert.Equal(2, attempts);
    }

    [Fact]
    public async Task BringToForegroundFallsBackToSingleInstanceLaunchWhenLockedByWeChat()
    {
        var spec = WindowsForwardTargets.For(ShareAction.WorkBuddy)!;
        var ops = new List<string>();
        const nint mainHwnd = 0x7700A;
        var relaunched = false;

        var env = BaseEnv(
            name => name == "WorkBuddy-app" ? [new ProcessSnapshot(9600, WorkBuddyAppExe, 0)] : [],
            pids => pids.Contains(9600u)
                ? [new WindowCandidate(mainHwnd, 9600, true, false, false, true, false, false, true, false, 1280, 800, "Chrome_WidgetWin_1")]
                : [],
            ops,
            onLaunch: (exe, _) => relaunched = true,
            bringToFront: h =>
            {
                ops.Add($"bring:{h}:relaunched={relaunched}");
                return (relaunched, relaunched ? "ok" : "locked");
            },
            getForeground: () => relaunched ? mainHwnd : 0x5364);

        var resolved = new ResolvedTarget(spec, 9600, mainHwnd, WorkBuddyAppExe);
        var activated = await WindowsTargetResolver.ActivateAsync(resolved, CancellationToken.None, null, env);
        Assert.Equal(mainHwnd, activated.MainWindowHandle);
        Assert.True(relaunched);
        Assert.Contains($"launch:{WorkBuddyLauncher}", ops);
        Assert.Contains($"bring:{mainHwnd}:relaunched=True", ops);
    }

    [Fact]
    public async Task HigherIntegrityTargetReportsUipiErrorInsteadOfSilentSuccess()
    {
        var spec = WindowsForwardTargets.For(ShareAction.WorkBuddy)!;
        const nint wbHwnd = 0x99001;
        const uint wbPid = 9600;
        var pasted = false;

        var env = new DeliveryEnvironment
        {
            ResolveTarget = _ => new ResolvedTarget(spec, (int)wbPid, wbHwnd, WorkBuddyAppExe),
            ActivateAsync = (target, _) => Task.FromResult(target),
            ForegroundWindow = () => wbHwnd,
            WindowProcessId = _ => wbPid,
            WindowProcessName = pid => pid == wbPid ? "WorkBuddy-app" : null,
            IsTargetHigherIntegrity = pid => pid == wbPid,
            WriteFileDropList = _ => true,
            WriteClipboardText = _ => true,
            SendCtrlV = () => { pasted = true; return true; },
            DelayAsync = (_, _) => Task.CompletedTask,
            ThisProcessId = () => 999,
        };

        var engine = new DeliveryEngine(env);
        var result = await engine.DeliverAsync(DeliveryFixtures.Batch(ShareAction.WorkBuddy, DeliveryFixtures.ArchivePath));

        Assert.Equal(BatchOutcomeKind.Failed, result.Outcome.Kind);
        Assert.Equal(DeliveryFailureKind.KeystrokeRejected, result.Failure);
        Assert.Contains("管理员", result.Outcome.Detail);
        Assert.False(pasted);
    }
}

public sealed class WorkBuddyDeliveryEngineTests
{
    private const string Archive = DeliveryFixtures.ArchivePath;

    [Fact]
    public async Task FailedWorkBuddyActivationNeverPastesIntoWeChatForegroundWindow()
    {
        var spec = WindowsForwardTargets.For(ShareAction.WorkBuddy)!;
        const nint wechatHwnd = 0x5000;
        const uint wechatPid = 5364;
        var ops = new List<string>();

        var env = new DeliveryEnvironment
        {
            ResolveTarget = _ => new ResolvedTarget(spec, ProcessId: null, MainWindowHandle: 0, ExePath: @"C:\Program Files\WorkBuddy\WorkBuddy.exe"),
            ActivateAsync = (target, _) => { ops.Add("activate"); return Task.FromResult(target); },
            ForegroundWindow = () => wechatHwnd,
            WindowProcessId = _ => wechatPid,
            WindowProcessName = pid => pid == wechatPid ? "Weixin" : null,
            WriteFileDropList = paths => { ops.Add($"files:{paths.Count}"); return true; },
            WriteClipboardText = text => { ops.Add($"text:{text}"); return true; },
            SendCtrlV = () => { ops.Add("ctrlv"); return true; },
            DelayAsync = (_, _) => Task.CompletedTask,
            ThisProcessId = () => 999,
            ForegroundTimeout = TimeSpan.FromMilliseconds(40),
            ForegroundPoll = TimeSpan.FromMilliseconds(5),
        };

        var engine = new DeliveryEngine(env);
        var result = await engine.DeliverAsync(DeliveryFixtures.Batch(ShareAction.WorkBuddy, Archive));

        Assert.False(result.Delivered);
        Assert.Equal(DeliveryFailureKind.DidNotBecomeActive, result.Failure);
        Assert.DoesNotContain("ctrlv", ops);
        Assert.Equal("files:1", ops[^1]);
    }

    [Fact]
    public async Task AlreadyOpenWorkBuddyFocusesComposerWaitsFocusSettleAndPastes()
    {
        var spec = WindowsForwardTargets.For(ShareAction.WorkBuddy)!;
        const nint wechatHwnd = 0x5000;
        const nint workBuddyHwnd = 0x9600;
        nint foreground = wechatHwnd;
        var ops = new List<string>();
        var delays = new List<TimeSpan>();

        var env = new DeliveryEnvironment
        {
            ResolveTarget = _ => new ResolvedTarget(spec, ProcessId: 9600, MainWindowHandle: workBuddyHwnd, ExePath: @"C:\Program Files\WorkBuddy\versions\5.12.3\WorkBuddy-app.exe"),
            ActivateAsync = (target, _) =>
            {
                ops.Add("activate");
                foreground = workBuddyHwnd;
                return Task.FromResult(target);
            },
            ForegroundWindow = () => foreground,
            WindowProcessId = hwnd => hwnd == workBuddyHwnd ? 9600u : 5364u,
            WindowProcessName = pid => pid == 9600u ? "WorkBuddy-app" : "Weixin",
            FocusTextInput = hwnd => { ops.Add($"focus:{hwnd}"); return hwnd == workBuddyHwnd; },
            WriteFileDropList = paths => { ops.Add($"files:{paths.Count}"); return true; },
            WriteClipboardText = text => { ops.Add($"text:{text}"); return true; },
            SendCtrlV = () => { ops.Add("ctrlv"); return true; },
            DelayAsync = (span, _) => { delays.Add(span); return Task.CompletedTask; },
            ThisProcessId = () => 999,
        };

        var engine = new DeliveryEngine(env);
        var result = await engine.DeliverAsync(DeliveryFixtures.Batch(ShareAction.WorkBuddy, Archive), prompt: "请帮我总结");

        Assert.True(result.Delivered);
        Assert.Equal(
            ["files:1", "activate", $"focus:{workBuddyHwnd}", "text:请帮我总结", "ctrlv", "files:1", "ctrlv"],
            ops);
        Assert.Contains(DeliveryEngine.ForegroundSettle, delays);
        Assert.Contains(DeliveryEngine.FocusSettle, delays);
        Assert.Contains(DeliveryEngine.BetweenPastes, delays);
    }

    [Fact]
    public async Task SiblingWorkBuddyAppProcessOwningForegroundIsAcceptedByProcessName()
    {
        var spec = WindowsForwardTargets.For(ShareAction.WorkBuddy)!;
        const nint siblingHwnd = 0x9601;
        var ops = new List<string>();

        var env = new DeliveryEnvironment
        {
            // Suppose initial resolve saw a windowless child PID 4160, while foreground
            // actually belongs to browser PID 9600 (also "WorkBuddy-app").
            ResolveTarget = _ => new ResolvedTarget(spec, ProcessId: 4160, MainWindowHandle: 0, ExePath: null),
            ActivateAsync = (target, _) => { ops.Add("activate"); return Task.FromResult(target); },
            ForegroundWindow = () => siblingHwnd,
            WindowProcessId = _ => 9600u,
            WindowProcessName = pid => pid == 9600u ? "WorkBuddy-app" : "Other",
            WriteFileDropList = paths => { ops.Add($"files:{paths.Count}"); return true; },
            WriteClipboardText = text => { ops.Add($"text:{text}"); return true; },
            SendCtrlV = () => { ops.Add("ctrlv"); return true; },
            DelayAsync = (_, _) => Task.CompletedTask,
            ThisProcessId = () => 999,
        };

        var engine = new DeliveryEngine(env);
        var result = await engine.DeliverAsync(DeliveryFixtures.Batch(ShareAction.WorkBuddy, Archive));

        Assert.True(result.Delivered);
        Assert.Contains("ctrlv", ops);
    }

    [Fact]
    public async Task ReadinessDrivenDeliverySkipsBlindForegroundAndFocusSleeps()
    {
        var spec = WindowsForwardTargets.For(ShareAction.WorkBuddy)!;
        const nint workBuddyHwnd = 0x9600;
        var delays = new List<TimeSpan>();
        var responsiveChecks = 0;
        var focusChecks = 0;

        var env = new DeliveryEnvironment
        {
            ResolveTarget = _ => new ResolvedTarget(spec, ProcessId: 9600, MainWindowHandle: workBuddyHwnd, ExePath: null),
            ActivateAsync = (target, _) => Task.FromResult(target),
            ForegroundWindow = () => workBuddyHwnd,
            WindowProcessId = _ => 9600u,
            WindowProcessName = _ => "WorkBuddy-app",
            IsWindowResponsive = hwnd => { responsiveChecks++; return hwnd == workBuddyHwnd; },
            FocusTextInput = _ => true,
            IsComposerFocused = hwnd => { focusChecks++; return hwnd == workBuddyHwnd; },
            WriteFileDropList = _ => true,
            WriteClipboardText = _ => true,
            SendCtrlV = () => true,
            DelayAsync = (span, _) => { delays.Add(span); return Task.CompletedTask; },
            ThisProcessId = () => 999,
        };

        var engine = new DeliveryEngine(env);
        var result = await engine.DeliverAsync(DeliveryFixtures.Batch(ShareAction.WorkBuddy, Archive));

        Assert.True(result.Delivered);
        Assert.Equal(1, responsiveChecks);
        Assert.Equal(1, focusChecks);
        // Single paste with immediate readiness incurs zero blind sleeps.
        Assert.Empty(delays);
    }

    [Fact]
    public async Task ReadinessDrivenMultiPasteUsesShortAdaptiveGapInsteadOfBlindWait()
    {
        var spec = WindowsForwardTargets.For(ShareAction.WorkBuddy)!;
        const nint workBuddyHwnd = 0x9600;
        var delays = new List<TimeSpan>();

        var env = new DeliveryEnvironment
        {
            ResolveTarget = _ => new ResolvedTarget(spec, ProcessId: 9600, MainWindowHandle: workBuddyHwnd, ExePath: null),
            ActivateAsync = (target, _) => Task.FromResult(target),
            ForegroundWindow = () => workBuddyHwnd,
            WindowProcessId = _ => 9600u,
            WindowProcessName = _ => "WorkBuddy-app",
            IsWindowResponsive = _ => true,
            FocusTextInput = _ => true,
            IsComposerFocused = _ => true,
            WriteFileDropList = _ => true,
            WriteClipboardText = _ => true,
            SendCtrlV = () => true,
            DelayAsync = (span, _) => { delays.Add(span); return Task.CompletedTask; },
            ThisProcessId = () => 999,
        };

        var engine = new DeliveryEngine(env);
        var result = await engine.DeliverAsync(DeliveryFixtures.Batch(ShareAction.WorkBuddy, Archive), prompt: "请总结");

        Assert.True(result.Delivered);
        Assert.Single(delays);
        Assert.Equal(DeliveryEngine.BetweenPastesFloor, delays[0]);
    }

    [Fact]
    public async Task DoubaoReadinessDrivenDeliveryExitsPrePasteHotkeyEarlyOnceComposerIsReady()
    {
        var spec = WindowsForwardTargets.For(ShareAction.Doubao)!;
        const nint doubaoHwnd = 0x8800;
        var delays = new List<TimeSpan>();
        var ops = new List<string>();

        var env = new DeliveryEnvironment
        {
            ResolveTarget = _ => new ResolvedTarget(spec, ProcessId: 8800, MainWindowHandle: doubaoHwnd, ExePath: null),
            ActivateAsync = (target, _) => Task.FromResult(target),
            ForegroundWindow = () => doubaoHwnd,
            WindowProcessId = _ => 8800u,
            WindowProcessName = _ => "Doubao",
            IsWindowResponsive = _ => true,
            FocusTextInput = _ => true,
            IsComposerFocused = _ => true,
            SendCtrlKey = key => { ops.Add($"ctrlkey:0x{key:X2}"); return true; },
            WriteFileDropList = _ => true,
            WriteClipboardText = text => { ops.Add($"text:{text}"); return true; },
            SendCtrlV = () => { ops.Add("ctrlv"); return true; },
            DelayAsync = (span, _) => { delays.Add(span); return Task.CompletedTask; },
            ThisProcessId = () => 999,
        };

        var engine = new DeliveryEngine(env);
        var result = await engine.DeliverAsync(DeliveryFixtures.Batch(ShareAction.Doubao, Archive), prompt: "总结");

        Assert.True(result.Delivered);
        Assert.Contains("ctrlkey:0x4A", ops);
        Assert.Contains("ctrlv", ops);
        Assert.Single(delays);
        Assert.Equal(DeliveryEngine.PrePasteHotkeyFloor, delays[0]);
    }

    [Fact]
    public async Task ColdLaunchWithComposerReadyProbeExitsImmediatelyWithoutFull1800msSleep()
    {
        var spec = WindowsForwardTargets.For(ShareAction.WorkBuddy)!;
        const nint coldHwnd = 0x99002;
        var launched = false;
        var probeCalls = 0;
        var delays = new List<TimeSpan>();

        var env = new TargetResolutionEnvironment
        {
            FindProcessesByName = name => launched && name == "WorkBuddy-app"
                ? [new ProcessSnapshot(9600, @"C:\Program Files\WorkBuddy\versions\5.13\WorkBuddy-app.exe", 0)]
                : [],
            EnumerateWindows = pids => launched && pids.Contains(9600u)
                ? [new WindowCandidate(coldHwnd, 9600, true, false, false, true, false, false, true, false, 1280, 800, "Chrome_WidgetWin_1")]
                : [],
            FindExecutable = _ => @"C:\Program Files\WorkBuddy\WorkBuddy.exe",
            IsRegisteredApplication = _ => true,
            AllowForeground = _ => { },
            Launch = (_, _) => launched = true,
            IsWindowValid = h => h == coldHwnd,
            IsWindowVisible = h => h == coldHwnd,
            IsChromiumWindow = h => h == coldHwnd,
            HasChromiumRenderWidget = _ => true,
            IsComposerReady = _ => ++probeCalls >= 2,
            WaitForInputIdle = (_, _) => { },
            BringToForeground = _ => (true, "ok"),
            GetForegroundWindow = () => coldHwnd,
            DelayAsync = (span, _) => { delays.Add(span); return Task.CompletedTask; },
            ColdLaunchChromiumSettle = TimeSpan.FromMilliseconds(1800),
        };

        var resolved = WindowsTargetResolver.Resolve(spec, env)!;
        var activated = await WindowsTargetResolver.ActivateAsync(resolved, CancellationToken.None, null, env);

        Assert.Equal(coldHwnd, activated.MainWindowHandle);
        Assert.Equal(2, probeCalls);
        Assert.DoesNotContain(TimeSpan.FromMilliseconds(1800), delays);
        Assert.Contains(TimeSpan.FromMilliseconds(25), delays);
    }

    [Theory]
    [InlineData("electron.app.Antigravity", "Antigravity")]
    [InlineData("Antigravity", "反重力")]
    [InlineData(@"C:\Users\me\AppData\Local\Programs\antigravity\Antigravity.exe", "Antigravity")]
    public void AntigravityCustomTargetResolvesProcessNameAumidAndRejectsWeChat(string bundleId, string displayName)
    {
        var spec = WindowsForwardTargets.ForCustom(new ForwardTarget(bundleId, displayName, DateTimeOffset.UtcNow));

        Assert.Contains("Antigravity", spec.ProcessNames);
        Assert.Equal("electron.app.Antigravity", spec.Aumid);
        Assert.True(spec.MatchesProcessName("Antigravity"));
        Assert.True(spec.MatchesProcessName("Antigravity.exe"));
        Assert.False(spec.MatchesProcessName("Weixin"));

        var unresolved = new ResolvedTarget(spec, ProcessId: null, MainWindowHandle: 0, ExePath: null);
        Assert.False(unresolved.OwnsForeground(0x1001, 5592, 999, "Weixin", hasProcessNameLookup: true));
        Assert.True(unresolved.OwnsForeground(0x2002, 34896, 999, "Antigravity", hasProcessNameLookup: true));
    }

    [Fact]
    public void GenericElectronAppsFolderAumidMapsToProcessName()
    {
        var spec = WindowsForwardTargets.ForCustom(new ForwardTarget("electron.app.Cursor", "Cursor", DateTimeOffset.UtcNow));
        Assert.Contains("Cursor", spec.ProcessNames);
        Assert.Equal("electron.app.Cursor", spec.Aumid);
        Assert.False(spec.MatchesProcessName("Weixin"));
    }
}
