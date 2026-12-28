import Foundation

/// One locally stored scene. The package-only metadata stays on the scene so
/// exporting it is lossless, while `enabled` remains a local decision.
public struct WeChatScene: Codable, Hashable, Identifiable, Sendable {
    public var id: String
    public var name: String
    public var summary: String
    public var instruction: String
    public var outputSpec: String
    public var keywords: [String]
    public var enabled: Bool
    public var packageVersion: String
    public var author: String
    public var applicability: String
    public var requiredSkillIDs: [String]
    public var compatibleAgents: [AgentID]
    public var isOfficial: Bool

    public init(
        id: String = UUID().uuidString,
        name: String,
        summary: String = "",
        instruction: String,
        outputSpec: String,
        keywords: [String] = [],
        enabled: Bool = false,
        packageVersion: String = "1.0.0",
        author: String = "",
        applicability: String = "",
        requiredSkillIDs: [String] = [],
        compatibleAgents: [AgentID] = AgentID.allCases,
        isOfficial: Bool = false
    ) {
        self.id = id
        self.name = name
        self.summary = summary
        self.instruction = instruction
        self.outputSpec = outputSpec
        self.keywords = keywords
        self.enabled = enabled
        self.packageVersion = packageVersion
        self.author = author
        self.applicability = applicability
        self.requiredSkillIDs = requiredSkillIDs
        self.compatibleAgents = compatibleAgents
        self.isOfficial = isOfficial
    }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        id = try container.decode(String.self, forKey: .id)
        name = try container.decode(String.self, forKey: .name)
        summary = try container.decodeIfPresent(String.self, forKey: .summary) ?? ""
        instruction = try container.decode(String.self, forKey: .instruction)
        outputSpec = try container.decode(String.self, forKey: .outputSpec)
        keywords = try container.decodeIfPresent([String].self, forKey: .keywords) ?? []
        enabled = try container.decodeIfPresent(Bool.self, forKey: .enabled) ?? false
        packageVersion = try container.decodeIfPresent(String.self, forKey: .packageVersion) ?? "1.0.0"
        author = try container.decodeIfPresent(String.self, forKey: .author) ?? ""
        applicability = try container.decodeIfPresent(String.self, forKey: .applicability) ?? ""
        requiredSkillIDs = try container.decodeIfPresent([String].self, forKey: .requiredSkillIDs) ?? []
        compatibleAgents = try container.decodeIfPresent([AgentID].self, forKey: .compatibleAgents)
            ?? AgentID.allCases
        isOfficial = try container.decodeIfPresent(Bool.self, forKey: .isOfficial)
            ?? id.hasPrefix("wechatflow.")
    }

    /// Every skill the scene depends on: inline `{{skill:id}}` references in
    /// the prompt first, then declared ids not referenced inline.
    public var effectiveSkillIDs: [String] {
        var seen = Set<String>()
        return (SkillReference.parse(instruction)
            + SkillReference.parse(outputSpec)
            + requiredSkillIDs)
            .filter { seen.insert($0).inserted }
    }

    private enum CodingKeys: String, CodingKey {
        case id
        case name
        case summary
        case instruction
        case outputSpec
        case keywords
        case enabled
        case packageVersion
        case author
        case applicability
        case requiredSkillIDs
        case compatibleAgents
        case isOfficial
    }
}

/// The public, article-distributable form. It deliberately excludes local
/// switches and group bindings so importing a newer package cannot overwrite
/// the user's choices.
public struct ScenePackage: Codable, Hashable, Sendable {
    /// 3 adds inline `{{skill:id}}` references inside the prompt text.
    public static let currentSchemaVersion = 3

    public let schemaVersion: Int
    public let id: String
    public let name: String
    public let version: String
    public let author: String
    public let applicability: String
    public let keywords: [String]
    public let instruction: String
    public let outputSpec: String
    public let requiredSkillIDs: [String]
    public let compatibleAgents: [AgentID]
    public let isOfficial: Bool

