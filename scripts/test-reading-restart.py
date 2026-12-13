#!/usr/bin/env python3
"""Run against the installed browser on a dedicated emulator: python3 scripts/test-reading-restart.py emulator-5586"""
import argparse
import os
import re
import shlex
import subprocess
import threading
import time
import xml.etree.ElementTree as ET
from urllib.parse import unquote, urlsplit
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PACKAGE = "com.oms.browser"
ACTIVITY = PACKAGE + "/.MainActivity"


class Pages(BaseHTTPRequestHandler):
    def do_GET(self):
        request = urlsplit(self.path)
        page = unquote(request.path.strip("/"))
        if page == "产品/指南(入门)" and request.query == "part=2":
            page = "Shared"
        if page not in ("A", "B", "C", "D", "Shared"):
            self.send_error(404)
            return
        following = {"A": "B", "B": "C"}.get(page)
        link = f'<a href="/{following}">Open {following}</a>' if following else ""
        html = f"""<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>Reading {page} {self.server.server_port}</title><style>body{{height:4800px;margin:0}}header{{position:fixed;
        background:white;top:0;width:100%;padding:8px}}button,a{{padding:12px;display:inline-block}}</style>
        <header><h1>Document {page}</h1>{link}
        <p id="marker">Offset 0</p></header>
        <script>addEventListener('scroll',()=>document.getElementById('marker').textContent='Offset '+Math.round(scrollY))</script>"""
        if page == "Shared":
            html += """<script>document.querySelector('h1').textContent += ' ' + decodeURIComponent(location.hash)</script>"""
        data = html.encode()
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, *args):
        pass


