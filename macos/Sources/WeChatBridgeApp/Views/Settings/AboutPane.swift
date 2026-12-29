import AppKit
import WeChatBridgeCore
import SwiftUI

/// The version out of the bundle. A plain `swift run` build has no Info.plist at
/// all, so both fields carry a placeholder rather than crashing the pane.
enum AppVersion {
    static var short: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0.1.0"
    }

    static var build: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "—"
    }

    /// The same two values as numbers, for the update checker's comparison.
    static var components: [Int] {
        short.split(separator: ".").compactMap { Int($0) }
    }

    static var buildNumber: Int {
        Int(build) ?? 0
    }
}

struct AboutPane: View {
    @ObservedObject var updater: AppUpdater
    @State private var showingLicenses = false
    @State private var showingSupport = false
    @State private var hoveringLicenses = false

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            appHeader
            divider

            aboutSection(title: L10n.text("软件更新"), systemImage: "arrow.triangle.2.circlepath") {
                if updater.usesSparkleFeed {
                    paragraph(L10n.text("自动检查并安装新版本。"))
                } else {
                    updateStatus
                }
                switch updater.updateState {
                case .downloading:
                    Button(L10n.text("取消下载")) { updater.cancelInstall() }
                        .buttonStyle(SettingsActionButtonStyle(width: 150))
                case .updateAvailable(let release):
                    Button(release.supportsInAppInstall ? L10n.text("立即更新并重启") : L10n.text("前往下载")) {
                        updater.installAvailableUpdate()
                    }
                    .buttonStyle(SettingsActionButtonStyle(width: 164))
                case .checking, .installing:
                    EmptyView()
                default:
                    Button(L10n.text("检查更新…")) { updater.checkForUpdates() }
                        .buttonStyle(SettingsActionButtonStyle(width: 150))
                        .disabled(!updater.canCheckForUpdates)
                }
                if let release = updater.availableUpdate,
                   let pwd = release.lanzouPassword, !pwd.isEmpty,
                   !release.supportsInAppInstall {
                    paragraph(L10n.format("网盘密码：%@", pwd))
                }
            }
            .padding(.vertical, Space.xl)

            divider

            aboutSection(title: L10n.text("WeChatBridge 做什么"), systemImage: "info.circle") {
                paragraph(L10n.text("在微信的转发菜单里，直接把聊天记录送到你要用的地方。"))
            }
            .padding(.vertical, Space.xl)

            divider

            aboutSection(title: L10n.text("项目与支持"), systemImage: "arrow.up.right.square") {
                paragraph(L10n.text("在 GitHub 上查看项目，访问官网，或向我们提交建议与问题。"))
                HStack(spacing: Space.m) {
                    linkButton(
                        L10n.text("访问项目"),
                        systemImage: "chevron.left.forwardslash.chevron.right",
                        url: AppLinks.github
                    )
                    linkButton(
                        L10n.text("访问官网"),
                        systemImage: "globe",
                        url: AppLinks.website
                    )
                    linkButton(
                        L10n.text("提交反馈"),
                        systemImage: "bubble.left",
                        url: AppLinks.issues
                    )
                    Button {
                        showingSupport = true
                    } label: {
                        Label(L10n.text("技术支持"), systemImage: "qrcode")
                    }
                    .buttonStyle(SettingsActionButtonStyle(width: 136))
                    .accessibilityIdentifier("about.support")
                }
            }
            .padding(.vertical, Space.xl)

            divider

