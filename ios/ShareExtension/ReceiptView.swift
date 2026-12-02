import SwiftUI
import WeChatBridgeCore

@MainActor
final class ReceiptModel: ObservableObject {
    /// One batch of 「分批收集」. Counts are nil when the share was not a
    /// WeChat export the extension could read.
    struct Collected: Equatable {
        let number: Int
        let count: Int?
        let start: Date?
        let end: Date?
        /// What went to the clipboard, for WeChat's search.
        let anchor: String?
    }

    enum State: Equatable {
        case saving
        case saved(names: [String], byteCount: Int64, anchor: String?)
        case collected(Collected)
        case failed(String)
    }

    @Published var state: State = .saving
}

/// One small card over the host app. Only the TXT is read for counts, never
/// the media, so the extension stays well inside its memory ceiling.
struct ReceiptView: View {
    @ObservedObject var model: ReceiptModel
    let done: () -> Void

    var body: some View {
        VStack {
            Spacer()
            VStack(spacing: 14) {
                icon
                VStack(spacing: 5) {
                    Text(title)
                        .font(.headline)
                        .foregroundStyle(.primary)
                    if let detail {
                        Text(detail)
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                            .lineLimit(3)
                    }
                }
                if let hint {
                    Text(hint)
                        .font(.footnote)
                        .foregroundStyle(BridgeColor.brandDeep)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 10)
                        .frame(maxWidth: .infinity)
                        .background(
                            BridgeColor.brandSoft,
                            in: RoundedRectangle(cornerRadius: BridgeRadius.innerCard, style: .continuous)
                        )
                        .overlay(
                            RoundedRectangle(cornerRadius: BridgeRadius.innerCard, style: .continuous)
                                .strokeBorder(BridgeColor.brand.opacity(0.18), lineWidth: 0.75)
                        )
                }
                if model.state != .saving {
                    Button(action: done) {
                        Text("完成")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(BridgePrimaryCapsuleButtonStyle())
                    .padding(.top, 2)
                }
            }
            .padding(24)
            .frame(maxWidth: 320)
            .bridgeGlassCard(cornerRadius: BridgeRadius.floatingSheet)
            .padding(.bottom, 48)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .animation(.easeOut(duration: 0.2), value: model.state)
    }

    private var iconAccent: Color {
        if case .failed = model.state { return BridgeColor.amber }
        return BridgeColor.brand
    }

    @ViewBuilder private var icon: some View {
        ZStack {
            Circle()
                .fill(iconAccent.opacity(0.10))
                .frame(width: 68, height: 68)
            Circle()
                .fill(iconAccent.opacity(0.14))
                .frame(width: 52, height: 52)
            switch model.state {
            case .saving:
                ProgressView()
                    .controlSize(.regular)
                    .tint(BridgeColor.brand)
            case .saved:
                Image(systemName: "checkmark.circle.fill")
                    .font(.system(size: 34, weight: .semibold))
                    .foregroundStyle(BridgeColor.brand)
            case .collected:
                Image(systemName: "square.stack.3d.down.forward.fill")
                    .font(.system(size: 28, weight: .semibold))
                    .foregroundStyle(BridgeColor.brand)
            case .failed:
                Image(systemName: "exclamationmark.triangle.fill")
                    .font(.system(size: 30, weight: .semibold))
                    .foregroundStyle(BridgeColor.amber)
            }
        }
    }

    private var title: String {
        switch model.state {
        case .saving: "正在存入…"
        case .saved: "已存入中转站"
        case .collected(let batch): "已收第 \(batch.number) 批"
        case .failed: "没有存入"
        }
    }

    private var detail: String? {
        switch model.state {
        case .saving:
            return nil
        case .saved(let names, let byteCount, _):
            let head = names.count == 1 ? names[0] : "\(names.count) 个文件"
            return "\(head) · \(ByteFormat.string(byteCount))"
        case .collected(let batch):
            // The title already says how many batches there are.
            var parts: [String] = []
            if let count = batch.count { parts.append("这批 \(count) 条") }
            if let range = RelayFormat.range(batch.start, batch.end) { parts.append(range) }
            return parts.isEmpty ? nil : parts.joined(separator: " · ")
        case .failed(let message):
            return message
        }
    }

    private var hint: String? {
        switch model.state {
        case .collected(let batch):
            let next = "回微信多选下一段，再选「分批收集到信息桥」"
            guard let anchor = batch.anchor else { return next }
            return "已复制这批最后一句「\(anchor)」\n回微信搜索它定位，从下一条接着多选\n再选「分批收集到信息桥」"
        case .saved(_, _, let anchor?):
            return "正好 \(SearchAnchor.forwardLimit) 条，后面可能还有。已复制最后一句「\(anchor)」，回微信搜索它接着选，用「分批收集到信息桥」分批存。"
        default:
            return nil
        }
    }
}
