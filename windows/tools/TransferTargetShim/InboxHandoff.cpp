#include "pch.h"
#include "InboxHandoff.h"
#include "Discovery.h"
#include <shlobj.h>
#include <algorithm>

namespace ttshim
{
    using namespace winrt;
    namespace wstorage = winrt::Windows::Storage;
    using winrt::Windows::ApplicationModel::DataTransfer::DataPackageView;

    static const wchar_t* InboxEventName = L"Local\\WeChatBridge.Windows.InboxChanged";

    static std::wstring InboxRoot()
    {
        PWSTR local = nullptr;
        if (FAILED(::SHGetKnownFolderPath(FOLDERID_LocalAppData, 0, nullptr, &local)) || !local) return {};
        std::wstring result = local;
        ::CoTaskMemFree(local);
        return result + L"\\WeChatBridge\\Inbox";
    }

    static std::wstring GuidString(GUID const& g, bool braces)
    {
        wchar_t buf[48]{};
        swprintf_s(buf, braces ? L"{%08X-%04X-%04X-%02X%02X-%02X%02X%02X%02X%02X%02X}"
            : L"%08x-%04x-%04x-%02x%02x-%02x%02x%02x%02x%02x%02x",
            g.Data1, g.Data2, g.Data3,
            g.Data4[0], g.Data4[1], g.Data4[2], g.Data4[3],
            g.Data4[4], g.Data4[5], g.Data4[6], g.Data4[7]);
        return buf;
    }

    static void JsonEscape(std::wstring const& in, std::string& out)
    {
        for (wchar_t wc : in)
        {
            switch (wc)
            {
            case L'"': out += "\\\""; break;
            case L'\\': out += "\\\\"; break;
            case L'\b': out += "\\b"; break;
            case L'\f': out += "\\f"; break;
            case L'\n': out += "\\n"; break;
            case L'\r': out += "\\r"; break;
            case L'\t': out += "\\t"; break;
            default:
                if (wc < 0x20) { char b[8]; sprintf_s(b, "\\u%04x", wc); out += b; }
                else
                {
                    char utf8[4]{}; int n = 0;
                    if (wc < 0x80) utf8[n++] = static_cast<char>(wc);
                    else if (wc < 0x800) { utf8[n++] = static_cast<char>(0xC0 | (wc >> 6)); utf8[n++] = static_cast<char>(0x80 | (wc & 0x3F)); }
                    else { utf8[n++] = static_cast<char>(0xE0 | (wc >> 12)); utf8[n++] = static_cast<char>(0x80 | ((wc >> 6) & 0x3F)); utf8[n++] = static_cast<char>(0x80 | (wc & 0x3F)); }
                    out.append(utf8, n);
                }
            }
        }
    }

    static std::string JsonString(std::wstring const& s)
    {
        std::string out = "\"";
        JsonEscape(s, out);
        out += "\"";
        return out;
    }

    static std::wstring SanitizeName(std::wstring name)
    {
        constexpr wchar_t bad[] = L"<>:\"/\\|?*";
        for (auto& c : name) if (wcschr(bad, c) || c < 0x20) c = L'_';
        while (!name.empty() && (name.back() == L' ' || name.back() == L'.')) name.pop_back();
        return name.empty() ? L"item" : name;
    }

    static void RemoveTree(std::wstring const& dir)
    {
        std::wstring pattern = dir + L"\\*";
        WIN32_FIND_DATAW fd{};
        winrt::file_handle find{ ::FindFirstFileW(pattern.c_str(), &fd) };
        if (!find) return;
        do
        {
            if (!wcscmp(fd.cFileName, L".") || !wcscmp(fd.cFileName, L"..")) continue;
            std::wstring child = dir + L"\\" + fd.cFileName;
            if (fd.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) RemoveTree(child);
            else ::DeleteFileW(child.c_str());
        } while (::FindNextFileW(find.get(), &fd));
        find.close();
        ::RemoveDirectoryW(dir.c_str());
    }

    static const wchar_t* PipePath = L"\\\\.\\pipe\\WeChatBridge.ShareTarget.Pipe";

