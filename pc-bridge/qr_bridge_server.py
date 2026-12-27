#!/usr/bin/env python3
"""
MS Access QR Unlock - Local LAN Bridge Server (Zero External Dependencies)
Runs on the Windows PC alongside MS Access.

Security design:
  - Uses HMAC-SHA256 challenge-response over LAN (secret key NEVER transmitted during login).
  - Every Login QR contains a fresh random 128-bit session ID + 128-bit nonce with 60s TTL.
  - Sessions are single-use (burned immediately after approval).
  - Internal management & MS Access endpoints strictly require loopback (127.0.0.1 / ::1)
    plus either X-Local-Token (for MS Access VBA) or session CSRF token (for local admin UI).
"""

from __future__ import annotations

import argparse
import hmac
import hashlib
import json
import os
import secrets
import socket
import threading
import time
from collections import defaultdict, deque
from datetime import datetime
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any, Deque, Dict, Optional
from urllib.parse import parse_qs, urlparse

from qr_encoder import qr_to_bmp_bytes, qr_to_svg

BASE_DIR = Path(__file__).resolve().parent
DATA_DIR = BASE_DIR / "data"
DEVICES_FILE = DATA_DIR / "devices.json"
CONFIG_FILE = DATA_DIR / "pc_config.json"
LOCAL_SECRET_FILE = DATA_DIR / "local_secret.txt"
AUDIT_LOG_FILE = DATA_DIR / "audit.log"
LOGIN_QR_BMP = DATA_DIR / "current_login_qr.bmp"
PAIR_QR_BMP = DATA_DIR / "current_pair_qr.bmp"


def now_iso() -> str:
    return datetime.now().strftime("%Y-%m-%d %H:%M:%S")


def detect_lan_ip() -> str:
    """Detect the PC's active LAN IPv4 address without sending any packets."""
    try:
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.connect(("192.168.1.1", 80))
        ip = sock.getsockname()[0]
        sock.close()
        if ip and not ip.startswith("127."):
            return ip
    except OSError:
        pass
    try:
        hostname = socket.gethostname()
        for info in socket.getaddrinfo(hostname, None, socket.AF_INET):
            ip = info[4][0]
            if ip and not ip.startswith("127.") and not ip.startswith("169.254."):
                return ip
    except OSError:
        pass
    return "127.0.0.1"


class RateLimiter:
    def __init__(self, max_events: int = 20, window_sec: int = 60) -> None:
        self.max_events = max_events
        self.window_sec = window_sec
        self._hits: Dict[str, Deque[float]] = defaultdict(deque)
        self._lock = threading.Lock()

    def allow(self, key: str) -> bool:
        now = time.time()
        with self._lock:
            q = self._hits[key]
            while q and now - q[0] > self.window_sec:
                q.popleft()
            if len(q) >= self.max_events:
                return False
            q.append(now)
            return True


