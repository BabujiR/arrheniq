#!/usr/bin/env bash
# Regenerates validation/expected/estar_legacy.json by running eSTAR's own regression code (URS-EVA-010).
# Needs a JDK and a checkout of the legacy EAPharmics sources:
#
#   ESTAR=/path/to/EAPharmicsLegacy/EAPharmics validation/legacy/run.sh        (from stats/)
#
# The legacy classes are compiled from that checkout into a temporary folder (the report helpers and main methods,
# which need eSTAR's services and database, are cut out first); nothing of eSTAR is copied into this repository.
set -euo pipefail
: "${ESTAR:?set ESTAR to the EAPharmics folder of the legacy checkout}"
here="$(cd "$(dirname "$0")" && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
src="$ESTAR/src/java/com/enviroapps/eapharmics"
jar="$ESTAR/lib/commons-math-2.1.jar"
mkdir -p "$work/src/com/enviroapps/eapharmics/regression" "$work/src/com/enviroapps/eapharmics/util/math" \
         "$work/src/com/enviroapps/eapharmics/vo/newstudy"
cp "$src/regression/BatchData.java" "$work/src/com/enviroapps/eapharmics/regression/"
cp "$src/util/math/MathFunction.java" "$work/src/com/enviroapps/eapharmics/util/math/"
cp "$src/vo/newstudy/RegressionDataVO.java" "$src/vo/newstudy/RegressionInputVO.java" \
   "$work/src/com/enviroapps/eapharmics/vo/newstudy/"
python3 "$here/strip.py" "$src/regression" "$work/src/com/enviroapps/eapharmics/regression"
javac -nowarn -encoding latin1 -cp "$jar" -d "$work/classes" $(find "$work/src" -name '*.java')
javac -nowarn -cp "$work/classes" -d "$work/classes" "$here/LegacyHarness.java"
python3 "$here/cases.py" | java -cp "$work/classes:$jar" LegacyHarness > "$work/out.jsonl"
python3 - "$work/out.jsonl" "$here/../expected/estar_legacy.json" <<'PY'
import json, sys
rows = [json.loads(l) for l in open(sys.argv[1])]
out = {"about": "Outputs of eSTAR's own SingleRegression / MultipleRegression (EAPharmics Java, commons-math 2.1) on "
       "validation/datasets/estar_parity.json, produced by validation/legacy/LegacyHarness.java. Rows: [month, "
       "regression, lowerBand, upperBand, okFlag]. Do not edit: regenerate with validation/legacy/run.sh.",
       "results": {r["id"]: r["batches"] for r in rows}}
open(sys.argv[2], "w").write(json.dumps(out, separators=(",", ":")) + "\n")
PY
echo "validation/expected/estar_legacy.json written from $ESTAR"
