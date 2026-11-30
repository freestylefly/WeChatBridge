import SwiftUI
import WeChatBridgeCore

enum RelayFilter: String, CaseIterable, Identifiable {
    case all = "全部"
    case undelivered = "未投递"
    case collecting = "收集中"
    var id: Self { self }
}

/// What a delivery sheet works on: one batch, a one-off merge, or a saved
/// collection (which has its own ledger bookkeeping).
struct DeliverySelection: Identifiable {
    let id = UUID()
    let batchIDs: [UUID]
    var collectionID: UUID?
    /// From a notification: preselect this target and send without a tap.
    var quickTargetID: String?
}

struct RelayListView: View {
    @EnvironmentObject private var store: RelayStore
    @Binding var showsOnboarding: Bool
    @State private var filter: RelayFilter = .all
    /// The app shared from (`RelaySummary.source`); nil shows every app.
    @State private var source: String?
    @State private var editMode: EditMode = .inactive
    @State private var selection = Set<UUID>()
    @State private var delivering: DeliverySelection?
    @ObservedObject private var router = QuickDeliverRouter.shared
    @EnvironmentObject private var preferences: Preferences
    @State private var path: [UUID] = []
    /// What the last 「存图片和附件」 did, for the confirmation.
    @State private var exported: String?
    /// How to pick up the next batch in WeChat, after 「继续收集」.
    @State private var collectNote: String?

    /// Each app that shared something, most items first.
    private var sources: [(name: String, count: Int)] {
        let names = store.visibleEntries.compactMap { $0.summary?.source }
        let counts = Dictionary(names.map { ($0, 1) }, uniquingKeysWith: +)
        return counts.map { (name: $0.key, count: $0.value) }
            .sorted { $0.count == $1.count ? $0.name < $1.name : $0.count > $1.count }
    }

    /// A source whose last item was deleted no longer filters.
    private var activeSource: String? {
        source.flatMap { name in sources.contains { $0.name == name } ? name : nil }
    }

    private var rows: [RelayEntry] {
        var entries = store.visibleEntries
        if let activeSource { entries = entries.filter { $0.summary?.source == activeSource } }
        switch filter {
        case .all: return entries
        case .undelivered: return entries.filter { !$0.isDelivered }
        case .collecting: return entries.filter { store.collectionContaining($0.id) != nil }
        }
    }

    private var undeliveredCount: Int {
        store.visibleEntries.filter { !$0.isDelivered }.count
    }

    private var isEmptyState: Bool {
        store.visibleEntries.isEmpty && store.collections.isEmpty
    }

