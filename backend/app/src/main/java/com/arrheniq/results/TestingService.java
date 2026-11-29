package com.arrheniq.results;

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
import com.arrheniq.kernel.security.SiteScope;
import com.arrheniq.study.StudyService;
import com.arrheniq.study.StudySummary;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * The testing work list and starting tests (URS-RES-001, URS-SCH-007; eSTAR "Pending Stability Requests" and
 * "Cycle Start"). The work list shows pulled time points waiting for testing and those in testing, with their
 * planned and entered tests, at the user's sites. Starting testing moves time points PULLED → IN_TESTING with a
 * start date (not before the pull, not after today at the site) and who started it, one audit event per study.
 * Completion follows the approval of all results (S4.5).
 */
@Service
public class TestingService {

    static final int MAX_ITEMS = 200;

    /** A pulled or in-testing time point on the work list. */
    public record Item(UUID timepointId, long version, UUID studyId, String studyCode, String siteCode,
                       String productCode, String productName, String lotNumber, String conditionLabel, String label,
                       LocalDate pulledOn, String status, @Nullable LocalDate testingStartedOn,
                       @Nullable String testingStartedBy, int testsPlanned, int testsEntered, long daysWaiting) { }

    public record StartItem(@Nullable UUID timepointId, @Nullable Long expectedVersion) { }

    public record StartRequest(@Nullable LocalDate startedOn, @Nullable List<StartItem> items) { }

    private record Tp(UUID id, UUID studyId, long version, String label, String status,
                      @Nullable LocalDate pulledOn) { }

    private final JdbcClient jdbc;
    private final StudyService studies;
    private final ResultPlanner planner;
    private final AuditService audit;
    private final Access access;

    TestingService(JdbcClient jdbc, StudyService studies, ResultPlanner planner, AuditService audit, Access access) {
        this.jdbc = jdbc;
        this.studies = studies;
        this.planner = planner;
        this.audit = audit;
        this.access = access;
    }

    @RequirePermission("result.view")
    @Transactional(readOnly = true)
    public List<Item> worklist() {
        SiteScope scope = CurrentUserHolder.require().grants().scopeOf("result.view");
        String siteFilter = scope.allSites() ? "" : " AND s.site_id = ANY (CAST(? AS uuid[]))";
        List<Object> params = new ArrayList<>();
        if (!scope.allSites()) {
            params.add(scope.siteIds().stream().map(UUID::toString).toArray(String[]::new));
        }
        return jdbc.sql("""
                SELECT t.id, t.version, s.id AS study_id, s.study_code, st.code AS site_code, st.time_zone,
                       p.code AS product_code, p.name AS product_name, s.lot_number,
                       COALESCE(cond.label, s.condition_code) AS condition_label, COALESCE(t.label, '') AS label,
                       t.pulled_on, t.status, t.testing_started_on,
                       COALESCE(t.testing_started_on, t.pulled_on) AS waiting_since,
                       COALESCE(u.display_name, u.username) AS started_by,
                       (SELECT count(*) FROM app.test_result r
                         WHERE r.tenant_id = t.tenant_id AND r.study_timepoint_id = t.id AND r.required
                           AND r.deleted_at IS NULL) AS planned,
                       (SELECT count(*) FROM app.test_result r
                         WHERE r.tenant_id = t.tenant_id AND r.study_timepoint_id = t.id AND r.required
                           AND r.deleted_at IS NULL
                           AND r.status NOT IN ('PLANNED', 'IN_PROGRESS', 'REJECTED')) AS entered
                  FROM app.study_timepoint t
                  JOIN app.study s ON s.tenant_id = t.tenant_id AND s.id = t.study_id
                  JOIN app.site st ON st.tenant_id = s.tenant_id AND st.id = s.site_id
                  JOIN app.product p ON p.tenant_id = s.tenant_id AND p.id = s.product_id
                  LEFT JOIN app.app_user u ON u.tenant_id = t.tenant_id AND u.id = t.testing_started_by
                  LEFT JOIN LATERAL (SELECT dv.label FROM app.dictionary_value dv
                                       JOIN app.dictionary d ON d.tenant_id = dv.tenant_id AND d.id = dv.dictionary_id
                                      WHERE d.code = 'STORAGE_CONDITION' AND dv.code = s.condition_code
                                        AND (dv.site_id IS NULL OR dv.site_id = s.site_id) AND dv.deleted_at IS NULL
                                      ORDER BY dv.site_id NULLS LAST LIMIT 1) cond ON true
                 WHERE t.deleted_at IS NULL AND s.deleted_at IS NULL AND s.status IN ('APPROVED', 'TERMINATED')
                   AND t.status IN ('PULLED', 'IN_TESTING')
                """ + siteFilter + " ORDER BY t.status DESC, t.pulled_on, s.study_code, t.seq LIMIT 1000")
            .params(params)
            .query((rs, _) -> {
                LocalDate today = LocalDate.now(ZoneId.of(rs.getString("time_zone")));
                LocalDate pulled = Objects.requireNonNull(rs.getObject("pulled_on", LocalDate.class));
                LocalDate since = Objects.requireNonNull(rs.getObject("waiting_since", LocalDate.class));
                return new Item(rs.getObject("id", UUID.class), rs.getLong("version"),
                        rs.getObject("study_id", UUID.class), rs.getString("study_code"), rs.getString("site_code"),
                        rs.getString("product_code"), rs.getString("product_name"), rs.getString("lot_number"),
                        rs.getString("condition_label"), rs.getString("label"), pulled, rs.getString("status"),
                        rs.getObject("testing_started_on", LocalDate.class), rs.getString("started_by"),
                        rs.getInt("planned"), rs.getInt("entered"), ChronoUnit.DAYS.between(since, today));
            })
            .list();
    }

