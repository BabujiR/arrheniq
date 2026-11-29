package com.arrheniq.scheduling;

import com.arrheniq.kernel.api.ApiException;
import com.arrheniq.kernel.api.ApiException.FieldError;
import com.arrheniq.kernel.audit.AuditActor;
import com.arrheniq.kernel.audit.AuditEventDraft;
import com.arrheniq.kernel.audit.AuditService;
import com.arrheniq.kernel.audit.FieldChange;
import com.arrheniq.kernel.esign.Signature;
import com.arrheniq.kernel.esign.SignatureService;
import com.arrheniq.kernel.security.Access;
import com.arrheniq.kernel.security.CurrentUser;
import com.arrheniq.kernel.security.CurrentUserHolder;
import com.arrheniq.kernel.security.ReauthEvidence;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Destruction of units (URS-INV-006, eSTAR "Destruction Form", BR-039a): units, date, method, who destroyed them
 * and a witness. The person destroying the units signs electronically (meaning DESTRUCTION, on the study at the
 * version they saw); the named witness signs the ledger entry afterwards from their own session (meaning
 * WITNESSED). Until then the destruction form shows the witness signature as outstanding.
 *
 * <p>Units: a running (APPROVED) study may destroy only units nobody needs, i.e. what is left beyond the units
 * still planned for time points not pulled yet; a TERMINATED or COMPLETED study may destroy everything left.
 * The witness is another active user with a role at the study's site.
 */
@Service
public class DestructionService {

    static final String DESTRUCTION = "DESTRUCTION";
    static final String WITNESSED = "WITNESSED";
    static final String ENTRY_RECORD = "INVENTORY_ENTRY";
    private static final int MAX_TEXT = 1000;
    private static final int MAX_METHOD = 200;

    /** A destruction to record. {@code expectedVersion} is the study's version the user signs. */
    public record Input(@Nullable Long expectedVersion, @Nullable Integer units, @Nullable LocalDate destroyedOn,
                        @Nullable String method, @Nullable UUID witnessUserId, @Nullable String comment) { }

    /** Someone who can witness. */
    public record Witness(UUID userId, String name) { }

    /** A destruction waiting for the current user's witness signature. */
    public record AwaitingWitness(UUID entryId, UUID studyId, String studyCode, String productCode, String lotNumber,
                                  int units, LocalDate destroyedOn, String method, String destroyedBy) { }

    private final JdbcClient jdbc;
    private final StudyService studies;
    private final InventoryLedger ledger;
    private final InventoryService inventory;
    private final SignatureService signatures;
    private final AuditService audit;
    private final Access access;

    DestructionService(JdbcClient jdbc, StudyService studies, InventoryLedger ledger, InventoryService inventory,
                       SignatureService signatures, AuditService audit, Access access) {
        this.jdbc = jdbc;
        this.studies = studies;
        this.ledger = ledger;
        this.inventory = inventory;
        this.signatures = signatures;
        this.audit = audit;
        this.access = access;
    }

    /** The people who can witness a destruction of this study: active users with a role at its site, not me. */
    @RequirePermission("inventory.destroy")
    @Transactional(readOnly = true)
    public List<Witness> witnesses(UUID studyId) {
        StudySummary study = studies.get(studyId).study();
        access.requireAt("inventory.destroy", study.siteId());
        return jdbc.sql("""
                SELECT DISTINCT u.id, u.display_name
                  FROM app.app_user u
                  JOIN app.user_site_role r ON r.tenant_id = u.tenant_id AND r.user_id = u.id
                 WHERE u.deleted_at IS NULL AND u.status <> 'DEACTIVATED' AND u.id <> ?
                   AND r.deleted_at IS NULL AND (r.site_id IS NULL OR r.site_id = ?)
                   AND r.valid_from <= current_date AND (r.valid_to IS NULL OR r.valid_to >= current_date)
                 ORDER BY u.display_name
                """)
            .params(CurrentUserHolder.require().userId(), study.siteId())
            .query((rs, _) -> new Witness(rs.getObject("id", UUID.class), rs.getString("display_name")))
            .list();
    }

