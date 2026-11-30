"""Writes the parity datasets in the harness's line format to stdout (see LegacyHarness.java)."""

import json
from pathlib import Path

data = json.loads((Path(__file__).parent.parent / "datasets" / "estar_parity.json").read_text(encoding="utf-8"))
for d in data["datasets"]:
    i = d["input"]
    kind = "SINGLE" if d["algorithm"].startswith("estar.single") else "MULTIPLE"
    lower, upper = i.get("lowerLimit"), i.get("upperLimit")
    print(f"CASE {d['id']} {kind} {'-' if lower is None else lower} {'-' if upper is None else upper}")
    for b in i["batches"]:
        for p in b["points"]:
            print(f"P {b['id']} {p['time']} {float(p['value'])!r}")
    print("END")