class Device:
    def __init__(self, serial):
        self.xml_path = f"/data/local/tmp/oms-reading-{os.getpid()}.xml"
        self.adb = [os.environ.get("ADB", "adb"), "-s", serial]

    def run(self, *args):
        return subprocess.check_output(self.adb + list(args), text=True, timeout=30)

    def shell(self, *args):
        return self.run("shell", *args)

    def screen(self):
        self.shell("uiautomator", "dump", self.xml_path)
        return ET.fromstring(self.shell("cat", self.xml_path))

    def wait(self, condition):
        deadline = time.monotonic() + 22
        labels = []
        while time.monotonic() < deadline:
            try:
                screen = self.screen()
            except (ET.ParseError, subprocess.CalledProcessError):
                time.sleep(0.2)
                continue
            labels = [n.get("text") or n.get("content-desc") for n in screen.iter("node")]
            if condition(labels):
                return screen
            time.sleep(0.15)
        raise AssertionError(f"Unexpected screen: {[x for x in labels if x]}")

    def tap(self, label, *alternatives):
        choices = (label, *alternatives)
        screen = self.wait(lambda labels: any(choice in labels for choice in choices))
        parents = {child: parent for parent in screen.iter() for child in parent}
        for node in screen.iter("node"):
            if node.get("text") not in choices and node.get("content-desc") not in choices:
                continue
            while node.get("bounds") == "[0,0][0,0]" and node in parents:
                node = parents[node]
            left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds", "[0,0][0,0]")))
            if right > left and bottom > top:
                self.shell("input", "tap", str((left + right) // 2), str((top + bottom) // 2))
                return
        raise AssertionError(f"{label} has no visible bounds")

    def select_recent_tab(self, title):
        # A partially expanded sheet can expose labels for cards below its visible viewport.
        for _ in range(16):
            screen = self.screen()
            for node in screen.iter("node"):
                if node.get("text") == title and node.get("bounds") != "[0,0][0,0]":
                    self.tap(title)
                    return
            grid = next(n for n in screen.iter("node") if n.get("scrollable") == "true")
            left, top, right, bottom = map(int, re.findall(r"\d+", grid.get("bounds")))
            x = str((left + right) // 2)
            self.shell("input", "swipe", x, str(bottom - 28), x, str(top + 28), "330")
        raise AssertionError(f"Tab not visible: {title}")

    def document(self, page, offset=None):
        def ready(labels):
            if f"Document {page}" not in labels or "取消" in labels:
                return False
            if offset is None:
                return True
            return any(x and re.fullmatch(r"Offset \d+", x) and
                       abs(int(x.split()[1]) - offset) <= 2 for x in labels)
        self.wait(ready)

    def background_and_stop(self):
        self.shell("input", "keyevent", "KEYCODE_HOME")
        # Wait for the launcher to replace the activity before simulating OS process loss.
        self.wait(lambda labels: not any(x and x.startswith("Document ") for x in labels))
        self.shell("am", "force-stop", PACKAGE)

    def launch(self, *args):
        self.shell("am", "start", "-W", "-n", ACTIVITY, *args)

    def back(self):
        self.shell("input", "keyevent", "KEYCODE_BACK")


def check(device, origin):
    def view(page):
        device.launch("-a", "android.intent.action.VIEW", "-d", origin + "/" + page)

    url = origin + "/产品/指南(入门)?part=2#原文"
    for i, template in enumerate(("{}", "阅读《{}》。", "链接：({})。")):
        text = template.format(url + str(i))
        device.launch("-a", "android.intent.action.SEND", "-t", "text/plain",
                      "--es", "android.intent.extra.TEXT", shlex.quote(text))
        device.wait(lambda labels: f"Document Shared #原文{i}" in labels)
    print("PASS shared Chinese URL, balanced brackets and query reach the web server", flush=True)

    # Start from a known empty tab without clearing existing browser data.
    view("D")
    device.document("D")
    device.back()
    device.wait(lambda labels: "Document D" not in labels and "更多功能与主题" not in labels)
    device.launch("-a", "android.intent.action.MAIN")
    device.document("D")
    print("PASS external root Back leaves browser and preserves page", flush=True)
    device.tap("后退")
    for action in ("SEND", "VIEW"):
        device.tap("输入网址或搜索内容", "语音或输入需求 · AI 直搜 Google / arXiv…")
        device.wait(lambda labels: "取消" in labels)
        if action == "SEND":
            device.launch("-a", "android.intent.action.SEND", "-t", "text/plain",
                          "--es", "android.intent.extra.TEXT", origin + "/D")
            device.document("D")
            device.tap("后退")
        else:
            view("A")
            device.document("A")
    print("PASS external VIEW and SEND dismiss the address editor", flush=True)

    device.tap("Open B")
    device.document("B")
    device.back()
    device.document("A")
    device.tap("Open B")
    device.tap("Open C")
    device.document("C")
    web = next(n for n in device.screen().iter("node") if n.get("class") == "android.webkit.WebView")
    left, top, right, bottom = map(int, re.findall(r"\d+", web.get("bounds")))
    x = str((left + right) // 2)
    device.shell("input", "swipe", x, str(top + (bottom - top) * 3 // 4),
                 x, str(top + (bottom - top) // 4), "500")
    time.sleep(0.8)
    scrolled = device.wait(lambda labels: any(x and re.fullmatch(r"Offset [1-9]\d*", x) for x in labels))
    if any(n.get("content-desc") == "显示工具栏" for n in scrolled.iter("node")):
        # Some API 30 emulators clip the bottom handle to zero bounds in uiautomator.
        # Reveal the dock with a short reverse drag, then measure the actual position.
        device.shell("input", "swipe", x, str(top + (bottom - top) // 3),
                     x, str(top + (bottom - top) // 2), "550")
        scrolled = device.wait(lambda labels: "更多功能与主题" in labels and
                               any(x and re.fullmatch(r"Offset [1-9]\d*", x) for x in labels))
    offset = next(int(n.get("text").split()[1]) for n in scrolled.iter("node")
                  if n.get("text", "").startswith("Offset "))
    print(f"Reading position before restart: {offset} CSS pixels", flush=True)
    print("PASS warm Back returns to the list", flush=True)

    count = next(n.get("text") for n in device.screen().iter("node") if n.get("text", "").isdigit())
    device.tap(count)
    device.tap("关闭标签：Reading C " + origin.rsplit(":", 1)[1])
    device.tap("撤销关闭标签")
    device.document("C", offset)
    print("PASS undo restores the same reading position", flush=True)

    device.background_and_stop()
    device.launch("-a", "android.intent.action.MAIN")
    device.document("C", offset)
    device.back()
    device.document("B")
    device.tap("后退")
    device.document("A")
    print("PASS cold restart restores position, system Back and toolbar Back", flush=True)

    device.background_and_stop()
    view("D")
    device.document("D")
    # The old tab must still be available after a cold external launch.
    count = next((n.get("text") for n in device.screen().iter("node")
                  if n.get("text", "").isdigit()), None)
    assert count and int(count) >= 2, "Cold external intent discarded previous tabs"
    device.tap(count)
    device.select_recent_tab("Reading A " + origin.rsplit(":", 1)[1])
    device.document("A")
    print("PASS cold external launch keeps the previous reading tab", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("select a dedicated Android emulator")
    device = Device(args.serial)
    with ThreadingHTTPServer(("127.0.0.1", 0), Pages) as server:
        port = server.server_port
        threading.Thread(target=server.serve_forever, daemon=True).start()
        rule = f"tcp:{port}"
        device.run("reverse", rule, rule)
        try:
            device.shell("wm", "dismiss-keyguard")
            check(device, f"http://127.0.0.1:{port}")
        finally:
            device.shell("rm", "-f", device.xml_path)
            device.run("reverse", "--remove", rule)
            server.shutdown()


if __name__ == "__main__":
    main()
