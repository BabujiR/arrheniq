package com.arrheniq.devsupport;

import com.arrheniq.kernel.audit.AuditActor;
import com.arrheniq.kernel.audit.AuditEventDraft;
import com.arrheniq.kernel.audit.AuditService;
import com.arrheniq.kernel.audit.FieldChange;
import com.arrheniq.kernel.security.LocalUserContext;
import com.arrheniq.kernel.tenancy.TenantContext;
import com.arrheniq.kernel.tenancy.TenantContextHolder;
import com.arrheniq.masterdata.ProductDetails;
import com.arrheniq.masterdata.ProductInput;
import com.arrheniq.masterdata.ProductService;
import com.arrheniq.masterdata.ProtocolDetails;
import com.arrheniq.masterdata.ProtocolInput;
import com.arrheniq.masterdata.ProtocolInput.TestInput;
import com.arrheniq.masterdata.ProtocolInput.TimePointInput;
import com.arrheniq.masterdata.ProtocolService;
import com.arrheniq.masterdata.ProtocolVersionDetails;
import com.arrheniq.masterdata.SpecTestInput;
import com.arrheniq.masterdata.SpecVersionDetails;
import com.arrheniq.masterdata.SpecificationDetails;
import com.arrheniq.masterdata.SpecificationService;
import com.arrheniq.scheduling.ScheduleService;
import com.arrheniq.scheduling.SchedulingSettingsService;
import com.arrheniq.scheduling.SiteScheduling;
import com.arrheniq.scheduling.StudyTimepointView;
import com.arrheniq.study.StudyDetails;
import com.arrheniq.study.StudyLoginInput;
import com.arrheniq.study.StudyLoginInput.ConditionInput;
import com.arrheniq.study.StudyService;
import com.arrheniq.study.StudySummary;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Demo data for the S2 walkthrough ({@code docs/delivery/s2-demo.md}) in tenant A, site NJ: holidays, product
 * PAR-500 with an effective specification and two approved protocols, and studies in every state the walkthrough
 * shows: approved with a pull due this week, an overdue initial pull, a back-entry, a date changed by hand, one in
 * review and one draft. The S1 records (MET-500 …) are left as they are for the S1 walkthrough.
 *
 * <p>Everything goes through the real, audited services as the demo users. To approve PAR-500's records without
 * signatures, the tenant's approval settings are set to NONE while this runs and restored afterwards; both changes
 * are in the audit trail. Runs once, when PAR-500 is missing (also on databases created before S2.6).
 */
