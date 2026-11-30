package com.arrheniq.scheduling;

import com.arrheniq.kernel.api.ApiException;
import com.arrheniq.kernel.api.ApiException.FieldError;
import com.arrheniq.kernel.audit.AuditActor;
import com.arrheniq.kernel.audit.AuditEventDraft;
import com.arrheniq.kernel.audit.AuditService;
import com.arrheniq.kernel.audit.FieldChange;
import com.arrheniq.kernel.security.Access;
import com.arrheniq.kernel.security.CurrentUser;
import com.arrheniq.kernel.security.CurrentUserHolder;
import com.arrheniq.kernel.security.RequirePermission;
import com.arrheniq.study.StudyDetails;
import com.arrheniq.study.StudyService;
import com.arrheniq.study.StudySummary;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Records pulls (URS-INV-002, URS-SCH-007): the units come out of the chamber for a scheduled time point. One
 * request records one or more pulls on the same date, all or nothing. For each: a PULL entry in the inventory
 * ledger, the time point SCHEDULED → PULLED with date, time and user, and one audit event on the study.
 *
 * <p>Rules (eSTAR BR-036/038/039b, decisions in docs/delivery/s3.md):
 * <ul>
 *   <li>the date pulled is a site calendar date, not after today and not before the on-stability date;</li>
 *   <li>units default to the planned units; fewer only with {@code inventory.partial_pull_allowed}; never more
 *       (extra units come from the reserve with an extra pull, S3.3); they come from the stock left for testing,
 *       not from the reserve;</li>
 *   <li>outside the pull window the pull is flagged EARLY or LATE and needs a comment; a back-entered pull
 *       (URS-STU-007) is exempt, its attestation covers the date;</li>
 *   <li>a scanned barcode must be this time point's ({@link SampleBarcode}), else the pull is blocked.</li>
 * </ul>
 * Needs {@code pull.perform} at each study's site. Studies are locked in a fixed order, so concurrent requests
 * can't deadlock, and a time point pulled by someone else in the meantime fails with a version conflict.
 */
@Service
public class PullService {

    static final int MAX_ITEMS = 200;
    private static final int MAX_COMMENT = 1000;
    private static final int MAX_SCAN = 100;

    /** One pull: the time point, its version as shown, and optionally the units and the scanned barcode. */
    public record Item(@Nullable UUID timepointId, @Nullable Long expectedVersion, @Nullable Integer units,
                       @Nullable String scannedLabel) { }

    /** A pull request: the date pulled, the pulls, and a comment (required when a pull is outside its window). */
    public record Request(@Nullable LocalDate pulledOn, @Nullable List<Item> items, @Nullable String comment) { }

    /** What was recorded for one time point. */
    public record Recorded(UUID timepointId, UUID studyId, String studyCode, String label, int units,
                           @Nullable String outOfWindow, UUID ledgerEntryId) { }

    private record Wanted(UUID timepointId, long expectedVersion, @Nullable Integer units,
                          @Nullable String scannedLabel) { }

    private record Tp(UUID id, UUID studyId, long version, int seq, String label, LocalDate pullDate,
                      int windowBefore, int windowAfter, int unitsPlanned, String status, boolean backEntered) { }

    private final JdbcClient jdbc;
    private final StudyService studies;
    private final InventoryLedger ledger;
    private final InventorySettings settings;
    private final AuditService audit;
    private final Access access;

    PullService(JdbcClient jdbc, StudyService studies, InventoryLedger ledger, InventorySettings settings,
                AuditService audit, Access access) {
        this.jdbc = jdbc;
        this.studies = studies;
        this.ledger = ledger;
        this.settings = settings;
        this.audit = audit;
        this.access = access;
    }

    @RequirePermission("pull.perform")
    @Transactional
    public List<Recorded> record(Request request) {
        List<Item> requested = request.items();
        List<Item> items = requested == null ? List.of() : requested;
        if (items.isEmpty() || items.size() > MAX_ITEMS) {
            throw invalid("items", "REQUIRED", "choose 1 to " + MAX_ITEMS + " time points");
        }
        LocalDate pulledOn = request.pulledOn();
        if (pulledOn == null) {
            throw invalid("pulledOn", "REQUIRED", "the date the units were pulled");
        }
        String given = request.comment();
        String comment = given == null || given.isBlank() ? null : given.trim();
        if (comment != null && comment.length() > MAX_COMMENT) {
            throw invalid("comment", "TOO_LONG", "at most " + MAX_COMMENT + " characters");
        }
        Set<UUID> seen = new HashSet<>();
        List<Wanted> wanted = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            UUID id = item.timepointId();
            Long version = item.expectedVersion();
            if (id == null || version == null) {
                throw invalid("items[" + i + "]", "REQUIRED", "time point and version");
            }
            if (!seen.add(id)) {
                throw invalid("items[" + i + "]", "DUPLICATE", "the same time point twice");
            }
            wanted.add(new Wanted(id, version, item.units(), item.scannedLabel()));
        }

