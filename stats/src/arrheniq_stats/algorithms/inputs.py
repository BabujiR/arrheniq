"""Reading and checking algorithm input: every problem is collected, with where it is."""

from __future__ import annotations

from decimal import Decimal
from typing import Any

from ..registry import Issue


class Checker:
    def __init__(self) -> None:
        self.issues: list[Issue] = []

    def fail(self, code: str, message: str, field: str | None) -> None:
        self.issues.append(Issue(code, message, field))

    def object(self, value: Any, field: str) -> dict[str, Any] | None:
        if not isinstance(value, dict):
            self.fail("INVALID_INPUT", "must be an object", field)
            return None
        return value

    def array(self, value: Any, field: str) -> list[Any] | None:
        if not isinstance(value, list):
            self.fail("INVALID_INPUT", "must be an array", field)
            return None
        return value

    def text(self, value: Any, field: str) -> str | None:
        if not isinstance(value, str) or not value.strip():
            self.fail("INVALID_INPUT", "must be a non-empty string", field)
            return None
        return value

    def number(self, value: Any, field: str) -> Decimal | None:
        if isinstance(value, bool) or not isinstance(value, (int, Decimal)):
            self.fail("INVALID_INPUT", "must be a number", field)
            return None
        return Decimal(value)
