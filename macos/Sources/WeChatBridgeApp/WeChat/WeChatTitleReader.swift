import AppKit
import ApplicationServices
import CoreGraphics
import WeChatBridgeCore
import Foundation
import Vision

enum WeChatTitleReaderError: Error, LocalizedError {
    case permission
    case noWindow
    case screenshotFailed
    case recognitionFailed

    var errorDescription: String? {
        switch self {
        case .permission: L10n.text("需要屏幕录制权限才能识别微信群名。")
        case .noWindow: L10n.text("没有找到可见的微信聊天窗口。")
        case .screenshotFailed: L10n.text("无法读取微信标题栏。")
        case .recognitionFailed: L10n.text("没有识别出微信群名。")
        }
    }
}

enum WeChatTitleReader {
    /// WeChat exposes the selected chat through Accessibility. Read that first:
    /// it names the current conversation directly instead of guessing which
    /// window and strip contain it, and it works without Screen Recording.
    /// The image fallback exists for a build that does not publish those labels
    /// and is never written to disk.
    static func read() throws -> GroupTitleParser.Title? {
        guard let app = NSRunningApplication.runningApplications(
            withBundleIdentifier: "com.tencent.xinWeChat"
        ).first else { throw WeChatTitleReaderError.noWindow }

        if let title = readFromAccessibility(pid: app.processIdentifier) {
            return title
        }
        return try readFromWindow(app)
    }

    private static let maxAccessibilityNodes = 2500
    private static let headerStripHeight: CGFloat = 140
    private static let headerTextRoles: Set<String> = [
        kAXStaticTextRole as String,
        "AXHeading",
        kAXButtonRole as String,
    ]

    private struct HeaderCandidate {
        let title: GroupTitleParser.Title
        let role: String
        let frame: CGRect?
        let isRightPane: Bool
        let inToolbar: Bool
    }

    private static func readFromAccessibility(pid: pid_t) -> GroupTitleParser.Title? {
        guard AXIsProcessTrusted() else { return nil }
        let application = AXUIElementCreateApplication(pid)
        AXUIElementSetMessagingTimeout(application, 1)

        for root in candidateWindows(in: application) {
            if let title = readTitle(from: root) {
                return title
            }
        }
        return readTitle(from: application)
    }

    private static func candidateWindows(in application: AXUIElement) -> [AXUIElement] {
        var roots: [AXUIElement] = []
        if let focused = elementAttribute(application, kAXFocusedWindowAttribute) {
            roots.append(focused)
        }
        if let main = elementAttribute(application, kAXMainWindowAttribute),
           !roots.contains(where: { CFEqual($0, main) }) {
            roots.append(main)
        }
        if let windows = attribute(application, kAXWindowsAttribute) as? [AXUIElement] {
            let sorted = windows
                .compactMap { window -> (AXUIElement, CGFloat)? in
                    guard let frame = frame(of: window), frame.width >= 320, frame.height >= 240 else {
                        return nil
                    }
                    return (window, frame.width * frame.height)
                }
                .sorted { $0.1 > $1.1 }
                .map(\.0)
            for window in sorted where !roots.contains(where: { CFEqual($0, window) }) {
                roots.append(window)
            }
        }
        return roots
    }

