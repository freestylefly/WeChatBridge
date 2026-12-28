#pragma once
#include "TransferTargetChangedEventArgs.g.h"
namespace winrt::Windows::ApplicationModel::DataTransfer::implementation
{
    struct TransferTargetChangedEventArgs : TransferTargetChangedEventArgsT<TransferTargetChangedEventArgs>
    {
        TransferTargetChangedEventArgs(Windows::ApplicationModel::DataTransfer::TransferTarget const& target) : m_target(target) {}

        Windows::ApplicationModel::DataTransfer::TransferTarget Target() const { return m_target; }

    private:
        Windows::ApplicationModel::DataTransfer::TransferTarget m_target{ nullptr };
    };
}