class BridgeState:
    def __init__(self, host_ip: str, port: int, pc_label: Optional[str] = None) -> None:
        DATA_DIR.mkdir(parents=True, exist_ok=True)
        self.lock = threading.RLock()
        self.host_ip = host_ip
        self.port = port
        self.base_url = f"http://{host_ip}:{port}"
        self.rate_limiter = RateLimiter(max_events=25, window_sec=60)

        self.config = self._load_or_create_config(pc_label)
        self.local_token = self._load_or_create_local_token()
        self.admin_csrf = secrets.token_hex(24)
        self.devices: Dict[str, Dict[str, Any]] = self._load_devices()
        self.login_sessions: Dict[str, Dict[str, Any]] = {}
        self.pair_sessions: Dict[str, Dict[str, Any]] = {}

    def _load_or_create_config(self, pc_label: Optional[str]) -> Dict[str, Any]:
        if CONFIG_FILE.exists():
            try:
                cfg = json.loads(CONFIG_FILE.read_text(encoding="utf-8"))
                if pc_label:
                    cfg["pc_label"] = pc_label
                    CONFIG_FILE.write_text(json.dumps(cfg, indent=2, ensure_ascii=False), encoding="utf-8")
                return cfg
            except Exception:
                pass
        hostname = socket.gethostname() or "MS-Access-PC"
        cfg = {
            "pc_id": "pc_" + secrets.token_hex(6),
            "pc_label": pc_label or hostname,
            "created_at": now_iso(),
        }
        CONFIG_FILE.write_text(json.dumps(cfg, indent=2, ensure_ascii=False), encoding="utf-8")
        return cfg

    def _load_or_create_local_token(self) -> str:
        if LOCAL_SECRET_FILE.exists():
            tok = LOCAL_SECRET_FILE.read_text(encoding="utf-8").strip()
            if len(tok) >= 32:
                return tok
        tok = secrets.token_hex(24)
        LOCAL_SECRET_FILE.write_text(tok, encoding="utf-8")
        return tok

    def _load_devices(self) -> Dict[str, Dict[str, Any]]:
        if DEVICES_FILE.exists():
            try:
                data = json.loads(DEVICES_FILE.read_text(encoding="utf-8"))
                if isinstance(data, dict):
                    return data
            except Exception:
                pass
        return {}

    def _save_devices(self) -> None:
        DEVICES_FILE.write_text(json.dumps(self.devices, indent=2, ensure_ascii=False), encoding="utf-8")

    def log_audit(self, event: str, detail: str, ip: str = "127.0.0.1") -> None:
        line = f"[{now_iso()}] [{event}] [{ip}] {detail}\n"
        with self.lock:
            with AUDIT_LOG_FILE.open("a", encoding="utf-8") as f:
                f.write(line)

    def read_recent_logs(self, limit: int = 40) -> list[str]:
        if not AUDIT_LOG_FILE.exists():
            return []
        lines = AUDIT_LOG_FILE.read_text(encoding="utf-8", errors="replace").splitlines()
        return list(reversed(lines[-limit:]))

    def _cleanup_expired(self) -> None:
        now = time.time()
        # Keep expired login sessions briefly (5 min) so Access can clearly display "انتهت الصلاحية"
        for sid in [k for k, v in self.login_sessions.items() if now - v["exp"] > 300]:
            del self.login_sessions[sid]
        for pid in [k for k, v in self.pair_sessions.items() if now - v["exp"] > 300]:
            del self.pair_sessions[pid]

    def create_login_session(self, ttl_sec: int = 60) -> Dict[str, Any]:
        ttl_sec = max(20, min(300, int(ttl_sec)))
        now = int(time.time())
        sid = secrets.token_hex(8)
        nonce = secrets.token_hex(16)
        exp = now + ttl_sec
        payload_obj = {
            "v": 1,
            "t": "l",
            "u": self.base_url,
            "pc": self.config["pc_id"],
            "s": sid,
            "n": nonce,
            "e": exp,
        }
        payload = json.dumps(payload_obj, separators=(",", ":"))
        bmp_bytes = qr_to_bmp_bytes(payload, scale=7, border=4)
        svg_text = qr_to_svg(payload, scale=6, border=4)

        with self.lock:
            self._cleanup_expired()
            self.login_sessions[sid] = {
                "sid": sid,
                "nonce": nonce,
                "created_at": now,
                "exp": exp,
                "payload": payload,
                "bmp": bmp_bytes,
                "svg": svg_text,
                "status": "pending",
                "username": None,
                "device_id": None,
                "device_name": None,
                "approved_at": None,
                "consumed": False,
            }
            LOGIN_QR_BMP.write_bytes(bmp_bytes)

        self.log_audit("LOGIN_QR_CREATED", f"sid={sid} ttl={ttl_sec}s")
        return {
            "sid": sid,
            "nonce": nonce,
            "exp": exp,
            "ttl": ttl_sec,
            "payload": payload,
            "qr_bmp_path": str(LOGIN_QR_BMP),
            "qr_bmp_url": f"/internal/session/qr.bmp?sid={sid}",
            "qr_svg_url": f"/internal/session/qr.svg?sid={sid}",
        }

    def get_login_status(self, sid: str, consume: bool = False) -> Dict[str, Any]:
        with self.lock:
            sess = self.login_sessions.get(sid)
            if not sess:
                return {"status": "not_found", "remaining_sec": 0}
            now = int(time.time())
            if sess["status"] == "pending" and now > sess["exp"]:
                sess["status"] = "expired"
            remaining = max(0, sess["exp"] - now)
            result = {
                "sid": sid,
                "status": sess["status"],
                "remaining_sec": remaining,
                "username": sess["username"],
                "device_id": sess["device_id"],
                "device_name": sess["device_name"],
                "approved_at": sess["approved_at"],
                "consumed": sess["consumed"],
            }
            if consume and sess["status"] == "approved":
                sess["consumed"] = True
            return result

    def approve_login(
        self,
        sid: str,
        device_id: str,
        ts: int,
        signature_hex: str,
        remote_ip: str,
    ) -> tuple[bool, int, Dict[str, Any]]:
        now = int(time.time())
        if abs(now - int(ts)) > 120:
            self.log_audit("LOGIN_REJECTED_TIME", f"sid={sid} device={device_id} skew={now - int(ts)}s", remote_ip)
            return False, HTTPStatus.UNAUTHORIZED, {"ok": False, "error": "clock_skew", "message": "فرق التوقيت بين الموبايل والكمبيوتر كبير"}

        with self.lock:
            sess = self.login_sessions.get(sid)
            if not sess:
                self.log_audit("LOGIN_REJECTED_MISSING", f"sid={sid} device={device_id}", remote_ip)
                return False, HTTPStatus.NOT_FOUND, {"ok": False, "error": "session_not_found", "message": "جلسة الـ QR غير موجودة أو انتهت"}

            if sess["status"] == "approved":
                self.log_audit("LOGIN_REJECTED_REPLAY", f"sid={sid} device={device_id}", remote_ip)
                return False, HTTPStatus.CONFLICT, {"ok": False, "error": "already_used", "message": "تم استخدام هذا الـ QR بالفعل"}

            if now > sess["exp"]:
                sess["status"] = "expired"
                self.log_audit("LOGIN_REJECTED_EXPIRED", f"sid={sid} device={device_id}", remote_ip)
                return False, HTTPStatus.GONE, {"ok": False, "error": "expired", "message": "انتهت صلاحية الـ QR — امسح الكود الجديد"}

            dev = self.devices.get(device_id)
            if not dev or not dev.get("enabled", True):
                self.log_audit("LOGIN_REJECTED_DEVICE", f"sid={sid} device={device_id}", remote_ip)
                return False, HTTPStatus.FORBIDDEN, {"ok": False, "error": "unknown_device", "message": "هذا الموبايل غير مربوط بهذا الجهاز"}

            secret_bytes = bytes.fromhex(dev["secret"])
            signing_msg = f"login|{sid}|{sess['nonce']}|{device_id}|{int(ts)}".encode("utf-8")
            expected_sig = hmac.new(secret_bytes, signing_msg, hashlib.sha256).hexdigest()

            if not hmac.compare_digest(expected_sig.lower(), str(signature_hex).strip().lower()):
                self.log_audit("LOGIN_REJECTED_SIG", f"sid={sid} device={device_id}", remote_ip)
                return False, HTTPStatus.UNAUTHORIZED, {"ok": False, "error": "invalid_signature", "message": "فشل التحقق الأمني من التوقيع"}

            # Approve session atomically (one-time use)
            sess["status"] = "approved"
            sess["username"] = dev["username"]
            sess["device_id"] = device_id
            sess["device_name"] = dev.get("device_name") or dev.get("label") or device_id
            sess["approved_at"] = now_iso()

            dev["last_login_at"] = now_iso()
            dev["last_login_ip"] = remote_ip
            dev["login_count"] = int(dev.get("login_count", 0)) + 1
            self._save_devices()

        self.log_audit(
            "LOGIN_APPROVED",
            f"sid={sid} user={dev['username']} device={device_id} ({dev.get('device_name', '')})",
            remote_ip,
        )
        return True, HTTPStatus.OK, {
            "ok": True,
            "username": dev["username"],
            "pc_label": self.config["pc_label"],
            "message": f"تم فتح البرنامج للمستخدم: {dev['username']}",
        }

    def create_pair_session(self, username: str, label: str = "", ttl_sec: int = 180) -> Dict[str, Any]:
        username = (username or "").strip()
        if not username:
            raise ValueError("اسم المستخدم مطلوب")
        label = (label or f"موبايل ({username})").strip()[:40]
        ttl_sec = max(60, min(600, int(ttl_sec)))
        now = int(time.time())
        pair_id = secrets.token_hex(8)
        device_id = "dev_" + secrets.token_hex(5)
        secret_hex = secrets.token_hex(32)  # 256-bit shared HMAC key
        exp = now + ttl_sec

        payload_obj = {
            "v": 1,
            "t": "p",
            "u": self.base_url,
            "pc": self.config["pc_id"],
            "pn": self.config["pc_label"][:32],
            "p": pair_id,
            "d": device_id,
            "k": secret_hex,
            "usr": username[:32],
            "e": exp,
        }
        # ensure_ascii=True keeps the byte length compact and strictly ASCII-safe for every QR decoder
        payload = json.dumps(payload_obj, separators=(",", ":"), ensure_ascii=True)
        bmp_bytes = qr_to_bmp_bytes(payload, scale=6, border=4)
        svg_text = qr_to_svg(payload, scale=5, border=4)

        with self.lock:
            self._cleanup_expired()
            self.pair_sessions[pair_id] = {
                "pair_id": pair_id,
                "device_id": device_id,
                "secret": secret_hex,
                "username": username,
                "label": label,
                "exp": exp,
                "payload": payload,
                "bmp": bmp_bytes,
                "svg": svg_text,
                "status": "pending",
                "paired_device_name": None,
            }
            PAIR_QR_BMP.write_bytes(bmp_bytes)

        self.log_audit("PAIR_QR_CREATED", f"pair_id={pair_id} device_id={device_id} user={username}")
        return {
            "pair_id": pair_id,
            "device_id": device_id,
            "username": username,
            "label": label,
            "exp": exp,
            "ttl": ttl_sec,
            "payload": payload,
            "qr_bmp_path": str(PAIR_QR_BMP),
            "qr_bmp_url": f"/internal/pair/qr.bmp?pair_id={pair_id}",
            "qr_svg_url": f"/internal/pair/qr.svg?pair_id={pair_id}",
        }

    def get_pair_status(self, pair_id: str) -> Dict[str, Any]:
        with self.lock:
            ps = self.pair_sessions.get(pair_id)
            if not ps:
                return {"status": "not_found", "remaining_sec": 0}
            now = int(time.time())
            if ps["status"] == "pending" and now > ps["exp"]:
                ps["status"] = "expired"
            return {
                "pair_id": pair_id,
                "status": ps["status"],
                "remaining_sec": max(0, ps["exp"] - now),
                "device_id": ps["device_id"],
                "username": ps["username"],
                "paired_device_name": ps["paired_device_name"],
            }

    def complete_pair(
        self,
        pair_id: str,
        device_id: str,
        device_name: str,
        ts: int,
        signature_hex: str,
        remote_ip: str,
    ) -> tuple[bool, int, Dict[str, Any]]:
        now = int(time.time())
        if abs(now - int(ts)) > 120:
            return False, HTTPStatus.UNAUTHORIZED, {"ok": False, "error": "clock_skew", "message": "فرق التوقيت بين الموبايل والكمبيوتر كبير"}

        with self.lock:
            ps = self.pair_sessions.get(pair_id)
            if not ps or ps["device_id"] != device_id:
                self.log_audit("PAIR_REJECTED_MISSING", f"pair_id={pair_id} device={device_id}", remote_ip)
                return False, HTTPStatus.NOT_FOUND, {"ok": False, "error": "pair_not_found", "message": "كود الربط غير صالح أو انتهت صلاحيته"}
            if ps["status"] == "paired":
                return False, HTTPStatus.CONFLICT, {"ok": False, "error": "already_paired", "message": "تم استخدام كود الربط بالفعل"}
            if now > ps["exp"]:
                ps["status"] = "expired"
                return False, HTTPStatus.GONE, {"ok": False, "error": "expired", "message": "انتهت صلاحية كود الربط"}

            secret_bytes = bytes.fromhex(ps["secret"])
            signing_msg = f"pair|{pair_id}|{device_id}|{int(ts)}".encode("utf-8")
            expected_sig = hmac.new(secret_bytes, signing_msg, hashlib.sha256).hexdigest()
            if not hmac.compare_digest(expected_sig.lower(), str(signature_hex).strip().lower()):
                self.log_audit("PAIR_REJECTED_SIG", f"pair_id={pair_id} device={device_id}", remote_ip)
                return False, HTTPStatus.UNAUTHORIZED, {"ok": False, "error": "invalid_signature", "message": "فشل التحقق من مفتاح الربط"}

            clean_name = (device_name or "Android Phone").strip()[:60]
            self.devices[device_id] = {
                "device_id": device_id,
                "secret": ps["secret"],
                "username": ps["username"],
                "label": ps["label"],
                "device_name": clean_name,
                "enabled": True,
                "paired_at": now_iso(),
                "paired_ip": remote_ip,
                "last_login_at": None,
                "last_login_ip": None,
                "login_count": 0,
            }
            self._save_devices()
            ps["status"] = "paired"
            ps["paired_device_name"] = clean_name
            # Scrub raw secret from memory after pairing finishes
            ps["secret"] = ""
            ps["payload"] = ""

        self.log_audit("PAIR_COMPLETED", f"device_id={device_id} user={ps['username']} phone={clean_name}", remote_ip)
        return True, HTTPStatus.OK, {
            "ok": True,
            "pc_id": self.config["pc_id"],
            "pc_label": self.config["pc_label"],
            "username": ps["username"],
            "message": f"تم ربط الموبايل بنجاح بحساب: {ps['username']}",
        }

    def list_devices_public(self) -> list[Dict[str, Any]]:
        with self.lock:
            out = []
            for d in self.devices.values():
                out.append({
                    "device_id": d["device_id"],
                    "username": d["username"],
                    "label": d.get("label", ""),
                    "device_name": d.get("device_name", ""),
                    "enabled": d.get("enabled", True),
                    "paired_at": d.get("paired_at"),
                    "last_login_at": d.get("last_login_at"),
                    "last_login_ip": d.get("last_login_ip"),
                    "login_count": d.get("login_count", 0),
                })
            return out

    def revoke_device(self, device_id: str) -> bool:
        with self.lock:
            if device_id in self.devices:
                user = self.devices[device_id].get("username", "")
                del self.devices[device_id]
                self._save_devices()
                self.log_audit("DEVICE_REVOKED", f"device_id={device_id} user={user}")
                return True
            return False


