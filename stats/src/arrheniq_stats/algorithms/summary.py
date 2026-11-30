"""Summary statistics per group (URS-EVA-007; eSTAR calculations.md §5): n, mean, standard deviation (sample,
n - 1), relative standard deviation (%), minimum and maximum of each group of values, e.g. the reportable results
of one test at one time point across batches.

Input::

    {"groups": [{"key": "3M", "values": [99.1, 99.6, 98.8]}, ...]}

Output, per group in input order: ``key``, ``n``, ``mean``, ``sd``, ``rsd``, ``min``, ``max``. ``min`` and ``max``
are the input values as given (exact); ``mean``, ``sd`` and ``rsd`` are binary floating point (IEEE 754 double),
summed exactly with ``math.fsum``. With one value the SD and RSD are undefined (``null``, warning SD_UNDEFINED);
with a mean of 0 the RSD is undefined (``null``, warning RSD_UNDEFINED). A group without values is an error
(INSUFFICIENT_DATA), never a silent zero (URS-EVA-004).
"""

from __future__ import annotations

import math
from typing import Any

from ..registry import AlgorithmError, Issue, Result, register
from .inputs import Checker


@register("summary.stats", "1.0.0", "Summary statistics per group (n, mean, SD, RSD, min, max)",
          ("URS-EVA-007", "URS-EVA-004"))
def summary_stats(data: Any) -> Result:
    c = Checker()
    root = c.object(data, "input")
    groups = c.array(root.get("groups"), "groups") if root is not None else None
    if groups is not None and not groups:
        c.fail("INSUFFICIENT_DATA", "at least one group is needed", "groups")
    parsed: list[tuple[str, list[Any]]] = []
    seen: set[str] = set()
    for i, g in enumerate(groups or []):
        where = f"groups[{i}]"
        group = c.object(g, where)
        if group is None:
            continue
        key = c.text(group.get("key"), f"{where}.key")
        if key is not None:
            if key in seen:
                c.fail("INVALID_INPUT", f"the key {key!r} is used twice", f"{where}.key")
            seen.add(key)
        values = c.array(group.get("values"), f"{where}.values")
        if values is None:
            continue
        if not values:
            c.fail("INSUFFICIENT_DATA", "no values to summarise", f"{where}.values")
            continue
        numbers = [c.number(v, f"{where}.values[{j}]") for j, v in enumerate(values)]
        if key is not None and all(n is not None for n in numbers):
            parsed.append((key, numbers))
    if c.issues:
        raise AlgorithmError(c.issues)

    out: list[dict[str, Any]] = []
    warnings: list[Issue] = []
    for i, (key, numbers) in enumerate(parsed):
        xs = [float(d) for d in numbers]
        n = len(xs)
        mean = math.fsum(xs) / n
        sd: float | None = None
        rsd: float | None = None
        if n < 2:
            warnings.append(Issue("SD_UNDEFINED", "one value: no standard deviation", f"groups[{i}]"))
        else:
            sd = math.sqrt(math.fsum((x - mean) ** 2 for x in xs) / (n - 1))
            if mean == 0:
                warnings.append(Issue("RSD_UNDEFINED", "the mean is 0: no relative standard deviation",
                                      f"groups[{i}]"))
            else:
                rsd = 100 * sd / abs(mean)
        out.append({"key": key, "n": n, "mean": mean, "sd": sd, "rsd": rsd, "min": min(numbers),
                    "max": max(numbers)})
    return Result({"groups": out}, warnings)
