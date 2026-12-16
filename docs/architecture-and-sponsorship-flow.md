# 通话录屏助手 — 前后端协同与赞助发货全景架构指南

本文档图文并茂地介绍 **Android 客户端（App）**、**个人云服务器后端（FastAPI + SQLite）** 以及 **爱发电（赞助与收款平台）** 之间的完整配合关系、双保险自动发货流程、离线验签机制与云端日志审计体系。

---

## 一、整体系统拓扑架构

```mermaid
flowchart LR
    subgraph UserDevice["用户安卓手机（本地离线录屏）"]
        App["通话录屏助手 App"]
        LocalStore["本地离线凭证<br/>ECDSA P-256 公钥验签"]
        App <--> LocalStore
    end

    subgraph ThirdParty["第三方赞助平台（零资质收款）"]
        Afdian["爱发电主页 / 商品<br/>🍬¥1 · 🍞¥3 · ☕¥10 · 🧧红包"]
        CardStock["方式一（优先）：<br/>爱发电内置卡密库存自动发货"]
        Afdian --> CardStock
    end

    subgraph CloudServer["个人云服务器（如腾讯云轻量应用服务器）"]
        Proxy["Caddy / Nginx<br/>自动 HTTPS (443)"]
        API["FastAPI 赞助后端<br/>(127.0.0.1:8787)"]
        DB[("SQLite 数据库<br/>license_codes / device_bindings<br/>supporters / audit_events")]
        Logs["分级滚动日志<br/>app.log / audit.log / webhook.log"]
        Proxy --> API
        API <--> DB
        API --> Logs
    end

    App -- "1. 打开浏览器赞助" --> Afdian
    CardStock -. "2a. 有库存：私信直接发码" .-> App
    Afdian -- "2b. 付款成功 Webhook 回调" --> Proxy
    App -- "3. 输入激活码 / 或凭订单号自助领取" --> Proxy
    API -- "4. 签发 ECDSA P-256 离线凭证<br/>+ 累计金额/勋章/排行榜" --> App
```

### 核心设计原则
* **录屏业务 100% 离线**：通话录音、画面录制、回溯切片、音画合成全部在手机本地完成，**永远不经过云服务器**；
* **零账号零隐私**：App 发送给服务器的唯一标识是不可逆的匿名设备摘要 `SHA-256("csr-v1:" + ANDROID_ID)`，不收集手机号、微信信息、通讯录或录像；
* **零资质合规收款**：资金流完全托管给爱发电（支持微信/支付宝），个人服务器只处理订单号与激活码，不触碰任何资金结算；
* **一次激活，长期离线**：激活成功后服务器签发带 **ECDSA P-256** 数字签名的凭证，App 平时断网也能毫秒级本地验签，绝不因服务器临时维护影响使用。

---

## 二、赞助发货「双保险」机制（卡密库存优先 + Webhook 兜底）

为了兼顾 **极速到账（零延迟）** 与 **库存售罄不断货（零人工值守）**，采用「双通道协同」发货方案：

```mermaid
flowchart TD
    Pay["用户在爱发电完成赞助付款"] --> HasStock{"爱发电商品卡密库存<br/>是否还有余量？"}

    HasStock -- "有库存（99% 常态 · 优先通道）" --> CardDeliver["爱发电自动发卡系统<br/>秒级私信发送预置激活码<br/>CSR-XXXX-XXXX-XXXX"]
    CardDeliver --> UserRedeem["用户在 App「赞助专页」<br/>粘贴激活码完成核销"]

    HasStock -- "库存发完 / 任意金额红包<br/>（自动切换兜底通道）" --> Webhook["爱发电触发 Webhook<br/>POST /api/webhook/afdian"]
    Webhook --> Verify["后端验签 + 按订单号幂等查重<br/>自动生成对应金额激活码入库"]
    Verify --> Claim["用户在 App 粘贴「爱发电订单号」<br/>POST /api/sponsor/claim-by-order<br/>（后端二次向爱发电 OpenAPI 核验）"]
    Claim --> AutoActivate["后端直接完成核销并签发离线凭证"]

    UserRedeem --> Upgrade["累计金额按分叠加<br/>满 ¥10 自动晋级永久免打扰<br/>点亮勋章 + 触发对应档位粒子动画"]
    AutoActivate --> Upgrade
```

