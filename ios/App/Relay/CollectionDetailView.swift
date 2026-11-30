import SwiftUI
import WeChatBridgeCore

struct CollectionDetailView: View {
    @EnvironmentObject private var store: RelayStore
    @Environment(\.dismiss) private var dismiss
    let collectionID: UUID
    @State private var name = ""
    @State private var delivering: DeliverySelection?
    @State private var confirmForget = false

    private var collection: BatchCollection? { store.ledger.collections.first { $0.id == collectionID } }

    var body: some View {
        List {
            if let collection {
                Section("名称") {
                    TextField("未命名收集", text: $name)
                        .onSubmit { store.renameCollection(collectionID, to: name) }
                        .listRowBackground(BridgeColor.surface)
                }
                ContinueCollectingSection(last: store.lastBatch(of: collection)?.summary) {
                    store.resumeCollection(collectionID)
                }
                Section {
                    ForEach(store.entries(collection.batchIDs)) { entry in
                        RelayCardView(entry: entry)
                            .listRowBackground(BridgeColor.surface)
                    }
                    .onDelete { offsets in
                        for id in offsets.map({ collection.batchIDs[$0] }) {
                            store.removeFromCollection(id, collection: collectionID)
                        }
                    }
                } header: {
                    Text("\(collection.batchIDs.count) 批")
                } footer: {
                    Text("投递时按时间合并，前后批重叠的消息只留一份。")
                }
                Section {
                    Button("解散收集", role: .destructive) { confirmForget = true }
                        .listRowBackground(BridgeColor.surface)
                } footer: {
                    Text("解散后批次仍留在中转站。")
                }
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .background(BridgeColor.canvas)
        .navigationTitle(collection?.name.isEmpty == false ? collection!.name : "收集")
        .navigationBarTitleDisplayMode(.inline)
        .safeAreaInset(edge: .bottom) {
            BridgeGlassGroup {
                Button {
                    store.renameCollection(collectionID, to: name)
                    delivering = DeliverySelection(batchIDs: orderedIDs, collectionID: collectionID)
                } label: {
                    Label("投递整个收集", systemImage: "paperplane.fill")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(BridgePrimaryCapsuleButtonStyle())
                .disabled(collection?.batchIDs.isEmpty ?? true)
                .padding(6)
                .bridgeGlassCapsule()
            }
            .padding(.horizontal, BridgeSpacing.md)
            .padding(.top, BridgeSpacing.xs)
            .padding(.bottom, BridgeSpacing.sm)
        }
        .onAppear { name = collection?.name ?? "" }
        .onDisappear { if collection != nil, name != collection?.name { store.renameCollection(collectionID, to: name) } }
        .sheet(item: $delivering) { DeliverySheet(selection: $0) }
        .confirmationDialog("解散这个收集？", isPresented: $confirmForget, titleVisibility: .visible) {
            Button("解散", role: .destructive) {
                store.forgetCollection(collectionID)
                dismiss()
            }
        }
        .onChange(of: collection == nil) { gone in if gone { dismiss() } }
    }

    private var orderedIDs: [UUID] {
        collection.map(store.orderedBatchIDs) ?? []
    }
}

/// 「怎么接着收」: WeChat forwards at most 100 messages, so a long chat comes
/// in batches. The last message is the bookmark: searched in WeChat, it puts
/// the user where the next batch starts.
struct ContinueCollectingSection: View {
    let last: RelaySummary?
    /// Copying means the user is about to collect more: into this collection.
    let willContinue: () -> Void
    @State private var copied = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        Section {
            if let last = last?.last {
                HStack(alignment: .top, spacing: 11) {
                    RoundedRectangle(cornerRadius: 2, style: .continuous)
                        .fill(BridgeColor.brand)
                        .frame(width: 3.5)
                    VStack(alignment: .leading, spacing: 8) {
                        HStack(spacing: 5) {
                            Image(systemName: "bookmark.fill")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(BridgeColor.brand)
                            Text("上一批最后一句 · \(last.sender) · \(RelayFormat.day(last.date))")
                                .font(.caption.weight(.medium))
                                .foregroundStyle(BridgeColor.brandDeep)
                                .lineLimit(1)
                        }
                        Text(last.text)
                            .font(.subheadline)
                            .foregroundStyle(.primary)
                            .lineLimit(3)
                        if let anchor = self.last?.anchor {
                            Button {
                                UIPasteboard.general.string = anchor
                                willContinue()
                                withAnimation(reduceMotion ? nil : .spring(response: 0.28, dampingFraction: 0.78)) {
                                    copied = true
                                }
                            } label: {
                                HStack(spacing: 6) {
                                    Image(systemName: copied ? "checkmark.circle.fill" : "doc.on.doc")
                                        .font(.caption.weight(.semibold))
                                    Text(copied ? "已复制「\(anchor)」" : "复制关键词")
                                        .font(.caption.weight(.semibold))
                                        .lineLimit(1)
                                }
                                .foregroundStyle(copied ? Color.white : BridgeColor.brandDeep)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 7)
                                .background(copied ? BridgeColor.brand : BridgeColor.surface, in: Capsule())
                                .overlay(
                                    Capsule()
                                        .strokeBorder(
                                            copied ? Color.clear : BridgeColor.brand.opacity(0.28),
                                            lineWidth: 0.85
                                        )
                                )
                            }
                            .buttonStyle(.borderless)
                            .padding(.top, 2)
                        }
                    }
                }
                .fixedSize(horizontal: false, vertical: true)
                .padding(12)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(
                    BridgeColor.brandMist,
                    in: RoundedRectangle(cornerRadius: BridgeRadius.innerCard, style: .continuous)
                )
                .overlay(
                    RoundedRectangle(cornerRadius: BridgeRadius.innerCard, style: .continuous)
                        .strokeBorder(BridgeColor.brand.opacity(0.18), lineWidth: 0.75)
                )
                .padding(.vertical, 4)
                .listRowBackground(BridgeColor.surface)
            }
            VStack(alignment: .leading, spacing: 10) {
                step(1, "复制关键词，回微信在这个聊天里搜索，定位到这一句")
                step(2, "从它后面开始多选，一次最多 100 条；多选几条重叠的也没关系")
                step(3, "像平时一样分享出来，在分享面板下方的列表里选「分批收集到信息桥」")
            }
            .padding(.vertical, 4)
            .listRowBackground(BridgeColor.surface)
        } header: {
            Text("怎么接着收")
        } footer: {
            Text("找不到「分批收集到信息桥」？在分享面板最下方点「编辑操作」，把它加到个人收藏。")
        }
    }

    private func step(_ number: Int, _ text: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 9) {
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
