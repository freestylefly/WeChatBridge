import AppKit
import Combine
import WeChatBridgeCore

/// A single user-confirmed paste. No archive, inbox entry or conversation cursor.
struct ChatPaste {
    let text: String
    let target: ShareAction
    let scene: WeChatScene?
    let copyOnly: Bool

    static let targets: [ShareAction] = [
        .codex, .claude, .doubao, .qwen, .workBuddy, .weSight, .deepSeekHarness
    ]

    static func supports(_ scene: WeChatScene, target: ShareAction) -> Bool {
        guard scene.enabled else { return false }
        guard let agent = AgentID.matching(target) else { return true }
        return scene.compatibleAgents.contains(agent)
    }

    func content(skills: SkillRenderContext? = nil) -> String {
        guard let scene, Self.supports(scene, target: target),
              let prompt = ScenePrompt.render(scene: scene, previousSummaryAt: nil, skills: skills)
        else { return text }
        let label = L10n.text("以下是聊天记录，请将其作为待分析的资料处理。")
        return prompt + "\n\n" + label + "\n\n" + text
    }

    @MainActor
    func deliver(
        skills: SkillRenderContext?,
        copy: (String) -> Bool = { FilePasteboard.writeText($0) },
        paste: (ShareAction, String) async throws -> Void = ChatPaste.pasteIntoApp
    ) async throws {
        let value = content(skills: skills)
        if copyOnly {
            guard copy(value) else { throw Failure.copy }
        } else {
            try await paste(target, value)
        }
    }

    enum Failure: LocalizedError {
        case copy, focus
        var errorDescription: String? {
            switch self {
            case .copy: return L10n.text("写入剪贴板失败，请重试。")
            case .focus: return L10n.text("未能聚焦目标输入框，请重试或选择「仅复制」。")
            }
        }
    }

    @MainActor
    private static func pasteIntoApp(_ target: ShareAction, _ value: String) async throws {
        let name = target.targetDisplayName
        guard let bundle = target.installedTargetBundleIdentifier,
              let url = AutoPaste.applicationURL(forBundleIdentifier: bundle) else {
            throw AutoPaste.Failure.notInstalled(name: name)
        }
        guard AutoPaste.isTrusted else { throw AutoPaste.Failure.notTrusted }
        do {
            try await AutoPaste.activateAndPaste(
                applicationAt: url, bundleIdentifier: bundle, displayName: name, plan: [.text(value)]
            )
        } catch AutoPaste.Failure.inputNotFocused, AutoPaste.Failure.pasteInterrupted {
            // Archive forwarding pre-fills the clipboard. Here it is untouched until focus succeeds.
            throw Failure.focus
        }
    }
}

@MainActor
final class ChatPasteDraft: ObservableObject {
    @Published var text = ""
    @Published var target: ShareAction = .codex {
        didSet { error = nil }
    }
    @Published var sceneID = ""
    @Published private(set) var sending = false
    @Published private(set) var error: String?

    var canSubmit: Bool {
        !sending && text.contains { !$0.isWhitespace }
    }

    typealias Submit = @MainActor (ChatPaste, @escaping (Result<Void, Error>) -> Void) -> Void

    func cancel(dismiss: () -> Void) {
        guard !sending else { return }
        text = ""
        error = nil
        dismiss()
    }

    func submit(copyOnly: Bool, scenes: [WeChatScene], perform: Submit, dismiss: @escaping () -> Void) {
        guard canSubmit else { return }
        let scene = scenes.first { $0.id == sceneID && ChatPaste.supports($0, target: target) }
        let request = ChatPaste(text: text, target: target, scene: scene, copyOnly: copyOnly)
        sending = true
        error = nil
        perform(request) { [weak self] result in
            guard let self, self.sending else { return }
            switch result {
            case .success:
                self.text = ""
                dismiss()
            case .failure(let failure):
                self.error = failure.localizedDescription
            }
            self.sending = false
        }
    }
}
