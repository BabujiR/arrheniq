"""Service tokens: the engine answers only the ArrheniQ app (ADR 0002).

The app signs a short-lived JWT (HS256) with the secret both share (``ARQ_STATS_SECRET``, at least 32 bytes):
``iss`` arrheniq-app, ``aud`` arrheniq-stats, ``iat`` and ``exp`` at most 5 minutes apart, ``jti``, and the tenant
(``ten``) for the logs. Anything else is refused: another algorithm (no ``none``), a bad signature, an expired or
future token, another audience.
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
from dataclasses import dataclass

ISSUER = "arrheniq-app"
AUDIENCE = "arrheniq-stats"
MAX_LIFETIME_SECONDS = 300
LEEWAY_SECONDS = 5
MIN_SECRET_BYTES = 32


class TokenError(Exception):
    """The token is missing or invalid; the message says why (never logged with the token)."""


@dataclass(frozen=True)
class Caller:
    tenant: str | None
    token_id: str


def check_secret(secret: str | None) -> bytes:
    if not secret or len(secret.encode("utf-8")) < MIN_SECRET_BYTES:
        raise ValueError(f"ARQ_STATS_SECRET must be set to at least {MIN_SECRET_BYTES} bytes")
    return secret.encode("utf-8")


def verify(authorization: str | None, secret: bytes, now: int) -> Caller:
    """Verifies ``Authorization: Bearer <jwt>`` at ``now`` (seconds since the epoch)."""
    if not authorization or not authorization.startswith("Bearer "):
        raise TokenError("missing bearer token")
    token = authorization[len("Bearer "):].strip()
    parts = token.split(".")
    if len(parts) != 3:
        raise TokenError("malformed token")
    try:
        header = json.loads(_b64decode(parts[0]))
        claims = json.loads(_b64decode(parts[1]))
        signature = _b64decode(parts[2])
    except (ValueError, UnicodeDecodeError) as e:
        raise TokenError("malformed token") from e
    if not isinstance(header, dict) or header.get("alg") != "HS256" or header.get("typ", "JWT") != "JWT":
        raise TokenError("unsupported token algorithm")
    expected = hmac.new(secret, f"{parts[0]}.{parts[1]}".encode("ascii"), hashlib.sha256).digest()
    if not hmac.compare_digest(expected, signature):
        raise TokenError("bad signature")
    if not isinstance(claims, dict):
        raise TokenError("malformed token")
    if claims.get("iss") != ISSUER or claims.get("aud") != AUDIENCE:
        raise TokenError("wrong issuer or audience")
    iat, exp = claims.get("iat"), claims.get("exp")
    if not isinstance(iat, int) or not isinstance(exp, int) or isinstance(iat, bool) or isinstance(exp, bool):
        raise TokenError("missing iat or exp")
    if exp - iat > MAX_LIFETIME_SECONDS or exp <= iat:
        raise TokenError("token lifetime too long")
    if iat > now + LEEWAY_SECONDS:
        raise TokenError("token issued in the future")
    if exp < now - LEEWAY_SECONDS:
        raise TokenError("token expired")
    jti = claims.get("jti")
    if not isinstance(jti, str) or not jti:
        raise TokenError("missing jti")
    tenant = claims.get("ten")
    return Caller(tenant if isinstance(tenant, str) else None, jti)


def sign(claims: dict, secret: bytes) -> str:
    """Signs claims as the app does (used by the tests)."""
    header = _b64encode(json.dumps({"alg": "HS256", "typ": "JWT"}, separators=(",", ":")).encode())
    payload = _b64encode(json.dumps(claims, separators=(",", ":")).encode())
    sig = hmac.new(secret, f"{header}.{payload}".encode("ascii"), hashlib.sha256).digest()
    return f"{header}.{payload}.{_b64encode(sig)}"


def _b64decode(part: str) -> bytes:
    if not part or any(c not in _B64URL for c in part):
        raise ValueError("not base64url")
    return base64.urlsafe_b64decode(part + "=" * (-len(part) % 4))


def _b64encode(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


_B64URL = set("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_")
