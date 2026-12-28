import SwiftUI
import UIKit
import UniformTypeIdentifiers
import UserNotifications
import WeChatBridgeCore

struct SettingsView: View {
    @EnvironmentObject private var preferences: Preferences
    @Binding var showsOnboarding: Bool
    @State private var picking: FolderKind?
    @State private var error: String?
    @State private var diagnosticsNotice: String?
    @State private var showsSupport = false

    enum FolderKind: Identifiable {
        case obsidian, folder
        var id: Self { self }
    }

    private var appVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""
    }

    private var activeTargetsPreview: [TargetProfile] {
        Array(preferences.targets.prefix(5))
    }

    private let retentionOptions: [(days: Int, label: String)] = [
        (1, "1天"),
        (7, "7天"),
        (30, "30天"),
        (0, "一直保留"),
    ]

    var body: some View {
        NavigationStack {
            ZStack {
                BridgeAmbientBackdrop()
                ScrollView {
                    VStack(spacing: 16) {
                        brandHeaderCard
                        knowledgeBentoSection
                        targetsShowcaseCard
                        quickDeliverCard
                        imageDeliveryCard
                        retentionAndGuideCard
                    }
                    .padding(.horizontal, BridgeSpacing.md)
                    .padding(.top, 8)
                    .padding(.bottom, 104)
                }
                .scrollDismissesKeyboard(.interactively)
            }
            .navigationTitle("设置")
            .sheet(item: $picking) { kind in
                FolderPicker { url in
                    do {
                        let bookmark = try FolderBookmark.make(from: url)
                        switch kind {
                        case .obsidian: preferences.obsidianBookmark = bookmark
                        case .folder: preferences.folderBookmark = bookmark
                        }
                    } catch {
                        self.error = error.localizedDescription
                    }
                }
                .ignoresSafeArea()
            }
            .alert("无法使用这个文件夹", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
                Button("好") { error = nil }
            } message: {
                Text(error ?? "")
            }
            .alert("诊断日志", isPresented: Binding(get: { diagnosticsNotice != nil }, set: { if !$0 { diagnosticsNotice = nil } })) {
                Button("好") { diagnosticsNotice = nil }
            } message: {
                Text(diagnosticsNotice ?? "")
            }
            .sheet(isPresented: $showsSupport) {
                NavigationStack {
                    VStack(alignment: .leading, spacing: 16) {
                        Text("微信扫码关注公众号「向明」，获取技术支持，请备注来意。")
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)

                        Image("SupportQR")
                            .resizable()
                            .scaledToFit()
                            .padding(14)
                            .frame(maxWidth: .infinity)
                            .background(Color.white, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                            .overlay(
                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                    .strokeBorder(BridgeColor.hairline, lineWidth: 0.75)
                            )

                        Spacer(minLength: 0)
                    }
                    .padding(20)
                    .background(BridgeColor.canvas)
                    .navigationTitle("技术支持")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .confirmationAction) {
                            Button("关闭") { showsSupport = false }
                        }
                    }
                }
                .presentationDetents([.medium])
            }
        }
    }

    // MARK: - ① Brand Status Header

    private var brandHeaderCard: some View {
        HStack(spacing: 14) {
            Image("AppGlyph")
                .resizable()
                .scaledToFit()
                .frame(width: 52, height: 52)
                .clipShape(RoundedRectangle(cornerRadius: 13, style: .continuous))
                .shadow(color: BridgeColor.brand.opacity(0.22), radius: 8, y: 3)
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 8) {
                    Text("信息桥")
                        .font(.headline)
                        .foregroundStyle(.primary)
                    if !appVersion.isEmpty {
                        Text("v\(appVersion)")
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(BridgeColor.brandDeep)
                            .padding(.horizontal, 8)
                            .padding(.vertical, 2.5)
                            .background(BridgeColor.brandSoft, in: Capsule())
                    }
                }
                HStack(spacing: 5) {
                    Image(systemName: "lock.shield.fill")
                        .font(.caption2)
                        .foregroundStyle(BridgeColor.brand)
                    Text("聊天记录仅保存在本机，不上传服务器")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.horizontal, 8)
                .padding(.vertical, 4)
                .background(
                    BridgeColor.brandMist,
                    in: RoundedRectangle(cornerRadius: 8, style: .continuous)
                )
            }
            Spacer(minLength: 0)
        }
        .padding(16)
        .background {
            ZStack {
                BridgeColor.surface
                LinearGradient(
                    colors: [BridgeColor.brandMist, .clear],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
            }
            .clipShape(RoundedRectangle(cornerRadius: BridgeRadius.card, style: .continuous))
        }
        .overlay(
            RoundedRectangle(cornerRadius: BridgeRadius.card, style: .continuous)
                .strokeBorder(BridgeColor.brand.opacity(0.18), lineWidth: 0.85)
        )
        .shadow(color: Color.black.opacity(0.035), radius: 8, y: 2)
    }

    // MARK: - ② 2-Column Knowledge Vault Bento

    private var knowledgeBentoSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .top, spacing: 12) {
                vaultBentoTile(
                    title: "Obsidian 库",
                    symbol: "book.closed.fill",
                    tint: BridgeColor.jade,
                    connectedName: FolderBookmark.name(of: preferences.obsidianBookmark),
                    emptyPrompt: "点击选择库",
                    changeTitle: "更换库",
                    selectTitle: "选择库",
                    subfolder: $preferences.obsidianSubfolder
                ) {
                    picking = .obsidian
                }

                vaultBentoTile(
                    title: "默认文件夹",
                    symbol: "externaldrive.fill",
                    tint: BridgeColor.brandDeep,
                    connectedName: FolderBookmark.name(of: preferences.folderBookmark),
                    emptyPrompt: "点击选择目录",
                    changeTitle: "更换目录",
                    selectTitle: "选择目录",
                    subfolder: $preferences.folderSubfolder
                ) {
                    picking = .folder
                }
            }

            HStack(spacing: 5) {
                Image(systemName: "info.circle")
                    .font(.caption2)
                Text("笔记写入「库/子文件夹」，需先在「文件」App 可见")
                    .font(.caption)
            }
            .foregroundStyle(.secondary)
            .padding(.horizontal, 4)
        }
    }

    private func vaultBentoTile(
        title: String,
        symbol: String,
        tint: Color,
        connectedName: String?,
        emptyPrompt: String,
        changeTitle: String,
        selectTitle: String,
        subfolder: Binding<String>,
        pickAction: @escaping () -> Void
    ) -> some View {
        let isConnected = connectedName != nil
        return VStack(alignment: .leading, spacing: 10) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .center) {
                    iconBadge(symbol: symbol, tint: tint, size: 32)
                    Spacer(minLength: 4)
                    HStack(spacing: 4) {
                        Circle()
                            .fill(isConnected ? BridgeColor.brand : Color.secondary.opacity(0.45))
                            .frame(width: 6, height: 6)
                        Text(isConnected ? "已连接" : "未配置")
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(isConnected ? BridgeColor.brandDeep : .secondary)
                    }
                    .padding(.horizontal, 7)
                    .padding(.vertical, 3.5)
                    .background(
                        isConnected ? BridgeColor.brandSoft : BridgeColor.surfaceSecondary,
                        in: Capsule()
                    )
                }

                VStack(alignment: .leading, spacing: 3) {
                    Text(title)
                        .font(.caption.weight(.medium))
                        .foregroundStyle(.secondary)
                    Text(connectedName ?? emptyPrompt)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(isConnected ? .primary : .secondary)
                        .lineLimit(1)
                        .truncationMode(.middle)
                }

                Button(action: pickAction) {
                    HStack(spacing: 4) {
                        Image(systemName: isConnected ? "arrow.triangle.2.circlepath" : "folder.badge.plus")
                            .font(.caption2.weight(.semibold))
                        Text(isConnected ? changeTitle : selectTitle)
                            .font(.caption.weight(.semibold))
                    }
                    .foregroundStyle(isConnected ? BridgeColor.brandDeep : .white)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 8)
                    .background(
                        isConnected ? BridgeColor.brandSoft : BridgeColor.brand,
                        in: Capsule()
                    )
                }
                .buttonStyle(.plain)
            }
            .padding(13)
            .bridgeCard(
                borderColor: isConnected ? BridgeColor.brand.opacity(0.22) : BridgeColor.hairline
            )

            HStack(spacing: 6) {
                Image(systemName: "folder")
                    .font(.caption2.weight(.medium))
                    .foregroundStyle(.secondary)
                TextField("子文件夹", text: subfolder)
                    .font(.caption)
                    .foregroundStyle(.primary)
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 8)
            .background(
                BridgeColor.surface,
                in: RoundedRectangle(cornerRadius: BridgeRadius.innerCard, style: .continuous)
            )
            .overlay(
                RoundedRectangle(cornerRadius: BridgeRadius.innerCard, style: .continuous)
                    .strokeBorder(BridgeColor.hairline, lineWidth: 0.75)
            )
        }
        .frame(maxWidth: .infinity)
    }

    // MARK: - ③ Visual Delivery Targets Showcase

    private var targetsShowcaseCard: some View {
        NavigationLink {
            TargetSettingsView()
        } label: {
            VStack(alignment: .leading, spacing: 14) {
                HStack(alignment: .center) {
                    HStack(spacing: 9) {
                        iconBadge(symbol: "arrow.up.forward.app.fill", tint: BridgeColor.brand, size: 28)
                        Text("投递目标")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.primary)
                    }
                    Spacer(minLength: 8)
                    HStack(spacing: 3) {
                        Text("调整排序与格式")
                            .font(.caption.weight(.semibold))
                        Image(systemName: "chevron.right")
                            .font(.caption2.weight(.bold))
                    }
                    .foregroundStyle(BridgeColor.brandDeep)
                }

                if activeTargetsPreview.isEmpty {
                    Text("暂未启用任何目标，轻点配置")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, alignment: .center)
                        .padding(.vertical, 10)
                } else {
                    HStack(spacing: 8) {
                        ForEach(activeTargetsPreview) { profile in
                            VStack(spacing: 6) {
                                TargetIcon(profile: profile, size: 38)
                                Text(profile.displayName)
                                    .font(.caption2.weight(.medium))
                                    .foregroundStyle(.secondary)
                                    .lineLimit(1)
                                    .minimumScaleFactor(0.85)
                            }
                            .frame(maxWidth: .infinity)
                        }
                    }
                    .padding(.vertical, 2)
                }
            }
            .padding(16)
            .bridgeCard()
            .contentShape(RoundedRectangle(cornerRadius: BridgeRadius.card, style: .continuous))
        }
        .buttonStyle(.plain)
    }

    // MARK: - ④ Quick Deliver & Live Activity

    private var quickDeliverCard: some View {
        VStack(spacing: 0) {
            Toggle(isOn: $preferences.quickDeliver) {
                HStack(spacing: 12) {
                    iconBadge(symbol: "bell.badge.fill", tint: BridgeColor.brand, size: 32)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("分享后提醒我投递")
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(.primary)
                        Text("点通知直送上次目标，长按切换其他目标")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
            .tint(BridgeColor.brand)
            .onChange(of: preferences.quickDeliver) { on in
                guard on else { return }
                Task { _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 13)

            Divider()
                .overlay(BridgeColor.hairline)
                .padding(.leading, 60)

            Toggle(isOn: $preferences.liveActivity) {
                HStack(spacing: 12) {
                    iconBadge(symbol: "platter.filled.top.and.arrow.up.iphone", tint: BridgeColor.jade, size: 32)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("投递时显示在灵动岛")
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(.primary)
                        Text("在灵动岛与锁屏留入口，随时返回或再复制提示词")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
            .tint(BridgeColor.brand)
            .onChange(of: preferences.liveActivity) { on in
                if !on { DeliveryActivityController.endAll() }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 13)
        }
        .bridgeCard()
    }

    // MARK: - ⑤ AI Image Delivery Mode

    private var imageDeliveryCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 9) {
                iconBadge(symbol: "photo.on.rectangle.angled", tint: BridgeColor.amber, size: 28)
                Text("AI 图片发送方式")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.primary)
                Spacer(minLength: 4)
                Text("豆包、千问等")
                    .font(.caption2.weight(.medium))
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 3)
                    .background(BridgeColor.surfaceSecondary, in: Capsule())
            }

            HStack(spacing: 10) {
                imageDeliveryOption(
                    selected: preferences.imagesInPDF,
                    symbol: "doc.richtext.fill",
                    title: "和文字合成一个 PDF",
                    subtitle: "图片插在对应消息下，一次发完"
                ) {
                    withAnimation(.spring(response: 0.25, dampingFraction: 0.8)) {
                        preferences.imagesInPDF = true
                    }
                }

                imageDeliveryOption(
                    selected: !preferences.imagesInPDF,
                    symbol: "photo.stack.fill",
                    title: "只发 TXT，图片存到照片",
                    subtitle: "纯文字发给 AI，需要时相册再加"
                ) {
                    withAnimation(.spring(response: 0.25, dampingFraction: 0.8)) {
                        preferences.imagesInPDF = false
                    }
                }
            }
            .fixedSize(horizontal: false, vertical: true)

            Text("两种方式下，视频均存入「照片」，其余附件放在「文件 › 我的iPhone › 信息桥」。")
                .font(.caption)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(16)
        .bridgeCard()
    }

    private func imageDeliveryOption(
        selected: Bool,
        symbol: String,
        title: String,
        subtitle: String,
        action: @escaping () -> Void
    ) -> some View {
        let shape = RoundedRectangle(cornerRadius: BridgeRadius.innerCard, style: .continuous)
        return Button(action: action) {
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Image(systemName: symbol)
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(selected ? BridgeColor.brandDeep : .secondary)
                    Spacer(minLength: 0)
                    Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(selected ? BridgeColor.brand : Color.secondary.opacity(0.35))
                }
                Text(title)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(selected ? BridgeColor.brandDeep : .primary)
                    .fixedSize(horizontal: false, vertical: true)
                    .multilineTextAlignment(.leading)
                Text(subtitle)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .multilineTextAlignment(.leading)
            }
            .padding(11)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .background(selected ? BridgeColor.brandSoft : BridgeColor.surfaceSecondary, in: shape)
            .overlay(
                shape.strokeBorder(
                    selected ? BridgeColor.brand.opacity(0.55) : BridgeColor.hairline,
                    lineWidth: selected ? 1.2 : 0.75
                )
            )
        }
        .buttonStyle(.plain)
    }

    // MARK: - ⑥ History Retention & Onboarding Guide

    private var retentionAndGuideCard: some View {
        VStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 9) {
                    iconBadge(symbol: "clock.arrow.circlepath", tint: BridgeColor.jade, size: 28)
                    Text("保留已收到的记录")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(.primary)
                }

                HStack(spacing: 8) {
                    ForEach(retentionOptions, id: \.days) { option in
                        let selected = preferences.retentionDays == option.days
                        Button {
                            withAnimation(.spring(response: 0.24, dampingFraction: 0.8)) {
                                preferences.retentionDays = option.days
                            }
                        } label: {
                            Text(option.label)
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(selected ? .white : .primary)
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 9)
                                .background(
                                    selected ? BridgeColor.brand : BridgeColor.surfaceSecondary,
                                    in: Capsule()
                                )
                                .overlay(
                                    Capsule()
                                        .strokeBorder(
                                            selected ? Color.clear : BridgeColor.hairline,
                                            lineWidth: 0.75
                                        )
                                )
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            .padding(16)

            Divider()
                .overlay(BridgeColor.hairline)
                .padding(.horizontal, 16)

            Button {
                showsOnboarding = true
            } label: {
                HStack(spacing: 10) {
                    iconBadge(symbol: "book.pages.fill", tint: BridgeColor.brand, size: 28)
                    Text("重新查看使用引导")
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(.primary)
                    Spacer(minLength: 8)
                    Image(systemName: "chevron.right")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.tertiary)
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 13)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)

            Divider()
                .overlay(BridgeColor.hairline)
                .padding(.horizontal, 16)

            Button {
                exportDiagnosticsLog()
            } label: {
                HStack(spacing: 10) {
                    iconBadge(symbol: "doc.text.magnifyingglass", tint: BridgeColor.brandDeep, size: 28)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("导出诊断日志")
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(.primary)
                        Text("遇到分享或导入失败时，导出最近记录用于排查")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 8)
                    Image(systemName: "square.and.arrow.up")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.tertiary)
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 13)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)

            Divider()
                .overlay(BridgeColor.hairline)
                .padding(.horizontal, 16)

            Button {
                showsSupport = true
            } label: {
                HStack(spacing: 10) {
                    iconBadge(symbol: "qrcode", tint: BridgeColor.brand, size: 28)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("技术支持")
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(.primary)
                        Text("扫码获取技术支持，请备注来意")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 8)
                    Image(systemName: "chevron.right")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.tertiary)
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 13)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
        .bridgeCard()
    }

    private func exportDiagnosticsLog() {
        do {
            let inbox = try Inbox.resolve()
            guard let exportURL = try DiagnosticsLogExporter.makeExportFile(in: inbox, appVersion: appVersion) else {
                diagnosticsNotice = "暂无可导出的诊断日志。遇到分享或导入异常后，可再来这里导出。"
                return
            }
            ActivitySheet.present(items: [exportURL]) { result in
                if !result.completed {
                    try? FileManager.default.removeItem(at: exportURL)
                }
            }
        } catch {
            diagnosticsNotice = "无法读取诊断日志：\(error.localizedDescription)"
        }
    }

    // MARK: - Helpers

    private func iconBadge(symbol: String, tint: Color, size: CGFloat = 28) -> some View {
        ZStack {
            RoundedRectangle(cornerRadius: size * 0.28, style: .continuous)
                .fill(tint.opacity(0.14))
                .frame(width: size, height: size)
            Image(systemName: symbol)
                .font(.system(size: size * 0.46, weight: .semibold))
                .foregroundStyle(tint)
        }
    }
}

