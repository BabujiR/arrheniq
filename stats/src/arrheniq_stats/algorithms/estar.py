"""eSTAR parity mode (URS-EVA-010; calculations.md §2, §3): eSTAR's own regression calculations, transcribed
operation by operation from ``SingleRegression`` and ``MultipleRegression`` (EAPharmics, Java), so that migrated
studies show the numbers eSTAR showed, with the differences to ArrheniQ's corrected algorithms documented.

How it is reproduced:

* eSTAR computes in ``java.math.BigDecimal`` with ``MathContext(13, HALF_UP)``: every ``add``, ``subtract``,
  ``multiply`` and ``divide`` with that context rounds to 13 significant digits half up; Python's ``decimal`` with a
  13-digit ROUND_HALF_UP context does the same, operation for operation (:class:`Java`). Operations eSTAR performs
  without the context are exact; ``new BigDecimal(double, mc)`` rounds the double's exact binary value to 13 digits;
  ``doubleValue()`` and ``Math.sqrt`` are correctly rounded on both sides.
* The single regression's slope uses ``divide(divisor, ROUND_HALF_UP)``, which keeps the *dividend's scale* (the
  precision loss noted in calculations.md §2), reproduced exactly; the multiple regression divides with the
  13-digit context.
* t is eSTAR's one-sided 95 % quantile ``|T⁻¹(0.05; df)|`` whatever the limits (commons-math's numerical inverse
  differs from SciPy's exact quantile by less than 2·10⁻¹⁰ relative, so bands agree to about 10⁻⁹); F p-values from
  SciPy (agree with commons-math to 10⁻¹⁴).
* Times are whole months (eSTAR's interval is an int); the bands are the 73 months 0 … 72 with eSTAR's “ok” / “*”
  flag; eSTAR's shelf life is the last month of the uninterrupted run of “ok” from month 0 (what its single
  regression report shows); for several batches the user read the worst batch, reproduced as the minimum.
* Where eSTAR swallowed an exception, the same silent value is produced (t = 0 for too few degrees of freedom,
  p = 0 for a failed F) and a warning names it; where eSTAR would have failed with an exception, the engine refuses
  with ESTAR_WOULD_FAIL.

Checked against the eSTAR Java code itself: ``validation/legacy/`` runs ``SingleRegression`` /
``MultipleRegression`` on the parity datasets and ``tests/test_estar.py`` compares.
"""

from __future__ import annotations

import math
from decimal import ROUND_HALF_UP, Context, Decimal, InvalidOperation, DivisionByZero
from typing import Any

from scipy import stats

from ..registry import AlgorithmError, Issue, Result, register
from .inputs import Checker

MONTHS = 73


class Java:
    """``BigDecimal`` arithmetic as eSTAR uses it."""

    mc = Context(prec=13, rounding=ROUND_HALF_UP, Emax=999999, Emin=-999999)
    exact = Context(prec=400, rounding=ROUND_HALF_UP, Emax=999999, Emin=-999999)

    @classmethod
    def of_double(cls, d: float) -> Decimal:              # new BigDecimal(double, mc)
        if not math.isfinite(d):
            raise ArithmeticError("new BigDecimal(NaN or infinity)")
        return cls.mc.plus(Decimal(d))

    @staticmethod
    def exact_double(d: float) -> Decimal:                 # new BigDecimal(double)
        if not math.isfinite(d):
            raise ArithmeticError("new BigDecimal(NaN or infinity)")
        return Decimal(d)

    @classmethod
    def add(cls, a, b): return cls.mc.add(a, b)

    @classmethod
    def sub(cls, a, b): return cls.mc.subtract(a, b)

    @classmethod
    def mul(cls, a, b): return cls.mc.multiply(a, b)

    @classmethod
    def div(cls, a, b):
        if b == 0:
            raise ArithmeticError("BigDecimal divide by zero")
        return cls.mc.divide(a, b)

    @classmethod
    def xadd(cls, a, b): return cls.exact.add(a, b)

    @classmethod
    def xsub(cls, a, b): return cls.exact.subtract(a, b)

    @classmethod
    def xmul(cls, a, b): return cls.exact.multiply(a, b)

    @classmethod
    def div_scale(cls, a, b, scale: int):                 # a.divide(b, scale, ROUND_HALF_UP)
        if b == 0:
            raise ArithmeticError("BigDecimal divide by zero")
        return cls.exact.divide(a, b).quantize(Decimal(1).scaleb(-scale), rounding=ROUND_HALF_UP,
                                               context=cls.exact)

    @classmethod
    def div_keep_scale(cls, a, b):                        # a.divide(b, ROUND_HALF_UP): the dividend's scale
        return cls.div_scale(a, b, -a.as_tuple().exponent)


