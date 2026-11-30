import QuickLook
import SwiftUI
import WeChatBridgeCore

/// A batch read back as the chat it came from.
struct RelayDetailView: View {
    @EnvironmentObject private var store: RelayStore
    @EnvironmentObject private var preferences: Preferences
    let batchID: UUID

    @State private var loaded: LoadedTranscript?
    @State private var loadError: String?
    @State private var delivering: DeliverySelection?
    @State private var binding = false
    @State private var previewURL: URL?
    @State private var toast: String?

    private var entry: RelayEntry? { store.entry(batchID) }

    var body: some View {
        Group {
            if let entry {
                content(entry)
            } else {
                ContentUnavailableView("这批记录已删除", systemImage: "tray")
            }
        }
        .navigationTitle(entry?.summary?.title ?? "聊天记录")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if let entry, entry.summary?.kind == .chat {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("绑定场景") { binding = true }
                }
            }
        }
        // The actions float over the content; the tab bar would only stack
        // a second bar under them.
        .toolbar(.hidden, for: .tabBar)
        .safeAreaInset(edge: .bottom) {
            if entry != nil { actionBar }
        }
        .task(id: batchID) { await load() }
        .sheet(item: $delivering) { DeliverySheet(selection: $0) }
        .sheet(isPresented: $binding) {
            if let summary = entry?.summary { SceneBindingView(summary: summary) }
        }
        .quickLookPreview($previewURL)
        .overlay(alignment: .top) { ToastView(text: $toast) }
    }

    @ViewBuilder
    private func content(_ entry: RelayEntry) -> some View {
        if entry.summary?.kind == .link {
            linkContent(entry)
        } else if let loaded, let text = loaded.text {
            PlainTextView(text: text)
        } else if let loaded {
            TranscriptView(transcript: loaded)
        } else if entry.summary?.parseFailed == true || loadError != nil {
            ScrollView {
                VStack(alignment: .leading, spacing: BridgeSpacing.md) {
                    if let loadError {
                        Label(loadError, systemImage: "exclamationmark.circle")
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .padding(14)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .bridgeCard()
                    }
                    VStack(alignment: .leading, spacing: 8) {
                        Text("文件")
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(.secondary)
                            .padding(.horizontal, 4)
                        VStack(spacing: 0) {
                            ForEach(Array(entry.batch.items.enumerated()), id: \.element.id) { index, item in
                                if index > 0 {
                                    Divider()
                                        .overlay(BridgeColor.hairline)
                                        .padding(.vertical, 10)
                                }
                                Button { previewURL = item.url } label: {
                                    HStack(spacing: 12) {
                                        Image(systemName: "doc")
                                            .font(.system(size: 16, weight: .semibold))
                                            .foregroundStyle(BridgeColor.brandDeep)
                                            .frame(width: 36, height: 36)
                                            .background(
                                                BridgeColor.brandSoft,
                                                in: RoundedRectangle(cornerRadius: 10, style: .continuous)
                                            )
                                        Text(item.displayName)
                                            .font(.subheadline.weight(.medium))
                                            .foregroundStyle(.primary)
                                            .lineLimit(1)
                                            .truncationMode(.middle)
                                        Spacer(minLength: 8)
                                        Text(ByteFormat.string(item.byteCount))
                                            .font(.footnote.monospacedDigit())
                                            .foregroundStyle(.secondary)
                                    }
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                            }
                        }
                        .padding(14)
                        .bridgeCard()
                    }
                }
                .padding(BridgeSpacing.md)
            }
            .background(BridgeColor.canvas)
        } else {
            ProgressView("正在读取…")
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(BridgeColor.canvas)
        }
    }

    /// A shared link: open it, read the text that came with it, and any files.
    private func linkContent(_ entry: RelayEntry) -> some View {
        let origin = ShareOrigin.read(in: entry.batch.directory)
        let files = entry.batch.items.filter { $0.contentType != ShareOrigin.noteContentType }
        return ScrollView {
            VStack(alignment: .leading, spacing: BridgeSpacing.lg) {
                VStack(alignment: .leading, spacing: 14) {
                    if let title = origin?.title {
                        Text(title)
                            .font(.headline)
                            .foregroundStyle(.primary)
                    }
                    if let url = origin?.url {
                        Link(destination: url) {
                            HStack(spacing: 12) {
                                Image(systemName: "safari")
                                    .font(.system(size: 17, weight: .semibold))
                                    .foregroundStyle(BridgeColor.brandDeep)
                                    .frame(width: 38, height: 38)
                                    .background(
                                        BridgeColor.brandSoft,
                                        in: RoundedRectangle(cornerRadius: 10, style: .continuous)
                                    )
                                Text(url.absoluteString)
                                    .font(.subheadline.weight(.medium))
                                    .foregroundStyle(BridgeColor.brandDeep)
                                    .lineLimit(2)
                                    .multilineTextAlignment(.leading)
                                Spacer(minLength: 4)
                                Image(systemName: "arrow.up.right")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(BridgeColor.brandDeep.opacity(0.75))
                            }
                            .padding(10)
                            .background(
                                BridgeColor.brandMist,
                                in: RoundedRectangle(cornerRadius: BridgeRadius.innerCard, style: .continuous)
                            )
                        }
                        .contextMenu {
                            Button { UIPasteboard.general.url = url } label: { Label("复制链接", systemImage: "doc.on.doc") }
                        }
                    }
                    if let text = origin?.text {
                        Text(text)
                            .font(.body)
                            .lineSpacing(4)
                            .foregroundStyle(.primary)
                            .textSelection(.enabled)
                    }
                    if let source = entry.summary?.source {
                        HStack(spacing: 6) {
                            Image(systemName: "link")
                                .font(.caption2)
                            Text("来自 \(source)")
                                .font(.caption)
                        }
                        .foregroundStyle(.secondary)
                        .padding(.top, 2)
                    }
                }
                .padding(16)
                .frame(maxWidth: .infinity, alignment: .leading)
                .bridgeCard()

                if !files.isEmpty {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("文件")
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(.secondary)
                            .padding(.horizontal, 4)
                        VStack(spacing: 0) {
                            ForEach(Array(files.enumerated()), id: \.element.id) { index, item in
                                if index > 0 {
                                    Divider()
                                        .overlay(BridgeColor.hairline)
                                        .padding(.vertical, 10)
                                }
                                Button { previewURL = item.url } label: {
                                    HStack(spacing: 12) {
                                        Image(systemName: "doc")
                                            .font(.system(size: 16, weight: .semibold))
                                            .foregroundStyle(BridgeColor.brandDeep)
                                            .frame(width: 36, height: 36)
                                            .background(
                                                BridgeColor.brandSoft,
                                                in: RoundedRectangle(cornerRadius: 10, style: .continuous)
                                            )
                                        Text(item.displayName)
                                            .font(.subheadline.weight(.medium))
                                            .foregroundStyle(.primary)
                                            .lineLimit(1)
                                            .truncationMode(.middle)
                                        Spacer(minLength: 8)
                                        Image(systemName: "chevron.right")
                                            .font(.caption.weight(.semibold))
                                            .foregroundStyle(.tertiary)
                                    }
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                            }
                        }
                        .padding(14)
                        .bridgeCard()
                    }
                }
            }
            .padding(BridgeSpacing.md)
        }
        .background(BridgeColor.canvas)
    }

    private var actionBar: some View {
        let inCollection = store.collectionContaining(batchID) != nil
        return BridgeGlassGroup(spacing: 10) {
            HStack(spacing: 10) {
                Button {
                    store.addToCollection(batchID)
                    toast = "已加入收集"
                } label: {
                    Label(
                        inCollection ? "已在收集中" : "加入收集",
                        systemImage: inCollection ? "checkmark.circle.fill" : "square.stack.3d.up"
                    )
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(inCollection ? BridgeColor.brandDeep : .primary)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 14)
                    .bridgeGlassCapsule(tint: inCollection ? BridgeColor.brand : nil, interactive: !inCollection)
                }
                .buttonStyle(.plain)
                .disabled(inCollection)

                Button {
                    delivering = DeliverySelection(batchIDs: [batchID])
                } label: {
                    Label("投递", systemImage: "paperplane.fill")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(BridgePrimaryCapsuleButtonStyle())
            }
        }
        .padding(.horizontal, BridgeSpacing.md)
        .padding(.top, 8)
        .padding(.bottom, 10)
    }

    private func load() async {
        guard let entry, loaded == nil else { return }
        let batch = entry.batch
        let result = await Task.detached(priority: .userInitiated) { LoadedTranscript.load(batch) }.value
        switch result {
        case .success(let transcript): loaded = transcript
        case .failure(let error): loadError = error.localizedDescription
        case nil: break
        }
    }
}

