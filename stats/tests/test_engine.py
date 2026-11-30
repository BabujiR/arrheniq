"""The engine's request handling (ADR 0011): the input hash is checked, the algorithm and version are named in the
answer, invalid input is refused with every reason."""

import json

import pytest

from arrheniq_stats import algorithms, canonical, engine  # noqa: F401  (registers the algorithms)
from arrheniq_stats.registry import all_algorithms


def request(data, hash_=None):
    return json.dumps({"input": data, "inputHash": hash_ or canonical.sha256_hex(canonical.parse(json.dumps(data)))})


@pytest.mark.urs("URS-EVA-005")
def test_answers_name_the_algorithm_version_and_input_hash():
    data = {"groups": [{"key": "3M", "values": [99.1, 99.6]}]}
    answer = engine.run("summary.stats@1.0.0", request(data).encode())
    assert answer.status == 200
    body = canonical.parse(answer.json())
    assert body["algorithm"] == "summary.stats" and body["version"] == "1.0.0"
    assert body["inputHash"] == canonical.sha256_hex(canonical.parse(json.dumps(data)))
    assert body["output"]["groups"][0]["n"] == 2


@pytest.mark.urs("URS-EVA-005")
def test_the_same_input_gives_the_same_bytes():
    raw = request({"groups": [{"key": "a", "values": [1.1, 2.2, 3.3]}]}).encode()
    assert engine.run("summary.stats@1.0.0", raw).json() == engine.run("summary.stats@1.0.0", raw).json()


def test_a_tampered_input_is_refused():
    answer = engine.run("summary.stats@1.0.0", request({"groups": []}, "00" * 32).encode())
    assert answer.status == 400 and answer.body["errors"][0]["code"] == "INPUT_HASH_MISMATCH"


@pytest.mark.parametrize("raw, status", [
    (b"not json", 400),
    (b'{"input": {}}', 400),
    (b'{"input": [NaN], "inputHash": "x"}', 400),
])
def test_bad_requests(raw, status):
    assert engine.run("summary.stats@1.0.0", raw).status == status


def test_unknown_algorithms_and_versions():
    assert engine.run("summary.stats@9.9.9", b"{}").status == 404
    assert engine.run("nope", b"{}").status == 404


@pytest.mark.urs("URS-EVA-004")
def test_invalid_input_is_refused_with_every_reason():
    answer = engine.run("summary.stats@1.0.0", request({"groups": [
        {"key": "a", "values": []}, {"key": "a", "values": ["x"]}, {"values": [1]}]}).encode())
    assert answer.status == 422
    fields = {(e["code"], e.get("field")) for e in answer.body["errors"]}
    assert fields == {("INSUFFICIENT_DATA", "groups[0].values"), ("INVALID_INPUT", "groups[1].key"),
                      ("INVALID_INPUT", "groups[1].values[0]"), ("INVALID_INPUT", "groups[2].key")}


def test_algorithms_are_registered_once_with_their_requirements():
    refs = [a.ref for a in all_algorithms()]
    assert "summary.stats@1.0.0" in refs and len(refs) == len(set(refs))
    assert all(a.requirements for a in all_algorithms())
