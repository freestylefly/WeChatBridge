using System.Runtime.InteropServices;
using System.Text;
using WeChatBridge.Windows.Core.Delivery;

namespace WeChatBridge.Windows.Core.Interop;

/// <summary>
/// 转发链路需要的全部 Win32 入口，刻意保持最小：前台窗口读写、窗口恢复、
/// 一次键盘输入，以及一套不依赖 WPF/WinForms 的剪贴板原语。
///
/// macOS 端对应 <c>AutoPaste.swift</c>：那边合成按键需要「辅助功能」权限，
/// 只有用户能授予，拒绝后降级为「文件已在剪贴板」。Windows 的
/// <c>SendInput</c>/<c>SetForegroundWindow</c> 不需要任何权限声明——这是两端
/// 唯一不对等的地方，所以 Windows 没有 <c>notTrusted</c> 分支，但
/// <c>SetForegroundWindow</c> 受系统前台锁限制，因此带上
/// <c>AttachThreadInput</c> 作为同等的兜底手段。
/// </summary>
internal static class Win32
{
    internal const int SW_SHOW = 5;
    internal const int SW_RESTORE = 9;

    internal const uint ASFW_ANY = unchecked((uint)-1);

    internal const int GWL_STYLE = -16;
    internal const int GWL_EXSTYLE = -20;
    internal const uint GW_OWNER = 4;
    internal const int DWMWA_CLOAKED = 14;

    internal const int WS_CAPTION = 0x00C00000;
    internal const int WS_THICKFRAME = 0x00040000;
    internal const int WS_MINIMIZEBOX = 0x00020000;
    internal const int WS_MAXIMIZEBOX = 0x00010000;
    internal const int WS_CHILD = 0x40000000;
    internal const int WS_EX_TOOLWINDOW = 0x00000080;

    internal const uint CF_UNICODETEXT = 13;
    internal const uint CF_HDROP = 15;

    internal const uint GMEM_MOVEABLE = 0x0002;

    internal const ushort VK_CONTROL = 0x11;
    internal const ushort VK_MENU = 0x12;
    internal const ushort VK_J = 0x4A;
    internal const ushort VK_V = 0x56;
    internal const ushort VK_F24 = 0x87;

    internal const uint INPUT_KEYBOARD = 1;
    internal const uint KEYEVENTF_EXTENDEDKEY = 0x0001;
    internal const uint KEYEVENTF_KEYUP = 0x0002;
    internal const uint PM_NOREMOVE = 0x0000;
    internal const uint WM_NULL = 0x0000;
    internal const uint SMTO_ABORTIFHUNG = 0x0002;

    [DllImport("user32.dll")]
    internal static extern nint GetForegroundWindow();

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool SetForegroundWindow(nint hWnd);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool ShowWindow(nint hWnd, int nCmdShow);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool IsIconic(nint hWnd);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool IsWindow(nint hWnd);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool BringWindowToTop(nint hWnd);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool AllowSetForegroundWindow(uint dwProcessId);

    [DllImport("user32.dll")]
    internal static extern void SwitchToThisWindow(nint hWnd, [MarshalAs(UnmanagedType.Bool)] bool fAltTab);

    /// <summary>Returns the owning thread id; the process id is delivered via <paramref name="processId"/>.</summary>
    [DllImport("user32.dll")]
    internal static extern uint GetWindowThreadProcessId(nint hWnd, out uint processId);

    /// <summary>
    /// Borrows the foreground thread's input queue for one activation.
    /// <c>SetForegroundWindow</c> rejects calls from a process that is not the
    /// foreground process; sharing the input queue is the documented way to be
    /// allowed through, and is exactly what the shell does for its own activations.
    /// </summary>
    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool AttachThreadInput(uint idAttach, uint idAttachTo, [MarshalAs(UnmanagedType.Bool)] bool fAttach);

    [DllImport("kernel32.dll")]
    internal static extern nint OpenProcess(uint dwDesiredAccess, [MarshalAs(UnmanagedType.Bool)] bool bInheritHandle, uint dwProcessId);

