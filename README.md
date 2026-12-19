<p align="center">
  <img src="docs/app-icon.png" width="120" height="120" alt="通话录屏助手 Logo" />
</p>

<h1 align="center">通话录屏助手（CallScreenRecorder）</h1>

<p align="center">
  <strong>简体中文</strong> | <a href="README_EN.md">English</a>
</p>

<p align="center">
  面向 Android 10+ 的免 Root 通话录屏工具 · 解决微信通话录屏“麦克风被占用” · 支持通话自动录屏与回溯录制（Replay Buffer）
</p>

<p align="center">
  <a href="https://afdian.com/a/hsukevin96">
    <img src="https://img.shields.io/badge/%E7%88%B1%E5%8F%91%E7%94%B5-%E8%B5%9E%E5%8A%A9%E6%94%AF%E6%8C%81%E4%BD%9C%E8%80%85-946ce6?style=for-the-badge" alt="爱发电赞助支持作者" />
  </a>
</p>
<p align="center">
  ⚡ 作者爱发电主页（自愿赞助 · 全功能免费开源）：<a href="https://afdian.com/a/hsukevin96">https://afdian.com/a/hsukevin96</a>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-10%2B%20(API%2029--35)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 10+" />
  <img src="https://img.shields.io/badge/Root-免%20Root%20(Shizuku)-0EA5E9?style=flat-square" alt="Rootless" />
  <img src="https://img.shields.io/badge/License-非商业源码可用-F59E0B?style=flat-square" alt="License" />
  <img src="https://img.shields.io/badge/Ads-零第三方广告%20SDK-10B981?style=flat-square" alt="Zero Ad SDK" />
</p>

---

## 📱 界面一览（真机实拍）

<table>
  <tr>
    <td align="center" width="25%">
      <img src="docs/screenshots/01-record-home.png" width="200" alt="录制主页与三种触发模式" /><br/>
      <sub><b>录制主页 · 三大模式</b><br/>Shizuku 就绪 · 悬浮球防入画</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/02-tree-canvas-demo.png" width="200" alt="全屏看树画板与空节点保护" /><br/>
      <sub><b>全屏看树画板</b><br/>自由拖动缩放 · 空节点保护</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/07-demo-mode.png" width="200" alt="交互式演示模式" /><br/>
      <sub><b>6 步交互式演示模式</b><br/>零风险沙盒上手全部功能</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/03-me-account.png" width="200" alt="我的页面与权益管理" /><br/>
      <sub><b>「我的」账号与权益中心</b><br/>注册送 30 天 · 多机同步</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="25%">
      <img src="docs/screenshots/04-sponsor-center.png" width="200" alt="像素风赞助专页" /><br/>
      <sub><b>像素风自愿赞助专页</b><br/>累计满 ¥10 解锁永久名额</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/05-feedback-center.png" width="200" alt="用户反馈与本地草稿箱" /><br/>
      <sub><b>反馈中心与本地草稿箱</b><br/>积压自动提醒 · 赞助者优先</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/06-feedback-sysinfo-consent.png" width="200" alt="系统信息透明授权弹窗" /><br/>
      <sub><b>系统信息透明询问</b><br/>全字段摊开展示 · 自主可选</sub>
    </td>
    <td align="center" width="25%">
      <br/><b>✨ 更多内置纯原生能力</b><br/><br/>
      <sub>• 后台 H.265 / H.264 压缩<br/>• 无损提取 M4A 纯语音<br/>• 极速无损 / 精确剪辑<br/>• 全屏 GPU 区域打码<br/>• 修改保存目录一键迁移<br/>• 简/繁/英 三语切换</sub>
    </td>
  </tr>
</table>

---

## 核心特性

