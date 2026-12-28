using System.Collections.Concurrent;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text;

namespace WeChatBridge.Windows.Services;

/// <summary>
/// Focuses the chat composer inside Electron / Chromium / native target windows
/// via native COM UI Automation 3 (<c>CUIAutomation8</c>).
///
/// Three-tier fast path:
/// 1. 0 ms focused-element check: queries <c>GetFocusedElement()</c>; if keyboard
///    focus already rests on an editable composer belonging to the target process
///    (WorkBuddy <c>Edit</c>, Antigravity <c>ComboBox "Message input"</c>, Doubao
///    ProseMirror/tiptap <c>Group</c>, or contenteditable <c>Document</c>), returns
///    immediately without touching the UIA tree or mouse.
/// 2. &lt;2 ms relative-coordinate cache: keyed by <c>(hwnd, width, height)</c>;
///    validates foreground + <c>WindowFromPoint</c> PID guard before clicking and
///    confirms focus landed on an editable composer, invalidating on miss.
/// 3. Bounded <c>ControlViewWalker</c> BFS: only on first delivery or after window
///    resize; no blind <c>Thread.Sleep</c>.
/// </summary>
internal static class UiaComposerFocus
{
    private const int UiaBoundingRectanglePropertyId = 30001;
    private const int UiaProcessIdPropertyId = 30002;
    private const int UiaControlTypePropertyId = 30003;
    private const int UiaNamePropertyId = 30005;
    private const int UiaHasKeyboardFocusPropertyId = 30008;
    private const int UiaIsKeyboardFocusablePropertyId = 30009;
    private const int UiaIsEnabledPropertyId = 30010;
    private const int UiaClassNamePropertyId = 30012;
    private const int UiaIsOffscreenPropertyId = 30022;
    private const int UiaIsTextPatternAvailablePropertyId = 30040;
    private const int UiaIsValuePatternAvailablePropertyId = 30043;
    private const int UiaValueIsReadOnlyPropertyId = 30046;

    internal const int UiaComboBoxControlTypeId = 50003;
    internal const int UiaEditControlTypeId = 50004;
    internal const int UiaGroupControlTypeId = 50026;
    internal const int UiaDocumentControlTypeId = 50030;

    private const int MaxWalkNodes = 500;
    private const int MaxWalkDepth = 22;
    private const long MaxWalkMs = 1500;

    private const int ColdProbeMaxNodes = 300;
    private const long ColdProbeMaxMs = 40;

    private static readonly Guid ClsidCuiAutomation8 = new("E22AD333-B25F-460C-83D0-0581107395C9");
    private static readonly Guid ClsidCuiAutomation = new("FF48DBA4-60EF-4201-AA87-54103EEF594E");

    private static readonly string[] RichEditorClassHints =
    [
        "ProseMirror",
        "tiptap",
        "ql-editor",
        "DraftEditor",
        "slate",
        "lexical",
        "contenteditable",
        "composer",
        "chat-input",
        "cursor-text",
    ];

    private static readonly ComposerPointCache SharedCache = new();

    internal sealed class ComposerPointCache
    {
        private readonly record struct Entry(int WindowWidth, int WindowHeight, int RelX, int RelY);
        private readonly ConcurrentDictionary<nint, Entry> _entries = new();

        public void Set(nint hwnd, int winLeft, int winTop, int winWidth, int winHeight, int clickX, int clickY)
        {
            if (hwnd == 0 || winWidth <= 0 || winHeight <= 0)
                return;
            var relX = clickX - winLeft;
            var relY = clickY - winTop;
            if (relX <= 0 || relX >= winWidth || relY <= 0 || relY >= winHeight)
                return;
            _entries[hwnd] = new Entry(winWidth, winHeight, relX, relY);
        }