    var body: some View {
        NavigationStack(path: $path) {
            // Bound only while editing: a live selection swallows taps that
            // should push the detail view.
            List(selection: editMode.isEditing ? $selection : nil) {
                if !store.failures.isEmpty {
                    FailureBanner(failures: store.failures) { store.failures = [] }
                        .relayCardRow(
                            fill: BridgeColor.surface,
                            borderColor: BridgeColor.amber.opacity(0.32)
                        )
                }
                if sources.count > 1 {
                    SourceBar(sources: sources, selection: $source)
                        .selectionDisabled()
                        .listRowBackground(Color.clear)
                        .listRowSeparator(.hidden)
                        .listRowInsets(EdgeInsets(top: 6, leading: 0, bottom: 6, trailing: 0))
                }
                // Collections gather WeChat chats only.
                if filter != .undelivered, activeSource == nil || activeSource == ShareSource.wechat {
                    ForEach(store.collections) { collection in
                        NavigationLink {
                            CollectionDetailView(collectionID: collection.id)
                        } label: {
                            CollectionCardView(collection: collection) {
                                continueCollecting(collection)
                            } deliver: {
                                delivering = DeliverySelection(batchIDs: store.orderedBatchIDs(of: collection), collectionID: collection.id)
                            }
                        }
                        .selectionDisabled()
                        .relayCardRow(
                            fill: BridgeColor.surface,
                            borderColor: BridgeColor.brand.opacity(0.24)
                        )
                    }
                }
                ForEach(rows) { entry in
                    NavigationLink(value: entry.id) {
                        RelayCardView(entry: entry, collecting: store.collectionContaining(entry.id) != nil) {
                            store.addToCollection(entry.id)
                            if let collection = store.collectionContaining(entry.id) { continueCollecting(collection) }
                        }
                    }
                    .relayCardRow()
                    .contextMenu { deliverMenu(entry) }
                    .swipeActions(edge: .trailing) {
                        Button(role: .destructive) { store.delete([entry.id]) } label: { Label("删除", systemImage: "trash") }
                    }
                    .swipeActions(edge: .leading) {
                        Button { delivering = DeliverySelection(batchIDs: [entry.id]) } label: { Label("投递", systemImage: "paperplane") }
                            .tint(BridgeColor.brand)
                    }
                }
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .background(BridgeColor.canvas)
            .safeAreaInset(edge: .top, spacing: 0) {
                if !isEmptyState {
                    FilterPillBar(filter: $filter, undeliveredCount: undeliveredCount)
                }
            }
            .overlay {
                if isEmptyState {
                    EmptyRelayView { showsOnboarding = true }
                }
            }
            .navigationTitle("中转站")
            .navigationDestination(for: UUID.self) { id in
                RelayDetailView(batchID: id)
            }
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    EditButton().disabled(store.visibleEntries.isEmpty)
                }
                if editMode.isEditing {
                    ToolbarItemGroup(placement: .bottomBar) {
                        Button("合并投递") {
                            delivering = DeliverySelection(batchIDs: orderedSelection)
                            editMode = .inactive
                        }
                        .disabled(selection.isEmpty)
                        Spacer()
                        // Bar items get a tight width; without this the count truncates to "已选…".
                        Text("已选 \(selection.count) 条").font(.footnote).foregroundStyle(.secondary).fixedSize()
                        Spacer()
                        Button("删除", role: .destructive) {
                            store.delete(selection)
                            selection.removeAll()
                            editMode = .inactive
                        }
                        .disabled(selection.isEmpty)
                    }
                }
            }
            // The tab bar would cover the edit actions in the bottom bar.
            // `.automatic`, not `.visible`: a pushed detail view hides it too.
            .toolbar(editMode.isEditing ? .hidden : .automatic, for: .tabBar)
            .environment(\.editMode, $editMode)
            .refreshable { store.reload() }
            .safeAreaInset(edge: .bottom) {
                if !store.pendingDeletion.isEmpty {
                    UndoToast(count: store.pendingDeletion.count) { store.undoDeletion() }
                }
            }
            .alert("出错了", isPresented: Binding(get: { store.lastError != nil }, set: { if !$0 { store.lastError = nil } })) {
                Button("好") { store.lastError = nil }
            } message: {
                Text(store.lastError ?? "")
            }
            .alert("存图片和附件", isPresented: Binding(get: { exported != nil }, set: { if !$0 { exported = nil } })) {
                Button("好") { exported = nil }
            } message: {
                Text(exported ?? "")
            }
            .alert("接着收集", isPresented: Binding(get: { collectNote != nil }, set: { if !$0 { collectNote = nil } })) {
                Button("好") { collectNote = nil }
            } message: {
                Text(collectNote ?? "")
            }
            .sheet(item: $delivering) { selection in
                DeliverySheet(selection: selection)
            }
            .onAppear(perform: takeQuickRequest)
            .onChange(of: router.pending) { _ in takeQuickRequest() }
            .onChange(of: router.open) { open in
                guard let open, store.entry(open.batchID) != nil else { return }
                editMode = .inactive
                // The finished delivery sheet would otherwise sit over the chat.
                delivering = nil
                path = [open.batchID]
            }
        }
    }

    /// Long-press: straight to a recent target's share sheet, or the full panel.
    @ViewBuilder
    private func deliverMenu(_ entry: RelayEntry) -> some View {
        Section("投递到") {
            ForEach(preferences.targets.prefix(QuickDeliver.maxTargets)) { profile in
                Button {
                    delivering = DeliverySelection(batchIDs: [entry.id], quickTargetID: profile.id)
                } label: {
                    if let logo = profile.logo {
                        Label(profile.displayName, image: logo)
                    } else {
                        Label(profile.displayName, systemImage: profile.symbol)
                    }
                }
            }
            Button {
                delivering = DeliverySelection(batchIDs: [entry.id])
            } label: {
                Label("选择目标…", systemImage: "square.grid.2x2")
            }
        }
        Button { exportForPicking(entry) } label: { Label("存图片和附件", systemImage: "square.and.arrow.down.on.square") }
        if store.collectionContaining(entry.id) == nil {
            Button { store.addToCollection(entry.id) } label: { Label("加入收集", systemImage: "tray.and.arrow.down") }
        }
        Button(role: .destructive) { store.delete([entry.id]) } label: { Label("删除", systemImage: "trash") }
    }

    /// The extension cannot be opened from here, so this points the way:
    /// the collection takes the next batches, and the last message goes to
    /// the clipboard for WeChat's search.
    private func continueCollecting(_ collection: BatchCollection) {
        store.resumeCollection(collection.id)
        let steps = "从下一条开始多选，分享时在下方列表选「分批收集到信息桥」。"
        if let anchor = store.lastBatch(of: collection)?.summary?.anchor {
            UIPasteboard.general.string = anchor
            collectNote = "已复制最后一句「\(anchor)」。回微信在这个聊天里搜索它定位，\(steps)"
        } else {
            collectNote = "回微信找到上一批的最后一条，\(steps)"
        }
    }

    private func exportForPicking(_ entry: RelayEntry) {
        let job = FilesExport.Job(batch: entry.batch, name: FilesExport.folderName(for: entry))
        Task {
            do {
                exported = try await FilesExport.exportForPicking([job]).message
            } catch {
                store.lastError = error.localizedDescription
            }
        }
    }

    private func takeQuickRequest() {
        guard let request = router.pending else { return }
        router.pending = nil
        // The share may have landed a moment ago, before any reload.
        store.reload()
        guard store.entry(request.batchID) != nil else {
            store.lastError = "这批内容已不在中转站。"
            return
        }
        editMode = .inactive
        delivering = DeliverySelection(batchIDs: [request.batchID], quickTargetID: request.targetID)
    }

    /// Time order, so a merge reads oldest first whatever order the user tapped.
    private var orderedSelection: [UUID] {
        store.visibleEntries
            .filter { selection.contains($0.id) }
            .sorted { ($0.summary?.start ?? $0.batch.createdAt) < ($1.summary?.start ?? $1.batch.createdAt) }
            .map(\.id)
    }
}

