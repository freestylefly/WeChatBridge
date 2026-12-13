using System.Buffers.Binary;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using WeChatBridge.Windows.Core.Updates;

namespace WeChatBridge.Windows.Tests.Updates;

internal static class TestUpdateHelpers
{
    /// <summary>
    /// Builds a minimal valid Windows PE binary (<c>MZ</c>, <c>e_lfanew = 0x40</c>,
    /// <c>PE\0\0</c>) followed by arbitrary payload bytes.
    /// </summary>
    public static byte[] CreateMinimalPeBytes(string payloadMarker = "WeChatBridge-Setup-Test-Payload", int paddingBytes = 256)
    {
        var marker = Encoding.UTF8.GetBytes(payloadMarker);
        var totalLength = Math.Max(0x40 + 4 + marker.Length + paddingBytes, 128);
        var bytes = new byte[totalLength];

        bytes[0] = (byte)'M';
        bytes[1] = (byte)'Z';
        BinaryPrimitives.WriteInt32LittleEndian(bytes.AsSpan(0x3C, 4), 0x40);
        bytes[0x40] = (byte)'P';
        bytes[0x41] = (byte)'E';
        bytes[0x42] = 0;
        bytes[0x43] = 0;

        marker.CopyTo(bytes, 0x44);
        return bytes;
    }

    public static string Sha256Hex(byte[] data) =>
        Convert.ToHexString(SHA256.HashData(data)).ToLowerInvariant();

    public static UpdateManifest CreateValidManifest(
        string version = "1.1.18",
        string? tag = null,
        string fileName = "WeChatBridge-1.1.18-Windows-Setup.exe",
        long size = 1024,
        string? sha256 = null,
        IReadOnlyList<string>? urls = null,
        int? minimumOsBuild = 19041,
        string? notes = "Bug fixes and performance improvements.")
    {
        var effectiveTag = tag ?? $"v{version}";
        return new UpdateManifest
        {
            SchemaVersion = UpdateManifest.CurrentSchemaVersion,
            Version = version,
            Tag = effectiveTag,
            PublishedAt = new DateTimeOffset(2026, 12, 13, 12, 0, 0, TimeSpan.Zero),
            Notes = notes,
            MinimumOsBuild = minimumOsBuild,
            Installer = new UpdateInstallerAsset
            {
                FileName = fileName,
                Size = size,
                Sha256 = sha256 ?? new string('a', 64),
                Urls = urls ??
                [
                    $"https://cnb.cool/freestylefly/WeChatBridge-Releases/-/releases/download/{effectiveTag}/{fileName}",
                    $"https://github.com/freestylefly/WeChatBridge/releases/download/{effectiveTag}/{fileName}",
                ],
            },
        };
    }
}

internal sealed class StubHttpMessageHandler : HttpMessageHandler
{
    private readonly Func<HttpRequestMessage, CancellationToken, Task<HttpResponseMessage>> _responder;

    public List<HttpRequestMessage> Requests { get; } = [];

    public StubHttpMessageHandler(Func<HttpRequestMessage, CancellationToken, Task<HttpResponseMessage>> responder) =>
        _responder = responder;

    public StubHttpMessageHandler(Func<HttpRequestMessage, HttpResponseMessage> responder)
        : this((req, _) => Task.FromResult(responder(req)))
    {
    }

    protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
    {
        Requests.Add(request);
        return _responder(request, cancellationToken);
    }

    public static HttpResponseMessage JsonResponse(string json, HttpStatusCode status = HttpStatusCode.OK) =>
        new(status)
        {
            Content = new StringContent(json, Encoding.UTF8, "application/json"),
        };

    public static HttpResponseMessage HtmlResponse(string html, HttpStatusCode status = HttpStatusCode.OK) =>
        new(status)
        {
            Content = new StringContent(html, Encoding.UTF8, "text/html"),
        };

    public static HttpResponseMessage BytesResponse(byte[] bytes, HttpStatusCode status = HttpStatusCode.OK) =>
        new(status)
        {
            Content = new ByteArrayContent(bytes),
        };
}