    /// Prioritized BFS over a WeChat window: visits `AXToolbar` and top header
    /// subtrees first (y <= windowTop + 140pt) with a generous 2500-node budget
    /// so WeChat 4.x's deeper Qt hierarchy does not prematurely fall back to OCR.
    private static func readTitle(from root: AXUIElement) -> GroupTitleParser.Title? {
        let windowFrame = frame(of: root)
        let headerMaxY = windowFrame.map { $0.minY + headerStripHeight }
        let rightPaneMinX = windowFrame.map { $0.minX + min(260, $0.width * 0.25) }

        var priorityQueue: [(element: AXUIElement, inToolbar: Bool)] = [(root, false)]
        var generalQueue: [(element: AXUIElement, inToolbar: Bool)] = []
        var priorityIndex = 0
        var generalIndex = 0
        var visited = 0

        var explicitName: String?
        var memberCount: Int?
        var headerCandidates: [HeaderCandidate] = []

        while visited < maxAccessibilityNodes {
            let current: (element: AXUIElement, inToolbar: Bool)
            if priorityIndex < priorityQueue.count {
                current = priorityQueue[priorityIndex]
                priorityIndex += 1
            } else if generalIndex < generalQueue.count {
                current = generalQueue[generalIndex]
                generalIndex += 1
            } else {
                break
            }
            visited += 1

            let element = current.element
            let role = (attribute(element, kAXRoleAttribute) as? String) ?? ""
            if role == (kAXMenuBarRole as String) { continue }
            let inToolbar = current.inToolbar || role == (kAXToolbarRole as String)
            let elementFrame = frame(of: element)

            if let identifier = attribute(element, kAXIdentifierAttribute) as? String {
                if identifier == "current_chat_count_label",
                   let value = readableText(of: element) {
                    memberCount = Int(value.filter(\.isNumber))
                }
                if isChatNameIdentifier(identifier),
                   let rawName = readableText(of: element) {
                    explicitName = rawName
                    if memberCount != nil {
                        return GroupTitleParser.parseTitleText(rawName, memberCount: memberCount)
                    }
                }
            }

            if headerTextRoles.contains(role),
               let text = readableText(of: element),
               isInHeaderStrip(elementFrame, headerMaxY: headerMaxY, inToolbar: inToolbar),
               let parsed = GroupTitleParser.parseTitleText(text, memberCount: memberCount) {
                let isRight = elementFrame.map { rect in
                    guard let minX = rightPaneMinX else { return true }
                    return rect.minX >= minX
                } ?? inToolbar
                headerCandidates.append(HeaderCandidate(
                    title: parsed,
                    role: role,
                    frame: elementFrame,
                    isRightPane: isRight,
                    inToolbar: inToolbar
                ))
            }

            guard let children = attribute(element, kAXChildrenAttribute) as? [AXUIElement],
                  !children.isEmpty else { continue }
            for child in children {
                let childRole = (attribute(child, kAXRoleAttribute) as? String) ?? ""
                if childRole == (kAXMenuBarRole as String) { continue }
                let childInToolbar = inToolbar || childRole == (kAXToolbarRole as String)
                let childFrame = frame(of: child)
                if childInToolbar || isInHeaderStrip(childFrame, headerMaxY: headerMaxY, inToolbar: false) {
                    priorityQueue.append((child, childInToolbar))
                } else {
                    generalQueue.append((child, false))
                }
            }
        }

        if let explicitName,
           let parsed = GroupTitleParser.parseTitleText(explicitName, memberCount: memberCount) {
            return parsed
        }
        return bestHeaderCandidate(from: headerCandidates)
    }

    private static func isChatNameIdentifier(_ identifier: String) -> Bool {
        if identifier == "current_chat_name_label" { return true }
        let lowered = identifier.lowercased()
        return lowered.contains("chat_name")
            || lowered.contains("session_title")
            || lowered.contains("chattitle")
    }

    private static func isInHeaderStrip(
        _ frame: CGRect?,
        headerMaxY: CGFloat?,
        inToolbar: Bool
    ) -> Bool {
        if inToolbar { return true }
        guard let frame, let headerMaxY else { return false }
        return frame.height > 0 && frame.minY <= headerMaxY
    }

    private static func bestHeaderCandidate(from candidates: [HeaderCandidate]) -> GroupTitleParser.Title? {
        guard !candidates.isEmpty else { return nil }
        let preferredPool = candidates.filter(\.isRightPane)
        let pool = preferredPool.isEmpty ? candidates : preferredPool

        let ranked = pool.sorted { lhs, rhs in
            let lhsScore = candidateScore(lhs)
            let rhsScore = candidateScore(rhs)
            if lhsScore != rhsScore { return lhsScore > rhsScore }
            return lhs.title.name.count > rhs.title.name.count
        }
        if let top = ranked.first {
            return top.title
        }
        return GroupTitleParser.parse(pool.map(\.title.name))
    }

    private static func candidateScore(_ candidate: HeaderCandidate) -> Int {
        var score = 0
        if candidate.isRightPane { score += 40 }
        if candidate.title.memberCount != nil { score += 30 }
        if candidate.inToolbar { score += 15 }
        if candidate.role == "AXHeading" { score += 20 }
        else if candidate.role == (kAXStaticTextRole as String) { score += 15 }
        else if candidate.role == (kAXButtonRole as String) { score += 5 }
        return score
    }

    private static func readableText(of element: AXUIElement) -> String? {
        for key in [kAXValueAttribute, kAXTitleAttribute, kAXDescriptionAttribute] {
            if let value = nonEmpty(attribute(element, key) as? String) {
                return value
            }
        }
        return nil
    }

