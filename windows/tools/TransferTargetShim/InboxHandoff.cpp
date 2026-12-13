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

    static std::wstring LocalAppData()
    {
        PWSTR local = nullptr;
        if (FAILED(::SHGetKnownFolderPath(FOLDERID_LocalAppData, 0, nullptr, &local)) || !local) return {};
        std::wstring result = local;
        ::CoTaskMemFree(local);
        return result;
    }

    static std::wstring InboxRoot()
    {
        auto local = LocalAppData();
        return local.empty() ? std::wstring{} : local + L"\\WeChatBridge\\Inbox";
    }

    // A fresh GUID in bare lowercase D format — what the app's DirectoryFor() and Guid parsing expect.
    static std::wstring NewGuid()
    {
        GUID g{};
        ::CoCreateGuid(&g);
        wchar_t buf[40]{};
        swprintf_s(buf, L"%08x-%04x-%04x-%02x%02x-%02x%02x%02x%02x%02x%02x",
            g.Data1, g.Data2, g.Data3,
            g.Data4[0], g.Data4[1], g.Data4[2], g.Data4[3],
            g.Data4[4], g.Data4[5], g.Data4[6], g.Data4[7]);
        return buf;
    }

    static std::string WideToUtf8(std::wstring const& s)
    {
        int n = ::WideCharToMultiByte(CP_UTF8, 0, s.c_str(), -1, nullptr, 0, nullptr, nullptr);
        if (n <= 1) return {};
        std::string out(n - 1, 0);
        ::WideCharToMultiByte(CP_UTF8, 0, s.c_str(), -1, out.data(), n, nullptr, nullptr);
        return out;
    }

    // A quoted JSON string in UTF-8. Escaping happens on the UTF-16 text and
    // the encoding in one WideCharToMultiByte pass, so surrogate pairs (emoji
    // in file names) become valid 4-byte UTF-8 rather than two broken halves.
    static std::string JsonString(std::wstring const& in)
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
        return WideToUtf8(out);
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

    static void PushUnique(std::vector<std::wstring>& list, std::wstring const& p)
    {
        if (p.empty()) return;
        for (auto const& existing : list)
        {
            if (::CompareStringOrdinal(existing.c_str(), -1, p.c_str(), -1, TRUE) == CSTR_EQUAL)
                return;
        }
        list.push_back(p);
    }

    // Every directory a WeChatBridge install can live in, best first — shared
    // by the helper and main-app lookups:
    // 1) PackageManager EffectiveExternalPath / EffectivePath of the invoked
    //    package, then of any WeChatBridge package (supports non-C: installs!)
    // 2) HKCU\Software\WeChatBridge InstallDir/InstallLocation (aligned with installer & B-04)
    // 3) The default LocalAppData layout
    static std::vector<std::wstring> InstallRoots(std::wstring const& aumid)
    {
        std::vector<std::wstring> roots;
        for (auto const& root : FindPackageExternalRoots(aumid))
            PushUnique(roots, root);
        if (!aumid.empty())
        {
            for (auto const& root : FindPackageExternalRoots(L""))
                PushUnique(roots, root);
        }
        PushUnique(roots, ReadHkcuInstallRoot());
        if (auto local = LocalAppData(); !local.empty())
            PushUnique(roots, local + L"\\WeChatBridge\\App");
        return roots;
    }

    static std::vector<std::wstring> MainAppExeCandidates(std::wstring const& aumid)
    {
        std::vector<std::wstring> found;
        for (auto const& root : InstallRoots(aumid))
            PushUnique(found, root + L"\\WeChatBridge.Windows.exe");
        return found;
    }

    // Each install root (plus the WindowsApps view) in both layouts: the
    // single-directory one and the older share-target\ subfolder.
    static std::vector<std::wstring> HelperExeCandidates(std::wstring const& aumid)
    {
        std::vector<std::wstring> found;
        auto pushBoth = [&](std::wstring const& root)
        {
            PushUnique(found, root + L"\\WeChatBridge.ShareTarget.exe");
            PushUnique(found, root + L"\\share-target\\WeChatBridge.ShareTarget.exe");
        };
        for (auto const& root : InstallRoots(aumid))
            pushBoth(root);
        constexpr const wchar_t* apps = L"C:\\Program Files\\WindowsApps\\WeChatBridge.Windows.ShareTarget_*";
        WIN32_FIND_DATAW fd{};
        winrt::file_handle f{ ::FindFirstFileW(apps, &fd) };
        if (f)
        {
            do
            {
                if (fd.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY)
                    pushBoth(std::wstring(L"C:\\Program Files\\WindowsApps\\") + fd.cFileName);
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
        // Same ~6 s budget as before, polled finely so the share is not held
        // back up to 100 ms after the pipe opens.
        for (int i = 0; i < 240; i++)
        {
            ::Sleep(25);
            if (PipeServerUp()) return true;
        }
        errorMessage = L"share helper did not come up";
        return false;
    }

    static winrt::file_handle ConnectPipe()
    {
        for (int i = 0; i < 100; i++)
        {
            winrt::file_handle h{ ::CreateFileW(PipePath, GENERIC_READ | GENERIC_WRITE, 0, nullptr, OPEN_EXISTING, FILE_FLAG_OVERLAPPED, nullptr) };
            if (h) return h;
            auto err = ::GetLastError();
            if (err == ERROR_PIPE_BUSY) { ::WaitNamedPipeW(PipePath, 200); continue; }
            if (err == ERROR_FILE_NOT_FOUND) { ::Sleep(100); continue; }
            break;
        }
        return {};
    }

    // One overlapped read or write on the pipe: completes the moment the peer
    // does, yet a dead keeper cannot pin this thread past the timeout.
    static bool PipeIo(HANDLE pipe, bool write, void* buffer, DWORD size, DWORD timeoutMs, DWORD& transferred)
    {
        transferred = 0;
        winrt::handle done{ ::CreateEventW(nullptr, TRUE, FALSE, nullptr) };
        if (!done) return false;
        OVERLAPPED ov{};
        ov.hEvent = done.get();
        BOOL started = write ? ::WriteFile(pipe, buffer, size, nullptr, &ov) : ::ReadFile(pipe, buffer, size, nullptr, &ov);
        if (!started && ::GetLastError() != ERROR_IO_PENDING) return false;
        if (::WaitForSingleObject(done.get(), timeoutMs) != WAIT_OBJECT_0)
        {
            ::CancelIoEx(pipe, &ov);
            ::GetOverlappedResult(pipe, &ov, &transferred, TRUE); // ov must outlive the cancelled I/O
            return false;
        }
        return ::GetOverlappedResult(pipe, &ov, &transferred, FALSE) && transferred > 0;
    }

    std::vector<SharedFile> ReadSharedFiles(DataPackageView const& view)
    {
        std::vector<SharedFile> files;
        auto items = view.GetStorageItemsAsync().get();
        for (uint32_t i = 0; i < items.Size(); i++)
        {
            auto file = items.GetAt(i).try_as<wstorage::StorageFile>();
            if (!file) continue;
            auto path = std::wstring(file.Path());
            if (path.empty() || (::GetFileAttributesW(path.c_str()) & FILE_ATTRIBUTE_DIRECTORY)) continue;
            files.push_back({ path, std::wstring(file.Name()), std::wstring(file.ContentType()), i });
        }
        return files;
    }

    // Forward the share through the resident share helper's named pipe — the same
    // protocol WeChatBridge.ShareTarget.exe stubs use. The keeper shows the real
    // entry picker and commits the batch itself.
    HRESULT PipeShareToWeChatBridge(std::vector<SharedFile> const& files, std::wstring const& aumid, std::wstring& errorMessage)
    {
        try
        {
            if (files.empty()) { errorMessage = L"no readable files"; return HRESULT_FROM_WIN32(ERROR_NO_DATA); }
            std::string payload = "{\"items\":[";
            for (auto const& file : files)
            {
                if (&file != &files.front()) payload += ",";
                payload += "{\"path\":" + JsonString(file.path) +
                    ",\"name\":" + JsonString(file.name) +
                    ",\"contentType\":" + JsonString(file.contentType) + "}";
            }
            payload += "],\"abort\":null}\n";

            if (!EnsureHelperRunning(aumid, errorMessage)) return E_FAIL;

            auto pipe = ConnectPipe();
            if (!pipe) { errorMessage = L"cannot open share pipe"; return HRESULT_FROM_WIN32(::GetLastError()); }

            // WeChat's share sender holds the foreground right; the keeper whose
            // picker must take keyboard focus does not.
            ULONG keeperPid = 0;
            if (::GetNamedPipeServerProcessId(pipe.get(), &keeperPid) && keeperPid)
                ::AllowSetForegroundWindow(keeperPid);

            DWORD w = 0;
            if (!PipeIo(pipe.get(), true, payload.data(), static_cast<DWORD>(payload.size()), 15000, w)
                || w != payload.size())
            {
                errorMessage = L"pipe write failed";
                return HRESULT_FROM_WIN32(ERROR_WRITE_FAULT);
            }

            // Read one reply line: {"ok":true|false,...}. The picker may hold
            // the reply for the user's whole decision time (keeper budget is
            // ~90s); the deadline keeps a dead keeper from blocking forever.
            std::string reply;
            DWORD const deadline = ::GetTickCount() + 120000;
            char chunk[512];
            for (;;)
            {
                auto left = static_cast<LONG>(deadline - ::GetTickCount());
                DWORD got = 0;
                if (left <= 0 || !PipeIo(pipe.get(), false, chunk, sizeof(chunk), static_cast<DWORD>(left), got)) break;
                reply.append(chunk, got);
                if (auto nl = reply.find('\n'); nl != std::string::npos) { reply.resize(nl); break; }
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

    HRESULT HandoffToWeChatBridge(std::vector<SharedFile> const& files, std::wstring const& aumid, std::wstring& errorMessage)
    {
        try
        {
            if (files.empty()) { errorMessage = L"no readable files"; return HRESULT_FROM_WIN32(ERROR_NO_DATA); }
            auto root = InboxRoot();
            if (root.empty()) { errorMessage = L"cannot resolve LocalAppData"; return HRESULT_FROM_WIN32(ERROR_PATH_NOT_FOUND); }

            auto guidD = NewGuid();
            auto staging = root + L"\\Staging\\" + guidD + L".staging";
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
            for (auto const& file : files)
            {
                auto name = SanitizeName(file.name);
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
                if (!::CopyFileW(file.path.c_str(), dest.c_str(), TRUE)) { RemoveTree(staging); errorMessage = L"copy failed: " + name; return HRESULT_FROM_WIN32(::GetLastError()); }

                LARGE_INTEGER bytes{};
                winrt::file_handle hf{ ::CreateFileW(dest.c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING, 0, nullptr) };
                if (hf) ::GetFileSizeEx(hf.get(), &bytes);

                std::string entry = "{\"id\":" + JsonString(NewGuid()) +
                    ",\"displayName\":" + JsonString(name) +
                    ",\"relativePath\":" + JsonString(L"files/" + name) +
                    ",\"contentType\":" + JsonString(file.contentType) +
                    ",\"byteCount\":" + std::to_string(bytes.QuadPart) +
                    ",\"itemIndex\":" + std::to_string(file.index) + ",\"attachmentIndex\":0}";
                if (!manifestItems.empty()) manifestItems += ",";
                manifestItems += entry;
            }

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
