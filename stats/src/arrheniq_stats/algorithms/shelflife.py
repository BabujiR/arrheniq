"""Shelf-life estimation per ICH Q1E (URS-EVA-003, URS-EVA-004; calculations.md §3 deviation 3, §10.4).

One evaluation from the long-term results of one or more batches to a proposed shelf life:

1. **Statistics:** one batch → the single-batch regression; several → the poolability analysis. The estimate is
   the earliest time at which a confidence bound meets the specification (worst batch).
2. **Extrapolation limit** (ICH Q1E, Appendix A decision tree and §2.4): how far beyond the available long-term
   data X (months) the shelf life may be proposed, from the storage condition and what the data show:

   ============================================================  ===========================================
   Situation                                                      Maximum proposed shelf life
   ============================================================  ===========================================
   Frozen storage                                                  X (no extrapolation)                  [A0]
   Significant change at accelerated, refrigerated storage         X (no extrapolation)                  [A1]
   Significant change at accelerated and at intermediate           X (no extrapolation)                  [A2]
   Significant change at accelerated, none at intermediate,
     statistical analysis performed                               1.5X, at most X + 6                    [A3]
     no statistical analysis                                       X + 3                                 [A4]
   No significant change at accelerated:
     long-term data show little or no change and variability     2X, at most X + 12 (1.5X, at most
                                                                    X + 6 if refrigerated)               [A5]
     change or variability, statistical analysis performed        2X, at most X + 12 (1.5X, at most
                                                                    X + 6 if refrigerated)               [A6]
     change or variability, no statistical analysis               1.5X, at most X + 6 (X + 3 if
                                                                    refrigerated)                        [A7]
   ============================================================  ===========================================

   The rule applied is returned with its ID and text, so the reviewer sees why (URS-EVA-003).
3. **Proposed shelf life:** the smaller of the statistical estimate and the extrapolation limit, rounded **down**
   to a time point of the protocol when they are given, otherwise to whole months (calculations.md §10.4). When the
   data show little or no change (A5), statistics are normally unnecessary: without a crossing the limit applies.

Input::

    {"batches": [{"id": "P-2611", "points": [{"time": 0, "value": 100.1}, ...]}, ...],
     "lowerLimit": 95, "upperLimit": 105, "confidence": 0.95, "bounds": ..., "alpha": 0.25,
     "storage": "ROOM_TEMPERATURE" | "REFRIGERATED" | "FROZEN",
     "acceleratedSignificantChange": false,
     "intermediateSignificantChange": null,        # needed when accelerated changed significantly at room temperature
     "longTermLittleChange": false,                # little or no change and variability over time
     "statisticalAnalysis": true,                  # the long-term data are amenable to it and it is performed
     "timePoints": [0, 3, 6, 9, 12, 18, 24, 36]}   # optional, for rounding down

X is the latest time with long-term results across the batches.
"""

from __future__ import annotations

import math
from typing import Any

from ..registry import AlgorithmError, Issue, Result, register
from .inputs import Checker
from .poolability import evaluate, read as read_batches
from .regression import single_regression

STORAGE = ("ROOM_TEMPERATURE", "REFRIGERATED", "FROZEN")
RULES = {
    "A0": "Frozen storage: shelf life based on the long-term data, no extrapolation (ICH Q1E §2.4.3)",
    "A1": "Significant change at the accelerated condition, refrigerated storage: shelf life based on the long-term "
          "data, no extrapolation (ICH Q1E §2.4.2)",
    "A2": "Significant change at the accelerated and the intermediate condition: no extrapolation "
          "(ICH Q1E Appendix A)",
    "A3": "Significant change at accelerated, none at intermediate, statistical analysis: up to 1.5X but not "
          "more than X + 6 months (ICH Q1E §2.4.1.2, Appendix A)",
    "A4": "Significant change at accelerated, none at intermediate, no statistical analysis: up to X + 3 months "
          "(ICH Q1E §2.4.1.2, Appendix A)",
    "A5": "No significant change at accelerated, little or no change and variability at long term: up to 2X but "
          "not more than X + 12 months; refrigerated up to 1.5X but not more than X + 6 (ICH Q1E §2.4.1.1)",
    "A6": "No significant change at accelerated, change or variability at long term, statistical analysis: up to "
          "2X but not more than X + 12 months; refrigerated up to 1.5X but not more than X + 6 (ICH Q1E §2.4.1.1)",
    "A7": "No significant change at accelerated, change or variability at long term, no statistical analysis: up "
          "to 1.5X but not more than X + 6 months; refrigerated up to X + 3 (ICH Q1E §2.4.1.1)",
}


def extrapolation_limit(x: float, storage: str, accelerated: bool, intermediate: bool | None,
                        little_change: bool, statistics: bool) -> tuple[str, float]:
    """The ICH Q1E rule and the maximum shelf life in months for long-term data up to ``x`` months."""
    refrigerated = storage == "REFRIGERATED"
    if storage == "FROZEN":
        return "A0", x
    if accelerated:
        if refrigerated:
            return "A1", x
        if intermediate:
            return "A2", x
        return ("A3", min(1.5 * x, x + 6)) if statistics else ("A4", x + 3)
    rule = "A5" if little_change else ("A6" if statistics else "A7")
    if rule in ("A5", "A6"):
        return rule, min(1.5 * x, x + 6) if refrigerated else min(2 * x, x + 12)
    return rule, (x + 3) if refrigerated else min(1.5 * x, x + 6)


