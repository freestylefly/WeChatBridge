using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text;

namespace WeChatBridge.Windows.Services;

/// <summary>
/// Focuses the chat composer inside Electron / Chromium / native target windows
/// via native COM UI Automation 3 (<c>CUIAutomation8</c> + <c>ControlViewWalker</c>)
/// before <c>Ctrl+V</c> is sent — the Windows counterpart to macOS's
/// <c>AutoPaste.focusTextInput</c>.
///
/// Uses <c>ControlViewWalker</c> BFS (bounded by node count, depth, and time)
/// instead of <c>FindAll(TreeScope_Descendants)</c> because Electron/Chromium
/// top-level windows frequently return 0 results from <c>FindAll</c> while
/// exposing the full <c>Document → Group → Edit</c> subtree to tree walking.
/// </summary>
internal static class UiaComposerFocus
{
    private const int UiaBoundingRectanglePropertyId = 30001;
    private const int UiaControlTypePropertyId = 30003;
    private const int UiaHasKeyboardFocusPropertyId = 30008;
    private const int UiaIsKeyboardFocusablePropertyId = 30009;
    private const int UiaIsEnabledPropertyId = 30010;
    private const int UiaIsOffscreenPropertyId = 30022;
    private const int UiaValueIsReadOnlyPropertyId = 30046;
    private const int UiaEditControlTypeId = 50004;

    private const int MaxWalkNodes = 500;
    private const int MaxWalkDepth = 22;
    private const long MaxWalkMs = 1500;

    private static readonly Guid ClsidCuiAutomation8 = new("E22AD333-B25F-460C-83D0-0581107395C9");
    private static readonly Guid ClsidCuiAutomation = new("FF48DBA4-60EF-4201-AA87-54103EEF594E");

    internal readonly record struct ComposerCandidate(
        int Index,
        double Left,
        double Top,
        double Width,
        double Height,
        bool IsEnabled,
        bool IsOffscreen,
        bool IsReadOnly,
        bool IsKeyboardFocusable)
    {
        public double Bottom => Top + Height;
        public double Area => Width * Height;
    }

    internal static int? SelectBestCandidate(IReadOnlyList<ComposerCandidate> candidates)
    {
        ComposerCandidate? best = null;
        foreach (var candidate in candidates)
        {
            if (!candidate.IsEnabled || candidate.IsOffscreen || candidate.IsReadOnly)
                continue;
            if (!double.IsFinite(candidate.Left) || !double.IsFinite(candidate.Top)
                || !double.IsFinite(candidate.Width) || !double.IsFinite(candidate.Height))
                continue;
            if (candidate.Width < 40 || candidate.Height < 16)
                continue;

            if (best is null || IsBetter(candidate, best.Value))
                best = candidate;
        }
        return best?.Index;
    }

    private static bool IsBetter(ComposerCandidate candidate, ComposerCandidate incumbent)
    {
        if (candidate.IsKeyboardFocusable != incumbent.IsKeyboardFocusable)
            return candidate.IsKeyboardFocusable;
        // Prefer the bottommost composer box (chat inputs live near the bottom,
        // search bars live near the top). Within 24 px vertically, prefer the larger box.
        var bottomDelta = candidate.Bottom - incumbent.Bottom;
        if (Math.Abs(bottomDelta) > 24)
            return bottomDelta > 0;
        return candidate.Area > incumbent.Area;
    }

