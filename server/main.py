"""
CallScreenRecorder Lightweight Sponsor & License Backend (v0.6.0)
- Built-in SQLite (zero external DB)
- Cumulative sponsorship tracking per anonymous device (3×¥3 + 1×¥1 = ¥10 -> auto Lifetime!)
- Escalating celebration tiers every 2× above ¥10 (¥10, ¥20, ¥40, ¥80, ...)
- Public Supporter Leaderboard & total supporter counter (optional nickname, anonymous by default)
- Native Afdian (爱发电) Webhook handler
- Offline-verifiable ECDSA P-256 signed license tokens
"""

from __future__ import annotations

import base64
import json
import math
import os
import secrets
import sqlite3
import time
from contextlib import contextmanager
from pathlib import Path
from typing import Any, Iterator

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from fastapi import FastAPI, Header, HTTPException, Query, Request
from pydantic import BaseModel, Field

DB_PATH = os.getenv("DB_PATH", "./data/sponsor.db")
PRIVATE_KEY_PATH = os.getenv("PRIVATE_KEY_PATH", "./keys/ecdsa_private.pem")
ADMIN_TOKEN = os.getenv("ADMIN_TOKEN", "")
MAX_DEVICES_PER_CODE = int(os.getenv("MAX_DEVICES_PER_CODE", "3"))

LIFETIME_THRESHOLD_FEN = 1000  # ¥10.00 cumulative unlocks Lifetime ad-free

TIER_DEFAULTS = {
    "CANDY": (90, 100),       # ¥1 / 3 months (Quarterly)
    "QUARTERLY": (90, 100),
    "BREAD": (365, 300),      # ¥3 / 1 year (Yearly)
    "YEARLY": (365, 300),
    "COFFEE": (0, 1000),      # ¥10 / Lifetime
    "LIFETIME": (0, 1000),
    "REDPACKET": (0, 1000),   # Custom amount (amount_fen can override)
}

app = FastAPI(title="CallScreenRecorder Sponsor API", version="0.6.0")

# ---------------------------------------------------------------------------
# Crypto Helpers (ECDSA P-256 / SHA256withECDSA)
# ---------------------------------------------------------------------------
_cached_private_key: ec.EllipticCurvePrivateKey | None = None


def get_private_key() -> ec.EllipticCurvePrivateKey:
    global _cached_private_key
    if _cached_private_key is not None:
        return _cached_private_key

    key_path = Path(PRIVATE_KEY_PATH)
    if key_path.exists():
        loaded = serialization.load_pem_private_key(key_path.read_bytes(), password=None)
        if not isinstance(loaded, ec.EllipticCurvePrivateKey):
            raise RuntimeError("PRIVATE_KEY_PATH must be an ECDSA private key")
        _cached_private_key = loaded
    else:
        key_path.parent.mkdir(parents=True, exist_ok=True)
        generated = ec.generate_private_key(ec.SECP256R1())
        key_path.write_bytes(
            generated.private_bytes(
                encoding=serialization.Encoding.PEM,
                format=serialization.PrivateFormat.PKCS8,
                encryption_algorithm=serialization.NoEncryption(),
            )
        )
        _cached_private_key = generated
    return _cached_private_key


def get_public_key_spki_b64() -> str:
    pub_der = get_private_key().public_key().public_bytes(
        encoding=serialization.Encoding.DER,
        format=serialization.PublicFormat.SubjectPublicKeyInfo,
    )
    return base64.b64encode(pub_der).decode("ascii")


def b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def sign_license_token(payload: dict[str, Any]) -> str:
    raw_json = json.dumps(payload, separators=(",", ":"), sort_keys=True).encode("utf-8")
    payload_b64 = b64url(raw_json)
    sig_der = get_private_key().sign(payload_b64.encode("ascii"), ec.ECDSA(hashes.SHA256()))
    return f"{payload_b64}.{b64url(sig_der)}"


def compute_celebration_level(total_amount_fen: int) -> int:
    """
    Level 0: < ¥10 (candy/bread)
    Level 1: ¥10 ~ ¥19.99 (coffee / lifetime unlocked)
    Level 2: ¥20 ~ ¥39.99 (10 * 2^1)
    Level 3: ¥40 ~ ¥79.99 (10 * 2^2)
    Level 4: ¥80 ~ ¥159.99 (10 * 2^3)
    Level 5+: ¥160+ (10 * 2^4 ...)
    """
    if total_amount_fen < LIFETIME_THRESHOLD_FEN:
        return 0
    ratio = total_amount_fen / float(LIFETIME_THRESHOLD_FEN)
    return 1 + int(math.floor(math.log2(max(ratio, 1.0))))


