"""Single-batch linear regression for shelf life (ICH Q1E; URS-EVA-001, URS-EVA-004; eSTAR calculations.md §2).

One batch's reportable results against time are fitted with a straight line by least squares. The confidence band
for the mean, ŷ(x) ± t·s·√(1/n + (x − x̄)²/Sxx), is compared with the specification limits; the shelf-life estimate
is the first time at which the band meets a limit, solved exactly (eSTAR only tabulated whole months and left the
reading to the user).

Input::

    {"points": [{"time": 0, "value": 100.2}, {"time": 3, "value": 99.8}, ...],   # time in months
     "lowerLimit": 95, "upperLimit": 105,          # at least one
     "confidence": 0.95,                           # optional, default 0.95
     "bounds": "ONE_SIDED" | "TWO_SIDED",          # optional, see below
     "at": [0, 3, 6, ...]}                         # optional band times, default every month 0 … 72

``bounds``: ICH Q1E uses a one-sided 95 % limit for an attribute that only moves one way (one specification limit)
and two-sided 95 % limits when it could move either way; the default follows that: ONE_SIDED with one limit,
TWO_SIDED with both. eSTAR always used the one-sided t with both limits (parity mode, S5.4).

Output: the fit (``slope``, ``intercept`` and their standard errors, ``residualSd``, ``rSquared``, ``n``, ``df``,
``meanTime``, ``sxx``, ``t``), the ``band`` at each requested time (fitted, lower, upper, within the
specification), the ``crossings`` of each limit, and the ``shelfLife``: the earliest crossing (``time`` in months,
``limit`` LOWER or UPPER, ``status`` CROSSES), or ``NO_CROSSING`` when the band doesn't reach a limit within 1200
months, or ``FAILS_AT_START`` when the band is already outside at time 0. The extrapolation limits of ICH Q1E
(how far beyond the data a shelf life may be claimed) are applied by the shelf-life evaluation (S5.3), not here.

Errors (never silent defaults, URS-EVA-004): fewer than 3 points, all points at one time, no limit, limits in the
wrong order, negative times, a confidence level outside (0.5, 1).
"""

from __future__ import annotations

import math
from decimal import Decimal
from typing import Any, Callable

from scipy import optimize, stats

from ..registry import AlgorithmError, Issue, Result, register
from .inputs import Checker

MAX_MONTHS = 1200.0
DEFAULT_AT = [float(m) for m in range(0, 73)]


@register("q1e.single-regression", "1.0.0",
          "Single-batch linear regression with confidence band and shelf-life crossing (ICH Q1E)",
          ("URS-EVA-001", "URS-EVA-004"))
def single_regression(data: Any) -> Result:
    x, y, lower, upper, confidence, two_sided, at = _read(data)
    fit = fit_line(x, y)
    warnings: list[Issue] = []
    if fit.syy == 0:
        warnings.append(Issue("NO_VARIATION", "all values are equal: R² is undefined and the band has no width"))
    level = 1 - (1 - confidence) / 2 if two_sided else confidence
    t = float(stats.t.ppf(level, fit.df))
    k = t * fit.s

    def half(x0: float) -> float:
        return k * math.sqrt(1 / fit.n + (x0 - fit.mean_x) ** 2 / fit.sxx)

    band = []
    for x0 in at:
        yhat = fit.intercept + fit.slope * x0
        lo, hi = yhat - half(x0), yhat + half(x0)
        within = (lower is None or lo >= lower) and (upper is None or hi <= upper)
        band.append({"time": x0, "fitted": yhat, "lower": lo, "upper": hi, "withinSpec": within})

    crossings: dict[str, Any] = {}
    if lower is not None:
        crossings["lower"] = _crossing(lambda x0: fit.intercept + fit.slope * x0 - half(x0) - lower)
    if upper is not None:
        crossings["upper"] = _crossing(lambda x0: upper - (fit.intercept + fit.slope * x0 + half(x0)))
    shelf = _shelf_life(crossings)

    output = {
        "n": fit.n, "df": fit.df, "slope": fit.slope, "intercept": fit.intercept, "slopeSe": fit.slope_se,
        "interceptSe": fit.intercept_se, "residualSd": fit.s, "rSquared": fit.r_squared, "meanTime": fit.mean_x,
        "sxx": fit.sxx, "confidence": confidence, "bounds": "TWO_SIDED" if two_sided else "ONE_SIDED", "t": t,
        "lowerLimit": lower, "upperLimit": upper, "band": band, "crossings": crossings, "shelfLife": shelf,
    }
    return Result(output, warnings)