    public static bool Focus(nint hwnd, Action<string>? log = null)
    {
        if (hwnd == 0)
            return false;

        IUIAutomation? uia = null;
        IUIAutomationTreeWalker? walker = null;
        var owned = new List<IUIAutomationElement>();
        try
        {
            uia = CreateAutomation();
            if (uia is null)
            {
                log?.Invoke($"[focus-uia] hwnd={hwnd} unable to instantiate CUIAutomation");
                return false;
            }

            if (uia.get_ControlViewWalker(out walker) != 0 || walker is null)
            {
                log?.Invoke($"[focus-uia] hwnd={hwnd} get_ControlViewWalker failed");
                return false;
            }

            var queue = new Queue<(IUIAutomationElement Element, int Depth)>();
            if (uia.ElementFromHandle(hwnd, out var root) == 0 && root is not null)
            {
                owned.Add(root);
                queue.Enqueue((root, 0));
            }

            // Also seed the largest Chrome_RenderWidgetHostHWND child if present,
            // in case the top-level Chrome_WidgetWin_1 tree hides or delays it.
            var renderChild = FindLargestRenderChild(hwnd);
            if (renderChild != 0 && uia.ElementFromHandle(renderChild, out var childRoot) == 0 && childRoot is not null)
            {
                owned.Add(childRoot);
                queue.Enqueue((childRoot, 0));
            }

            if (queue.Count == 0)
            {
                log?.Invoke($"[focus-uia] hwnd={hwnd} ElementFromHandle returned null");
                return false;
            }

            var editElements = new List<IUIAutomationElement>();
            var candidates = new List<ComposerCandidate>();
            var visited = 0;
            var sw = Stopwatch.StartNew();

            while (queue.Count > 0 && visited < MaxWalkNodes && sw.ElapsedMilliseconds < MaxWalkMs)
            {
                var (current, depth) = queue.Dequeue();
                visited++;

                if (TryGetInt(current, UiaControlTypePropertyId) == UiaEditControlTypeId)
                {
                    if (TryGetRect(current, out var left, out var top, out var width, out var height))
                    {
                        var enabled = TryGetBool(current, UiaIsEnabledPropertyId, defaultValue: true);
                        var offscreen = TryGetBool(current, UiaIsOffscreenPropertyId, defaultValue: false);
                        var readOnly = TryGetBool(current, UiaValueIsReadOnlyPropertyId, defaultValue: false);
                        var focusable = TryGetBool(current, UiaIsKeyboardFocusablePropertyId, defaultValue: true);
                        editElements.Add(current);
                        candidates.Add(new ComposerCandidate(
                            editElements.Count - 1,
                            left, top, width, height,
                            enabled, offscreen, readOnly, focusable));
                    }
                }

                if (depth >= MaxWalkDepth)
                    continue;

                if (walker.GetFirstChildElement(current, out var child) == 0 && child is not null)
                {
                    while (child is not null && visited + queue.Count < MaxWalkNodes && sw.ElapsedMilliseconds < MaxWalkMs)
                    {
                        owned.Add(child);
                        queue.Enqueue((child, depth + 1));
                        if (walker.GetNextSiblingElement(child, out var next) != 0)
                            break;
                        child = next;
                    }
                }
            }

            var bestIndex = SelectBestCandidate(candidates);
            if (bestIndex is null)
            {
                log?.Invoke($"[focus-uia] hwnd={hwnd} visited={visited} edits={editElements.Count} usable=0 elapsedMs={sw.ElapsedMilliseconds}");
                return false;
            }

            var target = editElements[bestIndex.Value];
            var chosen = candidates.First(c => c.Index == bestIndex.Value);

            var setFocusHr = target.SetFocus();
            var hasFocus = setFocusHr == 0 && TryGetBool(target, UiaHasKeyboardFocusPropertyId, defaultValue: false);
            var clicked = false;

            // Electron/React contenteditable composers (e.g. WorkBuddy Slate/ProseMirror)
            // often need a real pointer click inside the editable box to activate their
            // internal editor selection before Ctrl+V. Guarded by WindowFromPoint so we
            // never click outside the target process's foreground window; cursor restored.
            if (!hasFocus || Native.GetForegroundWindow() == hwnd)
            {
                clicked = TryClickComposerPoint(hwnd, chosen);
                if (clicked)
                {
                    Thread.Sleep(40);
                    hasFocus = TryGetBool(target, UiaHasKeyboardFocusPropertyId, defaultValue: false) || hasFocus;
                }
            }

            var ok = hasFocus || clicked || setFocusHr == 0;
            log?.Invoke($"[focus-uia] hwnd={hwnd} visited={visited} edits={editElements.Count} chosen=({chosen.Left:0},{chosen.Top:0},{chosen.Width:0}x{chosen.Height:0}) setFocusHr=0x{setFocusHr:X8} clicked={clicked} hasFocus={hasFocus} elapsedMs={sw.ElapsedMilliseconds}");
            return ok;
        }
        catch (Exception ex)
        {
            log?.Invoke($"[focus-uia] hwnd={hwnd} failed: {ex.GetType().Name}: {ex.Message}");
            return false;
        }
        finally
        {
            foreach (var el in owned)
                ReleaseCom(el);
            ReleaseCom(walker);
            ReleaseCom(uia);
        }
    }