    static std::wstring ToUtf8JsonEscape(std::wstring const& in)
    {
        std::wstring out = L"\"";
        for (wchar_t wc : in)
        {
            switch (wc)
            {
            case L'"': out += L"\\\""; break;
            case L'\\': out += L"\\\\"; break;
            case L'\b': out += L"\\b"; break;
            case L'\f': out += L"\\f"; break;
            case L'\n': out += L"\\n"; break;
            case L'\r': out += L"\\r"; break;
            case L'\t': out += L"\\t"; break;
            default:
                if (wc < 0x20)
                {
                    wchar_t b[8]{};
                    swprintf_s(b, L"\\u%04x", static_cast<unsigned>(wc));
                    out += b;
                }
                else
                {
                    out += wc;
                }
                break;
            }
        }
        out += L"\"";
        return out;
    }

    static std::string WideToUtf8(std::wstring const& s)
    {
        int n = ::WideCharToMultiByte(CP_UTF8, 0, s.c_str(), -1, nullptr, 0, nullptr, nullptr);
        std::string out(n - 1, 0);
        ::WideCharToMultiByte(CP_UTF8, 0, s.c_str(), -1, out.data(), n, nullptr, nullptr);
        return out;
    }

    static std::wstring ReadHkcuInstallRoot()
    {
        static constexpr wchar_t const* valueNames[] = { L"InstallDir", L"InstallLocation", L"InstallFolder", L"AppDir" };
        HKEY key = nullptr;
        if (::RegOpenKeyExW(HKEY_CURRENT_USER, L"Software\\WeChatBridge", 0, KEY_READ, &key) != ERROR_SUCCESS)
            return {};
        std::wstring result;
        for (auto name : valueNames)
        {
            wchar_t buf[MAX_PATH * 2]{};
            DWORD bytes = sizeof(buf) - sizeof(wchar_t);
            DWORD type = 0;
            if (::RegQueryValueExW(key, name, nullptr, &type, reinterpret_cast<BYTE*>(buf), &bytes) == ERROR_SUCCESS &&
                (type == REG_SZ || type == REG_EXPAND_SZ) && buf[0] != L'\0')
            {
                result = buf;
                while (!result.empty() && (result.back() == L'\\' || result.back() == L'/'))
                    result.pop_back();
                if (!result.empty()) break;
            }
        }
        ::RegCloseKey(key);
        return result;
    }

    static std::vector<std::wstring> MainAppExeCandidates(std::wstring const& aumid)
    {
        std::vector<std::wstring> found;
        auto pushUnique = [&](std::wstring const& p)
        {
            if (p.empty()) return;
            for (auto const& existing : found)
            {
                if (::CompareStringOrdinal(existing.c_str(), -1, p.c_str(), -1, TRUE) == CSTR_EQUAL)
                    return;
            }
            found.push_back(p);
        };
        for (auto const& root : FindPackageExternalRoots(aumid))
            pushUnique(root + L"\\WeChatBridge.Windows.exe");
        if (!aumid.empty())
        {
            for (auto const& root : FindPackageExternalRoots(L""))
                pushUnique(root + L"\\WeChatBridge.Windows.exe");
        }
        if (auto regRoot = ReadHkcuInstallRoot(); !regRoot.empty())
            pushUnique(regRoot + L"\\WeChatBridge.Windows.exe");
        PWSTR local = nullptr;
        if (SUCCEEDED(::SHGetKnownFolderPath(FOLDERID_LocalAppData, 0, nullptr, &local)) && local)
        {
            std::wstring base = local;
            ::CoTaskMemFree(local);
            pushUnique(base + L"\\WeChatBridge\\App\\WeChatBridge.Windows.exe");
        }
        return found;
    }