        public bool TryGetScreenPoint(
            nint hwnd,
            int winLeft,
            int winTop,
            int winWidth,
            int winHeight,
            out int x,
            out int y)
        {
            x = y = 0;
            if (hwnd == 0 || winWidth <= 0 || winHeight <= 0)
                return false;
            if (!_entries.TryGetValue(hwnd, out var entry))
                return false;
            if (entry.WindowWidth != winWidth || entry.WindowHeight != winHeight)
            {
                _entries.TryRemove(hwnd, out _);
                return false;
            }
            x = winLeft + entry.RelX;
            y = winTop + entry.RelY;
            return true;
        }

        public void Invalidate(nint hwnd) => _entries.TryRemove(hwnd, out _);
        public void Clear() => _entries.Clear();
    }

    internal readonly record struct ComposerCandidate(
        int Index,
        double Left,
        double Top,
        double Width,
        double Height,
        bool IsEnabled,
        bool IsOffscreen,
        bool IsReadOnly,
        bool IsKeyboardFocusable,
        int ControlType = UiaEditControlTypeId,
        bool HasTextOrValuePattern = true,
        string? ClassName = null,
        bool HasValuePattern = true)
    {
        public double Bottom => Top + Height;
        public double Area => Width * Height;
    }

    /// <summary>
    /// Classifies whether a UIA control is an editable chat composer across frameworks:
    /// - WorkBuddy / Codex / Claude / native: <c>Edit(50004)</c>
    /// - Antigravity: <c>ComboBox(50003)</c> (<c>Name="Message input"</c>, Text/Value pattern, writable)
    /// - Doubao: <c>Group(50026)</c> (<c>Class="tiptap ProseMirror ..."</c>, TextPattern=True,
    ///   ValuePattern=False so <c>ValueIsReadOnly</c> is unavailable and must not disqualify it)
    /// - Generic contenteditable: <c>Document(50030)</c> (Text/Value pattern, writable)
    /// </summary>
    internal static bool IsEditableComposerControl(
        int controlType,
        bool isEnabled,
        bool isOffscreen,
        bool isReadOnly,
        bool hasTextOrValuePattern,
        string? className = null,
        bool isKeyboardFocusable = true,
        bool hasValuePattern = true)
    {
        if (!isEnabled || isOffscreen)
            return false;

        // Doubao's ProseMirror Group exposes TextPattern without ValuePattern;
        // UIA's Value.IsReadOnly defaults to true when ValuePattern is absent.
        if (controlType == UiaGroupControlTypeId)
        {
            return isKeyboardFocusable
                && hasTextOrValuePattern
                && (!hasValuePattern || !isReadOnly)
                && HasRichEditorClass(className);
        }

        if (isReadOnly)
            return false;

        return controlType switch
        {
            UiaEditControlTypeId => true,
            UiaComboBoxControlTypeId => hasTextOrValuePattern,
            UiaDocumentControlTypeId => hasTextOrValuePattern,
            _ => false,
        };
    }

    internal static bool ShouldAllowPointClick(nint targetHwnd, uint targetPid, nint foregroundHwnd, uint pointPid) =>
        targetHwnd != 0
        && targetPid != 0
        && foregroundHwnd == targetHwnd
        && pointPid == targetPid;

