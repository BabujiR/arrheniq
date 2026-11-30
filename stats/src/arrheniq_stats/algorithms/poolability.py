"""Multi-batch regression with ICH Q1E poolability (URS-EVA-002, URS-EVA-004; eSTAR calculations.md §3).

Batches are compared by analysis of covariance, as in the FDA approach that eSTAR ported:

* separate lines per batch (SSE_sep, df N − 2k), common slope with batch intercepts (SSE_cs, df N − k − 1), one
  line for all (SSE_pool, df N − 2);
* equality of slopes: F = [(SSE_cs − SSE_sep)/(k − 1)] / [SSE_sep/(N − 2k)];
* equality of intercepts (given a common slope): F = [(SSE_pool − SSE_cs)/(k − 1)] / [SSE_cs/(N − k − 1)];
* at significance level α (default 0.25, ICH Q1E): slopes differ (p ≤ α) → SEPARATE; slopes equal but intercepts
  differ → COMMON_SLOPE; both equal → POOLED.

Each batch's confidence band comes from the chosen model: its line, the model's residual mean square and degrees of
freedom (for SEPARATE the residual mean square of all batches together, as in the FDA approach and eSTAR), n and x̄
of the batch (all data for POOLED) and Sxx of the batch (Σ Sxx for COMMON_SLOPE, all data for POOLED). The crossing of
each limit is solved exactly per batch; the shelf-life estimate is the earliest crossing over the batches (the worst
batch), naming the batch and the limit.

Input::

    {"batches": [{"id": "P-2611", "points": [{"time": 0, "value": 100.1}, ...]}, ...],
     "lowerLimit": 95, "upperLimit": 105, "confidence": 0.95, "bounds": "ONE_SIDED" | "TWO_SIDED",
     "alpha": 0.25, "at": [0, 3, ...]}

Errors (URS-EVA-004): fewer than 2 batches, a batch with fewer than 2 results or all at one time, too few results
for the separate model (N − 2k < 1), duplicate batch ids, plus the checks of the single regression. Warning: fewer
than 3 batches (ICH Q1E expects at least 3 primary batches).
"""

from __future__ import annotations

import math
from dataclasses import dataclass
from decimal import Decimal
from typing import Any

from scipy import stats

from ..registry import AlgorithmError, Issue, Result, register
from .inputs import Checker
from .regression import DEFAULT_AT, MAX_MONTHS, crossing, shelf_life


@dataclass
class Batch:
    id: str
    x: list[float]
    y: list[float]

    def __post_init__(self) -> None:
        self.n = len(self.x)
        self.mx = math.fsum(self.x) / self.n
        self.my = math.fsum(self.y) / self.n
        self.sxx = math.fsum((v - self.mx) ** 2 for v in self.x)
        self.sxy = math.fsum((u - self.mx) * (v - self.my) for u, v in zip(self.x, self.y))
        self.syy = math.fsum((v - self.my) ** 2 for v in self.y)
        self.slope = self.sxy / self.sxx
        self.intercept = self.my - self.slope * self.mx


def sse(x: list[float], y: list[float], line) -> float:
    return math.fsum((v - line(u)) ** 2 for u, v in zip(x, y))


def f_test(extra: float, extra_df: int, residual: float, residual_df: int, warnings: list[Issue],
           name: str) -> dict[str, Any]:
    """F = (extra/extra_df)/(residual/residual_df) and its upper-tail p; a perfect fit is handled explicitly."""
    extra = max(extra, 0.0)                 # rounding can make a difference of equal sums slightly negative
    if residual == 0:
        warnings.append(Issue("PERFECT_FIT", f"the {name} test has no residual variation"))
        return {"f": None, "df1": extra_df, "df2": residual_df, "p": 1.0 if extra == 0 else 0.0}
    f = (extra / extra_df) / (residual / residual_df)
    return {"f": f, "df1": extra_df, "df2": residual_df, "p": float(stats.f.sf(f, extra_df, residual_df))}


@register("q1e.poolability", "1.0.0",
          "Multi-batch regression with ICH Q1E poolability (slopes, then intercepts) and shelf-life crossing",
          ("URS-EVA-002", "URS-EVA-004"))
def poolability(data: Any) -> Result:
    batches, lower, upper, confidence, two_sided, alpha, at = read(data)
    return evaluate(batches, lower, upper, confidence, two_sided, alpha, at)


