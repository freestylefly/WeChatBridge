import SwiftUI
import UIKit
import WeChatBridgeCore

struct DeliverySheet: View {
    @EnvironmentObject private var store: RelayStore
    @EnvironmentObject private var preferences: Preferences
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL

    let selection: DeliverySelection

    @State private var target: TargetProfile?
    /// Empty means 「不带场景」.
    @State private var sceneID = ""
    @State private var prompt = ""
    @State private var package: DeliveryPackage?
    @State private var planning = false
    @State private var planError: String?
    /// Monotonic token to discard stale async plan results on rapid switches.
    @State private var planToken = 0
    /// Per-delivery format override (e.g. switching between TXT/PDF and raw ZIP); not saved.
    @State private var formatOverride: DeliveryFormat?
    @State private var copiedWithAttachments = false
    @State private var nextGroup = 0
    @State private var busy = false
    @State private var toast: String?
    @State private var hint: String?
    @State private var savedNote: URL?
    /// Taken once on open: recording a delivery moves its target to the front,
    /// and the tile the user just tapped must not jump away mid-sheet.
    @State private var targets: [TargetProfile] = []
    /// A notification's one-tap delivery fires once, not on every replan.
    @State private var quickSent = false

    private var entries: [RelayEntry] { store.entries(selection.batchIDs) }
    private var summaries: [RelaySummary] { entries.compactMap(\.summary) }
    private var chatName: String? { summaries.first?.title }
    private var senders: Set<String> { Set(summaries.flatMap(\.senders)) }
    private var end: Date? { summaries.compactMap(\.end).max() }
    private var parseFailed: Bool { !summaries.isEmpty && summaries.allSatisfy(\.parseFailed) }
    private var totalMessages: Int { summaries.compactMap(\.messageCount).reduce(0, +) }
    private var totalMedia: Int { summaries.map(\.mediaCount).reduce(0, +) }
    private var heroTitle: String {
        if entries.count > 1 { return "合并投递 \(entries.count) 批" }
        return chatName ?? entries.first?.batch.items.first?.displayName ?? "聊天记录"
    }

    /// The chosen target as it will actually be used this time.
    private var effectiveTarget: TargetProfile? {
        guard var target else { return nil }
        if target.format.usesShareSheet {
            if parseFailed {
                target.format = .archive
            } else if let formatOverride, formatOverride.usesShareSheet {
                target.format = formatOverride
            }
        }
        return target
    }