    // Candidate install locations for the share helper:
    // 1) PackageManager EffectiveExternalPath / EffectivePath (supports non-C: installs!)
    // 2) HKCU\Software\WeChatBridge InstallDir/InstallLocation (aligned with installer & B-04)
    // 3) Legacy LocalAppData default path
    // 4) WindowsApps view
    static std::vector<std::wstring> HelperExeCandidates(std::wstring const& aumid)
    {
        std::vector<std::wstring> found;
        auto pushUnique = [&](std::wstring const& p)
        {
            if (p.empty()) return;
            for (auto const& existing : found)
            {
                if (::CompareStringOrdinal(existing.c_str(), -1, p.c_str(), -1, TRUE) == CSTR_EQUAL)
                    return;
            }
            found.push_back(p);
        };

        for (auto const& root : FindPackageExternalRoots(aumid))
        {
            pushUnique(root + L"\\WeChatBridge.ShareTarget.exe");
            pushUnique(root + L"\\share-target\\WeChatBridge.ShareTarget.exe");
        }
        if (!aumid.empty())
        {
            for (auto const& root : FindPackageExternalRoots(L""))
            {
                pushUnique(root + L"\\WeChatBridge.ShareTarget.exe");
                pushUnique(root + L"\\share-target\\WeChatBridge.ShareTarget.exe");
            }
        }
        if (auto regRoot = ReadHkcuInstallRoot(); !regRoot.empty())
        {
            pushUnique(regRoot + L"\\WeChatBridge.ShareTarget.exe");
            pushUnique(regRoot + L"\\share-target\\WeChatBridge.ShareTarget.exe");
        }

        PWSTR local = nullptr;
        if (SUCCEEDED(::SHGetKnownFolderPath(FOLDERID_LocalAppData, 0, nullptr, &local)) && local)
        {
            std::wstring base = local;
            ::CoTaskMemFree(local);
            pushUnique(base + L"\\WeChatBridge\\App\\WeChatBridge.ShareTarget.exe");
            // Installs predating the single-directory layout kept the helper
            // under share-target\ — probe that too.
            pushUnique(base + L"\\WeChatBridge\\App\\share-target\\WeChatBridge.ShareTarget.exe");
        }
        constexpr const wchar_t* apps = L"C:\\Program Files\\WindowsApps\\WeChatBridge.Windows.ShareTarget_*";
        WIN32_FIND_DATAW fd{};
        winrt::file_handle f{ ::FindFirstFileW(apps, &fd) };
        if (f)
        {
            do
            {
                if (fd.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY)
                {
                    auto packageRoot = std::wstring(L"C:\\Program Files\\WindowsApps\\") + fd.cFileName;
                    pushUnique(packageRoot + L"\\WeChatBridge.ShareTarget.exe");
                    pushUnique(packageRoot + L"\\share-target\\WeChatBridge.ShareTarget.exe");
                }
            } while (::FindNextFileW(f.get(), &fd));
        }
        return found;
    }

    // A pipe server exists without consuming the keeper's single connection slot.
    static bool PipeServerUp()
    {
        if (::WaitNamedPipeW(PipePath, 50)) return true;
        return ::GetLastError() == ERROR_PIPE_BUSY; // exists, all instances busy
    }

    static bool EnsureHelperRunning(std::wstring const& aumid, std::wstring& errorMessage)
    {
        if (PipeServerUp()) return true;

        bool launched = false;
        for (auto const& exe : HelperExeCandidates(aumid))
        {
            if (::GetFileAttributesW(exe.c_str()) == INVALID_FILE_ATTRIBUTES) continue;
            HINSTANCE res = ::ShellExecuteW(nullptr, L"open", exe.c_str(), nullptr, nullptr, SW_HIDE);
            ttshim::TtdLogAlways(L"[pid %lu] launch helper '%s' res=%Id",
                ::GetCurrentProcessId(), exe.c_str(), reinterpret_cast<intptr_t>(res));
            if (reinterpret_cast<intptr_t>(res) > 32)
            {
                launched = true;
                break;
            }
        }
        if (!launched)
        {
            errorMessage = L"share helper executable not found";
            return false;
        }
        for (int i = 0; i < 60; i++)
        {
            ::Sleep(100);
            if (PipeServerUp()) return true;
        }
        errorMessage = L"share helper did not come up";
        return false;
    }

