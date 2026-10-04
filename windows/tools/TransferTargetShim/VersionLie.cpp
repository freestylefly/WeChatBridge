// VersionLie.cpp - IFEO VerifierDlls hook: patch Weixin.dll IAT GetVersionExW -> report build 26100
#include <windows.h>
#include <stdio.h>

static void LogA(const char* fmt, ...) {
    char buf[1024];
    va_list ap; va_start(ap, fmt);
    _vsnprintf(buf, sizeof(buf)-1, fmt, ap);
    va_end(ap);
    HANDLE h = CreateFileA("C:\\TTShim\\verlie.log", FILE_APPEND_DATA, FILE_SHARE_READ|FILE_SHARE_WRITE,
                           NULL, OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);
    if (h != INVALID_HANDLE_VALUE) {
        DWORD w; char line[1200];
        int n = _snprintf(line, sizeof(line)-1, "[%lu] %s\r\n", GetCurrentProcessId(), buf);
        WriteFile(h, line, n, &w, NULL);
        SetFilePointer(h, 0, NULL, FILE_END);
        CloseHandle(h);
    }
}

static BOOL WINAPI FakeGetVersionExW(LPOSVERSIONINFOEXW v) {
    DWORD sz = v->dwOSVersionInfoSize;
    ZeroMemory(v, sz > sizeof(OSVERSIONINFOEXW) ? sizeof(OSVERSIONINFOEXW) : sz);
    v->dwOSVersionInfoSize = sz;
    v->dwMajorVersion = 10;
    v->dwMinorVersion = 0;
    v->dwBuildNumber  = 26100;
    v->dwPlatformId   = VER_PLATFORM_WIN32_NT;
    v->wServicePackMajor = 0;
    v->wServicePackMinor = 0;
    v->wSuiteMask = 0x100;
    v->wProductType = VER_NT_WORKSTATION;
    LogA("FakeGetVersionExW called -> build 26100");
    return TRUE;
}

static void PatchIat(HMODULE mod) {
    auto dos = (PIMAGE_DOS_HEADER)mod;
    if (dos->e_magic != IMAGE_DOS_SIGNATURE) return;
    auto nt = (PIMAGE_NT_HEADERS64)((BYTE*)mod + dos->e_lfanew);
    auto dir = &nt->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_IMPORT];
    if (!dir->VirtualAddress) return;
    auto desc = (PIMAGE_IMPORT_DESCRIPTOR)((BYTE*)mod + dir->VirtualAddress);
    for (; desc->Name; desc++) {
        const char* dll = (const char*)((BYTE*)mod + desc->Name);
        if (_stricmp(dll, "KERNEL32.dll") != 0 && _stricmp(dll, "KERNELBASE.dll") != 0) continue;
        auto orig = (PIMAGE_THUNK_DATA)((BYTE*)mod + (desc->OriginalFirstThunk ? desc->OriginalFirstThunk : desc->FirstThunk));
        auto iat  = (PIMAGE_THUNK_DATA)((BYTE*)mod + desc->FirstThunk);
        for (; orig->u1.AddressOfData; orig++, iat++) {
            if (orig->u1.Ordinal & IMAGE_ORDINAL_FLAG64) continue;
            auto hn = (PIMAGE_IMPORT_BY_NAME)((BYTE*)mod + orig->u1.AddressOfData);
            if (strcmp(hn->Name, "GetVersionExW") == 0 || strcmp(hn->Name, "GetVersionExA") == 0) {
                DWORD old;
                VirtualProtect(&iat->u1.Function, sizeof(void*), PAGE_READWRITE, &old);
                LogA("patch IAT %s!%s slot=%p old=%p", dll, hn->Name, iat, (void*)iat->u1.Function);
                iat->u1.Function = (ULONG64)(void*)&FakeGetVersionExW;
                VirtualProtect(&iat->u1.Function, sizeof(void*), old, &old);
            }
        }
    }
}

static DWORD WINAPI Worker(LPVOID) {
    LogA("verlie loaded, waiting for Weixin.dll");
    for (int i = 0; i < 600; i++) {
        HMODULE m = GetModuleHandleW(L"Weixin.dll");
        if (m) {
            PatchIat(m);
            LogA("Weixin.dll IAT patched");
            return 0;
        }
        Sleep(500);
    }
    LogA("Weixin.dll never appeared, giving up");
    return 0;
}

BOOL APIENTRY DllMain(HMODULE h, DWORD reason, LPVOID) {
    if (reason == DLL_PROCESS_ATTACH) {
        DisableThreadLibraryCalls(h);
        CreateThread(NULL, 0, Worker, NULL, 0, NULL);
    }
    return TRUE;
}
