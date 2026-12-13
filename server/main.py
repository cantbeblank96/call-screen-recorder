"""
CallScreenRecorder Lightweight Sponsor & License Backend
- Zero external database dependencies (built-in SQLite)
- Zero SMS / account system (anonymous device hash + ECDSA P-256 offline-verifiable token)
- Native Afdian (爱发电) Webhook handler for automatic tier assignment & code issuance
"""

from __future__ import annotations

import base64
import hashlib
import json
import os
import secrets
import sqlite3
import time
from contextlib import contextmanager
from pathlib import Path
from typing import Any, Iterator

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from fastapi import FastAPI, Header, HTTPException, Request
from pydantic import BaseModel, Field

# ---------------------------------------------------------------------------
# Configuration
# ---------------------------------------------------------------------------
DB_PATH = os.getenv("DB_PATH", "./data/sponsor.db")
PRIVATE_KEY_PATH = os.getenv("PRIVATE_KEY_PATH", "./keys/ecdsa_private.pem")
ADMIN_TOKEN = os.getenv("ADMIN_TOKEN", "")
MAX_DEVICES_PER_CODE = int(os.getenv("MAX_DEVICES_PER_CODE", "3"))

TIER_DURATIONS_DAYS = {
    "QUARTERLY": 90,   # ¥1 / 3 months
    "YEARLY": 365,     # ¥3 / 1 year
    "LIFETIME": 0,     # ¥10 / lifetime (0 = never expires)
}

app = FastAPI(title="CallScreenRecorder Sponsor API", version="0.5.0")


# ---------------------------------------------------------------------------
# Crypto Helpers (ECDSA P-256 / SHA256withECDSA — natively supported on Android 10+)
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
        # Auto-generate on first run for effortless local deployment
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
            """
        )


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
    order_no: str | None = None,
    max_devices: int = MAX_DEVICES_PER_CODE,
) -> str:
    if tier not in TIER_DURATIONS_DAYS:
        raise ValueError(f"Unsupported tier: {tier}")
    if order_no:
        existing = conn.execute(
            "SELECT code FROM license_codes WHERE order_no = ?", (order_no,)
        ).fetchone()
        if existing:
            return str(existing["code"])

    now = int(time.time())
    duration_days = TIER_DURATIONS_DAYS[tier]
    for _ in range(10):
        code = generate_code_str()
        try:
            conn.execute(
                """
                INSERT INTO license_codes (code, tier, duration_days, max_devices, source, order_no, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                (code, tier, duration_days, max_devices, source, order_no, now),
            )
            return code
        except sqlite3.IntegrityError:
            continue
    raise RuntimeError("Failed to generate unique license code")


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


class GenerateCodesRequest(BaseModel):
    tier: str = Field(..., pattern="^(QUARTERLY|YEARLY|LIFETIME)$")
    count: int = Field(default=1, ge=1, le=100)
    max_devices: int = Field(default=MAX_DEVICES_PER_CODE, ge=1, le=10)


# ---------------------------------------------------------------------------
# Public Endpoints
# ---------------------------------------------------------------------------
@app.get("/api/health")
def health() -> dict[str, Any]:
    return {"status": "ok", "version": "0.5.0", "public_key_spki_b64": get_public_key_spki_b64()}


@app.get("/api/sponsor/config")
def get_sponsor_config() -> dict[str, Any]:
    enabled = os.getenv("SPONSOR_ENABLED", "true").lower() in ("1", "true", "yes")
    return {
        "enabled": enabled,
        "monthly_cap": int(os.getenv("SPONSOR_MONTHLY_CAP", "4")),
        "countdown_sec": int(os.getenv("SPONSOR_COUNTDOWN_SEC", "5")),
        "title": os.getenv("SPONSOR_TITLE", "感谢使用通话录屏助手"),
        "body": os.getenv(
            "SPONSOR_BODY",
            "本软件核心功能全部免费且开源，无第三方广告 SDK、不上传任何隐私数据。\n\n"
            "每月最多展示 4 次赞助提示页，看满 4 次本月不再打扰；也可以通过爱发电小额打赏免去展示（¥1/3个月 · ¥3/1年 · ¥10/永久）。",
        ).replace("\\n", "\n"),
        "image_url": os.getenv("SPONSOR_IMAGE_URL", ""),
        "action_text": os.getenv("SPONSOR_ACTION_TEXT", "前往爱发电支持作者（¥1 起免打扰）"),
        "action_url": os.getenv("SPONSOR_ACTION_URL", os.getenv("AFDIAN_SPONSOR_URL", "https://afdian.com/")),
        "afdian_url": os.getenv("AFDIAN_SPONSOR_URL", "https://afdian.com/"),
    }


