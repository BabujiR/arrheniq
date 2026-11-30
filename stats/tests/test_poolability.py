"""q1e.poolability@1.0.0 (URS-EVA-002, URS-EVA-004). The ANCOVA is recomputed independently as three linear models
with design matrices (NumPy least squares): one line, batch intercepts with a common slope, batch intercepts and
slopes; F and p from SciPy; each band from the chosen model's covariance matrix. validation/r/ checks the same
datasets against R's lm and anova."""

import json
import math
from decimal import Decimal
from pathlib import Path

import numpy as np
import pytest
from scipy import stats

from arrheniq_stats import algorithms, canonical  # noqa: F401
from arrheniq_stats.registry import AlgorithmError, find

RUN = find("q1e.poolability@1.0.0").run
DATASETS = json.loads((Path(__file__).parent.parent / "validation" / "datasets" / "poolability.json")
                      .read_text(encoding="utf-8"), parse_float=Decimal)["datasets"]


def design(inp, model):
    batches = inp["batches"]
    rows, y = [], []
    for j, b in enumerate(batches):
        for p in b["points"]:
            x = float(p["time"])
            dummies = [1.0 if i == j else 0.0 for i in range(len(batches))]
            if model == "POOLED":
                rows.append([1.0, x])
            elif model == "COMMON_SLOPE":
                rows.append(dummies + [x])
            else:
                rows.append(dummies + [d * x for d in dummies])
            y.append(float(p["value"]))
    return np.array(rows), np.array(y)


def fit(inp, model):
    X, y = design(inp, model)
    beta, *_ = np.linalg.lstsq(X, y, rcond=None)
    resid = y - X @ beta
    df = len(y) - X.shape[1]
    return beta, resid @ resid, df, X


def row(inp, model, j, x0):
    k = len(inp["batches"])
    d = [1.0 if i == j else 0.0 for i in range(k)]
    return np.array({"POOLED": [1.0, x0], "COMMON_SLOPE": d + [x0], "SEPARATE": d + [v * x0 for v in d]}[model])


@pytest.mark.urs("URS-EVA-002")
@pytest.mark.parametrize("ds", DATASETS, ids=[d["id"] for d in DATASETS])
def test_tests_model_and_bands_match_an_independent_ancova(ds):
    inp = ds["input"]
    out = RUN(inp).output
    k = len(inp["batches"])
    _, sse_pool, df_pool, _ = fit(inp, "POOLED")
    _, sse_cs, df_cs, _ = fit(inp, "COMMON_SLOPE")
    _, sse_sep, df_sep, _ = fit(inp, "SEPARATE")
    f_s = ((sse_cs - sse_sep) / (k - 1)) / (sse_sep / df_sep)
    f_i = ((sse_pool - sse_cs) / (k - 1)) / (sse_cs / df_cs)
    assert out["tests"]["slopes"]["f"] == pytest.approx(f_s, rel=1e-8)
    assert out["tests"]["slopes"]["p"] == pytest.approx(stats.f.sf(f_s, k - 1, df_sep), rel=1e-8)
    assert out["tests"]["intercepts"]["f"] == pytest.approx(f_i, rel=1e-8)
    assert out["tests"]["intercepts"]["p"] == pytest.approx(stats.f.sf(f_i, k - 1, df_cs), rel=1e-8)
    p_s, p_i = out["tests"]["slopes"]["p"], out["tests"]["intercepts"]["p"]
    assert out["model"] == ("SEPARATE" if p_s <= 0.25 else "COMMON_SLOPE" if p_i <= 0.25 else "POOLED")

    model = out["model"]
    beta, sse, df, X = fit(inp, model)
    cov = sse / df * np.linalg.inv(X.T @ X)
    two = "lowerLimit" in inp and "upperLimit" in inp
    t = stats.t.ppf(0.975 if two else 0.95, df)
    assert out["residual"]["df"] == df and out["residual"]["t"] == pytest.approx(t, rel=1e-12)
    for j, f in enumerate(out["fits"]):
        for r in f["band"]:
            v = row(inp, model, j, r["time"])
            fitted, half = v @ beta, t * math.sqrt(v @ cov @ v)
            assert r["fitted"] == pytest.approx(fitted, rel=1e-10, abs=1e-10)
            assert r["lower"] == pytest.approx(fitted - half, rel=1e-9, abs=1e-9)
            assert r["upper"] == pytest.approx(fitted + half, rel=1e-9, abs=1e-9)
        for side, sign, limit_key in (("lower", -1, "lowerLimit"), ("upper", 1, "upperLimit")):
            c = f["crossings"].get(side)
            if c and c["status"] == "CROSSES":
                v = row(inp, model, j, c["time"])
                assert v @ beta + sign * t * math.sqrt(v @ cov @ v) == pytest.approx(float(inp[limit_key]), abs=1e-9)


@pytest.mark.urs("URS-EVA-002")
def test_each_dataset_gives_its_model_and_the_worst_batch():
    out = {d["id"]: RUN(d["input"]).output for d in DATASETS}
    assert out["pooled"]["model"] == "POOLED"
    assert out["common-slope"]["model"] == "COMMON_SLOPE"
    assert out["separate"]["model"] == "SEPARATE"
    sep = out["separate"]
    times = {f["batch"]: f["shelfLife"]["time"] for f in sep["fits"]}
    assert sep["shelfLife"]["batch"] == "B" == min(times, key=times.get)
    assert out["impurity-two-batches"]["bounds"] == "ONE_SIDED"
    assert out["impurity-two-batches"]["shelfLife"]["limit"] == "UPPER"


def test_fewer_than_three_batches_is_a_warning():
    result = RUN(DATASETS[3]["input"])
    assert [w.code for w in result.warnings] == ["FEW_BATCHES"]


def test_alpha_can_be_set():
    inp = dict(DATASETS[0]["input"], alpha=Decimal("0.95"))
    assert RUN(inp).output["model"] == "SEPARATE"


def b(id, *pairs):
    return {"id": id, "points": [{"time": t, "value": v} for t, v in pairs]}


@pytest.mark.urs("URS-EVA-004")
@pytest.mark.parametrize("batches, code, field", [
    ([b("A", (0, 1), (3, 2), (6, 3))], "INSUFFICIENT_DATA", "batches"),
    ([b("A", (0, 1), (3, 2), (6, 3)), b("B", (0, 1))], "INSUFFICIENT_DATA", "batches[1].points"),
    ([b("A", (0, 1), (3, 2), (6, 3)), b("B", (6, 1), (6, 2))], "INSUFFICIENT_DATA", "batches[1].points"),
    ([b("A", (0, 1), (3, 2)), b("B", (0, 1), (3, 2))], "INSUFFICIENT_DATA", "batches"),
    ([b("A", (0, 1), (3, 2), (6, 3)), b("A", (0, 1), (3, 2), (6, 3))], "INVALID_INPUT", "batches[1].id"),
])
def test_insufficient_or_invalid_data_is_refused(batches, code, field):
    with pytest.raises(AlgorithmError) as e:
        RUN(canonical.parse(json.dumps({"batches": batches, "lowerLimit": 0})))
    assert (code, field) in {(i.code, i.field) for i in e.value.issues}


def test_identical_batches_pool_without_dividing_by_zero():
    same = [b(i, (0, 100), (3, 99), (6, 98)) for i in "ABC"]
    result = RUN(canonical.parse(json.dumps({"batches": same, "lowerLimit": 95})))
    assert result.output["model"] == "POOLED"
    assert {w.code for w in result.warnings} == {"PERFECT_FIT"}