    [DllImport("kernel32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool CloseHandle(nint hObject);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool OpenProcessToken(nint processHandle, uint desiredAccess, out nint tokenHandle);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool GetTokenInformation(nint tokenHandle, int tokenInformationClass, nint tokenInformation, int tokenInformationLength, out int returnLength);

    [DllImport("advapi32.dll")]
    internal static extern nint GetSidSubAuthorityCount(nint pSid);

    [DllImport("advapi32.dll")]
    internal static extern nint GetSidSubAuthority(nint pSid, uint nSubAuthority);

    /// <summary>
    /// Reads the process Mandatory Integrity Level RID (e.g. 0x2000 Medium,
    /// 0x3000 High) or null when the OS refuses access (which itself typically
    /// indicates a higher-integrity target under UIPI).
    /// </summary>
    internal static uint? TryGetProcessIntegrityLevel(uint processId)
    {
        const uint ProcessQueryLimitedInformation = 0x1000;
        const uint TokenQuery = 0x0008;
        const int TokenIntegrityLevel = 25;

        var handle = OpenProcess(ProcessQueryLimitedInformation, false, processId);
        if (handle == 0)
            return null;
        try
        {
            if (!OpenProcessToken(handle, TokenQuery, out var token))
                return null;
            try
            {
                GetTokenInformation(token, TokenIntegrityLevel, 0, 0, out var length);
                if (length <= 0)
                    return null;
                var buffer = Marshal.AllocHGlobal(length);
                try
                {
                    if (!GetTokenInformation(token, TokenIntegrityLevel, buffer, length, out _))
                        return null;
                    var sid = Marshal.ReadIntPtr(buffer);
                    if (sid == 0)
                        return null;
                    var countPtr = GetSidSubAuthorityCount(sid);
                    var count = Marshal.ReadByte(countPtr);
                    if (count == 0)
                        return null;
                    var ridPtr = GetSidSubAuthority(sid, (uint)(count - 1));
                    return (uint)Marshal.ReadInt32(ridPtr);
                }
                finally
                {
                    Marshal.FreeHGlobal(buffer);
                }
            }
            finally
            {
                CloseHandle(token);
            }
        }
        finally
        {
            CloseHandle(handle);
        }
    }

    /// <summary>
    /// True when <paramref name="targetProcessId"/> runs at a strictly higher
    /// Mandatory Integrity Level than the current process — in which case
    /// Windows UIPI silently drops <c>SendInput</c> keystrokes.
    /// </summary>
    internal static bool IsTargetHigherIntegrity(uint targetProcessId)
    {
        if (targetProcessId == 0)
            return false;
        var selfIl = TryGetProcessIntegrityLevel((uint)Environment.ProcessId);
        var targetIl = TryGetProcessIntegrityLevel(targetProcessId);
        return selfIl is not null && targetIl is not null && targetIl.Value > selfIl.Value;
    }

    [DllImport("kernel32.dll")]
    internal static extern uint GetCurrentThreadId();

    [StructLayout(LayoutKind.Sequential)]
    internal struct MSG
    {
        public nint hwnd;
        public uint message;
        public nuint wParam;
        public nint lParam;
        public uint time;
        public POINT pt;
    }

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool PeekMessage(out MSG lpMsg, nint hWnd, uint wMsgFilterMin, uint wMsgFilterMax, uint wRemoveMsg);

    /// <summary>
    /// <c>AttachThreadInput</c> fails with ERROR_INVALID_PARAMETER when called
    /// from a .NET ThreadPool thread that has no Win32 USER message queue yet.
    /// A single non-removing <c>PeekMessage</c> initializes the thread's queue.
    /// </summary>
    private static void EnsureThreadMessageQueue() =>
        PeekMessage(out _, 0, 0, 0, PM_NOREMOVE);

    [DllImport("user32.dll", SetLastError = true)]
    internal static extern uint SendInput(uint nInputs, INPUT[] pInputs, int cbSize);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool OpenClipboard(nint hWndNewOwner);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool EmptyClipboard();

    /// <summary>On success the clipboard owns <paramref name="hMem"/> — do not free it afterwards.</summary>
    [DllImport("user32.dll")]
    internal static extern nint SetClipboardData(uint uFormat, nint hMem);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool CloseClipboard();

    [DllImport("kernel32.dll")]
    internal static extern nint GlobalAlloc(uint uFlags, nuint dwBytes);

    [DllImport("kernel32.dll")]
    internal static extern nint GlobalLock(nint hMem);

    [DllImport("kernel32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool GlobalUnlock(nint hMem);

    [DllImport("kernel32.dll")]
    internal static extern nint GlobalFree(nint hMem);

    internal delegate bool EnumWindowsProc(nint hwnd, nint lParam);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool EnumWindows(EnumWindowsProc lpEnumFunc, nint lParam);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool IsWindowVisible(nint hWnd);

    [DllImport("user32.dll")]
    internal static extern int GetWindowTextLength(nint hWnd);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool EnumChildWindows(nint hWndParent, EnumWindowsProc lpEnumFunc, nint lParam);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    internal static extern int GetClassName(nint hWnd, StringBuilder lpClassName, int nMaxCount);

    [DllImport("user32.dll")]
    internal static extern nint SetFocus(nint hWnd);

    [DllImport("user32.dll")]
    internal static extern nint GetFocus();

    [DllImport("user32.dll", SetLastError = true)]
    internal static extern nint SendMessageTimeout(
        nint hWnd, uint msg, nuint wParam, nint lParam,
        uint fuFlags, uint uTimeout, out nuint lpdwResult);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool GetGUIThreadInfo(uint idThread, ref GUITHREADINFO lpgui);

    [StructLayout(LayoutKind.Sequential)]
    internal struct GUITHREADINFO
    {
        public int cbSize;
        public uint flags;
        public nint hwndActive;
        public nint hwndFocus;
        public nint hwndCapture;
        public nint hwndMenuOwner;
        public nint hwndMoveSize;
        public nint hwndCaret;
        public RECT rcCaret;
    }

    /// <summary>
    /// Probes whether <paramref name="hwnd"/>'s message loop is pumping by sending
    /// <c>WM_NULL</c> with <c>SMTO_ABORTIFHUNG</c> and a short timeout.
    /// </summary>
    internal static bool IsWindowResponsive(nint hwnd, uint timeoutMs = 30) =>
        hwnd != 0 && IsWindow(hwnd)
        && SendMessageTimeout(hwnd, WM_NULL, 0, 0, SMTO_ABORTIFHUNG, timeoutMs, out _) != 0;

    /// <summary>
    /// Returns the focused child HWND (or caret-owning HWND) on <paramref name="hwnd"/>'s
    /// UI thread via <c>GetGUIThreadInfo</c>, or 0 if none is focused.
    /// </summary>
    internal static nint GetFocusedChildWindow(nint hwnd)
    {
        if (hwnd == 0 || !IsWindow(hwnd))
            return 0;
        var threadId = GetWindowThreadProcessId(hwnd, out _);
        if (threadId == 0)
            return 0;
        var info = new GUITHREADINFO { cbSize = Marshal.SizeOf<GUITHREADINFO>() };
        if (!GetGUIThreadInfo(threadId, ref info))
            return 0;
        return info.hwndFocus != 0 ? info.hwndFocus : info.hwndCaret;
    }

    [DllImport("user32.dll")]
    internal static extern int GetWindowLong(nint hWnd, int nIndex);

    [DllImport("user32.dll")]
    internal static extern nint GetWindow(nint hWnd, uint uCmd);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool GetWindowRect(nint hWnd, out RECT lpRect);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    internal static extern bool GetWindowPlacement(nint hWnd, ref WINDOWPLACEMENT lpwndpl);

    [DllImport("dwmapi.dll")]
    internal static extern int DwmGetWindowAttribute(nint hwnd, int dwAttribute, out int pvAttribute, int cbAttribute);

    [StructLayout(LayoutKind.Sequential)]
    internal struct POINT
    {
        public int X;
        public int Y;
    }

    [StructLayout(LayoutKind.Sequential)]
    internal struct RECT
    {
        public int Left;
        public int Top;
        public int Right;
        public int Bottom;
    }

    [StructLayout(LayoutKind.Sequential)]
    internal struct WINDOWPLACEMENT
    {
        public int length;
        public int flags;
        public int showCmd;
        public POINT ptMinPosition;
        public POINT ptMaxPosition;
        public RECT rcNormalPosition;
    }

    /// <summary>
    /// Best-effort port of macOS's <c>focusTextInput</c>: point the keyboard at
    /// the control most likely to be the composer so the pasted Ctrl+V lands in
    /// the input box rather than the message list. Native edit classes win;
    /// for Electron/Chromium targets the render widget is focused — Chromium
    /// restores DOM focus to the last focused element, typically the composer.
    ///
    /// <c>SetFocus</c> across processes requires <c>AttachThreadInput</c> to the
    /// target window's thread; without it Win32 silently rejects the call and
    /// returns 0.
    /// </summary>
    internal static bool FocusTextInput(nint hwnd)
    {
        if (hwnd == 0 || !IsWindow(hwnd))
            return false;
        nint edit = 0, chromium = 0;
        long chromiumArea = -1;
        EnumChildWindows(hwnd, (child, _) =>
        {
            var name = new StringBuilder(64);
            GetClassName(child, name, name.Capacity);
            var cls = name.ToString();
            var isEdit = cls.StartsWith("Edit", StringComparison.Ordinal)
                || cls.StartsWith("RichEdit", StringComparison.OrdinalIgnoreCase)
                || cls.StartsWith("RICHEDIT", StringComparison.OrdinalIgnoreCase);
            if (edit == 0 && isEdit)
                edit = child;
            else if (cls is "Chrome_RenderWidgetHostHWND" or "MozillaWindowClass")
            {
                if (GetWindowRect(child, out var rect))
                {
                    var area = (long)(rect.Right - rect.Left) * (rect.Bottom - rect.Top);
                    if (area > chromiumArea)
                    {
                        chromiumArea = area;
                        chromium = child;
                    }
                }
                else if (chromium == 0)
                    chromium = child;
            }
            return true;
        }, 0);
        var target = edit != 0 ? edit : chromium;
        if (target == 0)
            return false;

        EnsureThreadMessageQueue();
        var targetThread = GetWindowThreadProcessId(target, out _);
        var current = GetCurrentThreadId();
        var attached = targetThread != 0
            && targetThread != current
            && AttachThreadInput(current, targetThread, true);
        try
        {
            var previous = SetFocus(target);
            return GetFocus() == target || previous != 0;
        }
        finally
        {
            if (attached)
                AttachThreadInput(current, targetThread, false);
        }
    }

    internal static bool IsChromiumTopLevelWindow(nint hwnd)
    {
        if (hwnd == 0 || !IsWindow(hwnd))
            return false;
        var sb = new StringBuilder(64);
        if (GetClassName(hwnd, sb, sb.Capacity) <= 0)
            return false;
        return sb.ToString().StartsWith("Chrome_WidgetWin_", StringComparison.Ordinal);
    }

    internal static bool HasChromiumRenderWidget(nint hwnd)
    {
        if (hwnd == 0 || !IsWindow(hwnd))
            return false;
        var found = false;
        EnumChildWindows(hwnd, (child, _) =>
        {
            var sb = new StringBuilder(64);
            if (GetClassName(child, sb, sb.Capacity) > 0 && sb.ToString() == "Chrome_RenderWidgetHostHWND")
            {
                found = true;
                return false;
            }
            return true;
        }, 0);
        return found;
    }

    /// <summary>
    /// Collects top-level window snapshots for all <paramref name="processIds"/>
    /// in a single <c>EnumWindows</c> pass. For minimized or hidden windows,
    /// <c>GetWindowPlacement.rcNormalPosition</c> supplies the restored size so
    /// minimized main windows are not outranked by small floating helpers.
    /// </summary>
    internal static List<WindowCandidate> EnumerateTopLevelWindows(IReadOnlySet<uint> processIds)
    {
        var results = new List<WindowCandidate>();
        if (processIds.Count == 0)
            return results;
        var foreground = GetForegroundWindow();
        EnumWindows((hwnd, _) =>
        {
            GetWindowThreadProcessId(hwnd, out var pid);
            if (!processIds.Contains(pid))
                return true;
            var style = GetWindowLong(hwnd, GWL_STYLE);
            if ((style & WS_CHILD) != 0)
                return true;
            var exStyle = GetWindowLong(hwnd, GWL_EXSTYLE);
            var visible = IsWindowVisible(hwnd);
            var iconic = IsIconic(hwnd);
            var titled = GetWindowTextLength(hwnd) > 0;
            var isToolWindow = (exStyle & WS_EX_TOOLWINDOW) != 0;
            var isOwned = GetWindow(hwnd, GW_OWNER) != 0;
            var hasAppFrame = (style & (WS_CAPTION | WS_THICKFRAME | WS_MINIMIZEBOX | WS_MAXIMIZEBOX)) != 0;
            var cloaked = 0;
            try { _ = DwmGetWindowAttribute(hwnd, DWMWA_CLOAKED, out cloaked, sizeof(int)); }
            catch { cloaked = 0; }

            var classBuilder = new StringBuilder(64);
            GetClassName(hwnd, classBuilder, classBuilder.Capacity);

            var (width, height) = MeasureWindow(hwnd, visible, iconic);
            results.Add(new WindowCandidate(
                Hwnd: hwnd,
                ProcessId: pid,
                IsVisible: visible,
                IsIconic: iconic,
                IsCloaked: cloaked != 0,
                HasTitle: titled,
                IsToolWindow: isToolWindow,
                IsOwned: isOwned,
                HasAppFrame: hasAppFrame,
                IsForeground: hwnd == foreground,
                Width: width,
                Height: height,
                ClassName: classBuilder.ToString()));
            return true;
        }, 0);
        return results;
    }

    private static (int Width, int Height) MeasureWindow(nint hwnd, bool visible, bool iconic)
    {
        if (iconic || !visible)
        {
            var placement = new WINDOWPLACEMENT { length = Marshal.SizeOf<WINDOWPLACEMENT>() };
            if (GetWindowPlacement(hwnd, ref placement))
            {
                var w = placement.rcNormalPosition.Right - placement.rcNormalPosition.Left;
                var h = placement.rcNormalPosition.Bottom - placement.rcNormalPosition.Top;
                if (w > 0 && h > 0)
                    return (w, h);
            }
        }
        if (GetWindowRect(hwnd, out var rect))
            return (rect.Right - rect.Left, rect.Bottom - rect.Top);
        return (0, 0);
    }

    /// <summary>
    /// The window a delivery should aim at for <paramref name="processId"/>: the
    /// highest-ranked visible top-level window. Process.MainWindowHandle is
    /// whatever the process touched first — Electron apps routinely own a 50px
    /// helper widget that wins it (Doubao's real 1200×800 window lost to a
    /// 52×52 widget on 2026-09-25), and pasting into that goes nowhere.
    /// </summary>
    internal static nint FindMainWindow(uint processId)
    {
        var candidates = EnumerateTopLevelWindows(new HashSet<uint> { processId });
        return WindowSelector.SelectBestVisible(candidates)?.Hwnd ?? 0;
    }

    /// <summary>
    /// One Ctrl+V. The macOS original posted ⌘V through the HID event tap so it
    /// arrived like a physical press; <c>SendInput</c> is the same promise on
    /// Windows — it lands in the real input stream, not a message queue the
    /// target might not pump.
    /// </summary>
    internal static bool SendCtrlV() => SendCtrlKey(VK_V);

    /// <summary>One Ctrl+key chord — e.g. Doubao's Ctrl+J for a new 工作任务.</summary>
    internal static bool SendCtrlKey(ushort virtualKey)
    {
        return SendInputs(
            Key(VK_CONTROL, keyUp: false),
            Key(virtualKey, keyUp: false),
            Key(virtualKey, keyUp: true),
            Key(VK_CONTROL, keyUp: true));
    }

    /// <summary>
    /// Restores the window if it is minimized, then asks for the foreground.
    /// Mirrors <c>restoreWindows</c> in AutoPaste.swift but far simpler: Windows
    /// only ever raises the window we are handed, never enumerates and unminimizes
    /// a whole app's window list — the same 「只动用户正看着的那一个窗口」 rule.
    /// </summary>
    internal static bool BringToForeground(nint hwnd) =>
        BringToForeground(hwnd, out _);

    internal static bool BringToForeground(nint hwnd, out string diagnostic)
    {
        if (hwnd == 0 || !IsWindow(hwnd))
        {
            diagnostic = hwnd == 0 ? "hwnd=0" : $"invalid-hwnd={hwnd}";
            return false;
        }

        // Restore iconic windows (preserving maximized state) and reveal hidden
        // tray windows, without calling SW_RESTORE on an already-maximized window.
        var wasIconic = IsIconic(hwnd);
        var wasVisible = IsWindowVisible(hwnd);
        if (wasIconic)
            ShowWindow(hwnd, SW_RESTORE);
        else if (!wasVisible)
            ShowWindow(hwnd, SW_SHOW);

        var targetThread = GetWindowThreadProcessId(hwnd, out var targetPid);
        if (GetForegroundWindow() == hwnd)
        {
            diagnostic = $"alreadyFg=True iconic={wasIconic} vis={wasVisible} targetPid={targetPid}";
            return true;
        }

        if (targetPid != 0)
            AllowSetForegroundWindow(targetPid);
        AllowSetForegroundWindow(ASFW_ANY);

        var directSet = SetForegroundWindow(hwnd);
        if (GetForegroundWindow() == hwnd)
        {
            diagnostic = $"direct=True set={directSet} iconic={wasIconic} vis={wasVisible} targetPid={targetPid}";
            return true;
        }

        var foreground = GetForegroundWindow();
        var foregroundThread = GetWindowThreadProcessId(foreground, out var foregroundPid);
        var attached = TryActivateWithAttach(hwnd, foregroundThread, targetThread, out var attachSet);
        if (GetForegroundWindow() == hwnd)
        {
            diagnostic = $"attach={attached} set={attachSet} unlock=False switchTo=False fgHwnd={foreground} fgPid={foregroundPid} targetPid={targetPid}";
            return true;
        }

        // SetForegroundWindow can be denied (or flash the taskbar while returning
        // true) when the system foreground lock is armed. Holding VK_MENU (Alt)
        // across SetForegroundWindow satisfies Windows's foreground-switch rule
        // (unlike VK_F24, which Windows 11 ignores for foreground-lock unlock).
        var unlockAttached = false;
        var unlockSet = false;
        var altDown = SendInputs(Key(VK_MENU, keyUp: false, extended: true));
        try
        {
            unlockAttached = TryActivateWithAttach(hwnd, foregroundThread, targetThread, out unlockSet);
        }
        finally
        {
            if (altDown)
                SendInputs(Key(VK_MENU, keyUp: true, extended: true));
        }
        if (GetForegroundWindow() == hwnd)
        {
            diagnostic = $"attach={unlockAttached} set={unlockSet} unlock=True switchTo=False fgHwnd={foreground} fgPid={foregroundPid} targetPid={targetPid}";
            return true;
        }

        // Final escalation: SwitchToThisWindow simulates Alt+Tab activation
        // (unminimizes if needed and switches foreground without stray Alt keys).
        SwitchToThisWindow(hwnd, fAltTab: true);
        var switchSet = SetForegroundWindow(hwnd);
        var finalFg = GetForegroundWindow();
        var succeeded = finalFg == hwnd;
        diagnostic = $"attach={attached} set={switchSet} unlock=True switchTo=True ok={succeeded} fgHwnd={foreground} finalFg={finalFg} fgPid={foregroundPid} targetPid={targetPid}";
        return succeeded;
    }

    private static bool TryActivateWithAttach(nint hwnd, uint foregroundThread, uint targetThread, out bool setResult)
    {
        EnsureThreadMessageQueue();
        var current = GetCurrentThreadId();
        var attachedFg = foregroundThread != 0
            && foregroundThread != current
            && AttachThreadInput(current, foregroundThread, true);
        var attachedTarget = targetThread != 0
            && targetThread != current
            && targetThread != foregroundThread
            && AttachThreadInput(current, targetThread, true);
        try
        {
            BringWindowToTop(hwnd);
            setResult = SetForegroundWindow(hwnd);
            return attachedFg || attachedTarget;
        }
        finally
        {
            if (attachedTarget)
                AttachThreadInput(current, targetThread, false);
            if (attachedFg)
                AttachThreadInput(current, foregroundThread, false);
        }
    }

    private static bool SendInputs(params INPUT[] inputs) =>
        SendInput((uint)inputs.Length, inputs, Marshal.SizeOf<INPUT>()) == inputs.Length;

    private static INPUT Key(ushort virtualKey, bool keyUp, bool extended = false) => new()
    {
        type = INPUT_KEYBOARD,
        u = new INPUTUNION
        {
            ki = new KEYBDINPUT
            {
                wVk = virtualKey,
                wScan = 0,
                dwFlags = (keyUp ? KEYEVENTF_KEYUP : 0) | (extended ? KEYEVENTF_EXTENDEDKEY : 0),
                time = 0,
                dwExtraInfo = 0,
            },
        },
    };

    // The union must carry MOUSEINPUT even though only keyboard input is sent:
    // SendInput sizes INPUT by its largest member (32 bytes on x64), and a
    // struct declared with only KEYBDINPUT would be handed a wrong cbSize.
    [StructLayout(LayoutKind.Sequential)]
    internal struct INPUT
    {
        public uint type;
        public INPUTUNION u;
    }

    [StructLayout(LayoutKind.Explicit)]
    internal struct INPUTUNION
    {
        [FieldOffset(0)] public MOUSEINPUT mi;
        [FieldOffset(0)] public KEYBDINPUT ki;
        [FieldOffset(0)] public HARDWAREINPUT hi;
    }

    [StructLayout(LayoutKind.Sequential)]
    internal struct MOUSEINPUT
    {
        public int dx;
        public int dy;
        public uint mouseData;
        public uint dwFlags;
        public uint time;
        public nuint dwExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    internal struct KEYBDINPUT
    {
        public ushort wVk;
        public ushort wScan;
        public uint dwFlags;
        public uint time;
        public nuint dwExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    internal struct HARDWAREINPUT
    {
        public uint uMsg;
        public ushort wParamL;
        public ushort wParamH;
    }
}
