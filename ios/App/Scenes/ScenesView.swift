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
    private var totalCount: Int { preferences.scenes.scenes.count }
    private var enabledCount: Int { preferences.scenes.scenes.filter(\.enabled).count }

    private let gridColumns = [
        GridItem(.flexible(), spacing: 12),
        GridItem(.flexible(), spacing: 12),
    ]

    var body: some View {
        NavigationStack {
            ZStack {
                BridgeAmbientBackdrop()

                ScrollView {
                    VStack(alignment: .leading, spacing: BridgeSpacing.lg) {
                        statusHeaderPill

                        VStack(alignment: .leading, spacing: 10) {
                            sectionHeader("官方场景", count: official.count)
                            LazyVGrid(columns: gridColumns, spacing: 12) {
                                ForEach(official) { scene in
                                    sceneCard(scene)
                                }
                            }
                        }

                        VStack(alignment: .leading, spacing: 10) {
                            sectionHeader("我的场景", count: mine.count)
                            LazyVGrid(columns: gridColumns, spacing: 12) {
                                ForEach(mine) { scene in
                                    sceneCard(scene)
                                        .contextMenu {
                                            Button(role: .destructive) {
                                                withAnimation(.spring(response: 0.28, dampingFraction: 0.8)) {
                                                    preferences.scenes.remove(id: scene.id)
                                                }
                                            } label: {
                                                Label("删除场景", systemImage: "trash")
                                            }
                                        }
                                }
                                newSceneBentoCard
                            }
                        }
                    }
                    .padding(.horizontal, BridgeSpacing.md)
                    .padding(.top, 10)
                    .padding(.bottom, 28)
                }
            }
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

    private var statusHeaderPill: some View {
        HStack(spacing: 10) {
            ZStack {
                Circle()
                    .fill(BridgeColor.brandSoft)
                    .frame(width: 24, height: 24)
                Circle()
                    .fill(enabledCount > 0 ? BridgeColor.brand : Color.secondary.opacity(0.4))
                    .frame(width: 8, height: 8)
            }

            VStack(alignment: .leading, spacing: 2) {
                Text("已启用 \(enabledCount) / \(totalCount) 个场景")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.primary)
                Text("转发时按群名自动匹配")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            Spacer(minLength: 8)

            HStack(spacing: 4) {
                ForEach(0..<min(max(totalCount, 1), 6), id: \.self) { index in
                    let activeThreshold = totalCount > 6
                        ? Int(round(Double(enabledCount) / Double(totalCount) * 6.0))
                        : enabledCount
                    Circle()
                        .fill(index < activeThreshold ? BridgeColor.brand : BridgeColor.hairline)
                        .frame(width: 6, height: 6)
                }
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
        .bridgeCard(
            cornerRadius: 20,
            fill: BridgeColor.surface,
            borderColor: BridgeColor.brand.opacity(enabledCount > 0 ? 0.20 : 0.08)
        )
    }

    private func sectionHeader(_ title: String, count: Int) -> some View {
        HStack(spacing: 6) {
            Text(title)
                .font(.footnote.weight(.semibold))
                .foregroundStyle(.secondary)
            Text("\(count)")
                .font(.caption2.weight(.semibold).monospacedDigit())
                .foregroundStyle(BridgeColor.brandDeep)
                .padding(.horizontal, 7)
                .padding(.vertical, 2)
                .background(BridgeColor.brandSoft, in: Capsule())
        }
        .padding(.horizontal, 4)
    }

    private func sceneCard(_ scene: WeChatScene) -> some View {
        let isOn = enabled(scene).wrappedValue
        let cardShape = RoundedRectangle(cornerRadius: BridgeRadius.card, style: .continuous)

        return NavigationLink {
            SceneEditorView(scene: scene, isNew: false)
        } label: {
            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .top, spacing: 8) {
                    sceneBadge(for: scene, isEnabled: isOn)
                    Spacer(minLength: 48)
                }

                VStack(alignment: .leading, spacing: 5) {
                    Text(scene.name)
                        .font(.headline)
                        .foregroundStyle(.primary)
                        .lineLimit(2)
                        .multilineTextAlignment(.leading)

                    if !scene.summary.isEmpty {
                        Text(scene.summary)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(3)
                            .multilineTextAlignment(.leading)
                    }
                }

                Spacer(minLength: 4)

                HStack(spacing: 6) {
                    Text(scene.isOfficial ? "官方" : "自定义")
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(scene.isOfficial ? BridgeColor.brandDeep : BridgeColor.jade)
                        .padding(.horizontal, 7)
                        .padding(.vertical, 3)
                        .background(
                            scene.isOfficial ? BridgeColor.brandSoft : BridgeColor.jade.opacity(0.14),
                            in: Capsule()
                        )

                    Spacer(minLength: 4)

                    if isOn {
                        HStack(spacing: 4) {
                            Circle()
                                .fill(BridgeColor.brand)
                                .frame(width: 6, height: 6)
                            Text("已启用")
                                .font(.caption2.weight(.semibold))
                                .foregroundStyle(BridgeColor.brandDeep)
                        }
                        .padding(.horizontal, 7)
                        .padding(.vertical, 3)
                        .background(BridgeColor.brandSoft, in: Capsule())
                    } else {
                        Text("未启用")
                            .font(.caption2.weight(.medium))
                            .foregroundStyle(.secondary)
                    }
                }
            }
            .padding(14)
            .frame(maxWidth: .infinity, minHeight: 162, alignment: .topLeading)
            .background {
                ZStack {
                    cardShape.fill(BridgeColor.surface)
                    if isOn {
                        cardShape.fill(
                            LinearGradient(
                                colors: [BridgeColor.brandMist, BridgeColor.surface.opacity(0)],
                                startPoint: .topLeading,
                                endPoint: .bottomTrailing
                            )
                        )
                    }
                }
            }
            .overlay {
                cardShape.strokeBorder(
                    isOn ? BridgeColor.brand.opacity(0.32) : BridgeColor.hairline,
                    lineWidth: isOn ? 1 : 0.75
                )
            }
            .shadow(
                color: isOn ? BridgeColor.brand.opacity(0.08) : Color.black.opacity(0.035),
                radius: isOn ? 10 : 8,
                y: 2
            )
            .animation(.spring(response: 0.28, dampingFraction: 0.8), value: isOn)
        }
        .buttonStyle(.plain)
        .overlay(alignment: .topTrailing) {
            Toggle("", isOn: enabled(scene))
                .labelsHidden()
                .tint(BridgeColor.brand)
                .scaleEffect(0.84, anchor: .trailing)
                .padding(.top, 14)
                .padding(.trailing, 12)
                .accessibilityLabel("启用\(scene.name)")
        }
    }

    private var newSceneBentoCard: some View {
        let cardShape = RoundedRectangle(cornerRadius: BridgeRadius.card, style: .continuous)

        return NavigationLink {
            SceneEditorView(
                scene: WeChatScene(name: "", instruction: "", outputSpec: SceneSettings.standardOutputSpec, enabled: true),
                isNew: true
            )
        } label: {
            VStack(spacing: 10) {
                ZStack {
                    RoundedRectangle(cornerRadius: BridgeRadius.badge, style: .continuous)
                        .fill(BridgeColor.brandSoft)
                        .frame(width: 38, height: 38)
                    Image(systemName: "plus")
                        .font(.body.weight(.semibold))
                        .foregroundStyle(BridgeColor.brandDeep)
                }

                VStack(spacing: 3) {
                    Text("新建场景")
                        .font(.headline)
                        .foregroundStyle(BridgeColor.brandDeep)
                    Text("定制专属提示词")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                }
            }
            .padding(14)
            .frame(maxWidth: .infinity, minHeight: 162)
            .background(BridgeColor.brandMist.opacity(0.75), in: cardShape)
            .overlay {
                cardShape.strokeBorder(
                    BridgeColor.brand.opacity(0.45),
                    style: StrokeStyle(lineWidth: 1.25, dash: [6, 4])
                )
            }
        }
        .buttonStyle(.plain)
    }

    private func sceneBadge(for scene: WeChatScene, isEnabled: Bool) -> some View {
        let symbol = sceneSymbol(for: scene)
        let fillColor: Color = {
            if !isEnabled { return BridgeColor.surfaceSecondary }
            return scene.isOfficial ? BridgeColor.brandSoft : BridgeColor.jade.opacity(0.14)
        }()
        let iconColor: Color = {
            if !isEnabled { return .secondary }
            return scene.isOfficial ? BridgeColor.brandDeep : BridgeColor.jade
        }()

        return ZStack {
            RoundedRectangle(cornerRadius: BridgeRadius.badge, style: .continuous)
                .fill(fillColor)
                .frame(width: 38, height: 38)
            Image(systemName: symbol)
                .font(.system(size: 16, weight: .semibold))
                .foregroundStyle(iconColor)
        }
    }

    private func sceneSymbol(for scene: WeChatScene) -> String {
        let text = "\(scene.name) \(scene.summary)"
        if text.contains("视频") {
            return "play.rectangle.fill"
        }
        if text.contains("公众号") || text.contains("文章") {
            return "newspaper.fill"
        }
        if text.contains("复盘") || text.contains("客户") {
            return "person.2.wave.2.fill"
        }
        if text.contains("周会") || text.contains("项目") {
            return "calendar.badge.clock"
        }
        if text.contains("摘要") || text.contains("日常") {
            return "doc.text.magnifyingglass"
        }
        return scene.isOfficial ? "sparkles" : "wand.and.stars"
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
