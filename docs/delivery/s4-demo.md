# S4 walkthrough: testing, results, flags, import and review, about 15 minutes

The S4 demo for a subject-matter expert (SME) who knows eSTAR: from starting the testing of pulled samples to
entering results with qualifiers, the OOS and OOT flags, an import from Excel, the OOS list and its investigation,
then the level-1 review, the final approval that locks the results, a rejection and a reopened result. Each step
lists who is signed in, what to do and what to point out. The questions at the end are what we want the SME to
answer; the eSTAR differences to confirm are listed in [s4.md](s4.md#closing-s4).

## Before the session (5 minutes, once)

1. Start from a clean database and a fresh Keycloak (the dev realm has a new user, `rreviewer`):
   `docker compose down -v`, `docker compose up -d`, then start the backend with the local profile. The log shows
   `Demo data created`, `Demo studies created`, `Demo pulls, inventory and labels created` and
   `Demo results created`.
2. Start the frontend (`pnpm dev`).
3. Two browser windows, one normal and one private. Every password is `dev-password`.

| User | Role at NJ | Used for |
|------|------------|----------|
| `aanalyst` (Ana Analyst) | QC analyst | starting tests, entering and importing results, corrections |
| `rreviewer` (Rita Reviewer) | reviewer, level 1 | level-1 review and signature, rejection |
| `qapprover` (Quinn Approver) | QA approver | final approval and signature, reopening |
| `smanager` (Sam Manager) | stability manager | the OOS notice and the investigation link |

What the demo data holds, on top of the S3 data (product PAR-500, site NJ). The assay's out-of-trend limits are
set to 2 % in the test library (eSTAR's alert variance).

| Lot · time point | What it shows |
|------------------|---------------|
| P-2611 accelerated · 3M | pulled (S3), testing not started yet |
| P-2604 long-term · Initial | back entry; all four tests submitted by Ana, waiting for the level-1 review |
| P-2604 · 3M | submitted; assay 97.4 % out of trend (fell 2.2 % since the initial); total impurities rejected by Rita back to Ana |
| P-2604 · 6M | testing started 5 days after the pull (late); assay 94.3 % OOS and OOT, submitted (Sam was notified); total impurities a draft “&lt;0.05”; dissolution not entered yet |

Reviews and approvals are e-signatures, so none is in the demo data: they are done live in steps 6 and 7.

## The walkthrough

**1. Start testing (aanalyst, 1 min).** Sign in as `aanalyst`. Open **Testing**: P-2611 accelerated 3M is
“not started”, the three P-2604 time points are in testing. Tick P-2611 3M, **Start testing**, today, confirm. It
moves to “in testing”. *Say:* “Testing starts on a date, by someone, never before the pull; eSTAR set the start date
itself when it auto-pulled.”

**2. Enter results (aanalyst, 2½ min).** Click the P-2611 3M row: one card per planned test with its
specification. Assay: type `99,1` and **Save draft**: refused, the decimal comma is pointed at the field. Type
`99.1` and `<LOQ`, save: the reportable result is 99.1 and the card is marked **mixed** (the qualified replicate is
left out of the mean). Now type `99.1` and `99.6`, save: the reportable result is 99.4 (unrounded 99.35, rounded
half up to the specification's one decimal). Total impurities: `<LOQ`: the reportable result is “&lt;LOQ”, a
qualifier, not a number. Appearance: `Conforms`. **Submit for review** on each (Rita is told there are results to
review). *Say:* “The server calculates and rounds, not the browser; eSTAR rounded in binary floating point and gave
1.00 for 1.005." The assay
shows no trend: it is the first result of this study (the initial came from release testing).

**3. The flags (aanalyst, 2 min).** Open P-2604 6M (Testing, or the study's schedule). The assay is red with
**OOS** and **OOT**: “94.3 outside the specification 95.0–105.0; fell 3.18 % from 97.4 at the previous time point
(limit 2 %)”. Open P-2604 3M: the assay is purple, **OOT** only. Total impurities shows “Sent back by Rita Reviewer:
Re-integrate the peak at RRT 0.82…”: change `0.18` to `0.17`, save and submit again. *Say:* “The flags are
evaluated when the result is saved and stored with why; eSTAR coloured the fields on screen and found OOT only in a
report.”

**4. Import from Excel (aanalyst, 2 min).** On Testing, **Import results**, choose Excel, **Download template**:
one row per open result (P-2604 6M total impurities with its draft, P-2604 6M dissolution with six replicate
columns), the specification shown for reading. In Excel: dissolution `88 90 87 89 91 86` and the test date; add a
row for `P-2604`, `9M`, `ASSAY`, `99`. Upload it: the preview shows the dissolution OK (reportable 89), the
impurities “replaces draft”, and the 9M row rejected (“time point 9M isn't in testing”). **Import 2
results as drafts**; follow the link to the 6M page and submit them. *Say:* “Nothing is saved until you import,
and then all or nothing; if someone changed a result after your preview, the import stops. The file is kept with its
checksum in the audit trail.”

**5. OOS list and investigation (smanager, 1 min).** Second window, `smanager`. The bell: “OOS: … 6M Assay (HPLC)”.
Open **OOS / OOT**: every flagged result with why, filter OOS. Click the row, **Link investigation…**, `OOS-2026-017`.
*Say:* “The OOS report was a Jasper report in eSTAR; here it is a live list, and QA is told when an OOS result is
submitted.”

**6. Level-1 review (rreviewer, 2 min).** Sign in as `rreviewer`. **Review** lists the time points waiting for
her, oldest first, with their OOS / OOT counts. Open P-2604 Initial: the review bar shows “level-1 review, then final
approval” and the **Back entry** exception. **Select all**, **Review and sign**, password: the tests are
L1 APPROVED, “reviewed by Rita Reviewer …”. Open P-2604 3M: the assay shows **OOT**, the total impurities
**Edited** and **Rejected before**. Review the 3M results too. *Say:* “Review by exception: what needs a look is
marked; the signature covers exactly the selected results at the versions shown. Whoever entered a result can't
review or approve it.”

**7. Final approval, lock and reopen (qapprover, 2½ min).** Sign in as `qapprover`. Review now lists P-2604
Initial and 3M under “Approve”. Open Initial, select all, **Approve and sign**: the tests are APPROVED and the time
point COMPLETED with today's date. *Say:* “Approved results are locked, also in the database itself; eSTAR's data
lock had one shared password.” On the assay, **Reopen…** with “Replicate 2 transcribed wrongly (NB-12/34 p. 7)”:
the result is a draft again, marked **Reopened**, and the time point is back in testing. In Ana's window the bell
shows “Reopened: … Assay”; she corrects and submits it, and it goes through review and approval again.

**8. The audit trail (any user, 1 min).** On the P-2604 study, open the record history: results saved field by
field (with the import's file name as the reason), submissions, flags, the investigation link, the rejection with
its reason, both signatures, the approval and completion, the reopening with its reason.

## Questions for the SME

1. Approval: double (level 1, then QA) or single at their sites? Per time point with selected tests, or must a
   whole time point always be approved together?
2. OOS: is the rounded reportable value compared with the limit (USP)? Which tests need replicate-level rules
   (dissolution S1/S2/S3, uniformity of dosage units, individual impurities)?
3. OOT: are % change limits per test what they use? Against the previous time point or the initial? Do they need a
   statistical method (regression, tolerance intervals) for registration studies?
4. Qualifiers: is “leave &lt;LOQ out of the mean and mark it mixed” their rule, or should &lt;LOQ count as a value
   (LOQ, LOQ/2, zero)?
5. Investigations: which system holds them (QMS, Trackwise, paper)? Must an OOS result have an investigation linked
   before QA can approve it?
6. Import: which instruments, CDS or LIMS do their results come from, and in which file layout?
7. Rejection and reopening: who may reopen an approved result? Should reopening need a second person or a signature?
8. Review by exception: which other exceptions matter to them (manual integration, late tests by test date, analyst
   training)?
9. Completion: is a time point complete when its results are approved, or is there a separate sign-off?

Record the answers in `docs/discovery/` (local) and put the open points on the S5 backlog.