    public init(scene: WeChatScene, schemaVersion: Int = currentSchemaVersion) {
        self.schemaVersion = schemaVersion
        id = scene.id
        name = scene.name
        version = scene.packageVersion
        author = scene.author
        applicability = scene.applicability
        keywords = scene.keywords
        instruction = scene.instruction
        outputSpec = scene.outputSpec
        requiredSkillIDs = scene.effectiveSkillIDs
        compatibleAgents = scene.compatibleAgents
        isOfficial = scene.isOfficial
    }

    public var scene: WeChatScene {
        WeChatScene(
            id: id,
            name: name,
            summary: applicability,
            instruction: instruction,
            outputSpec: outputSpec,
            keywords: keywords,
            enabled: false,
            packageVersion: version,
            author: author,
            applicability: applicability,
            requiredSkillIDs: requiredSkillIDs,
            compatibleAgents: compatibleAgents,
            isOfficial: isOfficial
        )
    }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        schemaVersion = try container.decodeIfPresent(Int.self, forKey: .schemaVersion) ?? 1
        id = try container.decode(String.self, forKey: .id)
        name = try container.decode(String.self, forKey: .name)
        version = try container.decode(String.self, forKey: .version)
        author = try container.decodeIfPresent(String.self, forKey: .author) ?? ""
        applicability = try container.decodeIfPresent(String.self, forKey: .applicability) ?? ""
        keywords = try container.decodeIfPresent([String].self, forKey: .keywords) ?? []
        instruction = try container.decode(String.self, forKey: .instruction)
        outputSpec = try container.decodeIfPresent(String.self, forKey: .outputSpec) ?? ""
        requiredSkillIDs = try container.decodeIfPresent([String].self, forKey: .requiredSkillIDs) ?? []
        compatibleAgents = try container.decodeIfPresent([AgentID].self, forKey: .compatibleAgents)
            ?? AgentID.allCases
        isOfficial = try container.decodeIfPresent(Bool.self, forKey: .isOfficial) ?? false
    }

    private enum CodingKeys: String, CodingKey {
        case schemaVersion
        case id
        case name
        case version
        case author
        case applicability
        case keywords
        case instruction
        case outputSpec
        case requiredSkillIDs
        case compatibleAgents
        case isOfficial
    }

    public static func decoder() -> JSONDecoder {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        return decoder
    }

    public static func encoder() -> JSONEncoder {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes]
        return encoder
    }
}

/// Dotted numeric versions are enough for editorial packages and give a
/// deterministic update rule without taking a SemVer dependency.
public struct SceneVersion: Comparable, Hashable, Sendable {
    public let components: [Int]

    public init?(_ raw: String) {
        let parts = raw.split(separator: ".", omittingEmptySubsequences: false)
        guard !parts.isEmpty else { return nil }
        var values: [Int] = []
        for part in parts {
            guard !part.isEmpty,
                  part.allSatisfy(\.isNumber),
                  let value = Int(part)
            else { return nil }
            values.append(value)
        }
        while values.count > 1, values.last == 0 { values.removeLast() }
        components = values
    }

    public static func < (lhs: SceneVersion, rhs: SceneVersion) -> Bool {
        let count = max(lhs.components.count, rhs.components.count)
        for index in 0..<count {
            let left = index < lhs.components.count ? lhs.components[index] : 0
            let right = index < rhs.components.count ? rhs.components[index] : 0
            if left != right { return left < right }
        }
        return false
    }
}

/// The scene library and its forward attachment switch.
public struct SceneSettings: Codable, Hashable, Sendable {
    public var scenes: [WeChatScene]
    public var defaultSceneID: String?
    public var attachToForwards: Bool

    public init(
        scenes: [WeChatScene],
        defaultSceneID: String? = nil,
        attachToForwards: Bool = false
    ) {
        self.scenes = scenes
        self.defaultSceneID = defaultSceneID
        self.attachToForwards = attachToForwards
        normalize()
    }

    public static func makeDefault() -> SceneSettings {
        let scenes = starterScenes
        return SceneSettings(scenes: scenes)
    }