def level_title(level: int) -> str:
    if level <= 0:
        return "暖心支持者"
    if level == 1:
        return "永久咖啡大佬"
    if level == 2:
        return "璀璨星光大佬"
    if level == 3:
        return "炽焰传说大佬"
    if level == 4:
        return "皇冠荣耀大佬"
    return "宇宙传奇大佬"


# ---------------------------------------------------------------------------
# SQLite Persistence
# ---------------------------------------------------------------------------
def init_db() -> None:
    Path(DB_PATH).parent.mkdir(parents=True, exist_ok=True)
    with get_db() as conn:
        conn.executescript(
            """
            CREATE TABLE IF NOT EXISTS license_codes (
                code TEXT PRIMARY KEY,
                tier TEXT NOT NULL,
                duration_days INTEGER NOT NULL,
                amount_fen INTEGER NOT NULL DEFAULT 100,
                max_devices INTEGER NOT NULL DEFAULT 3,
                source TEXT NOT NULL DEFAULT 'manual',
                order_no TEXT UNIQUE,
                created_at INTEGER NOT NULL,
                first_activated_at INTEGER,
                expires_at INTEGER,
                revoked INTEGER NOT NULL DEFAULT 0
            );

            CREATE TABLE IF NOT EXISTS device_bindings (
                code TEXT NOT NULL,
                device_hash TEXT NOT NULL,
                bound_at INTEGER NOT NULL,
                last_seen_at INTEGER NOT NULL,
                PRIMARY KEY (code, device_hash),
                FOREIGN KEY (code) REFERENCES license_codes(code)
            );

            CREATE TABLE IF NOT EXISTS supporters (
                device_hash TEXT PRIMARY KEY,
                nickname TEXT NOT NULL DEFAULT '热心朋友',
                total_amount_fen INTEGER NOT NULL DEFAULT 0,
                is_lifetime INTEGER NOT NULL DEFAULT 0,
                expires_at INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL
            );
            """
        )
        # Safe migration for existing v0.5.0 databases missing amount_fen
        cols = {r["name"] for r in conn.execute("PRAGMA table_info(license_codes)").fetchall()}
        if "amount_fen" not in cols:
            conn.execute("ALTER TABLE license_codes ADD COLUMN amount_fen INTEGER NOT NULL DEFAULT 100")


@contextmanager
def get_db() -> Iterator[sqlite3.Connection]:
    conn = sqlite3.connect(DB_PATH)
    conn.row_factory = sqlite3.Row
    try:
        yield conn
        conn.commit()
    finally:
        conn.close()


def generate_code_str() -> str:
    alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    parts = ["".join(secrets.choice(alphabet) for _ in range(4)) for _ in range(3)]
    return f"CSR-{parts[0]}-{parts[1]}-{parts[2]}"