@app.post("/api/license/activate")
def activate_license(req: ActivateRequest) -> dict[str, Any]:
    code = req.code.strip().upper()
    device_hash = req.device_hash.strip().lower()
    now = int(time.time())

    with get_db() as conn:
        row = conn.execute("SELECT * FROM license_codes WHERE code = ?", (code,)).fetchone()
        if not row:
            raise HTTPException(status_code=404, detail="激活码不存在，请检查是否输入有误")
        if row["revoked"]:
            raise HTTPException(status_code=403, detail="该激活码已被停用")

        # Check expiration if already activated
        expires_at = row["expires_at"]
        if expires_at is not None and expires_at > 0 and now > expires_at:
            raise HTTPException(status_code=403, detail="该激活码已过期，欢迎继续支持续期")

        # Check existing device bindings
        bindings = conn.execute(
            "SELECT device_hash FROM device_bindings WHERE code = ?", (code,)
        ).fetchall()
        bound_hashes = {b["device_hash"] for b in bindings}

        if device_hash not in bound_hashes:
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

        # Compute expiration on first activation
        if row["first_activated_at"] is None:
            duration_days = int(row["duration_days"])
            expires_at = 0 if duration_days == 0 else now + duration_days * 86400
            conn.execute(
                "UPDATE license_codes SET first_activated_at = ?, expires_at = ? WHERE code = ?",
                (now, expires_at, code),
            )

        payload = {
            "code": code,
            "device": device_hash,
            "tier": row["tier"],
            "expiresAt": int(expires_at or 0),
            "issuedAt": now,
        }
        token = sign_license_token(payload)
        return {
            "ok": True,
            "tier": row["tier"],
            "expires_at": int(expires_at or 0),
            "token": token,
        }


# ---------------------------------------------------------------------------
# Afdian (爱发电) Webhook Receiver
# Docs: https://afdian.com/p/9c65d9cc617011ed81c352540025c377
# ---------------------------------------------------------------------------
@app.post("/api/webhook/afdian")
async def afdian_webhook(request: Request) -> dict[str, Any]:
    body = await request.json()
    data = body.get("data") or {}
    order = data.get("order") or {}

    order_no = str(order.get("out_trade_no") or "").strip()
    status = int(order.get("status") or 0)
    total_amount = float(order.get("total_amount") or 0.0)

    if not order_no or status != 2:
        # Acknowledge non-paid events gracefully as required by Afdian
        return {"ec": 200, "em": ""}

    # Map sponsorship amount to tier: >=¥10 LIFETIME, >=¥3 YEARLY, >=¥1 QUARTERLY
    if total_amount >= 9.9:
        tier = "LIFETIME"
    elif total_amount >= 2.9:
        tier = "YEARLY"
    elif total_amount >= 0.99:
        tier = "QUARTERLY"
    else:
        return {"ec": 200, "em": ""}

    with get_db() as conn:
        code = create_license_record(conn, tier=tier, source="afdian", order_no=order_no)

    # Afdian requires {"ec": 200, "em": ""} for successful delivery acknowledgement
    return {"ec": 200, "em": "", "issued_code": code, "tier": tier}


# ---------------------------------------------------------------------------
# Admin Code Generator (protected by ADMIN_TOKEN)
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
                    max_devices=req.max_devices,
                )
            )
    return {"ok": True, "tier": req.tier, "codes": codes}
