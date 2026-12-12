namespace WeChatBridge.Windows.Core.Delivery;

/// <summary>
/// A top-level Win32 window snapshot inspected while choosing which window of a
/// multi-process app (e.g. Electron/Chromium) should receive a forward.
/// </summary>
public readonly record struct WindowCandidate(
    nint Hwnd,
    uint ProcessId,
    bool IsVisible,
    bool IsIconic,
    bool IsCloaked,
    bool HasTitle,
    bool IsToolWindow,
    bool IsOwned,
    bool HasAppFrame,
    bool IsForeground,
    int Width,
    int Height,
    string ClassName)
{
    public long Area => Width > 0 && Height > 0 ? (long)Width * Height : 0;

    public bool IsChromiumWindow =>
        ClassName.StartsWith("Chrome_WidgetWin_", StringComparison.Ordinal);
}

/// <summary>
/// Pure window-ranking rules shared by <see cref="WindowsTargetResolver"/> and
/// unit tests. Multi-process Electron apps (WorkBuddy, Codex/ChatGPT, Claude,
/// Doubao, Cursor, VSCode) own helper/tray/tooltip windows alongside the real
/// chat window; ranking across all candidate PIDs picks the real app window
/// even when it is minimized or another helper process appeared first.
/// </summary>
public static class WindowSelector
{
    /// <summary>Minimum size for a foreground preference or hidden-main-window restore.</summary>
    public const int MinMainWindowWidth = 200;
    public const int MinMainWindowHeight = 150;

    /// <summary>
    /// Picks the best visible top-level window across all processes of a target.
    /// Minimized windows pass their restored (<c>rcNormalPosition</c>) size in
    /// <see cref="WindowCandidate.Width"/>/<see cref="WindowCandidate.Height"/>
    /// so a minimized main chat window beats small floating helper widgets.
    /// </summary>
    public static WindowCandidate? SelectBestVisible(IReadOnlyList<WindowCandidate> candidates)
    {
        WindowCandidate? best = null;
        for (var i = 0; i < candidates.Count; i++)
        {
            var candidate = candidates[i];
            if (candidate.Hwnd == 0 || !candidate.IsVisible || candidate.Area <= 0)
                continue;
            if (best is null || CompareVisible(candidate, best.Value) > 0)
                best = candidate;
        }
        return best;
    }

    /// <summary>
    /// Fallback for apps that hide their main window to the system tray
    /// (<c>IsVisible == false</c>): strictly requires a titled, unowned,
    /// non-toolwindow frame of main-window size so hidden Chromium utility
    /// windows (<c>Chrome_WidgetWin_0</c>, 0x0 helpers) are never surfaced.
    /// </summary>
    public static WindowCandidate? SelectBestHidden(IReadOnlyList<WindowCandidate> candidates)
    {
        WindowCandidate? best = null;
        for (var i = 0; i < candidates.Count; i++)
        {
            var candidate = candidates[i];
            if (candidate.Hwnd == 0 || candidate.IsVisible)
                continue;
            if (candidate.IsToolWindow || candidate.IsOwned || !candidate.HasTitle)
                continue;
            if (candidate.Width < MinMainWindowWidth || candidate.Height < MinMainWindowHeight)
                continue;
            var looksPrimary = candidate.HasAppFrame
                || string.Equals(candidate.ClassName, "Chrome_WidgetWin_1", StringComparison.Ordinal);
            if (!looksPrimary)
                continue;
            if (best is null || CompareHidden(candidate, best.Value) > 0)
                best = candidate;
        }
        return best;
    }

    private static int CompareVisible(WindowCandidate left, WindowCandidate right)
    {
        // 1. Primary top-level windows beat tool windows and owned popups/dialogs.
        var cmp = BoolScore(!left.IsToolWindow && !left.IsOwned)
            .CompareTo(BoolScore(!right.IsToolWindow && !right.IsOwned));
        if (cmp != 0) return cmp;

        // 2. Uncloaked windows on the current desktop beat DWM-cloaked frames.
        cmp = BoolScore(!left.IsCloaked).CompareTo(BoolScore(!right.IsCloaked));
        if (cmp != 0) return cmp;

        // 3. Titled windows beat untitled Chromium/Win32 helper windows.
        cmp = BoolScore(left.HasTitle).CompareTo(BoolScore(right.HasTitle));
        if (cmp != 0) return cmp;

        // 4. Standard app frames / Chromium top-level windows beat bare overlays.
        cmp = BoolScore(left.HasAppFrame || left.IsChromiumWindow)
            .CompareTo(BoolScore(right.HasAppFrame || right.IsChromiumWindow));
        if (cmp != 0) return cmp;

        // 5. If one main-sized window is already foreground, keep the window the user is using.
        var leftActive = left.IsForeground
            && left.Width >= MinMainWindowWidth
            && left.Height >= MinMainWindowHeight;
        var rightActive = right.IsForeground
            && right.Width >= MinMainWindowWidth
            && right.Height >= MinMainWindowHeight;
        cmp = BoolScore(leftActive).CompareTo(BoolScore(rightActive));
        if (cmp != 0) return cmp;

        // 6. Largest normal/restored area wins.
        return left.Area.CompareTo(right.Area);
    }

    private static int CompareHidden(WindowCandidate left, WindowCandidate right)
    {
        var cmp = BoolScore(string.Equals(left.ClassName, "Chrome_WidgetWin_1", StringComparison.Ordinal))
            .CompareTo(BoolScore(string.Equals(right.ClassName, "Chrome_WidgetWin_1", StringComparison.Ordinal)));
        if (cmp != 0) return cmp;

        return left.Area.CompareTo(right.Area);
    }

    private static int BoolScore(bool value) => value ? 1 : 0;
}
