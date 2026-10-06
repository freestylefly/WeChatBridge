#include "pch.h"
#include "Discovery.h"
#include <shlwapi.h>
#include <algorithm>
#include <cstdarg>

namespace ttshim
{
    using namespace winrt;
    namespace wstorage = winrt::Windows::Storage;

    static bool ContainsInsensitive(std::wstring const& haystack, std::wstring const& needle)
    {
        auto it = std::search(haystack.begin(), haystack.end(), needle.begin(), needle.end(),
            [](wchar_t a, wchar_t b) { return ::CharLowerW(reinterpret_cast<wchar_t*>((uintptr_t)a)) == ::CharLowerW(reinterpret_cast<wchar_t*>((uintptr_t)b)); });
        return it != haystack.end();
    }

    static std::wstring GetAttribute(std::wstring const& tag, std::wstring const& name)
    {
        auto pos = tag.size();
        auto off = tag.find(name + L"=\"");
        if (off == std::wstring::npos) return {};
        off += name.size() + 2;
        auto end = tag.find(L'"', off);
        if (end == std::wstring::npos || end > pos) return {};
        return tag.substr(off, end - off);
    }

    // Split <Application ...>...</Application> blocks out of the manifest text.
    static std::vector<std::wstring> ExtractApplications(std::wstring const& manifest)
    {
        std::vector<std::wstring> out;
        size_t pos = 0;
        for (;;)
        {
            auto open = manifest.find(L"<Application ", pos);
            if (open == std::wstring::npos)
                open = manifest.find(L"<Application>", pos);
            if (open == std::wstring::npos) break;
            auto selfClose = manifest.find(L"/>", open);
            auto openEnd = manifest.find(L'>', open);
            if (openEnd == std::wstring::npos) break;
            if (selfClose != std::wstring::npos && selfClose < openEnd + 1)
            {
                out.push_back(manifest.substr(open, selfClose + 2 - open));
                pos = selfClose + 2;
                continue;
            }
            auto close = manifest.find(L"</Application>", openEnd);
            if (close == std::wstring::npos) break;
            out.push_back(manifest.substr(open, close + 14 - open));
            pos = close + 14;
        }
        return out;
    }

    static bool ShareTargetAcceptsZip(std::wstring const& appBlock)
    {
        auto ext = appBlock.find(L"Category=\"windows.shareTarget\"");
        if (ext == std::wstring::npos) return false;

        auto st = appBlock.find(L"ShareTarget", ext);
        if (st == std::wstring::npos) return false;
        // The second occurrence of "ShareTarget" is the closing tag </uap:ShareTarget>;
        // the contents between them are the formats/file-types the target supports.
        auto stClose = appBlock.find(L"ShareTarget", st + 11);
        std::wstring block = stClose == std::wstring::npos ? appBlock.substr(st) : appBlock.substr(st, stClose - st);

        bool storageItems = ContainsInsensitive(block, L">StorageItems<") || ContainsInsensitive(block, L"DataFormat") && ContainsInsensitive(block, L"StorageItems");
        bool anyType = block.find(L"SupportsAnyFileType") != std::wstring::npos;
        bool zip = ContainsInsensitive(block, L">.zip<") || ContainsInsensitive(block, L"\".zip\"");
        return storageItems && (anyType || zip);
    }

    static std::wstring ResolveIconPath(std::wstring const& root, std::wstring const& rel)
    {
        if (rel.empty()) return {};
        std::wstring path = root + L"\\" + rel;
        std::replace(path.begin(), path.end(), L'/', L'\\');
        if (::PathFileExistsW(path.c_str())) return path;
        // resource-scale variant: name.ext -> name.scale-100.ext
        auto dot = path.find_last_of(L'.');
        auto slash = path.find_last_of(L'\\');
        if (dot != std::wstring::npos && (slash == std::wstring::npos || dot > slash))
        {
            auto scaled = path.substr(0, dot) + L".scale-100" + path.substr(dot);
            if (::PathFileExistsW(scaled.c_str())) return scaled;
        }
        return {};
    }

