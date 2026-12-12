#!/usr/bin/env python3
"""Run with the matching debug and androidTest APKs installed on a disposable emulator."""
import argparse
import json
import math
import os
from pathlib import Path
import subprocess


def summarize(raw):
    samples = {}
    for line in raw.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: omsPerf="):
            record = json.loads(line.split("=", 1)[1])
            samples[record["metric"]] = record["values"]
    if "OK (1 test)" not in raw:
        raise RuntimeError("Instrumentation failed or was interrupted. See instrumentation.log")
    limits = {"focus_ms": 100, "go_to_get_ms": 100, "grid_ms": 100, "switch_ms": 150}
    summary = {}
    for metric, limit in limits.items():
        values = sorted(samples[metric])
        if len(values) != (100 if metric == "switch_ms" else 20):
            raise ValueError(f"Missing samples for {metric}")
        p95 = values[math.ceil(len(values) * 0.95) - 1]
        summary[metric] = {"n": len(values), "p50": values[(len(values)-1)//2],
                           "p95": p95, "target": limit, "passed": p95 <= limit}
    frames = samples["scroll_frame_ms"]
    hz = samples["hz"][0]
    over = sum(ms > 1000 / hz for ms in frames)
    dropped = samples["dropped_metric_reports"][0]
    summary["scroll"] = {"n": len(frames), "hz": hz, "over_budget_pct": 100 * over / len(frames),
                         "dropped_reports": dropped, "passed": over / len(frames) < .03 and not dropped}
    summary["app_pss_mib"] = [round(size / 1024, 2) for size in samples["app_pss_kib"]]
    return summary, samples


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    parser.add_argument("output", type=Path)
    parser.add_argument("--strict", action="store_true", help="Fail on a missed latency or frame budget")
    parser.add_argument("--read-log", type=Path, help="Summarize an existing raw instrumentation run")
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=False)
    if args.read_log:
        raw = args.read_log.read_text()
    else:
        adb = [os.environ.get("ADB", "adb"), "-s", args.serial, "shell"]
        if not args.serial.startswith("emulator-") or subprocess.check_output(
                adb + ["getprop", "ro.kernel.qemu"], text=True).strip() != "1":
            parser.error("Requires a disposable Android emulator")
        raw = subprocess.check_output(adb + ["am", "instrument", "-w", "-r", "-e", "class",
            "com.oms.browser.BrowserInteractionBenchmark",
            "com.oms.browser.test/android.test.InstrumentationTestRunner"], text=True, timeout=900)
    (args.output / "instrumentation.log").write_text(raw)
    summary, samples = summarize(raw)
    (args.output / "samples.json").write_text(json.dumps(samples, indent=2))
    report = json.dumps(summary, indent=2)
    (args.output / "summary.json").write_text(report)
    print(report)
    if args.strict and any(isinstance(item, dict) and not item["passed"] for item in summary.values()):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
