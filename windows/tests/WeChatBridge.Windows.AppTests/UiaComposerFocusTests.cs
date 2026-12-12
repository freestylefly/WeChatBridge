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
}
