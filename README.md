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

### 2. 三大触发模式（含「回溯录制」与暂停/恢复）
* **手动模式**：常规一键开始/停止，录制中支持 **随时暂停与继续**（无音画偏移），带可拖动悬浮控制球（在微信聊天界面即可随时暂停或停止）。
* **自动全量录制**：开启后台低耗监听后，检测到 **仅微信通话** 或 **任意语音通话（微信/QQ/钉钉/飞书等）** 接通即自动开始录屏录音，挂断自动保存。
* **回溯录制（Replay Buffer / 时光回溯）**：
  * 类似 OBS 回放缓存与行车记录仪：通话接通后后台按每 30 秒循环切片缓存最近 **1 ~ 30 分钟**（默认 10 分钟），超期自动清理；
  * 通话中聊到重点时，点击悬浮球 **「保存」**，立刻锁定当前前 N 分钟的全部历史内容并继续录完通话，挂断后无损拼接保存为完整视频；
  * 若通话意外挂断或忘记点保存，**挂断后会弹出二次确认窗口**让你决定「保存至录像库」还是「确认丢弃」，既不遗漏重点又节省空间。

### 3. 增强型录像库、自定义保存路径与开源赞助体系
* 底部 3 标签结构（**录制 / 录像库 / 设置**），支持自定义视频保存位置（`Movies/` 或 `DCIM/` 任意子目录）；
* **录像库深度交互**：带真实首帧封面与时长角标，支持 **右滑快速置顶**、**左滑快捷操作**、**长按底部菜单**、**多选批量操作（批量打标签 / 批量分享 / 批量删除）**、**自定义标签管理与筛选**、**查看/复制本地完整路径与视频详情**；
* 内置 **本机专属配置向导**：自动识别当前手机品牌与系统版本（荣耀 / 华为 / 小米 / OPPO / vivo / 三星及原生 Android），只展示本机对应的分步说明，并提供直达系统设置的一键入口；
* **开源透明的轻赞助机制**（详见 [notes/sponsorship-plan.md](notes/sponsorship-plan.md)）：零第三方广告 SDK、零隐私追踪；设置页内置像素风 4 档赞助专页（吃糖 ¥1 / 吃面包 ¥3 / 喝咖啡 ¥10 / 任意红包），支持 **累计金额满 ¥10 自动永久免打扰**、**¥10 起每翻一倍解锁更华丽的纯代码 Canvas 粒子庆祝动画** 以及 **实时赞助鸣谢排行榜**。

---

## 工作原理简介

为什么微信通话时普通录屏 App 录不到声音？
* Android 在 VoIP 通话态（`AudioManager.MODE_IN_COMMUNICATION`）下，会拦截普通第三方 App 的并发录音请求（报错“麦克风被占用”或强制输出全 0 静音数据），同时禁止 `AudioPlaybackCapture` 捕获 `USAGE_VOICE_COMMUNICATION` 音频流。
* **Shizuku 方案原理**：Shizuku 利用开发者调试身份（ADB `com.android.shell`，UID 2000）在手机本地运行持久化特权代理。Android 11+ 的 `com.android.shell` 默认具备系统级 `RECORD_AUDIO` 与 `CAPTURE_AUDIO_OUTPUT` 权限；本项目通过 `Shizuku.UserService` 在 UID 2000 进程中修正 `AttributionSource` / `opPackageName` 后进行音频采集，经由 `ParcelFileDescriptor` 管道回传至主 App 与屏幕编码流同步封装。

---

## 安装与激活指南（分机型最优路径）

1. **安装本 App**：从 Releases 下载最新正式版 APK 安装；在「录制」页按引导点击 **「① 一键安装 Shizuku」**（已内置官方离线包，免翻墙）。
2. **激活 Shizuku 服务（按手机情况选最省事的一种）**：
   * **绝大多数 Android 11+ 手机（小米、OPPO/一加、vivo、三星、Pixel、较新荣耀 MagicOS 7+/8+）→ 纯手机免电脑！**
     打开 `开发者选项 → 无线调试`，在 Shizuku 中点「配对」填入 6 位配对码即可直接激活，全程无需电脑。
   * **少数隐藏了“无线调试”的老款华为 EMUI / 荣耀 MagicUI 6.x 机型**：
     * **必做设置（防止拔线即停）**：进入 `设置 → 系统和更新 → 开发人员选项`，开启 **「“仅充电”模式下允许 ADB 调试」**；并在 `应用启动管理 → Shizuku` 中关闭右侧蓝色总开关，保持允许自启动/关联启动/后台活动。
     * **最省事免命令行激活（推荐）**：从 Releases 下载 **「Windows 一键安装激活包 (.zip)」**（已内置精简 ADB + 双 APK，无需安装开发环境）。手机和电脑连同一 Wi-Fi，插线选 **「仅充电」** 后双击 `双击一键安装并激活.bat`，按提示先拔线再无线启动，**拔线后不重启将一直稳定运行**（手机重启后选 `[2]` 几秒即可重新激活）。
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

## 隐私与合规声明

* 本工具所有音视频录制、缓存切片与拼接合成**全部在本地设备离线完成**，不收集、不上传任何用户通话内容或个人数据。
* 请严格遵守所在国家与地区的法律法规，**在录制他人语音或通话画面前，请务必征得对方明确同意**。任何因违规使用本工具产生的法律责任由使用者自行承担。

---

## 开源协议、赞助机制与商业授权

* **全功能开源免费 & 透明赞助机制**：本项目核心功能全部免费开源，不接入任何第三方流氓广告 SDK；详见公开架构说明文档 [notes/sponsorship-plan.md](notes/sponsorship-plan.md) 及自托管后端源码 [server/](server/)。
* 本项目采用 **非商业源码可用协议**（详见 [LICENSE](LICENSE)）：
  * ✅ **个人与非商业用途完全自由**：欢迎自由下载、使用、学习、修改、Fork 及非商业分享（请保留版权与协议声明）。
  * ❌ **禁止未经许可的商业用途**：任何个人、团队或组织若计划将本项目或基于本项目的 Fork/衍生版本用于商业用途（包括付费销售、广告变现、商业产品集成、企业商用等），**必须事先联系作者获取书面商业授权**。
* 感谢开源项目 [Shizuku](https://github.com/RikkaApps/Shizuku) 提供的免 Root 权限桥梁能力。
