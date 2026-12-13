// WeiLaunch.cpp - IFEO Debugger wrapper: start real exe under DEBUG_ONLY_THIS_PROCESS
// (which bypasses IFEO recursion), lie PEB build to 26100 when OS lacks native API, detach, resume.
#include <windows.h>
#include <stdio.h>
#include <string.h>

typedef struct _PBI {
    NTSTATUS  ExitStatus;
    PVOID     PebBaseAddress;
    ULONG_PTR AffinityMask;
    LONG      BasePriority;
    ULONG_PTR UniqueProcessId;
    ULONG_PTR InheritedFromUniqueProcessId;
} PBI;
typedef NTSTATUS (NTAPI *tNtQIP)(HANDLE, ULONG, PVOID, ULONG, PULONG);
typedef NTSTATUS (NTAPI *tRtlGetVersion)(PRTL_OSVERSIONINFOW);

static void LogA(const char* fmt, ...) {
    char msg[512];
    va_list ap; va_start(ap, fmt);
    _vsnprintf_s(msg, sizeof(msg), _TRUNCATE, fmt, ap);
    va_end(ap);

    SYSTEMTIME st = {};
    GetLocalTime(&st);
    char buf[560];
    _snprintf_s(buf, sizeof(buf), _TRUNCATE, "[%02u:%02u:%02u] %s",
                st.wHour, st.wMinute, st.wSecond, msg);

    // WCB_TTSHIM_DIR overrides the work dir; fall back to %TEMP% when neither
    // location can be opened (e.g. no C: drive / dir deleted by cleanup).
    // Use wide APIs so non-ASCII user profile / custom paths always work.
    wchar_t path[MAX_PATH * 2] = {};
    DWORD envLen = GetEnvironmentVariableW(L"WCB_TTSHIM_DIR", path, (DWORD)_countof(path) - 32);
    if (envLen == 0 || envLen >= _countof(path) - 32) {
        wcscpy_s(path, L"C:\\TTShim");
    }
    wcscat_s(path, L"\\weilaunch.log");
    HANDLE h = CreateFileW(path, GENERIC_READ | GENERIC_WRITE,
                           FILE_SHARE_READ | FILE_SHARE_WRITE, NULL, OPEN_ALWAYS,
                           FILE_ATTRIBUTE_NORMAL, NULL);
    if (h == INVALID_HANDLE_VALUE) {
        DWORD tlen = GetTempPathW((DWORD)_countof(path) - 32, path);
        if (tlen > 0 && tlen < _countof(path) - 32) {
            wcscat_s(path, L"weilaunch.log");
            h = CreateFileW(path, GENERIC_READ | GENERIC_WRITE,
                            FILE_SHARE_READ | FILE_SHARE_WRITE, NULL, OPEN_ALWAYS,
                            FILE_ATTRIBUTE_NORMAL, NULL);
        }
    }
    if (h != INVALID_HANDLE_VALUE) {
        // Bound the log: WeiLaunch runs on every hooked process launch for the
        // lifetime of the install.
        LARGE_INTEGER size;
        if (GetFileSizeEx(h, &size) && size.QuadPart > 512 * 1024) {
            SetFilePointer(h, 0, NULL, FILE_BEGIN);
            SetEndOfFile(h);
            DWORD t; WriteFile(h, "-- log truncated --\r\n", 21, &t, NULL);
        }
        SetFilePointer(h, 0, NULL, FILE_END);
        DWORD w; WriteFile(h, buf, (DWORD)strlen(buf), &w, NULL);
        WriteFile(h, "\r\n", 2, &w, NULL);
        CloseHandle(h);
    }
}

// Return pointer inside fullCmdLine right after argv[0] (WeiLaunch.exe itself)
// and any separating whitespace. Forwarding the exact original tail preserves
// nested quotes, trailing backslashes (e.g. D:\dir\), and verbatim flags.
static LPCWSTR SkipFirstArgument(LPCWSTR p) {
    if (!p) return L"";
    while (*p == L' ' || *p == L'\t') p++;
    if (*p == L'"') {
        p++;
        while (*p && *p != L'"') p++;
        if (*p == L'"') p++;
    } else {
        while (*p && *p != L' ' && *p != L'\t') p++;
    }
    while (*p == L' ' || *p == L'\t') p++;
    return p;
}

static bool SystemHasNativeTransferTargetsDll() {
    wchar_t sysDir[MAX_PATH] = {};
    UINT len = GetSystemDirectoryW(sysDir, MAX_PATH);
    if (len == 0 || len >= MAX_PATH - 32) return false;
    wcscat_s(sysDir, L"\\TransferTargets.dll");
    DWORD attr = GetFileAttributesW(sysDir);
    return attr != INVALID_FILE_ATTRIBUTES && !(attr & FILE_ATTRIBUTE_DIRECTORY);
}