/// The parsed transcript plus where its media was unpacked.
struct LoadedTranscript {
    let records: [WeChatTranscriptRecord]
    /// Set instead of `records` when the text is not in chat-record layout.
    var text: String?
    let mediaDirectory: URL
    /// Leaf file name → unpacked path relative to `mediaDirectory`.
    let media: [String: String]

    func url(for name: String) -> URL? {
        media[name].map { mediaDirectory.appendingPathComponent($0) }
    }

    /// nil: no WeChat archive among the batch's files.
    static func load(_ batch: ReadyBatch) -> Result<LoadedTranscript, Error>? {
        var fallback: (Data, WeChatNativeArchive.Transcript)?
        for item in batch.items where item.url.pathExtension.lowercased() == "zip" {
            do {
                let data = try Data(contentsOf: item.url, options: .mappedIfSafe)
                guard let transcript = try WeChatNativeArchive.transcript(data) else { continue }
                // A chat export later in the batch wins, as in the summary.
                if transcript.records == nil, fallback == nil { fallback = (data, transcript) }
                guard let records = transcript.records else { continue }
                return .success(try loaded(records: records, text: nil, data: data, transcript: transcript, batchID: batch.id))
            } catch {
                return .failure(error)
            }
        }
        guard let (data, transcript) = fallback else { return nil }
        return Result { try loaded(records: [], text: transcript.body, data: data, transcript: transcript, batchID: batch.id) }
    }

    private static func loaded(
        records: [WeChatTranscriptRecord], text: String?, data: Data,
        transcript: WeChatNativeArchive.Transcript, batchID: UUID
    ) throws -> LoadedTranscript {
        let extracted = try RelayFiles.extract(data, batchID: batchID)
        var media: [String: String] = [:]
        for name in extracted.names where !name.hasSuffix("/") && name != transcript.path {
            media[(name as NSString).lastPathComponent] = name
        }
        return LoadedTranscript(records: records, text: text, mediaDirectory: extracted.directory, media: media)
    }
}

struct ToastView: View {
    @Binding var text: String?

    var body: some View {
        if let text {
            HStack(spacing: 8) {
                Circle()
                    .fill(BridgeColor.brand)
                    .frame(width: 7, height: 7)
                Text(text)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(.primary)
                    .multilineTextAlignment(.leading)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .bridgeGlassCapsule()
            .padding(.horizontal, BridgeSpacing.md)
            .padding(.top, 8)
            .transition(.move(edge: .top).combined(with: .opacity))
            .task(id: text) {
                // Two seconds for a short line; a few-line report needs reading time.
                let seconds = max(2, Double(text.count) / 12)
                try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
                withAnimation { self.text = nil }
            }
        }
    }
}