struct TargetSettingsView: View {
    @EnvironmentObject private var preferences: Preferences

    /// Every built-in target in the user's order, hidden ones included.
    private var all: [TargetProfile] {
        TargetProfile.arranged(TargetProfile.builtIn, order: preferences.targetOrder, hidden: [], overrides: preferences.formatOverrides, lastUsed: nil)
    }

    var body: some View {
        List {
            Section {
                ForEach(all) { profile in
                    VStack(alignment: .leading, spacing: 10) {
                        Toggle(isOn: visible(profile.id)) {
                            Label {
                                Text(profile.displayName)
                                    .font(.body.weight(.medium))
                            } icon: {
                                TargetIcon(profile: profile, size: 30)
                            }
                        }
                        .tint(BridgeColor.brand)
                        if profile.canChangeFormat {
                            Picker("发送方式", selection: format(profile)) {
                                Text(DeliveryFormat.archive.label).tag(DeliveryFormat.archive)
                                Text(DeliveryFormat.transcriptAndImages.label).tag(DeliveryFormat.transcriptAndImages)
                            }
                            .pickerStyle(.segmented)
                        }
                    }
                    .padding(.vertical, 4)
                }
                .onMove { from, to in
                    var ids = all.map(\.id)
                    ids.move(fromOffsets: from, toOffset: to)
                    preferences.targetOrder = ids
                }
            } header: {
                Text("拖动右侧手柄调整顺序")
            } footer: {
                Text("有的 App 不收 ZIP（比如豆包、千问），就改成「发送 TXT 和图片」。上次用过的目标总会排在第一个。")
            }
            Section {
                Button {
                    preferences.targetOrder = []
                    preferences.hiddenTargets = []
                    preferences.formatOverrides = [:]
                } label: {
                    Label("恢复默认", systemImage: "arrow.counterclockwise")
                        .foregroundStyle(BridgeColor.brandDeep)
                }
            }
        }
        .scrollContentBackground(.hidden)
        .background(BridgeColor.canvas)
        .environment(\.editMode, .constant(.active))
        .navigationTitle("投递目标")
    }

