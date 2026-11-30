# ADR 0020: Reports with Thymeleaf, openhtmltopdf and Apache POI; generated documents in WORM object storage

- **Status:** Accepted (tools chosen by the founder on 30 Nov 2026; storage details proposed by AI agent, **pending
  founder review**)
- **Date:** 2026-11-30
- **Deciders:** Founder (approver), AI engineering agent (author)
- **Relates to:** URS-RPT-001..005, ADR 0016 (e-signature binding), ADR 0019 (SQL write models)

## Context
S6 adds the GxP reports (stability summary, specification, protocol, regression, OOS/OOT, audit trail …) and the
CTD tables. A report is a record: it must show exactly what the screen shows (URS-RPT-003), carry a header and
footer with its document ID, version, who generated it and when, page x of y (URS-RPT-002), be stored so it can't
change, with a hash that a re-download matches, and be signable (URS-RPT-005). eSTAR generated reports on the fly
and kept nothing.

## Decision
1. **Templates: Thymeleaf** (plain library, own `TemplateEngine`, templates under `classpath:reports/`; no Spring MVC
   view resolution). Each report is an XHTML template filled from the **same application service the screen
   uses** (e.g. `SpecificationService.version`), never from its own queries, so values can't disagree
   (URS-RPT-003).
2. **PDF: openhtmltopdf** (maintained community fork, `io.github.openhtmltopdf`, LGPL 2.1, on Apache PDFBox 3),
   in-process. Output is **PDF/A-2b** (archival): fonts embedded (**Liberation Sans**, SIL OFL 1.1, shipped in
   `reports/fonts/` with its licence), sRGB output intent. Running header and footer by CSS paged media
   (`@page` margin boxes, `running()` elements, `counter(page)` / `counter(pages)`). Charts (S6.3) as server-built
   SVG with the library's SVG module.
3. **Word and Excel (CTD tables, S6.4): Apache POI** (Apache 2.0).
4. **Generated documents are stored write-once** behind a small `DocumentStore` interface:
   - **production:** S3-compatible object storage with **Object Lock** (bucket created with object lock;
     each object written once with a retention date, mode `COMPLIANCE`; the SHA-256 sent as the S3 checksum, so the
     store verifies it on upload);
   - **local development:** **RustFS** (Apache 2.0, S3 Object Lock) in Docker Compose, mode `GOVERNANCE` and a
     short retention so a developer can clean up. MinIO was the original plan; its community edition stopped
     publishing images in October 2025 and the repository was archived in April 2026;
   - **tests:** a write-once file-system store (refuses to overwrite, files read-only).
   The database row (`app.generated_report`) keeps the document number, parameters, template version, object key,
   SHA-256 and size; a trigger makes them immutable once the report is COMPLETED (ARQ-RPT-001). Every download is
   checked against the stored hash (ARQ-RPT-002 if it differs) and recorded in the audit trail (EXPORT).
5. **Document numbers** `RPT-<year>-<nnnnnn>` per tenant (`app.tenant_sequence`, row-locked), never reused.
6. **Signing a report** is an ArrheniQ e-signature (ADR 0016) over the report's identity and SHA-256 (meaning
   APPROVED, permission `report.sign`, re-authentication) — not a certificate signature inside the PDF. Whoever
   generated the report may sign it: the report only renders data that was already approved and signed.
7. Reports are generated synchronously (seconds); `QUEUED` / `RUNNING` stay unused until a report needs a job.

## Alternatives considered
- **JasperReports / Eclipse BIRT:** a second layout model next to the screens and a designer tool; harder to keep
  identical to the on-screen view.
- **Headless Chrome / Gotenberg:** good rendering, but another service, and output that changes with the browser
  version — awkward for documents that must be reproducible.
- **iText 7:** AGPL or commercial.
- **Storing PDFs in PostgreSQL:** simple, but no write-once guarantee below the application and heavy backups.

## Consequences
- New dependencies: `org.thymeleaf:thymeleaf` (managed by Spring Boot), `openhtmltopdf-pdfbox` 1.2.0,
  `software.amazon.awssdk:s3` (BOM), Apache POI in S6.4. Their licences are compatible with a closed SaaS.
- A local stack needs the `documents` service (RustFS) for reports; without it, generating a report fails with a
  clear error and nothing else is affected.
- The production bucket, retention period and key management are set up with the hosting (S7).
- Later (release 1.1): self-service analytics (e.g. Apache Superset) on a read-only reporting copy, clearly marked
  as not GxP records; it doesn't replace these reports.
