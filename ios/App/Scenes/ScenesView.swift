import SwiftUI
import UIKit
import UniformTypeIdentifiers
import WeChatBridgeCore

struct ScenesView: View {
    @EnvironmentObject private var preferences: Preferences
    @State private var importing = false
    @State private var creatingNew = false
    @State private var message: String?
    @State private var exportURL: URL?

    private var official: [WeChatScene] { preferences.scenes.scenes.filter(\.isOfficial) }
    private var mine: [WeChatScene] { preferences.scenes.scenes.filter { !$0.isOfficial } }

    var body: some View {
        NavigationStack {
            List {
                Section("官方场景") {
                    ForEach(official) { row($0) }
                }
                Section("我的场景") {
                    if mine.isEmpty {
                        Button {
                            creatingNew = true
                        } label: {
                            HStack(spacing: 12) {
                                ZStack {
                                    RoundedRectangle(cornerRadius: BridgeRadius.badge, style: .continuous)
                                        .fill(BridgeColor.brandSoft)
                                        .frame(width: 34, height: 34)
                                    Image(systemName: "plus")
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(BridgeColor.brandDeep)
                                }
                                VStack(alignment: .leading, spacing: 2) {
                                    Text("还没有自定义场景")
                                        .font(.subheadline.weight(.medium))
                                        .foregroundStyle(.primary)
                                    Text("点右上角「+」新建，或复制官方场景再修改")
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                                Spacer(minLength: 0)
                            }
                            .padding(.vertical, 4)
                        }
                        .buttonStyle(.plain)
                    } else {
                        ForEach(mine) { row($0) }
                            .onDelete { offsets in
                                for scene in offsets.map({ mine[$0] }) { preferences.scenes.remove(id: scene.id) }
                            }
                    }
                }
            }
            .scrollContentBackground(.hidden)
            .background(BridgeColor.canvas)
            .navigationTitle("场景")
            .navigationDestination(isPresented: $creatingNew) {
                SceneEditorView(
                    scene: WeChatScene(name: "", instruction: "", outputSpec: SceneSettings.standardOutputSpec, enabled: true),
                    isNew: true
                )
            }
            .toolbar {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    Button {
                        creatingNew = true
                    } label: {
                        Image(systemName: "plus")
                            .font(.body.weight(.semibold))
                            .foregroundStyle(BridgeColor.brand)
                    }
                    .accessibilityLabel("新建场景")

                    Menu {
                        Button { importing = true } label: { Label("导入场景 JSON", systemImage: "square.and.arrow.down") }
                        Button(action: exportMine) { Label("导出我的场景", systemImage: "square.and.arrow.up") }
                            .disabled(mine.isEmpty)
                    } label: {
                        Image(systemName: "ellipsis.circle")
                    }
                }
            }
            .fileImporter(isPresented: $importing, allowedContentTypes: [.json], allowsMultipleSelection: true) { result in
                importScenes(result)
            }
            .alert("场景", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
                Button("好") { message = nil }
            } message: {
                Text(message ?? "")
            }
        }
    }

    private func row(_ scene: WeChatScene) -> some View {
        NavigationLink {
            SceneEditorView(scene: scene, isNew: false)
        } label: {
            Toggle(isOn: enabled(scene)) {
                HStack(spacing: 12) {
                    sceneBadge(isOfficial: scene.isOfficial)
                    VStack(alignment: .leading, spacing: 3) {
                        HStack(spacing: 6) {
                            Text(scene.name)
                                .font(.body.weight(.medium))
                                .foregroundStyle(.primary)
                            if scene.isOfficial {
                                Text("官方")
                                    .font(.caption2.weight(.semibold))
                                    .foregroundStyle(BridgeColor.brandDeep)
                                    .padding(.horizontal, 6)
                                    .padding(.vertical, 2)
                                    .background(BridgeColor.brandSoft, in: Capsule())
                            }
                        }
                        if !scene.summary.isEmpty {
                            Text(scene.summary)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .lineLimit(2)
                        }
                    }
                }
                .padding(.vertical, 2)
            }
            .tint(BridgeColor.brand)
        }
    }

