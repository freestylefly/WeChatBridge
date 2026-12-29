import SwiftUI
import WeChatBridgeCore

struct ChatPasteSheet: View {
    let scenes: [WeChatScene]
    let perform: ChatPasteDraft.Submit
    @StateObject var draft = ChatPasteDraft()
    @Environment(\.dismiss) private var dismiss
    @FocusState private var editing: Bool

    private var availableScenes: [WeChatScene] {
        scenes.filter { ChatPaste.supports($0, target: draft.target) }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: Space.l) {
            Text(L10n.text("粘贴聊天记录"))
                .font(Typo.paneTitle)
            Text(L10n.text("从企业微信等应用复制允许分享的文字，在下方按 ⌘V 粘贴并核对。"))
                .font(Typo.paneBody)
                .foregroundStyle(Theme.inkSecondary)
                .fixedSize(horizontal: false, vertical: true)

            TextEditor(text: $draft.text)
                .font(Typo.paneBody)
                .focused($editing)
                .scrollContentBackground(.hidden)
                .padding(Space.s)
                .frame(height: 210)
                .background(Theme.surface, in: RoundedRectangle(cornerRadius: Radius.control))
                .overlay(RoundedRectangle(cornerRadius: Radius.control).stroke(editing ? Theme.brandPrimary : Theme.inputStroke))
                .accessibilityLabel(L10n.text("粘贴聊天记录"))
                .accessibilityIdentifier("chat-paste.editor")

            HStack(spacing: Space.l) {
                Picker(L10n.text("目标应用"), selection: $draft.target) {
                    ForEach(ChatPaste.targets, id: \.self) { Text($0.targetDisplayName).tag($0) }
                }
                Picker(L10n.text("场景"), selection: $draft.sceneID) {
                    Text(L10n.text("不附加场景")).tag("")
                    ForEach(availableScenes) { Text($0.name).tag($0.id) }
                }
            }
            .compatOnChange(of: availableScenes.map(\.id)) { _, ids in
                if !ids.contains(draft.sceneID) { draft.sceneID = "" }
            }
            Text(L10n.text("内容会写入剪贴板，不保存到微信流记录。粘贴后请在目标应用中确认发送。"))
                .font(Typo.paneCaption)
                .foregroundStyle(Theme.inkSecondary)
                .fixedSize(horizontal: false, vertical: true)
            if let error = draft.error {
                Notice(error, tone: .bad)
            }
            HStack(spacing: Space.s) {
                Button(L10n.text("取消")) { draft.cancel { dismiss() } }
                    .keyboardShortcut(.cancelAction)
                    .buttonStyle(SettingsActionButtonStyle())
                Spacer()
                if draft.sending { ProgressView().controlSize(.small) }
                Button(L10n.text("仅复制")) { submit(copyOnly: true) }
                    .buttonStyle(SettingsActionButtonStyle())
                    .disabled(!draft.canSubmit)
                Button(L10n.format("粘贴到 %@", draft.target.targetDisplayName)) { submit(copyOnly: false) }
                    .buttonStyle(SettingsActionButtonStyle(primary: true))
                    .disabled(!draft.canSubmit)
            }
        }
        .disabled(draft.sending)
        .interactiveDismissDisabled(draft.sending)
        .padding(Space.section)
        .frame(width: 550)
        .background(Theme.background)
        .onAppear { editing = true }
    }

    private func submit(copyOnly: Bool) {
        draft.submit(copyOnly: copyOnly, scenes: scenes, perform: perform) { dismiss() }
    }
}
