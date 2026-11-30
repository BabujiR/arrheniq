# S2 walkthrough: studies and pull schedules, about 10 minutes

The S2 demo for a subject-matter expert (SME) who knows eSTAR: from the week's pull work list to a study's
schedule, a manual date change, a back-entry, approving a study by e-signature and terminating one, with the audit
trail behind every step. Each step lists who is signed in, what to do and what to point out. The questions at the
end are what we want the SME to answer.

## Before the session (5 minutes, once)

1. Start from a clean database so the demo dates are relative to today (see the S1 walkthrough for the commands):
   `docker compose down -v`, `docker compose up -d`, then start the backend with the local profile.
   The log shows `Demo data created` and then `Demo studies created`. A database from before S2.6 also gets the
   S2 data on the next start, as long as PAR-500 doesn't exist yet.
2. Start the frontend: `cd frontend; pnpm dev`, open http://localhost:5173.
3. Two browser windows, one normal and one private. Every password is `dev-password`.
4. A fresh database also gets the S3 demo data (pulls, labels, reminders). It changes one S2 detail: lot P-2611's
   accelerated 3M pull is already recorded, so only its long-term 3M pull is due.

| User | Who | Used for |
|------|-----|----------|
| `smanager` | Sam Manager, stability manager at New Jersey QC | work list, date changes, back-entry, termination |
| `qapprover` | Quinn Approver, QA at New Jersey QC | approving a study by e-signature |
| `tadmin` | Tara Admin, tenant administrator | the site's scheduling settings and holidays |
| `bmanager` | stability manager at Tenant B | shows that tenants can't see each other |

What the demo data holds (product PAR-500, Paracetamol 500 mg tablets, site NJ):

| Lot | Study | State | What it shows |
|-----|-------|-------|---------------|
| P-2611 | two studies: 25 °C/60 % RH (CH-01) and 40 °C/75 % RH (CH-02) | approved | 3M pulls due now; the long-term 6M pull moved by hand; initial pulls cancelled (results from batch release) |
| P-2612 | 40 °C/75 % RH (CH-02) | approved | initial pull overdue |
| P-2615 | 40 °C/75 % RH (CH-02) | approved | 3M pull falls on next week's Sunday and is moved to Friday by the weekend rule |
| P-2604 | 25 °C/60 % RH (CH-01) | approved, back-entry | started on paper seven months ago; initial, 3M, 6M back-entered |
| P-2613 | 40 °C/75 % RH (CH-02) | in review | approved live in step 6 |
| P-2614 | 40 °C/75 % RH (CH-02) | draft | |

## The walkthrough

**1. Home (smanager, 1 min).** Sign in as `smanager`. Point out the “Pulls this week” card: overdue, due now,
later this week, and the next pulls. *Say:* “This is the first thing a stability coordinator sees in the morning.”

**2. Pull work list (smanager, 2–3 min).** Click “Open work list” on the Home card, or Pulls in the menu. The page
opens on the week list for the current week (Monday to Sunday). Each row is one pull: one time point of one study.
- **Overdue first.** The initial pull of lot P-2612 (column “Product · lot”: `PAR-500 · lot P-2612`; the Study column shows its study ID, e.g. `260007`) is at the top, in red, with a banner above the list: its pull window
  (pull date ± 3 days) has ended and it hasn't been pulled. Overdue pulls are listed in every week you look at, not
  only the week of their date, so a late pull can't be lost by paging forward.
- **Due now.** The two P-2611 3M pulls (one per chamber) are DUE: today is inside their window. A due pull is
  also listed even when its date is in next week, as long as its window has started (on a Sunday the window of
  Monday's pull already has).
- **The columns:** pull date, window, state, study, time point, product and lot, condition, chamber, units to
  pull, site. Hover the product or chamber for the full name.
- **Pull dates moved by a rule.** Click › to go to next week. The P-2615 3M pull is on a Friday with `*` after the
  date: its calculated date is a Sunday, and the site rule moves Sunday pulls to the previous working day. Hover the
  date: “Sunday → previous working day”. The original date and the rule are kept on the study's schedule too.
- **Filters** (they only filter what's on screen): choose chamber CH-02, and the list shrinks to the pulls in that
  chamber; then click state “Overdue”, and only P-2612 is left. Clear the chamber (×) and set state back to All.
- **Export CSV** downloads exactly the rows shown (`pulls-<from>-to-<to>.csv`); open it in Excel. *Ask:* which
  columns are missing for the chamber walk?
- **Paging:** ‹ and › move a week back or forward; “This week” returns to the current week. Clicking a row opens
  the study.

**3. Month calendar (smanager, 1 min).** Switch to Month and page to December. Weekends and the site holidays (24
and 25 Dec) are shaded; today is outlined; each pull is colour-coded by state. Hover “Holiday”. *Ask:* would they
plan the chamber walk from this view or from the list?

**4. A study's schedule and a manual change (smanager, 2 min).** Click the P-2611 long-term pull (CH-01). On the study page
the schedule shows every time point with its calculated date, pull date, window and state. The 6M pull was moved
by hand: show the reason (“Chamber CH-01 is serviced that week”) next to it; the audit trail has who changed it,
when, and the old and new date. Change another future pull date yourself; a reason is required, and the work list shows
the new date.

**5. Back-entry (smanager, 1 min).** Open Studies, then lot P-2604. The study was started on paper before
ArrheniQ: the attestation text, who attested and when are shown, and the initial, 3M and 6M pulls are BACK ENTRY, not
overdue (their results are entered later, S3/S4). They don't appear as overdue on the work list.

**6. Approve a study (qapprover, 1 min).** In the private window sign in as `qapprover`. Home lists study P-2613
under “Waiting for your signature”. Open it, Approve, sign with the password. The schedule is generated in the same
step; back in the `smanager` window, the work list shows its pulls (refresh the page).

**7. Terminate a study (smanager, 1 min).** Open the P-2612 study (the overdue one), Terminate, give a reason and
sign. Its open pulls become TERMINATED and leave the work list; the overdue banner is gone.

**8. Site calendar (tadmin, 30 s).** Sign in as `tadmin`, Administration → Scheduling: the NJ holidays and the
weekend rules the schedules used. Changing them affects studies approved afterwards, not existing schedules.

**9. Tenant isolation (bmanager, 30 s).** Sign in as `bmanager`: the Pulls page is empty, Tenant A's studies are
invisible.

## Questions for the SME

1. Is “overdue = the pull window has passed” right, or is a pull overdue from the day after the pull date?
2. Is ± 3 days the right default window? Different windows by time point (e.g. ± 7 days after 12 months)?
3. What do they do with an overdue pull today in eSTAR (pull late with a deviation, skip, cancel)? Who decides?
4. Which columns does the printed or exported pull list need for the chamber walk (shelf position, container,
   number of units by test)?
5. Do they plan by week or by month? Do they need a pull list per chamber or per analyst?
6. Holidays: one calendar per site, maintained by whom? Should changing a holiday move pulls already scheduled?
7. Would e-mail reminders or a calendar subscription (Outlook) for due pulls be used?
8. Back-entry: is the attestation text enough, or do they need the paper logbook attached?

Record the answers in `docs/discovery/` (local) and put the open points on the S3 backlog.
