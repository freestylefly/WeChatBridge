import SwiftUI
import WeChatBridgeCore

struct RelayCardView: View {
    let entry: RelayEntry
    var collecting = false
    /// Offered on a chat cut off at WeChat's forward limit; nil hides it.
    var startCollecting: (() -> Void)?

    var body: some View {
        HStack(alignment: .top, spacing: 13) {
            KindBadge(kind: entry.summary?.kind)
            VStack(alignment: .leading, spacing: 6) {
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    Text(entry.summary?.title ?? entry.batch.items.first?.displayName ?? "聊天记录")
                        .font(.headline)
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                    Spacer(minLength: 4)
                    StatusTag(entry: entry, collecting: collecting)
                }
                if let summary = entry.summary {
                    VStack(alignment: .leading, spacing: 3) {
                        ForEach(Self.previewLines(summary), id: \.self) { line in
                            Text(line)
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                    }
                    HStack(spacing: 6) {
                        // Where it came from leads: the list is filtered by it.
                        Text([summary.source, Self.counts(summary)].filter { !$0.isEmpty }.joined(separator: " · "))
                            .lineLimit(1)
                        Spacer(minLength: 8)
                        Text(RelayFormat.range(summary.start, summary.end) ?? "收到于 \(RelayFormat.day(entry.batch.createdAt))")
                            .lineLimit(1)
                    }
                    .font(.caption)
                    .foregroundStyle(.tertiary)
                    .padding(.top, 2)
                } else {
                    ProgressView().controlSize(.small)
                }
                if let startCollecting, !collecting, entry.summary?.hitsForwardLimit == true {
                    ForwardLimitHint(action: startCollecting)
                        .padding(.top, 4)
                }
            }
        }
        .padding(.vertical, 4)
    }
}

/// Exactly 100 messages is where WeChat stops a selection, so the chat most
/// likely goes on beyond this batch.
private struct ForwardLimitHint: View {
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(alignment: .firstTextBaseline, spacing: 7) {
                Image(systemName: "exclamationmark.circle.fill")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(BridgeColor.amber)
                // Per-run colours: a button label is otherwise tinted throughout.
                (Text("正好 \(SearchAnchor.forwardLimit) 条，微信一次最多转 \(SearchAnchor.forwardLimit) 条。还有前后的消息？").foregroundColor(.primary)
                    + Text("分批收集").bold().foregroundColor(BridgeColor.brandDeep))
                    .font(.caption)
                    .multilineTextAlignment(.leading)
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 9)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
                BridgeColor.amberSoft,
                in: RoundedRectangle(cornerRadius: BridgeRadius.innerCard, style: .continuous)
            )
            .overlay(
                RoundedRectangle(cornerRadius: BridgeRadius.innerCard, style: .continuous)
                    .strokeBorder(BridgeColor.amber.opacity(0.24), lineWidth: 0.75)
            )
        }
        // Its own tap target inside the row's navigation link.
        .buttonStyle(.borderless)
    }
}

/// Which kind of content a card holds, at a glance.
private struct KindBadge: View {
    let kind: RelaySummary.Kind?

    var body: some View {
        let (symbol, color): (String, Color) = switch kind {
        case .chat: ("bubble.left.and.bubble.right.fill", BridgeColor.brand)
        case .text: ("doc.plaintext.fill", BridgeColor.brandDeep)
        case .link: ("link", BridgeColor.jade)
        case .files: ("exclamationmark.triangle.fill", BridgeColor.amber)
        case nil: ("tray.fill", .secondary)
        }
        let shape = RoundedRectangle(cornerRadius: BridgeRadius.badge, style: .continuous)
        Image(systemName: symbol)
            .font(.system(size: 16, weight: .semibold))
            .foregroundStyle(color)
            .frame(width: 38, height: 38)
            .background(color.opacity(0.12), in: shape)
            .overlay(shape.strokeBorder(color.opacity(0.10), lineWidth: 0.6))
    }
}

extension RelayCardView {
    /// A text's lines as written, except that a bare link shows only its
    /// domain and at most one link is shown.
    static func previewLines(_ summary: RelaySummary) -> [String] {
        guard summary.kind == .text else { return summary.preview }
        var sawLink = false
        return summary.preview.compactMap { line in
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            guard let url = URL(string: trimmed), let scheme = url.scheme, scheme.hasPrefix("http"), let host = url.host else { return line }
            if sawLink { return nil }
            sawLink = true
            return "🔗 \(host)"
        }
    }

    /// `8 条消息 · 3 个附件`; a text file reads `文本`, a link `链接`, and a lone count has no dot.
    static func counts(_ summary: RelaySummary) -> String {
        var parts: [String] = []
        if let count = summary.messageCount {
            parts.append("\(count) 条消息")
        } else if summary.kind == .text {
            parts.append("文本")
        } else if summary.kind == .link, summary.url != nil {
            parts.append("链接")
        }
        if summary.mediaCount > 0 { parts.append("\(summary.mediaCount) 个附件") }
        return parts.joined(separator: " · ")
    }
}

private struct StatusTag: View {
    let entry: RelayEntry
    let collecting: Bool

