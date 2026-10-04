#pragma once
#include "TransferTargetWatcher.g.h"
#include <atomic>
#include <thread>
#include <mutex>
namespace winrt::Windows::ApplicationModel::DataTransfer::implementation
{
    struct TransferTargetWatcher : TransferTargetWatcherT<TransferTargetWatcher>
    {
        TransferTargetWatcher() = default;
        ~TransferTargetWatcher();
        TransferTargetWatcher(Windows::ApplicationModel::DataTransfer::TransferTargetDiscoveryOptions const& options) : m_options(options) {}

        static bool IsSupported(Windows::ApplicationModel::DataTransfer::DataPackageView const& dataPackage);

        void Start();
        void Stop();
        Windows::Foundation::IAsyncOperationWithProgress<Windows::ApplicationModel::DataTransfer::TransferTargetInvokeResult, double> TransferToAsync(Windows::ApplicationModel::DataTransfer::TransferTarget const& target, Windows::UI::WindowId const& parentWindowHandle);

        event_token Added(Windows::Foundation::TypedEventHandler<Windows::ApplicationModel::DataTransfer::TransferTargetWatcher, Windows::ApplicationModel::DataTransfer::TransferTargetChangedEventArgs> const& handler) { return m_added.add(handler); }
        void Added(event_token const& token) noexcept { m_added.remove(token); }
        event_token Removed(Windows::Foundation::TypedEventHandler<Windows::ApplicationModel::DataTransfer::TransferTargetWatcher, Windows::ApplicationModel::DataTransfer::TransferTargetChangedEventArgs> const& handler) { return m_removed.add(handler); }
        void Removed(event_token const& token) noexcept { m_removed.remove(token); }
        event_token Updated(Windows::Foundation::TypedEventHandler<Windows::ApplicationModel::DataTransfer::TransferTargetWatcher, Windows::ApplicationModel::DataTransfer::TransferTargetChangedEventArgs> const& handler) { return m_updated.add(handler); }
        void Updated(event_token const& token) noexcept { m_updated.remove(token); }
        event_token EnumerationCompleted(Windows::Foundation::TypedEventHandler<Windows::ApplicationModel::DataTransfer::TransferTargetWatcher, Windows::Foundation::IInspectable> const& handler) { return m_done.add(handler); }
        void EnumerationCompleted(event_token const& token) noexcept { m_done.remove(token); }
        event_token Stopped(Windows::Foundation::TypedEventHandler<Windows::ApplicationModel::DataTransfer::TransferTargetWatcher, Windows::Foundation::IInspectable> const& handler) { return m_stopped.add(handler); }
        void Stopped(event_token const& token) noexcept { m_stopped.remove(token); }

    private:
        void Run();

        Windows::ApplicationModel::DataTransfer::TransferTargetDiscoveryOptions m_options{ nullptr };
        event<Windows::Foundation::TypedEventHandler<Windows::ApplicationModel::DataTransfer::TransferTargetWatcher, Windows::ApplicationModel::DataTransfer::TransferTargetChangedEventArgs>> m_added, m_removed, m_updated;
        event<Windows::Foundation::TypedEventHandler<Windows::ApplicationModel::DataTransfer::TransferTargetWatcher, Windows::Foundation::IInspectable>> m_done, m_stopped;
        std::atomic<bool> m_running{ false };
        std::atomic<bool> m_stopping{ false };
        std::thread m_worker;
        std::mutex m_workerLock;
    };
}
namespace winrt::Windows::ApplicationModel::DataTransfer::factory_implementation
{
    struct TransferTargetWatcher : TransferTargetWatcherT<TransferTargetWatcher, implementation::TransferTargetWatcher>
    {
    };
}
