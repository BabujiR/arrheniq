"""The algorithm registry (ADR 0011): every algorithm has an ID and a semantic version; a released version never
changes (a fix is a new version), so old versions stay registered and an evaluation can always be re-run as it was.

An algorithm is a pure function ``(input) -> Result``: no clock, no randomness, no I/O. It refuses invalid or
insufficient input with :class:`AlgorithmError` (explicit errors, never silent defaults; URS-EVA-004).
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field
from typing import Any, Callable

_ID = re.compile(r"[a-z][a-z0-9]*(\.[a-z][a-z0-9-]*)+")
_VERSION = re.compile(r"(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)")


@dataclass(frozen=True)
class Issue:
    """An error or a warning: a stable code, a message for people, and where (e.g. ``series[1].values``)."""

    code: str
    message: str
    field: str | None = None

    def as_json(self) -> dict[str, Any]:
        out: dict[str, Any] = {"code": self.code, "message": self.message}
        if self.field is not None:
            out["field"] = self.field
        return out


class AlgorithmError(Exception):
    """The input can't be evaluated: every reason found, not only the first."""

    def __init__(self, issues: list[Issue]):
        super().__init__("; ".join(i.message for i in issues))
        self.issues = issues


@dataclass(frozen=True)
class Result:
    output: dict[str, Any]
    warnings: list[Issue] = field(default_factory=list)


@dataclass(frozen=True)
class Algorithm:
    id: str
    version: str
    title: str
    requirements: tuple[str, ...]
    run: Callable[[Any], Result]

    @property
    def ref(self) -> str:
        return f"{self.id}@{self.version}"


_REGISTRY: dict[str, Algorithm] = {}


def register(id: str, version: str, title: str, requirements: tuple[str, ...] = ()):
    """Registers the decorated function as ``id@version``."""
    if not _ID.fullmatch(id) or not _VERSION.fullmatch(version):
        raise ValueError(f"invalid algorithm reference {id}@{version}")

    def wrap(fn: Callable[[Any], Result]) -> Callable[[Any], Result]:
        algorithm = Algorithm(id, version, title, requirements, fn)
        if algorithm.ref in _REGISTRY:
            raise ValueError(f"{algorithm.ref} is registered twice")
        _REGISTRY[algorithm.ref] = algorithm
        return fn

    return wrap


def find(ref: str) -> Algorithm | None:
    return _REGISTRY.get(ref)


def all_algorithms() -> list[Algorithm]:
    return sorted(_REGISTRY.values(), key=lambda a: (a.id, [int(p) for p in a.version.split(".")]))