    public static var starterScenes: [WeChatScene] {
        [
            WeChatScene(
                id: "wechatflow.starter.customer-review",
                name: L10n.text("客户复盘"),
                summary: L10n.text("提取客户群里的需求、承诺、风险和下一步。"),
                instruction: L10n.text("阅读附件里的聊天记录，聚焦客户需求、业务结论、承诺和下一步推进。"),
                outputSpec: standardOutputSpec,
                keywords: ["客户", "甲方"],
                enabled: false,
                packageVersion: "1.0.0",
                author: "微信流",
                applicability: L10n.text("适合客户群、售后群和甲方沟通群。"),
                isOfficial: true
            ),
            WeChatScene(
                id: "wechatflow.starter.project-sync",
                name: L10n.text("项目周会"),
                summary: L10n.text("整理项目进展、阻塞、负责人和截止时间。"),
                instruction: L10n.text("阅读附件里的聊天记录，整理项目进展、决策、阻塞和待办。"),
                outputSpec: standardOutputSpec,
                keywords: ["项目", "周会"],
                enabled: false,
                packageVersion: "1.0.0",
                author: "微信流",
                applicability: L10n.text("适合项目群、跨团队协作群和固定周会群。"),
                isOfficial: true
            ),
            WeChatScene(
                id: "wechatflow.starter.daily-summary",
                name: L10n.text("日常摘要"),
                summary: L10n.text("按时间线总结一段群聊，保留关键事实和待办。"),
                instruction: L10n.text("阅读附件里的微信聊天记录，按时间线总结重要信息，不要逐条复述。"),
                outputSpec: standardOutputSpec,
                keywords: [],
                enabled: false,
                packageVersion: "1.0.0",
                author: "微信流",
                applicability: L10n.text("通用群聊摘要场景。"),
                isOfficial: true
            ),
            WeChatScene(
                id: "wechatflow.official.article-extract",
                name: L10n.text("公众号文章提取"),
                summary: L10n.text("从聊天记录中找出公众号文章，提取正文并整理成 Markdown。"),
                instruction: L10n.text("读取附件中的聊天记录，找出公众号文章链接或分享卡片，用 {{skill:wechat-article-extract}} 提取标题、公众号、发布时间、正文和图片，并保留原文链接。附件中只有 mp.weixin.qq.com 链接而无正文时，先用 {{skill:wechat-article-download}} 下载正文与图片后再整理。"),
                outputSpec: L10n.text("按文章逐篇输出 Markdown：标题、公众号、发布时间、核心摘要、正文、图片、原文链接。无法访问的文章明确标记。"),
                keywords: ["公众号", "文章"],
                enabled: false,
                packageVersion: "1.1.0",
                author: "微信流",
                applicability: L10n.text("适合包含公众号文章分享的群聊和收藏群。"),
                requiredSkillIDs: ["wechat-article-extract", "wechat-article-download"],
                isOfficial: true
            ),
            WeChatScene(
                id: "wechatflow.official.video-reading",
                name: L10n.text("视频信息读取"),
                summary: L10n.text("读取聊天里的视频链接或文件，提炼逐字稿、摘要和关键时间点。"),
                instruction: L10n.text("读取附件中的聊天记录，找出视频链接或本地视频文件，用 {{skill:video-information-reading}} 提取可获得的逐字稿、摘要、关键结论和时间点，并保留来源。附件中只有视频号分享链接（weixin.qq.com/sph/…）而无视频文件时，先用 {{skill:wechat-video-download}} 下载为本地 mp4 再提取内容；下载失败或未安装技能时在无法读取的部分说明原因。"),
                outputSpec: L10n.text("输出来源、时长、逐字稿或摘要、关键结论、关键时间点和无法读取的部分。"),
                keywords: ["视频", "抖音", "B站"],
                enabled: false,
                packageVersion: "1.1.0",
                author: "微信流",
                applicability: L10n.text("适合经常分享视频链接或视频文件的群聊。"),
                requiredSkillIDs: ["video-information-reading", "wechat-video-download"],
                isOfficial: true
            ),
        ]
    }

