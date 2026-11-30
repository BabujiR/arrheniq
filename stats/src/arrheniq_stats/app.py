"""The HTTP API of arrheniq-stats (ADR 0002): reachable only from the ArrheniQ app with a service token.

* ``GET /health``: liveness, no token;
* ``GET /v1/algorithms``: the registered algorithms and versions;
* ``POST /v1/engine/{algorithm}@{version}``: runs one (see :mod:`arrheniq_stats.engine`).

No database, no state, no logging of inputs or outputs (they can be confidential); one log line per request with
the algorithm, the tenant, the status and the time taken.
"""

from __future__ import annotations

import logging
import os
import time

from fastapi import FastAPI, Request, Response

from . import ENGINE_VERSION, algorithms, auth, canonical, engine  # noqa: F401  (algorithms registers them)
from .registry import all_algorithms

log = logging.getLogger("arrheniq_stats")
JSON = "application/json"


def create_app(secret: str | None = None) -> FastAPI:
    key = auth.check_secret(secret if secret is not None else os.environ.get("ARQ_STATS_SECRET"))
    app = FastAPI(title="arrheniq-stats", version=ENGINE_VERSION, docs_url=None, redoc_url=None,
                  openapi_url=None)

    def caller(request: Request) -> auth.Caller | Response:
        try:
            return auth.verify(request.headers.get("authorization"), key, int(time.time()))
        except auth.TokenError as e:
            return Response(canonical.write_output({"errors": [{"code": "UNAUTHORIZED", "message": str(e)}]}),
                            status_code=401, media_type=JSON)

    @app.get("/health")
    def health() -> Response:
        return Response(canonical.write_output({"status": "UP", "engine": ENGINE_VERSION}), media_type=JSON)

    @app.get("/v1/algorithms")
    def list_algorithms(request: Request) -> Response:
        who = caller(request)
        if isinstance(who, Response):
            return who
        body = {"engine": ENGINE_VERSION, "algorithms": [
            {"id": a.id, "version": a.version, "title": a.title, "requirements": list(a.requirements)}
            for a in all_algorithms()]}
        return Response(canonical.write_output(body), media_type=JSON)

    @app.post("/v1/engine/{ref}")
    async def run(ref: str, request: Request) -> Response:
        who = caller(request)
        if isinstance(who, Response):
            return who
        started = time.perf_counter()
        answer = engine.run(ref, await request.body())
        log.info("engine %s tenant=%s status=%d %.1f ms", ref, who.tenant, answer.status,
                 (time.perf_counter() - started) * 1000)
        return Response(answer.json(), status_code=answer.status, media_type=JSON)

    return app


def main() -> FastAPI:
    """Entry point for uvicorn: ``uvicorn --factory arrheniq_stats.app:main``."""
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")
    return create_app()
