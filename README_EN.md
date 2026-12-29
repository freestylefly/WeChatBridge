<div align="center">
  <img src="shared/Screenshots/app-icon-rounded.png" width="128" alt="WeChatBridge icon" />
  <h1>WeChatBridge (微信流)</h1>
  <p><strong>Hundreds of unread group messages? Select, forward, and hand them to AI for a summary—or save them to your knowledge base.</strong></p>
  <p>Pick Codex, Claude, Doubao, QwenWork, Obsidian, and more straight from WeChat's “Forward to other apps” menu. No database access, no injection into WeChat. Chats stay local by default, with optional cloud skills.</p>

  <p>
    <a href="#download"><img src="https://img.shields.io/badge/free%20download-macOS%20%7C%20Windows%20%7C%20Android%20%7C%20iOS-07C160?style=flat-square" alt="Free download" /></a>
    <a href="#join-the-community"><img src="https://img.shields.io/badge/community-join%20WeChat%20group-07C160?style=flat-square&logo=wechat&logoColor=white" alt="Join the community group" /></a>
    <a href="https://github.com/freestylefly/WeChatBridge/stargazers"><img src="https://img.shields.io/github/stars/freestylefly/WeChatBridge?style=flat-square" alt="GitHub Stars" /></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue?style=flat-square" alt="MIT License" /></a>
  </p>

  <p>
    <a href="#download"><strong>Download</strong></a> ·
    <a href="#join-the-community"><strong>Community</strong></a> ·
    <a href="USAGE_EN.md">Usage guide</a> ·
    <a href="https://render.qmuse.pub/p/muse/2413870555736078">Website</a> ·
    <a href="README.md">简体中文</a> ·
    <a href="README_JA.md">日本語</a>
  </p>

  <img src="shared/Screenshots/demo-wechat-to-agent.gif" width="800" alt="Demo: select group messages in WeChat, forward them to WeChatBridge, pick a scene, and Codex starts summarizing" />
  <br />
  <sub>Select group messages → Forward to other apps → pick “Send to Codex” and a scene → the agent receives the conversation and starts summarizing</sub>
</div>

## What it does for you

<table>
  <tr>
    <th align="center" width="33%">Hand a group chat to AI</th>
    <th align="center" width="33%">Keep it in your knowledge base</th>
    <th align="center" width="33%">One scene per group</th>
  </tr>
  <tr>
    <td align="center"><img src="shared/Screenshots/usage-skill-result-top.png" alt="A summary an agent wrote from a group chat" /></td>
    <td align="center"><img src="shared/Screenshots/usage-obsidian-attachments.png" alt="Conversation and attachments in Obsidian" /></td>
    <td align="center"><img src="shared/Screenshots/usage-scene-picker.png" alt="Picking a scene while forwarding" /></td>
  </tr>
  <tr>
    <td><sub>Forward to Codex, Claude, Doubao, QwenWork, WorkBuddy, and more. The prompt is attached and the conversation pasted for you—press Return for a summary, to-dos, and minutes.</sub></td>
    <td><sub>Save it as an Obsidian note or Markdown in any folder, with images and attachments kept as they are and filed by chat name.</sub></td>
    <td><sub>Keep a prompt for each group, such as “Group summary” or “Daily digest”, and pick one when you forward. Skill packs let agents read the links and videos people share.</sub></td>
  </tr>
</table>

More than 100 messages? WeChat forwards at most 100 at a time, so use “Collect in WeChatBridge” to pick them in batches and send them all at once.

<div align="center">
  <img src="shared/Screenshots/usage-supported-agents.png" width="520" alt="Supported agents: Codex, Claude, Doubao, QwenWork, WorkBuddy, WeSight, DeepSeek Harness, and more" />
  <br />
  <sub>Twelve built-in entries, plus any app you add as a custom destination</sub>
</div>

## Get started in three steps