    public static var standardOutputSpec: String {
        L10n.text("输出以下六项：1. 要点；2. 结论；3. 待办；4. 风险；5. 负责人；6. 截止时间。没有信息的项目明确写“无”。")
    }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        if let scenes = try container.decodeIfPresent([WeChatScene].self, forKey: .scenes) {
            self.scenes = scenes
            defaultSceneID = try container.decodeIfPresent(String.self, forKey: .defaultSceneID)
            attachToForwards = try container.decodeIfPresent(Bool.self, forKey: .attachToForwards) ?? false
            installOfficialScenes()
            normalize()
            return
        }

        // The old attached-prompt blob had no `scenes` key. Convert each prompt
        // into a scene and keep the surface switches and selection.
        let legacy = try decoder.container(keyedBy: LegacyCodingKeys.self)
        let prompts = try legacy.decodeIfPresent([LegacyPrompt].self, forKey: .prompts) ?? []
        let converted = prompts.enumerated().map { index, prompt in
            WeChatScene(
                id: prompt.id.uuidString,
                name: prompt.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                    ? L10n.format("原 Prompt %d", index + 1)
                    : L10n.format("原 Prompt %d", index + 1),
                summary: L10n.text("由旧版附加 Prompt 迁移。"),
                instruction: prompt.text,
                outputSpec: Self.standardOutputSpec,
                enabled: true,
                packageVersion: "1.0.0",
                author: "",
                applicability: ""
            )
        }
        if converted.isEmpty {
            self = Self.makeDefault()
            return
        }
        scenes = Self.starterScenes + converted
        let selected = try legacy.decodeIfPresent(UUID.self, forKey: .selectedID)?.uuidString
        defaultSceneID = scenes.contains(where: { $0.id == selected }) ? selected : converted.first?.id
        attachToForwards = try container.decodeIfPresent(Bool.self, forKey: .attachToForwards) ?? false
        normalize()
    }

    public mutating func installOfficialScenes() {
        let existing = Set(scenes.map(\.id))
        scenes.append(contentsOf: Self.starterScenes.filter { !existing.contains($0.id) })
        for starter in Self.starterScenes {
            guard let index = scenes.firstIndex(where: { $0.id == starter.id && $0.isOfficial }) else { continue }
            // Official scenes are read-only templates, so their prompt and skill
            // wiring follow the shipped version rather than a stale stored copy.
            scenes[index].compatibleAgents = starter.compatibleAgents
            scenes[index].instruction = starter.instruction
            scenes[index].outputSpec = starter.outputSpec
            scenes[index].requiredSkillIDs = starter.requiredSkillIDs
        }
        for index in scenes.indices {
            SkillId.migrate(&scenes[index])
        }
    }

    public var enabledScenes: [WeChatScene] {
        scenes.filter(\.enabled)
    }

    public func scene(id: String?) -> WeChatScene? {
        guard let id else { return nil }
        return scenes.first { $0.id == id && $0.enabled }
    }

    /// Returns enabled scenes in library order, regardless of binding order.
    public func scenes(ids: [String]) -> [WeChatScene] {
        let ids = Set(ids)
        return scenes.filter { $0.enabled && ids.contains($0.id) }
    }

    public func defaultScene() -> WeChatScene? {
        scene(id: defaultSceneID)
    }

    public mutating func add(_ scene: WeChatScene) {
        scenes.append(scene)
        normalize()
    }

    public mutating func remove(id: String) {
        scenes.removeAll { $0.id == id }
        normalize()
    }

    public mutating func replace(_ scene: WeChatScene) {
        guard let index = scenes.firstIndex(where: { $0.id == scene.id }) else {
            add(scene)
            return
        }
        let enabled = scenes[index].enabled
        var updated = scene
        updated.enabled = enabled
        scenes[index] = updated
        normalize()
    }

    public func copiedAsUserTask(_ scene: WeChatScene) -> WeChatScene {
        WeChatScene(
            name: L10n.format("%@ 副本", scene.name),
            summary: scene.summary,
            instruction: scene.instruction,
            outputSpec: scene.outputSpec,
            keywords: scene.keywords,
            enabled: true,
            packageVersion: scene.packageVersion,
            author: "",
            applicability: scene.applicability,
            requiredSkillIDs: scene.requiredSkillIDs,
            compatibleAgents: scene.compatibleAgents,
            isOfficial: false
        )
    }

    private mutating func normalize() {
        var seen = Set<String>()
        scenes = scenes.filter { !$0.id.isEmpty && seen.insert($0.id).inserted }
        if !scenes.contains(where: { $0.id == defaultSceneID && $0.enabled }) {
            defaultSceneID = nil
        }
    }

    private struct LegacyPrompt: Decodable {
        let id: UUID
        let text: String
    }

    private enum CodingKeys: String, CodingKey {
        case scenes
        case defaultSceneID
        case attachToForwards
    }

    private enum LegacyCodingKeys: String, CodingKey {
        case prompts
        case selectedID
    }
}