            aboutSection(title: L10n.text("开源致谢"), systemImage: "heart") {
                paragraph(L10n.text("基于开源项目构建，感谢原作者的贡献。"))
                licenseButton
            }
            .padding(.vertical, Space.xl)
        }
        .sheet(isPresented: $showingLicenses) {
            LicenseSheet()
        }
        .sheet(isPresented: $showingSupport) {
            SupportQRSheet()
        }
    }

    private var appHeader: some View {
        HStack(alignment: .top, spacing: 20) {
            Image(nsImage: NSApp.applicationIconImage ?? NSImage())
                .resizable()
                .interpolation(.high)
                .frame(width: 76, height: 76)
                .accessibilityHidden(true)

            VStack(alignment: .leading, spacing: 8) {
                Text(verbatim: "微信流")
                    .font(.system(size: 26, weight: .semibold))
                    .foregroundStyle(Theme.ink)
                StatusPill(text: L10n.format("版本 %@ (%@)", AppVersion.short, AppVersion.build))
                Text(L10n.text("让微信的内容，流向你需要的地方。"))
                    .font(.system(size: 14))
                    .foregroundStyle(Theme.inkSecondary)
            }
        }
        .padding(.bottom, Space.xl)
    }

    private var divider: some View {
        Rectangle()
            .fill(Theme.stroke)
            .frame(height: Stroke.hairline)
    }

    private var licenseButton: some View {
        Button {
            showingLicenses = true
        } label: {
            HStack(spacing: 10) {
                Image(systemName: "doc.text")
                    .font(.system(size: 13, weight: .medium))
                    .foregroundStyle(Theme.inkSecondary)
                Text(L10n.text("许可证与第三方声明"))
                    .font(Typo.paneBody)
                    .foregroundStyle(Theme.ink)
                Spacer(minLength: Space.s)
                Image(systemName: "chevron.right")
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundStyle(Theme.inkTertiary)
            }
            .padding(.horizontal, Space.m)
            .padding(.vertical, 10)
            .frame(maxWidth: 620, alignment: .leading)
            .background(
                RoundedRectangle(cornerRadius: Radius.control, style: .continuous)
                    .fill(hoveringLicenses ? Theme.hover : Color.clear)
            )
            .contentShape(RoundedRectangle(cornerRadius: Radius.control, style: .continuous))
        }
        .buttonStyle(PlainPressButtonStyle(staticFeedback: true))
        .onHover { hoveringLicenses = $0 }
        .accessibilityIdentifier("about.licenses")
    }

    private func aboutSection<Content: View>(
        title: String,
        systemImage: String,
        @ViewBuilder content: () -> Content
    ) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 12) {
                Image(systemName: systemImage)
                    .font(.system(size: 17, weight: .medium))
                    .foregroundStyle(Theme.inkSecondary)
                    .frame(width: 26, alignment: .leading)
                Text(title)
                    .font(.system(size: 17.5, weight: .semibold))
                    .foregroundStyle(Theme.ink)
            }

            VStack(alignment: .leading, spacing: 12) {
                content()
            }
            .padding(.leading, 38)
        }
    }

    private func linkButton(_ title: String, systemImage: String, url: String) -> some View {
        Button {
            AppLinks.open(url)
        } label: {
            Label(title, systemImage: systemImage)
        }
        .buttonStyle(SettingsActionButtonStyle(width: 136))
    }

    @ViewBuilder
    private var updateStatus: some View {
        switch updater.updateState {
        case .idle:
            paragraph(L10n.text("尚未检查更新。"))
        case .checking:
            HStack(spacing: 10) {
                ProgressView()
                    .controlSize(.small)
                Text(L10n.text("正在检查更新…"))
                    .font(.system(size: 14))
                    .foregroundStyle(Theme.inkSecondary)
            }
        case .upToDate:
            paragraph(L10n.format("已是最新版本 %@ (%@)。", AppVersion.short, AppVersion.build))
        case .updateAvailable(let release):
            VStack(alignment: .leading, spacing: 6) {
                paragraph(L10n.format(
                    "发现新版本 %@ (%@)%@ · 通道：%@",
                    release.versionLabel,
                    String(release.build),
                    release.sizeText.isEmpty ? "" : L10n.format("，大小 %@", release.sizeText),
                    release.channel.displayName
                ))
                if let notes = release.notes, !notes.isEmpty {
                    paragraph(notes)
                }
            }
        case .downloading(let release, let progress):
            VStack(alignment: .leading, spacing: 6) {
                paragraph(L10n.format("正在下载 %@ (%d%%)…", release.versionLabel, Int(progress * 100)))
                ProgressView(value: progress)
                    .frame(maxWidth: 320)
            }
        case .installing(let release):
            HStack(spacing: 10) {
                ProgressView()
                    .controlSize(.small)
                Text(L10n.format("正在校验并安装 %@，完成后自动重启…", release.versionLabel))
                    .font(.system(size: 14))
                    .foregroundStyle(Theme.inkSecondary)
            }
        case .readyInFinder(let release, let destination):
            paragraph(L10n.format("新版本 %@ 已校验并保存到 %@，请拖入「应用程序」替换。", release.versionLabel, destination.path))
        case .failed(let message):
            paragraph(L10n.format("检查更新失败：%@", message))
        }
    }

    private func paragraph(_ text: String) -> some View {
        Text(text)
            .font(.system(size: 14))
            .foregroundStyle(Theme.inkSecondary)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: 620, alignment: .leading)
    }
}