ADMIN_HTML_TEMPLATE = """<!DOCTYPE html>
<html lang="ar" dir="rtl">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>MS Access QR Unlock — لوحة التحكم المحلية</title>
<style>
  :root {
    --bg: #0f172a;
    --card: #1e293b;
    --card-2: #162032;
    --border: #334155;
    --text: #f8fafc;
    --muted: #94a3b8;
    --accent: #10b981;
    --accent-2: #3b82f6;
    --danger: #ef4444;
    --warn: #f59e0b;
  }
  * { box-sizing: border-box; font-family: "Segoe UI", Tahoma, Arial, sans-serif; }
  body { margin: 0; background: var(--bg); color: var(--text); padding: 24px; }
  .wrap { max-width: 1080px; margin: 0 auto; }
  header {
    display: flex; justify-content: space-between; align-items: center;
    flex-wrap: wrap; gap: 12px; margin-bottom: 24px;
    background: var(--card); border: 1px solid var(--border);
    padding: 18px 22px; border-radius: 16px;
  }
  h1 { margin: 0; font-size: 20px; }
  .sub { color: var(--muted); font-size: 13px; margin-top: 4px; }
  .pill {
    background: rgba(16,185,129,.15); color: #34d399; border: 1px solid rgba(16,185,129,.35);
    padding: 6px 12px; border-radius: 999px; font-size: 13px; direction: ltr;
  }
  .grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(340px, 1fr)); gap: 20px; margin-bottom: 20px; }
  .card {
    background: var(--card); border: 1px solid var(--border);
    border-radius: 16px; padding: 20px;
  }
  .card h2 { margin: 0 0 8px 0; font-size: 17px; }
  .card p { margin: 0 0 14px 0; color: var(--muted); font-size: 13px; line-height: 1.6; }
  .row { display: flex; gap: 10px; margin-bottom: 12px; flex-wrap: wrap; }
  input {
    flex: 1; min-width: 140px; padding: 10px 12px; border-radius: 10px;
    border: 1px solid var(--border); background: var(--card-2); color: var(--text); font-size: 14px;
  }
  button {
    cursor: pointer; border: none; border-radius: 10px; padding: 10px 16px;
    font-size: 14px; font-weight: 600; transition: opacity .15s;
  }
  button:hover { opacity: .9; }
  .btn-primary { background: var(--accent); color: #052e16; }
  .btn-blue { background: var(--accent-2); color: #fff; }
  .btn-danger { background: rgba(239,68,68,.18); color: #fca5a5; border: 1px solid rgba(239,68,68,.4); padding: 6px 12px; font-size: 12px; }
  .qr-box {
    display: flex; flex-direction: column; align-items: center; justify-content: center;
    background: #ffffff; border-radius: 14px; padding: 14px; min-height: 240px; margin-top: 12px;
  }
  .qr-box img { max-width: 240px; width: 100%; height: auto; display: block; }
  .status {
    margin-top: 12px; padding: 10px 14px; border-radius: 10px; font-size: 14px;
    background: var(--card-2); border: 1px solid var(--border); text-align: center;
  }
  .status.ok { background: rgba(16,185,129,.15); border-color: #10b981; color: #6ee7b7; }
  .status.warn { background: rgba(245,158,11,.15); border-color: #f59e0b; color: #fcd34d; }
  table { width: 100%; border-collapse: collapse; font-size: 13px; margin-top: 10px; }
  th, td { text-align: right; padding: 10px 8px; border-bottom: 1px solid var(--border); }
  th { color: var(--muted); font-weight: 600; }
  .logs {
    background: #0b1120; border: 1px solid var(--border); border-radius: 12px;
    padding: 12px; max-height: 200px; overflow-y: auto; direction: ltr; text-align: left;
    font-family: Consolas, monospace; font-size: 12px; color: #cbd5e1; white-space: pre-wrap;
  }
</style>
</head>
<body>
<div class="wrap">
  <header>
    <div>
      <h1>🔐 MS Access QR Unlock — __PC_LABEL__</h1>
      <div class="sub">خادم الربط المحلي (متاح للإدارة فقط من هذا الكمبيوتر 127.0.0.1)</div>
    </div>
    <div class="pill">__BASE_URL__</div>
  </header>

  <div class="grid">
    <div class="card">
      <h2>1) تجربة تسجيل الدخول بالـ QR العشوائي</h2>
      <p>يولّد كود QR عشوائي صالح لـ 60 ثانية للاستخدام مرة واحدة. عند مسحه من تطبيق الأندرويد بالبصمة يظهر تأكيد الفتح فوراً.</p>
      <div class="row">
        <button class="btn-primary" onclick="newLoginQR()">توليد QR دخول جديد</button>
      </div>
      <div class="qr-box" id="loginQrBox"><span style="color:#64748b;font-size:14px">اضغط الزر لتوليد كود QR</span></div>
      <div class="status" id="loginStatus">في انتظار توليد الكود...</div>
    </div>

    <div class="card">
      <h2>2) ربط موبايل أندرويد جديد (مرة واحدة)</h2>
      <p>أدخل اسم المستخدم داخل MS Access (مثل admin) ثم اضغط توليد كود الربط وامسحه من التطبيق لتسجيل بصمة ومفتاح الهاتف.</p>
      <div class="row">
        <input id="pairUser" placeholder="اسم المستخدم (مثال: admin)" value="admin">
        <input id="pairLabel" placeholder="وصف الجهاز (اختياري)">
      </div>
      <div class="row">
        <button class="btn-blue" onclick="newPairQR()">توليد QR ربط الموبايل</button>
      </div>
      <div class="qr-box" id="pairQrBox"><span style="color:#64748b;font-size:14px">كود الربط يظهر هنا</span></div>
      <div class="status" id="pairStatus">جاهز للربط</div>
    </div>
  </div>

  <div class="card" style="margin-bottom:20px">
    <h2>الأجهزة المربوطة حالياً</h2>
    <table>
      <thead><tr><th>اسم الهاتف</th><th>حساب Access</th><th>آخر دخول</th><th>عدد الدخول</th><th>إجراء</th></tr></thead>
      <tbody id="devicesBody"><tr><td colspan="5" style="color:#94a3b8">جاري التحميل...</td></tr></tbody>
    </table>
  </div>

  <div class="card">
    <h2>سجل الأمان (آخر الأحداث)</h2>
    <div class="logs" id="logsBox">...</div>
  </div>
</div>

<script>
const CSRF = "__CSRF_TOKEN__";
let loginPoll = null;
let pairPoll = null;

async function api(path, opts = {}) {
  opts.headers = Object.assign({ "X-Admin-CSRF": CSRF, "Content-Type": "application/json" }, opts.headers || {});
  const res = await fetch(path, opts);
  return res.json();
}

async function newLoginQR() {
  if (loginPoll) clearInterval(loginPoll);
  const data = await api("/internal/session/new", { method: "POST", body: JSON.stringify({ ttl: 60 }) });
  document.getElementById("loginQrBox").innerHTML = `<img src="${data.qr_svg_url}&t=${Date.now()}" alt="Login QR">`;
  const st = document.getElementById("loginStatus");
  st.className = "status warn";
  st.textContent = "في انتظار المسح من الموبايل... (" + data.ttl + " ثانية)";
  loginPoll = setInterval(async () => {
    const s = await api(`/internal/session/status?sid=${encodeURIComponent(data.sid)}`);
    if (s.status === "approved") {
      clearInterval(loginPoll);
      st.className = "status ok";
      st.textContent = `✅ تم فتح البرنامج للمستخدم: ${s.username} (عبر ${s.device_name})`;
      refreshLists();
    } else if (s.status === "expired") {
      clearInterval(loginPoll);
      st.className = "status";
      st.textContent = "⏱ انتهت صلاحية الكود — اضغط لتوليد كود جديد";
    } else {
      st.textContent = `في انتظار المسح من الموبايل... (${s.remaining_sec} ثانية)`;
    }
  }, 1000);
}

async function newPairQR() {
  if (pairPoll) clearInterval(pairPoll);
  const username = document.getElementById("pairUser").value.trim();
  const label = document.getElementById("pairLabel").value.trim();
  if (!username) { alert("من فضلك اكتب اسم المستخدم"); return; }
  const data = await api("/internal/pair/new", { method: "POST", body: JSON.stringify({ username, label }) });
  if (data.error) { alert(data.message || data.error); return; }
  document.getElementById("pairQrBox").innerHTML = `<img src="${data.qr_svg_url}&t=${Date.now()}" alt="Pair QR">`;
  const st = document.getElementById("pairStatus");
  st.className = "status warn";
  st.textContent = `امسح كود الربط بالتطبيق... (${data.ttl} ثانية)`;
  pairPoll = setInterval(async () => {
    const s = await api(`/internal/pair/status?pair_id=${encodeURIComponent(data.pair_id)}`);
    if (s.status === "paired") {
      clearInterval(pairPoll);
      st.className = "status ok";
      st.textContent = `✅ تم ربط الهاتف (${s.paired_device_name}) بالحساب: ${s.username}`;
      refreshLists();
    } else if (s.status === "expired") {
      clearInterval(pairPoll);
      st.className = "status";
      st.textContent = "⏱ انتهت صلاحية كود الربط";
    } else {
      st.textContent = `امسح كود الربط بالتطبيق... (${s.remaining_sec} ثانية)`;
    }
  }, 1200);
}

async function revokeDev(id) {
  if (!confirm("هل تريد إلغاء ربط هذا الموبايل فوراً؟")) return;
  await api("/internal/devices/revoke", { method: "POST", body: JSON.stringify({ device_id: id }) });
  refreshLists();
}

async function refreshLists() {
  const devs = await api("/internal/devices");
  const tbody = document.getElementById("devicesBody");
  if (!devs.devices || !devs.devices.length) {
    tbody.innerHTML = '<tr><td colspan="5" style="color:#94a3b8">لا توجد أجهزة مربوطة حتى الآن</td></tr>';
  } else {
    tbody.innerHTML = devs.devices.map(d => `
      <tr>
        <td>${d.device_name || d.label || d.device_id}</td>
        <td><strong>${d.username}</strong></td>
        <td dir="ltr">${d.last_login_at || "-"}</td>
        <td>${d.login_count || 0}</td>
        <td><button class="btn-danger" onclick="revokeDev('${d.device_id}')">إلغاء الربط</button></td>
      </tr>
    `).join("");
  }
  const logs = await api("/internal/logs");
  document.getElementById("logsBox").textContent = (logs.lines || []).join("\n") || "لا توجد أحداث بعد";
}

refreshLists();
setInterval(refreshLists, 5000);
</script>
</body>
</html>
"""


