"""Writes the engine's output for every reference dataset to validation/expected/, for the R comparison
(validation/r/). tests/test_validation_files.py fails when the written files differ from the engine's current
output, so what R checks is always what the engine computes.

    uv run python validation/export.py
"""

from __future__ import annotations

import sys
from pathlib import Path

HERE = Path(__file__).parent
sys.path.insert(0, str(HERE.parent / "src"))

from arrheniq_stats import algorithms, canonical  # noqa: E402,F401
from arrheniq_stats.registry import find  # noqa: E402

SETS = {"single_regression": "q1e.single-regression@1.0.0", "poolability": "q1e.poolability@1.0.0"}


def expected(name: str) -> str:
    algorithm = find(SETS[name])
    data = canonical.parse((HERE / "datasets" / f"{name}.json").read_text(encoding="utf-8"))
    out = {"algorithm": algorithm.ref, "results": {d["id"]: algorithm.run(d["input"]).output
                                                   for d in data["datasets"]}}
    return canonical.write_output(out) + "\n"


def main() -> None:
    for name in SETS:
        (HERE / "expected" / f"{name}.json").write_text(expected(name), encoding="utf-8")
        print(f"validation/expected/{name}.json written")


if __name__ == "__main__":
    main()