    static winrt::file_handle ConnectPipe()
    {
        for (int i = 0; i < 100; i++)
        {
            winrt::file_handle h{ ::CreateFileW(PipePath, GENERIC_READ | GENERIC_WRITE, 0, nullptr, OPEN_EXISTING, 0, nullptr) };
            if (h) return h;
            auto err = ::GetLastError();
            if (err == ERROR_PIPE_BUSY) { ::WaitNamedPipeW(PipePath, 200); continue; }
            if (err == ERROR_FILE_NOT_FOUND) { ::Sleep(100); continue; }
            break;
        }
        return {};
    }

    // Forward the share through the resident share helper's named pipe — the same
    // protocol WeChatBridge.ShareTarget.exe stubs use. The keeper shows the real
    // entry picker and commits the batch itself.
    HRESULT PipeShareToWeChatBridge(DataPackageView const& view, std::wstring& errorMessage)
    {
        return PipeShareToWeChatBridge(view, L"", errorMessage);
    }

    HRESULT PipeShareToWeChatBridge(DataPackageView const& view, std::wstring const& aumid, std::wstring& errorMessage)
    {
        try
        {
            if (!view) { errorMessage = L"empty data package"; return E_INVALIDARG; }
            auto items = view.GetStorageItemsAsync().get();
            if (items.Size() == 0) { errorMessage = L"no storage items"; return HRESULT_FROM_WIN32(ERROR_NO_DATA); }

            std::wstring payload = L"{\"items\":[";
            uint32_t count = 0;
            for (uint32_t i = 0; i < items.Size(); i++)
            {
                auto file = items.GetAt(i).try_as<wstorage::StorageFile>();
                if (!file) continue;
                auto path = std::wstring(file.Path());
                if (path.empty() || (::GetFileAttributesW(path.c_str()) & FILE_ATTRIBUTE_DIRECTORY)) continue;
                if (count) payload += L",";
                payload += L"{\"path\":" + ToUtf8JsonEscape(path) +
                    L",\"name\":" + ToUtf8JsonEscape(std::wstring(file.Name())) +
                    L",\"contentType\":" + ToUtf8JsonEscape(std::wstring(file.ContentType())) + L"}";
                count++;
            }
            payload += L"],\"abort\":null}\n";
            if (count == 0) { errorMessage = L"no readable files"; return HRESULT_FROM_WIN32(ERROR_NO_DATA); }

            if (!EnsureHelperRunning(aumid, errorMessage)) return E_FAIL;

            auto pipe = ConnectPipe();
            if (!pipe) { errorMessage = L"cannot open share pipe"; return HRESULT_FROM_WIN32(::GetLastError()); }

            auto utf8 = WideToUtf8(payload);
            DWORD w = 0;
            if (!::WriteFile(pipe.get(), utf8.data(), (DWORD)utf8.size(), &w, nullptr))
            {
                errorMessage = L"pipe write failed";
                return HRESULT_FROM_WIN32(::GetLastError());
            }
            ::FlushFileBuffers(pipe.get());

            // Read one reply line: {"ok":true|false,...}. Poll so a dead keeper
            // cannot block this thread forever; the picker may hold the reply for
            // the user's whole decision time (keeper budget is ~90s).
            std::string reply;
            DWORD deadline = ::GetTickCount() + 120000;
            while (::GetTickCount() < deadline)
            {
                DWORD avail = 0;
                if (!::PeekNamedPipe(pipe.get(), nullptr, 0, nullptr, &avail, nullptr)) break;
                if (avail == 0) { ::Sleep(100); continue; }
                char ch; DWORD r = 0;
                if (!::ReadFile(pipe.get(), &ch, 1, &r, nullptr) || r == 0) break;
                if (ch == '\n') break;
                reply += ch;
            }
            bool ok = reply.find("\"ok\":true") != std::string::npos;
            ttshim::TtdLogAlways(L"[pid %lu] pipe reply: %hs", ::GetCurrentProcessId(), reply.c_str());
            if (!ok)
            {
                errorMessage = L"keeper rejected: ";
                errorMessage += std::wstring(reply.begin(), reply.end());
                return E_FAIL;
            }
            return S_OK;
        }
        catch (winrt::hresult_error const& e)
        {
            errorMessage = e.message().c_str();
            return e.code();
        }
        catch (...)
        {
            errorMessage = L"unknown error";
            return E_FAIL;
        }
    }