int WINAPI wWinMain(HINSTANCE, HINSTANCE, PWSTR, int) {
    LPCWSTR fullCmd = GetCommandLineW();
    int argc = 0;
    LPWSTR* argv = CommandLineToArgvW(fullCmd, &argc);
    if (!argv || argc < 2) {
        if (argv) LocalFree(argv);
        return 1;
    }

    // Preserve the verbatim command line passed by Windows IFEO after our own exe path.
    LPCWSTR rest = SkipFirstArgument(fullCmd);
    wchar_t cmd[32768] = {};
    if (rest && *rest) {
        wcsncpy_s(cmd, rest, _TRUNCATE);
    } else {
        _snwprintf_s(cmd, _countof(cmd), _TRUNCATE, L"\"%s\"", argv[1]);
    }

    STARTUPINFOW si = { sizeof(si) };
    PROCESS_INFORMATION pi = {};
    // DEBUG_ONLY_THIS_PROCESS: child starts under our debug context so the
    // IFEO Debugger value is NOT re-applied (no recursion). Detach before resume.
    DWORD flags = CREATE_SUSPENDED | DEBUG_ONLY_THIS_PROCESS;
    if (!CreateProcessW(argv[1], cmd, NULL, NULL, FALSE, flags, NULL, NULL, &si, &pi)) {
        LogA("create failed err=%lu app=%ls", GetLastError(), argv[1]);
        if (!CreateProcessW(argv[1], cmd, NULL, NULL, FALSE, 0, NULL, NULL, &si, &pi)) {
            LogA("fallback create also failed err=%lu", GetLastError());
            LocalFree(argv);
            return 2;
        }
        CloseHandle(pi.hThread);
        CloseHandle(pi.hProcess);
        LocalFree(argv);
        return 0;
    }

    // Never kill the target process if WeiLaunch exits abnormally.
    DebugSetProcessKillOnExit(FALSE);
    LogA("created pid=%lu app=%ls", pi.dwProcessId, argv[1]);

    // Only spoof PEB build when real OS build < 26100. On 26100.<7015 without
    // TransferTargets.dll the real build is already 26100, so PEB build needs
    // no rewrite; on >=26100 with native TransferTargets.dll we passthrough.
    RTL_OSVERSIONINFOW vi = { sizeof(vi) };
    auto RtlVer = (tRtlGetVersion)GetProcAddress(GetModuleHandleW(L"ntdll.dll"), "RtlGetVersion");
    bool verOk = RtlVer && RtlVer(&vi) == 0;
    bool hasNativeDll = SystemHasNativeTransferTargetsDll();
    bool patch = verOk && vi.dwBuildNumber < 26100;
    if (!patch) {
        LogA("passthrough: real build=%lu nativeDll=%d (no peb patch)",
             verOk ? vi.dwBuildNumber : 0UL, hasNativeDll ? 1 : 0);
    }
    auto NtQIP = (tNtQIP)GetProcAddress(GetModuleHandleW(L"ntdll.dll"), "NtQueryInformationProcess");
    PBI pbi = {};
    NTSTATUS nst = patch ? (NtQIP ? NtQIP(pi.hProcess, 0, &pbi, sizeof(pbi), NULL) : (NTSTATUS)-1) : (NTSTATUS)-1;
    if (nst == 0 && pbi.PebBaseAddress) {
        // PEB x64:
        //   0x118 ULONG  OSMajorVersion
        //   0x11C ULONG  OSMinorVersion
        //   0x120 USHORT OSBuildNumber (2 bytes; 0x122 is USHORT OSCSDVersion)
        ULONG major = 10, minor = 0;
        USHORT build = 26100;
        SIZE_T w1 = 0, w2 = 0, w3 = 0;
        BOOL ok1 = WriteProcessMemory(pi.hProcess, (BYTE*)pbi.PebBaseAddress + 0x118, &major, sizeof(major), &w1);
        BOOL ok2 = WriteProcessMemory(pi.hProcess, (BYTE*)pbi.PebBaseAddress + 0x11c, &minor, sizeof(minor), &w2);
        BOOL ok3 = WriteProcessMemory(pi.hProcess, (BYTE*)pbi.PebBaseAddress + 0x120, &build, sizeof(build), &w3);
        if (ok1 && ok2 && ok3) {
            LogA("peb %p patched build=26100 (real=%lu)", pbi.PebBaseAddress, vi.dwBuildNumber);
        } else {
            LogA("peb write partial failure err=%lu (%d/%d/%d)", GetLastError(), ok1, ok2, ok3);
        }
    } else if (patch) {
        LogA("NtQueryInformationProcess failed st=0x%lx", (ULONG)nst);
    }
    DebugActiveProcessStop(pi.dwProcessId);
    ResumeThread(pi.hThread);
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
    LocalFree(argv);
    return 0;
}