def getSum(values):
    total = Decimal(0)
    for v in values:
        if v is not None:
            total = Java.add(total, v)
    return total


def getAverage(values):
    total, n = Decimal(0), 0
    for v in values:
        if v is not None:
            total = Java.add(total, v)
            n += 1
    return Java.div(total, Decimal(n))


def getStandardDeviation(values):
    average = getAverage(values)
    return [None if v is None else Java.sub(v, average) for v in values]


def getDEVSQ(values):
    total = Decimal(0)
    for s in getStandardDeviation(values):
        if s is not None:
            total = Java.add(total, Java.mul(s, s))
    return total


def getCOVAR(values1, values2):
    sd1, sd2 = getStandardDeviation(values1), getStandardDeviation(values2)
    total, n = Decimal(0), 0
    for i in range(len(values1)):
        if sd1[i] is not None and i < len(values2) and sd2[i] is not None:
            total = Java.add(total, Java.mul(sd1[i], sd2[i]))
            n += 1
    return Java.div(total, Decimal(n))


class BatchData:
    def __init__(self, batch: str, points: list[tuple[int, float]], single: bool):
        self.batch = batch
        self.n = len(points)
        self.intervals_int = [t for t, _ in points]
        intervals = [Decimal(t) for t, _ in points]
        data = [Java.of_double(v) for _, v in points]
        self.data = data
        self.sum_intervals = int(getSum(intervals))
        self.sum_data = getSum(data)
        self.devsq_intervals = getDEVSQ(intervals)
        covar = getCOVAR(intervals, data)
        self.covar = Java.xmul(covar, Decimal(self.n))
        self.devsq_data = getDEVSQ(data)
        exp1 = Java.div_scale(Java.xmul(self.covar, self.covar), self.devsq_intervals, 13)
        self.syprim = Java.sub(self.devsq_data, exp1)
        self.dfe = self.n - 2
        self.slope = (Java.div_keep_scale(self.covar, self.devsq_intervals) if single
                      else Java.div(self.covar, self.devsq_intervals))
        self.xbar = Java.div(Decimal(self.sum_intervals), Decimal(self.n))
        self.intercept1 = Java.sub(Java.div(self.sum_data, Decimal(self.n)), Java.mul(self.slope, self.xbar))
        self.intercept2 = Decimal(0)

    def data_for_interval(self, i: int) -> float | None:
        for t, d in zip(self.intervals_int, self.data):
            if t == i:
                return float(d)
        return None


def ok_flag(lower_band: float, upper_band: float, lower: float | None, upper: float | None) -> str:
    """RegressionDataVO.calculateOkFlag."""
    if upper is not None and lower is not None:
        return "ok" if lower_band >= lower and upper_band <= upper else "*"
    if lower is not None:
        return "ok" if lower_band >= lower else "*"
    if upper is not None:
        return "ok" if upper_band <= upper else "*"
    return "*"


def t_one_sided(df: float, warnings: list[Issue]) -> Decimal:
    """``new BigDecimal(-TDistributionImpl(df).inverseCumulativeProbability(0.05), mc)``; 0 when eSTAR's call threw."""
    if df <= 0:
        warnings.append(Issue("ESTAR_ZERO_T", f"{df:g} degrees of freedom: eSTAR used t = 0 (a band of no width)"))
        return Decimal(0)
    return Java.of_double(float(stats.t.ppf(0.95, df)))


def estar_shelf_life(rows: list[dict[str, Any]]) -> int | None:
    """SingleRegression.getSingleRegressionReportData: the last month of the run of "ok" from month 0."""
    shelf = None
    for i, r in enumerate(rows):
        if r["okFlag"] == "ok":
            shelf = i
        else:
            break
    return shelf


