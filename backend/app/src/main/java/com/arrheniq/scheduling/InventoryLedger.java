package com.arrheniq.scheduling;

import com.arrheniq.kernel.api.ApiException;
import com.arrheniq.kernel.security.CurrentUserHolder;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * Writes and reads the append-only inventory ledger ({@code app.inventory_entry}, URS-INV-001). Callers open the
 * audit context and record the audit event; they {@link #lock} the study first so that two movements of the same
 * study can't both pass the balance check. The database refuses changes and deletes (ARQ-INV-001), a negative
 * balance (ARQ-INV-002) and a reversal that doesn't mirror its entry (ARQ-INV-003) as a backstop.
 */
@Component
class InventoryLedger {

    /** A movement to record. {@code quantity} is signed (+ in, − out). */
    record NewEntry(UUID studyId, @Nullable UUID timepointId, InventoryEntryType type, int quantity,
                    LocalDate performedOn, @Nullable UUID witnessUserId, @Nullable String method,
                    @Nullable String scannedLabel, @Nullable String comment, @Nullable UUID reversesEntryId,
                    @Nullable UUID performerSignatureId) { }

    private final JdbcClient jdbc;

    InventoryLedger(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Locks the study row for this transaction: inventory movements of one study happen one after another. */
    void lock(UUID studyId) {
        jdbc.sql("SELECT id FROM app.study WHERE id = ? AND deleted_at IS NULL FOR UPDATE")
                .param(studyId)
                .query(UUID.class)
                .optional()
                .orElseThrow(() -> ApiException.notFound("Study"));
    }

    /** Appends one entry, performed by the current user; answers its id. */
    UUID append(NewEntry e) {
        UUID id = UUID.randomUUID();
        UUID me = CurrentUserHolder.require().userId();
        jdbc.sql("""
                INSERT INTO app.inventory_entry (tenant_id, id, created_by, study_id, study_timepoint_id, entry_type,
                                                 quantity, reverses_entry_id, performed_on, performed_by,
                                                 witness_user_id, method, scanned_label, comment,
                                                 performer_signature_id)
                VALUES (app.current_tenant(), ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)
            // as a list: several values may be NULL (JdbcClient's varargs are declared non-null)
            .params(Arrays.asList(id, me, e.studyId(), e.timepointId(), e.type().name(), e.quantity(),
                    e.reversesEntryId(), e.performedOn(), me, e.witnessUserId(), e.method(), e.scannedLabel(),
                    e.comment(), e.performerSignatureId()))
            .update();
        return id;
    }

    /** The study's ledger, oldest first, with names and time point labels. */
    List<StudyInventory.Entry> entries(UUID studyId) {
        return jdbc.sql("""
                SELECT e.id, e.entry_type, e.quantity, e.performed_on, e.study_timepoint_id, e.comment, e.method,
                       e.scanned_label, e.reverses_entry_id, e.created_at, e.witness_user_id,
                       ps.signer_name AS performer_signer, ps.signed_at AS performer_signed_at,
                       ws.signer_name AS witness_signer, ws.signed_at AS witness_signed_at,
                       COALESCE(u.display_name, u.username, '?') AS performed_by,
                       COALESCE(w.display_name, w.username) AS witness,
                       CASE WHEN e.study_timepoint_id IS NULL THEN NULL ELSE COALESCE(t.label, '') END
                           AS timepoint_label,
                       (SELECT r.id FROM app.inventory_entry r
                         WHERE r.tenant_id = e.tenant_id AND r.reverses_entry_id = e.id) AS reversed_by
                  FROM app.inventory_entry e
                  LEFT JOIN app.app_user u ON u.tenant_id = e.tenant_id AND u.id = e.performed_by
                  LEFT JOIN app.app_user w ON w.tenant_id = e.tenant_id AND w.id = e.witness_user_id
                  LEFT JOIN app.study_timepoint t ON t.tenant_id = e.tenant_id AND t.id = e.study_timepoint_id
                  LEFT JOIN audit.e_signature ps ON ps.tenant_id = e.tenant_id AND ps.id = e.performer_signature_id
                  LEFT JOIN LATERAL (SELECT x.signer_name, x.signed_at FROM audit.e_signature x
                                      WHERE x.tenant_id = e.tenant_id AND x.record_type = 'INVENTORY_ENTRY'
                                        AND x.record_id = e.id AND x.meaning = 'WITNESSED'
                                      ORDER BY x.signed_at DESC LIMIT 1) ws ON true
                 WHERE e.study_id = ?
                 ORDER BY e.created_at, e.id
                """)
            .param(studyId)
            .query((rs, _) -> new StudyInventory.Entry(rs.getObject("id", UUID.class),
                    InventoryEntryType.valueOf(rs.getString("entry_type")), rs.getInt("quantity"),
                    rs.getObject("performed_on", LocalDate.class), rs.getString("performed_by"),
                    rs.getString("witness"), rs.getObject("study_timepoint_id", UUID.class),
                    rs.getString("timepoint_label"), rs.getString("comment"), rs.getString("method"),
                    rs.getString("scanned_label"), rs.getObject("reverses_entry_id", UUID.class),
                    rs.getObject("reversed_by", UUID.class), rs.getObject("created_at", OffsetDateTime.class),
                    rs.getObject("witness_user_id", UUID.class),
                    StudyInventory.SignedBy.of(rs.getString("performer_signer"),
                            rs.getObject("performer_signed_at", OffsetDateTime.class)),
                    StudyInventory.SignedBy.of(rs.getString("witness_signer"),
                            rs.getObject("witness_signed_at", OffsetDateTime.class))))
            .list();
    }
}
