# arrheniq-stats

The ArrheniQ statistics engine (ADR 0002, ADR 0011): a stateless Python service that runs versioned, deterministic
stability statistics for the app. It has no database and answers only the app, which signs each request with a
short-lived service token.

| Endpoint | |
|---|---|
| `GET /health` | liveness, no token |
| `GET /v1/algorithms` | registered algorithms and versions |
| `POST /v1/engine/{id}@{version}` | `{"input": {...}, "inputHash": "<sha256 of the canonical input>"}` → output and warnings (200), errors (422), bad request or hash mismatch (400), unknown algorithm (404) |

Rules every algorithm follows: an ID and a semantic version that never changes once released (a fix is a new
version); pure functions (no clock, randomness or I/O); invalid or insufficient input refused with every reason,
never a silent default (URS-EVA-004); exact decimal input, ArrheniQ canonical JSON v1 for hashing (the same bytes as
the app's `CanonicalJson`).

Algorithms: `summary.stats@1.0.0` (URS-EVA-007). Regression, poolability and shelf life follow in S5.2–S5.4.

## Develop

Requires Python 3.12 and [uv](https://docs.astral.sh/uv/).

```
cd stats
uv lock                 # once, and after changing dependencies; commit uv.lock
uv sync
uv run pytest           # unit tests; @pytest.mark.urs(...) tags the requirements
ARQ_STATS_SECRET=local-stats-secret-0123456789abcdef \
  uv run uvicorn --factory arrheniq_stats.app:main --port 8090
```

Locally it also runs in Docker Compose (`infra/compose`, service `stats`, port 8090) with the dev secret that
`application-local.yml` uses.