    private func sceneBadge(isOfficial: Bool) -> some View {
        ZStack {
            RoundedRectangle(cornerRadius: BridgeRadius.badge, style: .continuous)
                .fill(isOfficial ? BridgeColor.brandSoft : BridgeColor.jade.opacity(0.14))
                .frame(width: 34, height: 34)
            Image(systemName: isOfficial ? "sparkles" : "slider.horizontal.3")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(isOfficial ? BridgeColor.brandDeep : BridgeColor.jade)
        }
    }

    private func enabled(_ scene: WeChatScene) -> Binding<Bool> {
        // Not scene(id:) / replace(_:): the first only finds enabled scenes and
        // the second keeps the stored switch, so neither can flip it.
        Binding {
            preferences.scenes.scenes.first { $0.id == scene.id }?.enabled ?? false
        } set: { on in
            guard let index = preferences.scenes.scenes.firstIndex(where: { $0.id == scene.id }) else { return }
            preferences.scenes.scenes[index].enabled = on
        }
    }

    private func importScenes(_ result: Result<[URL], Error>) {
        do {
            var count = 0
            for url in try result.get() {
                let accessing = url.startAccessingSecurityScopedResource()
                defer { if accessing { url.stopAccessingSecurityScopedResource() } }
                let data = try Data(contentsOf: url)
                let decoder = ScenePackage.decoder()
                let packages = try (try? decoder.decode([ScenePackage].self, from: data)) ?? [decoder.decode(ScenePackage.self, from: data)]
                for package in packages {
                    // replace(_:) adds when missing but keeps a stored switch,
                    // so an import turns the scene on afterwards.
                    preferences.scenes.replace(package.scene)
                    if let index = preferences.scenes.scenes.firstIndex(where: { $0.id == package.scene.id }) {
                        preferences.scenes.scenes[index].enabled = true
                    }
                    count += 1
                }
            }
            message = "已导入 \(count) 个场景"
        } catch {
            message = "导入失败：\(error.localizedDescription)"
        }
    }

    private func exportMine() {
        do {
            let data = try ScenePackage.encoder().encode(mine.map { ScenePackage(scene: $0) })
            let url = FileManager.default.temporaryDirectory.appendingPathComponent("信息桥场景.json")
            try data.write(to: url, options: .atomic)
            ActivitySheet.present(items: [url]) { _ in }
        } catch {
            message = "导出失败：\(error.localizedDescription)"
        }
    }
}

struct SceneEditorView: View {
    @EnvironmentObject private var preferences: Preferences
    @Environment(\.dismiss) private var dismiss
    @State var scene: WeChatScene
    let isNew: Bool
    @State private var keywords = ""

