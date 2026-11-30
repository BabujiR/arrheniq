"""q1e.single-regression@1.0.0 (URS-EVA-001, URS-EVA-004). Every number is checked against an independent
calculation: NumPy least squares with the covariance matrix (not the Sxx formulas the algorithm uses), SciPy's t
quantile, and a check that the band meets the limit exactly at the reported crossing. validation/r/ checks the same
datasets against R."""

import json
import math
from decimal import Decimal
from pathlib import Path

import numpy as np
import pytest
from scipy import stats

from arrheniq_stats import algorithms, canonical  # noqa: F401
from arrheniq_stats.registry import AlgorithmError, find

RUN = find("q1e.single-regression@1.0.0").run
DATASETS = json.loads((Path(__file__).parent.parent / "validation" / "datasets" / "single_regression.json")
                      .read_text(encoding="utf-8"), parse_float=Decimal)["datasets"]


def reference(inp):
    """Independent: ordinary least squares as a linear model with its covariance matrix."""
    x = np.array([float(p["time"]) for p in inp["points"]])
    y = np.array([float(p["value"]) for p in inp["points"]])
    X = np.column_stack([np.ones_like(x), x])
    beta, *_ = np.linalg.lstsq(X, y, rcond=None)
    resid = y - X @ beta
    df = len(x) - 2
    mse = resid @ resid / df
    cov = mse * np.linalg.inv(X.T @ X)
    conf = float(inp.get("confidence", Decimal("0.95")))
    two = "lowerLimit" in inp and "upperLimit" in inp
    t = stats.t.ppf(1 - (1 - conf) / 2 if two else conf, df)
    return beta, cov, mse, t, x, y


@pytest.mark.urs("URS-EVA-001")
@pytest.mark.parametrize("ds", DATASETS, ids=[d["id"] for d in DATASETS])
def test_fit_and_band_match_an_independent_calculation(ds):
    inp = ds["input"]
    out = RUN(inp).output
    beta, cov, mse, t, x, y = reference(inp)
    assert out["intercept"] == pytest.approx(beta[0], rel=1e-10, abs=1e-12)
    assert out["slope"] == pytest.approx(beta[1], rel=1e-10, abs=1e-12)
    assert out["interceptSe"] == pytest.approx(math.sqrt(cov[0, 0]), rel=1e-9)
    assert out["slopeSe"] == pytest.approx(math.sqrt(cov[1, 1]), rel=1e-9)
    assert out["residualSd"] == pytest.approx(math.sqrt(mse), rel=1e-9)
    assert out["t"] == pytest.approx(t, rel=1e-12)
    ss_tot = ((y - y.mean()) ** 2).sum()
    assert out["rSquared"] == pytest.approx(1 - mse * (len(x) - 2) / ss_tot, rel=1e-9)
    for row in out["band"]:
        v = np.array([1.0, row["time"]])
        fitted = v @ beta
        half = t * math.sqrt(v @ cov @ v)
        assert row["fitted"] == pytest.approx(fitted, rel=1e-10, abs=1e-10)
        assert row["lower"] == pytest.approx(fitted - half, rel=1e-9, abs=1e-9)
        assert row["upper"] == pytest.approx(fitted + half, rel=1e-9, abs=1e-9)


@pytest.mark.urs("URS-EVA-001")
@pytest.mark.parametrize("ds", DATASETS, ids=[d["id"] for d in DATASETS])
def test_the_band_meets_the_limit_at_the_crossing(ds):
    inp = ds["input"]
    out = RUN(inp).output
    beta, cov, _, t, _, _ = reference(inp)

    def band(x0, side):
        v = np.array([1.0, x0])
        return v @ beta + side * t * math.sqrt(v @ cov @ v)

    for key, side, limit_key in (("lower", -1, "lowerLimit"), ("upper", 1, "upperLimit")):
        c = out["crossings"].get(key)
        if c is None or c["status"] != "CROSSES":
            continue
        limit = float(inp[limit_key])
        assert band(c["time"], side) == pytest.approx(limit, abs=1e-9)
        # inside just before, outside just after
        assert side * (band(c["time"] - 1e-3, side) - limit) < 0 < side * (band(c["time"] + 1e-3, side) - limit)