public struct GroupMemory: Codable, Hashable, Sendable {
    public var displayName: String
    public var boundSceneIDs: [String]
    public var lastSceneID: String?
    public var lastSummaryAt: Date?
    public var senders: Set<String>
    public var updatedAt: Date

    public init(
        displayName: String,
        boundSceneIDs: [String] = [],
        lastSceneID: String? = nil,
        lastSummaryAt: Date? = nil,
        senders: Set<String> = [],
        updatedAt: Date = Date()
    ) {
        self.displayName = displayName
        var seen = Set<String>()
        self.boundSceneIDs = boundSceneIDs.filter { !$0.isEmpty && seen.insert($0).inserted }
        self.lastSceneID = lastSceneID
        self.lastSummaryAt = lastSummaryAt
        self.senders = senders
        self.updatedAt = updatedAt
    }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        displayName = try container.decode(String.self, forKey: .displayName)
        if let ids = try container.decodeIfPresent([String].self, forKey: .boundSceneIDs) {
            var seen = Set<String>()
            boundSceneIDs = ids.filter { !$0.isEmpty && seen.insert($0).inserted }
        } else if let id = try container.decodeIfPresent(String.self, forKey: .boundSceneID) {
            boundSceneIDs = [id]
        } else {
            boundSceneIDs = []
        }
        lastSceneID = try container.decodeIfPresent(String.self, forKey: .lastSceneID)
        lastSummaryAt = try container.decodeIfPresent(Date.self, forKey: .lastSummaryAt)
        senders = try container.decodeIfPresent(Set<String>.self, forKey: .senders) ?? []
        updatedAt = try container.decodeIfPresent(Date.self, forKey: .updatedAt) ?? Date()
    }

    public func encode(to encoder: any Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(displayName, forKey: .displayName)
        try container.encode(boundSceneIDs, forKey: .boundSceneIDs)
        try container.encodeIfPresent(lastSceneID, forKey: .lastSceneID)
        try container.encodeIfPresent(lastSummaryAt, forKey: .lastSummaryAt)
        try container.encode(senders, forKey: .senders)
        try container.encode(updatedAt, forKey: .updatedAt)
    }

    private enum CodingKeys: String, CodingKey {
        case displayName
        case boundSceneIDs
        case boundSceneID
        case lastSceneID
        case lastSummaryAt
        case senders
        case updatedAt
    }

    public static func advancing(
        _ existing: GroupMemory?,
        displayName: String,
        sceneID: String,
        senders: Set<String>,
        end: Date?,
        at: Date = Date()
    ) -> GroupMemory {
        var memory = existing ?? GroupMemory(displayName: displayName)
        memory.lastSceneID = sceneID
        if let end, memory.lastSummaryAt == nil || end > memory.lastSummaryAt! {
            memory.lastSummaryAt = end
        }
        memory.senders.formUnion(senders)
        if memory.senders.count > 200 {
            memory.senders = Set(memory.senders.prefix(200))
        }
        memory.updatedAt = at
        return memory
    }
}