class Fit:
    """Least-squares line through (x, y); residuals summed directly, not as Syy − Sxy²/Sxx (no cancellation)."""

    def __init__(self, x: list[float], y: list[float]):
        self.n = n = len(x)
        self.df = n - 2
        self.mean_x = mx = math.fsum(x) / n
        my = math.fsum(y) / n
        self.sxx = math.fsum((xi - mx) ** 2 for xi in x)
        sxy = math.fsum((xi - mx) * (yi - my) for xi, yi in zip(x, y))
        self.syy = math.fsum((yi - my) ** 2 for yi in y)
        self.slope = sxy / self.sxx
        self.intercept = my - self.slope * mx
        sse = math.fsum((yi - (self.intercept + self.slope * xi)) ** 2 for xi, yi in zip(x, y))
        self.s = math.sqrt(sse / self.df)
        self.slope_se = self.s / math.sqrt(self.sxx)
        self.intercept_se = self.s * math.sqrt(1 / n + mx ** 2 / self.sxx)
        self.r_squared = None if self.syy == 0 else 1 - sse / self.syy


def fit_line(x: list[float], y: list[float]) -> Fit:
    return Fit(x, y)


def _crossing(margin: Callable[[float], float]) -> dict[str, Any]:
    """The first time ≥ 0 where ``margin`` (band inside the limit when ≥ 0) turns negative. ``margin`` is concave
    (a line minus a convex half-width), so from a non-negative start it crosses zero at most once."""
    start = margin(0.0)
    if start < 0:
        return {"status": "FAILS_AT_START", "time": 0.0}
    hi = 1.0
    while margin(hi) >= 0:
        hi *= 2
        if hi > MAX_MONTHS:
            if margin(MAX_MONTHS) >= 0:
                return {"status": "NO_CROSSING", "time": None}
            hi = MAX_MONTHS
            break
    if start == 0:
        return {"status": "CROSSES", "time": 0.0}
    root = optimize.brentq(margin, 0.0, hi, xtol=1e-12, rtol=4 * 2.220446049250313e-16, maxiter=500)
    return {"status": "CROSSES", "time": float(root)}


def _shelf_life(crossings: dict[str, Any]) -> dict[str, Any]:
    if any(c["status"] == "FAILS_AT_START" for c in crossings.values()):
        side = next(k for k, c in crossings.items() if c["status"] == "FAILS_AT_START")
        return {"status": "FAILS_AT_START", "time": 0.0, "limit": side.upper()}
    crossing = [(c["time"], side) for side, c in crossings.items() if c["status"] == "CROSSES"]
    if not crossing:
        return {"status": "NO_CROSSING", "time": None, "limit": None}
    time, side = min(crossing)
    return {"status": "CROSSES", "time": time, "limit": side.upper()}


def _read(data: Any):
    c = Checker()
    root = c.object(data, "input") or {}
    points = c.array(root.get("points"), "points") if root else None
    x: list[float] = []
    y: list[float] = []
    for i, p in enumerate(points or []):
        point = c.object(p, f"points[{i}]")
        if point is None:
            continue
        t = c.number(point.get("time"), f"points[{i}].time")
        v = c.number(point.get("value"), f"points[{i}].value")
        if t is not None and t < 0:
            c.fail("INVALID_INPUT", "a time can't be negative", f"points[{i}].time")
            t = None
        if t is not None and v is not None:
            x.append(float(t))
            y.append(float(v))
    if points is not None and len(points) < 3:
        c.fail("INSUFFICIENT_DATA", f"at least 3 results are needed for a regression, got {len(points)}", "points")
    elif points is not None and len(x) == len(points) and len(set(x)) < 2:
        c.fail("INSUFFICIENT_DATA", "all results are at one time: the slope can't be estimated", "points")
    lower = _limit(c, root.get("lowerLimit"), "lowerLimit")
    upper = _limit(c, root.get("upperLimit"), "upperLimit")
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
    if c.issues:
        raise AlgorithmError(c.issues)
    two_sided = (bounds == "TWO_SIDED") if bounds is not None else (lower is not None and upper is not None)
    return x, y, lower, upper, confidence, two_sided, at


def _limit(c: Checker, value: Any, field: str) -> float | None:
    if value is None:
        return None
    d = c.number(value, field)
    return None if d is None else float(d)