        // the studies, visible and pullable at their site, locked in a fixed order
        Set<UUID> studyIds = new TreeSet<>();
        for (Wanted w : wanted) {
            studyIds.add(studyOf(w.timepointId()));
        }
        Map<UUID, StudySummary> study = new LinkedHashMap<>();
        for (UUID studyId : studyIds) {
            StudyDetails d = studies.get(studyId);           // 404 when not visible
            access.requireAt("pull.perform", d.study().siteId());
            if (!d.study().status().equals("APPROVED")) {
                throw ApiException.invalidState(d.study().status(), "PULL");
            }
            ledger.lock(studyId);
            study.put(studyId, d.study());
        }

        audit.open("pull.record");
        CurrentUser me = CurrentUserHolder.require();
        Map<UUID, List<FieldChange>> changes = new LinkedHashMap<>();
        List<Recorded> out = new ArrayList<>();
        for (int i = 0; i < wanted.size(); i++) {
            Wanted item = wanted.get(i);
            String field = "items[" + i + "]";
            Tp tp = locked(item.timepointId(), item.expectedVersion());
            StudySummary s = Objects.requireNonNull(study.get(tp.studyId()));
            if (!tp.status().equals("SCHEDULED")) {
                throw ApiException.invalidState(tp.status(), "PULL");
            }
            LocalDate today = today(s.siteId());
            if (pulledOn.isAfter(today)) {
                throw invalid("pulledOn", "IN_THE_FUTURE", "can't be after today at the site (" + today + ")");
            }
            if (pulledOn.isBefore(s.onStabilityDate())) {
                throw invalid("pulledOn", "BEFORE_START", "before the on-stability date " + s.onStabilityDate());
            }

            Integer asked = item.units();
            int units = asked == null ? tp.unitsPlanned() : asked;
            if (tp.unitsPlanned() == 0) {
                throw invalid(field + ".units", "NONE_PLANNED",
                        tp.label() + " has no units planned; use an extra pull");
            }
            if (units < 1 || units > tp.unitsPlanned()) {
                throw invalid(field + ".units", "OUT_OF_RANGE", "1 to " + tp.unitsPlanned() + " (planned for "
                        + tp.label() + "); more units come from the reserve with an extra pull");
            }
            if (units < tp.unitsPlanned() && !settings.partialPullAllowed(s.siteId())) {
                throw invalid(field + ".units", "PARTIAL_NOT_ALLOWED", "pull all " + tp.unitsPlanned()
                        + " planned units (partial pulls are not enabled for this site)");
            }

            String scan = item.scannedLabel();
            String scanned = scan == null || scan.isBlank() ? null : scan.trim();
            if (scanned != null && (scanned.length() > MAX_SCAN || !SampleBarcode.matches(scanned, s.studyCode(),
                    tp.seq()))) {
                throw invalid(field + ".scannedLabel", "SCAN_MISMATCH", "scanned '" + abbreviate(scanned)
                        + "' but this is " + SampleBarcode.of(s.studyCode(), tp.seq()) + " (study " + s.studyCode()
                        + ", " + tp.label() + "): check the sample");
            }

            String outOfWindow = null;
            if (!tp.backEntered()) {
                if (pulledOn.isBefore(tp.pullDate().minusDays(tp.windowBefore()))) {
                    outOfWindow = "EARLY";
                } else if (pulledOn.isAfter(tp.pullDate().plusDays(tp.windowAfter()))) {
                    outOfWindow = "LATE";
                }
            }
            if (outOfWindow != null && (comment == null || comment.length() < 3)) {
                throw invalid("comment", "OUT_OF_WINDOW", s.studyCode() + " " + tp.label() + " is pulled "
                        + outOfWindow.toLowerCase() + " (window " + tp.pullDate().minusDays(tp.windowBefore())
                        + " to " + tp.pullDate().plusDays(tp.windowAfter()) + "): say why");
            }

            int left = forTesting(s);      // includes the pulls of this request recorded so far
            if (units > left) {
                throw invalid(field + ".units", "NOT_ENOUGH_UNITS", "only " + left + " units left for testing in "
                        + s.studyCode() + " (the reserve is kept for extra pulls)");
            }

            UUID entry = ledger.append(new InventoryLedger.NewEntry(s.id(), tp.id(), InventoryEntryType.PULL, -units,
                    pulledOn, null, null, scanned, comment, null, null));
            int n = jdbc.sql("""
                    UPDATE app.study_timepoint SET status = 'PULLED', pulled_on = ?, pulled_at = clock_timestamp(),
                           pulled_by = ?, pulled_out_of_window = ?, version = version + 1,
                           updated_at = clock_timestamp(), updated_by = ?
                     WHERE id = ? AND version = ? AND status = 'SCHEDULED'
                    """)
                // as a list: pulled_out_of_window may be NULL (JdbcClient's varargs are declared non-null)
                .params(Arrays.asList(pulledOn, me.userId(), outOfWindow, me.userId(), tp.id(),
                        tp.version()))
                .update();
            if (n != 1) {
                throw ApiException.versionConflict();
            }
            List<FieldChange> c = changes.computeIfAbsent(s.id(), _ -> new ArrayList<>());
            c.add(new FieldChange("tp." + tp.label() + ".status", "SCHEDULED", "PULLED"));
            c.add(new FieldChange("tp." + tp.label() + ".pulledOn", null, pulledOn.toString()));
            c.add(new FieldChange("tp." + tp.label() + ".unitsPulled", null, (long) units));
            if (outOfWindow != null) {
                c.add(new FieldChange("tp." + tp.label() + ".outOfWindow", null, outOfWindow));
            }
            if (scanned != null) {
                c.add(new FieldChange("tp." + tp.label() + ".scanned", null, scanned));
            }
            out.add(new Recorded(tp.id(), s.id(), s.studyCode(), tp.label(), units, outOfWindow, entry));
        }
        AuditActor actor = new AuditActor(me.userId(), me.displayName(), AuditActor.Type.USER);
        changes.forEach((studyId, c) -> {
            StudySummary s = Objects.requireNonNull(study.get(studyId));
            audit.record(actor, new AuditEventDraft("PULL", "STUDY", studyId, null, s.studyCode(), s.siteId(), c,
                    null, comment, null));
        });
        return out;
    }

    // ------------------------------------------------------------------ helpers

    /** Units left for testing: what remains minus the reserve still available (the reserve is for extra pulls). */
    private int forTesting(StudySummary s) {
        List<InventoryBalance.Line> lines = ledger.entries(s.id()).stream()
                .map(e -> new InventoryBalance.Line(e.id(), e.type(), e.quantity(), e.reversesEntryId()))
                .toList();
        int reserve = jdbc.sql("SELECT reserve_units FROM app.study WHERE id = ?").param(s.id())
                .query(Integer.class).single();
        InventoryBalance b = InventoryBalance.of(lines, reserve, 0);
        return b.remaining() - b.reserveAvailable();
    }

    private UUID studyOf(UUID timepointId) {
        return jdbc.sql("SELECT study_id FROM app.study_timepoint WHERE id = ? AND deleted_at IS NULL")
                .param(timepointId).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("Time point"));
    }

    private Tp locked(UUID timepointId, long expectedVersion) {
        Tp tp = jdbc.sql("""
                SELECT id, study_id, version, seq, COALESCE(label, '') AS label, scheduled_date, window_days_before,
                       window_days_after, units_planned, status, back_entered
                  FROM app.study_timepoint WHERE id = ? AND deleted_at IS NULL FOR UPDATE
                """)
            .param(timepointId)
            .query((rs, _) -> new Tp(rs.getObject("id", UUID.class), rs.getObject("study_id", UUID.class),
                    rs.getLong("version"), rs.getInt("seq"), rs.getString("label"),
                    rs.getObject("scheduled_date", LocalDate.class), rs.getInt("window_days_before"),
                    rs.getInt("window_days_after"), rs.getInt("units_planned"), rs.getString("status"),
                    rs.getBoolean("back_entered")))
            .optional()
            .orElseThrow(() -> ApiException.notFound("Time point"));
        if (tp.version() != expectedVersion) {
            throw ApiException.versionConflict();
        }
        return tp;
    }

    /** Today's calendar date at the site (ADR 0012). */
    private LocalDate today(UUID siteId) {
        String zone = jdbc.sql("SELECT time_zone FROM app.site WHERE id = ?").param(siteId)
                .query(String.class).single();
        return LocalDate.now(ZoneId.of(zone));
    }

    private static String abbreviate(String s) {
        return s.length() <= 40 ? s : s.substring(0, 40) + "…";
    }

    private static ApiException invalid(String field, String code, @Nullable String message) {
        return ApiException.invalid(List.of(new FieldError(field, code, message)));
    }
}
