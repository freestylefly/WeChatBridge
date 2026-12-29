import AppKit
import SwiftUI
import Testing
@testable import WeChatBridgeApp
import WeChatBridgeCore

@MainActor
struct ChatPasteTests {
    private let text = "  09:35 小林：下周一可以交付吗？\r\n09:36 小夏：可以！👍\n\n  保留缩进。  \n"
    private let scene = WeChatScene(
        id: "review", name: "客户跟进", instruction: "整理待办", outputSpec: "按日期排序",
        enabled: true, compatibleAgents: [.chatGPTCodex]
    )

    @Test func skipBlankAndUnconfirmedDrafts() {
        let draft = ChatPasteDraft()
        for value in ["", "\t\n　 "] {
            draft.text = value
            draft.submit(copyOnly: false, scenes: [], perform: { _, _ in Issue.record("Unexpected handoff") },
                         dismiss: { Issue.record("Unexpected dismissal") })
            #expect(!draft.canSubmit)
        }
        draft.text = text
        #expect(draft.canSubmit)
        #expect(!draft.sending)
    }

    @Test func cancelClearsDraftWithoutSubmitting() {
        let draft = ChatPasteDraft()
        draft.text = text
        var dismissed = false
        draft.cancel { dismissed = true }
        #expect(dismissed && draft.text.isEmpty && !draft.canSubmit)
        draft.submit(copyOnly: true, scenes: [], perform: { _, _ in Issue.record("Canceled draft copied") },
                     dismiss: { Issue.record("Duplicate dismissal") })
    }

    @Test func longTranscriptIsNotTruncatedOrSplit() async throws {
        let longText = String(repeating: text, count: 2048)
        let request = ChatPaste(text: longText, target: .claude, scene: nil, copyOnly: false)
        var count = 0
        try await request.deliver(skills: nil) { target, value in
            #expect(target == .claude)
            #expect(value.utf8.elementsEqual(longText.utf8))
            count += 1
        }
        #expect(count == 1)
    }

    @Test func onePasteWithCompatiblePromptAndUnmodifiedTranscript() async throws {
        let request = ChatPaste(text: text, target: .codex, scene: scene, copyOnly: false)
        var received: [String] = []
        try await request.deliver(skills: nil, copy: { _ in Issue.record("Unexpected copy"); return false }) { target, value in
            #expect(target == .codex)
            received.append(value)
        }
        #expect(received.count == 1)
        let value = try #require(received.first)
        #expect(value.hasPrefix(scene.instruction))
        #expect(value.contains(scene.outputSpec))
        #expect(value.utf8.suffix(text.utf8.count).elementsEqual(text.utf8))
    }

    @Test func staleSceneIsExcluded() {
        var disabled = scene
        disabled.enabled = false
        #expect(!ChatPaste.supports(disabled, target: .codex))
        #expect(!ChatPaste.supports(scene, target: .claude))
        let draft = ChatPasteDraft()
        draft.text = text
        draft.sceneID = scene.id
        draft.target = .claude
        draft.submit(copyOnly: true, scenes: [scene], perform: { request, finish in
            #expect(request.scene == nil)
            #expect(request.content() == text)
            finish(.success(()))
        }, dismiss: {})
        #expect(draft.text.isEmpty)
    }

    @Test func failurePreservesDraftAndConcurrentClicksAreIgnored() throws {
        let draft = ChatPasteDraft()
        draft.text = text
        draft.sceneID = scene.id
        var attempts = 0
        var dismissed = 0
        var finish: ((Result<Void, Error>) -> Void)?
        let submit: ChatPasteDraft.Submit = { request, completion in
            #expect(request.scene == scene)
            attempts += 1
            finish = completion
        }
        func send() {
            draft.submit(copyOnly: false, scenes: [scene], perform: submit) { dismissed += 1 }
        }
        send()
        draft.cancel { Issue.record("Cannot cancel during handoff") }
        send()
        #expect(attempts == 1)
        let fail = try #require(finish)
        fail(.failure(AutoPaste.Failure.notTrusted))
        #expect(draft.text == text && draft.canSubmit)
        #expect(draft.error != nil && dismissed == 0)
        send()
        #expect(attempts == 2)
        let succeed = try #require(finish)
        succeed(.success(()))
        #expect(dismissed == 1)
        #expect(draft.error == nil && draft.text.isEmpty)
    }

    @Test func copyOnlyUsesPrivateTestBoardAndNeverLaunchesApp() async throws {
        let board = NSPasteboard.withUniqueName()
        defer { board.releaseGlobally() }
        let request = ChatPaste(text: text, target: .codex, scene: nil, copyOnly: true)
        try await request.deliver(skills: nil, copy: { FilePasteboard.writeText($0, to: board) }) { _, _ in
            Issue.record("Unexpected launch")
        }
        #expect(board.string(forType: .string) == text)
        await #expect(throws: ChatPaste.Failure.copy) {
            try await request.deliver(skills: nil, copy: { _ in false })
        }
    }

    @Test func renderSheet() async throws {
        guard let directory = ProcessInfo.processInfo.environment["WECHATBRIDGE_UI_SNAPSHOTS"] else { return }
        _ = NSApplication.shared
        for dark in [false, true] {
            let draft = ChatPasteDraft()
            draft.text = """
            09:35  小林   下周一能发第一版方案吗？
            09:36  小夏   可以，周一下午发你。
            09:38  小林   麻烦附上交付时间表，谢谢！
            """
            draft.sceneID = scene.id
            if dark {
                draft.submit(copyOnly: false, scenes: [scene], perform: { _, done in
                    done(.failure(AutoPaste.Failure.notTrusted))
                }, dismiss: {})
            }
            let sheet = ChatPasteSheet(scenes: [scene], perform: { _, _ in Issue.record("Unexpected paste") }, draft: draft)
            let host = NSHostingView(rootView: sheet.environment(\.colorScheme, dark ? .dark : .light))
            let window = NSWindow(contentRect: NSRect(origin: .zero, size: host.fittingSize),
                                  styleMask: [.titled], backing: .buffered, defer: false)
            window.isReleasedWhenClosed = false
            defer { window.close() }
            window.appearance = NSAppearance(named: dark ? .darkAqua : .aqua)
            window.contentView = host
            host.layoutSubtreeIfNeeded()
            try await Task.sleep(nanoseconds: 150_000_000)
            let image = try #require(host.bitmapImageRepForCachingDisplay(in: host.bounds))
            host.cacheDisplay(in: host.bounds, to: image)
            let png = try #require(image.representation(using: .png, properties: [:]))
            let name = dark ? "chat-paste-dark.png" : "chat-paste.png"
            try png.write(to: URL(fileURLWithPath: directory).appendingPathComponent(name))
        }
    }
}
