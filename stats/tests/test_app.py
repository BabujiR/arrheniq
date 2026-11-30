"""The HTTP API: health without a token, everything else only with the app's service token."""

import json
import time
import uuid

import pytest

pytest.importorskip("fastapi")
pytest.importorskip("httpx")

from fastapi.testclient import TestClient  # noqa: E402

from arrheniq_stats import auth, canonical  # noqa: E402
from arrheniq_stats.app import create_app  # noqa: E402


@pytest.fixture
def client(secret):
    return TestClient(create_app(secret))


def bearer(secret):
    now = int(time.time())
    token = auth.sign({"iss": "arrheniq-app", "aud": "arrheniq-stats", "iat": now, "exp": now + 60,
                       "jti": str(uuid.uuid4()), "ten": "t"}, auth.check_secret(secret))
    return {"Authorization": "Bearer " + token}


def test_health_needs_no_token(client):
    r = client.get("/health")
    assert r.status_code == 200 and r.json()["status"] == "UP"


@pytest.mark.urs("URS-SEC-001")
def test_everything_else_needs_the_apps_token(client, secret):
    assert client.get("/v1/algorithms").status_code == 401
    assert client.post("/v1/engine/summary.stats@1.0.0", content=b"{}").status_code == 401
    listed = client.get("/v1/algorithms", headers=bearer(secret)).json()
    refs = {f"{a['id']}@{a['version']}" for a in listed["algorithms"]}
    assert {"summary.stats@1.0.0", "q1e.shelf-life@1.0.0", "estar.single-regression@1.0.0"} <= refs


@pytest.mark.urs("URS-EVA-005")
def test_runs_an_algorithm(client, secret):
    data = {"groups": [{"key": "3M", "values": [99.1, 99.6]}]}
    body = json.dumps({"input": data, "inputHash": canonical.sha256_hex(canonical.parse(json.dumps(data)))})
    r = client.post("/v1/engine/summary.stats@1.0.0", content=body, headers=bearer(secret))
    assert r.status_code == 200, r.text
    assert r.json()["output"]["groups"][0]["mean"] == 99.35
    assert client.post("/v1/engine/summary.stats@2.0.0", content=body, headers=bearer(secret)).status_code == 404


def test_the_service_does_not_start_without_a_secret():
    with pytest.raises(ValueError):
        create_app("")
