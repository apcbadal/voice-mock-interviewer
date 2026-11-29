"""Minimal Piper TTS HTTP server (stdlib only).

POST /synthesize  {"text": "..."}  ->  audio/wav
GET  /health                       ->  ok
"""
import io
import json
import os
import wave
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from piper import PiperVoice

MODEL = os.environ.get("PIPER_MODEL", "/voices/voice.onnx")
PORT = int(os.environ.get("PORT", "5000"))
MAX_CHARS = 2000

voice = PiperVoice.load(MODEL)


def synthesize(text: str) -> bytes:
    buf = io.BytesIO()
    with wave.open(buf, "wb") as wav:
        if hasattr(voice, "synthesize_wav"):  # piper-tts >= 1.3
            voice.synthesize_wav(text, wav)
        else:  # older piper-tts
            voice.synthesize(text, wav)
    return buf.getvalue()


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path == "/health":
            self._send(200, b"ok", "text/plain")
        else:
            self._send(404, b"not found", "text/plain")

    def do_POST(self):
        if self.path != "/synthesize":
            self._send(404, b"not found", "text/plain")
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            payload = json.loads(self.rfile.read(length) or b"{}")
            text = str(payload.get("text", "")).strip()[:MAX_CHARS]
            if not text:
                self._send(400, b"text is required", "text/plain")
                return
            self._send(200, synthesize(text), "audio/wav")
        except Exception as exc:  # keep the server alive on bad input
            self._send(500, str(exc).encode(), "text/plain")

    def _send(self, status, body, content_type):
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, fmt, *args):
        pass


if __name__ == "__main__":
    print(f"Piper TTS listening on :{PORT} with {MODEL}", flush=True)
    ThreadingHTTPServer(("0.0.0.0", PORT), Handler).serve_forever()