    static bool s_debug = [] { wchar_t b[8]{}; return ::GetEnvironmentVariableW(L"TTSHIM_DEBUG", b, 8) > 0; }();
    void TtdLogRaw(wchar_t const* fmt, va_list ap)
    {
        wchar_t buf[1024];
        _vsnwprintf_s(buf, _TRUNCATE, fmt, ap);
        // WCB_TTSHIM_DIR overrides the work dir; when it (or C:\TTShim) can't
        // be opened — e.g. dir deleted or no C: drive — fall back to %TEMP%
        // rather than losing diagnostics entirely.
        wchar_t path[MAX_PATH]{};
        DWORD envLen = ::GetEnvironmentVariableW(L"WCB_TTSHIM_DIR", path, MAX_PATH);
        std::wstring file = (envLen && envLen < MAX_PATH) ? std::wstring(path) + L"\\shim.log" : std::wstring(L"C:\\TTShim\\shim.log");
        winrt::file_handle f{ ::CreateFileW(file.c_str(), GENERIC_READ | GENERIC_WRITE, FILE_SHARE_READ, nullptr, OPEN_ALWAYS, 0, nullptr) };
        if (!f)
        {
            ::GetTempPathW(MAX_PATH, path);
            file = std::wstring(path) + L"shim.log";
            f.attach(::CreateFileW(file.c_str(), GENERIC_READ | GENERIC_WRITE, FILE_SHARE_READ, nullptr, OPEN_ALWAYS, 0, nullptr));
        }
        if (!f) return;
        // Bound the log: this DLL lives inside WeChat's plugin host for the
        // lifetime of the install, and an unbounded shim.log would grow per
        // share-panel open. Past the cap the file is truncated to its tail.
        LARGE_INTEGER size{};
        if (::GetFileSizeEx(f.get(), &size) && size.QuadPart > 1024 * 1024)
        {
            std::vector<char> tail(256 * 1024);
            DWORD got = 0;
            LARGE_INTEGER off{}; off.QuadPart = size.QuadPart - tail.size();
            ::SetFilePointerEx(f.get(), off, nullptr, FILE_BEGIN);
            ::ReadFile(f.get(), tail.data(), (DWORD)tail.size(), &got, nullptr);
            tail.resize(got);
            ::SetFilePointer(f.get(), 0, nullptr, FILE_BEGIN);
            ::SetEndOfFile(f.get());
            DWORD tw = 0;
            char marker[] = "-- log truncated --\r\n";
            ::WriteFile(f.get(), marker, sizeof(marker) - 1, &tw, nullptr);
            ::WriteFile(f.get(), tail.data(), (DWORD)tail.size(), &tw, nullptr);
        }
        ::SetFilePointer(f.get(), 0, nullptr, FILE_END);
        std::string line;
        int n = ::WideCharToMultiByte(CP_UTF8, 0, buf, -1, nullptr, 0, nullptr, nullptr);
        line.resize(n);
        ::WideCharToMultiByte(CP_UTF8, 0, buf, -1, line.data(), n, nullptr, nullptr);
        char stamp[24];
        ::SYSTEMTIME st{}; ::GetLocalTime(&st);
        int sn = sprintf_s(stamp, "[%02d:%02d:%02d] ", st.wHour, st.wMinute, st.wSecond);
        line.insert(0, stamp, sn);
        line += "\r\n";
        DWORD w; ::WriteFile(f.get(), line.data(), (DWORD)line.size(), &w, nullptr);
    }
    void TtdLogAlways(wchar_t const* fmt, ...)
    {
        va_list ap; va_start(ap, fmt);
        TtdLogRaw(fmt, ap);
        va_end(ap);
    }
    static void TtdLog(wchar_t const* fmt, ...)
    {
        if (!s_debug) return;
        va_list ap; va_start(ap, fmt);
        TtdLogRaw(fmt, ap);
        va_end(ap);
    }
    #define TTD(...) TtdLog(__VA_ARGS__)

