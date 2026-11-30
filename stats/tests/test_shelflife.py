"""q1e.shelf-life@1.0.0 (URS-EVA-003): the statistics, the ICH Q1E extrapolation limit by scenario (Appendix A,
§2.4), and the proposed shelf life rounded down."""

import json
from decimal import Decimal
from pathlib import Path

import pytest

from arrheniq_stats import algorithms, canonical  # noqa: F401
from arrheniq_stats.algorithms.shelflife import extrapolation_limit, round_down
from arrheniq_stats.registry import AlgorithmError, find

RUN = find("q1e.shelf-life@1.0.0").run
POOL = json.loads((Path(__file__).parent.parent / "validation" / "datasets" / "poolability.json")
                  .read_text(encoding="utf-8"), parse_float=Decimal)["datasets"]


@pytest.mark.urs("URS-EVA-003")
@pytest.mark.parametrize("storage, accelerated, intermediate, little, statistics, rule, limit", [
    # X = 12 months of long-term data
    ("FROZEN", False, None, True, True, "A0", 12),
    ("REFRIGERATED", True, None, False, True, "A1", 12),
    ("ROOM_TEMPERATURE", True, True, False, True, "A2", 12),
    ("ROOM_TEMPERATURE", True, False, False, True, "A3", 18),      # min(1.5 × 12, 12 + 6)
    ("ROOM_TEMPERATURE", True, False, False, False, "A4", 15),     # 12 + 3
    ("ROOM_TEMPERATURE", False, None, True, False, "A5", 24),      # min(2 × 12, 12 + 12)
    ("REFRIGERATED", False, None, True, False, "A5", 18),          # min(1.5 × 12, 12 + 6)
    ("ROOM_TEMPERATURE", False, None, False, True, "A6", 24),
    ("REFRIGERATED", False, None, False, True, "A6", 18),
    ("ROOM_TEMPERATURE", False, None, False, False, "A7", 18),     # min(1.5 × 12, 12 + 6)
    ("REFRIGERATED", False, None, False, False, "A7", 15),         # 12 + 3
])
def test_the_q1e_decision_tree(storage, accelerated, intermediate, little, statistics, rule, limit):
    assert extrapolation_limit(12, storage, accelerated, intermediate, little, statistics) == (rule, limit)


@pytest.mark.urs("URS-EVA-003")
def test_the_caps_take_over_with_long_data():
    assert extrapolation_limit(36, "ROOM_TEMPERATURE", False, None, False, True) == ("A6", 48)   # X + 12
    assert extrapolation_limit(6, "ROOM_TEMPERATURE", False, None, False, True) == ("A6", 12)    # 2X
    assert extrapolation_limit(24, "ROOM_TEMPERATURE", True, False, False, True) == ("A3", 30)   # X + 6


def test_rounding_down():
    assert round_down(23.84, [0, 3, 6, 9, 12, 18, 24, 36]) == 18
    assert round_down(24.0, [0, 3, 6, 9, 12, 18, 24, 36]) == 24
    assert round_down(23.84, None) == 23
    assert round_down(2.0, [3, 6]) is None


def scenario(**changes):
    base = {"storage": "ROOM_TEMPERATURE", "acceleratedSignificantChange": False, "longTermLittleChange": False,
            "statisticalAnalysis": True}
    return base | changes


@pytest.mark.urs("URS-EVA-003")
def test_limited_by_the_statistics():
    inp = POOL[2]["input"] | scenario(timePoints=[0, 3, 6, 9, 12, 18, 24, 36])
    out = RUN(canonical.parse(canonical.write(inp))).output
    assert out["statistics"]["algorithm"] == "q1e.poolability" and out["statistics"]["model"] == "SEPARATE"
    assert out["longTermMonths"] == 18 and out["extrapolation"]["rule"] == "A6"
    assert out["extrapolation"]["maxMonths"] == 30                      # min(36, 18 + 12)
    assert 23 < out["estimate"]["time"] < 25 and out["estimate"]["batch"] == "B"
    assert out["limitedBy"] == "STATISTICS" and out["proposedShelfLife"] == 18
    assert out["roundedTo"] == "PROTOCOL_TIME_POINT"


@pytest.mark.urs("URS-EVA-003")
def test_limited_by_the_extrapolation_rule():
    inp = POOL[0]["input"] | scenario(acceleratedSignificantChange=True, intermediateSignificantChange=False)
    out = RUN(canonical.parse(canonical.write(inp))).output
    assert out["estimate"]["time"] > 27                                 # the statistics would allow more
    assert out["extrapolation"]["rule"] == "A3" and out["extrapolation"]["maxMonths"] == 24
    assert out["limitedBy"] == "EXTRAPOLATION_LIMIT" and out["proposedShelfLife"] == 24
    assert out["roundedTo"] == "WHOLE_MONTHS"


def test_one_batch_uses_the_single_regression():
    single = {"batches": [POOL[0]["input"]["batches"][0]], "lowerLimit": 95, "upperLimit": 105} | scenario()
    out = RUN(canonical.parse(canonical.write(single))).output
    assert out["statistics"]["algorithm"] == "q1e.single-regression"
    assert out["estimate"]["batch"] == "A"


@pytest.mark.urs("URS-EVA-004")
def test_the_scenario_must_be_complete():
    inp = POOL[0]["input"] | {"storage": "ROOM_TEMPERATURE", "acceleratedSignificantChange": True}
    with pytest.raises(AlgorithmError) as e:
        RUN(canonical.parse(canonical.write(inp)))
    fields = {i.field for i in e.value.issues}
    assert {"longTermLittleChange", "statisticalAnalysis", "intermediateSignificantChange"} <= fields


def test_data_and_scenario_errors_are_reported_together():
    inp = {"batches": [{"id": "A", "points": [{"time": 0, "value": 1}]}], "lowerLimit": 0, "storage": "WARM"}
    with pytest.raises(AlgorithmError) as e:
        RUN(canonical.parse(json.dumps(inp)))
    fields = {i.field for i in e.value.issues}
    assert "storage" in fields and "batches[0].points" in fields