    var body: some View {
        NavigationStack {
            ZStack {
                BridgeAmbientBackdrop()

                ScrollView {
                    VStack(alignment: .leading, spacing: BridgeSpacing.lg) {
                        summaryHeroCard

                        VStack(alignment: .leading, spacing: 8) {
                            sectionHeader("投递到")
                            targetGrid
                                .padding(14)
                                .bridgeCard()
                        }

                        if effectiveTarget != nil {
                            VStack(alignment: .leading, spacing: 8) {
                                sectionHeader("场景")
                                scenePicker
                                    .padding(14)
                                    .bridgeCard()
                            }

                            VStack(alignment: .leading, spacing: 8) {
                                sectionHeader("预览")
                                preview
                                    .padding(14)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .bridgeCard()
                            }
                        }
                    }
                    .padding(.horizontal, BridgeSpacing.md)
                    .padding(.top, 12)
                    .padding(.bottom, 24)
                }
            }
            .navigationTitle(entries.count > 1 ? "合并投递 \(entries.count) 批" : "投递")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("关闭") { finishSheet() } }
            }
            .safeAreaInset(edge: .bottom) { sendBar }
            .overlay(alignment: .top) { ToastView(text: $toast) }
            .overlay {
                if let hint {
                    VStack(spacing: 10) {
                        Image(systemName: "paperplane.fill")
                            .font(.title2)
                            .foregroundStyle(BridgeColor.brand)
                        Text(hint)
                            .font(.headline)
                            .multilineTextAlignment(.center)
                            .foregroundStyle(.primary)
                    }
                    .padding(.horizontal, 26)
                    .padding(.vertical, 22)
                    .bridgeGlassCard(cornerRadius: 20)
                    .padding(.horizontal, 28)
                    .transition(.scale(scale: 0.94).combined(with: .opacity))
                }
            }
        }
        // Full height: at medium only the grid showed, with send and preview
        // below the fold and the chat bleeding through the glass.
        .presentationDetents([.large])
        .presentationBackground(BridgeColor.canvas)
        .onAppear(perform: setUp)
        .onChange(of: effectiveTarget) { replan() }
        .onChange(of: sceneID) { renderPrompt() }
    }

    private func sectionHeader(_ title: String) -> some View {
        Text(title)
            .font(.footnote.weight(.semibold))
            .foregroundStyle(.secondary)
            .padding(.horizontal, 4)
    }

    // MARK: - Sections

    private var summaryHeroCard: some View {
        let cardShape = RoundedRectangle(cornerRadius: BridgeRadius.card, style: .continuous)
        let itemCount = entries.flatMap(\.batch.items).count

        return HStack(spacing: 12) {
            ZStack {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(BridgeColor.brandSoft)
                    .frame(width: 42, height: 42)
                Image(systemName: entries.count > 1 ? "square.stack.3d.up.fill" : "bubble.left.and.text.bubble.right.fill")
                    .font(.system(size: 18, weight: .semibold))
                    .foregroundStyle(BridgeColor.brandDeep)
            }

            VStack(alignment: .leading, spacing: 6) {
                Text(heroTitle)
                    .font(.headline)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                    .truncationMode(.tail)

                HStack(spacing: 6) {
                    if totalMessages > 0 {
                        summaryMetricPill(
                            symbol: "text.bubble.fill",
                            text: "\(totalMessages) 条消息",
                            highlighted: true
                        )
                    }
                    if totalMedia > 0 {
                        summaryMetricPill(
                            symbol: "paperclip",
                            text: "\(totalMedia) 个附件",
                            highlighted: false
                        )
                    }
                    if totalMessages == 0 && totalMedia == 0 {
                        summaryMetricPill(
                            symbol: "doc.fill",
                            text: "\(max(itemCount, 1)) 项内容",
                            highlighted: true
                        )
                    }
                }
            }

            Spacer(minLength: 0)
        }
        .padding(14)
        .background {
            ZStack {
                cardShape.fill(BridgeColor.surface)
                cardShape.fill(
                    LinearGradient(
                        colors: [BridgeColor.brandMist, BridgeColor.surface.opacity(0)],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing
                    )
                )
            }
        }
        .overlay {
            cardShape.strokeBorder(BridgeColor.brand.opacity(0.22), lineWidth: 0.85)
        }
        .shadow(color: BridgeColor.brand.opacity(0.06), radius: 10, y: 2)
    }

    private func summaryMetricPill(symbol: String, text: String, highlighted: Bool) -> some View {
        HStack(spacing: 4) {
            Image(systemName: symbol)
                .font(.caption2.weight(.semibold))
            Text(text)
                .font(.caption.weight(.semibold).monospacedDigit())
        }
        .foregroundStyle(highlighted ? BridgeColor.brandDeep : .secondary)
        .padding(.horizontal, 9)
        .padding(.vertical, 4)
        .background(
            highlighted ? BridgeColor.brandSoft : BridgeColor.surfaceSecondary,
            in: Capsule()
        )
    }

    private var targetGrid: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 84), spacing: 10)], spacing: 10) {
            ForEach(targets) { profile in
                let selected = target?.id == profile.id
                let tileShape = RoundedRectangle(cornerRadius: 16, style: .continuous)
                Button {
                    withAnimation(.spring(response: 0.28, dampingFraction: 0.74)) {
                        formatOverride = nil
                        copiedWithAttachments = false
                        target = profile
                    }
                } label: {
                    VStack(spacing: 7) {
                        TargetIcon(profile: profile, size: 46)
                        Text(profile.displayName)
                            .font(.caption.weight(selected ? .semibold : .medium))
                            .foregroundStyle(selected ? BridgeColor.brandDeep : .primary)
                            .lineLimit(1)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 11)
                    .padding(.horizontal, 6)
                    .background(selected ? BridgeColor.brandMist : BridgeColor.surfaceSecondary, in: tileShape)
                    .overlay {
                        tileShape.strokeBorder(
                            selected ? BridgeColor.brand : BridgeColor.hairline,
                            lineWidth: selected ? 2 : 0.75
                        )
                    }
                    .overlay(alignment: .topTrailing) {
                        if selected {
                            Image(systemName: "checkmark.circle.fill")
                                .font(.system(size: 18))
                                .symbolRenderingMode(.palette)
                                .foregroundStyle(.white, BridgeColor.brand)
                                .padding(6)
                                .transition(.scale.combined(with: .opacity))
                        }
                    }
                    .scaleEffect(selected ? 1.02 : 1.0)
                    .animation(.spring(response: 0.28, dampingFraction: 0.72), value: selected)
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }
    }

    private var scenePicker: some View {
        VStack(alignment: .leading, spacing: 12) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    sceneChip(id: "", title: "不带场景")
                    ForEach(preferences.scenes.enabledScenes) { scene in
                        sceneChip(id: scene.id, title: scene.name)
                    }
                }
                .padding(.vertical, 2)
            }

            if !sceneID.isEmpty {
                VStack(alignment: .leading, spacing: 8) {
                    TextEditor(text: $prompt)
                        .scrollContentBackground(.hidden)
                        .font(.footnote)
                        .frame(minHeight: 100)
                        .padding(10)
                        .background(
                            BridgeColor.surfaceSecondary,
                            in: RoundedRectangle(cornerRadius: BridgeRadius.innerCard, style: .continuous)
                        )
                        .overlay(
                            RoundedRectangle(cornerRadius: BridgeRadius.innerCard, style: .continuous)
                                .strokeBorder(BridgeColor.hairline, lineWidth: 0.75)
                        )

                    Label("发送时会复制到剪贴板，可在对方输入框里粘贴。", systemImage: "doc.on.clipboard")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                .transition(.opacity.combined(with: .move(edge: .top)))
            }
        }
        .animation(.spring(response: 0.3, dampingFraction: 0.82), value: sceneID)
    }

    private func sceneChip(id: String, title: String) -> some View {
        let selected = sceneID == id
        return Button {
            withAnimation(.spring(response: 0.28, dampingFraction: 0.8)) {
                sceneID = id
            }
        } label: {
            Text(title)
                .font(.subheadline.weight(selected ? .semibold : .medium))
                .foregroundStyle(selected ? Color.white : Color.primary)
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .background(selected ? BridgeColor.brand : BridgeColor.surfaceSecondary, in: Capsule())
                .overlay {
                    if !selected {
                        Capsule().strokeBorder(BridgeColor.hairline, lineWidth: 0.75)
                    }
                }
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    @ViewBuilder
    private var preview: some View {
        if let target = effectiveTarget {
            switch target.format {
            case .knowledgeNote:
                destinationRow(
                    symbol: "book.closed.fill",
                    label: "写入 Obsidian",
                    value: FolderBookmark.name(of: preferences.obsidianBookmark).map { "\($0)/\(preferences.obsidianSubfolder)" },
                    placeholder: "未选择 Obsidian 库"
                )
            case .folder:
                destinationRow(
                    symbol: "folder.fill",
                    label: "写入文件夹",
                    value: FolderBookmark.name(of: preferences.folderBookmark).map { "\($0)/\(preferences.folderSubfolder)" },
                    placeholder: "未选择文件夹"
                )
            case .archive, .transcriptAndImages:
                VStack(alignment: .leading, spacing: 12) {
                    if !parseFailed {
                        formatSwitcher(current: target.format)
                    }

                    if planning {
                        HStack(spacing: 10) {
                            ProgressView()
                            Text("正在准备投递内容…")
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.vertical, 4)
                    } else if let planError {
                        Label(planError, systemImage: "exclamationmark.triangle.fill")
                            .font(.subheadline)
                            .foregroundStyle(.red)
                    } else if let package {
                        let previewRows = Self.rows(package)
                        VStack(alignment: .leading, spacing: 0) {
                            ForEach(Array(previewRows.enumerated()), id: \.element.title) { index, row in
                                if index > 0 {
                                    Divider()
                                        .overlay(BridgeColor.hairline)
                                        .padding(.vertical, 10)
                                }
                                HStack(spacing: 12) {
                                    Image(systemName: row.symbol)
                                        .font(.system(size: 16, weight: .semibold))
                                        .foregroundStyle(BridgeColor.brandDeep)
                                        .frame(width: 36, height: 36)
                                        .background(
                                            BridgeColor.brandSoft,
                                            in: RoundedRectangle(cornerRadius: 10, style: .continuous)
                                        )
                                    Text(row.title)
                                        .font(.subheadline.weight(.medium))
                                        .foregroundStyle(.primary)
                                        .lineLimit(1)
                                        .truncationMode(.middle)
                                    Spacer(minLength: 8)
                                    Text(ByteFormat.string(row.bytes))
                                        .font(.footnote.monospacedDigit())
                                        .foregroundStyle(.secondary)
                                }
                            }

                            if package.shares.count > 1 {
                                Label("文件较多，将分 \(package.shares.count) 次发送", systemImage: "square.stack")
                                    .font(.caption)
                                    .foregroundStyle(BridgeColor.brandDeep)
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 7)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .background(
                                        BridgeColor.brandMist,
                                        in: RoundedRectangle(cornerRadius: 10, style: .continuous)
                                    )
                                    .padding(.top, 12)
                            }

                            if !package.omitted.isEmpty {
                                Divider()
                                    .overlay(BridgeColor.hairline)
                                    .padding(.vertical, 12)
                                VStack(alignment: .leading, spacing: 10) {
                                    Text(Self.sideNote(package.omitted))
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                        .lineLimit(3)
                                    Button {
                                        formatOverride = .archive
                                    } label: {
                                        Label("改发原始 ZIP", systemImage: "doc.zipper")
                                            .font(.caption.weight(.semibold))
                                            .foregroundStyle(BridgeColor.brandDeep)
                                            .padding(.horizontal, 12)
                                            .padding(.vertical, 7)
                                            .background(BridgeColor.brandSoft, in: Capsule())
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private func formatSwitcher(current: DeliveryFormat) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                formatChip(
                    title: preferences.imagesInPDF ? "文字+图片（图文 PDF）" : "文字+图片（TXT）",
                    selected: current == .transcriptAndImages
                ) {
                    guard current != .transcriptAndImages else { return }
                    formatOverride = .transcriptAndImages
                }
                formatChip(
                    title: "原始 ZIP",
                    selected: current == .archive
                ) {
                    guard current != .archive else { return }
                    formatOverride = .archive
                }
            }
            if current == .archive {
                Label("若系统分享面板找不到目标 App，可切换为「文字+图片」格式。", systemImage: "info.circle")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
    }

    private func formatChip(title: String, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(.caption.weight(selected ? .semibold : .medium))
                .foregroundStyle(selected ? BridgeColor.brandDeep : .secondary)
                .padding(.horizontal, 12)
                .padding(.vertical, 7)
                .background(selected ? BridgeColor.brandSoft : BridgeColor.surfaceSecondary, in: Capsule())
                .overlay {
                    Capsule().strokeBorder(selected ? BridgeColor.brand.opacity(0.4) : BridgeColor.hairline, lineWidth: 0.75)
                }
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private func destinationRow(symbol: String, label: String, value: String?, placeholder: String) -> some View {
        HStack(spacing: 12) {
            Image(systemName: symbol)
                .font(.system(size: 16, weight: .semibold))
                .foregroundStyle(BridgeColor.brandDeep)
                .frame(width: 36, height: 36)
                .background(
                    BridgeColor.brandSoft,
                    in: RoundedRectangle(cornerRadius: 10, style: .continuous)
                )
            VStack(alignment: .leading, spacing: 2) {
                Text(label)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                Text(value ?? placeholder)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(value == nil ? .secondary : .primary)
                    .lineLimit(1)
                    .truncationMode(.middle)
            }
            Spacer(minLength: 0)
        }
    }

    private var sendBar: some View {
        BridgeGlassGroup(spacing: 10) {
            VStack(spacing: 10) {
                if let savedNote, effectiveTarget?.id == "obsidian", let url = Self.obsidianURL(for: savedNote) {
                    Button {
                        openURL(url)
                    } label: {
                        Label("在 Obsidian 中打开", systemImage: "arrow.up.forward.app")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(BridgeGlassCapsuleButtonStyle(tint: BridgeColor.brand))
                }

                if copiedWithAttachments {
                    Button(action: exportInlineAttachments) {
                        Label("导出图片/文件", systemImage: "square.and.arrow.down.on.square")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(BridgeGlassCapsuleButtonStyle(tint: BridgeColor.brand))
                    .disabled(busy)
                }

                if canCopyInline {
                    Button(action: copyInlineText) {
                        Label("复制正文（同会话追加）", systemImage: "doc.on.doc")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(BridgeGlassCapsuleButtonStyle(tint: BridgeColor.brand))
                    .disabled(busy)
                }

                Button(action: send) {
                    Label(sendTitle, systemImage: "paperplane.fill")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(BridgePrimaryCapsuleButtonStyle())
                .disabled(!canSend)
            }
        }
        .padding(.horizontal, BridgeSpacing.md)
        .padding(.top, 8)
        .padding(.bottom, 12)
    }

    private var canCopyInline: Bool {
        guard let target = effectiveTarget, target.format.usesShareSheet else { return false }
        return !entries.isEmpty && !parseFailed
    }

    private var sendTitle: String {
        guard let package, nextGroup > 0 else { return "发送" }
        // Past the last group the counter would read "2/1".
        if nextGroup >= package.shares.count { return "已发送" }
        return "继续发送第 \(nextGroup + 1)/\(package.shares.count) 组"
    }

    private var canSend: Bool {
        guard let target = effectiveTarget, !busy else { return false }
        if target.format.usesShareSheet { return package != nil && nextGroup < (package?.shares.count ?? 0) }
        return true
    }

    // MARK: - Planning

    private func setUp() {
        targets = preferences.targets
        target = selection.quickTargetID.flatMap { id in targets.first { $0.id == id } } ?? targets.first
        let resolution = SceneResolver.resolve(
            groupName: chatName,
            settings: preferences.scenes,
            memories: preferences.groupMemory,
            senders: senders
        )
        sceneID = resolution.scene?.id ?? ""
        renderPrompt()
    }

    private func renderPrompt() {
        guard let scene = preferences.scenes.scene(id: sceneID) else { prompt = ""; return }
        let memory = chatName.flatMap { preferences.groupMemory[GroupName.normalize($0)] }
        prompt = ScenePrompt.render(scene: scene, previousSummaryAt: memory?.lastSummaryAt, currentEnd: end) ?? ""
    }

    private func replan() {
        planToken += 1
        let token = planToken
        if let package { try? FileManager.default.removeItem(at: package.workDirectory) }
        package = nil
        planError = nil
        nextGroup = 0
        savedNote = nil
        guard let target = effectiveTarget, target.format.usesShareSheet else {
            planning = false
            // Writers need no planning; a quick delivery writes straight away.
            if effectiveTarget != nil { sendIfQuick() }
            return
        }
        planning = true
        let request = DeliveryRequest(batches: entries.map(\.batch), target: target, prompt: nil)
        let imagesInPDF = preferences.imagesInPDF
        Task {
            let result = await Task.detached(priority: .userInitiated) { Result {
                let package = try DeliveryPlanner.plan(request)
                guard request.target.format == .transcriptAndImages else { return package }
                return imagesInPDF ? try package.foldedIntoPDF() : package.transcriptOnly()
            } }.value
            // A newer choice or format switch may have superseded this plan while it ran.
            guard planToken == token, effectiveTarget == target else {
                if case .success(let stale) = result { try? FileManager.default.removeItem(at: stale.workDirectory) }
                return
            }
            planning = false
            switch result {
            case .success(let package):
                self.package = package
                sendIfQuick()
            case .failure(let error): planError = error.localizedDescription
            }
        }
    }

    // MARK: - Sending

    /// The notification already said where this goes; the user's next tap
    /// should be the app in the share sheet, not 「发送」.
    private func sendIfQuick() {
        guard selection.quickTargetID != nil, !quickSent, canSend else { return }
        quickSent = true
        send()
    }

    /// The images and attachments the TXT names: media into Photos for the
    /// target's 相册 picker, the rest into 「我的iPhone › 信息桥」 for its file
    /// picker. Run only once the share went through, so a cancelled one
    /// leaves nothing behind. Images the PDF already carries are skipped.
    private func exportForPicking(_ package: DeliveryPackage) async -> String? {
        let jobs = entries.map { FilesExport.Job(batch: $0.batch, name: FilesExport.folderName(for: $0), inPDF: package.inPDF) }
        do {
            let summary = try await FilesExport.exportForPicking(jobs)
            return summary.isEmpty ? nil : summary.message
        } catch {
            return "图片和附件没能存下：\(error.localizedDescription)"
        }
    }

    /// Whether a completed share of the first group also exports.
    private func exports(_ package: DeliveryPackage, target: TargetProfile) -> Bool {
        target.format == .transcriptAndImages && !package.omitted.isEmpty
    }

    /// 「发送时存到…」 under the preview: which names go where.
    static func sideNote(_ omitted: [String]) -> String {
        let media = omitted.filter(FilesExport.isMedia)
        let files = omitted.filter { !FilesExport.isMedia($0) }
        var parts: [String] = []
        if !media.isEmpty { parts.append("图片和视频存到「照片」：\(media.joined(separator: "、"))") }
        if !files.isEmpty { parts.append("附件放到「我的iPhone › 信息桥」：\(files.joined(separator: "、"))") }
        return "发送时" + parts.joined(separator: "；")
    }

    private func copyInlineText() {
        let batches = entries.map(\.batch)
        let currentPrompt = prompt
        busy = true
        Task {
            let result = await Task.detached(priority: .userInitiated) {
                Result { try DeliveryPlanner.inlineCopyText(batches: batches, prompt: currentPrompt) }
            }.value
            busy = false
            switch result {
            case .success(let payload):
                UIPasteboard.general.string = payload.text
                copiedWithAttachments = payload.hasMediaOrAttachments
                if payload.hasMediaOrAttachments {
                    toast = "已复制正文，切回原 AI 对话粘贴即可继续追问\n含图片/附件，可点下方「导出图片/文件」另行附带"
                } else {
                    toast = "已复制正文，切回原 AI 对话粘贴即可继续追问"
                }
            case .failure(let error):
                toast = error.localizedDescription
            }
        }
    }

    private func exportInlineAttachments() {
        let jobs = entries.map { FilesExport.Job(batch: $0.batch, name: FilesExport.folderName(for: $0), inPDF: []) }
        busy = true
        Task {
            _ = await PhotosSaver.authorize()
            do {
                let summary = try await FilesExport.exportForPicking(jobs)
                toast = summary.isEmpty ? "没有需要导出的图片或附件" : summary.message
            } catch {
                toast = "图片和附件没能存下：\(error.localizedDescription)"
            }
            busy = false
        }
    }

    private func send() {
        guard let target = effectiveTarget else { return }
        if nextGroup == 0, let id = selection.collectionID, store.beginCollectionDelivery(id) == nil { return }
        let text = prompt.trimmingCharacters(in: .whitespacesAndNewlines)
        switch target.format {
        case .archive, .transcriptAndImages:
            guard let package, nextGroup < package.shares.count else { return }
            if !text.isEmpty {
                UIPasteboard.general.string = text
                toast = "提示词已复制，可在对方输入框粘贴"
            }
            let group = package.shares[nextGroup]
            let asksPhotos = nextGroup == 0 && exports(package, target: target) && package.omitted.contains(where: FilesExport.isMedia)
            busy = true
            let message = target.sendHint(hasPrompt: !text.isEmpty)
            withAnimation { hint = message.isEmpty ? nil : message }
            if nextGroup == 0, let batchID = selection.batchIDs.first {
                DeliveryActivityController.start(
                    batchID: batchID,
                    title: chatName ?? entries.first?.batch.items.first?.displayName ?? "聊天记录",
                    detail: activityDetail,
                    target: target,
                    prompt: text,
                    enabled: preferences.liveActivity
                )
            }
            Task {
                // Before the share sheet, so the one-time prompt never lands on it.
                if asksPhotos { _ = await PhotosSaver.authorize() }
                // Long enough to read the second line when there is one.
                try? await Task.sleep(nanoseconds: message.contains("\n") ? 2_500_000_000 : 1_000_000_000)
                withAnimation { hint = nil }
                let items: [Any] = (nextGroup == 0 && !text.isEmpty && !target.dropsSharedText ? [text] : []) + group
                ActivitySheet.present(items: items) { result in
                    busy = false
                    shareFinished(result, target: target, package: package)
                }
            }
        case .knowledgeNote, .folder:
            writeNote(target: target)
        }
    }

    private func shareFinished(_ result: ActivitySheet.Result, target: TargetProfile, package: DeliveryPackage) {
        guard result.completed else {
            if nextGroup == 0 { DeliveryActivityController.cancel() }
            if nextGroup == 0, let id = selection.collectionID {
                store.finishCollectionDelivery(id, succeeded: false, target: target.displayName, scene: sceneName)
            }
            return
        }
        let exporting = nextGroup == 0 && exports(package, target: target)
        if nextGroup == 0 {
            recordDelivery(target: target, detail: "\(target.format.label) · \(result.activityType ?? "未知去向")")
            DeliveryActivityController.markSent()
        }
        nextGroup += 1
        let hasPrompt = !prompt.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        let done = nextGroup < package.shares.count ? nil
            : hasPrompt && target.dropsSharedText ? TargetProfile.pasteHint : "已交给分享面板"
        guard exporting else {
            if let done { toast = done }
            return
        }
        busy = true
        Task {
            // Said once the share sheet is gone; a toast under it would never be seen.
            let note = await exportForPicking(package)
            busy = false
            toast = [done, note].compactMap { $0 }.joined(separator: "\n")
        }
    }

    private func writeNote(target: TargetProfile) {
        let urls = entries.flatMap(\.batch.items).map(\.url)
        let isObsidian = target.format == .knowledgeNote
        busy = true
        defer { busy = false }
        do {
            let written = try FolderBookmark.access(
                isObsidian ? preferences.obsidianBookmark : preferences.folderBookmark,
                refresh: { renewed in
                    if isObsidian { preferences.obsidianBookmark = renewed } else { preferences.folderBookmark = renewed }
                }
            ) { folder in
                isObsidian
                    ? try KnowledgeDelivery.deliver(urls: urls, vaultPath: folder.path, subfolder: preferences.obsidianSubfolder, chatName: chatName, sceneName: sceneName)
                    : try KnowledgeDelivery.deliver(urls: urls, folderPath: folder.path, subfolder: preferences.folderSubfolder, chatName: chatName, sceneName: sceneName)
            }
            let note = written.first { $0.pathExtension == "md" }
            savedNote = note
            recordDelivery(target: target, detail: note?.lastPathComponent ?? target.displayName)
            toast = "已保存到 \(target.displayName) · \(note?.deletingPathExtension().lastPathComponent ?? "")"
        } catch {
            if let id = selection.collectionID {
                store.finishCollectionDelivery(id, succeeded: false, target: target.displayName, scene: sceneName)
            }
            toast = error.localizedDescription
        }
    }

    private var sceneName: String? { preferences.scenes.scene(id: sceneID)?.name }

    /// 「4 条消息 · 1 个附件」 for the Live Activity; empty for plain text.
    private var activityDetail: String {
        var parts: [String] = []
        let messages = summaries.compactMap(\.messageCount).reduce(0, +)
        if messages > 0 { parts.append("\(messages) 条消息") }
        let media = summaries.map(\.mediaCount).reduce(0, +)
        if media > 0 { parts.append("\(media) 个附件") }
        return parts.joined(separator: " · ")
    }

    private func recordDelivery(target: TargetProfile, detail: String) {
        let scene = preferences.scenes.scene(id: sceneID)
        store.markDelivered(selection.batchIDs, targetName: target.displayName, detail: detail, chatName: chatName, scene: scene)
        if let id = selection.collectionID {
            store.finishCollectionDelivery(id, succeeded: true, target: target.displayName, scene: scene?.name)
        }
        if let scene, let chatName {
            preferences.rememberGroup(displayName: chatName, sceneID: scene.id, senders: senders, end: end)
        }
        preferences.lastTarget = target.id
    }

    private func finishSheet() {
        if let package { try? FileManager.default.removeItem(at: package.workDirectory) }
        dismiss()
    }

    // MARK: - Text

    struct PreviewRow {
        let symbol: String
        let title: String
        let bytes: Int64
    }

    /// One row per file, except that images fold into one 「3 张图片」 row.
    static func rows(_ package: DeliveryPackage, fileManager: FileManager = .default) -> [PreviewRow] {
        func size(_ url: URL) -> Int64 {
            ((try? fileManager.attributesOfItem(atPath: url.path))?[.size] as? NSNumber)?.int64Value ?? 0
        }
        let urls = package.shares.flatMap { $0 }
        let images = urls.filter { DeliveryPlanner.isImage($0.lastPathComponent) }
        var rows = urls.filter { !DeliveryPlanner.isImage($0.lastPathComponent) }.map { url in
            PreviewRow(
                symbol: url.pathExtension.lowercased() == "zip" ? "doc.zipper" : "doc.text",
                title: url.lastPathComponent,
                bytes: size(url)
            )
        }
        if !images.isEmpty {
            rows.append(PreviewRow(symbol: "photo.on.rectangle", title: "\(images.count) 张图片", bytes: images.map(size).reduce(0, +)))
        }
        return rows
    }

    static func obsidianURL(for note: URL) -> URL? {
        var components = URLComponents()
        components.scheme = "obsidian"
        components.host = "open"
        components.queryItems = [URLQueryItem(name: "path", value: note.path)]
        guard let url = components.url, UIApplication.shared.canOpenURL(url) else { return nil }
        return url
    }
}