    var body: some View {
        Form {
            if scene.isOfficial {
                Section {
                    VStack(alignment: .leading, spacing: 12) {
                        HStack(alignment: .top, spacing: 10) {
                            Image(systemName: "sparkles")
                                .font(.body.weight(.semibold))
                                .foregroundStyle(BridgeColor.brandDeep)
                                .padding(.top, 1)
                            VStack(alignment: .leading, spacing: 3) {
                                Text("官方预设场景")
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundStyle(BridgeColor.brandDeep)
                                Text("官方场景不能直接修改，可以复制成我的场景后再自定义编辑。")
                                    .font(.footnote)
                                    .foregroundStyle(.secondary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }
                        Button {
                            let copy = preferences.scenes.copiedAsUserTask(scene)
                            preferences.scenes.add(copy)
                            dismiss()
                        } label: {
                            Label("复制为我的场景", systemImage: "doc.on.doc")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(BridgePrimaryCapsuleButtonStyle())
                    }
                    .padding(16)
                    .bridgeCard(
                        cornerRadius: BridgeRadius.card,
                        fill: BridgeColor.brandMist,
                        borderColor: BridgeColor.brand.opacity(0.22)
                    )
                    .listRowInsets(EdgeInsets(top: 6, leading: 0, bottom: 6, trailing: 0))
                    .listRowBackground(Color.clear)
                }
            }
            Section("名称") {
                TextField("比如：项目群日报", text: $scene.name)
                TextField("一句话说明", text: $scene.summary)
            }
            .disabled(scene.isOfficial)
            Section("指令") {
                TextEditor(text: $scene.instruction).frame(minHeight: 120)
            }
            .disabled(scene.isOfficial)
            Section("输出规范") {
                TextEditor(text: $scene.outputSpec).frame(minHeight: 100)
            }
            .disabled(scene.isOfficial)
            Section {
                TextField("用逗号分隔", text: $keywords)
            } header: {
                Text("群名关键词")
            } footer: {
                Text("群名含有这些词时，自动选用这个场景。")
            }
            .disabled(scene.isOfficial)
        }
        .scrollContentBackground(.hidden)
        .background(BridgeColor.canvas)
        .navigationTitle(isNew ? "新建场景" : scene.name)
        .toolbar {
            if !scene.isOfficial {
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存", action: save)
                        .fontWeight(.semibold)
                        .foregroundStyle(BridgeColor.brand)
                        .disabled(scene.name.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
        }
        .onAppear { keywords = scene.keywords.joined(separator: "，") }
    }

    private func save() {
        scene.keywords = keywords
            .split(whereSeparator: { $0 == "," || $0 == "，" || $0 == "、" })
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty }
        if isNew { preferences.scenes.add(scene) } else { preferences.scenes.replace(scene) }
        dismiss()
    }
}

/// Binds a chat to scenes. iOS never sees WeChat's title bar, so the chat is
/// known by its summary title and remembered by who speaks in it.
struct SceneBindingView: View {
    @EnvironmentObject private var preferences: Preferences
    @Environment(\.dismiss) private var dismiss
    let summary: RelaySummary
    @State private var chosen: [String] = []

    var body: some View {
        NavigationStack {
            List(preferences.scenes.enabledScenes) { scene in
                let isSelected = chosen.contains(scene.id)
                Button {
                    if let index = chosen.firstIndex(of: scene.id) { chosen.remove(at: index) } else { chosen.append(scene.id) }
                } label: {
                    HStack(spacing: 12) {
                        ZStack {
                            RoundedRectangle(cornerRadius: BridgeRadius.badge, style: .continuous)
                                .fill(scene.isOfficial ? BridgeColor.brandSoft : BridgeColor.jade.opacity(0.14))
                                .frame(width: 32, height: 32)
                            Image(systemName: scene.isOfficial ? "sparkles" : "slider.horizontal.3")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(scene.isOfficial ? BridgeColor.brandDeep : BridgeColor.jade)
                        }
                        VStack(alignment: .leading, spacing: 2) {
                            Text(scene.name)
                                .font(.body.weight(isSelected ? .semibold : .regular))
                                .foregroundStyle(.primary)
                            if !scene.summary.isEmpty {
                                Text(scene.summary)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                    .lineLimit(1)
                            }
                        }
                        Spacer()
                        Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                            .font(.title3)
                            .foregroundStyle(isSelected ? BridgeColor.brand : Color.secondary.opacity(0.35))
                    }
                    .padding(.vertical, 2)
                }
            }
            .scrollContentBackground(.hidden)
            .background(BridgeColor.canvas)
            .navigationTitle("「\(summary.title)」用的场景")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") {
                        preferences.bind(displayName: summary.title, sceneIDs: chosen, senders: Set(summary.senders))
                        dismiss()
                    }
                    .fontWeight(.semibold)
                    .foregroundStyle(BridgeColor.brand)
                }
            }
            .onAppear {
                chosen = preferences.groupMemory[GroupName.normalize(summary.title)]?.boundSceneIDs ?? []
            }
        }
        .presentationDetents([.medium, .large])
    }
}
