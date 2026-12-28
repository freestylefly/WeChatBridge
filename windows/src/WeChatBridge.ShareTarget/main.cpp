#define WIN32_LEAN_AND_MEAN
#define NOMINMAX

#include <windows.h>
#include <appmodel.h>
#include <shellapi.h>
#include <shlobj.h>
#include <objbase.h>

#include <winrt/base.h>
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Foundation.Collections.h>
#include <winrt/Windows.ApplicationModel.h>
#include <winrt/Windows.ApplicationModel.Activation.h>
#include <winrt/Windows.ApplicationModel.DataTransfer.h>
#include <winrt/Windows.ApplicationModel.DataTransfer.ShareTarget.h>
#include <winrt/Windows.Storage.h>

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <optional>
#include <string>
#include <vector>

namespace
{
    constexpr wchar_t const* kPipePath = L"\\\\.\\pipe\\WeChatBridge.ShareTarget.Pipe";
    constexpr wchar_t const* kInboxEventName = L"Local\\WeChatBridge.Windows.InboxChanged";
    constexpr wchar_t const* kMainExeName = L"WeChatBridge.Windows.exe";
    constexpr wchar_t const* kAppRegKey = L"Software\\WeChatBridge";

    // -------------------------------------------------------------------------
    // String & JSON utilities
    // -------------------------------------------------------------------------
    std::string WideToUtf8(std::wstring const& s)
    {
        if (s.empty()) return {};
        int n = ::WideCharToMultiByte(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0, nullptr, nullptr);
        if (n <= 0) return {};
        std::string out(static_cast<size_t>(n), '\0');
        ::WideCharToMultiByte(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), out.data(), n, nullptr, nullptr);
        return out;
    }

    std::wstring Utf8ToWide(std::string const& s)
    {
        if (s.empty()) return {};
        int n = ::MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0);
        if (n <= 0) return {};
        std::wstring out(static_cast<size_t>(n), L'\0');
        ::MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), out.data(), n);
        return out;
    }

    std::string JsonEscape(std::wstring const& in)
    {
        std::wstring out = L"\"";
        out.reserve(in.size() + 8);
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

    std::string JsonEscapeUtf8(std::string const& in)
    {
        return JsonEscape(Utf8ToWide(in));
    }

    bool IsWhitespaceOnly(std::wstring const& s)
    {
        for (wchar_t c : s)
        {
            if (c != L' ' && c != L'\t' && c != L'\r' && c != L'\n' && c != L'\v' && c != L'\f')
                return false;
        }
        return true;
    }

    // Minimal extractor for `"error":"..."` from single-line JSON reply.
    std::wstring ExtractJsonStringField(std::string const& json, std::string const& key)
    {
        std::string needle = "\"" + key + "\"";
        size_t pos = json.find(needle);
        if (pos == std::string::npos) return {};
        pos = json.find(':', pos + needle.size());
        if (pos == std::string::npos) return {};
        ++pos;
        while (pos < json.size() && (json[pos] == ' ' || json[pos] == '\t')) ++pos;
        if (pos >= json.size() || json[pos] != '"') return {};
        ++pos;
        std::string raw;
        bool esc = false;
        for (; pos < json.size(); ++pos)
        {
            char c = json[pos];
            if (esc)
            {
                switch (c)
                {
                case 'n': raw.push_back('\n'); break;
                case 'r': raw.push_back('\r'); break;
                case 't': raw.push_back('\t'); break;
                case '"': raw.push_back('"'); break;
                case '\\': raw.push_back('\\'); break;
                default: raw.push_back(c); break;
                }
                esc = false;
            }
            else if (c == '\\')
            {
                esc = true;
            }
            else if (c == '"')
            {
                break;
            }
            else
            {
                raw.push_back(c);
            }
        }
        return Utf8ToWide(raw);
    }

    // -------------------------------------------------------------------------
    // Time, GUID & Path helpers
    // -------------------------------------------------------------------------
    std::wstring UtcIso8601Now()
    {
        SYSTEMTIME st{};
        ::GetSystemTime(&st);
        wchar_t buf[32]{};
        swprintf_s(buf, L"%04u-%02u-%02uT%02u:%02u:%02uZ",
            st.wYear, st.wMonth, st.wDay, st.wHour, st.wMinute, st.wSecond);
        return buf;
    }

    std::wstring UtcCompactTimestamp()
    {
        SYSTEMTIME st{};
        ::GetSystemTime(&st);
        wchar_t buf[32]{};
        swprintf_s(buf, L"%04u%02u%02uT%02u%02u%02uZ",
            st.wYear, st.wMonth, st.wDay, st.wHour, st.wMinute, st.wSecond);
        return buf;
    }

    std::wstring NewGuidString()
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

    std::wstring GetLocalAppData()
    {
        PWSTR local = nullptr;
        if (FAILED(::SHGetKnownFolderPath(FOLDERID_LocalAppData, 0, nullptr, &local)) || !local)
            return {};
        std::wstring result = local;
        ::CoTaskMemFree(local);
        return result;
    }

    std::wstring GetInboxRoot()
    {
        auto local = GetLocalAppData();
        return local.empty() ? std::wstring{} : local + L"\\WeChatBridge\\Inbox";
    }

    void EnsureDirectoryTree(std::wstring const& dir)
    {
        if (dir.empty()) return;
        ::SHCreateDirectoryExW(nullptr, dir.c_str(), nullptr);
    }

    std::wstring GetSelfDirectory()
    {
        wchar_t path[MAX_PATH * 2]{};
        DWORD len = ::GetModuleFileNameW(nullptr, path, static_cast<DWORD>(std::size(path)));
        if (len == 0 || len >= std::size(path)) return {};
        std::wstring s(path, len);
        auto slash = s.find_last_of(L"\\/");
        return slash == std::wstring::npos ? std::wstring{} : s.substr(0, slash);
    }

    std::wstring GetParentDirectory(std::wstring const& dir)
    {
        if (dir.empty()) return {};
        std::wstring clean = dir;
        while (!clean.empty() && (clean.back() == L'\\' || clean.back() == L'/'))
            clean.pop_back();
        auto slash = clean.find_last_of(L"\\/");
        return slash == std::wstring::npos ? std::wstring{} : clean.substr(0, slash);
    }

    // -------------------------------------------------------------------------
    // Deferred buffered logger (writes to %LOCALAPPDATA%\WeChatBridge\Inbox\Logs\windows.log)
    // -------------------------------------------------------------------------
    class Logger
    {
    public:
        void Hold() { m_hold = true; }

        void Write(std::wstring const& msg)
        {
            std::string line = WideToUtf8(UtcIso8601Now() + L" " + msg + L"\r\n");
            if (m_hold)
            {
                m_buffer += line;
            }
            else
            {
                AppendRaw(line);
            }
        }

        void Flush()
        {
            m_hold = false;
            if (!m_buffer.empty())
            {
                AppendRaw(m_buffer);
                m_buffer.clear();
            }
        }

    private:
        static void AppendRaw(std::string const& bytes)
        {
            auto root = GetInboxRoot();
            if (root.empty()) return;
            auto logsDir = root + L"\\Logs";
            auto logFile = logsDir + L"\\windows.log";
            HANDLE h = ::CreateFileW(logFile.c_str(), FILE_APPEND_DATA,
                FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                nullptr, OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
            if (h == INVALID_HANDLE_VALUE)
            {
                EnsureDirectoryTree(logsDir);
                h = ::CreateFileW(logFile.c_str(), FILE_APPEND_DATA,
                    FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                    nullptr, OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
            }
            if (h != INVALID_HANDLE_VALUE)
            {
                DWORD written = 0;
                ::WriteFile(h, bytes.data(), static_cast<DWORD>(bytes.size()), &written, nullptr);
                ::CloseHandle(h);
            }
        }

        bool m_hold = false;
        std::string m_buffer;
    };

    Logger g_log;

    // -------------------------------------------------------------------------
    // Zero-overhead PerfTrace (supports both WECHATBRIDGE_BENCH_TRACE=1 and WECHATBRIDGE_PERF_TRACE)
    // -------------------------------------------------------------------------
    class PerfTracer
    {
    public:
        PerfTracer()
        {
            wchar_t benchVal[16]{};
            DWORD benchLen = ::GetEnvironmentVariableW(L"WECHATBRIDGE_BENCH_TRACE", benchVal, static_cast<DWORD>(std::size(benchVal)));
            if (benchLen == 1 && benchVal[0] == L'1')
            {
                m_benchEnabled = true;
            }

            wchar_t perfVal[MAX_PATH * 2]{};
            DWORD perfLen = ::GetEnvironmentVariableW(L"WECHATBRIDGE_PERF_TRACE", perfVal, static_cast<DWORD>(std::size(perfVal)));
            if (perfLen > 0 && perfLen < std::size(perfVal))
            {
                std::wstring v(perfVal, perfLen);
                if (v == L"1")
                {
                    m_benchEnabled = true;
                }
                else
                {
                    m_jsonlPath = std::move(v);
                }
            }

            if (!m_benchEnabled && m_jsonlPath.empty()) return;

            LARGE_INTEGER freq{};
            ::QueryPerformanceFrequency(&freq);
            m_freq = freq.QuadPart;
            m_pid = ::GetCurrentProcessId();

            if (m_benchEnabled)
            {
                auto root = GetInboxRoot();
                if (!root.empty())
                {
                    auto logsDir = root + L"\\Logs";
                    EnsureDirectoryTree(logsDir);
                    wchar_t fname[64]{};
                    swprintf_s(fname, L"\\bench-trace-%lu.log", m_pid);
                    auto path = logsDir + fname;
                    m_benchFile = ::CreateFileW(path.c_str(), FILE_APPEND_DATA,
                        FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                        nullptr, OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
                }
            }

            if (!m_jsonlPath.empty())
            {
                auto parent = GetParentDirectory(m_jsonlPath);
                if (!parent.empty()) EnsureDirectoryTree(parent);
                m_jsonlFile = ::CreateFileW(m_jsonlPath.c_str(), FILE_APPEND_DATA,
                    FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                    nullptr, OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
            }
        }

        ~PerfTracer()
        {
            if (m_benchFile != INVALID_HANDLE_VALUE) ::CloseHandle(m_benchFile);
            if (m_jsonlFile != INVALID_HANDLE_VALUE) ::CloseHandle(m_jsonlFile);
        }

        void Mark(char const* stage, char const* id = nullptr)
        {
            if (m_benchFile == INVALID_HANDLE_VALUE && m_jsonlFile == INVALID_HANDLE_VALUE)
                return;

            LARGE_INTEGER now{};
            ::QueryPerformanceCounter(&now);

            if (m_benchFile != INVALID_HANDLE_VALUE)
            {
                char buf[256]{};
                int len = std::snprintf(buf, sizeof(buf), "%lld|%lld|%lu|%s|%s\n",
                    static_cast<long long>(now.QuadPart),
                    static_cast<long long>(m_freq),
                    static_cast<unsigned long>(m_pid),
                    stage ? stage : "",
                    id ? id : "");
                if (len > 0)
                {
                    DWORD w = 0;
                    ::WriteFile(m_benchFile, buf, static_cast<DWORD>(len), &w, nullptr);
                }
            }

            if (m_jsonlFile != INVALID_HANDLE_VALUE)
            {
                std::string line = "{\"qpc\":" + std::to_string(now.QuadPart)
                    + ",\"freq\":" + std::to_string(m_freq)
                    + ",\"pid\":" + std::to_string(m_pid)
                    + ",\"stage\":" + JsonEscapeUtf8(stage ? stage : "")
                    + ",\"id\":" + (id ? JsonEscapeUtf8(id) : "null") + "}\n";
                DWORD w = 0;
                ::WriteFile(m_jsonlFile, line.data(), static_cast<DWORD>(line.size()), &w, nullptr);
            }
        }

    private:
        bool m_benchEnabled = false;
        std::wstring m_jsonlPath;
        long long m_freq = 0;
        DWORD m_pid = 0;
        HANDLE m_benchFile = INVALID_HANDLE_VALUE;
        HANDLE m_jsonlFile = INVALID_HANDLE_VALUE;
    };

    // -------------------------------------------------------------------------
    // --registration-check stdout writer (works for redirected pipe/file AND console)
    // -------------------------------------------------------------------------
    void WriteStdoutUtf8(std::string const& utf8)
    {
        HANDLE hOut = ::GetStdHandle(STD_OUTPUT_HANDLE);
        bool valid = (hOut != nullptr && hOut != INVALID_HANDLE_VALUE && ::GetFileType(hOut) != FILE_TYPE_UNKNOWN);
        bool attached = false;
        if (!valid)
        {
            if (::AttachConsole(ATTACH_PARENT_PROCESS))
            {
                attached = true;
                hOut = ::GetStdHandle(STD_OUTPUT_HANDLE);
                valid = (hOut != nullptr && hOut != INVALID_HANDLE_VALUE && ::GetFileType(hOut) != FILE_TYPE_UNKNOWN);
            }
        }
        if (valid)
        {
            DWORD mode = 0;
            if (::GetConsoleMode(hOut, &mode))
            {
                std::wstring wide = Utf8ToWide(utf8);
                DWORD written = 0;
                ::WriteConsoleW(hOut, wide.data(), static_cast<DWORD>(wide.size()), &written, nullptr);
            }
            else
            {
                DWORD written = 0;
                ::WriteFile(hOut, utf8.data(), static_cast<DWORD>(utf8.size()), &written, nullptr);
                ::FlushFileBuffers(hOut);
            }
        }
        if (attached)
        {
            ::FreeConsole();
        }
    }

    template <typename Fn>
    bool ReadPackageIdentity(Fn fn, std::wstring& out, LONG& errCode)
    {
        UINT32 len = 0;
        errCode = fn(&len, nullptr);
        if (errCode != ERROR_INSUFFICIENT_BUFFER || len == 0)
            return false;
        std::wstring buf(len, L'\0');
        errCode = fn(&len, buf.data());
        if (errCode != ERROR_SUCCESS)
            return false;
        while (!buf.empty() && buf.back() == L'\0') buf.pop_back();
        out = std::move(buf);
        return true;
    }

    int RunRegistrationCheck()
    {
        std::wstring pkgName;
        std::wstring aumid;
        LONG err = 0;
        if (!ReadPackageIdentity(::GetCurrentPackageFullName, pkgName, err))
        {
            std::string json = "{\"Error\":\"Package identity query failed: " + std::to_string(err) + "\"}\n";
            WriteStdoutUtf8(json);
            return 1;
        }
        if (!ReadPackageIdentity(::GetCurrentApplicationUserModelId, aumid, err))
        {
            std::string json = "{\"Error\":\"Package identity query failed: " + std::to_string(err) + "\"}\n";
            WriteStdoutUtf8(json);
            return 1;
        }
        std::string json = "{\"PackageFullName\":" + JsonEscape(pkgName)
            + ",\"ApplicationUserModelId\":" + JsonEscape(aumid) + "}\n";
        WriteStdoutUtf8(json);
        return 0;
    }

    // -------------------------------------------------------------------------
    // Main app locator & launcher
    // -------------------------------------------------------------------------
    void PushUniquePath(std::vector<std::wstring>& list, std::wstring path)
    {
        while (!path.empty() && (path.back() == L'\\' || path.back() == L'/'))
            path.pop_back();
        if (path.empty()) return;
        for (auto const& existing : list)
        {
            if (::CompareStringOrdinal(existing.c_str(), -1, path.c_str(), -1, TRUE) == CSTR_EQUAL)
                return;
        }
        list.push_back(std::move(path));
    }

    std::wstring ReadHkcuString(wchar_t const* subKey, wchar_t const* valueName)
    {
        HKEY key = nullptr;
        if (::RegOpenKeyExW(HKEY_CURRENT_USER, subKey, 0, KEY_READ, &key) != ERROR_SUCCESS)
            return {};
        wchar_t buf[MAX_PATH * 2]{};
        DWORD bytes = sizeof(buf) - sizeof(wchar_t);
        DWORD type = 0;
        std::wstring result;
        if (::RegQueryValueExW(key, valueName, nullptr, &type, reinterpret_cast<BYTE*>(buf), &bytes) == ERROR_SUCCESS
            && (type == REG_SZ || type == REG_EXPAND_SZ) && buf[0] != L'\0')
        {
            result = buf;
            while (!result.empty() && (result.back() == L'\\' || result.back() == L'/'))
                result.pop_back();
        }
        ::RegCloseKey(key);
        return result;
    }

    std::vector<std::wstring> MainAppCandidates()
    {
        std::vector<std::wstring> dirs;
        auto selfDir = GetSelfDirectory();
        PushUniquePath(dirs, selfDir);
        PushUniquePath(dirs, GetParentDirectory(selfDir));

        constexpr wchar_t const* regValues[] = { L"InstallDir", L"InstallLocation", L"InstallFolder", L"AppDir" };
        for (auto name : regValues)
            PushUniquePath(dirs, ReadHkcuString(kAppRegKey, name));

        if (auto local = GetLocalAppData(); !local.empty())
            PushUniquePath(dirs, local + L"\\WeChatBridge\\App");

        std::vector<std::wstring> exes;
        for (auto const& d : dirs)
            PushUniquePath(exes, d + L"\\" + kMainExeName);
        return exes;
    }

    std::wstring FindMainAppExe()
    {
        for (auto const& exe : MainAppCandidates())
        {
            DWORD attr = ::GetFileAttributesW(exe.c_str());
            if (attr != INVALID_FILE_ATTRIBUTES && !(attr & FILE_ATTRIBUTE_DIRECTORY))
                return exe;
        }
        return {};
    }

    bool LaunchMainApp(std::wstring const& args, bool hidden)
    {
        auto exe = FindMainAppExe();
        if (exe.empty())
            return false;

        std::wstring cmdLine = L"\"" + exe + L"\"";
        if (!args.empty())
            cmdLine += L" " + args;

        std::wstring workDir = GetParentDirectory(exe);

        STARTUPINFOW si{};
        si.cb = sizeof(si);
        si.dwFlags = STARTF_USESHOWWINDOW;
        si.wShowWindow = hidden ? SW_HIDE : SW_SHOWNORMAL;

        PROCESS_INFORMATION pi{};
        std::vector<wchar_t> mutableCmd(cmdLine.begin(), cmdLine.end());
        mutableCmd.push_back(L'\0');

        BOOL ok = ::CreateProcessW(
            exe.c_str(),
            mutableCmd.data(),
            nullptr,
            nullptr,
            FALSE,
            CREATE_NO_WINDOW,
            nullptr,
            workDir.empty() ? nullptr : workDir.c_str(),
            &si,
            &pi);
        if (ok)
        {
            ::CloseHandle(pi.hThread);
            ::CloseHandle(pi.hProcess);
            g_log.Write(L"已启动主程序：" + exe + L" " + args);
            return true;
        }

        // Fallback to ShellExecuteW if CreateProcessW failed
        HINSTANCE res = ::ShellExecuteW(nullptr, L"open", exe.c_str(), args.c_str(),
            workDir.empty() ? nullptr : workDir.c_str(), hidden ? SW_HIDE : SW_SHOWNORMAL);
        if (reinterpret_cast<intptr_t>(res) > 32)
        {
            g_log.Write(L"已通过 ShellExecuteW 启动主程序：" + exe + L" " + args);
            return true;
        }
        return false;
    }

    bool WakeOrLaunchMainApp()
    {
        HANDLE hEvt = ::OpenEventW(EVENT_MODIFY_STATE, FALSE, kInboxEventName);
        if (hEvt)
        {
            ::SetEvent(hEvt);
            ::CloseHandle(hEvt);
            return true;
        }
        return LaunchMainApp(L"--background", true);
    }

    // -------------------------------------------------------------------------
    // Failure persistence + notification (matches ShareFailure.cs)
    // -------------------------------------------------------------------------
    void WriteShareFailureFile(std::string const& action, std::wstring const& message)
    {
        auto root = GetInboxRoot();
        if (root.empty()) return;
        auto failuresDir = root + L"\\Failures";
        EnsureDirectoryTree(failuresDir);

        auto iso = UtcIso8601Now();
        auto fname = UtcCompactTimestamp() + L"-" + NewGuidString() + L".json";
        auto target = failuresDir + L"\\" + fname;
        auto temp = target + L".tmp";

        std::string json = "{\"at\":" + JsonEscape(iso)
            + ",\"timestamp\":" + JsonEscape(iso)
            + ",\"action\":" + JsonEscapeUtf8(action)
            + ",\"message\":" + JsonEscape(message) + "}\n";

        HANDLE h = ::CreateFileW(temp.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
        if (h != INVALID_HANDLE_VALUE)
        {
            DWORD w = 0;
            ::WriteFile(h, json.data(), static_cast<DWORD>(json.size()), &w, nullptr);
            ::CloseHandle(h);
            ::MoveFileExW(temp.c_str(), target.c_str(), MOVEFILE_REPLACE_EXISTING);
        }
    }

    void ReportShareFailure(std::string const& action, std::wstring const& message)
    {
        std::wstring display = IsWhitespaceOnly(message) ? L"分享处理失败，请重试。" : message;
        g_log.Write(L"[share-failure] action=" + Utf8ToWide(action) + L" message=" + display);
        g_log.Flush();
        WriteShareFailureFile(action, display);

        if (!WakeOrLaunchMainApp())
        {
            std::wstring body = L"微信流未能完成此次转发：\n" + display
                + L"\n\n同时未能自动启动微信流主程序，请手动打开微信流查看记录或重新安装。";
            ::MessageBoxW(nullptr, body.c_str(), L"微信流", MB_OK | MB_ICONWARNING | MB_TOPMOST);
        }
    }

    // -------------------------------------------------------------------------
    // AUMID -> action mapping (matches ShareAction.cs)
    // -------------------------------------------------------------------------
    std::string ResolveActionFromAumid()
    {
        std::wstring aumid;
        LONG err = 0;
        if (!ReadPackageIdentity(::GetCurrentApplicationUserModelId, aumid, err))
            return "hub";

        auto bang = aumid.find_last_of(L'!');
        std::wstring appId = (bang == std::wstring::npos) ? aumid : aumid.substr(bang + 1);

        struct Entry { wchar_t const* id; char const* action; };
        constexpr Entry kMap[] = {
            { L"Share.Hub", "hub" },
            { L"Share.Codex", "codex" },
            { L"Share.Claude", "claude" },
            { L"Share.Doubao", "doubao" },
            { L"Share.Qwen", "qwen" },
            { L"Share.WorkBuddy", "workBuddy" },
            { L"Share.WeSight", "weSight" },
            { L"Share.DeepSeekHarness", "deepSeekHarness" },
            { L"Share.Folder", "folder" },
            { L"Share.Collection", "collect" },
            { L"Share.Obsidian", "obsidian" },
            { L"Share.Clipboard", "clipboard" },
            { L"Share.Custom", "custom" },
        };
        for (auto const& e : kMap)
        {
            if (appId == e.id) return e.action;
        }
        return "hub";
    }

    // -------------------------------------------------------------------------
    // Named-pipe client (overlapped, with immediate foreground grant)
    // -------------------------------------------------------------------------
    bool PipeIo(HANDLE pipe, bool write, void* buf, DWORD size, DWORD timeoutMs, DWORD& transferred)
    {
        transferred = 0;
        HANDLE ev = ::CreateEventW(nullptr, TRUE, FALSE, nullptr);
        if (!ev) return false;
        OVERLAPPED ov{};
        ov.hEvent = ev;
        BOOL started = write
            ? ::WriteFile(pipe, buf, size, nullptr, &ov)
            : ::ReadFile(pipe, buf, size, nullptr, &ov);
        if (!started && ::GetLastError() != ERROR_IO_PENDING)
        {
            ::CloseHandle(ev);
            return false;
        }
        if (::WaitForSingleObject(ev, timeoutMs) != WAIT_OBJECT_0)
        {
            ::CancelIoEx(pipe, &ov);
            ::GetOverlappedResult(pipe, &ov, &transferred, TRUE);
            ::CloseHandle(ev);
            return false;
        }
        BOOL ok = ::GetOverlappedResult(pipe, &ov, &transferred, FALSE);
        ::CloseHandle(ev);
        return ok && transferred > 0;
    }

    HANDLE TryOpenPipeOnce(DWORD& lastErr)
    {
        HANDLE h = ::CreateFileW(
            kPipePath,
            GENERIC_READ | GENERIC_WRITE,
            0,
            nullptr,
            OPEN_EXISTING,
            FILE_FLAG_OVERLAPPED,
            nullptr);
        lastErr = (h == INVALID_HANDLE_VALUE) ? ::GetLastError() : ERROR_SUCCESS;
        return h;
    }

    HANDLE ConnectOrLaunchPipe(std::wstring& outError)
    {
        DWORD err = ERROR_SUCCESS;
        HANDLE h = TryOpenPipeOnce(err);
        if (h != INVALID_HANDLE_VALUE)
            return h;

        if (err == ERROR_ACCESS_DENIED)
        {
            outError = L"连接微信流主程序管道被拒绝（可能存在管理员权限隔离）。";
            return INVALID_HANDLE_VALUE;
        }

        bool launched = false;
        if (err == ERROR_FILE_NOT_FOUND)
        {
            launched = LaunchMainApp(L"--background", true);
            if (!launched)
            {
                outError = L"未找到微信流主程序（WeChatBridge.Windows.exe），请重新安装微信流。";
                return INVALID_HANDLE_VALUE;
            }
        }

        // Poll finely (20 ms step) up to ~10 seconds waiting for the main app pipe.
        ULONGLONG const deadline = ::GetTickCount64() + 10000;
        while (::GetTickCount64() < deadline)
        {
            if (err == ERROR_PIPE_BUSY)
            {
                ::WaitNamedPipeW(kPipePath, 100);
            }
            else
            {
                ::Sleep(20);
            }

            h = TryOpenPipeOnce(err);
            if (h != INVALID_HANDLE_VALUE)
                return h;

            if (err == ERROR_ACCESS_DENIED)
            {
                outError = L"连接微信流主程序管道被拒绝（可能存在管理员权限隔离）。";
                return INVALID_HANDLE_VALUE;
            }
            if (err == ERROR_FILE_NOT_FOUND && !launched)
            {
                launched = LaunchMainApp(L"--background", true);
                if (!launched)
                {
                    outError = L"未找到微信流主程序（WeChatBridge.Windows.exe），请重新安装微信流。";
                    return INVALID_HANDLE_VALUE;
                }
            }
        }

        outError = L"等待微信流主程序就绪超时，请手动打开微信流后重试。";
        return INVALID_HANDLE_VALUE;
    }

    // -------------------------------------------------------------------------
    // Share payload extraction & forwarding
    // -------------------------------------------------------------------------
    struct SharedItem
    {
        std::wstring path;
        std::wstring name;
        std::wstring contentType;
    };

    void SafeReportStarted(winrt::Windows::ApplicationModel::DataTransfer::ShareTarget::ShareOperation const& op)
    {
        try { op.ReportStarted(); } catch (...) {}
    }

    void SafeReportDataRetrieved(winrt::Windows::ApplicationModel::DataTransfer::ShareTarget::ShareOperation const& op)
    {
        try { op.ReportDataRetrieved(); } catch (...) {}
    }

    void SafeReportCompleted(winrt::Windows::ApplicationModel::DataTransfer::ShareTarget::ShareOperation const& op)
    {
        try { op.ReportCompleted(); } catch (...) {}
    }

    void SafeReportError(winrt::Windows::ApplicationModel::DataTransfer::ShareTarget::ShareOperation const& op, std::wstring const& msg)
    {
        try { op.ReportError(msg.empty() ? L"分享处理失败。" : msg); } catch (...) {}
    }

    std::wstring DescribeUnsupportedFormats(winrt::Windows::ApplicationModel::DataTransfer::DataPackageView const& data)
    {
        try
        {
            auto formats = data.AvailableFormats();
            std::wstring list;
            int count = 0;
            for (auto const& f : formats)
            {
                std::wstring fs(f.c_str());
                if (IsWhitespaceOnly(fs)) continue;
                if (!list.empty()) list += L"、";
                list += fs;
                if (++count >= 4) break;
            }
            if (!list.empty())
                return L"当前转发内容不包含文件（收到格式：" + list + L"），请在微信中使用「合并转发」生成聊天记录后再转发给微信流。";
        }
        catch (...) {}
        return L"当前转发内容不包含文件，请在微信中使用「合并转发」生成聊天记录后再转发给微信流。";
    }

    int HandleShareActivation(PerfTracer& perf)
    {
        using namespace winrt::Windows::ApplicationModel;
        using namespace winrt::Windows::ApplicationModel::Activation;
        using namespace winrt::Windows::ApplicationModel::DataTransfer;
        using namespace winrt::Windows::ApplicationModel::DataTransfer::ShareTarget;
        using namespace winrt::Windows::Storage;

        IActivatedEventArgs activated{ nullptr };
        try
        {
            activated = AppInstance::GetActivatedEventArgs();
        }
        catch (winrt::hresult_error const& e)
        {
            g_log.Write(L"读取激活参数失败：" + std::wstring(e.message().c_str()));
            g_log.Flush();
            return 0;
        }
        catch (...)
        {
            g_log.Write(L"读取激活参数失败（未知异常）。");
            g_log.Flush();
            return 0;
        }

        if (!activated || activated.Kind() != ActivationKind::ShareTarget)
        {
            g_log.Write(L"无 ShareTarget 激活负载，直接退出。");
            g_log.Flush();
            return 0;
        }

        auto shareArgs = activated.try_as<IShareTargetActivatedEventArgs>();
        if (!shareArgs)
        {
            ReportShareFailure("hub", L"Share Target 激活参数类型不匹配。");
            return 1;
        }

        ShareOperation shareOp = shareArgs.ShareOperation();
        SafeReportStarted(shareOp);

        std::string action = ResolveActionFromAumid();

        std::vector<SharedItem> items;
        std::optional<std::wstring> text;
        std::optional<std::wstring> uri;

        try
        {
            auto data = shareOp.Data();
            if (data.Contains(StandardDataFormats::StorageItems()))
            {
                auto storageItems = data.GetStorageItemsAsync().get();
                if (storageItems.Size() == 0)
                {
                    std::wstring msg = L"微信未提供可读取的转发文件，请重新选择聊天记录后转发。";
                    ReportShareFailure(action, msg);
                    SafeReportError(shareOp, msg);
                    return 1;
                }

                for (uint32_t i = 0; i < storageItems.Size(); ++i)
                {
                    auto file = storageItems.GetAt(i).try_as<StorageFile>();
                    if (!file)
                    {
                        std::wstring msg = L"转发内容包含非文件项，请使用微信「合并转发」生成聊天记录压缩包后再转发。";
                        ReportShareFailure(action, msg);
                        SafeReportError(shareOp, msg);
                        return 1;
                    }
                    std::wstring path(file.Path().c_str());
                    std::wstring name(file.Name().c_str());
                    std::wstring contentType(file.ContentType().c_str());
                    if (IsWhitespaceOnly(path))
                    {
                        std::wstring msg = L"无法读取转发文件路径：" + name;
                        ReportShareFailure(action, msg);
                        SafeReportError(shareOp, msg);
                        return 1;
                    }
                    items.push_back({ std::move(path), std::move(name), std::move(contentType) });
                }
            }
            else
            {
                if (data.Contains(StandardDataFormats::Text()))
                {
                    try
                    {
                        std::wstring t(data.GetTextAsync().get().c_str());
                        if (!IsWhitespaceOnly(t)) text = std::move(t);
                    }
                    catch (...) {}
                }
                if (data.Contains(StandardDataFormats::WebLink()))
                {
                    try
                    {
                        auto link = data.GetWebLinkAsync().get();
                        if (link)
                        {
                            std::wstring u(link.AbsoluteUri().c_str());
                            if (!IsWhitespaceOnly(u)) uri = std::move(u);
                        }
                    }
                    catch (...) {}
                }
                else if (data.Contains(StandardDataFormats::ApplicationLink()))
                {
                    try
                    {
                        auto link = data.GetApplicationLinkAsync().get();
                        if (link)
                        {
                            std::wstring u(link.AbsoluteUri().c_str());
                            if (!IsWhitespaceOnly(u)) uri = std::move(u);
                        }
                    }
                    catch (...) {}
                }

                if (!text.has_value() && !uri.has_value())
                {
                    std::wstring msg = DescribeUnsupportedFormats(data);
                    ReportShareFailure(action, msg);
                    SafeReportError(shareOp, msg);
                    return 1;
                }
            }
        }
        catch (winrt::hresult_error const& e)
        {
            std::wstring msg = L"读取微信转发内容失败：" + std::wstring(e.message().c_str());
            ReportShareFailure(action, msg);
            SafeReportError(shareOp, msg);
            return 1;
        }
        catch (...)
        {
            std::wstring msg = L"读取微信转发内容失败（未知异常）。";
            ReportShareFailure(action, msg);
            SafeReportError(shareOp, msg);
            return 1;
        }

        SafeReportDataRetrieved(shareOp);
        perf.Mark("stub.items");

        // Build single-line UTF-8 JSON payload
        std::string payload = "{\"items\":[";
        for (size_t i = 0; i < items.size(); ++i)
        {
            if (i > 0) payload += ",";
            payload += "{\"path\":" + JsonEscape(items[i].path)
                + ",\"name\":" + JsonEscape(items[i].name)
                + ",\"contentType\":" + JsonEscape(items[i].contentType) + "}";
        }
        payload += "],\"abort\":null,\"action\":" + JsonEscapeUtf8(action)
            + ",\"text\":" + (text.has_value() ? JsonEscape(*text) : "null")
            + ",\"uri\":" + (uri.has_value() ? JsonEscape(*uri) : "null") + "}\n";

        std::wstring pipeErr;
        HANDLE pipe = ConnectOrLaunchPipe(pipeErr);
        if (pipe == INVALID_HANDLE_VALUE)
        {
            ReportShareFailure(action, pipeErr);
            SafeReportError(shareOp, pipeErr);
            return 1;
        }

        // Grant foreground activation right to the main app process so EntryPickerWindow takes focus.
        ULONG mainPid = 0;
        if (::GetNamedPipeServerProcessId(pipe, &mainPid) && mainPid != 0)
        {
            ::AllowSetForegroundWindow(mainPid);
        }

        DWORD written = 0;
        bool writeOk = PipeIo(pipe, true, payload.data(), static_cast<DWORD>(payload.size()), 10000, written)
            && written == payload.size();
        if (!writeOk)
        {
            ::CloseHandle(pipe);
            std::wstring msg = L"向微信流主程序发送分享数据失败，请重试。";
            ReportShareFailure(action, msg);
            SafeReportError(shareOp, msg);
            return 1;
        }
        perf.Mark("stub.pipe_sent");

        // Read single-line immediate ack: {"ok":true}\n
        std::string reply;
        ULONGLONG const deadline = ::GetTickCount64() + 15000;
        char chunk[512];
        bool timedOut = false;
        bool receivedLine = false;
        for (;;)
        {
            ULONGLONG now = ::GetTickCount64();
            if (now >= deadline)
            {
                timedOut = true;
                break;
            }
            DWORD left = static_cast<DWORD>(deadline - now);
            DWORD got = 0;
            if (!PipeIo(pipe, false, chunk, sizeof(chunk), left, got))
            {
                if (::GetTickCount64() >= deadline) timedOut = true;
                break;
            }
            reply.append(chunk, got);
            if (auto nl = reply.find('\n'); nl != std::string::npos)
            {
                reply.resize(nl);
                receivedLine = true;
                break;
            }
        }
        ::CloseHandle(pipe);
        perf.Mark("stub.pipe_done");

        bool ok = receivedLine && reply.find("\"ok\":true") != std::string::npos;
        if (ok)
        {
            SafeReportCompleted(shareOp);
            g_log.Write(L"原生转发完成：items=" + std::to_wstring(items.size()) + L" action=" + Utf8ToWide(action));
            g_log.Flush();
            return 0;
        }

        if (receivedLine && reply.find("\"ok\":false") != std::string::npos)
        {
            // Main app already persisted ShareFailure and notified the UI; avoid duplicate failure records.
            std::wstring reason = ExtractJsonStringField(reply, "error");
            if (reason.empty())
                reason = L"微信流主程序未确认本次转发。";
            g_log.Write(L"主程序返回失败：" + reason);
            g_log.Flush();
            SafeReportError(shareOp, reason);
            return 1;
        }

        std::wstring reason = timedOut
            ? L"等待微信流主程序确认超时，请检查微信流状态后重试。"
            : L"微信流主程序连接异常中断，请重试。";
        ReportShareFailure(action, reason);
        SafeReportError(shareOp, reason);
        return 1;
    }
}

int WINAPI wWinMain(HINSTANCE, HINSTANCE, PWSTR, int)
{
    int argc = 0;
    LPWSTR* argv = ::CommandLineToArgvW(::GetCommandLineW(), &argc);
    bool isRegCheck = false;
    bool isPickerPreview = false;
    if (argv)
    {
        for (int i = 1; i < argc; ++i)
        {
            if (std::wcscmp(argv[i], L"--registration-check") == 0)
                isRegCheck = true;
            else if (std::wcscmp(argv[i], L"--picker-preview") == 0)
                isPickerPreview = true;
        }
        ::LocalFree(argv);
    }

    if (isRegCheck)
    {
        return RunRegistrationCheck();
    }

    PerfTracer perf;
    perf.Mark("stub.main");

    if (isPickerPreview)
    {
        if (!LaunchMainApp(L"--picker-preview", false))
        {
            g_log.Write(L"--picker-preview 找不到主程序 WeChatBridge.Windows.exe。");
            g_log.Flush();
            return 1;
        }
        g_log.Flush();
        return 0;
    }

    g_log.Hold();
    winrt::init_apartment(winrt::apartment_type::single_threaded);
    int code = HandleShareActivation(perf);
    g_log.Flush();
    return code;
}
