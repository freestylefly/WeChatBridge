using WeChatBridge.Windows.Services;
using Xunit;

namespace WeChatBridge.Windows.AppTests;

public sealed class UiaComposerFocusTests
{
    [Fact]
    public void SelectBestCandidatePicksBottommostEditableComposerOverTopSearchBox()
    {
        var candidates = new[]
        {
            new UiaComposerFocus.ComposerCandidate(0, 20, 40, 220, 32, true, false, false, true),   // top search bar
            new UiaComposerFocus.ComposerCandidate(1, 20, 480, 340, 96, true, false, false, true),  // bottom composer
            new UiaComposerFocus.ComposerCandidate(2, 20, 560, 340, 40, true, false, true, true),   // read-only footer
            new UiaComposerFocus.ComposerCandidate(3, 20, 590, 340, 40, true, true, false, true),   // offscreen
            new UiaComposerFocus.ComposerCandidate(4, 20, 600, 20, 20, true, false, false, true),   // too narrow
        };

        var chosen = UiaComposerFocus.SelectBestCandidate(candidates);

        Assert.Equal(1, chosen);
    }

    [Fact]
    public void SelectBestCandidateReturnsNullWhenNoUsableEditExists()
    {
        var candidates = new[]
        {
            new UiaComposerFocus.ComposerCandidate(0, 0, 0, 300, 40, false, false, false, true),
            new UiaComposerFocus.ComposerCandidate(1, 0, 0, 300, 40, true, false, true, true),
            new UiaComposerFocus.ComposerCandidate(2, 0, 0, double.NaN, 40, true, false, false, true),
        };

        Assert.Null(UiaComposerFocus.SelectBestCandidate(candidates));
    }

    [Fact]
    public void IsEditableComposerControlSupportsWorkBuddyEditAntigravityComboBoxAndEditableDocument()
    {
        // WorkBuddy / Doubao / native Edit
        Assert.True(UiaComposerFocus.IsEditableComposerControl(
            UiaComposerFocus.UiaEditControlTypeId, true, false, false, false));
        // Antigravity ComboBox "Message input" (Value/Text pattern available, not read-only)
        Assert.True(UiaComposerFocus.IsEditableComposerControl(
            UiaComposerFocus.UiaComboBoxControlTypeId, true, false, false, true));
        // Contenteditable Document (must not be read-only)
        Assert.True(UiaComposerFocus.IsEditableComposerControl(
            UiaComposerFocus.UiaDocumentControlTypeId, true, false, false, true));

        // Top-level RootWebArea Document is read-only — must be rejected.
        Assert.False(UiaComposerFocus.IsEditableComposerControl(
            UiaComposerFocus.UiaDocumentControlTypeId, true, false, true, true));
        // Non-editable ComboBox without Text/Value pattern — rejected.
        Assert.False(UiaComposerFocus.IsEditableComposerControl(
            UiaComposerFocus.UiaComboBoxControlTypeId, true, false, false, false));
        // Disabled or offscreen — rejected.
        Assert.False(UiaComposerFocus.IsEditableComposerControl(
            UiaComposerFocus.UiaEditControlTypeId, false, false, false, true));
        Assert.False(UiaComposerFocus.IsEditableComposerControl(
            UiaComposerFocus.UiaEditControlTypeId, true, true, false, true));
    }

    [Fact]
    public void SelectBestCandidatePicksAntigravityComboBoxOverReadOnlyAndEditableDocuments()
    {
        var candidates = new[]
        {
            new UiaComposerFocus.ComposerCandidate(0, 17, 2, 1000, 801, true, false, true, true, UiaComposerFocus.UiaDocumentControlTypeId, true),
            new UiaComposerFocus.ComposerCandidate(1, 20, 600, 800, 120, true, false, false, true, UiaComposerFocus.UiaDocumentControlTypeId, true),
            new UiaComposerFocus.ComposerCandidate(2, 295, 702, 693, 40, true, false, false, true, UiaComposerFocus.UiaComboBoxControlTypeId, true),
        };

        var chosen = UiaComposerFocus.SelectBestCandidate(candidates);

        Assert.Equal(2, chosen);
    }

    [Fact]
    public void ComposerPointCacheTracksRelativePointAcrossMovesAndInvalidatesOnResize()
    {
        var cache = new UiaComposerFocus.ComposerPointCache();
        const nint hwnd = 0x12345;

        // Window at (100, 50), size 1000x800; composer click at (400, 750) -> rel (300, 700).
        cache.Set(hwnd, 100, 50, 1000, 800, 400, 750);

        // Same size, moved window to (200, 100) -> screen point shifts to (500, 800).
        Assert.True(cache.TryGetScreenPoint(hwnd, 200, 100, 1000, 800, out var x, out var y));
        Assert.Equal(500, x);
        Assert.Equal(800, y);

        // Window resized to 1200x800 -> cache miss & automatic invalidation.
        Assert.False(cache.TryGetScreenPoint(hwnd, 200, 100, 1200, 800, out _, out _));
        Assert.False(cache.TryGetScreenPoint(hwnd, 200, 100, 1000, 800, out _, out _));
    }

    [Fact]
    public void PointClickGuardAllowsOnlyForegroundTargetProcessAndBlocksWeChat()
    {
        const nint targetHwnd = 0x7777;
        const uint targetPid = 34896;
        const nint wechatHwnd = 0x5555;
        const uint wechatPid = 5592;

        Assert.True(UiaComposerFocus.ShouldAllowPointClick(targetHwnd, targetPid, targetHwnd, targetPid));
        // Point hits WeChat popup covering target window -> blocked.
        Assert.False(UiaComposerFocus.ShouldAllowPointClick(targetHwnd, targetPid, targetHwnd, wechatPid));
        // Target is no longer foreground -> blocked.
        Assert.False(UiaComposerFocus.ShouldAllowPointClick(targetHwnd, targetPid, wechatHwnd, targetPid));
        Assert.False(UiaComposerFocus.ShouldAllowPointClick(0, targetPid, 0, targetPid));
    }

    [Fact]
    public void IsEditableComposerControlSupportsDoubaoProseMirrorGroupWithoutValuePattern()
    {
        // Doubao composer is Group(50026) + Class="tiptap ProseMirror ..." + TextPattern=True + ValuePattern=False
        // (so Value.IsReadOnly defaults to True when queried without checking ValuePattern availability).
        Assert.True(UiaComposerFocus.IsEditableComposerControl(
            UiaComposerFocus.UiaGroupControlTypeId,
            isEnabled: true,
            isOffscreen: false,
            isReadOnly: true,
            hasTextOrValuePattern: true,
            className: "tiptap ProseMirror ProseMirror-focused",
            isKeyboardFocusable: true,
            hasValuePattern: false));

        // Ordinary Group without rich-editor class must be rejected.
        Assert.False(UiaComposerFocus.IsEditableComposerControl(
            UiaComposerFocus.UiaGroupControlTypeId,
            isEnabled: true,
            isOffscreen: false,
            isReadOnly: false,
            hasTextOrValuePattern: true,
            className: "sidebar-panel",
            isKeyboardFocusable: true,
            hasValuePattern: false));

        // SelectBestCandidate picks Doubao's ProseMirror Group.
        var candidates = new[]
        {
            new UiaComposerFocus.ComposerCandidate(
                0, 620, 932, 960, 24, true, false, true, true,
                UiaComposerFocus.UiaGroupControlTypeId,
                HasTextOrValuePattern: true,
                ClassName: "tiptap ProseMirror",
                HasValuePattern: false),
        };
        Assert.Equal(0, UiaComposerFocus.SelectBestCandidate(candidates));
    }
}
