"""eSTAR parity mode (URS-EVA-010): the transcription against the outputs of eSTAR's own Java code on the parity
datasets (validation/expected/estar_legacy.json, from validation/legacy/), and the documented differences to the
corrected algorithms.

Agreement: slopes, intercepts, R², ok flags and eSTAR's shelf life are identical; bands within 10⁻⁹ relative (the
only source of difference is the t quantile: commons-math inverts the distribution numerically, SciPy exactly,
< 2·10⁻¹⁰ apart); p-values within 10⁻¹². URS-EVA-010 asks for 10⁻⁶ on golden data."""

import json
import math
from decimal import Decimal
from pathlib import Path

import pytest

from arrheniq_stats import algorithms, canonical  # noqa: F401
from arrheniq_stats.algorithms.estar import Java
from arrheniq_stats.registry import AlgorithmError, find

VALIDATION = Path(__file__).parent.parent / "validation"
DATASETS = json.loads((VALIDATION / "datasets" / "estar_parity.json").read_text(encoding="utf-8"))["datasets"]
LEGACY = json.loads((VALIDATION / "expected" / "estar_legacy.json").read_text(encoding="utf-8"))["results"]


def run(d):
    return find(d["algorithm"]).run(canonical.parse(json.dumps(d["input"])))


def eestar_shelf(rows):
    shelf = None
    for r in rows:
        if r[4] != "ok":
            break
        shelf = r[0]
    return shelf


@pytest.mark.urs("URS-EVA-010")
@pytest.mark.parametrize("d", DATASETS, ids=[d["id"] for d in DATASETS])
def test_matches_estars_own_code(d):
    out = run(d).output
    legacy = LEGACY[d["id"]]
    assert len(out["batches"]) == len(legacy)
    for mine, theirs in zip(out["batches"], legacy):
        assert mine["batch"] == theirs["batch"]
        assert len(mine["rows"]) == len(theirs["rows"]) == 73
        for r, lr in zip(mine["rows"], theirs["rows"]):
            assert r["month"] == lr[0]
            assert r["regression"] == pytest.approx(lr[1], rel=1e-12, abs=1e-12)
            assert r["lowerBand"] == pytest.approx(lr[2], rel=1e-9, abs=1e-9)
            assert r["upperBand"] == pytest.approx(lr[3], rel=1e-9, abs=1e-9)
            assert r["okFlag"] == lr[4]
        assert mine["shelfLife"] == eestar_shelf(theirs["rows"])
        if theirs["slope"] is not None:                         # the single regression reports these
            assert mine["slope"] == theirs["slope"]
            assert mine["intercept"] == theirs["intercept"]
            assert mine["rSquared"] == theirs["rSquared"]
    if legacy[0]["pSlopes"] is not None:
        assert out["pSlopes"] == pytest.approx(legacy[0]["pSlopes"], abs=1e-12)
        assert out["pIntercepts"] == pytest.approx(legacy[0]["pIntercepts"], abs=1e-12)


def test_bigdecimal_arithmetic():
    assert Java.of_double(99.3) == Decimal("99.30000000000")
    assert str(Java.div(Decimal(1), Decimal(3))) == "0.3333333333333"
    assert Java.add(Decimal("1234567890.123"), Decimal("0.0005")) == Decimal("1234567890.124")   # 13 digits
    # divide(divisor, ROUND_HALF_UP) keeps the dividend's scale: eSTAR's single-regression slope
    assert Java.div_keep_scale(Decimal("-7.80"), Decimal("234")) == Decimal("-0.03")
    assert Java.div_scale(Decimal(2), Decimal(3), 13) == Decimal("0.6666666666667")


@pytest.mark.urs("URS-EVA-010")
def test_differences_to_the_corrected_algorithm_are_the_documented_ones():
    single = find("q1e.single-regression@1.0.0").run
    for d in DATASETS:
        if not d["algorithm"].startswith("estar.single"):
            continue
        inp = canonical.parse(json.dumps(d["input"]))
        estar = find(d["algorithm"]).run(inp).output
        corrected = single({"points": inp["batches"][0]["points"], "bounds": "ONE_SIDED",
                            **{k: v for k, v in inp.items() if k in ("lowerLimit", "upperLimit")}}).output
        # 1. the same line (eSTAR's 13-digit arithmetic and slope scale only shift the last digits)
        assert estar["batches"][0]["slope"] == pytest.approx(corrected["slope"], rel=1e-6, abs=1e-6)
        # 2. eSTAR always takes the one-sided t; with the corrected algorithm set to one-sided they agree
        assert estar["t"] == pytest.approx(corrected["t"], rel=1e-12)
        # 3. eSTAR's shelf life is the last whole month of the run of "ok" from 0: the exact crossing, floored,
        #    and capped at its 72-month table; a crossing on a whole month can fall either way in eSTAR's 13-digit
        #    arithmetic (random-13 crosses at 27 - 4·10⁻¹⁴ and eSTAR counts month 27 as "ok")
        exact = corrected["shelfLife"]
        if exact["status"] == "FAILS_AT_START":
            assert estar["shelfLife"] is None
        elif exact["status"] == "NO_CROSSING" or exact["time"] >= 72:
            assert estar["shelfLife"] == 72
        else:
            assert estar["shelfLife"] in (math.floor(exact["time"] + 1e-9), math.floor(exact["time"] + 1e-9) - 1)


def test_the_two_sided_bounds_of_ich_q1e_are_narrower_in_estar():
    """With both limits eSTAR uses the one-sided t (90 % two-sided band) where ICH Q1E asks for 95 % two-sided."""
    d = next(d for d in DATASETS if d["id"] == "ref-assay-decreasing")
    inp = canonical.parse(json.dumps(d["input"]))
    estar = find(d["algorithm"]).run(inp).output
    q1e = find("q1e.single-regression@1.0.0").run(
        {"points": inp["batches"][0]["points"], "lowerLimit": inp["lowerLimit"], "upperLimit": inp["upperLimit"]})
    assert estar["shelfLife"] > math.floor(q1e.output["shelfLife"]["time"])


@pytest.mark.parametrize("inp, code", [
    ({"batches": [{"id": "A", "points": [{"time": 0.5, "value": 1}, {"time": 3, "value": 2},
                                           {"time": 6, "value": 3}]}], "lowerLimit": 0}, "INVALID_INPUT"),
    ({"batches": [{"id": "A", "points": [{"time": 0, "value": 1}, {"time": 3, "value": 2}]}], "lowerLimit": 0},
     "ESTAR_WOULD_FAIL"),
])
def test_what_estar_could_not_do_is_refused(inp, code):
    with pytest.raises(AlgorithmError) as e:
        find("estar.single-regression@1.0.0").run(canonical.parse(json.dumps(inp)))
    assert e.value.issues[0].code == code