    @RequirePermission("inventory.destroy")
    @Transactional
    public StudyInventory destroy(UUID studyId, Input in, Supplier<ReauthEvidence> reauthentication) {
        StudyDetails details = studies.get(studyId);         // 404 when not visible
        StudySummary study = details.study();
        access.requireAt("inventory.destroy", study.siteId());
        if (!List.of("APPROVED", "TERMINATED", "COMPLETED").contains(study.status())) {
            throw ApiException.invalidState(study.status(), "DESTROY");
        }
        Long expected = in.expectedVersion();
        if (expected == null || expected != details.version()) {
            throw ApiException.versionConflict();
        }
        Integer units = in.units();
        if (units == null || units < 1) {
            throw invalid("units", "REQUIRED", "at least 1 unit");
        }
        LocalDate today = today(study.siteId());
        LocalDate given = in.destroyedOn();
        LocalDate on = given == null ? today : given;
        if (on.isAfter(today)) {
            throw invalid("destroyedOn", "IN_THE_FUTURE", "can't be after today at the site (" + today + ")");
        }
        if (on.isBefore(study.onStabilityDate())) {
            throw invalid("destroyedOn", "BEFORE_START", "before the on-stability date " + study.onStabilityDate());
        }
        String method = text("method", in.method(), MAX_METHOD, "how the units were destroyed");
        String comment = optional(in.comment());
        UUID witness = in.witnessUserId();
        UUID me = CurrentUserHolder.require().userId();
        if (witness == null) {
            throw invalid("witnessUserId", "REQUIRED", "a witness");
        }
        if (witness.equals(me)) {
            throw invalid("witnessUserId", "NOT_YOURSELF", "the witness must be someone else");
        }
        String witnessName = witnesses(studyId).stream().filter(w -> w.userId().equals(witness)).findFirst()
                .map(Witness::name)
                .orElseThrow(() -> invalid("witnessUserId", "NOT_ALLOWED",
                        "the witness must be an active user with a role at the study's site"));

        ledger.lock(studyId);
        InventoryBalance b = inventory.inventory(studyId).balance();
        int destroyable = study.status().equals("APPROVED") ? Math.max(0, b.remaining() - b.stillNeeded())
                : b.remaining();
        if (units > destroyable) {
            throw invalid("units", "TOO_MANY", study.status().equals("APPROVED")
                    ? "only " + destroyable + " units can be destroyed: " + b.stillNeeded()
                            + " of the " + b.remaining() + " left are planned for time points not pulled yet"
                    : "only " + destroyable + " units left");
        }

        audit.open("inventory.destroy");
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("studyCode", study.studyCode());
        content.put("units", (long) units);
        content.put("destroyedOn", on.toString());
        content.put("method", method);
        content.put("witness", witnessName);
        Signature signature = signatures.sign("STUDY", studyId, details.version(), study.studyCode(),
                study.siteId(), content, DESTRUCTION, comment, reauthentication.get());
        ledger.append(new InventoryLedger.NewEntry(studyId, null, InventoryEntryType.DESTROY, -units, on, witness,
                method, null, comment, null, signature.id()));
        record(study, "DESTROY", comment, List.of(
                new FieldChange("inventory.destroyed", null, (long) units),
                new FieldChange("inventory.destroyedOn", null, on.toString()),
                new FieldChange("inventory.method", null, method),
                new FieldChange("inventory.witness", null, witnessName)));
        return inventory.inventory(studyId);
    }

    /** The named witness signs the destruction (meaning WITNESSED) with their own re-authentication. */
    @RequirePermission("schedule.view")
    @Transactional
    public StudyInventory witness(UUID entryId, Supplier<ReauthEvidence> reauthentication) {
        record Destroyed(UUID studyId, @Nullable UUID witness, String type, boolean reversed, boolean witnessed) { }
        Destroyed d = jdbc.sql("""
                SELECT e.study_id, e.witness_user_id, e.entry_type,
                       EXISTS (SELECT 1 FROM app.inventory_entry r
                                WHERE r.tenant_id = e.tenant_id AND r.reverses_entry_id = e.id) AS reversed,
                       EXISTS (SELECT 1 FROM audit.e_signature s
                                WHERE s.tenant_id = e.tenant_id AND s.record_type = 'INVENTORY_ENTRY'
                                  AND s.record_id = e.id AND s.meaning = 'WITNESSED') AS witnessed
                  FROM app.inventory_entry e WHERE e.id = ?
                """)
            .param(entryId)
            .query((rs, _) -> new Destroyed(rs.getObject("study_id", UUID.class),
                    rs.getObject("witness_user_id", UUID.class), rs.getString("entry_type"),
                    rs.getBoolean("reversed"), rs.getBoolean("witnessed")))
            .optional()
            .orElseThrow(() -> ApiException.notFound("Inventory entry"));
        StudySummary study = studies.get(d.studyId()).study();     // 404 when not visible
        CurrentUser me = CurrentUserHolder.require();
        if (!d.type().equals("DESTROY")) {
            throw ApiException.invalidState(d.type(), "WITNESS");
        }
        if (!me.userId().equals(d.witness())) {
            throw new ApiException(403, "ARQ-INV-004", "Only the named witness can sign this destruction", List.of());
        }
        if (d.witnessed() || d.reversed()) {
            throw ApiException.invalidState(d.witnessed() ? "WITNESSED" : "REVERSED", "WITNESS");
        }
        audit.open("inventory.witness");
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("entryId", entryId.toString());
        content.put("studyCode", study.studyCode());
        signatures.sign(ENTRY_RECORD, entryId, 0, study.studyCode(), study.siteId(), content, WITNESSED, null,
                reauthentication.get());
        record(study, "WITNESS", null, List.of(new FieldChange("inventory.destructionWitnessedBy", null,
                me.displayName())));
        return inventory.inventory(study.id());
    }