1. **Install**: download from the Lanzou Cloud links below. On macOS, drag WeChatBridge into Applications.
2. **Turn on entries**: in “WeChatBridge → Settings → Entries”, enable the destinations you want, such as “Send to Codex” or “Save to Obsidian”.
3. **Forward**: in WeChat, select messages → “Merge forward” → “Forward to other apps” → choose a WeChatBridge entry.

Requires WeChat for macOS 4.1.13 or later. Full steps, permissions, and troubleshooting live in the [usage guide](USAGE_EN.md).

## Download

> [!IMPORTANT]
> - **Completely free — do NOT buy any Lanzou Cloud VIP/membership**: “High-speed download / VIP” prompts on Lanzou Cloud are third-party ads; just click the regular download button.
> - **Extraction password is always `向明`** (no password needed for iOS TestFlight).
> - **About GitHub Releases**: GitHub Releases currently hosts the Android beta (`v1.0.0-android-beta1`) only. Please get the latest macOS and Windows installers from the Lanzou Cloud links below (desktop installers will be mirrored to GitHub Releases in the next full cross-platform release).

| Platform | Download | Password | Which file to pick |
| --- | --- | --- | --- |
| macOS 13+ (Apple Silicon and Intel) | [wwbsr.lanzout.com/b0umjur8h](https://wwbsr.lanzout.com/b0umjur8h) | `向明` | Pick the `.dmg` with the **highest version number** |
| Windows 10 / 11 | [wwbsr.lanzout.com/b0umjur4d](https://wwbsr.lanzout.com/b0umjur4d) | `向明` | Pick the latest `*-Windows-Setup.exe` (recommended) |
| Android 8.0+ (`1.0.0-beta1`) | [wwbsr.lanzout.com/b0umpq8mj](https://wwbsr.lanzout.com/b0umpq8mj) / [GitHub Releases](https://github.com/freestylefly/WeChatBridge/releases/tag/v1.0.0-android-beta1) | `向明` | Pick the latest `.apk` (offline, zero network permission) |
| iOS 17+ (TestFlight public beta) | [testflight.apple.com/join/QMsbusWU](https://testflight.apple.com/join/QMsbusWU) | None | Install TestFlight from App Store, then open link |

- **macOS**: Open the DMG and drag WeChatBridge into Applications (if the icon shows a 🚫 or macOS cannot verify the app, see the [FAQ](USAGE_EN.md#faq)).
- **Windows**: Download the latest `*-Windows-Setup.exe` for one-click installation (`*.msi` is for silent/enterprise deployment; if WeChat 4.2+ requires the compatibility layer, follow the instructions inside the folder).
- **Android**: Supports Android 8.0 to Android 16; see [android/README.md](android/README.md) and the [FAQ](USAGE_EN.md#faq) if Xiaomi/Huawei blocks unknown APK installs.
- **iOS**: Install TestFlight from the App Store, then open the link above on your iPhone to join the beta and install the app. Feedback is welcome in the group.

## Join the community

<table>
  <tr>
    <td width="300" align="center">
      <a href="https://my.feishu.cn/wiki/Eq6twbgv5irYgikOa8Pc2fHfnKg#share-RNMedgl3VoT0M5xZRNVcCXPBnSe"><img src="https://img.shields.io/badge/👉%20Get%20the%20group%20QR%20code-07C160?style=for-the-badge&logo=wechat&logoColor=white" alt="Get the community group QR code" /></a>
      <br />
      <sub>Open the page and scan the current QR code with WeChat; it is kept up to date</sub>
    </td>
    <td>
      <strong>In the group you can:</strong>
      <ul>
        <li>Hear first about new releases and new platforms such as iOS</li>
        <li>Ask the developers directly when installing, finding an entry, or pasting doesn't work</li>
        <li>Pick up the scene prompts and skill packs other members use—faster than writing your own</li>
        <li>Request features: tell us which app you want your conversations sent to</li>
      </ul>
      If the group is full or you can't get in, scan 向明's WeChat under “About us” below and mention “WeChatBridge”.
      <br /><br />
      The compatibility-layer code download is also available <a href="https://my.feishu.cn/wiki/Eq6twbgv5irYgikOa8Pc2fHfnKg#share-RNMedgl3VoT0M5xZRNVcCXPBnSe">here</a>.
    </td>
  </tr>
</table>

## ❤️ Sponsors

| Sponsor | Description |
| ------- | ----------- |
| <a href="https://apixo.ai/?utm_source=github&utm_medium=sponsorship&utm_campaign=wechat_bridge&utm_content=brand_mention" target="_blank" rel="noopener noreferrer"><img src="shared/Sponsors/apixo-ai-stacked-on-black.png" width="90" alt="APIXO AI: All-in-One AI Video Maker & Multimodal Creation Platform"></a> | **[APIXO AI](https://apixo.ai/?utm_source=github&utm_medium=sponsorship&utm_campaign=wechat_bridge&utm_content=brand_mention): All-in-One AI Video Maker & Multimodal Creation Platform**<br><br>Empower WeChat bots and AI assistants with instant 4K video generation and text-to-image capabilities.<br>🔥 **[Seedream 5.5](https://apixo.ai/models/seedream-5-5?utm_source=github&utm_medium=sponsorship&utm_campaign=wechat_bridge&utm_content=seedream_5_5) Text-to-Image API: 30% OFF official rate, from $0.014/call!**<br>Seamlessly compatible with **[MCP Integration](https://apixo.ai/mcp?utm_source=github&utm_medium=sponsorship&utm_campaign=wechat_bridge&utm_content=mcp_page)** for high-concurrency bot workflows. |
| <a href="https://www.dreamto.ai/?utm_source=awesome-gpt-image-2" target="_blank" rel="noopener noreferrer"><img src="shared/Sponsors/dreamto.jpg" width="216" alt="DreamTo"></a> | Thanks to **[DreamTo](https://www.dreamto.ai/?utm_source=awesome-gpt-image-2)** for sponsoring this project! DreamTo aims to be **the most cost-effective AI API platform**, offering Day 0 access to the latest and most popular AI models worldwide, with savings of up to **90% off official pricing**.<br>🔥 **GPT Image from just $0.004/image — generate 250 images for $1!** Nano Banana models start at $0.01/image, with deep discounts on leading video models including Kling, Seedance, Wan, and MAGI.<br>🎁 **Sign up to get 10 free Nano Banana images, 2 free MiniMax H3 videos, and unlimited free access to MiniMax H3 Image!**<br>👉 **[Sign up for DreamTo and claim your free credits →](https://www.dreamto.ai/?utm_source=awesome-gpt-image-2)** |
| <a href="https://www.packyapi.ai/register?aff=CV0c" target="_blank" rel="noopener noreferrer"><img src="shared/Sponsors/packycode.png" width="216" alt="PackyAPI (PackyCode)"></a> | Thanks to **PackyAPI (PackyCode)** for sponsoring WeChatBridge. PackyAPI offers API relay services for Claude Code, Codex, and Gemini, with automatic failover and smart routing. [Sign up to get started](https://www.packyapi.ai/register?aff=CV0c). |

## Why WeChatBridge

Starting with WeChat 4.1.13 for macOS, you can select messages and “merge forward” them to third-party apps. WeChat exports a ZIP containing the text transcript, images, and videos—a good fit for AI agents and local knowledge bases.

But the system's “Forward to other apps” menu only lists apps that ship a Share Extension, and most AI tools don't. WeChatBridge adds that missing entry point, so one forward goes straight to your agent, Obsidian, the clipboard, or any app you choose.

```mermaid
flowchart LR
    A[Select messages in WeChat] --> B[Merge forward]
    B --> C[WeChatBridge]
    C --> D[AI agent]
    C --> E[Obsidian / folder]
    C --> F[Clipboard]
    C --> G[Custom app]
```

## All features

<details>
<summary><strong>Highlights</strong></summary>

| Capability | Experience |
| --- | --- |
| Twelve native entries | Pick a destination in WeChat without opening the main app |
| AI agent hand-off | Activate the target app, attach a scene prompt, and paste the archive |
| Obsidian archiving | Create a Markdown note, retain the original ZIP, and organize it by chat name |
| Custom destinations | Add any macOS app; terminal-style apps can receive file paths only |
| Scenes and skills | Keep prompts per conversation and manage agent-compatible `SKILL.md` packages |
| Local history | Inspect delivery state, retry, copy, reveal files, and clean old batches |
| Safe fallback | Files remain on the clipboard when an app or permission is unavailable |
| Bilingual UI | Simplified Chinese and English throughout |

</details>

<details>
<summary><strong>Twelve built-in entries</strong></summary>

| Entry | Behavior |
| --- | --- |
| Send to Codex | Activate ChatGPT/Codex and paste the conversation archive |
| Send to Claude | Activate Claude and paste the conversation archive |
| Send to Doubao | Activate Doubao and paste the conversation archive |
| Send to QwenWork | Activate QwenWork and paste the conversation archive |
| Send to WorkBuddy | Activate WorkBuddy and paste the conversation archive |
| Send to WeSight | Activate WeSight and paste the conversation archive |
| Send to DeepSeek Harness | Activate DeepSeek Harness and paste the conversation archive |
| Save to Obsidian | Create a Markdown note and preserve the original attachment |
| Save to folder | Write Markdown and attachments to the selected folder; reveal files from the notification |
| Collect in WeChatBridge | Receive multiple original ZIPs, then choose a target and scene once |
| Copy to Clipboard | Keep the files ready for a manual paste |
| Send to Custom | Route the batch to an app from your own list |

When collecting in batches, select each batch in WeChat and share it to “Collect in WeChatBridge”. A floating bar shows the batches so far and where the last one started and ended; click “Finish and send” when you have them all. Original images and videos stay in the ZIPs, an unfinished collection can be resumed from History, and a failed send can be retried.

</details>

<details>
<summary><strong>More screenshots</strong></summary>

<table>
  <tr>
    <th align="center">WeChat forward menu</th>
    <th align="center">Destination switches</th>
  </tr>
  <tr>
    <td align="center"><img src="shared/Screenshots/usage-wechat-share-menu.png" width="380" alt="WeChatBridge entries in the WeChat forward menu" /></td>
    <td align="center"><img src="shared/Screenshots/usage-entries.png" width="420" alt="Entries settings pane" /></td>
  </tr>
  <tr>
    <th align="center">Scenes</th>
    <th align="center">Skill Center</th>
  </tr>
  <tr>
    <td align="center"><img src="shared/Screenshots/usage-scenes.png" width="420" alt="Scene management pane" /></td>
    <td align="center"><img src="shared/Screenshots/usage-skills.png" width="420" alt="Skill Center" /></td>
  </tr>
</table>

</details>

## Privacy by design

By default your conversations stay on your own computer:

- Chat content comes from files you export or, on macOS, plain text you paste yourself.
- The app does not read WeChat databases, decrypt data, inject code, or modify WeChat.
- Archives, scenes, and history stay on your computer by default.
- Optional cloud skills (in development) talk to a service you configure: accounts, the skill catalog and execution grants need the network, and metered runs submit only the inputs you authorize. Local archives are never uploaded in bulk, and cloud credentials are kept separate between the app and its signed `wcb` CLI.
- Every Share Extension runs inside the macOS sandbox without network access.
- Screen Recording is used only to recognize the chat name in WeChat's title bar; images are processed in memory.
- Accessibility is used only to activate a destination and perform the paste action.

## About us

For project updates and tips, follow our WeChat Official Account or add us on WeChat:

<table>
  <tr>
    <th align="center">向明</th>
    <th align="center">苍何</th>
  </tr>
  <tr>
    <td align="center"><img src="shared/Screenshots/wechat-xiangming.jpg" width="360" alt="WeChat QR code for 向明" /></td>
    <td align="center"><img src="shared/Screenshots/wechat-canghe.jpg" width="360" alt="WeChat QR code for 苍何" /></td>
  </tr>
</table>

---

## For developers

### Build from source

Building requires Xcode 16 or Command Line Tools with Swift 6 support (Xcode 16 itself needs macOS 14.5+); the built app runs on macOS 13+.

```bash
git clone https://github.com/freestylefly/WeChatBridge.git
cd WeChatBridge/macos
swift test
CONFIG=release Scripts/make-app.sh
```

The app is assembled at `macos/dist/微信流.app`. Install it into the current user's Applications directory and register its Share Extensions with:

```bash
Scripts/install-dev-build.sh
```

Open “WeChatBridge → Settings → Entries” and enable the destinations you want. They can also be managed in “System Settings → General → Login Items & Extensions → Sharing.”

> [!TIP]
> Local builds prefer an Apple Development or Developer ID identity from your keychain. When no certificate is available, the build uses ad-hoc signing and macOS may ask you to grant Accessibility again.

### Development checks

```bash
# macOS (run from macos/)
cd macos
swift test                                    # Run tests
swift Scripts/check-localizations.swift       # Validate Chinese and English resources
Scripts/check-release-config.sh               # Signing / bundle ID / App Group checks
Scripts/dev-preview.sh                        # Build, install, and open a development copy

# Windows
dotnet test windows/WeChatBridge.Windows.sln -c Release
```

<details>
<summary><strong>Project layout</strong></summary>

```text
macos/                    # macOS SwiftPM package
├── Sources/              # App, core logic, and Share Extension
├── Resources/            # Plists, entitlements, and localizations
├── Scripts/              # Build, install, signing, and release tooling
└── Tests/                # Swift Testing / XCTest coverage
ios/                      # iOS app (TestFlight public beta), XcodeGen project reusing WeChatBridgeCore
windows/                  # Windows .NET WPF solution, Share Target, and tests
shared/                   # Agent logos, design assets, screenshots, demos, and skills
site/                     # Sparkle update feed and release notes
```

Swift Package Manager owns the macOS source layout and the Sparkle dependency. `macos/Scripts/make-app.sh` assembles the host executable and twelve Share Extensions into a complete `.app` bundle. For iOS see `ios/project.yml`; for Windows see `windows/docs/README.zh-CN.md`.

</details>

### Contributing

Issues and pull requests are welcome:

1. Check [Issues](https://github.com/freestylefly/WeChatBridge/issues) for an existing discussion.
2. Fork the repository and create a focused branch from `main`.
3. Keep changes scoped and add tests for behavior changes.
4. Run `swift test` and the localization check before submitting.
5. Describe the motivation, verification, and any visual changes in the pull request.

Please report security issues privately through [GitHub Security Advisories](https://github.com/freestylefly/WeChatBridge/security/advisories/new). Avoid posting sensitive details in a public issue.

### Roadmap

- [x] Native merged-forward support from WeChat
- [x] Codex, Claude, Doubao, QwenWork, WorkBuddy, and WeSight
- [x] Local Obsidian archiving
- [x] Scene prompts and skill management
- [x] Universal 2 build, signing, and notarization pipeline
- [x] First public DMG release
- [x] Windows version
- [x] Android version (`1.0.0-beta1`)
- [x] iOS version (TestFlight public beta)
- [ ] Homebrew Cask
- [ ] More community scenes and skill packages

## License

WeChatBridge is released under the [MIT License](LICENSE).

## Acknowledgements

- [Dukou (渡口)](https://github.com/qzz0518/Dukou): WeChatBridge is built on this project.
- [Sparkle](https://github.com/sparkle-project/Sparkle) provides secure update delivery for the macOS app.
- Thanks to everyone who tested the app, shared feedback, and contributed code.

<div align="center">
  <br />
  <strong>If WeChatBridge saves you from scrolling through group chats, leave a ⭐️ Star so more people can find it.</strong>
  <br />
  <sub>Questions or ideas? <a href="#join-the-community">Come chat with us</a>.</sub>
</div>
