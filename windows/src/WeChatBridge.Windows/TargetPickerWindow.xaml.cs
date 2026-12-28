using System.Globalization;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Threading;
using WeChatBridge.Windows.Core;

namespace WeChatBridge.Windows;

/// <summary>
/// What the target picker answered. <see cref="TargetPickerAnswerKind.Expired"/>
/// is distinct from <see cref="TargetPickerAnswerKind.Cancelled"/> for the same
/// reason as on macOS: one is the user saying no, the other is nobody saying
/// anything — an expired share is a dead batch, a cancelled pick still leaves
/// the files on the clipboard as a considered choice.
/// </summary>
public enum TargetPickerAnswerKind
{
    Picked,
    Cancelled,
    Expired,
}

public sealed record TargetPickerAnswer(TargetPickerAnswerKind Kind, ForwardTarget? Target)
{
    public static TargetPickerAnswer Picked(ForwardTarget target) =>
        new(TargetPickerAnswerKind.Picked, target);

    public static TargetPickerAnswer Cancelled { get; } = new(TargetPickerAnswerKind.Cancelled, null);

    public static TargetPickerAnswer Expired { get; } = new(TargetPickerAnswerKind.Expired, null);
}

/// <summary>
/// The question 「发送到自定义」 asks once the share arrives in the app with no
/// destination — ported from <c>TargetPickerPanel.swift</c>. Shown only when
/// there is a genuine choice: the no-app and one-app answers are decided before
/// anything appears (<see cref="CustomForwardDecision"/>).
///
/// Two rules carried over from the macOS panel:
///
/// • The window is built and thrown away with the question — a panel that
///   outlives its request is a window nobody will ever close.
/// • The list arrives last-used first and the top row is pre-selected, so
///   Return takes the app the user chose the previous time.
///
/// Every exit — a click, Return, a digit, Esc, the deadline — ends in
/// <see cref="Finish"/>, which completes the answer exactly once.
/// </summary>
public partial class TargetPickerWindow : Window
{
    private readonly TaskCompletionSource<TargetPickerAnswer> _completion =
        new(TaskCreationOptions.RunContinuationsAsynchronously);
    private readonly DispatcherTimer _deadline;
    private readonly IReadOnlyList<ForwardTarget> _targets;
    private bool _closed;

    /// <summary>What was shared, printed under the title when the caller knows it.</summary>
    public static readonly DependencyProperty ContextLineProperty =
        DependencyProperty.Register(
            nameof(ContextLine), typeof(string), typeof(TargetPickerWindow),
            new PropertyMetadata(null));

    public string? ContextLine
    {
        get => (string?)GetValue(ContextLineProperty);
        set => SetValue(ContextLineProperty, value);
    }

    public TargetPickerWindow(IReadOnlyList<ForwardTarget> targets)
    {
        _targets = targets;
        FloatingPicker.Prepare(this);
        InitializeComponent();
        TargetList.ItemsSource = targets
            .Select((target, index) => new Row(target, index))
            .ToList();
        // The first row is the last-used app — Return picks it, as on macOS.
        TargetList.SelectedIndex = targets.Count > 0 ? 0 : -1;
        _deadline = FloatingPicker.Arm(this, Root, () => Finish(TargetPickerAnswer.Expired));
        PreviewKeyDown += (_, e) => FloatingPicker.OnKey(e, TargetList, FinishAt,
            Confirm, () => Finish(TargetPickerAnswer.Cancelled));
        Closed += (_, _) =>
        {
            _closed = true;
            Finish(TargetPickerAnswer.Cancelled);
        };
    }

    /// <summary>
    /// The service-facing entry point: shows the panel near the cursor and
    /// completes with the answer — picked, cancelled, or expired.
    /// </summary>
    public static Task<TargetPickerAnswer> ChooseAsync(
        IReadOnlyList<ForwardTarget> targets,
        CancellationToken cancellationToken = default,
        Window? owner = null,
        string? contextLine = null)
    {
        var window = new TargetPickerWindow(targets);
        if (contextLine is not null)
            window.ContextLine = contextLine;
        FloatingPicker.Present(window, window.TargetList, window._deadline, cancellationToken, owner);
        return window._completion.Task;
    }

    /// <summary>A row click is the macOS row's Button: it answers immediately.</summary>
    private void OnRowClicked(object sender, MouseButtonEventArgs e)
    {
        if (sender is ListBoxItem { Content: Row row })
            Finish(TargetPickerAnswer.Picked(row.Target));
    }

    private void OnCloseClicked(object sender, RoutedEventArgs e) =>
        Finish(TargetPickerAnswer.Cancelled);

    private void Confirm() =>
        Finish(TargetList.SelectedItem is Row row ? TargetPickerAnswer.Picked(row.Target) : TargetPickerAnswer.Cancelled);

    /// <summary>
    /// An index that is not a row is not an answer at all — it is ignored,
    /// never read as a cancellation (the macOS 5-over-3-rows bug).
    /// </summary>
    private bool FinishAt(int index)
    {
        if (index < 0 || index >= _targets.Count)
            return false;
        Finish(TargetPickerAnswer.Picked(_targets[index]));
        return true;
    }

    private void Finish(TargetPickerAnswer answer)
    {
        if (!_completion.TrySetResult(answer))
            return;
        _deadline.Stop();
        if (!_closed)
            Close();
    }

    /// <summary>
    /// Row wrapper: the printed digit is the shortcut that picks it, and the
    /// logo is the app's own mark where <see cref="AppLogos"/> has one.
    /// </summary>
    private sealed class Row(ForwardTarget target, int index)
    {
        public ForwardTarget Target { get; } = target;
        public string DisplayName => Target.DisplayName;
        /// <summary>Bundled PNG path or the target exe's extracted icon.</summary>
        public object? Logo { get; } = AppLogos.IconFor(target);
        /// <summary>The letter-badge fallback when no logo file exists.</summary>
        public string Initial =>
            DisplayName.Length > 0 ? DisplayName[..1].ToUpperInvariant() : "?";
        public string Shortcut =>
            index < 9 ? (index + 1).ToString(CultureInfo.InvariantCulture) : string.Empty;
    }
}
