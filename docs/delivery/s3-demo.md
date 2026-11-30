# S3 walkthrough: pulls, inventory and labels, about 12 minutes

The S3 demo for a subject-matter expert (SME) who knows eSTAR: from the morning's reminders to recording pulls
(late, scanned, several at once), the inventory that always adds up, extra pulls and reversals, a destruction with
a witness, and sample labels with their print log. Each step lists who is signed in, what to do and what to point
out. The questions at the end are what we want the SME to answer; the eSTAR differences to confirm are listed in
[s3.md](s3.md#closing-s3).

## Before the session (5 minutes, once)

1. Start from a clean database (see the S1 walkthrough): `docker compose down -v`, `docker compose up -d`, then
   start the backend with the local profile. The log shows `Demo data created`, `Demo studies created` and
   `Demo pulls, inventory and labels created`.
2. Start the frontend (`pnpm dev`) and open Mailpit at http://localhost:8025 (reminder emails land there).
3. Two browser windows, one normal and one private. Every password is `dev-password`.

| User | Used for |
|------|----------|
| `smanager` | reminders, pulls, extra pulls, reversals, destruction, labels |
| `qapprover` | witness of the destruction |

What the demo data holds, on top of the S2 studies (product PAR-500, site NJ):

| Lot | What it shows |
|-----|---------------|
| P-2611 long-term (CH-01) | 3M pull due; labels printed for every time point, the 3M label reprinted with a reason |
| P-2611 accelerated (CH-02) | 3M already pulled, on time |
| P-2612 (CH-02) | initial pull overdue: recorded live as a late pull |
| P-2604 (CH-01) | started on paper: initial, 3M and 6M recorded on their dates from the logbook; an extra pull for a retest, and a second extra pull reversed as a mistake |

## The walkthrough

**1. The morning's reminders (smanager, 1 min).** Sign in. The bell in the header shows a count. Open it: “Pull
overdue: … Initial” (P-2612) and “Pull due: … 3M” (P-2611 long-term), each with the pull date and window. Click the
overdue one: it opens the study and is marked read. In Mailpit the same reminders arrived as one email with links.
*Say:* “Everyone who may pull at the site gets them, once; the job runs every hour by each site's own date.”

**2. A late pull (smanager, 2 min).** Open Pulls. The P-2612 initial row is red at the top. Click **Pull**: the
date is today, the units are the planned units, and a warning says the pull is late, so a comment is required.
Enter “Chamber access delayed by the alarm on 25 Nov” and record. The row leaves the work list and the overdue
banner is gone; on the study the schedule shows “pulled … · Sam Manager” and “pulled late”, and the Inventory card
has the PULL entry with the comment.

**3. A scanned pull (smanager, 1½ min).** Open lot P-2611 long-term. The Labels card shows each time point's
barcode (e.g. `260001-01` for 3M). In the schedule click **Pull** on 3M; in the scan field type a wrong code
(`260001-02`): the pull is refused (“scanned … but this is …: check the sample”). Type the right one and record.
*Say:* “A USB or Bluetooth scanner types into this field; a label from the wrong study or time point can't be
recorded.” Then click **Reverse** on that pull in the Inventory card, with a reason: the entry stays, struck
through, the units come back, and 3M is back on the work list.

**4. The inventory adds up (smanager, 1½ min).** Open lot P-2604. The Inventory card: placed (testing +
reserve), pulled, extra pulled, destroyed, remaining, reserve left. The ledger has the three back-entered pulls on
their logbook dates, the extra pull for the retest, and the second extra pull reversed (“entered against the wrong
lot”). *Say:* “Entries are never changed or deleted, not even by the database owner; a mistake is a reversal, and
placed = pulled + extra pulled + destroyed + remaining always holds.” Try an extra pull of more than the reserve
left: refused.

**5. Destruction with a witness (smanager, then qapprover, 2 min).** Still on P-2604, click **Record
destruction**. The dialog says how many units may be destroyed: only those no open time point needs. Enter 2
units, Incineration, witness Quinn Approver, and sign with the password. The ledger shows the destruction signed by
Sam Manager, “witness signature outstanding”. In the second window sign in as `qapprover`: Home lists it under
“Waiting for your signature”. Open it, **Sign as witness**, sign. Open the **Destruction form**: both signatures
with printed name, date and time and meaning; **Print**.

**6. Labels (smanager, 2 min).** Open lot P-2611 long-term, Labels card. The print log: the first print, and the
reprint of 3M with its reason. Tick 6M, choose “Standard 1D”, “PDF on Letter sheets” and print: the PDF downloads
(one label per planned unit, “copy n/m”). Tick 3M again: the button says **Reprint** and a reason is required.
Choose ZPL to show the Zebra file. *Say:* “Labels can be printed before approval; with the site setting on, a study
can't even be approved without them.”

**7. The audit trail (smanager, 1 min).** On the study, open the record history: every pull, reversal, extra pull,
destruction, signature and label print, with who, when and why.

## Questions for the SME

1. Is a pull ever more than the planned units in practice, or are extras always taken separately (eSTAR allows
   any number on the pull)?
2. Early and late pulls: is a comment enough, or does a late pull need a deviation number?
3. Do they scan today? Which label stock and printers (Zebra model, sheet labels), and which of the three
   templates matches what they print now? Which fields are missing?
4. Extra pulls: only on the latest pulled time point (eSTAR) or on any (ArrheniQ)? Who may take them?
5. Reversals: who may reverse a pull, and should reversing need a second person (QA) to approve?
6. Destruction: is one witness enough? Is the method a fixed list at their site? Which form do they print today?
7. Reminders: who should get them (everyone who pulls, only the study's owner, a group mailbox)? How many days
   before? Should overdue pulls escalate to QA after a while?
8. Labels before approval: do they print labels before QA approves the study (eSTAR BR-014)?

Record the answers in `docs/discovery/` (local) and put the open points on the S4 backlog.