    // "Share.Hub" -> "hub" (matches ShareActions raw values: camelCase after the prefix).
    static std::string ActionFromAumid(std::wstring const& aumid)
    {
        auto bang = aumid.find_last_of(L'!');
        std::wstring app = bang == std::wstring::npos ? aumid : aumid.substr(bang + 1);
        if (app.rfind(L"Share.", 0) == 0) app = app.substr(6);
        if (!app.empty()) app[0] = static_cast<wchar_t>(::towlower(app[0]));
        std::string out;
        for (wchar_t c : app) out += static_cast<char>(c & 0x7F);
        return out.empty() ? "clipboard" : out;
    }

    HRESULT HandoffToWeChatBridge(DataPackageView const& view, std::wstring const& aumid, std::function<void(double)> const& progress, std::wstring& errorMessage)
    {
        try
        {
            if (!view) { errorMessage = L"empty data package"; return E_INVALIDARG; }
            auto root = InboxRoot();
            if (root.empty()) { errorMessage = L"cannot resolve LocalAppData"; return HRESULT_FROM_WIN32(ERROR_PATH_NOT_FOUND); }

            auto items = view.GetStorageItemsAsync().get();
            if (items.Size() == 0) { errorMessage = L"no storage items"; return HRESULT_FROM_WIN32(ERROR_NO_DATA); }

            GUID batch{};
            ::CoCreateGuid(&batch);
            auto guidD = GuidString(batch, false);   // bare D format, matches app DirectoryFor()
            std::transform(guidD.begin(), guidD.end(), guidD.begin(), ::towlower);
            auto guidN = guidD;

            auto staging = root + L"\\Staging\\" + guidN + L".staging";
            auto filesDir = staging + L"\\files";
            ::CreateDirectoryW((root + L"\\Staging").c_str(), nullptr);
            ::CreateDirectoryW((root + L"\\Ready").c_str(), nullptr);
            ::CreateDirectoryW(staging.c_str(), nullptr);
            if (!::CreateDirectoryW(filesDir.c_str(), nullptr) && ::GetLastError() != ERROR_ALREADY_EXISTS)
            {
                errorMessage = L"cannot create staging";
                return HRESULT_FROM_WIN32(::GetLastError());
            }

            std::string manifestItems;
            ::SYSTEMTIME st{};
            ::GetSystemTime(&st);

            std::vector<std::wstring> used;
            for (uint32_t i = 0; i < items.Size(); i++)
            {
                if (progress) progress(0.1 + 0.8 * i / items.Size());
                auto file = items.GetAt(i).try_as<wstorage::StorageFile>();
                if (!file) continue;
                auto path = std::wstring(file.Path());
                if (path.empty()) continue;
                if (::GetFileAttributesW(path.c_str()) & FILE_ATTRIBUTE_DIRECTORY) continue;

                auto name = SanitizeName(std::wstring(file.Name()));
                if (std::find(used.begin(), used.end(), name) != used.end())
                {
                    // Incrementing suffix — a fixed " (2)" never converges past the
                    // third same-named file (the candidate keeps colliding with
                    // itself) and hangs shareSender. Mirrors the app's
                    // InboxWriter.MakeUniqueFileName.
                    auto dot = name.find_last_of(L'.');
                    auto stem = dot == std::wstring::npos ? name : name.substr(0, dot);
                    auto ext = dot == std::wstring::npos ? L"" : name.substr(dot);
                    for (int suffix = 2; ; suffix++)
                    {
                        auto candidate = stem + L" (" + std::to_wstring(suffix) + L")" + ext;
                        if (std::find(used.begin(), used.end(), candidate) == used.end())
                        {
                            name = candidate;
                            break;
                        }
                    }
                }
                used.push_back(name);

                auto dest = filesDir + L"\\" + name;
                if (!::CopyFileW(path.c_str(), dest.c_str(), TRUE)) { RemoveTree(staging); errorMessage = L"copy failed: " + name; return HRESULT_FROM_WIN32(::GetLastError()); }

                LARGE_INTEGER bytes{};
                winrt::file_handle hf{ ::CreateFileW(dest.c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING, 0, nullptr) };
                if (hf) ::GetFileSizeEx(hf.get(), &bytes);

                GUID itemId{}; ::CoCreateGuid(&itemId);
                auto itemGuid = GuidString(itemId, false);
                std::transform(itemGuid.begin(), itemGuid.end(), itemGuid.begin(), ::towlower);
                std::string entry = "{\"id\":" + JsonString(itemGuid) +
                    ",\"displayName\":" + JsonString(name) +
                    ",\"relativePath\":" + JsonString(L"files/" + name) +
                    ",\"contentType\":" + JsonString(std::wstring(file.ContentType())) +
                    ",\"byteCount\":" + std::to_string(bytes.QuadPart) +
                    ",\"itemIndex\":" + std::to_string(i) + ",\"attachmentIndex\":0}";
                if (!manifestItems.empty()) manifestItems += ",";
                manifestItems += entry;
            }
            if (manifestItems.empty()) { RemoveTree(staging); errorMessage = L"no readable files"; return HRESULT_FROM_WIN32(ERROR_NO_DATA); }

            wchar_t created[24]{};
            swprintf_s(created, L"%04d-%02d-%02dT%02d:%02d:%02dZ", st.wYear, st.wMonth, st.wDay, st.wHour, st.wMinute, st.wSecond);
            auto action = ActionFromAumid(aumid);
            std::string manifest = "{\"schemaVersion\":1,\"batchId\":" + JsonString(guidD) +
                ",\"createdAt\":" + JsonString(created) + ",\"action\":\"" + action + "\",\"items\":[" + manifestItems + "]}";

            auto manifestPath = staging + L"\\manifest.json";
            winrt::file_handle hm{ ::CreateFileW(manifestPath.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, 0, nullptr) };
            if (!hm) { RemoveTree(staging); errorMessage = L"manifest write failed"; return HRESULT_FROM_WIN32(::GetLastError()); }
            DWORD written = 0;
            ::WriteFile(hm.get(), manifest.data(), static_cast<DWORD>(manifest.size()), &written, nullptr);
            hm.close();

            // Write intent.json atomically inside staging so the main app does not
            // mark this freshly handed-off batch as Expired when pipe fallback is used.
            std::string intent = "{\"schemaVersion\":1,\"action\":\"" + action + "\",\"requestedAt\":" + JsonString(created) + "}";
            auto intentPath = staging + L"\\intent.json";
            winrt::file_handle hi{ ::CreateFileW(intentPath.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, 0, nullptr) };
            if (hi)
            {
                DWORD intentWritten = 0;
                ::WriteFile(hi.get(), intent.data(), static_cast<DWORD>(intent.size()), &intentWritten, nullptr);
                hi.close();
            }

            auto ready = root + L"\\Ready\\" + guidD;
            if (!::MoveFileW(staging.c_str(), ready.c_str())) { RemoveTree(staging); errorMessage = L"publish failed"; return HRESULT_FROM_WIN32(::GetLastError()); }

            if (progress) progress(1.0);
            if (winrt::handle event{ ::OpenEventW(EVENT_MODIFY_STATE, FALSE, InboxEventName) })
            {
                ::SetEvent(event.get());
            }
            else
            {
                // Main app is not running yet — launch it in background so the batch is consumed immediately.
                std::wstring args = L"--background --batch-id " + guidD;
                for (auto const& exe : MainAppExeCandidates(aumid))
                {
                    if (::GetFileAttributesW(exe.c_str()) == INVALID_FILE_ATTRIBUTES) continue;
                    HINSTANCE res = ::ShellExecuteW(nullptr, L"open", exe.c_str(), args.c_str(), nullptr, SW_HIDE);
                    ttshim::TtdLogAlways(L"[pid %lu] launch main app '%s' res=%Id",
                        ::GetCurrentProcessId(), exe.c_str(), reinterpret_cast<intptr_t>(res));
                    if (reinterpret_cast<intptr_t>(res) > 32) break;
                }
            }
            return S_OK;
        }
        catch (winrt::hresult_error const& e)
        {
            errorMessage = e.message().c_str();
            return e.code();
        }
        catch (...)
        {
            errorMessage = L"unknown error";
            return E_FAIL;
        }
    }
}