    private func visible(_ id: String) -> Binding<Bool> {
        Binding {
            !preferences.hiddenTargets.contains(id)
        } set: { shown in
            preferences.hiddenTargets.removeAll { $0 == id }
            if !shown { preferences.hiddenTargets.append(id) }
        }
    }

    private func format(_ profile: TargetProfile) -> Binding<DeliveryFormat> {
        Binding {
            profile.format
        } set: { format in
            let builtIn = TargetProfile.builtIn.first { $0.id == profile.id }?.format
            preferences.formatOverrides[profile.id] = format == builtIn ? nil : format.rawValue
        }
    }
}

/// The Files folder picker. `asCopy: false` so the result is the folder
/// itself, which a bookmark can then reopen.
struct FolderPicker: UIViewControllerRepresentable {
    let picked: (URL) -> Void

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: [.folder], asCopy: false)
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ controller: UIDocumentPickerViewController, context: Context) {}

    func makeCoordinator() -> Coordinator { Coordinator(picked: picked) }

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let picked: (URL) -> Void
        init(picked: @escaping (URL) -> Void) { self.picked = picked }

        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
            if let url = urls.first { picked(url) }
        }
    }
}

/// Bundles recent redacted `DiagnosticsLog` records from `inbox.diagnostics`
/// into a single shareable JSON file inside a dedicated temporary directory.
enum DiagnosticsLogExporter {
    static let exportDirectoryName = "DiagnosticsExports"
    static let staleExportAge: TimeInterval = 15 * 60

