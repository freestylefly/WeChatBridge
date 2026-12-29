import AppKit
import WeChatBridgeCore
import Foundation

/// The `com.apple.share-services` entry point, and as close to nothing as the
/// platform allows.
///
/// This used to present a panel in the host's share sheet saying what WeChatBridge was
/// doing. Measured on the signed build and rejected by the user (2026-09-05
/// evening): the sheet arrives with the system's own zoom animation, sits over
/// WeChat for the best part of a second and reports something the user can
/// already see happen. A copy step has nothing to say.
///
/// **Measured, not assumed**: the interface cannot be removed outright.
/// `NSExtensionPrincipalClass` was pointed at an `NSExtensionRequestHandling`
/// object with no view at all, and both attempts (main-actor and detached,
/// 2026-09-05 17:00 and 17:01, `~/Library/Logs/DiagnosticReports/WeChatBridgeShare-*.ips`)
/// died the same way: `-[NSSharingUIExtensionContext viewController]` asserts
/// and the process is killed with SIGTRAP a few seconds in, after the bytes
/// have been copied and before the batch is committed. `com.apple.share-services`
/// requires a view controller.
///
/// So this is §12.1's documented fallback, and the honest description of it is:
/// there is still a view, it is 1×1 and transparent, and the host still opens
/// and closes a sheet around it. The import starts in `viewDidLoad` — before
/// the sheet is on screen, not after — and the request is completed the
/// instant the files are durable, with no pause for a confirmation that no
/// longer exists.
///
/// The Objective-C name is pinned because `NSExtensionPrincipalClass` is
/// resolved through the Objective-C runtime: a Swift class would otherwise be
/// looked up under its mangled, module-qualified name, which changes if the
/// target is ever renamed.
@objc(DKShareViewController)
final class ShareViewController: NSViewController {
    /// Which Share-menu entry the user picked. Every extension bundle runs this
    /// same class and is told apart only by its own Info.plist.
    private let action = ShareAction.declared
    /// `loadView` is not promised to run once, and the import is not idempotent.
    private var hasStarted = false

    override func loadView() {
        // One transparent point. ShareKit demands a view controller; nothing
        // says the view has to be worth looking at.
        let view = NSView(frame: NSRect(x: 0, y: 0, width: 1, height: 1))
        view.alphaValue = 0
        self.view = view
        preferredContentSize = .zero
    }

    /// Not `viewDidAppear`: that is one presentation animation later, and the
    /// whole point is for the request to be finished before the sheet has
    /// settled.
    override func viewDidLoad() {
        super.viewDidLoad()
        guard !hasStarted, let context = extensionContext else { return }
        hasStarted = true
        Task { @MainActor in await Self.run(action: action, context: context) }
    }

