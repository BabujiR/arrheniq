# S5 walkthrough: evaluations, shelf life and eSTAR parity, about 20 minutes

The S5 demo for a stability statistician and a subject-matter expert (SME) who know eSTAR. It starts from approved
results and goes through an ICH Q1E evaluation (poolability, confidence bound, the extrapolation rules and the
proposed shelf life), the same data in eSTAR parity mode, what is stored and why it can't change, and the second
person's signature. Then the two items carried from S4: OOT and replicate limits per specification, and a study
that completes by itself. Each step lists who is signed in, what to do and what to point out. The questions at the
end are what we want the statistician and the SME to answer; the decisions to confirm are listed in
[s5.md](s5.md#closing-s5).

## Before the session (5 minutes, once)

1. Start from a clean database, a fresh Keycloak (the dev realm has a new user, `sstatistician`) and the statistics
   engine: in `infra/compose`, `docker compose down -v`, then `docker compose up -d --build`. Start the backend with
   the local profile. The log shows the earlier demo lines and `Demo evaluation data created`.
2. Start the frontend (`pnpm dev`).
3. Two browser windows, one normal and one private. Every password is `dev-password`.

| User | Role at NJ | Used for |
|------|------------|----------|
| `sstatistician` (Stan Statistician) | statistician | running evaluations |
| `qapprover` (Quinn Approver) | QA approver | signing the evaluation, reopening a result |
| `smanager` (Sam Manager) | stability manager | the specification change, completing a study |

What the demo data holds, on top of the S4 data: three lots of PAR-500, **E-2501, E-2502 and E-2503**, on
long-term stability (25 °C / 60 % RH, protocol PRT-PAR-500-LT, 0 to 36 months), placed thirteen months ago and
tracked on paper until now (back-entries). Initial to 12M are pulled, every result is entered by Ana, reviewed by
Rita and approved by Quinn. The assay falls by about 0.2 % a month; E-2502 starts lowest.

The review and approval signatures of these lots are **local demo signatures**: they exist only in the local
profile and are marked with the issuer `local-demo.arrheniq.invalid`, so they can never pass as real ones. Every
signature you give in this walkthrough is real (password asked again).

## The walkthrough

**1. What can be evaluated (sstatistician, 2 min).** Sign in as `sstatistician`. Open **Evaluations**: no
evaluation yet, and no orange warning, so the statistics engine is reachable. **New evaluation**: the list offers
only product · test · condition combinations with approved numeric results at your sites. Choose
**PAR-500 · Assay (HPLC) · 25 °C / 60 % RH (3 lots, 15 results)**. The three lots are ticked; the chart shows their
approved results. *Say:* “Only approved results can be evaluated. In eSTAR the statistician picked results in the
report screen, approved or not.”

**2. ICH Q1E (sstatistician, 4 min).** Method **ICH Q1E**. Scenario: intended storage *Room temperature*, no
significant change at accelerated, intermediate *Not tested*, *little or no change* off, *amenable to statistical
analysis* on. **Run evaluation**. The evaluation opens:
- **Model: common slope.** The equal-slopes test has p ≈ 0.5 (above 0.25, so the slopes are pooled), the
  equal-intercepts test p < 0.25 (the lots start at different levels), so each lot keeps its own intercept.
- **Statistical estimate:** about 23 months, where the lower 95 % confidence bound of E-2502 meets 95.0 %.
- **Extrapolation limit (A6): 24 months**, twice the 12 months of long-term data, at most 12 months beyond them. The
  rule's text is under the results.
- **Proposed shelf life: 18 months**, the estimate rounded down to a time point of the protocol.

Hover over the chart: the values and the band of each lot at that month. The dashed lines are the specification,
the dotted line the proposed shelf life. *Say:* “Poolability, the bound and the decision tree are ICH Q1E, in a
validated engine with a version number. eSTAR had the regression but not the decision tree.”

**3. What is stored (sstatistician, 2 min).** Under the chart, the input data exactly as sent to the engine; on the
right the algorithm `q1e.shelf-life@1.0.0` and the SHA-256 of the input and of the output. There is no Sign button:
Stan ran it, so someone else signs. *Say:* “The evaluation is a snapshot: the data, the algorithm version and the
answer, with their hashes. The database refuses any change to them. If a result is corrected, that is a new
evaluation.”

**4. eSTAR parity (sstatistician, 2 min).** **New evaluation**, the same data, method **eSTAR compatible**, run.
Badge *eSTAR parity*, algorithm `estar.multiple-regression@1.0.0`: the same common-slope model, eSTAR's band and
its shelf life, the last whole month whose band is within the limits: **23 months**. *Say:* “This reproduces the
numbers of eSTAR's reports exactly; we checked it against eSTAR's own code. It is there to compare with past
reports and for migrated studies, not for new shelf-life claims.”

**5. The engine is down (sstatistician, 1 min, optional).** Stop the engine (`docker compose stop stats`) and reload
**Evaluations**: the orange warning says new evaluations can't run; the stored ones open as before. Start it again
(`docker compose start stats`).

**6. The signature (qapprover, 2 min).** In the other window sign in as `qapprover`, open **Evaluations** and the
ICH Q1E evaluation. **Approve and sign**, with a comment, password again: status **SIGNED**, the signature with
meaning *Approved*, Quinn's name and the time. *Say:* “The signature covers both hashes, so it is bound to exactly
this input and this result.”

**7. OOT and replicate limits per specification (smanager, 3 min).** Sign in as `smanager`. **Specifications** →
SPEC-PAR-500 → **New version**. Two new columns: **OOT % (fall / rise)**, with the test library's 2 % as the
placeholder, and **Replicate limits**. Assay: OOT fall `1.5`. Dissolution: replicate limits each ≥ `75`. Try OOT
`0`: refused (more than 0, at most 100 %). Save: the changed cells are highlighted against version 1, and the
impact preview lists them as *tighter*. *Say:* “eSTAR had one alert variance per test for every product. Now a
specification can tighten it, and the replicate limits that eSTAR left to the analyst are checked on entry.”
Discard the draft or leave it in draft.

**8. A study completes by itself (smanager, then qapprover, 3 min).** As `smanager`, open study E-2501 (lot E-2501)
and its schedule: Initial to 12M completed, 18M, 24M and 36M scheduled. Cancel those three, each with the reason
“Study shortened per change control CC-2026-031”. After the third, the study is **COMPLETED**, and a green banner says
when. In the audit trail: STUDY_COMPLETE. (The stability managers are notified; Sam did it himself, so his bell
stays quiet.) As `qapprover`, open E-2501 12M, reopen the assay with a reason: the time point is back in testing and
the study is **APPROVED** again (STUDY_REOPEN with the reason). *Say:* “eSTAR closed studies by hand. Here a study
is complete when nothing is left to pull or test.”

## Questions for the statistician and the SME

1. Are the ICH Q1E rules as implemented right: the extrapolation limits by storage and scenario (rules A0–A7), and
   the proposed shelf life rounded down to a protocol time point?
2. With separate slopes, is the residual mean square of all batches right (FDA approach, as eSTAR), or should each
   batch use its own regression?
3. Is the two-sided 95 % bound with both limits right for assay, where eSTAR's band was narrower?
4. Parity mode: is it enough as a comparison with eSTAR's reports, and should migrated studies default to it?
5. Weeks and days converted at 30.4375 days a month: acceptable for evaluations?
6. Should OOT % and replicate limits be per specification (as now), per product, or both?
7. Should a completed study need a sign-off (for example by the stability manager), or is completing by itself
   enough?