def create_license_record(
    conn: sqlite3.Connection,
    tier: str,
    source: str,
    amount_fen: int | None = None,
    order_no: str | None = None,
    max_devices: int = MAX_DEVICES_PER_CODE,
) -> str:
    tier_u = tier.upper()
    if tier_u not in TIER_DEFAULTS:
        raise ValueError(f"Unsupported tier: {tier}")
    if order_no:
        existing = conn.execute(
            "SELECT code FROM license_codes WHERE order_no = ?", (order_no,)
        ).fetchone()
        if existing:
            return str(existing["code"])

    default_days, default_fen = TIER_DEFAULTS[tier_u]
    final_fen = int(amount_fen) if (amount_fen is not None and amount_fen > 0) else default_fen
    if final_fen >= LIFETIME_THRESHOLD_FEN:
        duration_days = 0
    elif final_fen >= 300:
        duration_days = 365
    elif final_fen >= 100:
        duration_days = 90
    else:
        duration_days = max(default_days, 30)

    now = int(time.time())
    for _ in range(10):
        code = generate_code_str()
        try:
            conn.execute(
                """
                INSERT INTO license_codes (code, tier, duration_days, amount_fen, max_devices, source, order_no, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (code, tier_u, duration_days, final_fen, max_devices, source, order_no, now),
            )
            return code
        except sqlite3.IntegrityError:
            continue
    raise RuntimeError("Failed to generate unique license code")


def query_leaderboard(conn: sqlite3.Connection, limit: int = 20) -> dict[str, Any]:
    total_row = conn.execute(
        "SELECT COUNT(*) AS cnt FROM supporters WHERE total_amount_fen > 0"
    ).fetchone()
    total_supporters = int(total_row["cnt"]) if total_row else 0

    rows = conn.execute(
        """
        SELECT nickname, total_amount_fen, updated_at
        FROM supporters
        WHERE total_amount_fen > 0
        ORDER BY total_amount_fen DESC, updated_at ASC
        LIMIT ?
        """,
        (limit,),
    ).fetchall()

    board = []
    for idx, r in enumerate(rows, start=1):
        fen = int(r["total_amount_fen"])
        lvl = compute_celebration_level(fen)
        board.append(
            {
                "rank": idx,
                "nickname": r["nickname"] or "热心朋友",
                "total_amount_yuan": round(fen / 100.0, 2),
                "total_amount_fen": fen,
                "level": lvl,
                "level_title": level_title(lvl),
            }
        )
    return {"total_supporters": total_supporters, "leaderboard": board}


@app.on_event("startup")
def on_startup() -> None:
    init_db()
    get_private_key()


# ---------------------------------------------------------------------------
# API Schemas
# ---------------------------------------------------------------------------
class ActivateRequest(BaseModel):
    code: str = Field(..., min_length=6, max_length=64)
    device_hash: str = Field(..., min_length=8, max_length=128)
    nickname: str | None = Field(default=None, max_length=24)


class NicknameRequest(BaseModel):
    device_hash: str = Field(..., min_length=8, max_length=128)
    nickname: str = Field(..., min_length=1, max_length=24)


class GenerateCodesRequest(BaseModel):
    tier: str = Field(..., pattern="^(CANDY|QUARTERLY|BREAD|YEARLY|COFFEE|LIFETIME|REDPACKET)$")
    amount_fen: int | None = Field(default=None, ge=1, le=10000000)
    count: int = Field(default=1, ge=1, le=100)
    max_devices: int = Field(default=MAX_DEVICES_PER_CODE, ge=1, le=10)


# ---------------------------------------------------------------------------
# Public Endpoints
# ---------------------------------------------------------------------------
@app.get("/api/health")
def health() -> dict[str, Any]:
    return {"status": "ok", "version": "0.6.0", "public_key_spki_b64": get_public_key_spki_b64()}


@app.get("/api/sponsor/config")
def get_sponsor_config() -> dict[str, Any]:
    enabled = os.getenv("SPONSOR_ENABLED", "true").lower() in ("1", "true", "yes")
    with get_db() as conn:
        lb = query_leaderboard(conn, limit=3)

    return {
        "enabled": enabled,
        "monthly_cap": int(os.getenv("SPONSOR_MONTHLY_CAP", "4")),
        "countdown_sec": int(os.getenv("SPONSOR_COUNTDOWN_SEC", "5")),
        "title": os.getenv("SPONSOR_TITLE", "感谢使用通话录屏助手"),
        "body": os.getenv(
            "SPONSOR_BODY",
            "本软件核心功能全部免费且开源，无第三方广告 SDK、不上传任何隐私数据。\n\n"
            "每月最多展示 4 次赞助提示页，看满 4 次本月不再打扰；点击本卡片可前往赞助免打扰（糖 ¥1 / 面包 ¥3 / 咖啡 ¥10 累计满 ¥10 永久免打扰）。",
        ).replace("\\n", "\n"),
        "image_url": os.getenv("SPONSOR_IMAGE_URL", ""),
        "action_text": os.getenv("SPONSOR_ACTION_TEXT", "请作者吃颗糖 / 喝杯咖啡（¥1 起）"),
        "action_url": os.getenv("SPONSOR_ACTION_URL", os.getenv("AFDIAN_SPONSOR_URL", "https://afdian.com/")),
        "afdian_url": os.getenv("AFDIAN_SPONSOR_URL", "https://afdian.com/"),
        "total_supporters": lb["total_supporters"],
        "top_sponsors": lb["leaderboard"],
    }


@app.get("/api/sponsor/leaderboard")
def get_leaderboard(limit: int = Query(default=20, ge=1, le=100)) -> dict[str, Any]:
    with get_db() as conn:
        return query_leaderboard(conn, limit=limit)


@app.get("/api/sponsor/history")
def get_sponsor_history(device_hash: str = Query(..., min_length=8, max_length=128)) -> dict[str, Any]:
    dh = device_hash.strip().lower()
    with get_db() as conn:
        sup = conn.execute(
            "SELECT nickname, total_amount_fen, is_lifetime, expires_at FROM supporters WHERE device_hash = ?",
            (dh,),
        ).fetchone()
        rows = conn.execute(
            """
            SELECT b.code, b.bound_at, c.tier, c.amount_fen, c.source
            FROM device_bindings b
            JOIN license_codes c ON b.code = c.code
            WHERE b.device_hash = ?
            ORDER BY b.bound_at ASC
            """,
            (dh,),
        ).fetchall()

        records = []
        running_fen = 0
        for r in rows:
            fen = int(r["amount_fen"])
            running_fen += fen
            code_str = str(r["code"])
            masked = f"{code_str[:4]}****{code_str[-4:]}" if len(code_str) >= 8 else code_str
            records.append(
                {
                    "timestamp_sec": int(r["bound_at"]),
                    "masked_code": masked,
                    "tier": str(r["tier"]),
                    "amount_fen": fen,
                    "cumulative_after_fen": running_fen,
                    "source": str(r["source"]),
                }
            )

        total_fen = int(sup["total_amount_fen"]) if sup else running_fen
        celeb_lvl = compute_celebration_level(total_fen)
        return {
            "total_amount_fen": total_fen,
            "celebration_level": celeb_lvl,
            "level_title": level_title(celeb_lvl),
            "nickname": sup["nickname"] if sup else "热心朋友",
            "records": list(reversed(records)),
        }


@app.post("/api/sponsor/nickname")
def update_nickname(req: NicknameRequest) -> dict[str, Any]:
    device_hash = req.device_hash.strip().lower()
    clean_nick = req.nickname.strip()[:20] or "热心朋友"
    now = int(time.time())
    with get_db() as conn:
        row = conn.execute(
            "SELECT total_amount_fen FROM supporters WHERE device_hash = ?", (device_hash,)
        ).fetchone()
        if not row or int(row["total_amount_fen"]) <= 0:
            raise HTTPException(status_code=404, detail="请先激活至少一条赞助码后再设置上榜昵称")
        conn.execute(
            "UPDATE supporters SET nickname = ?, updated_at = ? WHERE device_hash = ?",
            (clean_nick, now, device_hash),
        )
    return {"ok": True, "nickname": clean_nick}


@app.post("/api/license/activate")
def activate_license(req: ActivateRequest) -> dict[str, Any]:
    code = req.code.strip().upper()
    device_hash = req.device_hash.strip().lower()
    clean_nick = (req.nickname or "").strip()[:20]
    now = int(time.time())

    with get_db() as conn:
        row = conn.execute("SELECT * FROM license_codes WHERE code = ?", (code,)).fetchone()
        if not row:
            raise HTTPException(status_code=404, detail="激活码不存在，请检查是否输入有误")
        if row["revoked"]:
            raise HTTPException(status_code=403, detail="该激活码已被停用")

        code_expires = row["expires_at"]
        if code_expires is not None and code_expires > 0 and now > code_expires:
            raise HTTPException(status_code=403, detail="该激活码已过期，欢迎继续支持续期")

        bindings = conn.execute(
            "SELECT device_hash FROM device_bindings WHERE code = ?", (code,)
        ).fetchall()
        bound_hashes = {b["device_hash"] for b in bindings}

        newly_bound_for_device = device_hash not in bound_hashes
        if newly_bound_for_device:
            if len(bound_hashes) >= int(row["max_devices"]):
                raise HTTPException(
                    status_code=403,
                    detail=f"该激活码已达到最大绑定设备数（{row['max_devices']} 台）",
                )
            conn.execute(
                "INSERT INTO device_bindings (code, device_hash, bound_at, last_seen_at) VALUES (?, ?, ?, ?)",
                (code, device_hash, now, now),
            )
        else:
            conn.execute(
                "UPDATE device_bindings SET last_seen_at = ? WHERE code = ? AND device_hash = ?",
                (now, code, device_hash),
            )

        if row["first_activated_at"] is None:
            d_days = int(row["duration_days"])
            code_exp = 0 if d_days == 0 else now + d_days * 86400
            conn.execute(
                "UPDATE license_codes SET first_activated_at = ?, expires_at = ? WHERE code = ?",
                (now, code_exp, code),
            )

        # Upsert cumulative supporter record for this anonymous device
        sup = conn.execute(
            "SELECT * FROM supporters WHERE device_hash = ?", (device_hash,)
        ).fetchone()
        prev_fen = int(sup["total_amount_fen"]) if sup else 0
        prev_lifetime = int(sup["is_lifetime"]) if sup else 0
        prev_exp = int(sup["expires_at"]) if sup else 0
        prev_nick = sup["nickname"] if sup else "热心朋友"

        added_fen = int(row["amount_fen"]) if newly_bound_for_device else 0
        new_total_fen = prev_fen + added_fen
        final_nick = clean_nick if clean_nick else prev_nick

        # Cumulative >= ¥10 automatically upgrades to Lifetime!
        if prev_lifetime == 1 or new_total_fen >= LIFETIME_THRESHOLD_FEN or int(row["duration_days"]) == 0:
            new_is_lifetime = 1
            new_expires_at = 0
            final_tier = "LIFETIME"
        else:
            new_is_lifetime = 0
            add_sec = int(row["duration_days"]) * 86400 if newly_bound_for_device else 0
            base = max(now, prev_exp)
            new_expires_at = base + add_sec
            final_tier = "YEARLY" if int(row["duration_days"]) >= 365 else "QUARTERLY"

        conn.execute(
            """
            INSERT INTO supporters (device_hash, nickname, total_amount_fen, is_lifetime, expires_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT(device_hash) DO UPDATE SET
                nickname = excluded.nickname,
                total_amount_fen = excluded.total_amount_fen,
                is_lifetime = excluded.is_lifetime,
                expires_at = excluded.expires_at,
                updated_at = excluded.updated_at
            """,
            (device_hash, final_nick, new_total_fen, new_is_lifetime, new_expires_at, now),
        )

        celeb_level = compute_celebration_level(new_total_fen)
        payload = {
            "code": code,
            "device": device_hash,
            "tier": final_tier,
            "totalAmountFen": new_total_fen,
            "celebrationLevel": celeb_level,
            "nickname": final_nick,
            "expiresAt": int(new_expires_at),
            "issuedAt": now,
        }
        token = sign_license_token(payload)
        return {
            "ok": True,
            "tier": final_tier,
            "added_amount_fen": added_fen,
            "total_amount_fen": new_total_fen,
            "celebration_level": celeb_level,
            "level_title": level_title(celeb_level),
            "expires_at": int(new_expires_at),
            "nickname": final_nick,
            "token": token,
        }


# ---------------------------------------------------------------------------
# Afdian (爱发电) Webhook Receiver
# ---------------------------------------------------------------------------
@app.post("/api/webhook/afdian")
async def afdian_webhook(request: Request) -> dict[str, Any]:
    body = await request.json()
    data = body.get("data") or {}
    order = data.get("order") or {}

    order_no = str(order.get("out_trade_no") or "").strip()
    status = int(order.get("status") or 0)
    total_amount = float(order.get("total_amount") or 0.0)
    amount_fen = int(round(total_amount * 100))

    if not order_no or status != 2 or amount_fen < 100:
        return {"ec": 200, "em": ""}

    if amount_fen >= 1000:
        tier = "COFFEE" if amount_fen == 1000 else "REDPACKET"
    elif amount_fen >= 300:
        tier = "BREAD"
    else:
        tier = "CANDY"

    with get_db() as conn:
        code = create_license_record(
            conn,
            tier=tier,
            source="afdian",
            amount_fen=amount_fen,
            order_no=order_no,
        )

    return {"ec": 200, "em": "", "issued_code": code, "tier": tier, "amount_fen": amount_fen}


# ---------------------------------------------------------------------------
# Admin Code Generator
# ---------------------------------------------------------------------------
@app.post("/api/admin/codes/generate")
def admin_generate_codes(
    req: GenerateCodesRequest,
    x_admin_token: str | None = Header(default=None),
) -> dict[str, Any]:
    if not ADMIN_TOKEN or not x_admin_token or not secrets.compare_digest(x_admin_token, ADMIN_TOKEN):
        raise HTTPException(status_code=401, detail="Invalid or unconfigured ADMIN_TOKEN")

    codes: list[str] = []
    with get_db() as conn:
        for _ in range(req.count):
            codes.append(
                create_license_record(
                    conn,
                    tier=req.tier,
                    source="admin",
                    amount_fen=req.amount_fen,
                    max_devices=req.max_devices,
                )
            )
    return {"ok": True, "tier": req.tier, "codes": codes}
