#!/usr/bin/env python3
"""Measure cold reading recovery in a fresh ephemeral user on a dedicated userdebug AVD."""
import argparse
import csv
import hashlib
import json
import os
import re
import shlex
import statistics
import subprocess
import threading
import time
from contextlib import contextmanager
from pathlib import Path

from site_fixture import ARTICLE, IMAGE, Site
from workloads import make_states

PACKAGE = "com.oms.browser"
ORDER = (("single", "twenty", "agent"), ("agent", "twenty", "single"),
         ("twenty", "single", "agent"), ("agent", "single", "twenty"))


class Device:
    def __init__(self, serial):
        self.adb = [os.environ.get("ADB", "adb"), "-s", serial]

    def run(self, *args, data=None, timeout=90):
        return subprocess.run([*self.adb, *args], input=data, stdout=subprocess.PIPE,
                              check=True, timeout=timeout).stdout.decode().strip()

    def shell(self, *args, **kwargs):
        return self.run("shell", "-T", shlex.join(args), **kwargs)

    def switch(self, user):
        self.shell("am", "switch-user", user)
        deadline = time.monotonic() + 35
        while time.monotonic() < deadline:
            if (self.shell("am", "get-current-user") == user and
                    self.shell("am", "get-started-user-state", user) == "RUNNING_UNLOCKED"):
                return
            time.sleep(.4)
        raise TimeoutError("Android user did not become active and unlocked")

    def launch(self, user, *args):
        return self.shell("am", "start", "-W", "--user", user, "-n", PACKAGE + "/.MainActivity", *args)

    def stop(self, user):
        self.shell("input", "keyevent", "KEYCODE_HOME")
        time.sleep(.8)
        self.shell("am", "force-stop", "--user", user, PACKAGE)


@contextmanager
def ephemeral_user(device):
    original = device.shell("am", "get-current-user")
    result = device.shell("pm", "create-user", "--ephemeral", "OMS reading benchmark")
    match = re.fullmatch(r"Success: created user id (\d+)", result)
    if not match:
        raise RuntimeError(result)
    user = match[1]
    try:
        device.shell("pm", "install-existing", "--user", user, PACKAGE)
        device.shell("settings", "--user", user, "put", "secure", "user_setup_complete", "1")
        device.switch(user)
        device.shell("input", "keyevent", "KEYCODE_WAKEUP")
        device.shell("wm", "dismiss-keyguard")
        yield user
    finally:
        device.switch(original)
        # Android discards the ephemeral user on stop.
        if f"UserInfo{{{user}:" in device.shell("pm", "list", "users"):
            device.shell("am", "stop-user", "-w", "-f", user)


def summarize(rows):
    result = {}
    for scenario in sorted({r["scenario"] for r in rows}):
        group = [r for r in rows if r["scenario"] == scenario]
        metrics = {}
        for key in ("first_ms", "get_ms", "after_get_ms", "ready_ms", "stable_ms"):
            values = [r[key] for r in group if r[key] is not None]
            if values:
                q75 = statistics.quantiles(values, n=4, method="inclusive")[2] if len(values) > 1 else values[0]
                metrics[key] = {"median": statistics.median(values), "p75": q75}
        result[scenario] = {"runs": len(group), "stable": sum(r["stable_ms"] is not None for r in group),
                            "lost_after_match": sum(r["lost"] for r in group), "metrics": metrics}
    return result


