"""
/api/tts (v3.2): natural Persian/English speech with Microsoft Edge neural voices.

The Kaggle model proxy offers no text-to-speech model, so speech comes from
Edge's free neural voices (fa-IR-FaridNeural / fa-IR-DilaraNeural). Same
contract as before: POST {text, locale, voice} with "Authorization: Bearer
<device token>", returns audio bytes (MP3; Android's MediaPlayer sniffs it).
"""
import asyncio
import hmac
import json
import os
import re
from http.server import BaseHTTPRequestHandler

import edge_tts

MAX_CHARS = 800
VOICES = {
    "fa": {"male": "fa-IR-FaridNeural", "female": "fa-IR-DilaraNeural"},
    "en": {"male": "en-US-AndrewMultilingualNeural", "female": "en-US-AvaMultilingualNeural"},
}
FEMALE_HINTS = {"kore", "aoede", "leda", "zephyr", "achird", "female", "dilara", "ava"}


def _tokens():
    return [t.strip() for t in os.environ.get("JARVIS_DEVICE_TOKEN", "").split(",") if t.strip()]


def _authorized(header):
    m = re.match(r"^Bearer\s+(.+)$", (header or "").strip(), re.I)
    if not m:
        return False
    got = m.group(1).strip().encode()
    ok = False
    for t in _tokens():
        ok = hmac.compare_digest(got, t.encode()) or ok
    return ok


def _voice(locale, voice, text=""):
    lang = "en" if str(locale or "").lower().startswith("en") else "fa"
    if re.search(r"[\u0600-\u06FF]", text or ""):
        lang = "fa"
    gender = "female" if str(voice or "").strip().lower() in FEMALE_HINTS else "male"
    v = os.environ.get("EDGE_TTS_VOICE_" + lang.upper())
    return v or VOICES[lang][gender]


async def _synth(text, voice):
    comm = edge_tts.Communicate(text, voice)
    out = bytearray()
    async for ch in comm.stream():
        if ch["type"] == "audio":
            out.extend(ch["data"])
    return bytes(out)


class handler(BaseHTTPRequestHandler):
    def _json(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        self._json(405, {"error": "method_not_allowed"})

    def do_POST(self):
        if not _tokens():
            return self._json(500, {"error": "server_misconfigured", "message": "JARVIS_DEVICE_TOKEN is not set."})
        if not _authorized(self.headers.get("Authorization")):
            return self._json(401, {"error": "unauthorized"})
        try:
            n = int(self.headers.get("Content-Length") or 0)
            body = json.loads(self.rfile.read(min(n, 200_000)) or b"{}")
        except Exception:
            return self._json(400, {"error": "bad_json"})
        text = body.get("text").strip() if isinstance(body.get("text"), str) else ""
        if not text:
            return self._json(400, {"error": "missing_text"})
        if len(text) > MAX_CHARS:
            return self._json(413, {"error": "text_too_long", "max": MAX_CHARS})
        locale = body.get("locale") if isinstance(body.get("locale"), str) else "fa-IR"
        if re.search(r"[\u0600-\u06FF]", text):
            locale = "fa-IR"
        voice = _voice(locale, body.get("voice"), text)
        try:
            audio = asyncio.run(asyncio.wait_for(_synth(text, voice), timeout=25))
        except Exception as e:  # noqa: BLE001
            return self._json(502, {"error": "tts_failed", "message": "خطای صدای سرور", "detail": str(e)[:200]})
        if len(audio) < 100:
            return self._json(502, {"error": "tts_failed", "message": "صدای سرور خالی بود."})
        self.send_response(200)
        self.send_header("Content-Type", "audio/mpeg")
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-TTS-Voice", voice)
        self.send_header("Content-Length", str(len(audio)))
        self.end_headers()
        self.wfile.write(audio)