def test_expected_outcomes_of_the_reference_datasets():
    shelf = {d["id"]: RUN(d["input"]).output["shelfLife"] for d in DATASETS}
    assert shelf["assay-decreasing"]["status"] == "CROSSES" and shelf["assay-decreasing"]["limit"] == "LOWER"
    assert 30 < shelf["assay-decreasing"]["time"] < 40
    assert shelf["assay-one-sided"]["time"] > shelf["assay-decreasing"]["time"], "one-sided: narrower band"
    assert shelf["impurity-increasing"]["limit"] == "UPPER"
    assert shelf["stable-far-crossing"]["time"] > 100, "the band widens: a limit is met eventually"
    assert shelf["no-crossing"] == {"status": "NO_CROSSING", "time": None, "limit": None}
    assert shelf["fails-at-start"]["status"] == "FAILS_AT_START"
    assert RUN(DATASETS[0]["input"]).output["bounds"] == "TWO_SIDED"
    assert RUN(DATASETS[1]["input"]).output["bounds"] == "ONE_SIDED"


def test_the_default_band_is_every_month_to_72_like_estar():
    out = RUN(DATASETS[0]["input"]).output
    assert [r["time"] for r in out["band"]] == [float(m) for m in range(73)]
    assert out["band"][0]["withinSpec"] and not out["band"][72]["withinSpec"]


def test_bounds_can_be_chosen():
    inp = dict(DATASETS[0]["input"], bounds="ONE_SIDED")
    assert RUN(inp).output["t"] == pytest.approx(stats.t.ppf(0.95, 4))


@pytest.mark.urs("URS-EVA-004")
@pytest.mark.parametrize("inp, code, field", [
    ({"points": [{"time": 0, "value": 1}, {"time": 3, "value": 2}], "lowerLimit": 0}, "INSUFFICIENT_DATA", "points"),
    ({"points": [{"time": 3, "value": 1}, {"time": 3, "value": 2}, {"time": 3, "value": 3}], "lowerLimit": 0},
     "INSUFFICIENT_DATA", "points"),
    ({"points": [{"time": 0, "value": 1}, {"time": 3, "value": 2}, {"time": 6, "value": 3}]}, "MISSING_LIMIT",
     "lowerLimit"),
    ({"points": [{"time": -1, "value": 1}, {"time": 3, "value": 2}, {"time": 6, "value": 3}], "lowerLimit": 0},
     "INVALID_INPUT", "points[0].time"),
    ({"points": [{"time": 0, "value": 1}, {"time": 3, "value": 2}, {"time": 6, "value": 3}], "lowerLimit": 5,
      "upperLimit": 4}, "INVALID_INPUT", "lowerLimit"),
    ({"points": [{"time": 0, "value": 1}, {"time": 3, "value": 2}, {"time": 6, "value": 3}], "lowerLimit": 0,
      "confidence": 1}, "INVALID_INPUT", "confidence"),
])
def test_insufficient_or_invalid_data_is_refused(inp, code, field):
    with pytest.raises(AlgorithmError) as e:
        RUN(canonical.parse(json.dumps(inp)))
    assert (code, field) in {(i.code, i.field) for i in e.value.issues}


def test_identical_values_give_a_warning_not_an_error():
    result = RUN({"points": [{"time": Decimal(t), "value": Decimal(99)} for t in (0, 3, 6)],
                  "lowerLimit": Decimal(95)})
    assert result.output["rSquared"] is None and result.output["residualSd"] == 0
    assert [w.code for w in result.warnings] == ["NO_VARIATION"]
    assert result.output["shelfLife"]["status"] == "NO_CROSSING"
