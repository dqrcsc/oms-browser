"""Construct persisted fixtures from the app's own saved foreground navigation."""
import time


def make_states(saved, url, scenario):
    active = next(tab for tab in saved["tabs"] if tab["tabId"] == saved["activeTabId"])
    if active["url"] != url or active["scrollY"] <= 0 or not active.get("navigation"):
        raise ValueError("Missing saved reading URL, scroll position or WebView navigation")
    tabs = [active]
    if scenario != "single":
        for i in range(1, 20):
            tabs.append({"tabId": f"inactive-{i}", "plane": "HUMAN",
                         "url": f"{url}?inactive={i}", "title": f"Inactive page {i}"})
    tasks, records, snapshots = [], [], []
    now = int(time.time() * 1000)
    if scenario == "agent":
        for i in range(250):
            tid, pid, sid = f"task-{i}", f"page-{i}", f"snapshot-{i}"
            snapshot = {"snapshotId": sid, "canonicalUrl": url, "capturedAtMs": now,
                        "blocks": [{"anchorId": f"p-{j}", "tag": "p", "plainText": "Reading evidence. " * 32}
                                   for j in range(8)]}
            tasks.append({"taskId": tid, "state": "COMPLETED", "pageTargets": {pid: url},
                          "adoptedSnapshots": [{"pageId": pid, "snapshot": snapshot}], "updatedAtMs": now})
            records.append({"taskId": tid, "pageId": pid, "targetUrl": url, "state": "READY",
                            "snapshotId": sid, "updatedAtMs": now})
            snapshots.append(snapshot)
    return {"tabs_state.json": {**saved, "tabs": tabs},
            "coordinator_state.json": {"tasks": tasks},
            "browser_agent_state.json": {"pageRecords": records, "snapshots": snapshots}}
