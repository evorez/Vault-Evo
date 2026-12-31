#!/usr/bin/env python3
"""Report instrumented-test failures from a GitHub Actions job.

Reads the JUnit XML written by Gradle under
`app/build/outputs/androidTest-results/` plus the tail of `device-test.log`
and prepares a GitHub check-run payload with the failure detail.

GitHub truncates job logs ("This step has been truncated due to its large
size") but a check run can carry up to 64 KB of `output.summary` and
`output.text`, so the failing test names and messages stay readable through
the API even when the job log cannot be loaded.

Usage:
    report-device-failures.py <repo> <head-sha> <shard-label> <payload-out>
"""
from __future__ import annotations

import json
import os
import sys
import xml.etree.ElementTree as ET
from glob import glob

RESULTS_GLOB = "app/build/outputs/androidTest-results/**/TEST-*.xml"
LOG_FILE = "device-test.log"
LIMIT = 60_000


def failed_cases() -> list[str]:
    out: list[str] = []
    for path in sorted(glob(RESULTS_GLOB, recursive=True)):
        try:
            root = ET.parse(path).getroot()
        except Exception:
            continue
        for tc in root.iter("testcase"):
            for tag in ("failure", "error"):
                node = tc.find(tag)
                if node is None:
                    continue
                message = (node.get("message") or node.text or "").strip()
                out.append(
                    "%s#%s :: %s"
                    % (tc.get("classname", "?"), tc.get("name", "?"), message[:400])
                )
    return out


def log_tail() -> str:
    if not os.path.exists(LOG_FILE):
        return "(device-test.log unavailable)"
    needles = (
        "FAILED",
        "AssertionError",
        "Exception",
        "Caused by",
        "error:",
        "There were failing tests",
        "What went wrong",
        "> Task",
        "process crashed",
        "INSTRUMENTATION",
        "Tests on",
        "com.android.ddmlib",
        "ShellCommandUnresponsiveException",
        "INSTALL_FAILED",
        "Unable to find instrumentation",
    )
    with open(LOG_FILE, errors="replace") as fh:
        lines = fh.read().splitlines()
    keep = [line for line in lines if any(n in line for n in needles)]
    if not keep:
        keep = lines[-80:]
    return "\n".join(keep[-160:])[-LIMIT:]


def main() -> int:
    if len(sys.argv) != 5:
        print(__doc__)
        return 2
    repo, sha, shard, out_path = sys.argv[1:5]

    failed = failed_cases()
    summary = "\n".join(failed)[:20_000] or (
        "(no JUnit XML written - the run failed before any test reported)"
    )
    diagnostics = []
    diagnostics.append("device-script-started.txt present: %s"
                       % os.path.exists("device-script-started.txt"))
    if os.path.exists("device-script-started.txt"):
        diagnostics.append(open("device-script-started.txt").read().strip())
    diagnostics.append("device-test.log present: %s" % os.path.exists("device-test.log"))
    diagnostics.append("workspace listing:")
    try:
        for entry in sorted(os.listdir(".")):
            diagnostics.append("  " + entry)
    except Exception as exc:
        diagnostics.append("  (listing failed: %s)" % exc)
    text = (summary
            + "\n\n--- gradle log tail ---\n" + log_tail()
            + "\n\n--- diagnostics ---\n" + "\n".join(diagnostics))

    payload = {
        "name": "device-tests/shard-%s" % shard,
        "head_sha": sha,
        "status": "completed",
        "conclusion": "failure",
        "output": {
            "title": "shard %s: %d failing test(s)" % (shard, len(failed)),
            "summary": summary[:LIMIT],
            "text": text[:LIMIT],
        },
    }
    with open(out_path, "w") as fh:
        json.dump(payload, fh)
    print("prepared check run for %s (shard %s), %d failure(s), %d bytes"
          % (repo, shard, len(failed), len(text)))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