@Component
@Profile("local")
@Order(3)
class LocalStudyDemoData implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(LocalStudyDemoData.class);
    private static final AuditActor SEED = AuditActor.system("local-demo-data");
    private static final List<String> APPROVALS = List.of("approval.product", "approval.specification",
            "approval.protocol", "approval.study");

    private final boolean enabled;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final AuditService audit;
    private final LocalUserContext users;
    private final ProductService products;
    private final SpecificationService specs;
    private final ProtocolService protocols;
    private final StudyService studies;
    private final ScheduleService schedules;
    private final SchedulingSettingsService schedulingSettings;

    LocalStudyDemoData(@Value("${arrheniq.dev.demo-data:true}") boolean enabled, JdbcClient jdbc,
                       PlatformTransactionManager txManager, AuditService audit, LocalUserContext users,
                       ProductService products, SpecificationService specs, ProtocolService protocols,
                       StudyService studies, ScheduleService schedules,
                       SchedulingSettingsService schedulingSettings) {
        this.enabled = enabled;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.audit = audit;
        this.users = users;
        this.products = products;
        this.specs = specs;
        this.protocols = protocols;
        this.studies = studies;
        this.schedules = schedules;
        this.schedulingSettings = schedulingSettings;
    }

    @Override
    public void run(ApplicationArguments args) {
        UUID tenant = LocalDevData.TENANT_A;
        if (!enabled || !exists(tenant, "MET-500") || exists(tenant, "PAR-500")) {
            return;
        }
        try {
            UUID nj = inTenant(tenant, () -> jdbc.sql("SELECT id FROM app.site WHERE code = 'NJ'")
                    .query(UUID.class).single());
            String zone = inTenant(tenant, () -> jdbc.sql("SELECT time_zone FROM app.site WHERE code = 'NJ'")
                    .query(String.class).single());
            LocalDate today = LocalDate.now(ZoneId.of(zone));
            users.runAs(tenant, "tadmin", () -> holidays(nj, today));
            Map<String, String> previous = approvals(tenant, null);
            try {
                users.runAs(tenant, "smanager", () -> approvedStudies(nj, today));
            } finally {
                approvals(tenant, previous);
            }
            users.runAs(tenant, "smanager", () -> openStudies(today));
            LOG.info("Demo studies created (see docs/delivery/s2-demo.md)");
        } catch (RuntimeException e) {
            // never block local start-up; what was created stays (each step is its own audited transaction)
            LOG.warn("Demo studies incomplete; recreate the local database to try again", e);
        }
    }

    /** US holidays at NJ for this year and next (URS-SCH-002), set like an administrator would. */
    private void holidays(UUID nj, LocalDate today) {
        SiteScheduling site = schedulingSettings.list().stream().filter(s -> s.siteId().equals(nj)).findFirst()
                .orElseThrow();
        List<String> days = new ArrayList<>(site.holidays().stream().map(LocalDate::toString).toList());
        for (int year = today.getYear(); year <= today.getYear() + 1; year++) {
            for (String day : List.of("-01-01", "-07-04", "-12-24", "-12-25")) {
                if (!days.contains(year + day)) {
                    days.add(year + day);
                }
            }
        }
        schedulingSettings.update(nj, new SchedulingSettingsService.Input(site.version(), site.saturdayRule().name(),
                site.sundayRule().name(), site.holidayRule().name(), site.pullWindowDays(), days,
                "Site holiday calendar (demo data)"));
    }

    /** PAR-500 approved end to end, and studies that are already running. Approval settings are NONE here. */
    private void approvedStudies(UUID site, LocalDate today) {
        ProductDetails par = products.create(new ProductInput(site, "PAR-500", "Paracetamol 500 mg tablets",
                "Uncoated tablets; blister of 10", "DRUG_PRODUCT", "TABLET", "500 mg", "ESTABLISHED", 36, "MONTH",
                false));
        products.submit(par.product().id(), par.product().version());

        UUID appear = test("APPEAR");
        UUID assay = test("ASSAY");
        UUID impTot = test("IMP-TOT");
        UUID diss = test("DISS");
        SpecificationDetails spec = specs.create(par.product().id(), "SPEC-PAR-500", "Shelf-life specification");
        SpecVersionDetails specV1 = specs.saveDraft(spec.versions().getFirst().id(), 0, "First issue", List.of(
                limit(appear, null, null, "White, capsule-shaped tablets, scored on one side"),
                limit(assay, "95.0", "105.0", null),
                limit(impTot, null, "0.5", null),
                limit(diss, "80", null, null)));
        specs.submit(specV1.id(), specV1.version());

        UUID longTerm = protocol(par.product().id(), "PRT-PAR-500-LT", "Long-term 25 °C / 60 % RH, 36 months",
                "LT_ZONE_II_36M", specV1.id(), new ProtocolInput("LONG_TERM", "25C60RH", 6, "Blister", "First issue",
                        months(new int[] {0, 3, 6, 9, 12, 18, 24, 36}, new int[] {4, 3, 3, 3, 3, 3, 3, 3}),
                        List.of(new TestInput(appear, all(8)), new TestInput(assay, all(8)),
                                new TestInput(impTot, all(8)), new TestInput(diss, List.of(0, 2, 4, 6, 7)))));
        UUID accelerated = protocol(par.product().id(), "PRT-PAR-500-ACC", "Accelerated 40 °C / 75 % RH, 6 months",
                "ACC_40_75_6M", specV1.id(), new ProtocolInput("ACCELERATED", "40C75RH", 3, "Blister", "First issue",
                        months(new int[] {0, 3, 6}, new int[] {4, 3, 3}),
                        List.of(new TestInput(appear, all(3)), new TestInput(assay, all(3)),
                                new TestInput(impTot, all(3)), new TestInput(diss, List.of(0, 2)))));

        // lot placed almost three months ago under both conditions: its 3M pulls are due now (window ± 3 days)
        List<StudySummary> due = login(par.product().id(), specV1.id(), "P-2611", today.minusMonths(3).plusDays(2),
                List.of(new ConditionInput(longTerm, "CH-01"), new ConditionInput(accelerated, "CH-02")), null);
        due.forEach(s -> {
            studies.submit(s.id(), 0);
            initialFromRelease(s.id());
        });

        // placed three months before next week's Sunday: its 3M pull falls on that Sunday and the weekend rule moves
        // it to the Friday before, so next week's list shows a pull date moved by a rule
        LocalDate nextSunday = today.plusDays(14 - today.getDayOfWeek().getValue());
        StudySummary moved = login(par.product().id(), specV1.id(), "P-2615", nextSunday.minusMonths(3),
                List.of(new ConditionInput(accelerated, "CH-02")), null).getFirst();
        studies.submit(moved.id(), 0);
        initialFromRelease(moved.id());
        // the 6M pull of the long-term study moved by hand
        UUID lt = due.stream().filter(s -> s.conditionCode().equals("25C60RH")).findFirst().orElseThrow().id();
        StudyTimepointView sixM = schedules.schedule(lt).timepoints().stream()
                .filter(t -> t.label().equals("6M")).findFirst().orElseThrow();
        schedules.changeDate(sixM.id(), sixM.version(), next(sixM.pullDate().plusDays(1)),
                "Chamber CH-01 is serviced that week");

        // placed five days ago: the initial pull is overdue
        StudySummary late = login(par.product().id(), specV1.id(), "P-2612", today.minusDays(5),
                List.of(new ConditionInput(accelerated, "CH-02")), null).getFirst();
        studies.submit(late.id(), 0);

        // started on paper seven months ago and entered now: a back-entry
        StudySummary paper = login(par.product().id(), specV1.id(), "P-2604", today.minusMonths(7),
                List.of(new ConditionInput(longTerm, "CH-01")), "Started before ArrheniQ").getFirst();
        StudyDetails attested = studies.attestBackEntry(paper.id(), 0, "Placed on stability on "
                + today.minusMonths(7) + "; tracked on paper (logbook STB-2026-04) until ArrheniQ went live.");
        studies.submit(paper.id(), attested.version());
    }

    /** Approvals back to their settings: one study waiting for QA, one draft. */
    private void openStudies(LocalDate today) {
        UUID product = read(() -> jdbc.sql("SELECT id FROM app.product WHERE code = 'PAR-500'")
                .query(UUID.class).single());
        UUID specVersion = read(() -> jdbc.sql("""
                SELECT sv.id FROM app.spec_version sv
                  JOIN app.specification sp ON sp.tenant_id = sv.tenant_id AND sp.id = sv.specification_id
                 WHERE sp.spec_number = 'SPEC-PAR-500' AND sv.status = 'EFFECTIVE'
                """).query(UUID.class).single());
        UUID accelerated = read(() -> jdbc.sql("""
                SELECT pv.id FROM app.protocol_version pv
                  JOIN app.protocol p ON p.tenant_id = pv.tenant_id AND p.id = pv.protocol_id
                 WHERE p.protocol_number = 'PRT-PAR-500-ACC' AND pv.status = 'APPROVED'
                """).query(UUID.class).single());
        StudySummary review = login(product, specVersion, "P-2613", today.plusDays(3),
                List.of(new ConditionInput(accelerated, "CH-02")), null).getFirst();
        studies.submit(review.id(), 0);
        login(product, specVersion, "P-2614", today.plusDays(10), List.of(new ConditionInput(accelerated, "CH-02")),
                "Validation batch 3");
    }

    // ------------------------------------------------------------------ helpers

    /** A lot placed months ago has its initial results from release testing: the initial pull is cancelled. */
    private void initialFromRelease(UUID study) {
        StudyTimepointView initial = schedules.schedule(study).timepoints().stream()
                .filter(t -> t.label().equals("Initial")).findFirst().orElseThrow();
        schedules.cancel(initial.id(), initial.version(), "Initial results taken from batch release testing");
    }

    private List<StudySummary> login(UUID product, UUID specVersion, String lot, LocalDate start,
                                     List<ConditionInput> conditions, @Nullable String notes) {
        return studies.login(new StudyLoginInput(product, specVersion, lot, start.minusDays(20), null, start,
                "REGISTRATION", "36M", null, notes, conditions, null));
    }

    private UUID protocol(UUID product, String number, String name, String template, UUID specVersion,
                          ProtocolInput content) {
        ProtocolDetails p = protocols.create(product, number, name, template, specVersion);
        ProtocolVersionDetails v = protocols.saveDraft(p.versions().getFirst().id(), 0, content);
        protocols.submit(v.id(), v.version());
        return v.id();
    }

    private UUID test(String code) {
        return read(() -> jdbc.sql("SELECT id FROM app.test_method WHERE code = ? AND deleted_at IS NULL")
                .param(code).query(UUID.class).single());
    }

    /** A read in the current user's tenant (inside {@code users.runAs}). */
    private <T> T read(Supplier<T> query) {
        return Objects.requireNonNull(tx.execute(_ -> query.get()));
    }

    private static SpecTestInput limit(UUID test, @Nullable String lower, @Nullable String upper,
                                       @Nullable String text) {
        return new SpecTestInput(test, null, null, null, null, num(lower), num(upper), text, null, null, null, null, null, null,
                null);
    }

    private static List<TimePointInput> months(int[] values, int[] units) {
        List<TimePointInput> out = new ArrayList<>(values.length);
        for (int i = 0; i < values.length; i++) {
            out.add(new TimePointInput(BigDecimal.valueOf(values[i]), "MONTH", null, units[i]));
        }
        return out;
    }

    private static List<Integer> all(int n) {
        List<Integer> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(i);
        }
        return out;
    }

    /** The first weekday on or after {@code d}. */
    private static LocalDate next(LocalDate d) {
        LocalDate x = d;
        while (x.getDayOfWeek().getValue() > 5) {
            x = x.plusDays(1);
        }
        return x;
    }

    private static @Nullable BigDecimal num(@Nullable String s) {
        return s == null ? null : new BigDecimal(s);
    }

    /**
     * Sets the tenant's approval settings to NONE ({@code restore} null) or back to {@code restore}; audited as a
     * system change. Answers the values before the change.
     */
    private Map<String, String> approvals(UUID tenant, @Nullable Map<String, String> restore) {
        return inTenant(tenant, () -> {
            Map<String, String> before = new LinkedHashMap<>();
            List<FieldChange> changes = new ArrayList<>();
            audit.open("demo.approval-settings");
            for (String key : APPROVALS) {
                String old = jdbc.sql("""
                        SELECT value #>> '{}' FROM app.tenant_setting
                         WHERE setting_key = ? AND site_id IS NULL AND deleted_at IS NULL
                        """).param(key).query(String.class).optional().orElse(null);
                if (old == null) {
                    continue;
                }
                before.put(key, old);
                String value = restore == null ? "NONE" : Objects.requireNonNullElse(restore.get(key), old);
                if (!value.equals(old)) {
                    jdbc.sql("""
                            UPDATE app.tenant_setting SET value = CAST(? AS jsonb), version = version + 1,
                                   updated_at = clock_timestamp()
                             WHERE setting_key = ? AND site_id IS NULL AND deleted_at IS NULL
                            """).params("\"" + value + "\"", key).update();
                    changes.add(new FieldChange(key, old, value));
                }
            }
            if (!changes.isEmpty()) {
                audit.record(SEED, new AuditEventDraft("UPDATE", "TENANT_SETTING", tenant, null, "approval.*", null,
                        changes, null, restore == null ? "Local demo data: approving demo records without signatures"
                                : "Local demo data: approval settings restored", null));
            }
            return before;
        });
    }

    private boolean exists(UUID tenant, String productCode) {
        return inTenant(tenant, () -> jdbc.sql("SELECT EXISTS (SELECT 1 FROM app.product WHERE code = ?)")
                .param(productCode).query(Boolean.class).single());
    }

    private <T> T inTenant(UUID tenant, Supplier<T> work) {
        return Objects.requireNonNull(TenantContextHolder.callAs(TenantContext.system(tenant),
                () -> tx.execute(_ -> work.get())));
    }
}
