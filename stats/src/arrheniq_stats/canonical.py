"""ArrheniQ canonical JSON v1, exactly as the app writes it (kernel.audit.CanonicalJson).

The app hashes an evaluation's input with these rules and sends the hash with the input; the engine recomputes it,
so both sides must produce the same bytes:

* objects: keys sorted in UTF-16 code-unit order (Java ``String.compareTo``), no whitespace;
* strings: ``"`` ``\\`` and control characters escaped (``\\b \\f \\n \\r \\t``, others ``\\u00xx``), the rest as is;
* numbers: integers, and decimals written without trailing zeros and without exponent (``BigDecimal
  .stripTrailingZeros().toPlainString()``, zero as ``0``); binary floating point is refused in input because it
  isn't exact;
* ``true``, ``false``, ``null``; arrays in order.

Outputs may contain floats (results of the calculations): :func:`write_output` writes those with Python's shortest
round-trip representation, so an output is deterministic too.
"""

from __future__ import annotations

import hashlib
import json
import math
from decimal import Decimal
from typing import Any


def parse(raw: bytes | str) -> Any:
    """Parses JSON keeping every number exact: integers as ``int``, the others as ``Decimal``."""
    return json.loads(raw, parse_float=Decimal, parse_constant=_no_constant)


def _no_constant(name: str) -> Any:
    raise ValueError(f"{name} is not a JSON number")


def write(value: Any) -> str:
    """The canonical JSON of an input (no floats)."""
    out: list[str] = []
    _append(out, value, allow_float=False)
    return "".join(out)


def write_output(value: Any) -> str:
    """The canonical JSON of an output: as :func:`write`, plus finite floats in shortest round-trip form."""
    out: list[str] = []
    _append(out, value, allow_float=True)
    return "".join(out)


def sha256_hex(value: Any) -> str:
    return hashlib.sha256(write(value).encode("utf-8")).hexdigest()


def decimal_text(d: Decimal) -> str:
    if not d.is_finite():
        raise ValueError(f"{d} is not a finite number")
    if d.is_zero():
        return "0"
    n = d.normalize()
    return format(n, "f")


def _append(out: list[str], value: Any, *, allow_float: bool) -> None:
    if value is None:
        out.append("null")
    elif value is True:
        out.append("true")
    elif value is False:
        out.append("false")
    elif isinstance(value, int):
        out.append(str(value))
    elif isinstance(value, Decimal):
        out.append(decimal_text(value))
    elif isinstance(value, float):
        if not allow_float:
            raise TypeError("floating point is not allowed in canonical JSON input")
        if not math.isfinite(value):
            raise ValueError(f"{value} is not a finite number")
        out.append("0" if value == 0 else repr(value))
    elif isinstance(value, str):
        _append_string(out, value)
    elif isinstance(value, dict):
        for key in value:
            if not isinstance(key, str):
                raise TypeError(f"object keys must be strings: {key!r}")
        out.append("{")
        for i, key in enumerate(sorted(value, key=_utf16)):
            if i:
                out.append(",")
            _append_string(out, key)
            out.append(":")
            _append(out, value[key], allow_float=allow_float)
        out.append("}")
    elif isinstance(value, (list, tuple)):
        out.append("[")
        for i, item in enumerate(value):
            if i:
                out.append(",")
            _append(out, item, allow_float=allow_float)
        out.append("]")
    else:
        raise TypeError(f"unsupported type in canonical JSON: {type(value).__name__}")


def _utf16(key: str) -> bytes:
    return key.encode("utf-16-be")


_ESCAPES = {'"': '\\"', "\\": "\\\\", "\b": "\\b", "\f": "\\f", "\n": "\\n", "\r": "\\r", "\t": "\\t"}


def _append_string(out: list[str], s: str) -> None:
    out.append('"')
    for c in s:
        if c in _ESCAPES:
            out.append(_ESCAPES[c])
        elif ord(c) < 0x20:
            out.append(f"\\u{ord(c):04x}")
        else:
            out.append(c)
    out.append('"')
