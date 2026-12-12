#!/usr/bin/env python3
"""Exercise Android's system document picker and verify the uploaded bytes on a loopback server."""
import argparse
import base64
import hashlib
import json
import queue
import re
import runpy
import tempfile
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

Device = runpy.run_path(str(Path(__file__).with_name("test-reading-restart.py")))["Device"]
HTML = b"""<meta name="viewport" content="width=device-width"><title>Upload acceptance</title>
<input id="note" aria-label="Note"><button onclick="note.value='kept draft'">Fill draft</button><p>
<button onclick="pdf.click()">Choose PDF</button><input hidden type="file" id="pdf" accept="application/pdf">
<button onclick="photos.click()">Choose photos</button><input hidden type="file" id="photos" accept="image/*" multiple>
<button onclick="extra.click()">Optional attachment</button><input hidden type="file" id="extra">
<button onclick="submitFiles()">Send form</button>
<script>
const events = [];
for (const input of [pdf, photos, extra]) {
 for (const event of ['click', 'change', 'cancel']) {
   input.addEventListener(event, () => {
     const entry = [input.id, event, Math.round(performance.now()), input.files.length];
     events.push(entry);
     navigator.sendBeacon('/event', JSON.stringify(entry));
   });
 }
}
async function submitFiles() {
 const files=[...pdf.files,...photos.files,...extra.files], out=[];
 for (const file of files) {
   const bytes=new Uint8Array(await file.arrayBuffer());
   out.push([file.name,btoa(String.fromCharCode(...bytes))]);
 }
 await fetch('/result',{method:'POST',body:JSON.stringify({note:note.value,files:out,events})});
}
</script>"""


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200)
        self.send_header("Content-Type", "text/html")
        self.send_header("Content-Length", str(len(HTML)))
        self.end_headers()
        self.wfile.write(HTML)

    def do_POST(self):
        result = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if self.path == "/event":
            print("WebView", result, flush=True)
            self.send_response(204)
            self.end_headers()
            return
        result["files"] = [(name, hashlib.sha256(base64.b64decode(data, validate=True)).hexdigest())
                           for name, data in result["files"]]
        self.server.results.put(result)
        self.send_response(204)
        self.end_headers()

    def log_message(self, *_):
        pass


def visible(node):
    bounds = [int(s) for s in re.findall(r'\d+', node.get('bounds', ''))]
    return len(bounds) == 4 and bounds[2] > bounds[0] and bounds[3] > bounds[1]


def find(device, *labels, optional=False, document=False, timeout=25):
    end = time.monotonic() + timeout
    seen = []
    while time.monotonic() < end:
        screen = device.screen()
        nodes = list(screen.iter("node"))
        seen = [n.get('text') or n.get('content-desc') for n in nodes if visible(n)]
        for n in nodes:
            values = (n.get('text', ''), n.get('content-desc', ''))
            if visible(n) and any(v == label or (document and v.startswith(label + ', '))
                                  for label in labels for v in values):
                if document:
                    parents = {child: parent for parent in screen.iter() for child in parent}
                    ancestor = n
                    while ancestor in parents:
                        if ancestor.get("resource-id", "").endswith(":id/item_root"):
                            return ancestor
                        ancestor = parents[ancestor]
                return n
    if not optional:
        raise AssertionError(f"Expected {labels}, saw {seen}")


