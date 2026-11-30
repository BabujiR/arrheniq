# eSTAR parity check (URS-EVA-010)

`estar.single-regression@1.0.0` and `estar.multiple-regression@1.0.0` transcribe eSTAR's `SingleRegression` and
`MultipleRegression` (EAPharmics, Java) so that migrated studies show the numbers eSTAR showed. This folder checks
the transcription against **eSTAR's own code**:

- `LegacyHarness.java` runs the legacy classes on the cases of `../datasets/estar_parity.json` (eSTAR's own
  examples, the ArrheniQ reference datasets, 40 seeded random cases);
- `run.sh` compiles the legacy classes from a checkout of the old sources (`ESTAR=/path/to/EAPharmics`), with the
  report helpers and `main` methods cut out by `strip.py` (they need eSTAR's services; the calculations are
  untouched), runs the harness and writes `../expected/estar_legacy.json`. Nothing of eSTAR is copied into this
  repository;
- `tests/test_estar.py` compares: slopes, intercepts, R², the ok flags and eSTAR's shelf life identical; bands
  within 10⁻⁹ relative; p-values within 10⁻¹². The only difference is the t quantile (commons-math 2.1 inverts the
  t distribution numerically, SciPy exactly; they differ by less than 2·10⁻¹⁰ relative).

When real eSTAR data is available (golden-data plan), add the studies to the datasets, rerun `run.sh` and compare
with the values eSTAR's reports showed.

## Differences between eSTAR and ArrheniQ's corrected algorithms

| | eSTAR (parity mode) | ArrheniQ (`q1e.*`) |
|---|---|---|
| Arithmetic | BigDecimal, 13 significant digits at every step; the single-regression slope keeps the dividend's scale | double precision, exact sums, residuals summed directly |
| t with both limits | one-sided 95 % (a 90 % two-sided band) | two-sided 95 % per ICH Q1E (one-sided with one limit) |
| Times | whole months; bands at months 0–72 | any time; bands at any times |
| Shelf life | last month of the run of “ok” from month 0, read by the user; capped at 72 | the crossing solved exactly, per limit and batch; then the Q1E extrapolation limit and rounding down to a protocol time point |
| Too little data | t = 0 or p = 0 silently (zero-width band, “separate” model) or an exception | explicit errors (URS-EVA-004) |
| Extrapolation | none | ICH Q1E decision tree (rules A0–A7) |
| R² | correlation of the data (first value per month) with the line | 1 − SSE/Syy over all results |
| Crossing on a whole month | can fall either way in the 13-digit arithmetic | exact |
