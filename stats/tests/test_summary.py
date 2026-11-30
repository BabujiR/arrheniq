"""summary.stats@1.0.0 (URS-EVA-007): n, mean, sample SD, RSD %, min and max per group. The expected values are
calculated independently with NumPy (float64, ddof=1)."""

from decimal import Decimal

import numpy as np
import pytest

from arrheniq_stats import algorithms  # noqa: F401
from arrheniq_stats.registry import AlgorithmError, find

RUN = find("summary.stats@1.0.0").run


def dec(*xs):
    return [Decimal(str(x)) for x in xs]


@pytest.mark.urs("URS-EVA-007")
@pytest.mark.parametrize("values", [
    (99.1, 99.6),
    (98.7, 99.2, 100.4, 97.9, 99.0, 98.8),
    (0.12, 0.18, 0.31),
    (-1.5, 2.25, 0.0, 4.125),
    (1e6 + 0.1, 1e6 + 0.2, 1e6 + 0.3),   # cancellation: the mean is summed exactly
])
def test_matches_numpy(values):
    out = RUN({"groups": [{"key": "g", "values": dec(*values)}]}).output["groups"][0]
    xs = np.array(values, dtype=np.float64)
    assert out["n"] == len(values)
    assert out["mean"] == pytest.approx(xs.mean(), rel=1e-15, abs=1e-12)
    assert out["sd"] == pytest.approx(xs.std(ddof=1), rel=1e-12)
    assert out["rsd"] == pytest.approx(100 * xs.std(ddof=1) / abs(xs.mean()), rel=1e-12)
    assert out["min"] == min(dec(*values)) and out["max"] == max(dec(*values))


@pytest.mark.urs("URS-EVA-007")
def test_a_known_case():
    out = RUN({"groups": [{"key": "3M", "values": dec(99.1, 99.6)}]}).output["groups"][0]
    assert out["mean"] == 99.35
    assert out["sd"] == pytest.approx(0.35355339059327, rel=1e-12)
    assert out["rsd"] == pytest.approx(0.35586652299273, rel=1e-12)


@pytest.mark.urs("URS-EVA-004")
def test_undefined_values_are_null_with_a_warning_never_zero():
    result = RUN({"groups": [{"key": "one", "values": dec(5)}, {"key": "zero", "values": dec(-1, 1)}]})
    one, zero = result.output["groups"]
    assert one["sd"] is None and one["rsd"] is None and one["mean"] == 5
    assert zero["sd"] == pytest.approx(np.sqrt(2)) and zero["rsd"] is None
    assert [w.code for w in result.warnings] == ["SD_UNDEFINED", "RSD_UNDEFINED"]


@pytest.mark.urs("URS-EVA-004")
def test_no_groups_is_an_error():
    with pytest.raises(AlgorithmError) as e:
        RUN({"groups": []})
    assert e.value.issues[0].code == "INSUFFICIENT_DATA"
    with pytest.raises(AlgorithmError):
        RUN([])


def test_groups_keep_their_order():
    out = RUN({"groups": [{"key": k, "values": dec(1, 2)} for k in ("24M", "3M", "12M")]}).output["groups"]
    assert [g["key"] for g in out] == ["24M", "3M", "12M"]