/// Floating Liquid Glass segmented capsule for switching relay status filters.
private struct FilterPillBar: View {
    @Binding var filter: RelayFilter
    let undeliveredCount: Int
    @Namespace private var pillNamespace
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        BridgeGlassGroup {
            HStack(spacing: 4) {
                ForEach(RelayFilter.allCases) { item in
                    let isSelected = filter == item
                    Button {
                        withAnimation(reduceMotion ? nil : .spring(response: 0.3, dampingFraction: 0.82)) {
                            filter = item
                        }
                    } label: {
                        HStack(spacing: 5) {
                            Text(item.rawValue)
                                .font(.subheadline.weight(isSelected ? .semibold : .medium))
                            if item == .undelivered && undeliveredCount > 0 {
                                Text("\(undeliveredCount)")
                                    .font(.caption2.weight(.bold))
                                    .monospacedDigit()
                                    .foregroundStyle(isSelected ? Color.white : BridgeColor.brandDeep)
                                    .padding(.horizontal, 6)
                                    .padding(.vertical, 2)
                                    .background(
                                        isSelected ? Color.white.opacity(0.24) : BridgeColor.brandSoft,
                                        in: Capsule()
                                    )
                            }
                        }
                        .foregroundStyle(isSelected ? Color.white : Color.primary.opacity(0.8))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 8)
                        .background {
                            if isSelected {
                                Capsule()
                                    .fill(BridgeColor.brand)
                                    .matchedGeometryEffect(id: "relayFilterPill", in: pillNamespace)
                            }
                        }
                        .contentShape(Capsule())
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(4)
            .bridgeGlassCapsule(interactive: true)
        }
        .padding(.horizontal, BridgeSpacing.md)
        .padding(.top, BridgeSpacing.xs)
        .padding(.bottom, BridgeSpacing.sm)
    }
}

/// One chip per app that shared something, with how many items each.
private struct SourceBar: View {
    let sources: [(name: String, count: Int)]
    @Binding var selection: String?

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                chip("全部", count: sources.reduce(0) { $0 + $1.count }, selected: selection == nil) { selection = nil }
                ForEach(sources, id: \.name) { source in
                    chip(source.name, count: source.count, selected: selection == source.name) {
                        selection = selection == source.name ? nil : source.name
                    }
                }
            }
            .padding(.horizontal, BridgeSpacing.md)
        }
    }

    private func chip(_ title: String, count: Int, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 5) {
                Text(title)
                Text("\(count)")
                    .font(.caption.weight(.semibold))
                    .monospacedDigit()
                    .foregroundStyle(selected ? Color.white.opacity(0.85) : Color.secondary)
            }
            .font(.subheadline.weight(.medium))
            .padding(.horizontal, 13)
            .padding(.vertical, 7)
            .foregroundStyle(selected ? Color.white : Color.primary)
            .background(selected ? BridgeColor.brand : BridgeColor.surface, in: Capsule())
            .overlay(
                Capsule()
                    .strokeBorder(selected ? Color.clear : BridgeColor.hairline, lineWidth: 0.75)
            )
        }
        .buttonStyle(.borderless)
    }
}

