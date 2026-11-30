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
import com.arrheniq.study.StudySummary;
import com.arrheniq.study.StudyService;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Inventory movements after the pull (URS-INV-003, URS-INV-005):
 * <ul>
 *   <li><b>extra pull</b> (BR-037): more units for a pulled time point, taken from the reserve only; needs
 *       {@code inventory.extras_allowed} at the site, {@code pull.extra} and a comment; never more than the
 *       reserve left. eSTAR allowed extras only on the latest pulled time point; ArrheniQ allows any pulled one
 *       (a retest of an earlier time point is a real case; docs/delivery/s3.md).</li>
 *   <li><b>reversal</b> (BR-039, changed): undoes one pull, extra pull or destruction with a reason and
 *       {@code pull.reverse}. A REVERSAL entry with the opposite units is added; the original stays in the
 *       ledger. Reversing a pull puts its time point back to SCHEDULED, so it can be pulled again correctly.
 *       The placement at approval can't be reversed. eSTAR's "restore inventory" overwrote the pull instead and
 *       only for the latest pulled time point.</li>
 * </ul>
 * Each movement locks the study, writes one ledger entry and one audit event, and answers the new inventory.
 */
@Service
public class InventoryActionService {

    private static final int MAX_TEXT = 1000;
    private static final Set<InventoryEntryType> REVERSIBLE =
            Set.of(InventoryEntryType.PULL, InventoryEntryType.EXTRA_PULL, InventoryEntryType.DESTROY);

    /** An extra pull: units, the date and why. */
    public record ExtraPull(@Nullable Integer units, @Nullable LocalDate pulledOn, @Nullable String comment) { }

    private record Tp(UUID id, UUID studyId, String label, String status, @Nullable LocalDate pulledOn) { }

    private record Entry(UUID id, UUID studyId, @Nullable UUID timepointId, InventoryEntryType type, int quantity,
                         boolean reversed) { }

    private final JdbcClient jdbc;
    private final StudyService studies;
    private final InventoryLedger ledger;
    private final InventorySettings settings;
    private final InventoryService inventory;
    private final AuditService audit;
    private final Access access;

    InventoryActionService(JdbcClient jdbc, StudyService studies, InventoryLedger ledger, InventorySettings settings,
                           InventoryService inventory, AuditService audit, Access access) {
        this.jdbc = jdbc;
        this.studies = studies;
        this.ledger = ledger;
        this.settings = settings;
        this.inventory = inventory;
        this.audit = audit;
        this.access = access;
    }

    @RequirePermission("pull.extra")
    @Transactional
    public StudyInventory extraPull(UUID timepointId, ExtraPull in) {
        Tp tp = timepoint(timepointId);
        StudySummary study = studies.get(tp.studyId()).study();        // 404 when not visible
        access.requireAt("pull.extra", study.siteId());
        if (!study.status().equals("APPROVED")) {
            throw ApiException.invalidState(study.status(), "EXTRA_PULL");
        }
        if (!settings.extrasAllowed(study.siteId())) {
            throw invalid("units", "EXTRAS_NOT_ALLOWED", "extra pulls are not enabled for this site "
                    + "(setting " + InventorySettings.EXTRAS + ")");
        }
        ledger.lock(study.id());
        Tp current = timepoint(timepointId);
        LocalDate pulled = current.pulledOn();
        if (pulled == null || !Set.of("PULLED", "IN_TESTING", "COMPLETED").contains(current.status())) {
            throw invalid("timepointId", "NOT_PULLED", current.label() + " hasn't been pulled; pull it first");
        }
        String comment = text("comment", in.comment(), "say why the extra units are needed");
        Integer units = in.units();
        if (units == null || units < 1) {
            throw invalid("units", "REQUIRED", "at least 1 unit");
        }
        LocalDate today = today(study.siteId());
        LocalDate given = in.pulledOn();
        LocalDate on = given == null ? today : given;
        if (on.isAfter(today)) {
            throw invalid("pulledOn", "IN_THE_FUTURE", "can't be after today at the site (" + today + ")");
        }
        if (on.isBefore(pulled)) {
            throw invalid("pulledOn", "BEFORE_PULL", "before " + current.label() + " was pulled (" + pulled + ")");
        }
        int reserveLeft = balance(study).reserveAvailable();
        if (units > reserveLeft) {
            throw invalid("units", "NOT_ENOUGH_RESERVE", "only " + reserveLeft + " reserve units left in "
                    + study.studyCode());
        }
        audit.open("inventory.extra_pull");
        ledger.append(new InventoryLedger.NewEntry(study.id(), current.id(), InventoryEntryType.EXTRA_PULL, -units,
                on, null, null, null, comment, null, null));
        record(study, "EXTRA_PULL", comment, List.of(
                new FieldChange("tp." + current.label() + ".extraPulled", null, (long) units),
                new FieldChange("inventory.extraPulledOn", null, on.toString())));
        return inventory.inventory(study.id());
    }