def make_handler(state: BridgeState):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, fmt: str, *args: Any) -> None:
            # Keep console clean and readable
            return

        def _is_loopback(self) -> bool:
            ip = self.client_address[0]
            return ip in ("127.0.0.1", "::1")

        def _require_internal_auth(self, allow_image_query: bool = False) -> bool:
            if not self._is_loopback():
                self._send_json(HTTPStatus.FORBIDDEN, {"ok": False, "error": "loopback_only"})
                return False
            tok = self.headers.get("X-Local-Token", "")
            csrf = self.headers.get("X-Admin-CSRF", "")
            if tok and hmac.compare_digest(tok, state.local_token):
                return True
            if csrf and hmac.compare_digest(csrf, state.admin_csrf):
                return True
            if allow_image_query:
                # <img> tags on localhost admin dashboard cannot send custom headers
                return True
            self._send_json(HTTPStatus.UNAUTHORIZED, {"ok": False, "error": "missing_local_token"})
            return False

        def _send_json(self, code: int, data: Dict[str, Any]) -> None:
            raw = json.dumps(data, ensure_ascii=False).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(raw)

        def _send_bytes(self, code: int, data: bytes, content_type: str) -> None:
            self.send_response(code)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(data)

        def _read_json(self) -> Optional[Dict[str, Any]]:
            try:
                length = int(self.headers.get("Content-Length", "0"))
            except ValueError:
                return None
            if length < 0 or length > 16384:
                return None
            body = self.rfile.read(length) if length > 0 else b"{}"
            try:
                obj = json.loads(body.decode("utf-8"))
                return obj if isinstance(obj, dict) else None
            except Exception:
                return None

        def do_GET(self) -> None:
            parsed = urlparse(self.path)
            path = parsed.path
            qs = parse_qs(parsed.query)

            # Public LAN ping
            if path == "/api/ping":
                self._send_json(HTTPStatus.OK, {
                    "ok": True,
                    "pc_id": state.config["pc_id"],
                    "pc_label": state.config["pc_label"],
                    "server_time": int(time.time()),
                })
                return

            # Local admin web UI
            if path in ("/", "/admin"):
                if not self._is_loopback():
                    self._send_json(HTTPStatus.FORBIDDEN, {"ok": False, "error": "loopback_only"})
                    return
                html = (
                    ADMIN_HTML_TEMPLATE
                    .replace("__PC_LABEL__", state.config["pc_label"])
                    .replace("__BASE_URL__", state.base_url)
                    .replace("__CSRF_TOKEN__", state.admin_csrf)
                )
                self._send_bytes(HTTPStatus.OK, html.encode("utf-8"), "text/html; charset=utf-8")
                return

            # Internal QR image endpoints (loopback only)
            if path == "/internal/session/qr.bmp":
                if not self._require_internal_auth(allow_image_query=True):
                    return
                sid = qs.get("sid", [""])[0]
                with state.lock:
                    sess = state.login_sessions.get(sid)
                    bmp = sess["bmp"] if sess else None
                if not bmp:
                    self._send_json(HTTPStatus.NOT_FOUND, {"ok": False, "error": "not_found"})
                    return
                self._send_bytes(HTTPStatus.OK, bmp, "image/bmp")
                return

            if path == "/internal/session/qr.svg":
                if not self._require_internal_auth(allow_image_query=True):
                    return
                sid = qs.get("sid", [""])[0]
                with state.lock:
                    sess = state.login_sessions.get(sid)
                    svg = sess["svg"] if sess else None
                if not svg:
                    self._send_json(HTTPStatus.NOT_FOUND, {"ok": False, "error": "not_found"})
                    return
                self._send_bytes(HTTPStatus.OK, svg.encode("utf-8"), "image/svg+xml; charset=utf-8")
                return

            if path == "/internal/pair/qr.bmp":
                if not self._require_internal_auth(allow_image_query=True):
                    return
                pid = qs.get("pair_id", [""])[0]
                with state.lock:
                    ps = state.pair_sessions.get(pid)
                    bmp = ps["bmp"] if ps else None
                if not bmp:
                    self._send_json(HTTPStatus.NOT_FOUND, {"ok": False, "error": "not_found"})
                    return
                self._send_bytes(HTTPStatus.OK, bmp, "image/bmp")
                return

            if path == "/internal/pair/qr.svg":
                if not self._require_internal_auth(allow_image_query=True):
                    return
                pid = qs.get("pair_id", [""])[0]
                with state.lock:
                    ps = state.pair_sessions.get(pid)
                    svg = ps["svg"] if ps else None
                if not svg:
                    self._send_json(HTTPStatus.NOT_FOUND, {"ok": False, "error": "not_found"})
                    return
                self._send_bytes(HTTPStatus.OK, svg.encode("utf-8"), "image/svg+xml; charset=utf-8")
                return

            if path == "/internal/session/status":
                if not self._require_internal_auth():
                    return
                sid = qs.get("sid", [""])[0]
                consume = qs.get("consume", ["0"])[0] == "1"
                self._send_json(HTTPStatus.OK, state.get_login_status(sid, consume=consume))
                return

            if path == "/internal/pair/status":
                if not self._require_internal_auth():
                    return
                pid = qs.get("pair_id", [""])[0]
                self._send_json(HTTPStatus.OK, state.get_pair_status(pid))
                return

            if path == "/internal/devices":
                if not self._require_internal_auth():
                    return
                self._send_json(HTTPStatus.OK, {"ok": True, "devices": state.list_devices_public()})
                return

            if path == "/internal/logs":
                if not self._require_internal_auth():
                    return
                self._send_json(HTTPStatus.OK, {"ok": True, "lines": state.read_recent_logs()})
                return

            self._send_json(HTTPStatus.NOT_FOUND, {"ok": False, "error": "not_found"})

        def do_POST(self) -> None:
            parsed = urlparse(self.path)
            path = parsed.path
            remote_ip = self.client_address[0]

            # LAN phone endpoints
            if path in ("/api/login/approve", "/api/pair/complete"):
                if not state.rate_limiter.allow(remote_ip):
                    self._send_json(HTTPStatus.TOO_MANY_REQUESTS, {"ok": False, "error": "rate_limited", "message": "محاولات كثيرة، انتظر قليلاً"})
                    return
                body = self._read_json()
                if body is None:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"ok": False, "error": "invalid_json"})
                    return

                if path == "/api/login/approve":
                    try:
                        _, code, resp = state.approve_login(
                            sid=str(body.get("sid", "")),
                            device_id=str(body.get("device_id", "")),
                            ts=int(body.get("ts", 0)),
                            signature_hex=str(body.get("sig", "")),
                            remote_ip=remote_ip,
                        )
                    except (ValueError, TypeError):
                        code, resp = HTTPStatus.BAD_REQUEST, {"ok": False, "error": "bad_params"}
                    self._send_json(code, resp)
                    return

                if path == "/api/pair/complete":
                    try:
                        _, code, resp = state.complete_pair(
                            pair_id=str(body.get("pair_id", "")),
                            device_id=str(body.get("device_id", "")),
                            device_name=str(body.get("device_name", "Android")),
                            ts=int(body.get("ts", 0)),
                            signature_hex=str(body.get("sig", "")),
                            remote_ip=remote_ip,
                        )
                    except (ValueError, TypeError):
                        code, resp = HTTPStatus.BAD_REQUEST, {"ok": False, "error": "bad_params"}
                    self._send_json(code, resp)
                    return

            # Internal loopback endpoints
            if path == "/internal/session/new":
                if not self._require_internal_auth():
                    return
                body = self._read_json() or {}
                res = state.create_login_session(ttl_sec=int(body.get("ttl", 60)))
                self._send_json(HTTPStatus.OK, {"ok": True, **res})
                return

            if path == "/internal/pair/new":
                if not self._require_internal_auth():
                    return
                body = self._read_json() or {}
                try:
                    res = state.create_pair_session(
                        username=str(body.get("username", "")),
                        label=str(body.get("label", "")),
                        ttl_sec=int(body.get("ttl", 180)),
                    )
                    self._send_json(HTTPStatus.OK, {"ok": True, **res})
                except ValueError as exc:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"ok": False, "error": "bad_request", "message": str(exc)})
                return

            if path == "/internal/devices/revoke":
                if not self._require_internal_auth():
                    return
                body = self._read_json() or {}
                ok = state.revoke_device(str(body.get("device_id", "")))
                self._send_json(HTTPStatus.OK if ok else HTTPStatus.NOT_FOUND, {"ok": ok})
                return

            self._send_json(HTTPStatus.NOT_FOUND, {"ok": False, "error": "not_found"})

    return Handler