def touch(device, node, hold=False):
    x1, y1, x2, y2 = map(int, re.findall(r'\d+', node.get('bounds')))
    x, y = str((x1 + x2) // 2), str((y1 + y2) // 2)
    # The emulator console supplies a finger tool type, including on Android 11.
    device.run("emu", "event", "mouse", x, y, "0", "1")
    try:
        time.sleep(0.8 if hold else 0.09)
    finally:
        device.run("emu", "event", "mouse", x, y, "0", "0")


def locate_file(device, filename):
    drawer_labels = ("Show roots", "Show navigation drawer", "显示根目录")
    drawer = find(device, *drawer_labels)
    list_view = find(device, "List view", "列表视图", optional=True, timeout=3)
    if list_view is not None:
        touch(device, list_view)
    # Android may start in Recents, Downloads, or the last directory for this MIME type.
    file = find(device, filename, optional=True, document=True, timeout=12)
    if file is not None:
        return file
    touch(device, drawer)
    touch(device, find(device, "Downloads", "下载"))
    return find(device, filename, document=True)


def check(device, origin, names, expected, results):
    device.launch("-a", "android.intent.action.VIEW", "-d", origin)
    device.tap("Fill draft")
    photos = find(device, "Choose photos")
    device.tap("Choose PDF")
    pdf = locate_file(device, names[0])
    # Other files must be absent or disabled for the PDF-only field.
    nodes = list(device.screen().iter("node"))
    assert not any(n.get("text") in names[1:] and n.get("enabled") == "true" for n in nodes)
    touch(device, pdf)
    # Start the next selection as soon as the browser regains focus, without
    # waiting for a DOM change or an accessibility dump of the form.
    deadline = time.monotonic() + 20
    while time.monotonic() < deadline:
        focus = device.shell("dumpsys window | grep mCurrentFocus")
        if re.search(r"mCurrentFocus=.*com\.oms\.browser/(?:com\.oms\.browser)?\.MainActivity", focus):
            break
        time.sleep(0.04)
    else:
        raise AssertionError("Browser did not regain focus after picking PDF")
    # Inject one tap through Android's input dispatcher, as for the other web buttons.
    x1, y1, x2, y2 = map(int, re.findall(r'\d+', photos.get("bounds")))
    device.shell("input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
    touch(device, locate_file(device, names[1]), hold=True)
    touch(device, find(device, names[2], document=True))
    touch(device, find(device, "Open", "OPEN", "Select", "SELECT", "打开", "选择"))
    device.tap("Send form")
    result = results.get(timeout=15)
    print("WebView events (field, event, ms, count)", result["events"], flush=True)
    assert result["note"] == "kept draft" and len(result["files"]) == 3 and dict(result["files"]) == expected, result
    print("PASS PDF and two photos received with their original names and exact SHA-256 hashes", flush=True)
    device.tap("Optional attachment")
    find(device, "Show roots", "Show navigation drawer", "显示根目录")
    device.back()
    device.tap("Send form")
    after = results.get(timeout=15)
    assert after["note"] == result["note"] and dict(after["files"]) == expected, after
    print("PASS cancel preserves the draft and prior selections", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    args = parser.parse_args()
    if not re.fullmatch(r'emulator-\d+', args.serial):
        parser.error("Select a dedicated emulator")
    device = Device(args.serial)
    test_dir = "oms-upload-" + uuid.uuid4().hex[:6]
    remote = "/sdcard/Download"
    photo = base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/S5sAAAAASUVORK5CYII=")
    prefix = test_dir + "-"
    files = {prefix + "sample.pdf": b"%PDF-1.4\n% test attachment\n%%EOF", prefix + "pic-first.png": photo, prefix + "pic-second.png": photo + b"fixture2"}
    with tempfile.NamedTemporaryFile() as tmp, ThreadingHTTPServer(("127.0.0.1", 0), Handler) as server:
        server.results = queue.Queue()
        threading.Thread(target=server.serve_forever, daemon=True).start()
        port = server.server_port
        rule = f"tcp:{port}"
        device.run("reverse", "--no-rebind", rule, rule)
        try:
            device.shell("input", "keyevent", "KEYCODE_WAKEUP")
            device.shell("wm", "dismiss-keyguard")
            device.shell("mkdir", "-p", remote)
            for name, data in files.items():
                path = Path(tmp.name)
                path.write_bytes(data)
                device.run("push", str(path), remote + "/" + name)
                device.shell("am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", "file://" + remote + "/" + name)
            check(device, f"http://127.0.0.1:{port}", list(files), {k: hashlib.sha256(v).hexdigest() for k,v in files.items()}, server.results)
        finally:
            device.run("reverse", "--remove", rule)
            server.shutdown()


if __name__ == "__main__":
    main()
