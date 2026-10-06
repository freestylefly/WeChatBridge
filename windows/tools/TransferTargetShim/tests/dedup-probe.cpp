// Dedup probe for the TransferTargetShim compat layer (22631).
// Builds a DataPackage of N same-named files, enumerates share targets through
// the shim's TransferTargetWatcher, invokes TransferToAsync on the WeChatBridge
// target, then prints the Inbox\Ready batch contents so the (2)/(3)/... rename
// convergence can be checked.
//
// Build (from a VS dev prompt, or after env.cmd):
//   cl /nologo /std:c++latest /EHsc /MT /O2 /DNDEBUG /DUNICODE /D_UNICODE
//      /I <this repo>\windows\tools\TransferTargetShim
//      /I "<Windows Kits>\10\Include\<sdkver>\cppwinrt"
//      dedup-probe.cpp /link windowsapp.lib runtimeobject.lib ole32.lib shell32.lib onecore.lib
// Run on the 22631 target: probe.exe <stageDir> <fileName> <count>
//   e.g. probe.exe C:\CompatTest\DedupSrc probe-photo.jpg 4
#include <windows.h>
#include <winrt/base.h>
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Foundation.Collections.h>
#include <winrt/Windows.Storage.h>
#include <winrt/Windows.UI.h>
#include "winrt/Windows.ApplicationModel.DataTransfer.h"
#include <shlobj.h>
#include <cstdio>
#include <string>
#include <vector>

using namespace winrt;
namespace dt = winrt::Windows::ApplicationModel::DataTransfer;
namespace ws = winrt::Windows::Storage;

static void WriteFileContent(const std::wstring& path, const std::string& bytes)
{
    DWORD n = 0;
    file_handle f{ ::CreateFileW(path.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, 0, nullptr) };
    ::WriteFile(f.get(), bytes.data(), (DWORD)bytes.size(), &n, nullptr);
}

static void ListReadyBatches(const std::wstring& inbox, int maxBatches)
{
    std::wstring ready = inbox + L"\\Ready\\*";
    std::vector<std::wstring> batches;
    WIN32_FIND_DATAW fd{};
    file_handle find{ ::FindFirstFileW(ready.c_str(), &fd) };
    if (find)
    {
        do
        {
            if ((fd.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) && wcscmp(fd.cFileName, L".") && wcscmp(fd.cFileName, L".."))
                batches.push_back(inbox + L"\\Ready\\" + fd.cFileName);
        } while (::FindNextFileW(find.get(), &fd));
    }
    int shown = 0;
    for (auto it = batches.rbegin(); it != batches.rend() && shown < maxBatches; ++it, ++shown)
    {
        wprintf(L"batch %s:\n", it->c_str());
        std::wstring filesDir = *it + L"\\files\\*";
        WIN32_FIND_DATAW fd2{};
        file_handle find2{ ::FindFirstFileW(filesDir.c_str(), &fd2) };
        if (find2)
        {
            do
            {
                if (!(fd2.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY))
                    wprintf(L"  file: %s (%lu bytes)\n", fd2.cFileName, fd2.nFileSizeLow);
            } while (::FindNextFileW(find2.get(), &fd2));
        }
        std::wstring manifest = *it + L"\\manifest.json";
        file_handle mf{ ::CreateFileW(manifest.c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING, 0, nullptr) };
        if (mf)
        {
            char buf[8192]{}; DWORD r = 0;
            ::ReadFile(mf.get(), buf, sizeof(buf) - 1, &r, nullptr);
            printf("  manifest: %s\n", buf);
        }
    }
}

int wmain(int argc, wchar_t** argv)
{
    std::wstring stage = argc > 1 ? argv[1] : L"C:\\CompatTest\\DedupProbe";
    std::wstring name = argc > 2 ? argv[2] : L"probe-photo.jpg";
    int count = argc > 3 ? _wtoi(argv[3]) : 4;
    wprintf(L"stage=%s name=%s count=%d\n", stage.c_str(), name.c_str(), count);

    init_apartment(apartment_type::multi_threaded);

    ::CreateDirectoryW(stage.c_str(), nullptr);
    std::vector<ws::IStorageItem> items;
    for (int i = 0; i < count; i++)
    {
        std::wstring dir = stage + L"\\src" + std::to_wstring(i);
        ::CreateDirectoryW(dir.c_str(), nullptr);
        std::wstring path = dir + L"\\" + name;
        WriteFileContent(path, "probe content " + std::to_string(i));
        items.push_back(ws::StorageFile::GetFileFromPathAsync(path).get());
    }

    dt::DataPackage package;
    package.SetStorageItems(winrt::single_threaded_vector(std::move(items)));
    auto view = package.GetView();
    printf("IsSupported=%d\n", dt::TransferTargetWatcher::IsSupported(view));

    dt::TransferTargetDiscoveryOptions options(view);
    auto watcher = dt::TransferTarget::CreateWatcher(options);

    dt::TransferTarget target{ nullptr };
    winrt::handle evt{ ::CreateEventW(nullptr, TRUE, FALSE, nullptr) };
    watcher.Added([&](dt::TransferTargetWatcher const&, dt::TransferTargetChangedEventArgs const& e)
    {
        auto t = e.Target();
        wprintf(L"added: label='%s' id='%s' enabled=%d\n", t.Label().c_str(), t.Id().c_str(), t.IsEnabled() ? 1 : 0);
        if (wcsstr(t.Id().c_str(), L"WeChatBridge") && !target)
        {
            target = t;
            ::SetEvent(evt.get());
        }
    });
    watcher.EnumerationCompleted([](auto&&, auto&&) { printf("enumeration completed\n"); });
    watcher.Start();
    if (::WaitForSingleObject(evt.get(), 20000) != WAIT_OBJECT_0 || !target)
    {
        watcher.Stop();
        printf("FAIL: no WeChatBridge share target enumerated\n");
        return 2;
    }
    watcher.Stop();
    wprintf(L"chosen: id='%s'\n", target.Id().c_str());

    // T19: TransferToAsync must hand the IAsyncOperation back immediately —
    // the handoff (~90s against a picker-bound keeper) belongs on the pool.
    auto const callStart = ::GetTickCount64();
    auto op = watcher.TransferToAsync(target, winrt::Windows::UI::WindowId{ 0 });
    auto const callMs = ::GetTickCount64() - callStart;
    printf("TransferToAsync returned in %llu ms\n", callMs);
    auto result = op.get();
    printf("result: Succeeded=%d ExtendedError=0x%08lx (handoff %llu ms)\n",
        result.Succeeded() ? 1 : 0, (unsigned long)result.ExtendedError(),
        ::GetTickCount64() - callStart);

    PWSTR local = nullptr;
    if (SUCCEEDED(::SHGetKnownFolderPath(FOLDERID_LocalAppData, 0, nullptr, &local)) && local)
    {
        std::wstring inbox = local; ::CoTaskMemFree(local);
        inbox += L"\\WeChatBridge\\Inbox";
        wprintf(L"inbox=%s\n", inbox.c_str());
        ListReadyBatches(inbox, 2);
    }
    return result.Succeeded() ? 0 : 1;
}
