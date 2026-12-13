# 通话录屏助手 — 极简自托管赞助后端（`server/`）

面向个人服务器的极简赞助页与激活码核销 API（Python FastAPI + SQLite，内存占用 < 30 MB）。

## 快速部署（Docker 一键启动）

1. 生成签名密钥对（或首次启动由服务自动生成）：
   ```bash
   python keygen.py
   ```
   将控制台输出的 **Public Key (Base64 SPKI)** 填入 Android 端的 `SponsorConfig.kt`（私钥仅保留在服务器 `/data/ecdsa_private.pem`，绝不放进 App 或 Git）。
2. 复制环境变量配置：
   ```bash
   cp .env.example .env
   ```
   编辑 `.env`，设置 `ADMIN_TOKEN`、爱发电主页链接和赞助页文案。
3. 一键启动：
   ```bash
   docker compose up -d --build
   ```
4. 配置 Nginx / Caddy 反向代理 HTTPS 域名到 `127.0.0.1:8787`，然后：
   * 在爱发电开发者后台将 Webhook 地址设为 `https://你的域名/api/webhook/afdian`；
   * 将 Android 端 `SponsorConfig.kt` 中的 `DEFAULT_SERVER_BASE_URL` 改为 `https://你的域名`。

## 手动生成测试/赠送激活码示例

```bash
curl -X POST https://你的域名/api/admin/codes/generate \
  -H "X-Admin-Token: 你的ADMIN_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"tier": "LIFETIME", "count": 5}'
```
支持档位：`QUARTERLY`（90天/¥1）、`YEARLY`（365天/¥3）、`LIFETIME`（永久/¥10）。
