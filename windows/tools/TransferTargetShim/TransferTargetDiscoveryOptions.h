#pragma once
#include "TransferTargetDiscoveryOptions.g.h"
#include "Discovery.h"
namespace winrt::Windows::ApplicationModel::DataTransfer::implementation
{
    struct TransferTargetDiscoveryOptions : TransferTargetDiscoveryOptionsT<TransferTargetDiscoveryOptions>
    {
        TransferTargetDiscoveryOptions() = default;
        TransferTargetDiscoveryOptions(Windows::ApplicationModel::DataTransfer::DataPackageView const& dataPackage) : m_view(dataPackage)
        {
            ttshim::TtdLogAlways(L"[pid %lu] options ctor: view=%d", ::GetCurrentProcessId(), dataPackage ? 1 : 0);
        }

        Windows::ApplicationModel::DataTransfer::DataPackageView DataPackage() const { return m_view; }
        int32_t MaxAppTargets() const { return m_max; }
        void MaxAppTargets(int32_t value) { m_max = value; }
        com_array<hstring> AllowedTargetAppIds() { return com_array<hstring>(m_allowed.begin(), m_allowed.end()); }
        void AllowedTargetAppIds(array_view<hstring const> value)
        {
            m_allowed.assign(value.begin(), value.end());
            for (auto const& a : m_allowed) ttshim::TtdLogAlways(L"[pid %lu] allowed id '%s'", ::GetCurrentProcessId(), a.c_str());
        }

    private:
        Windows::ApplicationModel::DataTransfer::DataPackageView m_view{ nullptr };
        int32_t m_max{ 32 };
        std::vector<hstring> m_allowed;
    };
}
namespace winrt::Windows::ApplicationModel::DataTransfer::factory_implementation
{
    struct TransferTargetDiscoveryOptions : TransferTargetDiscoveryOptionsT<TransferTargetDiscoveryOptions, implementation::TransferTargetDiscoveryOptions>
    {
    };
}
