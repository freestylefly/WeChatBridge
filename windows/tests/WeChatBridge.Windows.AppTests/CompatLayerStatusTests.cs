using WeChatBridge.Windows.Services;

namespace WeChatBridge.Windows.AppTests;

public sealed class CompatLayerStatusTests
{
    [Theory]
    [InlineData(22000, false)]
    [InlineData(22631, false)]
    [InlineData(26099, false)]
    [InlineData(26100, true)]
    [InlineData(28000, true)]
    public void OsProvidesRealApiFromBuild(int build, bool expected) =>
        Assert.Equal(expected, CompatLayerStatus.OsProvidesRealApi(build));

    [Theory]
    [InlineData("\"C:\\Program Files\\TransferTargetShim\\WeiLaunch.exe\"", true)]
    [InlineData("C:\\TTShim\\WeiLaunch.exe", true)]
    [InlineData("C:\\TTShim\\weilaunch.exe -flag", true)] // case-insensitive, args after the path
    [InlineData("C:\\Windows\\System32\\vsjitdebugger.exe", false)]
    [InlineData("C:\\Tools\\NotWeiLaunch.exe", false)] // substring of our name is not enough
    [InlineData("C:\\WeiLaunch\\debugger.exe", false)]   // directory name must not count either
    [InlineData("%ProgramFiles%\\TransferTargetShim\\WeiLaunch.exe", true)]
    [InlineData(null, false)]
    public void DebuggerClassification(string? debugger, bool expected) =>
        Assert.Equal(expected, CompatLayerStatus.IsCompatLayerDebugger(debugger));

    // The hint condition itself is now a live RoGetActivationFactory probe —
    // not unit-testable without faking WinRT, so the pure helpers stay the
    // testable surface.
    [Fact]
    public void ActivationProbeMatchesHostOs()
    {
        // This machine's build decides the expected answer: a real capability
        // check, not a version assumption.
        var expected = CompatLayerStatus.OsProvidesRealApi(Environment.OSVersion.Version.Build)
            || CompatLayerStatus.FindCompatEvidence() is not null;
        Assert.Equal(expected, CompatLayerStatus.CanActivateWatcher());
    }

    [Theory]
    [InlineData("C:\\Program Files\\TransferTargetShim\\TransferTargetShim.dll", true)]
    [InlineData("C:\\Windows\\System32\\TransferTargets.dll", false)] // the real Microsoft implementation
    [InlineData(null, false)]
    public void DllPathClassification(string? dllPath, bool expected) =>
        Assert.Equal(expected, CompatLayerStatus.IsCompatLayerDllPath(dllPath));
}
