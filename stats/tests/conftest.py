"""Shared fixtures. The ``urs`` marker records which requirements a test verifies (ADR 0015)."""

import pytest

SECRET = "local-stats-secret-0123456789abcdef"


@pytest.fixture
def secret() -> str:
    return SECRET