    var body: some View {
        if entry.summary?.parseFailed == true {
            tag("解析失败", foreground: BridgeColor.amber, background: BridgeColor.amberSoft, border: BridgeColor.amber.opacity(0.20))
        } else if collecting {
            tag("收集中", foreground: BridgeColor.brandDeep, background: BridgeColor.brandSoft, border: BridgeColor.brand.opacity(0.18))
        } else if entry.isDelivered {
            let label = entry.batch.targetName.map { "已投递 · \($0)" } ?? "已投递"
            tag(label, foreground: .secondary, background: BridgeColor.surfaceSecondary, border: BridgeColor.hairline)
        }
    }

    private func tag(_ text: String, foreground: Color, background: Color, border: Color) -> some View {
        Text(text)
            .font(.caption2.weight(.semibold))
            .lineLimit(1)
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .foregroundStyle(foreground)
            .background(background, in: Capsule())
            .overlay(Capsule().strokeBorder(border, lineWidth: 0.6))
    }
}

extension View {
    /// The relay's card look inside a plain List: an opaque crisp card on the
    /// canvas background, drawn as the row background so the disclosure chevron
    /// and edit-mode checkmarks sit neatly inside it.
    func relayCardRow(
        fill: Color = BridgeColor.surface,
        borderColor: Color = BridgeColor.hairline
    ) -> some View {
        listRowBackground(
            Color.clear
                .bridgeCard(
                    cornerRadius: BridgeRadius.card,
                    fill: fill,
                    borderColor: borderColor
                )
                .padding(.vertical, 6)
                .padding(.horizontal, 16)
        )
        .listRowInsets(EdgeInsets(top: 14, leading: 32, bottom: 14, trailing: 32))
        .listRowSeparator(.hidden)
    }
}


struct CollectionCardView: View {
    @EnvironmentObject private var store: RelayStore
    let collection: BatchCollection
    let continueCollecting: () -> Void
    let deliver: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            header
            statusStrip
            // Borderless buttons keep their own tap targets inside the row's NavigationLink.
            HStack(spacing: 10) {
                Button(action: continueCollecting) {
                    Label("继续收集", systemImage: "plus.square.on.square")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(BridgeColor.brandDeep)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 9)
                        .background(BridgeColor.brandSoft, in: Capsule())
                        .overlay(Capsule().strokeBorder(BridgeColor.brand.opacity(0.18), lineWidth: 0.75))
                }
                .buttonStyle(.borderless)

                Button(action: deliver) {
                    Label("完成并投递", systemImage: "paperplane.fill")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Color.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 9)
                        .background(BridgeColor.brand, in: Capsule())
                }
                .buttonStyle(.borderless)
            }
        }
        .padding(.vertical, 4)
    }

    private var header: some View {
        let shape = RoundedRectangle(cornerRadius: BridgeRadius.badge, style: .continuous)
        return HStack(spacing: 13) {
            Image(systemName: "square.stack.3d.up.fill")
                .font(.system(size: 16, weight: .semibold))
                .foregroundStyle(BridgeColor.brand)
                .frame(width: 38, height: 38)
                .background(BridgeColor.brandSoft, in: shape)
                .overlay(shape.strokeBorder(BridgeColor.brand.opacity(0.14), lineWidth: 0.6))
            VStack(alignment: .leading, spacing: 4) {
                Text(collection.name.isEmpty ? "未命名收集" : collection.name)
                    .font(.headline)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                Text(line)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
            Spacer(minLength: 6)
            HStack(spacing: 3) {
                Image(systemName: "pin.fill")
                Text("置顶")
            }
            .font(.caption2.weight(.semibold))
            .foregroundStyle(BridgeColor.brandDeep)
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(BridgeColor.brandSoft, in: Capsule())
        }
    }

    private var statusStrip: some View {
        let anchor = store.lastBatch(of: collection)?.summary?.anchor
        return HStack(spacing: 7) {
            Image(systemName: anchor == nil ? "sparkles" : "bookmark.fill")
                .font(.caption.weight(.semibold))
                .foregroundStyle(BridgeColor.brand)
            if let anchor {
                Text("上一批定位：\(anchor)")
                    .font(.caption)
                    .foregroundStyle(BridgeColor.brandDeep)
                    .lineLimit(1)
            } else {
                Text("继续从微信分批转发即可自动合并到此收集")
                    .font(.caption)
                    .foregroundStyle(BridgeColor.brandDeep)
                    .lineLimit(1)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 11)
        .padding(.vertical, 8)
        .background(
            BridgeColor.brandMist,
            in: RoundedRectangle(cornerRadius: BridgeRadius.innerCard, style: .continuous)
        )
        .overlay(
            RoundedRectangle(cornerRadius: BridgeRadius.innerCard, style: .continuous)
                .strokeBorder(BridgeColor.brand.opacity(0.14), lineWidth: 0.75)
        )
    }

    /// `3 批 · 约 280 条 · 上一批 09:00–09:58`. 「约」: overlapping batches are
    /// deduplicated only when merged.
    private var line: String {
        let count = store.entries(collection.batchIDs).compactMap { $0.summary?.messageCount }.reduce(0, +)
        var parts = ["\(collection.batchIDs.count) 批", "约 \(count) 条"]
        if let last = store.lastBatch(of: collection)?.summary, let range = RelayFormat.range(last.start, last.end) {
            parts.append("上一批 \(range)")
        }
        return parts.joined(separator: " · ")
    }
}
