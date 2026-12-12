#pragma once
#include <functional>

namespace ttshim
{
    // Stage every storage item under %LocalAppData%\WeChatBridge\Inbox\Staging, then
    // atomically publish to Inbox\Ready — the same contract InboxWriter implements in
    // the .NET half of the product (manifest.json with camelCase fields, action "clipboard").
    // Returns S_OK with an empty error, or a failure HRESULT with a message.
    HRESULT HandoffToWeChatBridge(
        winrt::Windows::ApplicationModel::DataTransfer::DataPackageView const& view,
        std::wstring const& aumid,
        std::function<void(double)> const& progress,
        std::wstring& errorMessage);

    // Preferred path: hand the files to the resident share helper over its pipe so
    // the real entry picker / commit pipeline runs exactly as a native share would.
    HRESULT PipeShareToWeChatBridge(
        winrt::Windows::ApplicationModel::DataTransfer::DataPackageView const& view,
        std::wstring const& aumid,
        std::wstring& errorMessage);
    HRESULT PipeShareToWeChatBridge(
        winrt::Windows::ApplicationModel::DataTransfer::DataPackageView const& view,
        std::wstring& errorMessage);
}