def evaluate(batches: list[Batch], lower, upper, confidence, two_sided, alpha, at) -> Result:
    warnings: list[Issue] = []
    k = len(batches)
    if k < 3:
        warnings.append(Issue("FEW_BATCHES", f"{k} batches: ICH Q1E expects at least 3 primary batches"))
    all_x = [v for b in batches for v in b.x]
    all_y = [v for b in batches for v in b.y]
    n_all = len(all_x)
    pooled = Batch("all", all_x, all_y)
    sum_sxx = math.fsum(b.sxx for b in batches)
    common_slope = math.fsum(b.sxy for b in batches) / sum_sxx

    sse_sep = math.fsum(sse(b.x, b.y, lambda u, b=b: b.intercept + b.slope * u) for b in batches)
    sse_cs = math.fsum(sse(b.x, b.y, lambda u, b=b: b.my + common_slope * (u - b.mx)) for b in batches)
    sse_pool = sse(all_x, all_y, lambda u: pooled.intercept + pooled.slope * u)
    df_sep, df_cs, df_pool = n_all - 2 * k, n_all - k - 1, n_all - 2

    slopes = f_test(sse_cs - sse_sep, k - 1, sse_sep, df_sep, warnings, "slopes")
    intercepts = f_test(sse_pool - sse_cs, k - 1, sse_cs, df_cs, warnings, "intercepts")
    if slopes["p"] <= alpha:
        model = "SEPARATE"
    elif intercepts["p"] <= alpha:
        model = "COMMON_SLOPE"
    else:
        model = "POOLED"

    mse, df = {"SEPARATE": (sse_sep / df_sep, df_sep), "COMMON_SLOPE": (sse_cs / df_cs, df_cs),
               "POOLED": (sse_pool / df_pool, df_pool)}[model]
    level = 1 - (1 - confidence) / 2 if two_sided else confidence
    t = float(stats.t.ppf(level, df))
    k_half = t * math.sqrt(mse)

    fits = []
    for b in batches:
        if model == "SEPARATE":
            slope, intercept, n, mx, sxx = b.slope, b.intercept, b.n, b.mx, b.sxx
        elif model == "COMMON_SLOPE":
            slope, n, mx, sxx = common_slope, b.n, b.mx, sum_sxx
            intercept = b.my - common_slope * b.mx
        else:
            slope, intercept, n, mx, sxx = pooled.slope, pooled.intercept, n_all, pooled.mx, pooled.sxx

        def half(x0: float, n=n, mx=mx, sxx=sxx) -> float:
            return k_half * math.sqrt(1 / n + (x0 - mx) ** 2 / sxx)

        def line(x0: float, slope=slope, intercept=intercept) -> float:
            return intercept + slope * x0

        band = []
        for x0 in at:
            lo, hi = line(x0) - half(x0), line(x0) + half(x0)
            band.append({"time": x0, "fitted": line(x0), "lower": lo, "upper": hi,
                         "withinSpec": (lower is None or lo >= lower) and (upper is None or hi <= upper)})
        crossings: dict[str, Any] = {}
        if lower is not None:
            crossings["lower"] = crossing(lambda x0, line=line, half=half: line(x0) - half(x0) - lower)
        if upper is not None:
            crossings["upper"] = crossing(lambda x0, line=line, half=half: upper - line(x0) - half(x0))
        fits.append({"batch": b.id, "n": b.n, "slope": slope, "intercept": intercept, "band": band,
                     "crossings": crossings, "shelfLife": shelf_life(crossings)})

    overall = worst(fits)
    output = {
        "model": model, "alpha": alpha, "confidence": confidence,
        "bounds": "TWO_SIDED" if two_sided else "ONE_SIDED", "lowerLimit": lower, "upperLimit": upper,
        "tests": {"slopes": slopes, "intercepts": intercepts},
        "residual": {"mse": mse, "df": df, "t": t},
        "sse": {"separate": sse_sep, "commonSlope": sse_cs, "pooled": sse_pool},
        "batches": [{"batch": b.id, "n": b.n, "meanTime": b.mx, "sxx": b.sxx, "slope": b.slope,
                     "intercept": b.intercept} for b in batches],
        "commonSlope": common_slope, "pooledFit": {"slope": pooled.slope, "intercept": pooled.intercept},
        "fits": fits, "shelfLife": overall,
    }
    return Result(output, warnings)


def worst(fits: list[dict[str, Any]]) -> dict[str, Any]:
    """The earliest batch: FAILS_AT_START first, then the earliest crossing; NO_CROSSING only if all are."""
    order = {"FAILS_AT_START": 0, "CROSSES": 1, "NO_CROSSING": 2}

    def key(f):
        s = f["shelfLife"]
        return order[s["status"]], s["time"] if s["time"] is not None else math.inf
    first = min(fits, key=key)
    return dict(first["shelfLife"], batch=first["batch"])