    private static nint FindLargestRenderChild(nint hwnd)
    {
        nint best = 0;
        long bestArea = -1;
        Native.EnumChildWindows(hwnd, (child, _) =>
        {
            var sb = new StringBuilder(64);
            Native.GetClassName(child, sb, sb.Capacity);
            if (sb.ToString() == "Chrome_RenderWidgetHostHWND")
            {
                if (Native.GetWindowRect(child, out var rect))
                {
                    var area = (long)(rect.Right - rect.Left) * (rect.Bottom - rect.Top);
                    if (area > bestArea)
                    {
                        bestArea = area;
                        best = child;
                    }
                }
                else if (best == 0)
                {
                    best = child;
                }
            }
            return true;
        }, 0);
        return best;
    }

    private static bool TryClickComposerPoint(nint hwnd, ComposerCandidate chosen)
    {
        if (Native.GetForegroundWindow() != hwnd)
            return false;

        Native.GetWindowThreadProcessId(hwnd, out var targetPid);
        if (targetPid == 0)
            return false;

        var clickX = (int)Math.Round(chosen.Left + Math.Min(chosen.Width * 0.35, Math.Max(20, chosen.Width * 0.5)));
        var clickY = (int)Math.Round(chosen.Top + chosen.Height * 0.5);

        var hitHwnd = Native.WindowFromPoint(new Native.POINT { X = clickX, Y = clickY });
        if (hitHwnd == 0)
            return false;
        Native.GetWindowThreadProcessId(hitHwnd, out var hitPid);
        if (hitPid != targetPid)
            return false;

        var hadCursor = Native.GetCursorPos(out var savedCursor);
        if (!Native.SetCursorPos(clickX, clickY))
            return false;

        var inputs = new Native.INPUT[]
        {
            new() { type = Native.InputMouse, u = new Native.INPUTUNION { mi = new Native.MOUSEINPUT { dwFlags = Native.MouseEventLeftDown } } },
            new() { type = Native.InputMouse, u = new Native.INPUTUNION { mi = new Native.MOUSEINPUT { dwFlags = Native.MouseEventLeftUp } } },
        };
        var sent = Native.SendInput((uint)inputs.Length, inputs, Marshal.SizeOf<Native.INPUT>()) == inputs.Length;
        if (hadCursor)
            Native.SetCursorPos(savedCursor.X, savedCursor.Y);
        return sent;
    }

    private static IUIAutomation? CreateAutomation()
    {
        var type = Type.GetTypeFromCLSID(ClsidCuiAutomation8) ?? Type.GetTypeFromCLSID(ClsidCuiAutomation);
        return type is null ? null : Activator.CreateInstance(type) as IUIAutomation;
    }

    private static int TryGetInt(IUIAutomationElement el, int propertyId)
    {
        if (el.GetCurrentPropertyValue(propertyId, out var raw) != 0)
            return 0;
        return raw is int i ? i : 0;
    }

    private static bool TryGetRect(IUIAutomationElement el, out double left, out double top, out double width, out double height)
    {
        left = top = width = height = 0;
        if (el.GetCurrentPropertyValue(UiaBoundingRectanglePropertyId, out var raw) != 0)
            return false;
        if (raw is double[] arr && arr.Length == 4)
        {
            left = arr[0];
            top = arr[1];
            width = arr[2];
            height = arr[3];
            return true;
        }
        return false;
    }

    private static bool TryGetBool(IUIAutomationElement el, int propertyId, bool defaultValue)
    {
        if (el.GetCurrentPropertyValue(propertyId, out var raw) != 0)
            return defaultValue;
        return raw is bool b ? b : defaultValue;
    }

    private static void ReleaseCom(object? obj)
    {
        if (obj is not null && Marshal.IsComObject(obj))
            Marshal.ReleaseComObject(obj);
    }

