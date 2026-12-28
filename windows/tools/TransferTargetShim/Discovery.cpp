#include "pch.h"
#include "Discovery.h"
#include <shlwapi.h>
#include <algorithm>
#include <cstdarg>
#include <cwctype>

namespace ttshim
{
    using namespace winrt;
    namespace wstorage = winrt::Windows::Storage;

    static bool ContainsInsensitive(std::wstring const& haystack, std::wstring const& needle)
    {
        if (needle.empty()) return true;
        auto it = std::search(haystack.begin(), haystack.end(), needle.begin(), needle.end(),
            [](wchar_t a, wchar_t b) { return ::CharLowerW(reinterpret_cast<wchar_t*>((uintptr_t)a)) == ::CharLowerW(reinterpret_cast<wchar_t*>((uintptr_t)b)); });
        return it != haystack.end();
    }

    static size_t FindInsensitive(std::wstring const& haystack, std::wstring const& needle, size_t startPos = 0)
    {
        if (startPos >= haystack.size() || needle.empty()) return std::wstring::npos;
        auto it = std::search(haystack.begin() + startPos, haystack.end(), needle.begin(), needle.end(),
            [](wchar_t a, wchar_t b) { return ::CharLowerW(reinterpret_cast<wchar_t*>((uintptr_t)a)) == ::CharLowerW(reinterpret_cast<wchar_t*>((uintptr_t)b)); });
        if (it == haystack.end()) return std::wstring::npos;
        return static_cast<size_t>(it - haystack.begin());
    }

    // Match an XML attribute name with word-boundary validation so
    // "PublisherDisplayName" is never misread as "DisplayName".
    static std::wstring GetAttribute(std::wstring const& tag, std::wstring const& name)
    {
        std::wstring pattern = name + L"=";
        size_t pos = 0;
        while ((pos = tag.find(pattern, pos)) != std::wstring::npos)
        {
            bool boundaryOk = (pos == 0) || std::iswspace(tag[pos - 1]) || tag[pos - 1] == L':';
            if (boundaryOk)
            {
                size_t valStart = pos + pattern.size();
                if (valStart < tag.size() && (tag[valStart] == L'"' || tag[valStart] == L'\''))
                {
                    wchar_t quote = tag[valStart++];
                    auto end = tag.find(quote, valStart);
                    if (end != std::wstring::npos)
                        return tag.substr(valStart, end - valStart);
                }
            }
            pos += pattern.size();
        }
        return {};
    }