def read(data: Any):
    c = Checker()
    root = c.object(data, "input") or {}
    given = c.array(root.get("batches"), "batches") if root else None
    batches: list[Batch] = []
    ids: set[str] = set()
    for i, raw in enumerate(given or []):
        where = f"batches[{i}]"
        b = c.object(raw, where)
        if b is None:
            continue
        bid = c.text(b.get("id"), f"{where}.id")
        if bid is not None and bid in ids:
            c.fail("INVALID_INPUT", f"the batch {bid!r} is given twice", f"{where}.id")
        ids.add(bid or "")
        points = c.array(b.get("points"), f"{where}.points")
        x, y = [], []
        for j, p in enumerate(points or []):
            point = c.object(p, f"{where}.points[{j}]")
            if point is None:
                continue
            t = c.number(point.get("time"), f"{where}.points[{j}].time")
            v = c.number(point.get("value"), f"{where}.points[{j}].value")
            if t is not None and t < 0:
                c.fail("INVALID_INPUT", "a time can't be negative", f"{where}.points[{j}].time")
                t = None
            if t is not None and v is not None:
                x.append(float(t))
                y.append(float(v))
        if points is not None and len(x) == len(points):
            if len(x) < 2:
                c.fail("INSUFFICIENT_DATA", "a batch needs at least 2 results", f"{where}.points")
            elif len(set(x)) < 2:
                c.fail("INSUFFICIENT_DATA", "all results of the batch are at one time", f"{where}.points")
            elif bid is not None:
                batches.append(Batch(bid, x, y))
    if given is not None and len(given) < 2:
        c.fail("INSUFFICIENT_DATA", "poolability needs at least 2 batches", "batches")
    if given is not None and len(batches) == len(given) >= 2:
        n_all = sum(b.n for b in batches)
        if n_all - 2 * len(batches) < 1:
            c.fail("INSUFFICIENT_DATA", f"{n_all} results for {len(batches)} batches: at least "
                   f"{2 * len(batches) + 1} are needed to compare the slopes", "batches")
    lower, upper, confidence, two_sided, at = read_common(c, root)
    alpha = 0.25
    if root.get("alpha") is not None:
        a = c.number(root.get("alpha"), "alpha")
        if a is not None and not (0 < a < 1):
            c.fail("INVALID_INPUT", "alpha must be between 0 and 1", "alpha")
        elif a is not None:
            alpha = float(a)
    if c.issues:
        raise AlgorithmError(c.issues)
    return batches, lower, upper, confidence, two_sided, alpha, at


def read_common(c: Checker, root: dict[str, Any]):
    """Limits, confidence, bounds and band times, as for the single regression."""
    def limit(field):
        value = root.get(field)
        if value is None:
            return None
        d = c.number(value, field)
        return None if d is None else float(d)

    lower, upper = limit("lowerLimit"), limit("upperLimit")
    if root and root.get("lowerLimit") is None and root.get("upperLimit") is None:
        c.fail("MISSING_LIMIT", "a lower or an upper specification limit is needed", "lowerLimit")
    if lower is not None and upper is not None and lower >= upper:
        c.fail("INVALID_INPUT", "the lower limit must be below the upper limit", "lowerLimit")
    confidence = 0.95
    if root.get("confidence") is not None:
        conf = c.number(root.get("confidence"), "confidence")
        if conf is not None and not (Decimal("0.5") < conf < 1):
            c.fail("INVALID_INPUT", "the confidence level must be between 0.5 and 1", "confidence")
        elif conf is not None:
            confidence = float(conf)
    bounds = root.get("bounds")
    if bounds is not None and bounds not in ("ONE_SIDED", "TWO_SIDED"):
        c.fail("INVALID_INPUT", "bounds must be ONE_SIDED or TWO_SIDED", "bounds")
    at = DEFAULT_AT
    if root.get("at") is not None:
        given = c.array(root.get("at"), "at")
        at = []
        if given is not None and (not given or len(given) > 2000):
            c.fail("INVALID_INPUT", "between 1 and 2000 times", "at")
        for i, a in enumerate(given or []):
            v = c.number(a, f"at[{i}]")
            if v is not None and not (0 <= v <= Decimal(MAX_MONTHS)):
                c.fail("INVALID_INPUT", f"a time between 0 and {MAX_MONTHS:g} months", f"at[{i}]")
            elif v is not None:
                at.append(float(v))
    two_sided = (bounds == "TWO_SIDED") if bounds is not None else (lower is not None and upper is not None)
    return lower, upper, confidence, two_sided, at