public enum GroupName {
    private static let invisibleScalars: Set<UInt32> = [
        0x00AD, 0x200B, 0x200C, 0x200D, 0x2060, 0xFEFF,
    ]
    private static let badgeRegex = try! NSRegularExpression(
        pattern: #"(?:\s*(?:[（(]\s*\d{1,5}\+?\s*[)）]|\[\s*(?:\d+\+?\s*条?|免打扰|消息免打扰|置顶)\s*\]|[🔕🔇🔔🔈🔊🔴🆕●•]))+\s*$"#
    )
    private static let leadingNoiseRegex = try! NSRegularExpression(
        pattern: #"^(?:[🔕🔇🔔🔈🔊🔴🆕●•]\s*|\[\s*(?:免打扰|消息免打扰|置顶)\s*\]\s*)+"#
    )
    private static let whitespaceRegex = try! NSRegularExpression(pattern: #"[\s\u3000]+"#)

    /// Cleans a WeChat group/chat display name for stable display and filenames:
    /// strips trailing member counts like `(128)` / `（128）`, mute/unread
    /// badges, invisible formatting characters, and collapses whitespace.
    public static func canonicalize(_ raw: String) -> String {
        var text = stripInvisible(raw).precomposedStringWithCanonicalMapping
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return "" }

        text = replaceMatches(of: leadingNoiseRegex, in: text, with: "")
        text = replaceMatches(of: badgeRegex, in: text, with: "")
        text = replaceMatches(of: whitespaceRegex, in: text, with: " ")
        return text.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    public static func normalize(_ raw: String) -> String {
        canonicalize(raw)
            .folding(options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive], locale: .current)
    }

    public static func normalizeSender(_ raw: String) -> String {
        let cleaned = replaceMatches(
            of: whitespaceRegex,
            in: stripInvisible(raw).precomposedStringWithCanonicalMapping,
            with: " "
        ).trimmingCharacters(in: .whitespacesAndNewlines)
        return cleaned.folding(
            options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive],
            locale: .current
        )
    }

    private static func stripInvisible(_ value: String) -> String {
        String(value.unicodeScalars.filter { !invisibleScalars.contains($0.value) })
    }

    private static func replaceMatches(
        of regex: NSRegularExpression,
        in text: String,
        with replacement: String
    ) -> String {
        let range = NSRange(text.startIndex..<text.endIndex, in: text)
        return regex.stringByReplacingMatches(in: text, range: range, withTemplate: replacement)
    }
}

public enum GroupTitleParser {
    public struct Title: Equatable, Sendable {
        public let name: String
        public let memberCount: Int?

        public init(name: String, memberCount: Int?) {
            self.name = name
            self.memberCount = memberCount
        }
    }

    private static let memberCountRegex = try! NSRegularExpression(
        pattern: #"[（(]\s*(\d{1,5})\s*[)）](?:\s*[🔕🔇🔔🔈🔊🔴🆕●•])*\s*$"#
    )
    private static let timestampOrCountRegex = try! NSRegularExpression(
        pattern: #"^(?:\d{1,2}:\d{2}|\d{4}[-/年]\d{1,2}[-/月]\d{1,2}日?|\d+\+?)$"#
    )
    private static let ignoredChromeNames: Set<String> = [
        "微信", "wechat", "搜索", "search", "聊天", "通讯录", "收藏",
        "朋友圈", "视频号", "看一看", "搜一搜", "小程序", "聊天信息",
        "更多", "置顶", "关闭", "最小化", "最大化", "全屏", "昨天", "今天",
        "消息", "联系人", "文件", "语音通话", "视频通话", "发起群聊",
    ]

