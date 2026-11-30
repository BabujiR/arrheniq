"""Service tokens (ADR 0002): only the app, with a fresh token signed with the shared secret, gets an answer."""

import pytest

from arrheniq_stats import auth

# made by the app (evaluation.ServiceToken) at 1796000000 for tenant a0000000-…-00a with the local secret
JAVA_TOKEN = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJhcnJoZW5pcS1hcHAiLCJhdWQiOiJhcnJoZW5pcS1zdGF0cyIsImlhdCI6MTc5NjAwMDAwMCwiZXhwIjoxNzk2MDAwMDYwLCJqdGkiOiIxMTExMTExMS0yMjIyLTQzMzMtODQ0NC01NTU1NTU1NTU1NTUiLCJ0ZW4iOiJhMDAwMDAwMC0wMDAwLTQwMDAtODAwMC0wMDAwMDAwMDAwMGEifQ.HF_DUmcwBdElmzIoLoawUjq0kaJoTSp3x6-ck0-lHEk"
ISSUED = 1796000000


def claims(**changes):
    base = {"iss": "arrheniq-app", "aud": "arrheniq-stats", "iat": ISSUED, "exp": ISSUED + 60, "jti": "t-1"}
    return {k: v for k, v in (base | changes).items() if v is not None}


@pytest.mark.urs("URS-SEC-001")
def test_the_apps_token_is_accepted(secret):
    caller = auth.verify("Bearer " + JAVA_TOKEN, auth.check_secret(secret), ISSUED + 30)
    assert caller.tenant == "a0000000-0000-4000-8000-00000000000a"
    assert caller.token_id == "11111111-2222-4333-8444-555555555555"


@pytest.mark.urs("URS-SEC-001")
@pytest.mark.parametrize("header, now, why", [
    (None, ISSUED, "missing"),
    ("Basic abc", ISSUED, "missing"),
    ("Bearer " + JAVA_TOKEN, ISSUED + 120, "expired"),
    ("Bearer " + JAVA_TOKEN, ISSUED - 60, "future"),
    ("Bearer " + JAVA_TOKEN[:-2] + "AA", ISSUED, "signature"),
    ("Bearer x.y", ISSUED, "malformed"),
])
def test_bad_tokens_are_refused(secret, header, now, why):
    with pytest.raises(auth.TokenError, match=why):
        auth.verify(header, auth.check_secret(secret), now)


@pytest.mark.parametrize("bad, why", [
    (claims(aud="someone-else"), "audience"),
    (claims(iss="intruder"), "issuer"),
    (claims(exp=ISSUED + 3600), "lifetime"),
    (claims(jti=None), "jti"),
    (claims(iat=None), "iat"),
])
def test_claims_are_checked(secret, bad, why):
    key = auth.check_secret(secret)
    with pytest.raises(auth.TokenError, match=why):
        auth.verify("Bearer " + auth.sign(bad, key), key, ISSUED)


def test_other_algorithms_and_other_secrets_are_refused(secret):
    key = auth.check_secret(secret)
    none = auth._b64encode(b'{"alg":"none","typ":"JWT"}') + "." + JAVA_TOKEN.split(".")[1] + "."
    with pytest.raises(auth.TokenError):
        auth.verify("Bearer " + none, key, ISSUED)
    other = auth.check_secret("another-secret-of-at-least-32-bytes!!")
    with pytest.raises(auth.TokenError, match="signature"):
        auth.verify("Bearer " + auth.sign(claims(), other), key, ISSUED)


def test_short_secrets_are_refused():
    with pytest.raises(ValueError):
        auth.check_secret("too-short")
    with pytest.raises(ValueError):
        auth.check_secret(None)