    // Minimal COM vtable declarations verified against Windows SDK 10.0.26100.0 UIAutomationClient.h.
    [ComImport, Guid("30CBE57D-D9D0-452A-AB13-7AC5AC4825EE"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IUIAutomation
    {
        [PreserveSig] int CompareElements(IUIAutomationElement el1, IUIAutomationElement el2, out int areSame);
        [PreserveSig] int CompareRuntimeIds(nint runtimeId1, nint runtimeId2, out int areSame);
        [PreserveSig] int GetRootElement(out IUIAutomationElement root);
        [PreserveSig] int ElementFromHandle(nint hwnd, out IUIAutomationElement element);
        [PreserveSig] int ElementFromPoint(Native.POINT pt, out IUIAutomationElement element);
        [PreserveSig] int GetFocusedElement(out IUIAutomationElement element);
        [PreserveSig] int GetRootElementBuildCache(nint cacheRequest, out IUIAutomationElement root);
        [PreserveSig] int ElementFromHandleBuildCache(nint hwnd, nint cacheRequest, out IUIAutomationElement element);
        [PreserveSig] int ElementFromPointBuildCache(Native.POINT pt, nint cacheRequest, out IUIAutomationElement element);
        [PreserveSig] int GetFocusedElementBuildCache(nint cacheRequest, out IUIAutomationElement element);
        [PreserveSig] int CreateTreeWalker(nint condition, out IUIAutomationTreeWalker walker);
        [PreserveSig] int get_ControlViewWalker(out IUIAutomationTreeWalker walker);
    }

    [ComImport, Guid("4042C624-389C-4AFC-A630-9DF854A541FC"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IUIAutomationTreeWalker
    {
        [PreserveSig] int GetParentElement(IUIAutomationElement element, out IUIAutomationElement parent);
        [PreserveSig] int GetFirstChildElement(IUIAutomationElement element, out IUIAutomationElement first);
        [PreserveSig] int GetLastChildElement(IUIAutomationElement element, out IUIAutomationElement last);
        [PreserveSig] int GetNextSiblingElement(IUIAutomationElement element, out IUIAutomationElement next);
    }

    [ComImport, Guid("D22108AA-8AC5-49A5-837B-37BBB3D7591E"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IUIAutomationElement
    {
        [PreserveSig] int SetFocus();
        [PreserveSig] int GetRuntimeId(out nint runtimeId);
        [PreserveSig] int FindFirst(int scope, nint condition, out IUIAutomationElement found);
        [PreserveSig] int FindAll(int scope, nint condition, out nint found);
        [PreserveSig] int FindFirstBuildCache(int scope, nint condition, nint cacheRequest, out IUIAutomationElement found);
        [PreserveSig] int FindAllBuildCache(int scope, nint condition, nint cacheRequest, out nint found);
        [PreserveSig] int BuildUpdatedCache(nint cacheRequest, out IUIAutomationElement updatedElement);
        [PreserveSig] int GetCurrentPropertyValue(int propertyId, [MarshalAs(UnmanagedType.Struct)] out object retVal);
    }

    private static class Native
    {
        public const uint InputMouse = 0;
        public const uint MouseEventLeftDown = 0x0002;
        public const uint MouseEventLeftUp = 0x0004;

        public delegate bool EnumWindowsProc(nint hwnd, nint lParam);

        [StructLayout(LayoutKind.Sequential)]
        public struct POINT { public int X; public int Y; }

        [StructLayout(LayoutKind.Sequential)]
        public struct RECT { public int Left; public int Top; public int Right; public int Bottom; }

        [StructLayout(LayoutKind.Sequential)]
        public struct INPUT { public uint type; public INPUTUNION u; }

        [StructLayout(LayoutKind.Explicit)]
        public struct INPUTUNION
        {
            [FieldOffset(0)] public MOUSEINPUT mi;
            [FieldOffset(0)] public KEYBDINPUT ki;
        }

        [StructLayout(LayoutKind.Sequential)]
        public struct MOUSEINPUT
        {
            public int dx;
            public int dy;
            public uint mouseData;
            public uint dwFlags;
            public uint time;
            public nuint dwExtraInfo;
        }

        [StructLayout(LayoutKind.Sequential)]
        public struct KEYBDINPUT
        {
            public ushort wVk;
            public ushort wScan;
            public uint dwFlags;
            public uint time;
            public nuint dwExtraInfo;
        }

        [DllImport("user32.dll")] public static extern nint GetForegroundWindow();
        [DllImport("user32.dll")] public static extern nint WindowFromPoint(POINT point);
        [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(nint hWnd, out uint processId);
        [DllImport("user32.dll")] [return: MarshalAs(UnmanagedType.Bool)] public static extern bool EnumChildWindows(nint hWndParent, EnumWindowsProc lpEnumFunc, nint lParam);
        [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern int GetClassName(nint hWnd, StringBuilder lpClassName, int nMaxCount);
        [DllImport("user32.dll")] [return: MarshalAs(UnmanagedType.Bool)] public static extern bool GetWindowRect(nint hWnd, out RECT lpRect);
        [DllImport("user32.dll")] [return: MarshalAs(UnmanagedType.Bool)] public static extern bool GetCursorPos(out POINT lpPoint);
        [DllImport("user32.dll")] [return: MarshalAs(UnmanagedType.Bool)] public static extern bool SetCursorPos(int X, int Y);
        [DllImport("user32.dll", SetLastError = true)] public static extern uint SendInput(uint nInputs, INPUT[] pInputs, int cbSize);
    }
}