    /// Parses and cleans a single title candidate (from Accessibility or OCR).
    public static func parseTitleText(_ raw: String, memberCount: Int? = nil) -> Title? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }

        var extractedCount = memberCount
        let range = NSRange(trimmed.startIndex..<trimmed.endIndex, in: trimmed)
        if let match = memberCountRegex.firstMatch(in: trimmed, range: range),
           let numberRange = Range(match.range(at: 1), in: trimmed),
           let count = Int(trimmed[numberRange]) {
            extractedCount = extractedCount ?? count
        }

        let cleaned = GroupName.canonicalize(trimmed)
        guard !cleaned.isEmpty, !isChromeNoise(cleaned) else { return nil }
        return Title(name: cleaned, memberCount: extractedCount)
    }

    public static func parse(_ lines: [String]) -> Title? {
        let parsed = lines.compactMap { parseTitleText($0) }
        guard !parsed.isEmpty else { return nil }

        // A group title usually carries a member count. Prefer that over
        // unrelated chrome OCR'd from elsewhere in the same title strip.
        if let withCount = parsed.first(where: { $0.memberCount != nil }) {
            return withCount
        }
        var best: Title?
        for candidate in parsed where best == nil || candidate.name.count > best!.name.count {
            best = candidate
        }
        return best
    }

    private static func isChromeNoise(_ cleaned: String) -> Bool {
        let lowered = cleaned.folding(
            options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive],
            locale: .current
        )
        if ignoredChromeNames.contains(lowered) { return true }
        let range = NSRange(cleaned.startIndex..<cleaned.endIndex, in: cleaned)
        return timestampOrCountRegex.firstMatch(in: cleaned, range: range) != nil
    }
}

public enum SceneMatchSource: String, Equatable, Sendable {
    case binding
    case keyword
    case fingerprint
    case lastUsed
    case defaultScene
    case none
}

public struct SceneResolution: Equatable, Sendable {
    public let scenes: [WeChatScene]
    public let groupName: String?
    public let usedFingerprint: Bool
    public let source: SceneMatchSource

    public init(
        scenes: [WeChatScene],
        groupName: String?,
        usedFingerprint: Bool,
        source: SceneMatchSource
    ) {
        self.scenes = scenes
        self.groupName = groupName
        self.usedFingerprint = usedFingerprint
        self.source = source
    }

    public var scene: WeChatScene? { scenes.first }
}

public enum SceneResolver {
    public static func resolve(
        groupName: String?,
        settings: SceneSettings,
        memories: [String: GroupMemory],
        senders: Set<String> = [],
        allowDefault: Bool = true
    ) -> SceneResolution {
        let normalized = groupName.map(GroupName.normalize)
        if let normalized, let memory = memories[normalized] {
            let scenes = settings.scenes(ids: memory.boundSceneIDs)
            if !scenes.isEmpty {
                return SceneResolution(
                    scenes: scenes,
                    groupName: memory.displayName,
                    usedFingerprint: false,
                    source: .binding
                )
            }
            if let scene = keywordMatch(displayName: memory.displayName, settings: settings) {
                return SceneResolution(
                    scenes: [scene],
                    groupName: memory.displayName,
                    usedFingerprint: false,
                    source: .keyword
                )
            }
        }

        if let groupName, let scene = keywordMatch(displayName: groupName, settings: settings) {
            return SceneResolution(scenes: [scene], groupName: groupName, usedFingerprint: false, source: .keyword)
        }

        if !senders.isEmpty, let key = GroupFingerprint.match(senders: senders, memories: memories),
           let memory = memories[key] {
            let scenes = settings.scenes(ids: memory.boundSceneIDs)
            if !scenes.isEmpty {
                return SceneResolution(
                    scenes: scenes,
                    groupName: memory.displayName,
                    usedFingerprint: true,
                    source: .fingerprint
                )
            }
            if let scene = settings.scene(id: memory.lastSceneID) {
                return SceneResolution(
                    scenes: [scene],
                    groupName: memory.displayName,
                    usedFingerprint: true,
                    source: .lastUsed
                )
            }
            if let scene = keywordMatch(displayName: memory.displayName, settings: settings) {
                return SceneResolution(
                    scenes: [scene],
                    groupName: memory.displayName,
                    usedFingerprint: true,
                    source: .keyword
                )
            }
        }

        if let normalized, let memory = memories[normalized],
           let scene = settings.scene(id: memory.lastSceneID) {
            return SceneResolution(
                scenes: [scene],
                groupName: memory.displayName,
                usedFingerprint: false,
                source: .lastUsed
            )
        }

        let fallback = allowDefault ? settings.defaultScene() : nil
        return SceneResolution(
            scenes: fallback.map { [$0] } ?? [],
            groupName: groupName,
            usedFingerprint: false,
            source: fallback == nil ? .none : .defaultScene
        )
    }