# ---------------------------------------------------------------------------------------------- single regression

@register("estar.single-regression", "1.0.0",
          "eSTAR parity: SingleRegression (13-digit BigDecimal, one-sided t, months 0-72, ok flags)",
          ("URS-EVA-010",))
def estar_single(data: Any) -> Result:
    batches, lower, upper = read(data, single=True)
    warnings: list[Issue] = []
    try:
        return Result(single(batches[0], lower, upper, warnings), warnings)
    except (ArithmeticError, InvalidOperation, DivisionByZero) as e:
        raise AlgorithmError([Issue("ESTAR_WOULD_FAIL", f"eSTAR's calculation fails on this data: {e}")]) from e


def single(points: tuple[str, list[tuple[int, float]]], lower, upper, warnings) -> dict[str, Any]:
    b = BatchData(points[0], points[1], single=True)
    mse = Java.div(b.syprim, Decimal(b.dfe))
    tinv = t_one_sided(b.dfe, warnings)
    t_sqrt_mse = Java.of_double(math.sqrt(float(mse)) * float(tinv)) if float(mse) >= 0 else _nan()
    rows = []
    for i in range(MONTHS):
        regression = Java.add(Java.mul(b.slope, Decimal(i)), b.intercept1)
        val1 = Java.sub(b.xbar, Decimal(i))
        val1 = Java.div(Java.mul(val1, val1), b.devsq_intervals)
        val1 = Java.add(val1, Java.div(Decimal(1), Decimal(b.n)))
        val1 = Java.of_double(math.sqrt(float(val1)))
        half = Java.mul(t_sqrt_mse, val1)
        lo, hi = float(Java.sub(regression, half)), float(Java.add(regression, half))
        rows.append({"month": i, "regression": float(regression), "lowerBand": lo, "upperBand": hi,
                     "okFlag": ok_flag(lo, hi, lower, upper)})
    return {"batches": [{"batch": b.batch, "slope": float(b.slope), "intercept": float(b.intercept1),
                         "rSquared": r_squared(b, points[1], rows), "rows": rows,
                         "shelfLife": estar_shelf_life(rows)}],
            "t": float(tinv), "mse": float(mse), "shelfLife": estar_shelf_life(rows)}


def r_squared(b: BatchData, points, rows) -> float:
    """eSTAR's R²: the squared correlation of the data with the regression at the data's months."""
    sa = sb = sab = sa2 = sb2 = Decimal(0)
    n = 0
    for t, _ in points:
        if t >= MONTHS:
            continue
        row = rows[t]
        a, reg = b.data_for_interval(t), row["regression"]
        sa = Java.xadd(sa, Java.exact_double(a))
        sb = Java.add(sb, Java.exact_double(reg))
        sab = Java.add(sab, Java.exact_double(a * reg))
        sa2 = Java.add(sa2, Java.exact_double(a * a))
        sb2 = Java.add(sb2, Java.exact_double(reg * reg))
        n += 1
    size = Decimal(n)
    numer = Java.xsub(Java.xmul(sab, size), Java.xmul(sa, sb))
    l1 = Java.sub(Java.mul(sa2, size), Java.mul(sa, sa))
    l2 = Java.sub(Java.mul(sb2, size), Java.mul(sb, sb))
    denom = Java.of_double(math.sqrt(float(Java.mul(l1, l2))))
    r = Java.div(numer, denom)
    return float(Java.xmul(r, r))


# -------------------------------------------------------------------------------------------- multiple regression

@register("estar.multiple-regression", "1.0.0",
          "eSTAR parity: MultipleRegression (FDA ANCOVA at 0.25, 13-digit BigDecimal, one-sided t, months 0-72)",
          ("URS-EVA-010",))
def estar_multiple(data: Any) -> Result:
    batches, lower, upper = read(data, single=False)
    warnings: list[Issue] = []
    try:
        return Result(multiple(batches, lower, upper, warnings), warnings)
    except (ArithmeticError, InvalidOperation, DivisionByZero) as e:
        raise AlgorithmError([Issue("ESTAR_WOULD_FAIL", f"eSTAR's calculation fails on this data: {e}")]) from e


