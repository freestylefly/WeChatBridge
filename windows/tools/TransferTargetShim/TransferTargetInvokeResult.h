#pragma once
#include "TransferTargetInvokeResult.g.h"
namespace winrt::Windows::ApplicationModel::DataTransfer::implementation
{
    struct TransferTargetInvokeResult : TransferTargetInvokeResultT<TransferTargetInvokeResult>
    {
        TransferTargetInvokeResult() = default;
        TransferTargetInvokeResult(bool succeeded, winrt::hresult error) : m_succeeded(succeeded), m_error(error) {}

        bool Succeeded() { return m_succeeded; }
        winrt::hresult ExtendedError() { return m_error; }

    private:
        bool m_succeeded{ false };
        winrt::hresult m_error{ S_OK };
    };
}