    private static func elementAttribute(_ element: AXUIElement, _ key: String) -> AXUIElement? {
        guard let raw = attribute(element, key),
              CFGetTypeID(raw) == AXUIElementGetTypeID()
        else { return nil }
        return unsafeBitCast(raw, to: AXUIElement.self)
    }

    private static func frame(of element: AXUIElement) -> CGRect? {
        guard let rawPos = attribute(element, kAXPositionAttribute),
              let rawSize = attribute(element, kAXSizeAttribute),
              CFGetTypeID(rawPos) == AXValueGetTypeID(),
              CFGetTypeID(rawSize) == AXValueGetTypeID()
        else { return nil }
        let posValue = unsafeBitCast(rawPos, to: AXValue.self)
        let sizeValue = unsafeBitCast(rawSize, to: AXValue.self)
        var origin = CGPoint.zero
        var size = CGSize.zero
        guard AXValueGetValue(posValue, .cgPoint, &origin),
              AXValueGetValue(sizeValue, .cgSize, &size)
        else { return nil }
        return CGRect(origin: origin, size: size)
    }

    /// Fallback for WeChat builds or permissions where the Accessibility labels
    /// are unavailable. The crop is tall enough for WeChat 4's chat header,
    /// which sits below the old 52 pt strip.
    private static func readFromWindow(_ app: NSRunningApplication) throws -> GroupTitleParser.Title? {
        guard CGPreflightScreenCaptureAccess() else { throw WeChatTitleReaderError.permission }
        guard let windows = CGWindowListCopyWindowInfo(
            [.optionOnScreenOnly, .excludeDesktopElements],
            kCGNullWindowID
        ) as? [[String: Any]] else { throw WeChatTitleReaderError.noWindow }

        var best: (id: CGWindowID, area: CGFloat, width: CGFloat)?
        for entry in windows {
            guard let pid = entry[kCGWindowOwnerPID as String] as? pid_t,
                  pid == app.processIdentifier,
                  (entry[kCGWindowLayer as String] as? Int) == 0,
                  let number = entry[kCGWindowNumber as String] as? NSNumber,
                  let bounds = entry[kCGWindowBounds as String] as? [String: CGFloat],
                  let width = bounds["Width"], let height = bounds["Height"],
                  width >= 320, height >= 240
            else { continue }
            let area = width * height
            if best == nil || area > best!.area {
                best = (number.uint32Value, area, width)
            }
        }
        guard let best else { throw WeChatTitleReaderError.noWindow }

        guard let image = CGWindowListCreateImage(
            .null,
            .optionIncludingWindow,
            best.id,
            [.boundsIgnoreFraming, .bestResolution]
        ) else { throw WeChatTitleReaderError.screenshotFailed }

        let scale = CGFloat(image.width) / max(best.width, 1)
        let titleHeight = min(CGFloat(image.height), max(1, 140 * scale))
        let crop = CGRect(
            x: 0,
            y: 0,
            width: CGFloat(image.width),
            height: titleHeight
        )
        guard let titleImage = image.cropping(to: crop),
              let lines = recognize(titleImage),
              let title = GroupTitleParser.parse(lines)
        else { throw WeChatTitleReaderError.recognitionFailed }
        return title
    }

    private static func attribute(_ element: AXUIElement, _ key: String) -> CFTypeRef? {
        var value: CFTypeRef?
        guard AXUIElementCopyAttributeValue(element, key as CFString, &value) == .success else {
            return nil
        }
        return value
    }

    private static func nonEmpty(_ value: String?) -> String? {
        guard let value else { return nil }
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }

    private static func recognize(_ image: CGImage) -> [String]? {
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = .accurate
        request.recognitionLanguages = ["zh-Hans", "en-US"]
        request.usesLanguageCorrection = false
        do {
            try VNImageRequestHandler(cgImage: image).perform([request])
        } catch {
            return nil
        }
        return (request.results ?? [])
            .sorted { lhs, rhs in
                if abs(lhs.boundingBox.midY - rhs.boundingBox.midY) > 0.01 {
                    return lhs.boundingBox.midY > rhs.boundingBox.midY
                }
                return lhs.boundingBox.minX < rhs.boundingBox.minX
            }
            .compactMap { $0.topCandidates(1).first?.string }
    }
}
