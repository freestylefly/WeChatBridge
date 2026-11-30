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

    enum FolderKind: Identifiable {
        case obsidian, folder
        var id: Self { self }
    }

    private var appVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    brandHeaderCard
                        .listRowInsets(EdgeInsets(top: 4, leading: 0, bottom: 4, trailing: 0))
                        .listRowBackground(Color.clear)
                }

                Section {
                    LabeledContent {
                        Text(FolderBookmark.name(of: preferences.obsidianBookmark) ?? "未选择")
                            .foregroundStyle(preferences.obsidianBookmark == nil ? .secondary : .primary)
                    } label: {
                        settingsLabel("Obsidian 库", symbol: "book.closed.fill", tint: BridgeColor.jade)
                    }
                    Button {
                        picking = .obsidian
                    } label: {
                        settingsLabel("选择 Obsidian 库", symbol: "folder.badge.plus", tint: BridgeColor.brand)
                    }
                    // A bare TextField shows only its value, which reads as a stray "信息桥" row.
                    LabeledContent {
                        TextField("子文件夹", text: $preferences.obsidianSubfolder)
                            .multilineTextAlignment(.trailing)
                    } label: {
                        settingsLabel("子文件夹", symbol: "folder.fill", tint: BridgeColor.jade)
                    }
                } header: {
                    Text("Obsidian")
                } footer: {
                    Text("需要先在「文件」App 里能看到 Obsidian 的库。笔记写入「库/子文件夹」。")
                }

                Section("默认文件夹") {
                    LabeledContent {
                        Text(FolderBookmark.name(of: preferences.folderBookmark) ?? "未选择")
                            .foregroundStyle(preferences.folderBookmark == nil ? .secondary : .primary)
                    } label: {
                        settingsLabel("文件夹", symbol: "externaldrive.fill", tint: BridgeColor.brandDeep)
                    }
                    Button {
                        picking = .folder
                    } label: {
                        settingsLabel("选择默认文件夹", symbol: "folder.badge.plus", tint: BridgeColor.brand)
                    }
                    LabeledContent {
                        TextField("子文件夹", text: $preferences.folderSubfolder)
                            .multilineTextAlignment(.trailing)
                    } label: {
                        settingsLabel("子文件夹", symbol: "folder.fill", tint: BridgeColor.brandDeep)
                    }
                }

                Section {
                    Toggle(isOn: $preferences.quickDeliver) {
                        settingsLabel("分享后提醒我投递", symbol: "bell.badge.fill", tint: BridgeColor.brand)
                    }
                    .tint(BridgeColor.brand)
                    .onChange(of: preferences.quickDeliver) { on in
                        guard on else { return }
                        Task { _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) }
                    }
                    Toggle(isOn: $preferences.liveActivity) {
                        settingsLabel("投递时显示在灵动岛", symbol: "platter.filled.top.and.arrow.up.iphone", tint: BridgeColor.jade)
                    }
                    .tint(BridgeColor.brand)
                    .onChange(of: preferences.liveActivity) { on in
                        if !on { DeliveryActivityController.endAll() }
                    }
                } header: {
                    Text("快速投递")
                } footer: {
                    Text("从微信分享进来后弹一条通知：点一下直接打开分享面板，投递到上次的目标；长按通知可以换成别的目标。\n投递到别的 App 后，灵动岛和锁屏上会留一个入口：点一下回到这段聊天，也能再复制一次提示词。")
                }

                Section("投递目标") {
                    NavigationLink {
                        TargetSettingsView()
                    } label: {
                        settingsLabel("调整目标", symbol: "arrow.up.forward.app.fill", tint: BridgeColor.brand)
                    }
                }

                Section {
                    Picker(selection: $preferences.imagesInPDF) {
                        Text("和文字合成一个 PDF").tag(true)
                        Text("只发 TXT，图片存到「照片」").tag(false)
                    } label: {
                        settingsLabel("图片怎么发", symbol: "photo.on.rectangle.angled", tint: BridgeColor.amber)
                    }
                } header: {
                    Text("豆包、千问等")
                } footer: {
                    Text("PDF：聊天记录和图片一次发过去，图片插在对应的消息下面。\nTXT：对方收到纯文字，图片和视频存到「照片」，需要时在对方 App 里点「相册」再加。\n两种方式下，视频存到「照片」，其他附件都放到「文件 › 我的iPhone › 信息桥」。")
                }

                Section("历史") {
                    Picker(selection: $preferences.retentionDays) {
                        Text("1 天").tag(1)
                        Text("7 天").tag(7)
                        Text("30 天").tag(30)
                        Text("一直保留").tag(0)
                    } label: {
                        settingsLabel("保留已收到的记录", symbol: "clock.arrow.circlepath", tint: BridgeColor.jade)
                    }
                }

                Section {
                    Button {
                        showsOnboarding = true
                    } label: {
                        settingsLabel("重新查看使用引导", symbol: "book.pages.fill", tint: BridgeColor.brand)
                    }
                }
            }
            .scrollContentBackground(.hidden)
            .background(BridgeColor.canvas)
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
        }
    }

    private var brandHeaderCard: some View {
        HStack(spacing: 14) {
            ZStack {
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .fill(
                        LinearGradient(
                            colors: [BridgeColor.brand, BridgeColor.brandDeep],
                            startPoint: .topLeading,
                            endPoint: .bottomTrailing
                        )
                    )
                    .frame(width: 50, height: 50)
                    .shadow(color: BridgeColor.brand.opacity(0.24), radius: 8, y: 3)
                Image(systemName: "point.3.filled.connected.trianglepath.dotted")
                    .font(.title3.weight(.semibold))
                    .foregroundStyle(.white)
            }
            VStack(alignment: .leading, spacing: 5) {
                HStack(spacing: 8) {
                    Text("信息桥")
                        .font(.headline)
                        .foregroundStyle(.primary)
                    if !appVersion.isEmpty {
                        Text("v\(appVersion)")
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(BridgeColor.brandDeep)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 2)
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

    private func settingsLabel(_ title: String, symbol: String, tint: Color) -> some View {
        Label {
            Text(title)
        } icon: {
            ZStack {
                RoundedRectangle(cornerRadius: 7, style: .continuous)
                    .fill(tint.opacity(0.14))
                    .frame(width: 28, height: 28)
                Image(systemName: symbol)
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(tint)
            }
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
