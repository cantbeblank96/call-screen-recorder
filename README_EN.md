<p align="center">
  <img src="docs/app-icon.png" width="120" height="120" alt="CallScreenRecorder Logo" />
</p>

<h1 align="center">CallScreenRecorder</h1>

<p align="center">
  <a href="README.md">简体中文</a> | <strong>English</strong>
</p>

<p align="center">
  A rootless Android 10+ screen &amp; call recorder that bypasses the "microphone occupied" block during WeChat/VoIP calls, featuring Automatic Call Recording and Replay Buffer.
</p>

<p align="center">
  <a href="https://afdian.com/a/hsukevin96">
    <img src="https://img.shields.io/badge/Afdian-Support%20the%20Author-946ce6?style=for-the-badge" alt="Support on Afdian" />
  </a>
</p>
<p align="center">
  ⚡ Official Afdian Creator Page (100% Free &amp; Open Source · Voluntary Sponsorship): <a href="https://afdian.com/a/hsukevin96">https://afdian.com/a/hsukevin96</a>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-10%2B%20(API%2029--35)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 10+" />
  <img src="https://img.shields.io/badge/Root-Rootless%20(Shizuku)-0EA5E9?style=flat-square" alt="Rootless" />
  <img src="https://img.shields.io/badge/License-Non--Commercial%20Source--Available-F59E0B?style=flat-square" alt="License" />
  <img src="https://img.shields.io/badge/Ads-Zero%20Ad%20SDKs-10B981?style=flat-square" alt="Zero Ad SDK" />
</p>

---

## 📱 Screenshots (Real Device)

<table>
  <tr>
    <td align="center" width="25%">
      <img src="docs/screenshots/01-record-home.png" width="200" alt="Record Home & Trigger Modes" /><br/>
      <sub><b>Record Home · 3 Modes</b><br/>Shizuku Ready · Invisible Pill</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/02-tree-canvas-demo.png" width="200" alt="Full-Screen Tree Canvas" /><br/>
      <sub><b>Full-Screen Tree Canvas</b><br/>Pan &amp; Zoom · Ghost Empty Nodes</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/07-demo-mode.png" width="200" alt="Interactive Demo Mode" /><br/>
      <sub><b>6-Step Interactive Sandbox</b><br/>Learn Safely Without Touching Files</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/03-me-account.png" width="200" alt="Me Tab & Multi-Device Slots" /><br/>
      <sub><b>Me Tab &amp; Account Center</b><br/>30-Day Welcome Bonus · Multi-Device</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="25%">
      <img src="docs/screenshots/04-sponsor-center.png" width="200" alt="Pixel-Art Sponsor Center" /><br/>
      <sub><b>Pixel-Art Voluntary Sponsor</b><br/>Cumulative ¥10 = Permanent Slot</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/05-feedback-center.png" width="200" alt="Feedback Center & Local Drafts" /><br/>
      <sub><b>Feedback &amp; Local Draft Box</b><br/>Backlog Guard · Sponsor Priority</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/06-feedback-sysinfo-consent.png" width="200" alt="Transparent System Info Consent" /><br/>
      <sub><b>Transparent System Info Opt-In</b><br/>Every Field Shown Before Upload</sub>
    </td>
    <td align="center" width="25%">
      <br/><b>✨ Native Built-In Media Suite</b><br/><br/>
      <sub>• Background H.265 / H.264 Compress<br/>• Lossless M4A Audio Extraction<br/>• Lossless &amp; Frame-Accurate Trim<br/>• GPU GLES20 Region Mosaic<br/>• One-Click Folder Migration<br/>• CN / TW / EN Localization</sub>
    </td>
  </tr>
</table>

---

## Key Features

