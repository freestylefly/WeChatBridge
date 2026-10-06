// WeiLaunch.cpp - IFEO Debugger wrapper: start real exe under DEBUG_ONLY_THIS_PROCESS
// (which bypasses IFEO recursion), lie PEB build to 26100, detach, resume.
#include <windows.h>
#include <stdio.h>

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
    char buf[512];
    va_list ap; va_start(ap, fmt);
    _vsnprintf(buf, sizeof(buf)-1, fmt, ap);
    va_end(ap);
    // WCB_TTSHIM_DIR overrides the work dir; fall back to %TEMP% when neither
    // location can be opened (e.g. no C: drive / dir deleted by cleanup).
    char path[MAX_PATH];
    const char* dir = getenv("WCB_TTSHIM_DIR");
    if (!dir || !*dir) dir = "C:\\TTShim";
    _snprintf(path, sizeof(path), "%s\\weilaunch.log", dir);
    HANDLE h = CreateFileA(path, GENERIC_READ | GENERIC_WRITE,
                           FILE_SHARE_READ|FILE_SHARE_WRITE, NULL, OPEN_ALWAYS,
                           FILE_ATTRIBUTE_NORMAL, NULL);
    if (h == INVALID_HANDLE_VALUE) {
        GetTempPathA(sizeof(path), path);
        strcat_s(path, "weilaunch.log");
        h = CreateFileA(path, GENERIC_READ | GENERIC_WRITE,
                        FILE_SHARE_READ|FILE_SHARE_WRITE, NULL, OPEN_ALWAYS,
                        FILE_ATTRIBUTE_NORMAL, NULL);
    }
    if (h != INVALID_HANDLE_VALUE) {
        // Bound the log: WeiLaunch runs on every hooked process launch for the
        // lifetime of the install.
        LARGE_INTEGER size;
        if (GetFileSizeEx(h, &size) && size.QuadPart > 512 * 1024) {
            SetFilePointer(h, 0, NULL, FILE_BEGIN);
            SetEndOfFile(h);
            DWORD t; WriteFile(h, "-- log truncated --\r\n", 20, &t, NULL);
        }
        SetFilePointer(h, 0, NULL, FILE_END);
        DWORD w; WriteFile(h, buf, (DWORD)strlen(buf), &w, NULL);
        WriteFile(h, "\r\n", 2, &w, NULL);
        CloseHandle(h);
    }
}

int WINAPI wWinMain(HINSTANCE, HINSTANCE, PWSTR, int) {
    int argc = 0;
    LPWSTR* argv = CommandLineToArgvW(GetCommandLineW(), &argc);
    if (!argv || argc < 2) return 1;
    wchar_t cmd[32768] = L"";
    size_t off = 0;
    for (int i = 1; i < argc && off < sizeof(cmd)/2 - 260; i++) {
        off += _snwprintf(cmd + off, 32768 - off, L"\"%s\" ", argv[i]);
    }
    STARTUPINFOW si = { sizeof(si) };
    PROCESS_INFORMATION pi = {};
    // DEBUG_ONLY_THIS_PROCESS: child starts under our debug context so the
    // IFEO Debugger value is NOT re-applied (no recursion). Detach before resume.
    DWORD flags = CREATE_SUSPENDED | DEBUG_ONLY_THIS_PROCESS;
    if (!CreateProcessW(argv[1], cmd, NULL, NULL, FALSE, flags, NULL, NULL, &si, &pi)) {
        LogA("create failed err=%lu cmd=%ls", GetLastError(), cmd);
        if (!CreateProcessW(argv[1], cmd, NULL, NULL, FALSE, 0, NULL, NULL, &si, &pi)) {
            LogA("fallback create also failed err=%lu", GetLastError());
            return 2;
        }
        return 0;
    }
    LogA("created pid=%lu cmd=%ls", pi.dwProcessId, cmd);
    // Only lie when the real OS is actually older than 26100. If IFEO survives
    // an OS upgrade (user forgot to uninstall), we degrade to a plain launch —
    // patching the PEB of a genuine 26100+ system would shadow real behaviour
    // for no gain. Failing the version query also means no patch: never lie
    // when unsure.
    RTL_OSVERSIONINFOW vi = { sizeof(vi) };
    auto RtlVer = (tRtlGetVersion)GetProcAddress(GetModuleHandleW(L"ntdll.dll"), "RtlGetVersion");
    bool patch = RtlVer && RtlVer(&vi) == 0 && vi.dwBuildNumber < 26100;
    if (!patch) {
        LogA("passthrough: real build=%lu (no peb patch)", vi.dwBuildNumber);
    }
    auto NtQIP = (tNtQIP)GetProcAddress(GetModuleHandleW(L"ntdll.dll"), "NtQueryInformationProcess");
    PBI pbi = {};
    NTSTATUS nst = patch ? (NtQIP ? NtQIP(pi.hProcess, 0, &pbi, sizeof(pbi), NULL) : (NTSTATUS)-1) : (NTSTATUS)-1;
    if (nst == 0 && pbi.PebBaseAddress) {
        // PEB x64: OSMajorVersion=0x118 OSMinorVersion=0x11C OSBuildNumber=0x120
        ULONG build = 26100, major = 10, minor = 0;
        SIZE_T w = 0;
        WriteProcessMemory(pi.hProcess, (BYTE*)pbi.PebBaseAddress + 0x120, &build, 4, &w);
        WriteProcessMemory(pi.hProcess, (BYTE*)pbi.PebBaseAddress + 0x118, &major, 4, &w);
        WriteProcessMemory(pi.hProcess, (BYTE*)pbi.PebBaseAddress + 0x11c, &minor, 4, &w);
        LogA("peb %p patched build=26100", pbi.PebBaseAddress);
    } else if (patch) {
        LogA("NtQueryInformationProcess failed st=0x%lx", (ULONG)nst);
    }
    DebugActiveProcessStop(pi.dwProcessId);
    ResumeThread(pi.hThread);
    CloseHandle(pi.hThread); CloseHandle(pi.hProcess);
    LocalFree(argv);
    return 0;
}
