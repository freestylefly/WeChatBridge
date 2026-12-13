import Foundation

/// A payload-free "there is something new in Ready" ping.
///
/// The inbox on disk is the source of truth; this only shortens the latency for
/// an app that is already running. A sandboxed process may only post a
/// distributed notification with a nil object and nil userInfo, which suits a
/// signal that deliberately carries no data.
public enum InboxSignal {
    public static let didChange = Notification.Name("com.xiangming.wechatbridge.inbox.didChange")

    /// Posts a payload-free wakeup ping.
    ///
    /// On macOS we fire both `DistributedNotificationCenter` and the Darwin
    /// notify center: distributed notifications can be delayed or dropped by
    /// `distnoted` under load or right as a share extension tears down, while
    /// Darwin notifications are kernel-mediated and reach across the app group
    /// with minimal latency.
    public static func post() {
        #if os(macOS)
        DistributedNotificationCenter.default().postNotificationName(
            didChange,
            object: nil,
            userInfo: nil,
            deliverImmediately: true
        )
        #endif
        CFNotificationCenterPostNotification(
            CFNotificationCenterGetDarwinNotifyCenter(),
            CFNotificationName(didChange.rawValue as CFString),
            nil,
            nil,
            true
        )
    }
}
