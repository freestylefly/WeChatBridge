#include "pch.h"
#include "TransferTarget.h"
#include "TransferTargetWatcher.h"
#include "TransferTargetChangedEventArgs.h"
#include "TransferTargetDiscoveryOptions.h"
#include "TransferTargetInvokeResult.h"
#include "Discovery.h"
#include "InboxHandoff.h"
#include <shobjidl.h>
#include <cstdarg>

namespace winrt::Windows::ApplicationModel::DataTransfer::implementation
{
    static constexpr GUID CLSID_DataTransferManager = { 0xa5caee9b, 0x8708, 0x49d1, { 0x8d, 0x36, 0x67, 0xd2, 0x5a, 0x8d, 0xa0, 0x0c } };

    TransferTargetWatcher::~TransferTargetWatcher()
    {
        ttshim::TtdLogAlways(L"[pid %lu] watcher dtor", ::GetCurrentProcessId());
        Stop();
        std::lock_guard lock(m_workerLock);
        if (m_worker.joinable())
        {
            // The worker lambda holds a reference on this watcher: when it is
            // the last one, this destructor runs on the worker thread itself
            // and join() on the current thread is undefined behaviour.
            if (m_worker.get_id() == std::this_thread::get_id()) m_worker.detach();
            else m_worker.join();
        }
    }

    Windows::ApplicationModel::DataTransfer::TransferTargetWatcher TransferTarget::CreateWatcher(Windows::ApplicationModel::DataTransfer::TransferTargetDiscoveryOptions const& options)
    {
        ttshim::TtdLogAlways(L"[pid %lu] CreateWatcher: options=%d", ::GetCurrentProcessId(), options ? 1 : 0);
        return winrt::make<implementation::TransferTargetWatcher>(options);
    }

    bool TransferTargetWatcher::IsSupported(Windows::ApplicationModel::DataTransfer::DataPackageView const& dataPackage)
    {
        ttshim::TtdLogAlways(L"[pid %lu] IsSupported called: view=%d", ::GetCurrentProcessId(), dataPackage ? 1 : 0);
        if (!dataPackage) return false;
        try
        {
            using Windows::ApplicationModel::DataTransfer::StandardDataFormats;
            return dataPackage.Contains(StandardDataFormats::StorageItems())
                || dataPackage.Contains(StandardDataFormats::Text())
                || dataPackage.Contains(StandardDataFormats::Bitmap())
                || dataPackage.Contains(StandardDataFormats::Uri());
        }
        catch (...)
        {
            return false;
        }
    }

    void TransferTargetWatcher::Start()
    {
        ttshim::TtdLogAlways(L"[pid %lu] Start called", ::GetCurrentProcessId());
        bool expected = false;
        if (!m_running.compare_exchange_strong(expected, true)) return;
        // A stopped watcher may be started again: reset the flag or the new
        // Run() would exit immediately having emitted nothing.
        m_stopping = false;
        Windows::ApplicationModel::DataTransfer::TransferTargetWatcher self = *this;
        std::lock_guard lock(m_workerLock);
        // A previous run may still be unwinding; assigning to a joinable
        // std::thread is std::terminate.
        if (m_worker.joinable())
        {
            if (m_worker.get_id() == std::this_thread::get_id()) m_worker.detach();
            else m_worker.join();
        }
        m_worker = std::thread([self]()
        {
            winrt::init_apartment(winrt::apartment_type::multi_threaded);
            winrt::get_self<implementation::TransferTargetWatcher>(self)->Run();
        });
    }

    void TransferTargetWatcher::Stop()
    {
        ttshim::TtdLogAlways(L"[pid %lu] Stop called", ::GetCurrentProcessId());
        bool expected = true;
        if (!m_running.compare_exchange_strong(expected, false)) return;
        m_stopping = true;
        m_stopped(*this, nullptr);
    }