def measure(device, site, user, out, blocks, samples):
    listing = device.shell("pm", "list", "packages", "--user", user, "-U", PACKAGE)
    uid = re.search(r"package:com\.oms\.browser uid:(\d+)", listing)[1]
    if int(uid) // 100000 != int(user):
        raise RuntimeError("Package UID does not belong to the benchmark user")
    state = f"/data/user/{user}/{PACKAGE}/files/state"
    url = f"http://127.0.0.1:{site.server_port}/article"
    run = site.begin(seed=True)
    device.launch(user, "-a", "android.intent.action.VIEW", "-d", url)
    events = site.collect(run)
    initial = events["stable"][1]
    device.stop(user)
    saved = json.loads(device.shell("su", uid, "cat", f"{state}/tabs_state.json"))
    profiles = {key: make_states(saved, url, key) for key in ORDER[0]}
    rows = []
    with (out / "samples.csv").open("x", newline="") as f:
        writer = None
        for block in range(blocks):
            for scenario in ORDER[block % len(ORDER)]:
                for i in range(samples + 1):
                    # Restore identical inputs even if a failed run paused at the wrong paragraph.
                    for name, obj in profiles[scenario].items():
                        payload = json.dumps(obj, separators=(",", ":")).encode()
                        path = f"{state}/{name}"
                        device.shell("su", uid, "sh", "-c", f"cat > {path} && cp {path} {path}.bak", data=payload)
                    ps = device.shell("ps", "-A", "-o", "UID,NAME")
                    if re.search(rf"^\s*{uid}\s+{re.escape(PACKAGE)}$", ps, re.M):
                        raise RuntimeError("Browser process still alive")
                    run = site.begin(top=initial["top"])
                    start = time.monotonic()
                    launch = device.launch(user, "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER")
                    if "LaunchState: COLD" not in launch or "Status: ok" not in launch:
                        raise RuntimeError(launch)
                    events = site.collect(run)
                    end, info = events.get("stable") or events["miss"]
                    get, ready = events["get"][0], events["ready"][0]
                    if not start <= get <= ready <= end:
                        raise RuntimeError("Out-of-order navigation events")
                    row = {"block": block + 1, "scenario": scenario, "sample": i,
                           "first_ms": int(re.search(r"TotalTime: (\d+)", launch)[1]),
                           "get_ms": round((get-start)*1000), "after_get_ms": round((ready-get)*1000),
                           "ready_ms": round((ready-start)*1000),
                           "stable_ms": round((end-start)*1000) if "stable" in events else None,
                           "target_top": initial["top"], "final_top": info["top"], "lost": info["lost"]}
                    if i:
                        if writer is None:
                            writer = csv.DictWriter(f, fieldnames=row)
                            writer.writeheader()
                        writer.writerow(row)
                        f.flush()
                        rows.append(row)
                    device.stop(user)
                # Check what the app saved on pause, including inactive tabs and loaded Agent records.
                restored = json.loads(device.shell("su", uid, "cat", f"{state}/tabs_state.json"))
                if (restored["activeTabId"] != saved["activeTabId"] or
                        len(restored["tabs"]) != len(profiles[scenario]["tabs_state.json"]["tabs"])):
                    raise RuntimeError("Persisted active tab or tab count changed")
                if scenario == "agent":
                    coordinator = json.loads(device.shell("su", uid, "cat", f"{state}/coordinator_state.json"))
                    tasks = coordinator["tasks"]
                    if len(tasks) != 250 or any(t.get("taskVersion") != 1 or t["state"] != "COMPLETED" for t in tasks):
                        raise RuntimeError("The app did not round-trip the 250 historical Agent tasks")
                print(f"Block {block+1} {scenario} complete", flush=True)
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial", help="dedicated emulator serial")
    parser.add_argument("out", type=Path, help="new output directory")
    parser.add_argument("--blocks", type=int, default=4)
    parser.add_argument("--samples", type=int, default=4, help="recorded starts per block and workload")
    parser.add_argument("--compare-with", type=Path, help="existing baseline result directory")
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial) or min(args.blocks, args.samples) < 1:
        parser.error("Select an emulator and at least one block and one sample")
    device = Device(args.serial)
    if device.shell("getprop", "ro.kernel.qemu") != "1" or device.shell("su", "0", "id", "-u") != "0":
        parser.error("A userdebug AVD with emulator su is required")
    args.out.mkdir(parents=True, exist_ok=False)
    version = device.shell("dumpsys", "package", PACKAGE)
    path = device.shell("pm", "path", PACKAGE).splitlines()[0].removeprefix("package:")
    metadata = {"package": PACKAGE, "version": re.search(r"versionName=(\S+)", version)[1],
                "version_code": int(re.search(r"versionCode=(\d+)", version)[1]),
                "apk_sha256": device.shell("sha256sum", path).split()[0],
                "avd": device.run("emu", "avd", "name").splitlines()[0],
                "fingerprint": device.shell("getprop", "ro.build.fingerprint"),
                "webview": next(x.strip() for x in device.shell("dumpsys", "webviewupdate").splitlines()
                                if "Current WebView package" in x),
                "size": device.shell("wm", "size"), "density": device.shell("wm", "density"),
                "wifi": device.shell("settings", "get", "global", "wifi_on"),
                "mobile_data": device.shell("settings", "get", "global", "mobile_data"),
                "blocks": args.blocks, "samples": args.samples,
                "fixture_sha256": hashlib.sha256(ARTICLE.encode() + IMAGE).hexdigest()}
    if args.compare_with:
        baseline_env = json.loads((args.compare_with / "environment.json").read_text())
        compare_keys = ("avd", "fingerprint", "webview", "size", "density", "wifi", "mobile_data",
                        "fixture_sha256", "blocks", "samples")
        mismatches = [key for key in compare_keys if metadata[key] != baseline_env.get(key)]
        if mismatches:
            parser.error(f"Baseline settings differ: {', '.join(mismatches)}")
        baseline = json.loads((args.compare_with / "summary.json").read_text())
    (args.out / "environment.json").write_text(json.dumps(metadata, indent=2) + "\n")
    if device.shell("cmd", "package", "compile", "-m", "speed", "-f", PACKAGE) != "Success":
        raise RuntimeError("Package speed compilation failed")
    with Site() as site:
        threading.Thread(target=site.serve_forever, daemon=True).start()
        rule = f"tcp:{site.server_port}"
        device.run("reverse", "--no-rebind", rule, rule)
        try:
            with ephemeral_user(device) as user:
                # The emulator can re-enable Wi-Fi when switching Android users.
                for setting, service in (("wifi", "wifi"), ("mobile_data", "data")):
                    if metadata[setting] == "0":
                        device.shell("svc", service, "disable")
                rows = measure(device, site, user, args.out, args.blocks, args.samples)
        finally:
            device.run("reverse", "--remove", rule)
            site.shutdown()
    summary = summarize(rows)
    (args.out / "summary.json").write_text(json.dumps(summary, indent=2) + "\n")
    if args.compare_with:
        deltas = {}
        for scenario, group in summary.items():
            previous = baseline[scenario]
            deltas[scenario] = {"stable_count_change": group["stable"] - previous["stable"],
                                "metrics_ms_change": {
                metric: {stat: value - previous["metrics"][metric][stat] for stat, value in stats.items()}
                for metric, stats in group["metrics"].items() if metric in previous["metrics"]}}
        comparison = {"baseline_sha256": baseline_env["apk_sha256"], "candidate_sha256": metadata["apk_sha256"],
                      "workloads": deltas}
        (args.out / "comparison.json").write_text(json.dumps(comparison, indent=2) + "\n")
    print(json.dumps(summary, indent=2))
    if any(group["runs"] != group["stable"] for group in summary.values()):
        raise SystemExit("Some cold starts did not restore the paragraph; see samples.csv")


if __name__ == "__main__":
    main()
