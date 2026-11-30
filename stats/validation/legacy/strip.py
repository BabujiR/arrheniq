"""Copies SingleRegression.java and MultipleRegression.java without the parts that need eSTAR's services: the
report helpers and the main methods (the calculations are untouched)."""

import re
import sys
from pathlib import Path

source, target = Path(sys.argv[1]), Path(sys.argv[2])


def clean(s: str) -> str:
    s = re.sub(r"import com\.enviroapps\.eapharmics\.(services|ui)\.[^;]+;\n", "", s)
    s = s.replace("import com.enviroapps.eapharmics.vo.newstudy.RegressionDataContainerVO;\n", "")
    return s.replace("import javax.sound.sampled.DataLine;\n", "")


s = clean((source / "SingleRegression.java").read_text(encoding="latin-1"))
s = s[:s.index("\tpublic static List getSingleRegressionReportData(String studyId, String productTestId,\n")] + "}\n"
(target / "SingleRegression.java").write_text(s, encoding="latin-1")

s = clean((source / "MultipleRegression.java").read_text(encoding="latin-1"))
s = s[:s.index("\t/**\n\t * @param args")] + s[s.index("\t/**\n\t * @return the sumWithinGroups"):]
(target / "MultipleRegression.java").write_text(s, encoding="latin-1")