### 1. Dual Audio Engines (Adaptive Across Devices)
* **Plan B — Shizuku Rootless Real-Time Capture (Recommended)**
  * Uses the open-source privilege bridge [Shizuku](https://github.com/RikkaApps/Shizuku) (UID 2000 / `com.android.shell`) to bypass standard Android microphone exclusivity and silence enforcement during `MODE_IN_COMMUNICATION` VoIP calls — **no root required**.
  * Streams PCM audio from a privileged `UserService` over a `ParcelFileDescriptor` pipe, encoding and muxing in real time with `MediaProjection` H.264 video directly into the system Gallery (`Movies/CallScreenRecorder/`).
  * Supports 6 selectable audio sources (`MIC`, `VOICE_COMMUNICATION`, `VOICE_CALL`, `VOICE_DOWNLINK`, `VOICE_RECOGNITION`, `UNPROCESSED`), `1.0x – 4.0x` software gain boost, live audio level meter, and automatic recovery when a call starts after recording has begun.
  * Bundles an offline Shizuku installer and a 3-step setup wizard inside the app.
* **Plan A — Silent Screen Capture + OEM Call Recording Auto-Mux**
  * Captures video without touching the microphone (zero conflict, Bluetooth headset friendly), then automatically scans OEM call/app recording folders (Xiaomi/HyperOS, OPPO/OnePlus ColorOS, vivo OriginOS, Huawei/Honor, Samsung), aligns timestamps, and losslessly muxes audio + video into a single MP4.
  * Includes an automatic device compatibility detector that clearly warns users when their phone does not support built-in WeChat call recording.

### 2. Three Trigger Modes (Pause/Resume, Replay Buffer & Invisible Floating Pill)
* **Manual Mode**: Standard one-tap start/stop with **seamless Pause & Resume** (zero A/V drift) from the main screen, floating control pill, or notification bar.
* **Exclude Floating Pill from Video**: Optionally keep the floating control pill visible and interactive on your physical screen while completely omitting it (zero black box!) from the recorded video via Shizuku `SKIP_SCREENSHOT`.
* **Auto Full Recording**: Low-power background standby monitor that automatically starts recording when a **WeChat-only** or **Any VoIP call** (WeChat, QQ, DingTalk, Feishu, etc.) connects, and saves automatically upon hangup.
* **Replay Buffer (Time-Shift Rolling Capture)**:
  * Inspired by OBS Replay Buffer and dashcams: silently records rolling 30-second MP4 segments covering the last **1 – 30 minutes** (default 10 min) during a call, automatically pruning older chunks to save storage.
  * Whenever an important moment happens, tap **Save** on the floating pill to lock in the preceding N minutes and continue recording seamlessly until the call ends — losslessly concatenated into one continuous MP4.
  * If the call ends before you tap Save (e.g. the other party hangs up first), a **post-call confirmation dialog** pops up so you can still choose **Save to Library** or **Discard** without accidentally losing important conversations.

### 3. Tree-Based Video Group Library, Background Editor & Transparent Sponsorship
* Clean 4-tab Material 3 navigation (**Record / Library / Me / Settings**) with **Simplified Chinese / Traditional Chinese / English** switching, customizable save folder under `Movies/` or `DCIM/`, optional **Space-Saving Call Mode** (720P · 15FPS · VBR), **H.265 (HEVC)** hardware encoding, and smart **< 10 GB low-storage prompts**.
* **Modern Gallery & Tree-Based Video Groups**: instant search by filename, `#tag`, date, or operation; smart date section grouping & sorting (newest / largest / longest); organizes original clips and all derived versions (compressed, trimmed, mosaiced, extracted audio) as expandable **Tree View / List View** groups with detached **Empty Node** retention whenever a parent file with children is deleted.
* **Pure-Native Background Media Suite (Zero FFmpeg Bloat)**: background foreground-service queue for **H.265/H.264 compression**, **lossless M4A audio extraction**, **fast lossless & frame-accurate video trimming**, and a **full-screen GPU GLES20 region mosaic / privacy redaction editor** (multi-region touch box drawing, pixelate or solid mask, optional time window).
* Built-in **Per-Device Setup Wizard & Interactive Demo Mode**: detects your phone brand/Android version with tailored step-by-step instructions; includes a 6-step zero-risk interactive sandbox tutorial (with demo pan/zoom tree canvas) and one-click historical video migration when changing save folder;
* **User Feedback & Suggestions Center** (*Me → Support Open Source → 💬 Feedback & Suggestions*): submit directly to the cloud (`10–500` chars, up to `3` auto-compressed screenshots, weekly frequency limit); before every cloud submission, **transparently lists all technical system-info fields** (zero PII) so users can explicitly opt in or opt out to aid reproduction; includes **unresolved backlog protection & local draft box** (auto-prompts saving locally when server/personal open queues are full or offline) and **priority triage for voluntary sponsors**;
* **Transparent Voluntary Sponsorship** (see [notes/sponsorship-plan.md](notes/sponsorship-plan.md)): zero third-party ad SDKs, pixel-art 4-tier Sponsor Center (Candy ¥1 / Bread ¥3 / Coffee ¥10 / Custom Red Packet), **cumulative ¥10 permanent device slots**, 6 distinct pure-Canvas celebration animations, a **replayable Milestone Badge Wall + personal history**, and a **live Supporter Leaderboard**.

---

## How It Works

During an active VoIP call (`AudioManager.MODE_IN_COMMUNICATION`), Android prevents regular third-party apps from sharing the microphone (either throwing an error or delivering all-zero silence) and blocks `AudioPlaybackCapture` from capturing `USAGE_VOICE_COMMUNICATION` streams.

In **Plan B**, Shizuku runs a persistent local service under ADB Shell (`com.android.shell`, UID 2000), which on Android 11+ holds `RECORD_AUDIO` and `CAPTURE_AUDIO_OUTPUT`. CallScreenRecorder binds a `Shizuku.UserService`, initializes a valid `com.android.shell` `AttributionSource` / `ContextImpl` for Android 12+, captures audio without disrupting the WeChat call, and pipes PCM frames back for real-time AAC + H.264 muxing.

```mermaid
flowchart LR
    A["📱 WeChat / QQ / DingTalk VoIP Call<br/>(MODE_IN_COMMUNICATION)"] --> B["🛡️ Shizuku UserService<br/>(UID 2000 · com.android.shell)"]
    A --> C["🎥 MediaProjection<br/>H.264 / H.265 HW Encoder"]
    B -->|"ParcelFileDescriptor<br/>Live PCM Pipe"| D["🎛️ MediaMuxer<br/>Real-Time A/V Sync"]
    C --> D
    D -->|"Manual / Auto Full"| E["📂 System Gallery & Tree Library<br/>Movies/CallScreenRecorder/"]
    D -->|"Replay Buffer Mode"| F["⏪ Rolling 30s Segment Ring<br/>(Last 1–30 Minutes)"]
    F -->|"Tap Save or Post-Call Confirm"| E
    F -->|"Confirm Discard"| G["🗑️ Auto-Prune Storage"]
```

### Tree-Based Video Groups & Ghost Empty Node Protection

```mermaid
flowchart TD
    R["🎬 Important_Call_Original.mp4 (480 MB)"] --> C["⬜ Empty Node: Deleted Compressed File<br/>(Retained as Skeleton While Children Exist)"]
    R --> A["🎙️ Voice_Archive.m4a (7 MB · Lossless Audio)"]
    C --> T["✂️ Key_Clip_02m-08m.mp4 (52 MB · Trimmed)"]
    T --> M["🟪 Redacted_Share.mp4 (46 MB · GPU Mosaic)"]
```

---

## Quick Start & Brand-Specific Tips

1. Install the latest Release APK and open the built-in **Device Setup Wizard** (in the **Settings** tab or the **Record** banner).
2. **Activate Shizuku (choose the easiest method for your phone)**:
   * **Most Android 11+ devices (Xiaomi, OPPO/OnePlus, vivo, Samsung, Pixel, newer Honor MagicOS 7+/8+) — No PC needed**:
     Enable `Developer Options → Wireless Debugging` and pair with Shizuku using the 6-digit pairing code.
   * **Older Honor MagicUI 6.x / Huawei EMUI devices (without Wireless Debugging UI)**:
     * **Critical anti-stop setting**: Enable **`Allow ADB debugging in charge only mode`** in Developer Options, and toggle off auto-manage in `App Launch` (keeping auto-launch / secondary launch / run in background enabled).
     * **Zero-CLI Portable Activator (Recommended — Windows & Linux)**:
       * **Windows**: Download the **Windows One-Click Installer & Activator Bundle (`.zip`)** from Releases (minimal ADB + both APKs), connect to the same Wi-Fi, set USB to **Charge Only**, and double-click the `.bat`.
       * **Linux**: Download the **Linux One-Click Installer & Activator Bundle (`.tar.gz`)** from Releases (bundled x86_64 ADB with automatic system `adb` fallback for ARM64 + both APKs), extract, and run `./一键安装并激活.sh`.
       * Follow the prompt to unplug before wireless activation — **Shizuku stays running cable-free until reboot** (after a reboot, simply pick option `[2]` to reactivate in seconds).
     * **PC-free option**: Activate via a second Android phone using Bugjaeger/ADB OTG.
3. Return to CallScreenRecorder, tap **Authorize Shizuku → Allow all the time**, and you're ready to record!

> 📖 Full brand-by-brand setup guide (Chinese): [docs/device-setup-guide.md](docs/device-setup-guide.md)

---

## Building From Source

### Requirements
* JDK 17, Android SDK (API 35), Gradle 8.10+ (Gradle Wrapper included)

### Steps
1. *(Optional)* Place the official [RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku/releases) APK at `app/src/main/assets/shizuku.apk` to enable the built-in offline installer.
2. Build Debug APK:
   ```bash
   ./gradlew assembleDebug
   ```
3. Build Signed Release APK:
   * Copy `keystore.properties.example` to `keystore.properties` (gitignored) and fill in your keystore credentials.
   * Run `./gradlew assembleRelease` (or `scripts/build-release.bat` on Windows to copy output into `release/`).

---

## Pricing & Sponsorship (No Paywalls — 100% Free, Voluntary Sponsorship Only)

**CallScreenRecorder has ZERO paid features and ZERO paywalls. Every core capability is 100% free and open source!**

* ❌ **No Paid Tiers or Limits**: No recording duration caps, no Replay Buffer trial limits, no watermarks, no locked resolutions, no login or phone number required.
* ❌ **No Ad SDKs**: Zero third-party ad networks, zero analytics SDKs, zero tracking.
* 💖 **Voluntary Sponsorship Only**: If you find this app helpful and want to help cover server/maintenance costs, you can optionally support the author in `Me → Sponsor Center` or on Afdian ([https://afdian.com/a/hsukevin96](https://afdian.com/a/hsukevin96)) — Candy ¥1 / Bread ¥3 / Coffee ¥10 / Red Packet.
* ✨ **Thank-You Perks**: Voluntary sponsors can dismiss the polite monthly splash notice (capped at 4/month; cumulative ¥10 auto-upgrades to Lifetime), enjoy **priority feedback triage**, unlock **6 distinct pure-Canvas celebration animations**, collect **replayable Milestone Badges**, view their sponsorship history, and optionally appear on the **Supporter Leaderboard**. Non-sponsors enjoy the exact same full feature set.

> Full transparent sponsorship & privacy commitment: [notes/sponsorship-plan.md](notes/sponsorship-plan.md).

---

## Privacy, Security Boundaries & Legal Notice

### 1. Local Offline Privacy
* All recording, rolling buffer caching, and A/V muxing happen **100% locally offline** on your device. No telemetry, no cloud uploads, no personal data collection.
* Always comply with local laws and regulations. **Obtain explicit consent from all call participants before recording any conversation.** Users bear sole responsibility for how they use this software.

### 2. Shizuku & Wireless Activation Security Notes (Full Transparency)
* **Shizuku (`com.android.shell`, UID 2000)**:
  * UID 2000 is **not full Root** (cannot read other apps' private `/data/data/` databases or modify `/system`), though it holds elevated shell privileges.
  * Shizuku enforces strict per-app authorization — **only grant Shizuku permission to open-source, trusted apps**, and revoke permissions anytime inside the Shizuku app.
* **Prefer Native Android 11+ Wireless Debugging**:
  * On devices with native **Wireless Debugging** (Xiaomi, OPPO/OnePlus, vivo, Samsung, Pixel, newer Honor MagicOS 7+/8+), always prefer it — it uses TLS, an ephemeral random port, and a 6-digit pairing code (no fixed port `5555`, no charge-only ADB needed).
* **Legacy Huawei EMUI / Honor MagicUI 6.x (`adb tcpip 5555` + Charge-Only ADB)**:
  * Because these ROMs hide native Wireless Debugging, cable-free persistence uses `adb tcpip 5555`, which keeps TCP port `5555` listening until reboot (empirically on MagicUI 6.1, running `adb usb` to close `5555` also terminates Shizuku).
  * Stock Android's `ro.adb.secure=1` RSA key verification still prevents unauthorized devices on the LAN or public USB kiosks from silently accessing your phone without an explicit tap on an unlocked screen.
  * **Best Practices**: Only check *"Always allow"* on your own trusted PCs; tap **Revoke USB debugging authorizations** after using any shared PC; never approve unexpected ADB prompts on public Wi-Fi or public USB chargers; reboot or disable USB Debugging when you want port `5555` closed.

---

## License, Sponsorship & Commercial Use

* **100% Free Core Features & Transparent Sponsorship**: Zero third-party ad SDKs and zero user tracking. Read the sponsorship & privacy commitment in [notes/sponsorship-plan.md](notes/sponsorship-plan.md).
* Licensed under the **CallScreenRecorder Non-Commercial Source-Available License** (see [LICENSE](LICENSE)):
  * ✅ **Personal & Non-Commercial Use**: Free to download, use, study, modify, fork, and share for strictly personal or non-commercial purposes (retain copyright & license notices).
  * ❌ **Commercial Use Restricted**: Any commercial use of this project or any forked/modified derivative requires **prior written authorization from the author**.
* Thanks to [Shizuku](https://github.com/RikkaApps/Shizuku) for making rootless privileged Android APIs accessible.