    static std::wstring ExtractElementOpenTag(std::wstring const& xml, std::wstring const& localName)
    {
        size_t pos = 0;
        while (pos < xml.size())
        {
            auto lt = xml.find(L'<', pos);
            if (lt == std::wstring::npos) break;
            auto gt = xml.find(L'>', lt);
            if (gt == std::wstring::npos) break;
            std::wstring tag = xml.substr(lt, gt - lt + 1);
            if (tag.size() > 2 && tag[1] != L'/' && tag[1] != L'!' && tag[1] != L'?')
            {
                // Extract tag name (strip optional prefix:)
                size_t nameStart = 1;
                size_t nameEnd = nameStart;
                while (nameEnd < tag.size() && !std::iswspace(tag[nameEnd]) && tag[nameEnd] != L'>' && tag[nameEnd] != L'/')
                    nameEnd++;
                std::wstring fullName = tag.substr(nameStart, nameEnd - nameStart);
                auto colon = fullName.find(L':');
                std::wstring local = (colon == std::wstring::npos) ? fullName : fullName.substr(colon + 1);
                if (::CompareStringOrdinal(local.c_str(), -1, localName.c_str(), -1, TRUE) == CSTR_EQUAL)
                    return tag;
            }
            pos = gt + 1;
        }
        return {};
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

    // Find matching closing tag </...ShareTarget> without being fooled by
    // attribute values like Description="WorkBuddyShareTarget".
    static size_t FindClosingTag(std::wstring const& xml, std::wstring const& localName, size_t startPos)
    {
        size_t pos = startPos;
        while ((pos = xml.find(L"</", pos)) != std::wstring::npos)
        {
            auto gt = xml.find(L'>', pos + 2);
            if (gt == std::wstring::npos) return std::wstring::npos;
            std::wstring name = xml.substr(pos + 2, gt - (pos + 2));
            while (!name.empty() && std::iswspace(name.back())) name.pop_back();
            auto colon = name.find(L':');
            std::wstring local = (colon == std::wstring::npos) ? name : name.substr(colon + 1);
            if (::CompareStringOrdinal(local.c_str(), -1, localName.c_str(), -1, TRUE) == CSTR_EQUAL)
                return pos;
            pos = gt + 1;
        }
        return std::wstring::npos;
    }

    static bool ShareTargetAcceptsZip(std::wstring const& appBlock)
    {
        size_t searchPos = 0;
        while ((searchPos = FindInsensitive(appBlock, L"windows.shareTarget", searchPos)) != std::wstring::npos)
        {
            // Find the <...ShareTarget ...> element inside this extension.
            size_t extTagEnd = appBlock.find(L'>', searchPos);
            if (extTagEnd == std::wstring::npos) break;

            size_t extClose = FindClosingTag(appBlock, L"Extension", extTagEnd + 1);
            std::wstring extBlock = (extClose == std::wstring::npos)
                ? appBlock.substr(extTagEnd + 1)
                : appBlock.substr(extTagEnd + 1, extClose - (extTagEnd + 1));

            size_t stTag = FindInsensitive(extBlock, L"ShareTarget");
            if (stTag != std::wstring::npos)
            {
                size_t stOpenEnd = extBlock.find(L'>', stTag);
                if (stOpenEnd != std::wstring::npos)
                {
                    size_t stClose = FindClosingTag(extBlock, L"ShareTarget", stOpenEnd + 1);
                    std::wstring block = (stClose == std::wstring::npos)
                        ? extBlock.substr(stOpenEnd + 1)
                        : extBlock.substr(stOpenEnd + 1, stClose - (stOpenEnd + 1));

                    bool storageItems = ContainsInsensitive(block, L">StorageItems<")
                        || (ContainsInsensitive(block, L"DataFormat") && ContainsInsensitive(block, L"StorageItems"));
                    bool anyType = FindInsensitive(block, L"SupportsAnyFileType") != std::wstring::npos;
                    bool zip = ContainsInsensitive(block, L">.zip<") || ContainsInsensitive(block, L"\".zip\"");
                    if (storageItems && (anyType || zip))
                        return true;
                }
            }
            searchPos = extTagEnd + 1;
        }
        return false;
    }

    static std::wstring ResolveIconInRoot(std::wstring const& root, std::wstring const& rel)
    {
        if (root.empty() || rel.empty()) return {};
        std::wstring path = root;
        if (!path.empty() && path.back() != L'\\' && path.back() != L'/') path += L'\\';
        path += rel;
        std::replace(path.begin(), path.end(), L'/', L'\\');
        if (::PathFileExistsW(path.c_str())) return path;

        // Resource-scale variants: name.ext -> name.scale-100.ext / scale-125 / scale-150 / scale-200 / targetsize-48
        auto dot = path.find_last_of(L'.');
        auto slash = path.find_last_of(L'\\');
        if (dot != std::wstring::npos && (slash == std::wstring::npos || dot > slash))
        {
            static constexpr wchar_t const* suffixes[] = {
                L".scale-100", L".scale-125", L".scale-150", L".scale-200", L".targetsize-48"
            };
            auto stem = path.substr(0, dot);
            auto ext = path.substr(dot);
            for (auto suffix : suffixes)
            {
                auto candidate = stem + suffix + ext;
                if (::PathFileExistsW(candidate.c_str())) return candidate;
            }
        }
        return {};
    }

    static std::wstring ResolveIconPath(std::vector<std::wstring> const& roots, std::wstring const& rel)
    {
        if (rel.empty()) return {};
        for (auto const& root : roots)
        {
            auto found = ResolveIconInRoot(root, rel);
            if (!found.empty()) return found;
        }
        return {};
    }

    static std::vector<std::wstring> CollectPackageRoots(winrt::Windows::ApplicationModel::Package const& package)
    {
        std::vector<std::wstring> roots;
        auto pushUnique = [&](std::wstring const& p)
        {
            if (p.empty()) return;
            for (auto const& existing : roots)
            {
                if (::CompareStringOrdinal(existing.c_str(), -1, p.c_str(), -1, TRUE) == CSTR_EQUAL)
                    return;
            }
            roots.push_back(p);
        };
        // SparsePackage external assets (Logo, ShareTarget exe) live in EffectiveExternalPath,
        // which may be on D:\ or another non-C: volume.
        try { pushUnique(std::wstring(package.EffectiveExternalPath())); } catch (...) {}
        try { pushUnique(std::wstring(package.EffectivePath())); } catch (...) {}
        try { pushUnique(std::wstring(package.InstalledPath())); } catch (...) {}
        return roots;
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
        winrt::file_handle f{ ::CreateFileW(file.c_str(), GENERIC_READ | GENERIC_WRITE, FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr, OPEN_ALWAYS, 0, nullptr) };
        if (!f)
        {
            ::GetTempPathW(MAX_PATH, path);
            file = std::wstring(path) + L"shim.log";
            f.attach(::CreateFileW(file.c_str(), GENERIC_READ | GENERIC_WRITE, FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr, OPEN_ALWAYS, 0, nullptr));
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
        if (n > 1)
        {
            line.resize(n - 1);
            ::WideCharToMultiByte(CP_UTF8, 0, buf, -1, line.data(), n - 1, nullptr, nullptr);
        }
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
                auto installedRoot = std::wstring(package.InstalledPath());
                auto manifestPath = installedRoot + L"\\AppxManifest.xml";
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
                auto roots = CollectPackageRoots(package);

                bool hasExt = FindInsensitive(manifest, L"windows.shareTarget") != std::wstring::npos;
                if (hasExt) TTD(L"manifest has shareTarget: %ls", manifestPath.c_str());
                for (auto const& app : ExtractApplications(manifest))
                {
                    if (!ShareTargetAcceptsZip(app)) { if (hasExt) TTD(L"  app rejected"); continue; }

                    auto openEnd = app.find(L'>');
                    if (openEnd == std::wstring::npos) continue;
                    std::wstring appHeader = app.substr(0, openEnd + 1);
                    auto appId = GetAttribute(appHeader, L"Id");
                    if (appId.empty()) appId = GetAttribute(appHeader, L"uap4:Id");
                    if (appId.empty()) continue;

                    auto visualElements = ExtractElementOpenTag(app, L"VisualElements");
                    std::wstring label = visualElements.empty() ? GetAttribute(app, L"DisplayName") : GetAttribute(visualElements, L"DisplayName");
                    if (label.rfind(L"ms-resource:", 0) == 0 || label.empty())
                    {
                        auto stTag = ExtractElementOpenTag(app, L"ShareTarget");
                        auto stDesc = stTag.empty() ? std::wstring{} : GetAttribute(stTag, L"Description");
                        if (!stDesc.empty() && stDesc.rfind(L"ms-resource:", 0) != 0)
                            label = stDesc;
                        else
                            label = packageName;
                    }

                    auto logo = visualElements.empty() ? GetAttribute(app, L"Square44x44Logo") : GetAttribute(visualElements, L"Square44x44Logo");
                    if (logo.empty() && !visualElements.empty())
                        logo = GetAttribute(visualElements, L"Square150x150Logo");
                    auto iconPath = ResolveIconPath(roots, logo);
                    result.push_back({ family + L"!" + appId, label, iconPath });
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

    std::vector<std::wstring> FindPackageExternalRoots(std::wstring const& aumid)
    {
        std::vector<std::wstring> roots;
        std::wstring targetFamily;
        if (!aumid.empty())
        {
            auto bang = aumid.find(L'!');
            targetFamily = (bang == std::wstring::npos) ? aumid : aumid.substr(0, bang);
        }
        try
        {
            winrt::Windows::Management::Deployment::PackageManager pm;
            for (auto const& package : pm.FindPackagesForUser(L""))
            {
                try
                {
                    auto family = std::wstring(package.Id().FamilyName());
                    auto name = std::wstring(package.Id().Name());
                    bool match = false;
                    if (!targetFamily.empty())
                    {
                        match = (::CompareStringOrdinal(family.c_str(), -1, targetFamily.c_str(), -1, TRUE) == CSTR_EQUAL);
                    }
                    else
                    {
                        match = ContainsInsensitive(name, L"WeChatBridge") || ContainsInsensitive(name, L"ChatBridge");
                    }
                    if (!match) continue;
                    for (auto const& r : CollectPackageRoots(package))
                    {
                        bool seen = false;
                        for (auto const& existing : roots)
                        {
                            if (::CompareStringOrdinal(existing.c_str(), -1, r.c_str(), -1, TRUE) == CSTR_EQUAL)
                            {
                                seen = true;
                                break;
                            }
                        }
                        if (!seen) roots.push_back(r);
                    }
                }
                catch (...) {}
            }
        }
        catch (...) {}
        return roots;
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
        return ContainsInsensitive(aumid, L"WeChatBridge") || ContainsInsensitive(aumid, L"ChatBridge");
    }
}
