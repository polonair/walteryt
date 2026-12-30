"""A slow, range-capable loopback source for the CI-only audio fixture."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import time

audio = Path("app/src/debug/assets/signal.wav").read_bytes()

class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path != "/signal.wav":
            self.send_error(404)
            return
        start = int(self.headers.get("Range", "bytes=0-")[6:-1])
        if Path("refill-offsets").exists():
            with open("refill-offsets", "a") as out:
                print(start, file=out)
        self.send_response(206 if start else 200)
        self.send_header("Content-Length", str(len(audio) - start))
        self.send_header("Content-Type", "application/octet-stream")
        if start:
            self.send_header("Content-Range", f"bytes {start}-{len(audio)-1}/{len(audio)}")
        self.end_headers()
        for i in range(start, len(audio), 16384):
            self.wfile.write(audio[i:i+16384])
            time.sleep(.25)

ThreadingHTTPServer(("127.0.0.1", 8766), Handler).serve_forever()
