#!/usr/bin/env python3
# Copyright (C) 2026 sh1vvy. Original Daylight implementation.
"""A Daylight add-on for trying the lossless path: it "has" every song, as a quiet 440 Hz tone
rendered to real FLAC at the song's length (16/44.1 for Lossless, 24/96 for Hi-Res).

    python3 addons/test-server/tone_addon.py        # needs ffmpeg
    adb reverse tcp:8787 tcp:8787
    Daylight → account → Sound → add http://127.0.0.1:8787
"""
import base64, json, os, re, subprocess, sys, tempfile, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = int(os.environ.get("PORT", "8787"))
CACHE = os.path.join(tempfile.gettempdir(), "daylight-tone-addon")
os.makedirs(CACHE, exist_ok=True)
FORMATS = {"cd": (16, 44100), "hi_res": (24, 96000), "max": (24, 96000)}
render_lock = threading.Lock()


def tone(seconds, depth, rate):
    path = os.path.join(CACHE, f"{seconds}-{depth}-{rate}.flac")
    with render_lock:
        if not os.path.exists(path):
            fmt = ["-sample_fmt", "s16"] if depth == 16 else ["-sample_fmt", "s32", "-bits_per_raw_sample", "24"]
            subprocess.run(
                ["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", f"sine=frequency=440:sample_rate={rate}:duration={seconds}",
                 "-af", "volume=0.15", "-ac", "2", *fmt, "-c:a", "flac", path + ".part.flac"],
                check=True,
            )
            os.replace(path + ".part.flac", path)
    return path


class Addon(BaseHTTPRequestHandler):
    def answer(self, value, status=200):
        body = json.dumps(value).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == "/manifest.json":
            return self.answer({"daylight": 1, "id": "daylight-test-tone", "name": "Test tone", "version": "1",
                                "description": "A quiet tone for every song, for trying lossless playback."})
        found = re.fullmatch(r"/audio/(\d+)-(\d+)-(\d+)\.flac", self.path)
        if not found:
            return self.answer({"error": "not found"}, 404)
        seconds, depth, rate = (int(g) for g in found.groups())
        path = tone(seconds, depth, rate)
        size = os.path.getsize(path)
        start, end = 0, size - 1
        ranged = re.fullmatch(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
        if ranged:
            start = int(ranged.group(1))
            end = min(int(ranged.group(2)) if ranged.group(2) else size - 1, size - 1)
        self.send_response(206 if ranged else 200)
        self.send_header("Content-Type", "audio/flac")
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(end - start + 1))
        if ranged:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.end_headers()
        with open(path, "rb") as f:
            f.seek(start)
            left = end - start + 1
            try:
                while left > 0:
                    chunk = f.read(min(64 * 1024, left))
                    if not chunk:
                        break
                    self.wfile.write(chunk)
                    left -= len(chunk)
            except (BrokenPipeError, ConnectionResetError):
                pass

    def do_POST(self):
        query = json.loads(self.rfile.read(int(self.headers.get("Content-Length", "0"))) or b"null")
        if self.path == "/match":
            seconds = max(1, round((query.get("durationMs") or 0) / 1000))
            if not query.get("durationMs"):
                return self.answer(None)
            key = base64.urlsafe_b64encode(json.dumps({"s": seconds}).encode()).decode()
            print(f"match  {query.get('title')} — {', '.join(query.get('artists') or [])} ({seconds}s)", flush=True)
            return self.answer({"id": key, "title": query["title"], "artists": query["artists"], "durationMs": seconds * 1000,
                                "qualities": ["cd", "hi_res", "max"]})
        if self.path == "/stream":
            seconds = json.loads(base64.urlsafe_b64decode(query["id"]))["s"]
            depth, rate = FORMATS.get(query.get("quality"), FORMATS["cd"])
            print(f"stream {seconds}s at {depth}-bit/{rate} Hz", flush=True)
            return self.answer({"url": f"http://127.0.0.1:{PORT}/audio/{seconds}-{depth}-{rate}.flac", "delivery": "file",
                                "mimeType": "audio/flac", "codec": "flac", "bitDepth": depth, "sampleRateHz": rate, "channels": 2,
                                "expiresAt": int((time.time() + 3600) * 1000)})
        self.answer({"error": "not found"}, 404)

    def log_message(self, *args):
        pass


if __name__ == "__main__":
    print(f"Test tone add-on on http://127.0.0.1:{PORT}", flush=True)
    ThreadingHTTPServer(("127.0.0.1", PORT), Addon).serve_forever()