    internal static int? SelectBestCandidate(IReadOnlyList<ComposerCandidate> candidates)
    {
        ComposerCandidate? best = null;
        foreach (var candidate in candidates)
        {
            if (!IsEditableComposerControl(
                    candidate.ControlType,
                    candidate.IsEnabled,
                    candidate.IsOffscreen,
                    candidate.IsReadOnly,
                    candidate.HasTextOrValuePattern,
                    candidate.ClassName,
                    candidate.IsKeyboardFocusable,
                    candidate.HasValuePattern))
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
        // Prefer dedicated input controls (Edit / ComboBox / ProseMirror Group)
        // over broad Document containers when both are candidates.
        var candidatePriority = ControlTypePriority(candidate.ControlType);
        var incumbentPriority = ControlTypePriority(incumbent.ControlType);
        if (candidatePriority != incumbentPriority)
            return candidatePriority > incumbentPriority;
        // Prefer the bottommost composer box (chat inputs live near the bottom,
        // search bars live near the top). Within 24 px vertically, prefer the larger box.
        var bottomDelta = candidate.Bottom - incumbent.Bottom;
        if (Math.Abs(bottomDelta) > 24)
            return bottomDelta > 0;
        return candidate.Area > incumbent.Area;
    }

    private static int ControlTypePriority(int controlType) => controlType switch
    {
        UiaEditControlTypeId => 3,
        UiaComboBoxControlTypeId => 2,
        UiaGroupControlTypeId => 2,
        UiaDocumentControlTypeId => 1,
        _ => 0,
    };

    /// <summary>
    /// Fast 0 ms check via <c>GetFocusedElement()</c>: true when keyboard focus
    /// already sits on an editable composer owned by <paramref name="hwnd"/>'s process.
    /// </summary>
    public static bool IsComposerFocused(nint hwnd) =>
        IsComposerFocused(hwnd, log: null);

    public static bool IsComposerFocused(nint hwnd, Action<string>? log)
    {
        if (hwnd == 0)
            return false;
        Native.GetWindowThreadProcessId(hwnd, out var targetPid);
        if (targetPid == 0)
            return false;

        IUIAutomation? uia = null;
        try
        {
            uia = CreateAutomation();
            if (uia is null)
                return false;
            return IsFocusedElementEditable(uia, hwnd, targetPid, updateCache: true);
        }
        catch (Exception ex)
        {
            log?.Invoke($"[focus-uia] IsComposerFocused hwnd={hwnd} failed: {ex.GetType().Name}: {ex.Message}");
            return false;
        }
        finally
        {
            ReleaseCom(uia);
        }
    }

    /// <summary>
    /// Lightweight composer existence probe used during Chromium/Electron cold launch
    /// so delivery starts as soon as the composer mounts instead of sleeping 1800 ms.
    /// </summary>
    public static bool HasComposerReady(nint hwnd, Action<string>? log = null)
    {
        if (hwnd == 0)
            return false;
        Native.GetWindowThreadProcessId(hwnd, out var targetPid);
        if (targetPid == 0)
            return false;

        IUIAutomation? uia = null;
        IUIAutomationTreeWalker? walker = null;
        var owned = new List<IUIAutomationElement>();
        try
        {
            uia = CreateAutomation();
            if (uia is null)
                return false;
            if (IsFocusedElementEditable(uia, hwnd, targetPid, updateCache: true))
                return true;

            if (uia.get_ControlViewWalker(out walker) != 0 || walker is null)
                return false;

            var queue = SeedWalkQueue(uia, hwnd, owned);
            var visited = 0;
            var sw = Stopwatch.StartNew();
            while (queue.Count > 0 && visited < ColdProbeMaxNodes && sw.ElapsedMilliseconds < ColdProbeMaxMs)
            {
                var (current, depth) = queue.Dequeue();
                visited++;

                if (TryBuildComposerCandidate(current, 0, out var candidate)
                    && IsEditableComposerControl(
                        candidate.ControlType,
                        candidate.IsEnabled,
                        candidate.IsOffscreen,
                        candidate.IsReadOnly,
                        candidate.HasTextOrValuePattern,
                        candidate.ClassName,
                        candidate.IsKeyboardFocusable,
                        candidate.HasValuePattern)
                    && candidate.Width >= 40 && candidate.Height >= 16)
                {
                    return true;
                }

                if (depth >= MaxWalkDepth)
                    continue;
                EnqueueChildren(walker, current, depth, queue, owned, visited, ColdProbeMaxNodes, sw, ColdProbeMaxMs);
            }
            return false;
        }
        catch (Exception ex)
        {
            log?.Invoke($"[focus-uia] HasComposerReady hwnd={hwnd} failed: {ex.GetType().Name}: {ex.Message}");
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

    public static bool Focus(nint hwnd, Action<string>? log = null)
    {
        if (hwnd == 0)
            return false;

        Native.GetWindowThreadProcessId(hwnd, out var targetPid);
        if (targetPid == 0)
            return false;

        var sw = Stopwatch.StartNew();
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

            // Tier 1 (0 ms fast path): keyboard focus is already on an editable composer.
            if (IsFocusedElementEditable(uia, hwnd, targetPid, updateCache: true))
            {
                log?.Invoke($"[focus-uia] hwnd={hwnd} path=fast-focused elapsedMs={sw.Elapsed.TotalMilliseconds:F1}");
                return true;
            }

            // Tier 2 (<2 ms fast path): relative-coordinate cache hit with PID guard.
            if (Native.GetWindowRect(hwnd, out var winRect))
            {
                var winW = winRect.Right - winRect.Left;
                var winH = winRect.Bottom - winRect.Top;
                if (SharedCache.TryGetScreenPoint(hwnd, winRect.Left, winRect.Top, winW, winH, out var cachedX, out var cachedY))
                {
                    if (TryClickScreenPoint(hwnd, targetPid, cachedX, cachedY))
                    {
                        if (IsFocusedElementEditable(uia, hwnd, targetPid, updateCache: false))
                        {
                            log?.Invoke($"[focus-uia] hwnd={hwnd} path=fast-cache pt=({cachedX},{cachedY}) elapsedMs={sw.Elapsed.TotalMilliseconds:F1}");
                            return true;
                        }
                        SharedCache.Invalidate(hwnd);
                        log?.Invoke($"[focus-uia] hwnd={hwnd} cache-miss-invalidated pt=({cachedX},{cachedY})");
                    }
                }
            }

            // Tier 3: bounded ControlViewWalker BFS.
            if (uia.get_ControlViewWalker(out walker) != 0 || walker is null)
            {
                log?.Invoke($"[focus-uia] hwnd={hwnd} get_ControlViewWalker failed");
                return false;
            }

            var queue = SeedWalkQueue(uia, hwnd, owned);
            if (queue.Count == 0)
            {
                log?.Invoke($"[focus-uia] hwnd={hwnd} ElementFromHandle returned null");
                return false;
            }

            var matchedElements = new List<IUIAutomationElement>();
            var candidates = new List<ComposerCandidate>();
            var visited = 0;

            while (queue.Count > 0 && visited < MaxWalkNodes && sw.ElapsedMilliseconds < MaxWalkMs)
            {
                var (current, depth) = queue.Dequeue();
                visited++;

                if (TryBuildComposerCandidate(current, matchedElements.Count, out var candidate)
                    && IsEditableComposerControl(
                        candidate.ControlType,
                        candidate.IsEnabled,
                        candidate.IsOffscreen,
                        candidate.IsReadOnly,
                        candidate.HasTextOrValuePattern,
                        candidate.ClassName,
                        candidate.IsKeyboardFocusable,
                        candidate.HasValuePattern))
                {
                    matchedElements.Add(current);
                    candidates.Add(candidate);
                }

                if (depth >= MaxWalkDepth)
                    continue;
                EnqueueChildren(walker, current, depth, queue, owned, visited, MaxWalkNodes, sw, MaxWalkMs);
            }

            var bestIndex = SelectBestCandidate(candidates);
            if (bestIndex is null)
            {
                log?.Invoke($"[focus-uia] hwnd={hwnd} path=bfs-none visited={visited} matched={matchedElements.Count} elapsedMs={sw.Elapsed.TotalMilliseconds:F1}");
                return false;
            }

            var target = matchedElements[bestIndex.Value];
            var chosen = candidates.First(c => c.Index == bestIndex.Value);

            var setFocusHr = target.SetFocus();
            var hasFocus = setFocusHr == 0 && TryGetBool(target, UiaHasKeyboardFocusPropertyId, defaultValue: false);
            var clicked = false;

            var (clickX, clickY) = ComputeClickPoint(chosen);
            if (!hasFocus || Native.GetForegroundWindow() == hwnd)
            {
                clicked = TryClickScreenPoint(hwnd, targetPid, clickX, clickY);
                if (clicked)
                    hasFocus = TryGetBool(target, UiaHasKeyboardFocusPropertyId, defaultValue: false) || hasFocus;
            }

            SaveToCoordCache(hwnd, clickX, clickY);

            var ok = hasFocus || clicked || setFocusHr == 0;
            log?.Invoke($"[focus-uia] hwnd={hwnd} path=bfs visited={visited} matched={matchedElements.Count} type={chosen.ControlType} chosen=({chosen.Left:0},{chosen.Top:0},{chosen.Width:0}x{chosen.Height:0}) setFocusHr=0x{setFocusHr:X8} clicked={clicked} hasFocus={hasFocus} elapsedMs={sw.Elapsed.TotalMilliseconds:F1}");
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

    private static bool IsFocusedElementEditable(
        IUIAutomation uia,
        nint hwnd,
        uint targetPid,
        bool updateCache)
    {
        if (uia.GetFocusedElement(out var focused) != 0 || focused is null)
            return false;
        try
        {
            var focusedPid = (uint)TryGetInt(focused, UiaProcessIdPropertyId);
            if (focusedPid != targetPid && !IsSameProcessName(focusedPid, targetPid))
                return false;

            if (!TryBuildComposerCandidate(focused, 0, out var candidate))
                return false;
            if (!IsEditableComposerControl(
                    candidate.ControlType,
                    candidate.IsEnabled,
                    candidate.IsOffscreen,
                    candidate.IsReadOnly,
                    candidate.HasTextOrValuePattern,
                    candidate.ClassName,
                    candidate.IsKeyboardFocusable,
                    candidate.HasValuePattern))
                return false;

            if (updateCache && candidate.Width >= 40 && candidate.Height >= 16)
            {
                var (clickX, clickY) = ComputeClickPoint(candidate);
                SaveToCoordCache(hwnd, clickX, clickY);
            }
            return true;
        }
        finally
        {
            ReleaseCom(focused);
        }
    }

    private static bool TryBuildComposerCandidate(
        IUIAutomationElement el,
        int index,
        out ComposerCandidate candidate)
    {
        candidate = default;
        var controlType = TryGetInt(el, UiaControlTypePropertyId);
        if (controlType is not (UiaEditControlTypeId or UiaComboBoxControlTypeId or UiaGroupControlTypeId or UiaDocumentControlTypeId))
            return false;

        var enabled = TryGetBool(el, UiaIsEnabledPropertyId, defaultValue: true);
        var offscreen = TryGetBool(el, UiaIsOffscreenPropertyId, defaultValue: false);
        if (!enabled || offscreen)
            return false;

        var focusable = TryGetBool(el, UiaIsKeyboardFocusablePropertyId, defaultValue: true);
        var hasValue = TryGetBool(el, UiaIsValuePatternAvailablePropertyId, defaultValue: false);
        var hasText = TryGetBool(el, UiaIsTextPatternAvailablePropertyId, defaultValue: false);
        var readOnly = hasValue && TryGetBool(el, UiaValueIsReadOnlyPropertyId, defaultValue: false);
        string? className = controlType == UiaGroupControlTypeId ? TryGetString(el, UiaClassNamePropertyId) : null;

        TryGetRect(el, out var left, out var top, out var width, out var height);
        candidate = new ComposerCandidate(
            Index: index,
            Left: left,
            Top: top,
            Width: width,
            Height: height,
            IsEnabled: enabled,
            IsOffscreen: offscreen,
            IsReadOnly: readOnly,
            IsKeyboardFocusable: focusable,
            ControlType: controlType,
            HasTextOrValuePattern: hasText || hasValue,
            ClassName: className,
            HasValuePattern: hasValue);
        return true;
    }

    private static bool HasRichEditorClass(string? className)
    {
        if (string.IsNullOrEmpty(className))
            return false;
        for (var i = 0; i < RichEditorClassHints.Length; i++)
        {
            if (className.Contains(RichEditorClassHints[i], StringComparison.OrdinalIgnoreCase))
                return true;
        }
        return false;
    }

    private static Queue<(IUIAutomationElement Element, int Depth)> SeedWalkQueue(
        IUIAutomation uia,
        nint hwnd,
        List<IUIAutomationElement> owned)
    {
        var queue = new Queue<(IUIAutomationElement Element, int Depth)>();
        if (uia.ElementFromHandle(hwnd, out var root) == 0 && root is not null)
        {
            owned.Add(root);
            queue.Enqueue((root, 0));
        }

        var renderChild = FindLargestRenderChild(hwnd);
        if (renderChild != 0 && uia.ElementFromHandle(renderChild, out var childRoot) == 0 && childRoot is not null)
        {
            owned.Add(childRoot);
            queue.Enqueue((childRoot, 0));
        }
        return queue;
    }

    private static void EnqueueChildren(
        IUIAutomationTreeWalker walker,
        IUIAutomationElement current,
        int depth,
        Queue<(IUIAutomationElement Element, int Depth)> queue,
        List<IUIAutomationElement> owned,
        int visited,
        int maxNodes,
        Stopwatch sw,
        long maxMs)
    {
        if (walker.GetFirstChildElement(current, out var child) == 0 && child is not null)
        {
            while (child is not null && visited + queue.Count < maxNodes && sw.ElapsedMilliseconds < maxMs)
            {
                owned.Add(child);
                queue.Enqueue((child, depth + 1));
                if (walker.GetNextSiblingElement(child, out var next) != 0)
                    break;
                child = next;
            }
        }
    }

    private static (int X, int Y) ComputeClickPoint(ComposerCandidate chosen) =>
        ((int)Math.Round(chosen.Left + Math.Min(chosen.Width * 0.35, Math.Max(20, chosen.Width * 0.5))),
         (int)Math.Round(chosen.Top + chosen.Height * 0.5));

    private static void SaveToCoordCache(nint hwnd, int clickX, int clickY)
    {
        if (!Native.GetWindowRect(hwnd, out var rect))
            return;
        SharedCache.Set(hwnd, rect.Left, rect.Top, rect.Right - rect.Left, rect.Bottom - rect.Top, clickX, clickY);
    }

    private static bool IsSameProcessName(uint pidA, uint pidB)
    {
        if (pidA == 0 || pidB == 0)
            return false;
        try
        {
            using var a = Process.GetProcessById((int)pidA);
            using var b = Process.GetProcessById((int)pidB);
            return string.Equals(a.ProcessName, b.ProcessName, StringComparison.OrdinalIgnoreCase);
        }
        catch
        {
            return false;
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

    private static bool TryClickScreenPoint(nint hwnd, uint targetPid, int clickX, int clickY)
    {
        var fg = Native.GetForegroundWindow();
        var hitHwnd = Native.WindowFromPoint(new Native.POINT { X = clickX, Y = clickY });
        if (hitHwnd == 0)
            return false;
        Native.GetWindowThreadProcessId(hitHwnd, out var hitPid);
        if (!ShouldAllowPointClick(hwnd, targetPid, fg, hitPid))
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

    private static string? TryGetString(IUIAutomationElement el, int propertyId)
    {
        if (el.GetCurrentPropertyValue(propertyId, out var raw) != 0)
            return null;
        return raw as string;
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
        [PreserveSig] int FindAllBuildCache(int scope, nint condition, nint cacheRequest, out IUIAutomationElement found);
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
