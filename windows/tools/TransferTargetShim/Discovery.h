#pragma once

namespace ttshim
{
    void TtdLogAlways(wchar_t const* fmt, ...);
    struct ShareCandidate
    {
        std::wstring aumid;      // PackageFamilyName!AppId
        std::wstring label;
        std::wstring iconPath;   // absolute path, may be empty
    };

    // Enumerate installed packages for the current user and return apps whose
    // windows.shareTarget extension can consume a .zip as StorageItems.
    std::vector<ShareCandidate> DiscoverShareTargetsForZip();

    // Build the stream reference for an icon file, or nullptr.
    winrt::Windows::Storage::Streams::IRandomAccessStreamReference IconReference(std::wstring const& path);

    bool LooksLikeWeChatBridge(std::wstring const& aumid);
}