    /** Destructions of studies at the user's sites that wait for the user's witness signature. */
    @RequirePermission("schedule.view")
    @Transactional(readOnly = true)
    public List<AwaitingWitness> awaitingMyWitness() {
        return jdbc.sql("""
                SELECT e.id, e.study_id, s.study_code, p.code AS product_code, s.lot_number, -e.quantity AS units,
                       e.performed_on, e.method, COALESCE(u.display_name, u.username) AS destroyed_by
                  FROM app.inventory_entry e
                  JOIN app.study s ON s.tenant_id = e.tenant_id AND s.id = e.study_id
                  JOIN app.product p ON p.tenant_id = s.tenant_id AND p.id = s.product_id
                  LEFT JOIN app.app_user u ON u.tenant_id = e.tenant_id AND u.id = e.performed_by
                 WHERE e.entry_type = 'DESTROY' AND e.witness_user_id = ?
                   AND NOT EXISTS (SELECT 1 FROM app.inventory_entry r
                                    WHERE r.tenant_id = e.tenant_id AND r.reverses_entry_id = e.id)
                   AND NOT EXISTS (SELECT 1 FROM audit.e_signature x
                                    WHERE x.tenant_id = e.tenant_id AND x.record_type = 'INVENTORY_ENTRY'
                                      AND x.record_id = e.id AND x.meaning = 'WITNESSED')
                 ORDER BY e.created_at
                """)
            .param(CurrentUserHolder.require().userId())
            .query((rs, _) -> new AwaitingWitness(rs.getObject("id", UUID.class),
                    rs.getObject("study_id", UUID.class), rs.getString("study_code"),
                    rs.getString("product_code"), rs.getString("lot_number"), rs.getInt("units"),
                    rs.getObject("performed_on", LocalDate.class), rs.getString("method"),
                    rs.getString("destroyed_by")))
            .list();
    }

    // ------------------------------------------------------------------ helpers

    private void record(StudySummary study, String action, @Nullable String reason, List<FieldChange> changes) {
        CurrentUser me = CurrentUserHolder.require();
        audit.record(new AuditActor(me.userId(), me.displayName(), AuditActor.Type.USER),
                new AuditEventDraft(action, "STUDY", study.id(), null, study.studyCode(), study.siteId(), changes,
                        null, reason, null));
    }

    private LocalDate today(UUID siteId) {
        String zone = jdbc.sql("SELECT time_zone FROM app.site WHERE id = ?").param(siteId)
                .query(String.class).single();
        return LocalDate.now(ZoneId.of(zone));
    }

    private static String text(String field, @Nullable String value, int max, String missing) {
        String v = value == null ? "" : value.trim();
        if (v.isEmpty()) {
            throw invalid(field, "REQUIRED", missing);
        }
        if (v.length() > max) {
            throw invalid(field, "TOO_LONG", "at most " + max + " characters");
        }
        return v;
    }

    private static @Nullable String optional(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.trim();
        if (v.length() > MAX_TEXT) {
            throw invalid("comment", "TOO_LONG", "at most " + MAX_TEXT + " characters");
        }
        return v;
    }

    private static ApiException invalid(String field, String code, String message) {
        return ApiException.invalid(List.of(new FieldError(field, code, message)));
    }
}