private struct SupportQRSheet: View {
    @Environment(\.dismiss) private var dismiss

    private static func loadQRImage() -> NSImage? {
        if let url = Bundle.main.url(forResource: "SupportQR", withExtension: "jpg"),
           let image = NSImage(contentsOf: url) {
            return image
        }
        return nil
    }

    var body: some View {
        VStack(alignment: .leading, spacing: Space.l) {
            HStack {
                Text(L10n.text("技术支持"))
                    .font(Typo.paneTitle)
                    .foregroundStyle(Theme.ink)
                Spacer()
                Button(L10n.text("关闭")) { dismiss() }
                    .buttonStyle(SettingsActionButtonStyle(width: 84))
            }

            Text(L10n.text("微信扫码关注公众号「向明」，获取技术支持，请备注来意。"))
                .font(.system(size: 13.5))
                .foregroundStyle(Theme.inkSecondary)
                .fixedSize(horizontal: false, vertical: true)

            Group {
                if let qr = Self.loadQRImage() {
                    Image(nsImage: qr)
                        .resizable()
                        .interpolation(.high)
                        .scaledToFit()
                } else {
                    Text(L10n.text("技术支持二维码未找到"))
                        .font(.system(size: 13))
                        .foregroundStyle(Theme.inkSecondary)
                        .frame(maxWidth: .infinity, minHeight: 140)
                }
            }
            .padding(16)
            .frame(maxWidth: .infinity)
            .background(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(Color.white)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .stroke(Theme.stroke, lineWidth: Stroke.hairline)
            )
        }
        .padding(24)
        .frame(width: 500)
    }
}

private struct LicenseSheet: View {
    @Environment(\.dismiss) private var dismiss

    private let documents = LicenseDocument.load()

    var body: some View {
        VStack(alignment: .leading, spacing: Space.xl) {
            HStack {
                Text(L10n.text("许可证与第三方声明"))
                    .font(Typo.paneTitle)
                    .foregroundStyle(Theme.ink)
                Spacer(minLength: Space.l)
                Button(L10n.text("完成")) { dismiss() }
                    .buttonStyle(SettingsActionButtonStyle())
                    .keyboardShortcut(.defaultAction)
            }

            if documents.isEmpty {
                Text(L10n.text("当前构建未包含许可证文件。"))
                    .font(Typo.paneBody)
                    .foregroundStyle(Theme.inkSecondary)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: Space.section) {
                        ForEach(documents) { document in
                            VStack(alignment: .leading, spacing: 10) {
                                Text(document.title)
                                    .font(Typo.sectionLabel)
                                    .foregroundStyle(Theme.inkSecondary)

                                Rectangle()
                                    .fill(Theme.stroke)
                                    .frame(height: Stroke.hairline)

                                Text(document.body)
                                    .font(Typo.paneCaption)
                                    .foregroundStyle(Theme.inkSecondary)
                                    .lineSpacing(2)
                                    .textSelection(.enabled)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }
                    }
                    .padding(.trailing, Space.s)
                }
                .compatDefaultScrollAnchorTop()
            }
        }
        .padding(Space.xl)
        .frame(width: 600, height: 500, alignment: .topLeading)
    }
}

private struct LicenseDocument: Identifiable {
    let id: String
    let title: String
    let body: String

    static func load() -> [LicenseDocument] {
        [
            document(
                id: "application",
                title: L10n.text("本应用许可"),
                resource: "LICENSE"
            ),
            document(
                id: "notices",
                title: L10n.text("第三方声明"),
                resource: "THIRD-PARTY-NOTICES",
                fileExtension: "md"
            ),
            document(
                id: "sparkle",
                title: L10n.text("Sparkle 许可"),
                resource: "Sparkle-LICENSE",
                fileExtension: "txt",
                subdirectory: "Licenses"
            )
        ].compactMap { $0 }
    }

    private static func document(
        id: String,
        title: String,
        resource: String,
        fileExtension: String? = nil,
        subdirectory: String? = nil
    ) -> LicenseDocument? {
        guard let url = Bundle.main.url(
            forResource: resource,
            withExtension: fileExtension,
            subdirectory: subdirectory
        ),
        let body = try? String(contentsOf: url, encoding: .utf8) else {
            return nil
        }
        return LicenseDocument(id: id, title: title, body: body)
    }
}