    std::vector<ShareCandidate> DiscoverShareTargetsForZip()
    {
        std::vector<ShareCandidate> result;
        winrt::Windows::Management::Deployment::PackageManager pm;
        unsigned scanned = 0, manifestOk = 0;
        for (auto const& package : pm.FindPackagesForUser(L""))
        {
            try
            {
                scanned++;
                auto root = std::wstring(package.InstalledPath());
                auto manifestPath = root + L"\\AppxManifest.xml";
                winrt::file_handle file{ ::CreateFileW(manifestPath.c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE,
                    nullptr, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr) };
                if (!file) { TTD(L"skip(no manifest): %ls", manifestPath.c_str()); continue; }
                manifestOk++;
                LARGE_INTEGER size{};
                if (!::GetFileSizeEx(file.get(), &size) || size.QuadPart > 4 * 1024 * 1024) continue;
                std::string bytes(static_cast<size_t>(size.QuadPart), '\0');
                DWORD read = 0;
                if (!::ReadFile(file.get(), bytes.data(), static_cast<DWORD>(bytes.size()), &read, nullptr)) continue;
                bytes.resize(read);
                file.close();
                int wlen = ::MultiByteToWideChar(CP_UTF8, 0, bytes.data(), static_cast<int>(bytes.size()), nullptr, 0);
                std::wstring manifest(wlen, L'\0');
                ::MultiByteToWideChar(CP_UTF8, 0, bytes.data(), static_cast<int>(bytes.size()), manifest.data(), wlen);

                // Comments can contain element-like names ("WorkBuddyShareTarget")
                // that break naive scanning; drop them before extracting blocks.
                for (size_t c = 0; (c = manifest.find(L"<!--", c)) != std::wstring::npos;)
                {
                    auto e = manifest.find(L"-->", c + 4);
                    if (e == std::wstring::npos) break;
                    manifest.erase(c, e + 3 - c);
                }

                auto family = std::wstring(package.Id().FamilyName());
                auto packageName = std::wstring(package.Id().Name());

                bool hasExt = manifest.find(L"windows.shareTarget") != std::wstring::npos;
                if (hasExt) TTD(L"manifest has shareTarget: %ls", manifestPath.c_str());
                for (auto const& app : ExtractApplications(manifest))
                {
                    if (!ShareTargetAcceptsZip(app)) { if (hasExt) TTD(L"  app rejected"); continue; }

                    auto openEnd = app.find(L'>');
                    std::wstring appHeader = app.substr(0, openEnd + 1);
                    auto appId = GetAttribute(appHeader, L"Id");
                    if (appId.empty()) appId = GetAttribute(appHeader, L"uap4:Id");
                    if (appId.empty()) continue;

                    std::wstring label = GetAttribute(app, L"DisplayName");
                    if (label.rfind(L"ms-resource:", 0) == 0 || label.empty())
                        label = packageName;

                    auto logo = GetAttribute(app, L"Square44x44Logo");
                    result.push_back({ family + L"!" + appId, label, ResolveIconPath(root, logo) });
                }
            }
            catch (...)
            {
                TTD(L"exception in package loop");
                // A package whose manifest is unreadable contributes nothing.
            }
        }
        TtdLogAlways(L"scan done: packages=%u manifests=%u candidates=%u", scanned, manifestOk, (unsigned)result.size());
        return result;
    }

    winrt::Windows::Storage::Streams::IRandomAccessStreamReference IconReference(std::wstring const& path)
    {
        if (path.empty()) return nullptr;
        try
        {
            auto file = wstorage::StorageFile::GetFileFromPathAsync(path).get();
            return wstorage::Streams::RandomAccessStreamReference::CreateFromFile(file);
        }
        catch (...)
        {
            return nullptr;
        }
    }

    bool LooksLikeWeChatBridge(std::wstring const& aumid)
    {
        return ContainsInsensitive(aumid, L"WeChatBridge");
    }
}