    @MainActor
    private static func run(action: ShareAction, context: NSExtensionContext) async {
        let sources = flatten(inputItems: context.inputItems)

        // Resolved before the emptiness check so that even a share with nothing
        // in it has somewhere to leave its report.
        let inbox = try? Inbox.resolve()
        guard !sources.isEmpty else {
            await fail(InboxError.emptyShare, action: action, inbox: inbox, context: context)
            return
        }
        guard let inbox else {
            await fail(
                InboxError.containerUnavailable(identifier: AppGroup.identifier),
                action: action,
                inbox: nil,
                context: context
            )
            return
        }
        // Two different failures, two different sentences. These used to share
        // one `guard`, so a staging directory that could not be created — a full
        // disk, a permissions problem under `Inbox/Staging` — was reported as
        // 「无法访问共享容器」, pointing the only diagnostic channel this process
        // has at the entitlement, which is the one thing that demonstrably
        // worked.
        let staging: BatchStaging
        do {
            staging = try BatchStaging.create(in: inbox)
        } catch {
            await fail(error, action: action, inbox: inbox, context: context)
            return
        }

        var manifestItems: [ManifestItem] = []
        if action == .collect {
            try? Data().write(to: staging.directory.appendingPathComponent("collection-import"))
            InboxSignal.post()
            await launchContainingApp(timeout: 0.4)
        }
        var diagnostics: [AttachmentDiagnostic] = []
        var failure: Error?

        for source in sources {
            switch await AttachmentImporter.importAttachment(source, into: staging) {
            case .success(let imported):
                manifestItems.append(imported.manifestItem)
                diagnostics.append(imported.diagnostic)
            case .failure(let error):
                if let rejection = error as? ImportRejection {
                    diagnostics.append(rejection.diagnostic)
                }
                failure = error
            }
            if failure != nil { break }
        }

        let record = ImportDiagnostics(
            batchID: staging.batchID,
            createdAt: Date(),
            extensionVersion: bundleVersion,
            action: action,
            inputItemCount: (context.inputItems as? [NSExtensionItem])?.count ?? 0,
            succeeded: failure == nil,
            attachments: diagnostics
        )

        // A partially copied share is never published: the user asked for these
        // files together, and half of them arriving silently is the failure mode
        // the atomic batch exists to prevent.
        if let failure {
            staging.discard()
            DiagnosticsLog.record(record, in: inbox)
            await fail(failure, action: action, inbox: inbox, context: context)
            return
        }

        let committed: URL
        do {
            committed = try staging.commit(
                manifest: BatchManifest(
                    batchID: staging.batchID,
                    createdAt: record.createdAt,
                    items: manifestItems,
                    // The manifest outlives the intent, and the app's history
                    // has to keep saying which entry the user picked long after
                    // the one-shot request has been consumed.
                    action: action
                ),
                diagnostics: record,
                // A forward is a request the app has to carry out once, and only
                // once. The clipboard is written below by this very process —
                // `ShareAction.needsIntent` is the whole of that rule.
                // 「发送到自定义」 carries no destination any more: this process
                // cannot ask which app without drawing a panel, so the app
                // decides — from one target, from a picker, or from a message
                // saying the list is empty. See `CustomForwardDecision`.
                intent: action.needsIntent ? BatchIntent(action: action, requestedAt: Date()) : nil,
                in: inbox
            )
        } catch {
            staging.discard()
            await fail(error, action: action, inbox: inbox, context: context)
            return
        }

        // Order matters: the files, manifest and intent are durable on disk
        // before anything is told about them.
        DiagnosticsLog.record(record, in: inbox)
        inbox.pruneStaging()

        // Written here as well as in the app, so ⌘V works immediately even if
        // the automated paste is refused or WeChatBridge never starts.
        let urls = manifestItems.map { committed.appendingPathComponent($0.relativePath) }
        if action != .collect { FilePasteboard.write(urls) }

        // The clipboard entry writes raw files immediately so ⌘V works even if
        // the app is not running. When the batch contains a generic WeChat
        // archive (e.g. `Zip归档.zip`), also wake the resident app in the
        // background if it is not yet running so it can read the chat title
        // and upgrade the clipboard filename to `<chatName>.zip`.
        let needsClipboardRename = action == .clipboard
            && urls.contains { DisplayName.isGenericArchiveName($0.lastPathComponent) }
        if action != .clipboard {
            await launchContainingApp(timeout: 1.5)
        } else if needsClipboardRename, !isContainingAppRunning {
            await launchContainingApp(timeout: 0.4)
        }
        InboxSignal.post()

        // Complete once the files are durable and the host app launch/signal
        // has been handed off to Launch Services.
        context.completeRequest(returningItems: nil, completionHandler: nil)
    }

    /// Both levels are arrays: one share can carry several `NSExtensionItem`s,
    /// each with several attachments. Indices preserve the host's order.
    ///
    /// WeChat Favorites (and some macOS apps) may deliver a text note via
    /// `NSExtensionItem.attributedContentText` without populating `attachments`,
    /// or put the article title in `attributedTitle` while leaving
    /// `NSItemProvider.suggestedName` nil. Both are preserved here.
    static func flatten(inputItems: [Any]) -> [AttachmentSource] {
        var sources: [AttachmentSource] = []
        for (itemIndex, raw) in inputItems.enumerated() {
            guard let item = raw as? NSExtensionItem else { continue }
            let title = item.attributedTitle?.string.trimmingCharacters(in: .whitespacesAndNewlines)
            let fallbackTitle = (title?.isEmpty == false) ? title : nil
            let attachments = item.attachments ?? []

            if !attachments.isEmpty {
                for (attachmentIndex, provider) in attachments.enumerated() {
                    sources.append(
                        AttachmentSource(
                            provider: provider,
                            itemIndex: itemIndex,
                            attachmentIndex: attachmentIndex,
                            fallbackTitle: fallbackTitle
                        )
                    )
                }
            } else {
                let body = item.attributedContentText?.string.trimmingCharacters(in: .whitespacesAndNewlines)
                let text = (body?.isEmpty == false) ? body : fallbackTitle
                if let text {
                    let provider = NSItemProvider(object: text as NSString)
                    if let fallbackTitle {
                        provider.suggestedName = fallbackTitle
                    }
                    sources.append(
                        AttachmentSource(
                            provider: provider,
                            itemIndex: itemIndex,
                            attachmentIndex: 0,
                            fallbackTitle: fallbackTitle
                        )
                    )
                }
            }
        }
        return sources
    }