    @RequirePermission("pull.reverse")
    @Transactional
    public StudyInventory reverse(UUID entryId, @Nullable String reason) {
        StudySummary study = studies.get(entry(entryId).studyId()).study();   // 404 when not visible
        access.requireAt("pull.reverse", study.siteId());
        String why = text("reason", reason, "a reversal needs a reason");
        ledger.lock(study.id());
        Entry e = entry(entryId);
        if (!REVERSIBLE.contains(e.type())) {
            throw ApiException.invalidState(e.type().name(), "REVERSE");
        }
        if (e.reversed()) {
            throw ApiException.invalidState("REVERSED", "REVERSE");
        }
        List<FieldChange> changes = new ArrayList<>();
        changes.add(new FieldChange("inventory." + e.type().name().toLowerCase(Locale.ROOT), (long) e.quantity(),
                null));
        UUID tpId = e.timepointId();
        Tp tp = tpId == null ? null : timepoint(tpId);
        Tp reopen = null;               // a reversed pull's time point goes back to SCHEDULED
        if (e.type() == InventoryEntryType.PULL) {
            if (!study.status().equals("APPROVED")) {
                throw ApiException.invalidState(study.status(), "REVERSE_PULL");
            }
            if (tp == null || !tp.status().equals("PULLED")) {
                throw invalid("entryId", "TESTING_STARTED", "the time point is " + (tp == null ? "gone"
                        : tp.status()) + "; only a pull whose testing hasn't started can be reversed");
            }
            reopen = tp;
        }

        audit.open("inventory.reversal");
        ledger.append(new InventoryLedger.NewEntry(study.id(), e.timepointId(), InventoryEntryType.REVERSAL,
                -e.quantity(), today(study.siteId()), null, null, null, why, e.id(), null));
        if (reopen != null) {
            CurrentUser me = CurrentUserHolder.require();
            int n = jdbc.sql("""
                    UPDATE app.study_timepoint SET status = 'SCHEDULED', pulled_on = NULL, pulled_at = NULL,
                           pulled_by = NULL, pulled_out_of_window = NULL, version = version + 1,
                           updated_at = clock_timestamp(), updated_by = ?
                     WHERE id = ? AND status = 'PULLED'
                    """)
                .params(me.userId(), reopen.id())
                .update();
            if (n != 1) {
                throw ApiException.versionConflict();
            }
            changes.add(new FieldChange("tp." + reopen.label() + ".status", "PULLED", "SCHEDULED"));
            changes.add(new FieldChange("tp." + reopen.label() + ".pulledOn", String.valueOf(reopen.pulledOn()),
                    null));
        }
        record(study, "REVERSAL", why, changes);
        return inventory.inventory(study.id());
    }

    // ------------------------------------------------------------------ helpers

    private InventoryBalance balance(StudySummary study) {
        int reserve = jdbc.sql("SELECT reserve_units FROM app.study WHERE id = ?").param(study.id())
                .query(Integer.class).single();
        return InventoryBalance.of(ledger.entries(study.id()).stream()
                .map(x -> new InventoryBalance.Line(x.id(), x.type(), x.quantity(), x.reversesEntryId()))
                .toList(), reserve, 0);
    }

    private void record(StudySummary study, String action, String reason, List<FieldChange> changes) {
        CurrentUser me = CurrentUserHolder.require();
        audit.record(new AuditActor(me.userId(), me.displayName(), AuditActor.Type.USER),
                new AuditEventDraft(action, "STUDY", study.id(), null, study.studyCode(), study.siteId(), changes,
                        null, reason, null));
    }

    private Tp timepoint(UUID id) {
        return jdbc.sql("""
                SELECT id, study_id, COALESCE(label, '') AS label, status, pulled_on
                  FROM app.study_timepoint WHERE id = ? AND deleted_at IS NULL
                """)
            .param(id)
            .query((rs, _) -> new Tp(rs.getObject("id", UUID.class), rs.getObject("study_id", UUID.class),
                    rs.getString("label"), rs.getString("status"), rs.getObject("pulled_on", LocalDate.class)))
            .optional()
            .orElseThrow(() -> ApiException.notFound("Time point"));
    }

    private Entry entry(UUID id) {
        return jdbc.sql("""
                SELECT e.id, e.study_id, e.study_timepoint_id, e.entry_type, e.quantity,
                       EXISTS (SELECT 1 FROM app.inventory_entry r
                                WHERE r.tenant_id = e.tenant_id AND r.reverses_entry_id = e.id) AS reversed
                  FROM app.inventory_entry e WHERE e.id = ?
                """)
            .param(id)
            .query((rs, _) -> new Entry(rs.getObject("id", UUID.class), rs.getObject("study_id", UUID.class),
                    rs.getObject("study_timepoint_id", UUID.class),
                    InventoryEntryType.valueOf(rs.getString("entry_type")), rs.getInt("quantity"),
                    rs.getBoolean("reversed")))
            .optional()
            .orElseThrow(() -> ApiException.notFound("Inventory entry"));
    }

    /** Today's calendar date at the site (ADR 0012). */
    private LocalDate today(UUID siteId) {
        String zone = jdbc.sql("SELECT time_zone FROM app.site WHERE id = ?").param(siteId)
                .query(String.class).single();
        return LocalDate.now(ZoneId.of(zone));
    }

    private static String text(String field, @Nullable String value, String missing) {
        String v = value == null ? "" : value.trim();
        if (v.length() < 3) {
            throw invalid(field, "REQUIRED", missing);
        }
        if (v.length() > MAX_TEXT) {
            throw invalid(field, "TOO_LONG", "at most " + MAX_TEXT + " characters");
        }
        return v;
    }

    private static ApiException invalid(String field, String code, String message) {
        return ApiException.invalid(List.of(new FieldError(field, code, message)));
    }
}
