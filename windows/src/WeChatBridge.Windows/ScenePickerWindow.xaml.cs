using System.Globalization;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Threading;
using WeChatBridge.Windows.Core;

namespace WeChatBridge.Windows;

/// <summary>
/// Single-choice scene panel, ported from the macOS <c>ScenePickerPanel</c>:
/// pick one scene and confirm, or continue without one (「直接转发」). The panel
/// expires after <see cref="BatchIntent.FreshnessWindow"/> — a share the user
/// has stopped thinking about must not paste a scene decision a minute later.
/// </summary>
public partial class ScenePickerWindow : Window
{
    private readonly TaskCompletionSource<ScenePickerAnswer> _completion =
        new(TaskCreationOptions.RunContinuationsAsynchronously);
    private readonly DispatcherTimer _deadline;
    private bool _closed;

    public ScenePickerWindow(IReadOnlyList<WeChatScene> scenes)
    {
        FloatingPicker.Prepare(this);
        InitializeComponent();
        SceneList.ItemsSource = scenes.Select((scene, index) => new Row(scene, index)).ToList();
        SceneList.SelectedIndex = -1;
        _deadline = FloatingPicker.Arm(this, Root, () => Finish(ScenePickerAnswer.Expired));
        // A digit selects rather than sends here — the scene choice is not final
        // until 使用此场景. Return and Esc belong to the footer's default and
        // cancel buttons.
        PreviewKeyDown += (_, e) => FloatingPicker.OnKey(e, SceneList, SelectAt);
        Closed += (_, _) =>
        {
            _closed = true;
            Finish(ScenePickerAnswer.Cancelled);
        };
    }

    /// <summary>
    /// The coordinator-facing entry point: shows the panel near the cursor and
    /// completes with the answer — picked, cancelled, or expired.
    /// </summary>
    public static Task<ScenePickerAnswer> ChooseAsync(
        IReadOnlyList<WeChatScene> scenes,
        CancellationToken cancellationToken = default,
        Window? owner = null)
    {
        var window = new ScenePickerWindow(scenes);
        FloatingPicker.Present(window, window.SceneList, window._deadline, cancellationToken, owner);
        return window._completion.Task;
    }

    /// <summary>The resident app's idle-time warm-up, so the first scene question opens warm.</summary>
    internal static void Prewarm() => FloatingPicker.Prewarm(() => new ScenePickerWindow([]));

    private bool SelectAt(int index)
    {
        if (index < 0 || index >= SceneList.Items.Count)
            return false;
        SceneList.SelectedIndex = index;
        SceneList.ScrollIntoView(SceneList.Items[index]);
        return true;
    }

    private void OnSelectionChanged(object sender, SelectionChangedEventArgs e) =>
        ConfirmButton.IsEnabled = SceneList.SelectedItem is Row;

    private void OnCloseClicked(object sender, RoutedEventArgs e) =>
        Finish(ScenePickerAnswer.Cancelled);

    private void OnDirectClicked(object sender, RoutedEventArgs e) =>
        Finish(ScenePickerAnswer.Cancelled);

    private void OnConfirmClicked(object sender, RoutedEventArgs e) =>
        Finish(SceneList.SelectedItem is Row row ? ScenePickerAnswer.Picked(row.Scene) : ScenePickerAnswer.Cancelled);

    private void Finish(ScenePickerAnswer answer)
    {
        if (!_completion.TrySetResult(answer))
            return;
        _deadline.Stop();
        if (!_closed)
            Close();
    }

    /// <summary>
    /// Row wrapper so an empty summary still shows the hint text; the printed
    /// digit is the shortcut that selects it.
    /// </summary>
    private sealed class Row(WeChatScene scene, int index)
    {
        public WeChatScene Scene { get; } = scene;
        public string Name => Scene.Name;
        public string SummaryText =>
            string.IsNullOrWhiteSpace(Scene.Summary) ? L10n.Text("没有一句话说明") : Scene.Summary;
        public string Shortcut =>
            index < 9 ? (index + 1).ToString(CultureInfo.InvariantCulture) : string.Empty;
    }
}
