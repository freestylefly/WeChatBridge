#pragma once
#include "TransferTarget.g.h"
#include "Discovery.h"
namespace winrt::Windows::ApplicationModel::DataTransfer::implementation
{
    struct TransferTarget : TransferTargetT<TransferTarget>
    {
        TransferTarget() = default;
        TransferTarget(hstring const& id, hstring const& label, Windows::Storage::Streams::IRandomAccessStreamReference const& icon, bool enabled)
            : m_id(id), m_label(label), m_icon(icon), m_enabled(enabled) {}

        static Windows::ApplicationModel::DataTransfer::TransferTargetWatcher CreateWatcher(Windows::ApplicationModel::DataTransfer::TransferTargetDiscoveryOptions const& options);

        hstring Id() { ttshim::TtdLogAlways(L"[pid %lu] target.Id -> '%s'", ::GetCurrentProcessId(), m_id.c_str()); return m_id; }
        hstring Label() { return m_label; }
        Windows::Storage::Streams::IRandomAccessStreamReference DisplayIcon() { return m_icon; }
        bool IsEnabled() { return m_enabled; }

    private:
        hstring m_id;
        hstring m_label;
        Windows::Storage::Streams::IRandomAccessStreamReference m_icon{ nullptr };
        bool m_enabled{ true };
    };
}
namespace winrt::Windows::ApplicationModel::DataTransfer::factory_implementation
{
    struct TransferTarget : TransferTargetT<TransferTarget, implementation::TransferTarget>
    {
    };
}
