#pragma once

namespace ttshim
{
    // One plain file of the share, in DataPackage order.
    struct SharedFile
    {
        std::wstring path;
        std::wstring name;
        std::wstring contentType;
        uint32_t index;          // position among the DataPackage's storage items
    };

    // The share's plain files, read once and handed to both handoff paths —
    // non-file items and directories are skipped. Throws hresult_error.
    std::vector<SharedFile> ReadSharedFiles(
        winrt::Windows::ApplicationModel::DataTransfer::DataPackageView const& view);

    // Preferred path: hand the files to the resident share helper over its pipe so
    // the real entry picker / commit pipeline runs exactly as a native share would.
    HRESULT PipeShareToWeChatBridge(
        std::vector<SharedFile> const& files,
        std::wstring const& aumid,
        std::wstring& errorMessage);

    // Fallback: stage every file under %LocalAppData%\WeChatBridge\Inbox\Staging, then
    // atomically publish to Inbox\Ready — the same contract InboxWriter implements in
    // the .NET half of the product (manifest.json with camelCase fields + intent.json).
    // Returns S_OK with an empty error, or a failure HRESULT with a message.
    HRESULT HandoffToWeChatBridge(
        std::vector<SharedFile> const& files,
        std::wstring const& aumid,
        std::wstring& errorMessage);
}
