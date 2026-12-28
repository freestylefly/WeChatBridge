#include "pch.h"
#include "TransferTarget.h"
#include "TransferTargetWatcher.h"
#include "TransferTargetDiscoveryOptions.h"
#include "TransferTargetChangedEventArgs.h"
#include "TransferTargetInvokeResult.h"
#include "Discovery.h"

using namespace winrt::Windows::ApplicationModel::DataTransfer;

HRESULT __stdcall DllCanUnloadNow()
{
    if (winrt::get_module_lock()) return S_FALSE;
    winrt::clear_factory_cache();
    return S_OK;
}

HRESULT __stdcall DllGetActivationFactory(HSTRING classId, IActivationFactory** factory)
{
    try
    {
        *factory = nullptr;
        wchar_t const* raw = ::WindowsGetStringRawBuffer(classId, nullptr);
        std::wstring_view view{ raw };
        ttshim::TtdLogAlways(L"[pid %lu] DllGetActivationFactory: '%s'", ::GetCurrentProcessId(), raw);
        auto tail = [](std::wstring_view const& value, wchar_t const* suffix) noexcept
        {
            return value.size() >= wcslen(suffix) && value.substr(value.size() - wcslen(suffix)) == suffix;
        };
        if (tail(view, L".DataTransfer.TransferTargetDiscoveryOptions"))
        {
            *reinterpret_cast<void**>(factory) = winrt::detach_abi(winrt::make<factory_implementation::TransferTargetDiscoveryOptions>());
        }
        else if (tail(view, L".DataTransfer.TransferTargetWatcher"))
        {
            *reinterpret_cast<void**>(factory) = winrt::detach_abi(winrt::make<factory_implementation::TransferTargetWatcher>());
        }
        else if (tail(view, L".DataTransfer.TransferTarget"))
        {
            *reinterpret_cast<void**>(factory) = winrt::detach_abi(winrt::make<factory_implementation::TransferTarget>());
        }
        return *factory ? S_OK : static_cast<HRESULT>(winrt::hresult_class_not_available(std::wstring(view)).to_abi());
    }
    catch (...)
    {
        return winrt::to_hresult();
    }
}