    /// The only way this process can report anything: leave the message in the
    /// app group and start the app, which has a screen to say it on.
    ///
    /// `cancelRequest` rather than `completeRequest` because nothing was
    /// delivered; the host is entitled to know its share did not happen, and
    /// the error carries the same sentence the app is about to show.
    @MainActor
    private static func fail(
        _ error: Error,
        action: ShareAction,
        inbox: Inbox?,
        context: NSExtensionContext
    ) async {
        let message = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
        if let inbox {
            ShareFailure.record(
                ShareFailure(at: Date(), action: action, message: message),
                in: inbox
            )
            // A running app watches `Ready`, not `Failures`, so the ping is what
            // makes it look — otherwise the message would wait for the next
            // share to arrive.
            InboxSignal.post()
        }
        await launchContainingApp(timeout: 1.0)
        if inbox != nil { InboxSignal.post() }
        context.cancelRequest(
            withError: NSError(
                domain: "com.xiangming.wechatbridge.share",
                code: 1,
                userInfo: [NSLocalizedDescriptionKey: message]
            )
        )
    }

    /// Best effort, never a precondition, but awaited with a bounded timeout so
    /// `completeRequest` does not tear down the extension process before Launch
    /// Services finishes dispatching a cold launch of the containing app.
    @MainActor
    private static func launchContainingApp(timeout: TimeInterval = 1.5) async {
        guard let appURL = containingAppURL else { return }

        let configuration = NSWorkspace.OpenConfiguration()
        // The user is still in WeChat. Taking focus here would be the single
        // most annoying thing this app could do — and for a forward, the app
        // WeChatBridge is about to activate is the one that should get focus, not
        // WeChatBridge itself. 「发送到自定义」 included: the picker it may open is a
        // floating panel that takes the keyboard without taking the app forward.
        configuration.activates = false
        configuration.addsToRecentItems = false
        // Tells a cold-launched app this is not a person opening it, so a
        // first run stays silent here and shows its guide when the user
        // actually comes to WeChatBridge.
        configuration.arguments = [LaunchArgument.background]

        let alreadyRunning = isContainingAppRunning
        let effectiveTimeout = alreadyRunning ? min(timeout, 0.4) : timeout

        await withTaskGroup(of: Void.self) { group in
            group.addTask { @MainActor in
                _ = try? await NSWorkspace.shared.openApplication(at: appURL, configuration: configuration)
            }
            group.addTask {
                try? await Task.sleep(nanoseconds: UInt64(max(0.1, effectiveTimeout) * 1_000_000_000))
            }
            await group.next()
            group.cancelAll()
        }
    }

    private static var isContainingAppRunning: Bool {
        containingAppBundleIdentifier.map {
            !NSRunningApplication.runningApplications(withBundleIdentifier: $0).isEmpty
        } ?? false
    }

    /// The containing app's bundle identifier, read from its own Info.plist so
    /// we can tell whether a cold launch is needed.
    private static var containingAppBundleIdentifier: String? {
        containingAppURL.flatMap { Bundle(url: $0)?.bundleIdentifier }
    }

    /// `.../WeChatBridge.app/Contents/PlugIns/<name>.appex` — three levels up. Nil when
    /// the appex is not nested in an app, which is what a bare build directory
    /// looks like.
    private static var containingAppURL: URL? {
        let url = Bundle.main.bundleURL
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        return url.pathExtension == "app" ? url : nil
    }

    private static var bundleVersion: String? {
        let short = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String
        let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String
        guard let short else { return build }
        guard let build else { return short }
        return "\(short) (\(build))"
    }
}
