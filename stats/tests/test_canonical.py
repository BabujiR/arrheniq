"""Canonical JSON v1 must be byte for byte what the app writes (kernel.audit.CanonicalJson); the expected
values below were produced by the Java implementation."""

from decimal import Decimal

import pytest

from arrheniq_stats import canonical

# what the app sends (Jackson writes BigDecimal as given, e.g. 99.10 and 1E+3)
SENT = ('{"zeta":[99.10,0.000,1E+3,-0.50,7,12],"alpha":"quote \\" backslash \\\\ tab \\t nl \\n bell \\u0007 \u00e9 \\ud83d\\ude00",'
        '"Beta":true,"\\ud83d\\ude00key":null,"\u00ffkey":false,"\\uff01key":1,"nested":{"b":12.3450,"a":[]}}')
JAVA = '{"Beta":true,"alpha":"quote \\" backslash \\\\ tab \\t nl \\n bell \\u0007 é 😀","nested":{"a":[],"b":12.345},"zeta":[99.1,0,1000,-0.5,7,12],"ÿkey":false,"😀key":null,"！key":1}'
JAVA_SHA256 = "fa52ff4a04f21c440f198333a9bfc839fdd41bde643db7c2a153432c78894e87"


@pytest.mark.urs("URS-EVA-005")
def test_same_bytes_and_hash_as_the_app():
    value = canonical.parse(SENT)
    assert canonical.write(value) == JAVA
    assert canonical.sha256_hex(value) == JAVA_SHA256


def test_numbers_are_exact_and_plain():
    assert canonical.write([Decimal("1.50"), Decimal("0E-7"), Decimal("-0.0"), Decimal("1.2E+5"), 3]) \
        == "[1.5,0,0,120000,3]"
    assert canonical.parse("[0.1]") == [Decimal("0.1")]


def test_floats_are_refused_in_input_and_written_exactly_in_output():
    with pytest.raises(TypeError):
        canonical.write([0.1])
    assert canonical.write_output({"x": 0.1, "y": 1e-05, "z": 0.0}) == '{"x":0.1,"y":1e-05,"z":0}'
    with pytest.raises(ValueError):
        canonical.write_output([float("nan")])
    with pytest.raises(ValueError):
        canonical.parse("[NaN]")


def test_keys_sort_in_utf16_order_like_java():
    # U+FF01 sorts after a surrogate pair in UTF-16 (Java) although its code point is smaller
    assert canonical.write({"\uff01": 1, "\U0001F600": 2}) == '{"\U0001F600":2,"\uff01":1}'