def round_down(value: float, time_points: list[float] | None) -> float | None:
    if time_points:
        eligible = [t for t in time_points if t <= value + 1e-9]
        return max(eligible) if eligible else None
    return float(math.floor(value + 1e-9))


@register("q1e.shelf-life", "1.0.0",
          "Shelf-life estimate per ICH Q1E: regression or poolability, extrapolation limit, proposed shelf life",
          ("URS-EVA-003", "URS-EVA-002", "URS-EVA-001", "URS-EVA-004"))
def shelf_life_evaluation(data: Any) -> Result:
    c = Checker()
    root = c.object(data, "input") or {}
    storage = root.get("storage")
    if storage not in STORAGE:
        c.fail("INVALID_INPUT", "storage must be ROOM_TEMPERATURE, REFRIGERATED or FROZEN", "storage")
    accelerated = flag(c, root, "acceleratedSignificantChange", required=True)
    intermediate = flag(c, root, "intermediateSignificantChange", required=False)
    little_change = flag(c, root, "longTermLittleChange", required=True)
    statistics = flag(c, root, "statisticalAnalysis", required=True)
    if accelerated and storage == "ROOM_TEMPERATURE" and intermediate is None:
        c.fail("MISSING_INPUT", "with significant change at the accelerated condition, say whether the intermediate "
               "condition changed significantly", "intermediateSignificantChange")
    time_points = None
    if root.get("timePoints") is not None:
        given = c.array(root.get("timePoints"), "timePoints") or []
        time_points = []
        for i, v in enumerate(given):
            d = c.number(v, f"timePoints[{i}]")
            if d is not None:
                time_points.append(float(d))
    batches_raw = root.get("batches")
    if c.issues:
        # report the scenario problems together with any data problems
        try:
            statistical_input(root, batches_raw)
        except AlgorithmError as e:
            c.issues.extend(e.issues)
        raise AlgorithmError(c.issues)

    stats_result = statistical_input(root, batches_raw)
    out = stats_result.output
    estimate = out["shelfLife"]
    x = max(p["time"] for p in all_points(root))
    rule, limit = extrapolation_limit(x, storage, bool(accelerated), intermediate, bool(little_change),
                                      bool(statistics))
    warnings = list(stats_result.warnings)
    if estimate["status"] == "FAILS_AT_START":
        proposed, limited_by = None, "FAILS_AT_START"
        warnings.append(Issue("NO_SHELF_LIFE", "the confidence bound is outside the specification at time 0"))
    elif estimate["status"] == "NO_CROSSING" or estimate["time"] >= limit:
        proposed, limited_by = round_down(limit, time_points), "EXTRAPOLATION_LIMIT"
    else:
        proposed, limited_by = round_down(estimate["time"], time_points), "STATISTICS"
    if proposed is None and limited_by != "FAILS_AT_START":
        warnings.append(Issue("NO_TIME_POINT", "no protocol time point is at or below the estimate"))
    output = {
        "statistics": {"algorithm": "q1e.poolability" if "model" in out else "q1e.single-regression", **out},
        "estimate": estimate,
        "longTermMonths": x,
        "extrapolation": {"rule": rule, "text": RULES[rule], "maxMonths": limit, "storage": storage,
                          "acceleratedSignificantChange": accelerated,
                          "intermediateSignificantChange": intermediate,
                          "longTermLittleChange": little_change, "statisticalAnalysis": statistics},
        "proposedShelfLife": proposed,
        "limitedBy": limited_by,
        "roundedTo": "PROTOCOL_TIME_POINT" if time_points else "WHOLE_MONTHS",
    }
    return Result(output, warnings)


def statistical_input(root: dict[str, Any], batches_raw: Any) -> Result:
    """The single regression for one batch, the poolability analysis for several."""
    if isinstance(batches_raw, list) and len(batches_raw) == 1 and isinstance(batches_raw[0], dict):
        single = {k: v for k, v in root.items() if k in ("lowerLimit", "upperLimit", "confidence", "bounds", "at")}
        single["points"] = batches_raw[0].get("points")
        try:
            result = single_regression(single)
        except AlgorithmError as e:
            raise AlgorithmError([Issue(i.code, i.message, i.field.replace("points", "batches[0].points", 1)
                                        if i.field else None) for i in e.issues]) from e
        shelf = dict(result.output["shelfLife"], batch=batches_raw[0].get("id"))
        return Result(dict(result.output, shelfLife=shelf), result.warnings)
    batches, lower, upper, confidence, two_sided, alpha, at = read_batches(root)
    return evaluate(batches, lower, upper, confidence, two_sided, alpha, at)


def all_points(root: dict[str, Any]) -> list[dict[str, Any]]:
    return [{"time": float(p["time"])} for b in root["batches"] for p in b["points"]]


def flag(c: Checker, root: dict[str, Any], field: str, required: bool) -> bool | None:
    value = root.get(field)
    if value is None:
        if required:
            c.fail("MISSING_INPUT", "true or false is needed", field)
        return None
    if not isinstance(value, bool):
        c.fail("INVALID_INPUT", "must be true or false", field)
        return None
    return value