private struct FailureBanner: View {
    let failures: [ShareFailure]
    let dismiss: () -> Void

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.system(size: 15, weight: .semibold))
                .foregroundStyle(BridgeColor.amber)
                .frame(width: 34, height: 34)
                .background(
                    BridgeColor.amberSoft,
                    in: RoundedRectangle(cornerRadius: BridgeRadius.badge, style: .continuous)
                )
            VStack(alignment: .leading, spacing: 3) {
                Text("有 \(failures.count) 次分享没有保存成功")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.primary)
                if let last = failures.last {
                    Text(last.message)
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            Spacer(minLength: 8)
            Button(action: dismiss) {
                Image(systemName: "xmark")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
                    .frame(width: 26, height: 26)
                    .background(BridgeColor.surfaceSecondary, in: Circle())
            }
            .buttonStyle(.borderless)
            .accessibilityLabel("关闭")
        }
        .padding(.vertical, 2)
    }
}

private struct EmptyRelayView: View {
    let showGuide: () -> Void

    var body: some View {
        ZStack {
            BridgeAmbientBackdrop()
            VStack(spacing: BridgeSpacing.lg) {
                ZStack {
                    Circle()
                        .fill(BridgeColor.brandMist)
                        .frame(width: 112, height: 112)
                    Circle()
                        .fill(BridgeColor.brandSoft)
                        .frame(width: 84, height: 84)
                        .overlay(
                            Circle()
                                .strokeBorder(BridgeColor.brand.opacity(0.18), lineWidth: 1)
                        )
                    Image(systemName: "tray.and.arrow.down.fill")
                        .font(.system(size: 34, weight: .semibold))
                        .foregroundStyle(BridgeColor.brand)
                }

                VStack(spacing: 8) {
                    Text("还没有收到聊天记录")
                        .font(.title3.weight(.bold))
                        .foregroundStyle(.primary)
                    Text("在微信多选消息转发到「信息桥」，或从 Safari、X 分享链接进来，都会汇总在这里。")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                }

                VStack(alignment: .leading, spacing: 11) {
                    stepRow(1, "在微信聊天里多选消息，点「转发」")
                    stepRow(2, "在分享面板里选择「信息桥」")
                    stepRow(3, "回到中转站，一键投递给 AI 或笔记")
                }
                .padding(BridgeSpacing.md)
                .frame(maxWidth: .infinity, alignment: .leading)
                .bridgeCard(cornerRadius: BridgeRadius.card)

                Button(action: showGuide) {
                    Label("怎么分享过来", systemImage: "sparkles")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(BridgePrimaryCapsuleButtonStyle())
            }
            .padding(.horizontal, BridgeSpacing.xl)
            .frame(maxWidth: 420)
        }
    }

    private func stepRow(_ number: Int, _ text: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 10) {
            Text("\(number)")
                .font(.caption.weight(.bold))
                .foregroundStyle(Color.white)
                .frame(width: 20, height: 20)
                .background(BridgeColor.brand, in: Circle())
            Text(text)
                .font(.subheadline)
                .foregroundStyle(.primary)
        }
    }
}

private struct UndoToast: View {
    let count: Int
    let undo: () -> Void

    var body: some View {
        BridgeGlassGroup {
            HStack(spacing: 12) {
                Image(systemName: "trash.slash.fill")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.secondary)
                Text("已删除 \(count) 条")
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(.primary)
                Spacer(minLength: 8)
                Button(action: undo) {
                    Text("撤销")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Color.white)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 7)
                        .background(BridgeColor.brand, in: Capsule())
                }
                .buttonStyle(.plain)
            }
            .padding(.leading, 18)
            .padding(.trailing, 8)
            .padding(.vertical, 8)
            .bridgeGlassCapsule()
        }
        .padding(.horizontal, BridgeSpacing.md)
        .padding(.bottom, BridgeSpacing.sm)
        .transition(.move(edge: .bottom).combined(with: .opacity))
    }
}