    private static func keywordMatch(displayName: String, settings: SceneSettings) -> WeChatScene? {
        let name = GroupName.normalize(displayName)
        var best: (scene: WeChatScene, length: Int)?
        for scene in settings.enabledScenes {
            for raw in scene.keywords {
                let keyword = GroupName.normalize(raw)
                guard !keyword.isEmpty, name.contains(keyword) else { continue }
                if best == nil || keyword.count > best!.length {
                    best = (scene, keyword.count)
                }
            }
        }
        return best?.scene
    }
}

public enum GroupFingerprint {
    public static let minimumSenderCount = 2
    public static let scoreThreshold = 0.7

    public static func match(senders: Set<String>, memories: [String: GroupMemory]) -> String? {
        let current = Set(senders.map(GroupName.normalizeSender).filter { !$0.isEmpty })
        guard current.count >= minimumSenderCount else { return nil }

        var best: (key: String, score: Double)?
        var tied = false
        for (key, memory) in memories {
            let known = Set(memory.senders.map(GroupName.normalizeSender).filter { !$0.isEmpty })
            guard known.count >= minimumSenderCount else { continue }
            let overlap = current.intersection(known).count
            let smaller = min(current.count, known.count)
            let score = Double(overlap) / Double(smaller)
            guard score >= scoreThreshold else { continue }
            if best == nil || score > best!.score {
                best = (key, score)
                tied = false
            } else if score == best!.score {
                tied = true
            }
        }
        return tied ? nil : best?.key
    }
}

public enum ScenePrompt {
    /// - Parameter skills: Resolves each `{{skill:id}}` for the destination.
    ///   Nil (no skill library available) still renders every reference,
    ///   naming skills by id.
    public static func render(
        scene: WeChatScene,
        previousSummaryAt: Date?,
        currentEnd: Date? = nil,
        skills: SkillRenderContext? = nil,
        locale: Locale = .current,
        timeZone: TimeZone = .current
    ) -> String? {
        let context = skills ?? SkillRenderContext(agent: nil) { id in
            SkillResolution(id: id, displayName: id, mode: .missing)
        }
        let instruction = SkillReference.replace(scene.instruction, render: context.phrase)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let output = SkillReference.replace(scene.outputSpec, render: context.phrase)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !instruction.isEmpty || !output.isEmpty else { return nil }

        var parts: [String] = []
        if !instruction.isEmpty { parts.append(instruction) }
        if !output.isEmpty { parts.append(L10n.format("输出规范：\n%@", output)) }
        // Inline references already carry their phrase; declared-only skills
        // (official or legacy scenes) get listed under 技能要求. An all-inline
        // scene emits no section at all.
        let inline = Set(SkillReference.parse(scene.instruction) + SkillReference.parse(scene.outputSpec))
        var seen = Set<String>()
        let listed = scene.requiredSkillIDs
            .filter { !inline.contains($0) }
            .filter { seen.insert($0).inserted }
            .map { L10n.format("- 使用%@", context.phrase($0)) }
        if !listed.isEmpty {
            parts.append(([L10n.text("技能要求：")] + listed).joined(separator: "\n"))
        }
        if let previousSummaryAt, let currentEnd, currentEnd > previousSummaryAt {
            let formatter = DateFormatter()
            formatter.locale = locale
            formatter.timeZone = timeZone
            formatter.dateFormat = "yyyy-MM-dd HH:mm"
            parts.append(L10n.format("续聊要求：只处理 %@ 之后的新消息，不要重复上次已经总结过的内容。", formatter.string(from: previousSummaryAt)))
        }
        return parts.joined(separator: "\n\n")
    }
}