### 防重复领取（防薅羊毛）设计
* **预置卡密**在数据库标记为 `source='card_stock'`，核销后按激活码唯一绑定（最多 3 台设备）；
* **Webhook / 订单号自助领取**严格按爱发电 `out_trade_no`（订单号）做主键去重：
  * 如果该订单属于已配置自动发卡的商品且已发货，后端从爱发电订单详情识别后拒绝重复凭订单号再领一枚新码；
  * 如果该订单未走卡密发货（例如发卡库存告罄或用户打赏了任意金额红包），订单号自助领取接口会自动核验爱发电订单状态（已支付 `status == 2`）并直接为当前设备签发/核销一次性凭证！

---

## 三、前后端完整交互时序图

```mermaid
sequenceDiagram
    autonumber
    participant U as 用户 & 手机 App
    participant AF as 爱发电平台
    participant S as 个人云服务器 (FastAPI)

    Note over U,S: 场景 A：打开 App（静默检查开屏赞助与 Top 3 榜单）
    U->>S: GET /api/sponsor/config
    S-->>U: 文案 / 月上限4次 / 总赞助人数 / Top 3 榜单
    Note over U: 若本月已看满 4 次，或本地离线凭证有效，直接跳过不打扰

    Note over U,S: 场景 B：用户在「我的 → 赞助专页」完成赞助
    U->>AF: 跳转浏览器赞助（吃糖¥1 / 面包¥3 / 咖啡¥10 / 红包）
    AF-->>U: 优先：私信发放预置激活码（无库存则给订单号）
    AF->>S: POST /api/webhook/afdian (异步回调，按订单号幂等入库)

    Note over U,S: 场景 C：App 输入激活码（或订单号）核销
    U->>S: POST /api/license/activate {code, device_hash, nickname}
    S->>S: 1. IP/设备防爆破限流检查<br/>2. 校验码状态与3台设备上限<br/>3. 累计金额 += 本次金额（满¥10自动永久）<br/>4. 计算 Lv.0~Lv.5+ 庆祝等级<br/>5. 私钥 ECDSA P-256 签发离线凭证<br/>6. 写入 audit.log + audit_events
    S-->>U: 返回 signed token + 累计金额 + 庆祝等级
    U->>U: 公钥验签落盘 + 播放对应档位 Canvas 粒子动画 + 点亮勋章

    Note over U,S: 场景 D：浏览排行榜与过往记录
    U->>S: GET /api/sponsor/leaderboard & GET /api/sponsor/history
    S-->>U: 实时总赞助人数、排行榜列表与本机赞助明细
```

---

## 四、云端日志管理与可观测性设计

面向公网用户部署在云服务器后，后端分为 **3 条独立滚动日志通道**（按天切割、保留 30 天、防撑爆磁盘）+ **数据库审计表**：

| 日志通道 | 文件位置 | 记录内容 | 排障用途 |
| :--- | :--- | :--- | :--- |
| **运行与访问日志** | `logs/app.log` | 每次请求的 `request_id`、真实客户端 IP（支持反代 `X-Forwarded-For`）、路径、耗时（ms）、状态码、完整异常堆栈 | 排查 500 报错、慢请求、异常扫描流量 |
| **安全与业务审计日志** | `logs/audit.log` | 激活码生成、激活成功/失败原因、累计满 ¥10 升级永久事件、设备绑定超限、触发防爆破限流、修改昵称、管理员操作 | 追踪恶意爆破、核对用户累计金额与设备数 |
| **第三方 Webhook 日志** | `logs/webhook.log` | 爱发电回调原始摘要、签名/订单核验结果、幂等去重命中、订单号自助领取结果 | 用户反馈「付款没收到码」时 5 秒精准定位 |

* **隐私脱敏**：所有日志自动对 `ADMIN_TOKEN`、私钥、完整激活码中间段进行脱敏，保留 `request_id` 与订单号便于检索。
* **快捷排障接口**：管理员凭 `X-Admin-Token` 可随时调用 `GET /api/admin/stats` 查看实时统计（总码数、已核销数、累计金额、赞助人数）与 `GET /api/admin/logs/recent` 拉取最近审计记录。

---

## 五、代码仓库划分建议（公开 App + 私有后端）

| 仓库 | 可见性 | 存放内容 | 原因 |
| :--- | :---: | :--- | :--- |
| `call-screen-recorder` | **Public（公开）** | Android 客户端源码、双平台一键激活脚本、架构说明文档、公开协议 | 让用户完全信任客户端无后门、无隐私窃取 |
| `call-screen-recorder-server` | **Private（私有）** | 生产级 FastAPI 后端、爱发电 Webhook 验签与订单核验逻辑、限流防刷规则、Caddy/Nginx 配置、备份与运维脚本 | 保护服务器部署细节、防刷策略与运维脚本不外泄 |
