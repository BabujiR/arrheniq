"""The expected outputs that R checks (validation/expected/) are the engine's current outputs: rerun
``uv run python validation/export.py`` after changing an algorithm or a dataset."""

import importlib.util
from pathlib import Path

import pytest

VALIDATION = Path(__file__).parent.parent / "validation"
spec = importlib.util.spec_from_file_location("export", VALIDATION / "export.py")
export = importlib.util.module_from_spec(spec)
spec.loader.exec_module(export)


@pytest.mark.parametrize("name", sorted(export.SETS))
def test_expected_files_are_current(name):
    written = (VALIDATION / "expected" / f"{name}.json").read_text(encoding="utf-8")
    assert written == export.expected(name), "run: uv run python validation/export.py"