### 1. 双录音引擎，按机型自动适配
* **方案 B：Shizuku 免 Root 提权实时双录（推荐）**
  * 借助开源权限桥梁 [Shizuku](https://github.com/RikkaApps/Shizuku)（UID 2000 / `com.android.shell` 权限），在不 Root 的前提下突破普通应用在 `MODE_IN_COMMUNICATION` 通话态下的麦克风独占与强制静音限制。
  * 通过独立 `UserService` + 管道流实时回传 PCM 音频，与 `MediaProjection` H.264 画面实时封装为标准 MP4，直接写入系统相册 `Movies/CallScreenRecorder/`。
  * 内置 6 种底层音频源切换（`MIC` / `VOICE_COMMUNICATION` / `VOICE_CALL` / `VOICE_DOWNLINK` / `VOICE_RECOGNITION` / `UNPROCESSED`）、`1.0x ~ 4.0x` 音量增益、实时音量条与通话态切入自恢复。
  * 内置官方 Shizuku 离线安装包与三步向导，降低普通用户配置门槛。
* **方案 A：无声录屏 + 系统通话录音自动合成**
  * 录制期间完全不申请麦克风（100% 零冲突、支持蓝牙耳机），结束后自动扫描国产主流 ROM（小米/红米、OPPO/一加、vivo/iQOO、华为/荣耀、三星）的系统通话/应用录音目录，按时间戳自动对齐并无损合并音视频轨。
  * 内置机型兼容性自动检测：对不支持微信应用通话录音的机型会明确提醒，避免误用。

### 2. 三大触发模式（含「回溯录制」、暂停/恢复与悬浮球防入画）
* **手动模式**：常规一键开始/停止，录制中支持 **随时暂停与继续**（无音画偏移），带可拖动悬浮控制球（在微信聊天界面即可随时暂停或停止）。
* **悬浮球“屏幕可见、成片隐藏”**：开启开关后，基于 Shizuku 底层 `SKIP_SCREENSHOT` 权限，你在手机屏幕上仍可随时看到并操作悬浮球，但成片视频里**完全不会录进悬浮球（零黑块）**，也可以按需切换为将悬浮球一起录进画面。
* **自动全量录制**：开启后台低耗监听后，检测到 **仅微信通话** 或 **任意语音通话（微信/QQ/钉钉/飞书等）** 接通即自动开始录屏录音，挂断自动保存。
* **回溯录制（Replay Buffer / 时光回溯）**：
  * 类似 OBS 回放缓存与行车记录仪：通话接通后后台按每 30 秒循环切片缓存最近 **1 ~ 30 分钟**（默认 10 分钟），超期自动清理；
  * 通话中聊到重点时，点击悬浮球 **「保存」**，立刻锁定当前前 N 分钟的全部历史内容并继续录完通话，挂断后无损拼接保存为完整视频；
  * 若通话意外挂断或忘记点保存，**挂断后会弹出二次确认窗口**让你决定「保存至录像库」还是「确认丢弃」，既不遗漏重点又节省空间。

### 3. 树状录像组管理、后台剪辑/压缩/区域打码与开源赞助体系
* 底部 4 标签结构（**录制 / 录像库 / 我的 / 设置**），支持 **简体中文 / 繁體中文 / English** 三语切换，支持自定义视频保存位置（`Movies/` 或 `DCIM/` 任意子目录），支持 **省空间通话模式**（720P · 15FPS · VBR 低码率）、**H.265 (HEVC) 高效编码** 以及 **剩余空间不足 10 GB 智能提醒**；
* **现代相册式树状录像库**：支持按文件名/`#标签`/日期/操作类型实时搜索、按日期智能分组与按时间/体积/时长排序；以**录像组（衍生树）**为单位管理原片及其压缩/剪辑/打码/纯音频子节点，点击展开可一键切换 **树状视图 / 列表视图**，并支持删除含子节点的原片后保留为树中空节点（仅无子节点时才允许彻底移除）；
* **纯原生后台媒体处理引擎（零 FFmpeg 体积膨胀）**：支持 **后台视频压缩与 H.265/H.264 转换**、**无损提取 M4A 纯语音**、**极速无损 / 精确到帧视频剪辑**、以及 **可视化全屏 GPU 硬件区域打码（马赛克像素块 / 纯黑隐私遮挡，支持多框与指定时段）**，均在后台队列运行并实时展示进度，不打断正常使用；
* 内置 **本机专属配置向导与交互式演示模式**：自动识别当前手机品牌与系统版本（荣耀 / 华为 / 小米 / OPPO / vivo / 三星及原生 Android）给出针对性说明；提供 6 步零风险交互沙盒教程（含模拟树状画板），首次安装可选体验，也可随时在「我的」折叠入口重温；修改保存位置时支持一键迁移历史录像；
* **用户反馈与建议中心**（「我的 → 支持开源与免打扰赞助 → 💬 反馈与建议」）：支持直接提交至云端（`10~500` 字、最多附 `3` 张自动压缩截图、单人每周上限 `3` 次）；提交前**主动询问并全字段摊开展示**本机技术系统信息（零个人隐私），由用户自主选择是否附带以便开发者精准复现；内置 **未解决积压保护与本地草稿箱**（积压或离线时自动提醒先存本地草稿，历史问题解决后再一键补交）；**赞助支持过的用户提交的反馈享有优先排期处理**；
* **开源透明的自愿赞助体系**（详见 [notes/sponsorship-plan.md](notes/sponsorship-plan.md)）：零第三方广告 SDK、零隐私追踪；内置像素风 4 档赞助专页（吃糖 ¥1 / 吃面包 ¥3 / 喝咖啡 ¥10 / 任意红包），支持 **累计金额满 ¥10 解锁永久免打扰设备名额**、**6 档差异化纯 Canvas 粒子庆祝动画**、**过往赞助记录与勋章墙** 以及 **实时赞助鸣谢排行榜**。

---

## 工作原理简介

为什么微信通话时普通录屏 App 录不到声音？
* Android 在 VoIP 通话态（`AudioManager.MODE_IN_COMMUNICATION`）下，会拦截普通第三方 App 的并发录音请求（报错“麦克风被占用”或强制输出全 0 静音数据），同时禁止 `AudioPlaybackCapture` 捕获 `USAGE_VOICE_COMMUNICATION` 音频流。
* **Shizuku 方案原理**：Shizuku 利用开发者调试身份（ADB `com.android.shell`，UID 2000）在手机本地运行持久化特权代理。Android 11+ 的 `com.android.shell` 默认具备系统级 `RECORD_AUDIO` 与 `CAPTURE_AUDIO_OUTPUT` 权限；本项目通过 `Shizuku.UserService` 在 UID 2000 进程中修正 `AttributionSource` / `opPackageName` 后进行音频采集，经由 `ParcelFileDescriptor` 管道回传至主 App 与屏幕编码流同步封装。

```mermaid
flowchart LR
    A["📱 微信 / QQ / 钉钉语音通话<br/>(MODE_IN_COMMUNICATION)"] --> B["🛡️ Shizuku UserService<br/>(UID 2000 · com.android.shell)"]
    A --> C["🎥 MediaProjection<br/>H.264 / H.265 硬件编码"]
    B -->|"ParcelFileDescriptor<br/>实时 PCM 音频流"| D["🎛️ MediaMuxer<br/>实时音画同步封装"]
    C --> D
    D -->|"手动 / 自动全量"| E["📂 系统相册 & 树状录像库<br/>Movies/CallScreenRecorder/"]
    D -->|"回溯录制模式"| F["⏪ 30s 循环切片缓存<br/>(保留最近 1~30 分钟)"]
    F -->|"点「保存」或挂断确认"| E
    F -->|"确认丢弃"| G["🗑️ 自动清理释放空间"]
```

### 树状录像组与「空节点保护」结构示意

```mermaid
flowchart TD
    R["🎬 微信重要沟通_原片.mp4 (480 MB)"] --> C["⬜ 空节点：原压缩文件已删<br/>(因含子节点而自动保留树骨架)"]
    R --> A["🎙️ 纯语音归档.m4a (7 MB · 无损提取)"]
    C --> T["✂️ 重点片段_02分-08分.mp4 (52 MB · 剪辑)"]
    T --> M["🟪 对外脱敏版_打码.mp4 (46 MB · GPU 区域马赛克)"]
```

---

## 安装与激活指南（分机型最优路径）

1. **安装本 App**：从 Releases 下载最新正式版 APK 安装；在「录制」页按引导点击 **「① 一键安装 Shizuku」**（已内置官方离线包，免翻墙）。
2. **激活 Shizuku 服务（按手机情况选最省事的一种）**：
   * **绝大多数 Android 11+ 手机（小米、OPPO/一加、vivo、三星、Pixel、较新荣耀 MagicOS 7+/8+）→ 纯手机免电脑！**
     打开 `开发者选项 → 无线调试`，在 Shizuku 中点「配对」填入 6 位配对码即可直接激活，全程无需电脑。
   * **少数隐藏了“无线调试”的老款华为 EMUI / 荣耀 MagicUI 6.x 机型**：
     * **必做设置（防止拔线即停）**：进入 `设置 → 系统和更新 → 开发人员选项`，开启 **「“仅充电”模式下允许 ADB 调试」**；并在 `应用启动管理 → Shizuku` 中关闭右侧蓝色总开关，保持允许自启动/关联启动/后台活动。
     * **最省事免命令行激活（推荐 · 支持 Windows 与 Linux）**：
       * **Windows 用户**：从 Releases 下载 **「Windows 一键安装激活包 (.zip)」**（已内置精简 ADB + 双 APK），解压后连同一 Wi-Fi、插线选 **「仅充电」**，双击 `双击一键安装并激活.bat` 按提示操作即可；
       * **Linux 用户**：从 Releases 下载 **「Linux 一键安装激活包 (.tar.gz)」**（已内置官方 x86_64 ADB 与双 APK，ARM64 设备自动回退系统 `adb`），解压后运行 `./一键安装并激活.sh` 即可完成防拔线掉线激活；
       * 按提示先拔线再无线启动后，**拔线后不重启将一直稳定运行**（手机重启后选 `[2]` 几秒即可重新激活）。
     * **免电脑激活**：用另一台安卓手机安装「甲壳虫 ADB 助手」，两台手机连线 3 秒即可激活。
3. **完成授权**：回到本 App 点击 **「③ 一键授权 Shizuku」 → 始终允许** 即可开始录制。

> 📖 **完整分机型图文步骤指南**：详见 [各品牌安卓机型配置与防踩坑指南（荣耀 MagicUI / 华为 / 小米 / OPPO / vivo / 三星）](docs/device-setup-guide.md)。

---

## 本地构建说明（开发者）

### 环境要求
* JDK 17 + Android SDK（API 35）+ Gradle 8.10+（项目已内置 Gradle Wrapper）

### 构建步骤
1. （可选）将官方 [RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku/releases) APK 放入 `app/src/main/assets/shizuku.apk` 以支持 App 内离线一键安装。
2. 编译 Debug APK：
   ```bash
   ./gradlew assembleDebug
   ```
3. 编译正式签名 Release APK：
   * 复制 `keystore.properties.example` 为 `keystore.properties`（已被 `.gitignore` 忽略），填入你自己的签名证书路径与密码；
   * 执行 `./gradlew assembleRelease`（Windows 用户也可直接运行 `scripts/build-release.bat`，产物将自动输出到 `release/` 目录）。

---

## 关于是否收费（没有收费，只有自愿赞助）

**本软件没有任何收费功能、没有任何会员付费墙，全部核心能力 100% 免费且开源！**

* ❌ **没有收费限制**：不限录制时长、不限回溯录制次数、不加水印、不锁画质（720P/1080P 全开放）、不要求注册账号或绑定手机号；
* ❌ **没有流氓广告 SDK**：不接入任何第三方广告联盟 SDK，绝不偷偷采集隐私或上传你的通话记录；
* 💖 **只有自愿赞助**：如果你觉得这个工具帮到了你，欢迎在 App「我的 → 赞助支持作者」或作者爱发电主页 [https://afdian.com/a/hsukevin96](https://afdian.com/a/hsukevin96) 自愿请作者吃颗糖（¥1）、吃个面包（¥3）、喝杯咖啡（¥10）或发个任意金额小红包，用以分摊个人服务器与维护成本；
* ✨ **对赞助者的小小心意**：每月最多展示 4 次的诚恳开屏提示页可凭赞助免除（金额按分累计，满 ¥10 自动永久免打扰）、**用户反馈中心享有优先排期处理**，并附赠 **6 档纯代码粒子庆祝动画、赞助勋章墙（点击可随时重温特效）与赞助鸣谢排行榜**——即使完全不赞助，软件的全部功能也与赞助者完全一致。

> 透明公开的赞助方案设计与隐私边界说明详见：[notes/sponsorship-plan.md](notes/sponsorship-plan.md)。

---

## 隐私、安全边界与合规声明

### 1. 本地离线与隐私承诺
* 本工具所有音视频录制、缓存切片与拼接合成**全部在本地设备离线完成**，不收集、不上传任何用户通话内容或个人数据。
* 请严格遵守所在国家与地区的法律法规，**在录制他人语音或通话画面前，请务必征得对方明确同意**。任何因违规使用本工具产生的法律责任由使用者自行承担。

### 2. Shizuku 与无线激活的安全边界说明（完全透明）
为了让所有用户清楚了解权限原理与潜在风险，以下如实说明本方案涉及的系统机制及防护建议：
* **Shizuku（UID 2000 / `com.android.shell`）权限边界**：
  * UID 2000 **不是 Root**（无法读取微信或银行 App 的私有应用数据目录，也无法篡改系统分区），但拥有较高的系统调试权限；
  * Shizuku 采用严格的白名单授权机制，任何 App 未经你手动点击「允许」均无法调用。**请仅将 Shizuku 权限授予开源、可信的应用**，并可随时在 Shizuku App 内一键撤销授权。
* **优先使用系统原生「无线调试」（Android 11+）**：
  * 小米、OPPO/一加、vivo、三星、Pixel 及较新荣耀 MagicOS 7+/8+ 请优先使用系统自带的 **「无线调试」**（采用 TLS 加密、随机临时端口与 6 位一次性配对码，无需打开固定 `5555` 端口，也无需开启“仅充电 ADB”）。
* **老款华为 EMUI / 荣耀 MagicUI 6.x 走 `tcpip 5555` + “仅充电模式 ADB”的注意事项**：
  * 在该类无原生无线调试入口的机型上，脱线防掉线方案会通过 `adb tcpip 5555` 在局域网开启 `5555` 调试端口直至手机重启（实测在 MagicUI 6.1 上通过 `adb usb` 关闭 `5555` 会连带停止 Shizuku，因此运行期间该端口会保持监听）；
  * 所有正规量产安卓机均默认启用 `ro.adb.secure=1`（RSA 公钥认证），**局域网陌生设备或陌生公共充电桩无法静默入侵**（需手机解锁且用户亲手点「允许调试」）；
  * **安全防护建议**：
    1. 仅在自己的可信电脑上勾选「始终允许调试」，在他人电脑使用后及时进入 `开发者选项 → 撤销 USB 调试授权`；
    2. 公共场所充电尽量使用充电宝或纯电源线，**绝不点击任何陌生电脑/充电桩或公共 Wi-Fi 下弹出的「允许 USB 调试」**；
    3. 如长期处于不可信公共 Wi-Fi 且暂时不需要录屏，重启手机或关闭「USB 调试」即可立即关闭 `5555` 端口。

---

## 开源协议、赞助机制与商业授权

* **全功能开源免费 & 透明赞助机制**：本项目核心功能全部免费开源，不接入任何第三方流氓广告 SDK；详见公开说明文档 [notes/sponsorship-plan.md](notes/sponsorship-plan.md)。
* 本项目采用 **非商业源码可用协议**（详见 [LICENSE](LICENSE)）：
  * ✅ **个人与非商业用途完全自由**：欢迎自由下载、使用、学习、修改、Fork 及非商业分享（请保留版权与协议声明）。
  * ❌ **禁止未经许可的商业用途**：任何个人、团队或组织若计划将本项目或基于本项目的 Fork/衍生版本用于商业用途（包括付费销售、广告变现、商业产品集成、企业商用等），**必须事先联系作者获取书面商业授权**。
* 感谢开源项目 [Shizuku](https://github.com/RikkaApps/Shizuku) 提供的免 Root 权限桥梁能力。
