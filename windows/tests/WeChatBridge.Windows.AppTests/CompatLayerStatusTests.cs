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

    [Theory]
    [InlineData(22631, false, true)]   // below 26100, no layer -> hint
    [InlineData(22631, true, false)]   // below 26100, layer present -> no hint
    [InlineData(26100, false, false)]  // real API exists -> never hint
    [InlineData(26100, true, false)]   // layer present on new OS -> leftover prompt, not this hint
    public void CompatHintOnlyBelow26100WithoutLayer(int build, bool layerPresent, bool expected) =>
        Assert.Equal(expected, CompatLayerStatus.NeedsCompatHint(build, layerPresent));

    [Theory]
    [InlineData("C:\\Program Files\\TransferTargetShim\\TransferTargetShim.dll", true)]
    [InlineData("C:\\Windows\\System32\\TransferTargets.dll", false)] // the real Microsoft implementation
    [InlineData(null, false)]
    public void DllPathClassification(string? dllPath, bool expected) =>
        Assert.Equal(expected, CompatLayerStatus.IsCompatLayerDllPath(dllPath));
}