def multiple(batches_in, lower, upper, warnings, graph_to: float = 0.25) -> dict[str, Any]:
    results = [BatchData(bid, pts, single=False) for bid, pts in batches_in]
    k = len(results)
    swg_devsq = swg_covar = swg_devsq_data = None
    n_all, sum_intervals_all, sum_data_all = 0, 0, None
    all_intervals, all_data = [], []
    for b, (_, pts) in zip(results, batches_in):
        all_intervals += [Decimal(t) for t, _ in pts]
        all_data += b.data
        swg_devsq = b.devsq_intervals if swg_devsq is None else Java.add(swg_devsq, b.devsq_intervals)
        swg_covar = b.covar if swg_covar is None else Java.add(swg_covar, b.covar)
        swg_devsq_data = b.devsq_data if swg_devsq_data is None else Java.add(swg_devsq_data, b.devsq_data)
        n_all += b.n
        sum_intervals_all += b.sum_intervals
        sum_data_all = b.sum_data if sum_data_all is None else Java.add(sum_data_all, b.sum_data)

    swg_syprim = Java.sub(swg_devsq_data, Java.div(Java.mul(swg_covar, swg_covar), swg_devsq))
    swg_slope = Java.div(swg_covar, swg_devsq)

    all_devsq = getDEVSQ(all_intervals)
    all_covar = Java.xmul(getCOVAR(all_intervals, all_data), Decimal(n_all))
    all_devsq_data = getDEVSQ(all_data)
    all_syprim = Java.sub(all_devsq_data, Java.div(Java.xmul(all_covar, all_covar), all_devsq))
    all_dfe = n_all - 2
    all_slope = Java.div(all_covar, all_devsq)
    all_xbar = Java.div(Decimal(sum_intervals_all), Decimal(n_all))
    all_intercept = Java.sub(Java.div(sum_data_all, Decimal(len(all_intervals))), Java.mul(all_slope, all_xbar))

    sum_syprim = Decimal(0)
    for b in results:
        b.intercept2 = Java.sub(Java.div(b.sum_data, Decimal(b.n)), Java.xmul(swg_slope, b.xbar))
        sum_syprim = Java.add(sum_syprim, b.syprim)
    diff1 = Java.sub(swg_syprim, sum_syprim)
    diff2 = Java.sub(all_syprim, swg_syprim)
    df1, df2 = n_all - 2 * k, k - 1
    if df1 <= 0 or df2 <= 0:
        raise ArithmeticError(f"FDistributionImpl({df1}, {df2})")     # thrown outside eSTAR's try
    ms1 = Java.div(sum_syprim, Decimal(df1))
    ms2 = Java.div(diff1, Decimal(df2))
    f_slopes = Java.div(ms2, ms1)
    p_slopes = p_value(f_slopes, df2, df1, warnings, "slopes")
    expt4 = Java.div(Java.xadd(sum_syprim, diff1), Decimal(df1 + df2))
    f_intercepts = Java.div(Java.div(diff2, Decimal(df2)), expt4)
    p_intercepts = p_value(f_intercepts, df2, df1 + df2, warnings, "intercepts")

    ps, pi = float(p_slopes), float(p_intercepts)
    if ps > graph_to and pi > graph_to:
        model, mse, df = "POOLED", Java.div(all_syprim, Decimal(all_dfe)), all_dfe
    elif ps <= graph_to:
        model, mse, df = "SEPARATE", ms1, df1
    else:
        model, mse, df = "COMMON_SLOPE", Java.div(Java.add(sum_syprim, diff1), Decimal(df1 + df2)), df1 + df2
    tinv = t_one_sided(df, warnings)
    t_sqrt_mse = Java.exact_double(math.sqrt(float(mse)) * float(tinv)) if float(mse) >= 0 else _nan()

    out_batches = []
    for b in results:
        slope = {"POOLED": all_slope, "COMMON_SLOPE": swg_slope, "SEPARATE": b.slope}[model]
        intercept = {"POOLED": all_intercept, "COMMON_SLOPE": b.intercept2, "SEPARATE": b.intercept1}[model]
        n = n_all if model == "POOLED" else b.n
        xbar = all_xbar if model == "POOLED" else b.xbar
        sxx = {"POOLED": all_devsq, "COMMON_SLOPE": swg_devsq, "SEPARATE": b.devsq_intervals}[model]
        rows = []
        for i in range(MONTHS):
            regression = float(Java.add(Java.mul(slope, Decimal(i)), intercept))
            e3 = Java.div(Decimal(1), Decimal(n))
            s = Java.sub(xbar, Decimal(i))
            s = Java.div(Java.mul(s, s), sxx)
            e3 = Java.of_double(math.sqrt(float(Java.add(e3, s))))
            half = Java.mul(t_sqrt_mse, e3)
            reg = Java.of_double(regression)
            lo, hi = float(Java.sub(reg, half)), float(Java.add(reg, half))
            rows.append({"month": i, "regression": regression, "lowerBand": lo, "upperBand": hi,
                         "okFlag": ok_flag(lo, hi, lower, upper)})
        out_batches.append({"batch": b.batch, "rows": rows, "shelfLife": estar_shelf_life(rows)})
    lives = [b["shelfLife"] for b in out_batches]
    return {"model": model, "pSlopes": ps, "pIntercepts": pi, "fSlopes": float(f_slopes),
            "fIntercepts": float(f_intercepts), "alpha": graph_to, "t": float(tinv), "df": df, "mse": float(mse),
            "batches": out_batches,
            "shelfLife": None if any(v is None for v in lives) else min(lives)}


