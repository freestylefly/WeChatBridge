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

    // Return external/installed roots for the package matching an AUMID (or
    // WeChatBridge/ChatBridge ShareTarget packages when aumid is empty), so
    // non-C: drive SparsePackage installs resolve WeChatBridge.ShareTarget.exe.
    std::vector<std::wstring> FindPackageExternalRoots(std::wstring const& aumid);

    // Build the stream reference for an icon file, or nullptr.
    winrt::Windows::Storage::Streams::IRandomAccessStreamReference IconReference(std::wstring const& path);

    bool LooksLikeWeChatBridge(std::wstring const& aumid);
}
