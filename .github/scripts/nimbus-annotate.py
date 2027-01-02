#!/usr/bin/env python3
"""Print NIMBUS capture results as GitHub workflow annotations.

Job logs and the artifact store live on a blob host that some networks cannot
reach, while check-run annotations are served by the API itself.  This turns
the JUnit XML of the capture class + the collector log into `::error` lines so
a failed capture is diagnosable through the checks API.
"""
import os
import sys
import xml.etree.ElementTree as ET


import re

ANSI = re.compile(r"\x1b\[[0-9;]*m")


def esc(s):
    s = ANSI.sub("", s or "")
    return s.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A").strip()


def main(root):
    # Raw gradle tails first: if the capture classes did not even start, this is
    # where the reason shows up (bad filter, build failure, blacklisted method).
    base = os.path.dirname(os.path.abspath(root)) or "."
    raw_names = []
    if os.path.isdir(base):
        raw_names = sorted(f for f in os.listdir(base)
                           if (f.startswith("capture-") and f.endswith(".log")) or f == "recording-run.log")
    for name in raw_names:
        path = os.path.join(base, name)
        if not os.path.exists(path):
            path = os.path.join(root, name)
        if os.path.exists(path):
            raw = open(path, errors="replace").read().strip().splitlines()
            for i, l in enumerate(raw[-6:]):
                print("::notice title=nimbus-%s-%d::%s" % (name.replace(".log", ""), i, esc(l)[:280]))
            for l in raw:
                if "FAILED" in l or "AssertionError" in l or "at in.evorez" in l:
                    print("::error title=nimbus-capture-fail::%s" % esc(l)[:400])
    for dirpath, _dirs, files in os.walk(root):
        for name in sorted(files):
            if not (name.startswith("TEST-") and name.endswith(".xml")):
                continue
            path = os.path.join(dirpath, name)
            try:
                t = ET.parse(path).getroot()
            except Exception as exc:  # noqa: BLE001
                print("::warning title=nimbus-xml::%s :: %s" % (name, esc(str(exc))))
                continue
            print("::notice title=nimbus-suite::%s tests=%s failures=%s errors=%s" % (
                t.get("name"), t.get("tests"), t.get("failures"), t.get("errors")))
            for tc in t.iter("testcase"):
                bad = False
                for tag in ("failure", "error"):
                    for f in tc.findall(tag):
                        bad = True
                        msg = f.get("message") or (f.text or "")
                        print("::error title=nimbus-%s::%s :: %s" % (
                            tc.get("name"), tag, esc(msg)[:600]))
                # Failures are annotated; passing cases are summarised by the
                # suite line above (annotations are capped per job).
    # The measured numbers, as annotations: the artifact itself is not always
    # reachable from every network.
    perf = os.path.join(root, "nimbus-perf.json")
    if os.path.exists(perf):
        text = open(perf, errors="replace").read()
        for i in range(0, len(text), 400):
            print("::notice title=nimbus-perf-%02d::%s" % (i // 400, esc(text[i:i + 400])))
    # Collector diagnostics: nimbus-diag.txt is written by the capture script,
    # and any TEST-*.xml under nimbus-artifacts/reports is a gradle result.
    diag = os.path.join(os.path.dirname(os.path.abspath(root)) or ".", "nimbus-diag.txt")
    if not os.path.exists(diag):
        diag = os.path.join(root, "nimbus-diag.txt")
    if os.path.exists(diag):
        lines = [l.rstrip() for l in open(diag, errors="replace") if l.strip()]
        for l in lines[-40:]:
            print("::notice title=nimbus-diag::%s" % esc(l)[:300])
    applog = os.path.join(os.path.dirname(os.path.abspath(root)) or ".", "nimbus-log.txt")
    if os.path.exists(applog):
        lines = [l.rstrip() for l in open(applog, errors="replace") if l.strip()]
        for l in lines[:60]:
            print("::notice title=nimbus-applog::%s" % esc(l)[:300])
    print("::notice title=nimbus-tree::%s" % esc(" ".join(
        sorted(os.path.relpath(os.path.join(dp, f), root)
               for dp, _d, fs in os.walk(root) for f in fs)))[:900])


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "nimbus-artifacts")