def p_value(f: Decimal, df_num: int, df_den: int, warnings: list[Issue], name: str) -> Decimal:
    """``ONE.subtract(new BigDecimal(FDistributionImpl(num, den).cumulativeProbability(f), mc), mc)``; 0 if it threw."""
    value = float(f)
    if not math.isfinite(value):
        warnings.append(Issue("ESTAR_ZERO_P", f"the {name} F is not finite: eSTAR used p = 0"))
        return Decimal(0)
    cdf = 0.0 if value <= 0 else float(stats.f.cdf(value, df_num, df_den))
    return Java.sub(Decimal(1), Java.of_double(cdf))


def _nan() -> Decimal:
    raise ArithmeticError("Math.sqrt of a negative mean square")


# -------------------------------------------------------------------------------------------------------- input

def read(data: Any, single: bool):
    """{"batches": [{"id", "points": [{"time": whole months, "value"}]}], "lowerLimit", "upperLimit"}; one batch
    for the single regression."""
    c = Checker()
    root = c.object(data, "input") or {}
    given = c.array(root.get("batches"), "batches") if root else None
    batches: list[tuple[str, list[tuple[int, float]]]] = []
    for i, raw in enumerate(given or []):
        where = f"batches[{i}]"
        b = c.object(raw, where)
        if b is None:
            continue
        bid = c.text(b.get("id"), f"{where}.id")
        points = c.array(b.get("points"), f"{where}.points")
        pts: list[tuple[int, float]] = []
        for j, p in enumerate(points or []):
            point = c.object(p, f"{where}.points[{j}]")
            if point is None:
                continue
            t = c.number(point.get("time"), f"{where}.points[{j}].time")
            v = c.number(point.get("value"), f"{where}.points[{j}].value")
            if t is not None and (t < 0 or t != t.to_integral_value()):
                c.fail("INVALID_INPUT", "eSTAR's times are whole months (0 or more)", f"{where}.points[{j}].time")
                t = None
            if t is not None and v is not None:
                pts.append((int(t), float(v)))
        if points is not None and len(pts) == len(points):
            if len(pts) < 2 or len({t for t, _ in pts}) < 2:
                c.fail("INSUFFICIENT_DATA", "eSTAR needs at least two different months per batch",
                       f"{where}.points")
            elif bid is not None:
                batches.append((bid, pts))
    if given is not None:
        if single and len(given) != 1:
            c.fail("INVALID_INPUT", "the single regression takes exactly one batch", "batches")
        if not single and len(given) < 2:
            c.fail("INSUFFICIENT_DATA", "the multiple regression needs at least 2 batches", "batches")

    def limit(field):
        value = root.get(field)
        if value is None:
            return None
        d = c.number(value, field)
        return None if d is None else float(d)

    lower, upper = limit("lowerLimit"), limit("upperLimit")
    if c.issues:
        raise AlgorithmError(c.issues)
    return batches, lower, upper
