"""Running an algorithm on a request, independent of HTTP (so it is tested without a server).

A request is ``{"input": {...}, "inputHash": "<sha256 hex of the canonical input>"}``. The engine recomputes the
hash and refuses the request if it differs (the input wasn't received as the app hashed it), runs the algorithm and
answers with the algorithm, its version, the hash, the output and the warnings, or the errors.
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any

from . import ENGINE_VERSION, canonical
from .registry import AlgorithmError, find


@dataclass(frozen=True)
class Answer:
    status: int
    body: dict[str, Any]

    def json(self) -> str:
        return canonical.write_output(self.body)


def run(ref: str, raw: bytes) -> Answer:
    algorithm = find(ref)
    if algorithm is None:
        return Answer(404, {"errors": [{"code": "UNKNOWN_ALGORITHM", "message": f"no algorithm {ref}"}]})
    try:
        request = canonical.parse(raw)
    except ValueError:
        return _bad("the body isn't valid JSON")
    if not isinstance(request, dict) or "input" not in request or not isinstance(request.get("inputHash"), str):
        return _bad("the body must have input and inputHash")
    data = request["input"]
    try:
        actual = canonical.sha256_hex(data)
    except (TypeError, ValueError) as e:
        return _bad(f"the input can't be hashed: {e}")
    if actual != request["inputHash"].lower():
        return _bad("inputHash doesn't match the input", code="INPUT_HASH_MISMATCH")
    head = {"algorithm": algorithm.id, "version": algorithm.version, "inputHash": actual, "engine": ENGINE_VERSION}
    try:
        result = algorithm.run(data)
    except AlgorithmError as e:
        return Answer(422, head | {"errors": [i.as_json() for i in e.issues]})
    body = head | {"output": result.output, "warnings": [w.as_json() for w in result.warnings]}
    canonical.write_output(body)            # fails here, not in the response, if an output isn't finite
    return Answer(200, body)


def _bad(message: str, code: str = "BAD_REQUEST") -> Answer:
    return Answer(400, {"errors": [{"code": code, "message": message}]})