    static func defaultExportDirectory(fileManager: FileManager = .default) -> URL {
        fileManager.temporaryDirectory.appendingPathComponent(exportDirectoryName, isDirectory: true)
    }

    static func pruneExports(
        in directory: URL,
        olderThan maxAge: TimeInterval = staleExportAge,
        now: Date = Date(),
        fileManager: FileManager = .default
    ) {
        let keys: [URLResourceKey] = [.contentModificationDateKey]
        let files = (try? fileManager.contentsOfDirectory(
            at: directory,
            includingPropertiesForKeys: keys,
            options: [.skipsHiddenFiles]
        )) ?? []
        for file in files {
            let modified = (try? file.resourceValues(forKeys: Set(keys)))?.contentModificationDate ?? .distantPast
            if now.timeIntervalSince(modified) > maxAge {
                try? fileManager.removeItem(at: file)
            }
        }
    }

    static func makeExportFile(
        in inbox: Inbox,
        appVersion: String,
        exportDirectory: URL? = nil,
        now: Date = Date(),
        fileManager: FileManager = .default
    ) throws -> URL? {
        let targetDirectory = exportDirectory ?? defaultExportDirectory(fileManager: fileManager)
        try fileManager.createDirectory(at: targetDirectory, withIntermediateDirectories: true)
        pruneExports(in: targetDirectory, now: now, fileManager: fileManager)

        let keys: [URLResourceKey] = [.contentModificationDateKey]
        let files = (try? fileManager.contentsOfDirectory(
            at: inbox.diagnostics,
            includingPropertiesForKeys: keys,
            options: [.skipsHiddenFiles]
        )) ?? []
        let jsonFiles = files
            .filter { $0.pathExtension.lowercased() == "json" }
            .sorted { lhs, rhs in
                let left = (try? lhs.resourceValues(forKeys: Set(keys)))?.contentModificationDate ?? .distantPast
                let right = (try? rhs.resourceValues(forKeys: Set(keys)))?.contentModificationDate ?? .distantPast
                return left > right
            }
        guard !jsonFiles.isEmpty else { return nil }

        var records: [Any] = []
        for file in jsonFiles {
            guard let data = try? Data(contentsOf: file) else { continue }
            if let object = try? JSONSerialization.jsonObject(with: data) {
                records.append([
                    "file": file.lastPathComponent,
                    "record": object,
                ])
            } else if let raw = String(data: data, encoding: .utf8) {
                records.append([
                    "file": file.lastPathComponent,
                    "raw": raw,
                ])
            }
        }
        guard !records.isEmpty else { return nil }

        let iso = ISO8601DateFormatter()
        let payload: [String: Any] = [
            "appVersion": appVersion,
            "exportedAt": iso.string(from: now),
            "recordCount": records.count,
            "records": records,
        ]
        let output = try JSONSerialization.data(withJSONObject: payload, options: [.prettyPrinted, .sortedKeys])

        let stamp = DateFormatter()
        stamp.locale = Locale(identifier: "en_US_POSIX")
        stamp.dateFormat = "yyyyMMdd-HHmmss"
        let baseName = "WeChatBridge-Diagnostics-\(stamp.string(from: now))"
        var destination = targetDirectory.appendingPathComponent("\(baseName).json")
        if fileManager.fileExists(atPath: destination.path) {
            destination = targetDirectory.appendingPathComponent("\(baseName)-\(UUID().uuidString.prefix(6)).json")
        }
        try output.write(to: destination, options: .atomic)
        return destination
    }
}