    void TransferTargetWatcher::Run()
    {
        ttshim::TtdLogAlways(L"Run entered");
        // The caller gets 50 ms after Start() to attach its handlers before the
        // first emit. Discovery runs inside that window instead of after it.
        auto const startedAt = ::GetTickCount64();
        try
        {
            std::vector<hstring> allowed;
            int32_t maxTargets = 0;
            if (m_options)
            {
                try
                {
                    auto allowedArray = m_options.AllowedTargetAppIds();
                    allowed.assign(allowedArray.begin(), allowedArray.end());
                    maxTargets = m_options.MaxAppTargets();
                }
                catch (...)
                {
                    ttshim::TtdLogAlways(L"[pid %lu] Run: failed reading options", ::GetCurrentProcessId());
                }
            }
            ttshim::TtdLogAlways(L"[pid %lu] Run: maxTargets=%d allowedCount=%u",
                ::GetCurrentProcessId(), maxTargets, (unsigned)allowed.size());
            auto isAllowed = [&](std::wstring const& aumid)
            {
                if (allowed.empty()) return true;
                for (auto const& a : allowed)
                    if (::CompareStringOrdinal(aumid.c_str(), -1, static_cast<wchar_t const*>(a.c_str()), -1, TRUE) == CSTR_EQUAL)
                        return true;
                return false;
            };

            auto candidates = ttshim::DiscoverShareTargetsForZip();
            if (auto elapsed = ::GetTickCount64() - startedAt; elapsed < 50)
                ::Sleep(static_cast<DWORD>(50 - elapsed));
            int32_t emitted = 0;
            for (auto& candidate : candidates)
            {
                if (m_stopping) break;
                if (!isAllowed(candidate.aumid))
                {
                    ttshim::TtdLogAlways(L"[pid %lu] skip(not allowed): '%s'", ::GetCurrentProcessId(), candidate.aumid.c_str());
                    continue;
                }
                if (maxTargets > 0 && emitted >= maxTargets) break;

                auto icon = ttshim::IconReference(candidate.iconPath);
                ttshim::TtdLogAlways(L"[pid %lu] emit[%d]: id='%s' icon=%d",
                    ::GetCurrentProcessId(), emitted, candidate.aumid.c_str(), icon ? 1 : 0);
                auto target = winrt::make<implementation::TransferTarget>(
                    winrt::hstring(candidate.aumid), winrt::hstring(candidate.label), icon, true);
                if (m_stopping) break;
                m_added(*this, winrt::make<implementation::TransferTargetChangedEventArgs>(target));
                emitted++;
            }

            if (!m_stopping)
                m_done(*this, nullptr);
        }
        catch (...)
        {
            if (!m_stopping)
                m_done(*this, nullptr);
        }
    }

