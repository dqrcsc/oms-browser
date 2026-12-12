"""Loopback article and a separate event queue per navigation."""
import json
import queue
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit

RECORDS = "".join(f'<section id="record-{i}"><b>Evidence record {i:04}</b>'
                  f'<p>Comparison of observations in the published appendix.</p>Source {i % 31}</section>'
                  for i in range(900))
ARTICLE = Path(__file__).with_name("article.html").read_text().replace("<!-- RECORDS -->", RECORDS)
IMAGE = b'<svg xmlns="http://www.w3.org/2000/svg" width="400" height="180"><rect width="400" height="180" fill="teal"/></svg>'


class Site(ThreadingHTTPServer):
    def __init__(self):
        super().__init__(("127.0.0.1", 0), Handler)
        self.events = queue.Queue()
        self.config = {"id": 0, "seed": True, "top": 80}

    def begin(self, seed=False, top=80):
        self.config = {"id": self.config["id"] + 1, "seed": seed, "top": top}
        return self.config["id"]

    def collect(self, run, timeout=22):
        deadline = time.monotonic() + timeout
        events = {}
        while not ("ready" in events and ("stable" in events or "miss" in events) and "get" in events):
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError(f"Navigation {run} recorded {list(events)}")
            try:
                token, event, timestamp, data = self.events.get(timeout=remaining)
            except queue.Empty:
                raise TimeoutError(f"Navigation {run} recorded {list(events)}") from None
            if token == run:
                if event in events:
                    raise RuntimeError(f"Duplicate {event} for navigation {run}")
                events[event] = (timestamp, data)
        return events


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        path = urlsplit(self.path).path
        if self.path == "/article":
            cfg = self.server.config
            self.server.events.put((cfg["id"], "get", time.monotonic(), {}))
            data = ARTICLE.replace("RUN_CONFIG", json.dumps(cfg)).replace("RUN_ID", str(cfg["id"])).encode()
            mime = "text/html; charset=utf-8"
        elif path == "/article":
            data, mime = b"<title>Inactive reading tab</title>", "text/html"
        elif path == "/image.svg":
            time.sleep(.65)
            data, mime = IMAGE, "image/svg+xml"
        else:
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header("Content-Type", mime)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        parts = self.path.strip("/").split("/")
        if len(parts) != 3 or parts[0] != "event" or not parts[1].isdigit() or parts[2] not in {"ready", "stable", "miss"}:
            self.send_error(404)
            return
        received = time.monotonic()
        size = int(self.headers.get("Content-Length", 0))
        if not 0 < size <= 1024:
            self.send_error(400)
            return
        self.server.events.put((int(parts[1]), parts[2], received, json.loads(self.rfile.read(size))))
        self.send_response(204)
        self.end_headers()

    def log_message(self, *_):
        pass