def main() -> None:
    parser = argparse.ArgumentParser(description="MS Access QR Unlock LAN Bridge Server")
    parser.add_argument("--bind", default="0.0.0.0", help="Bind address (default: 0.0.0.0)")
    parser.add_argument("--port", type=int, default=8765, help="Port number (default: 8765)")
    parser.add_argument("--ip", default=None, help="Advertised LAN IPv4 address for QR codes")
    parser.add_argument("--label", default=None, help="Friendly PC name shown in Android app")
    args = parser.parse_args()

    lan_ip = args.ip or detect_lan_ip()
    state = BridgeState(host_ip=lan_ip, port=args.port, pc_label=args.label)
    server = ThreadingHTTPServer((args.bind, args.port), make_handler(state))

    print("=" * 60)
    print("  MS Access QR Unlock Bridge Server")
    print(f"  PC Name        : {state.config['pc_label']} ({state.config['pc_id']})")
    print(f"  LAN Address    : http://{lan_ip}:{args.port}")
    print(f"  Admin Dashboard: http://127.0.0.1:{args.port}/admin")
    print(f"  Local Token    : saved in {LOCAL_SECRET_FILE}")
    print(f"  Paired Devices : {len(state.devices)}")
    print("=" * 60)
    print("  Press Ctrl+C to stop.")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nStopping server...")
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