    Windows::Foundation::IAsyncOperationWithProgress<Windows::ApplicationModel::DataTransfer::TransferTargetInvokeResult, double>
        TransferTargetWatcher::TransferToAsync(Windows::ApplicationModel::DataTransfer::TransferTarget const& target,
            Windows::UI::WindowId const& parentWindowHandle)
    {
        // Copy every reference parameter out BEFORE the suspend: coroutine
        // frames store reference parameters as references, and the caller's
        // temporaries die the moment TransferToAsync returns the operation.
        std::wstring id = target ? std::wstring(target.Id()) : L"";
        auto const hwndValue = parentWindowHandle.Value;
        ttshim::TtdLogAlways(L"[pid %lu] TransferToAsync entered: id='%s' options=%d",
            ::GetCurrentProcessId(), id.c_str(), m_options ? 1 : 0);

        // Hand the work to the thread pool so WeChat's share sender gets its
        // IAsyncOperation back immediately instead of being frozen for the
        // whole handoff (measured ~90s while the keeper's picker is open).
        // An earlier attempt at real asynchrony crashed in coroutine dispatch
        // (0xc0000005): the frame touched this->m_options after the watcher had
        // been released mid-flight. get_strong() keeps the object alive for
        // the coroutine's duration; the work itself is unchanged.
        auto const lifetime = get_strong();
        co_await winrt::resume_background();

        auto view = m_options ? m_options.DataPackage() : Windows::ApplicationModel::DataTransfer::DataPackageView{ nullptr };

        if (ttshim::LooksLikeWeChatBridge(id))
        {
            std::wstring error;
            HRESULT hr = E_FAIL;
            try
            {
                // Read once: the inbox fallback reuses the same file list.
                auto files = view ? ttshim::ReadSharedFiles(view) : std::vector<ttshim::SharedFile>{};
                hr = ttshim::PipeShareToWeChatBridge(files, id, error);
                if (FAILED(hr))
                {
                    ttshim::TtdLogAlways(L"[pid %lu] pipe handoff failed: '%s' -> inbox fallback",
                        ::GetCurrentProcessId(), error.c_str());
                    error.clear();
                    hr = ttshim::HandoffToWeChatBridge(files, id, error);
                }
            }
            catch (winrt::hresult_error const& e)
            {
                hr = e.code();
                error = e.message().c_str();
            }
            catch (...)
            {
                error = L"handoff threw";
            }
            ttshim::TtdLogAlways(L"[pid %lu] handoff done: hr=0x%08lx err='%s'",
                ::GetCurrentProcessId(), (unsigned long)hr, error.c_str());
            co_return winrt::make<implementation::TransferTargetInvokeResult>(SUCCEEDED(hr), winrt::hresult(hr));
        }
        ttshim::TtdLogAlways(L"[pid %lu] TransferToAsync fallback path", ::GetCurrentProcessId());

        // Fallback for any other target: hand the payload to the legacy share sheet.
        if (!view)
            co_return winrt::make<implementation::TransferTargetInvokeResult>(false, winrt::hresult(E_INVALIDARG));
        try
        {
            auto items = view.GetStorageItemsAsync().get();
            std::vector<Windows::Storage::IStorageItem> files;
            for (auto const& item : items)
            {
                if (auto file = item.try_as<Windows::Storage::StorageFile>())
                    files.push_back(item);
            }
            if (files.empty())
                co_return winrt::make<implementation::TransferTargetInvokeResult>(false, winrt::hresult(HRESULT_FROM_WIN32(ERROR_NO_DATA)));

            HWND hwnd = reinterpret_cast<HWND>(static_cast<uintptr_t>(hwndValue));
            auto interop = winrt::create_instance<IDataTransferManagerInterop>(CLSID_DataTransferManager);
            Windows::ApplicationModel::DataTransfer::DataTransferManager dtm{ nullptr };
            void* raw = nullptr;
            HRESULT hr = interop->GetForWindow(hwnd, winrt::guid_of<Windows::ApplicationModel::DataTransfer::DataTransferManager>(), &raw);
            if (FAILED(hr))
                co_return winrt::make<implementation::TransferTargetInvokeResult>(false, winrt::hresult(hr));
            winrt::copy_from_abi(dtm, raw);
            if (raw) reinterpret_cast<::IUnknown*>(raw)->Release();

            auto list = winrt::single_threaded_vector(std::move(files));
            dtm.DataRequested([list](Windows::ApplicationModel::DataTransfer::DataTransferManager const&,
                Windows::ApplicationModel::DataTransfer::DataRequestedEventArgs const& args)
            {
                auto data = args.Request().Data();
                data.Properties().Title(L"Share");
                data.SetStorageItems(list, true);
            });
            hr = interop->ShowShareUIForWindow(hwnd);
            co_return winrt::make<implementation::TransferTargetInvokeResult>(SUCCEEDED(hr), winrt::hresult(hr));
        }
        catch (winrt::hresult_error const& e)
        {
            co_return winrt::make<implementation::TransferTargetInvokeResult>(false, e.code());
        }
    }
}