    /** Starts testing of pulled time points on one date, all or none. */
    @RequirePermission("result.enter")
    @Transactional
    public List<Item> start(StartRequest in) {
        LocalDate startedOn = in.startedOn();
        if (startedOn == null) {
            throw invalid("startedOn", "REQUIRED", "the date testing started");
        }
        List<StartItem> requested = in.items();
        List<StartItem> items = requested == null ? List.of() : requested;
        if (items.isEmpty() || items.size() > MAX_ITEMS) {
            throw invalid("items", "REQUIRED", "choose 1 to " + MAX_ITEMS + " time points");
        }
        Map<UUID, Long> wanted = new LinkedHashMap<>();
        for (int i = 0; i < items.size(); i++) {
            UUID id = items.get(i).timepointId();
            Long version = items.get(i).expectedVersion();
            if (id == null || version == null) {
                throw invalid("items[" + i + "]", "REQUIRED", "time point and version");
            }
            if (wanted.put(id, version) != null) {
                throw invalid("items[" + i + "]", "DUPLICATE", "the same time point twice");
            }
        }
        // the studies, visible and at a site where the user enters results, locked in a fixed order
        Set<UUID> studyIds = new TreeSet<>();
        for (UUID id : wanted.keySet()) {
            studyIds.add(studyOf(id));
        }
        Map<UUID, StudySummary> study = new LinkedHashMap<>();
        for (UUID id : studyIds) {
            StudySummary s = studies.get(id).study();         // 404 when not visible
            access.requireAt("result.enter", s.siteId());
            if (!s.status().equals("APPROVED")) {
                throw ApiException.invalidState(s.status(), "START_TESTING");
            }
            jdbc.sql("SELECT id FROM app.study WHERE id = ? FOR UPDATE").param(id).query(UUID.class).single();
            study.put(id, s);
        }

        audit.open("testing.start");
        CurrentUser me = CurrentUserHolder.require();
        Map<UUID, List<FieldChange>> changes = new LinkedHashMap<>();
        Set<UUID> planned = new HashSet<>();
        for (Map.Entry<UUID, Long> w : wanted.entrySet()) {
            Tp tp = locked(w.getKey(), w.getValue());
            StudySummary s = Objects.requireNonNull(study.get(tp.studyId()));
            LocalDate pulled = tp.pulledOn();
            if (!tp.status().equals("PULLED") || pulled == null) {
                throw ApiException.invalidState(tp.status(), "START_TESTING");
            }
            LocalDate today = today(s.siteId());
            if (startedOn.isAfter(today)) {
                throw invalid("startedOn", "IN_THE_FUTURE", "can't be after today at the site (" + today + ")");
            }
            if (startedOn.isBefore(pulled)) {
                throw invalid("startedOn", "BEFORE_PULL", s.studyCode() + " " + tp.label() + " was pulled on "
                        + pulled);
            }
            if (planned.add(s.id())) {
                planner.ensure(s.id());                 // older studies: plan their tests now
            }
            int n = jdbc.sql("""
                    UPDATE app.study_timepoint SET status = 'IN_TESTING', testing_started_on = ?,
                           testing_started_by = ?, version = version + 1, updated_at = clock_timestamp(),
                           updated_by = ?
                     WHERE id = ? AND version = ? AND status = 'PULLED'
                    """)
                .params(startedOn, me.userId(), me.userId(), tp.id(), tp.version())
                .update();
            if (n != 1) {
                throw ApiException.versionConflict();
            }
            List<FieldChange> c = changes.computeIfAbsent(s.id(), _ -> new ArrayList<>());
            c.add(new FieldChange("tp." + tp.label() + ".status", "PULLED", "IN_TESTING"));
            c.add(new FieldChange("tp." + tp.label() + ".testingStartedOn", null, startedOn.toString()));
        }
        AuditActor actor = new AuditActor(me.userId(), me.displayName(), AuditActor.Type.USER);
        changes.forEach((id, c) -> {
            StudySummary s = Objects.requireNonNull(study.get(id));
            audit.record(actor, new AuditEventDraft("TESTING_START", "STUDY", id, null, s.studyCode(), s.siteId(), c,
                    null, null, null));
        });
        return worklist();
    }

    // ------------------------------------------------------------------ helpers

    private UUID studyOf(UUID timepointId) {
        return jdbc.sql("SELECT study_id FROM app.study_timepoint WHERE id = ? AND deleted_at IS NULL")
                .param(timepointId).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("Time point"));
    }

    private Tp locked(UUID id, long expectedVersion) {
        Tp tp = jdbc.sql("""
                SELECT id, study_id, version, COALESCE(label, '') AS label, status, pulled_on
                  FROM app.study_timepoint WHERE id = ? AND deleted_at IS NULL FOR UPDATE
                """)
            .param(id)
            .query((rs, _) -> new Tp(rs.getObject("id", UUID.class), rs.getObject("study_id", UUID.class),
                    rs.getLong("version"), rs.getString("label"), rs.getString("status"),
                    rs.getObject("pulled_on", LocalDate.class)))
            .optional()
            .orElseThrow(() -> ApiException.notFound("Time point"));
        if (tp.version() != expectedVersion) {
            throw ApiException.versionConflict();
        }
        return tp;
    }

    private LocalDate today(UUID siteId) {
        String zone = jdbc.sql("SELECT time_zone FROM app.site WHERE id = ?").param(siteId)
                .query(String.class).single();
        return LocalDate.now(ZoneId.of(zone));
    }

    private static ApiException invalid(String field, String code, String message) {
        return ApiException.invalid(List.of(new FieldError(field, code, message)));
    }
}
