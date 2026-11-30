package com.arrheniq.devsupport;

import com.arrheniq.kernel.audit.AuditActor;
import com.arrheniq.kernel.audit.AuditEventDraft;
import com.arrheniq.kernel.audit.AuditService;
import com.arrheniq.kernel.audit.FieldChange;
import com.arrheniq.kernel.security.LocalUserContext;
import com.arrheniq.kernel.security.ReauthEvidence;
import com.arrheniq.kernel.tenancy.TenantContext;
import com.arrheniq.kernel.tenancy.TenantContextHolder;
import com.arrheniq.results.ResultEntryService;
import com.arrheniq.results.ResultReviewService;
import com.arrheniq.results.TestingService;
import com.arrheniq.scheduling.PullService;
import com.arrheniq.scheduling.ScheduleService;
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
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Demo data for the S5 walkthrough ({@code docs/delivery/s5-demo.md}): three lots of PAR-500, E-2501 to E-2503,
 * placed on long-term stability (25 °C / 60 % RH) thirteen months ago and tracked on paper until now, so they are
 * back-entries. Their Initial to 12M pulls are recorded on their dates, Ana Analyst enters all results, Rita
 * Reviewer reviews and Quinn Approver approves every time point: the approved results an evaluation starts from.
 * The assay falls by about 0.2 % a month with slightly different lines per lot, so ICH Q1E poolability and a shelf
 * life can be shown.
 *
 * <p>The review and approval signatures are local demo signatures ({@link LocalUserContext#runAsDemoSigner}, marked
 * with the issuer {@value LocalUserContext#DEMO_ISSUER}); the study approvals use the NONE setting as in the S2 demo
 * data. Everything else goes through the real, audited services as the demo users. Runs once, after the S4 demo
 * data, when the E-lots don't exist yet.
 */
@Component
@Profile("local")
@Order(6)
class LocalEvaluationDemoData implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(LocalEvaluationDemoData.class);
    private static final AuditActor SEED = AuditActor.system("local-demo-data");
    private static final String APPROVAL = "approval.study";
    private static final List<String> LABELS = List.of("Initial", "3M", "6M", "9M", "12M");

    /** A small fixed scatter around each lot's line, by time point. */
    private static final double[] SCATTER = {0.10, -0.15, 0.05, 0.15, -0.10};

    /**
     * Per lot: assay at time 0 and its change per month, total impurities at time 0 and their rise per month, days
     * placed before the others, where in {@link #SCATTER} it starts. With these the slopes are poolable (ANCOVA p for
     * equal slopes about 0.5, intercepts different): ICH Q1E gives a common-slope model and an estimate of about
     * 23 months for E-2502.
     */
    private record Lot(String number, double assay0, double assaySlope, double imp0, double impSlope, int offset,
                       int scatter) { }

    private static final List<Lot> LOTS = List.of(
            new Lot("E-2501", 100.4, -0.20, 0.08, 0.012, 0, 1),
            new Lot("E-2502", 99.9, -0.20, 0.10, 0.010, 4, 3),
            new Lot("E-2503", 100.8, -0.19, 0.07, 0.013, 9, 0));

    private final boolean enabled;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final AuditService audit;
    private final LocalUserContext users;
    private final StudyService studies;
    private final ScheduleService schedules;
    private final PullService pulls;
    private final TestingService testing;
    private final ResultEntryService results;
    private final ResultReviewService review;

    LocalEvaluationDemoData(@Value("${arrheniq.dev.demo-data:true}") boolean enabled, JdbcClient jdbc,
                            PlatformTransactionManager txManager, AuditService audit, LocalUserContext users,
                            StudyService studies, ScheduleService schedules, PullService pulls,
                            TestingService testing, ResultEntryService results, ResultReviewService review) {
        this.enabled = enabled;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.audit = audit;
        this.users = users;
        this.studies = studies;
        this.schedules = schedules;
        this.pulls = pulls;
        this.testing = testing;
        this.results = results;
        this.review = review;
    }

    @Override
    public void run(ApplicationArguments args) {
        UUID tenant = LocalDevData.TENANT_A;
        if (!enabled || !ready(tenant)) {
            return;
        }
        try {
            String zone = inTenant(tenant, () -> jdbc.sql("SELECT time_zone FROM app.site WHERE code = 'NJ'")
                    .query(String.class).single());
            LocalDate today = LocalDate.now(ZoneId.of(zone));
            List<UUID> lots = new ArrayList<>();
            String previous = approval(tenant, null);
            try {
                users.runAs(tenant, "smanager", () -> lots.addAll(placed(today)));
            } finally {
                approval(tenant, previous);
            }
            users.runAs(tenant, "smanager", () -> lots.forEach(this::pulled));
            for (int i = 0; i < lots.size(); i++) {
                Lot lot = LOTS.get(i);
                UUID study = lots.get(i);
                users.runAs(tenant, "aanalyst", () -> entered(study, lot, today));
                users.runAsDemoSigner(tenant, "rreviewer", () -> signed(study, false));
                users.runAsDemoSigner(tenant, "qapprover", () -> signed(study, true));
            }
            LOG.info("Demo evaluation data created (see docs/delivery/s5-demo.md)");
        } catch (RuntimeException e) {
            LOG.warn("Demo evaluation data incomplete; recreate the local database to try again", e);
        }
    }

    /** The three lots, logged in as back-entries thirteen months ago and approved (approval setting NONE). */
    private List<UUID> placed(LocalDate today) {
        UUID product = read(() -> jdbc.sql("SELECT id FROM app.product WHERE code = 'PAR-500'")
                .query(UUID.class).single());
        UUID specVersion = read(() -> jdbc.sql("""
                SELECT sv.id FROM app.spec_version sv
                  JOIN app.specification sp ON sp.tenant_id = sv.tenant_id AND sp.id = sv.specification_id
                 WHERE sp.spec_number = 'SPEC-PAR-500' AND sv.status = 'EFFECTIVE'
                """).query(UUID.class).single());
        UUID longTerm = read(() -> jdbc.sql("""
                SELECT pv.id FROM app.protocol_version pv
                  JOIN app.protocol p ON p.tenant_id = pv.tenant_id AND p.id = pv.protocol_id
                 WHERE p.protocol_number = 'PRT-PAR-500-LT' AND pv.status = 'APPROVED'
                """).query(UUID.class).single());
        List<UUID> out = new ArrayList<>();
        for (Lot lot : LOTS) {
            LocalDate start = today.minusMonths(13).minusDays(lot.offset());
            StudySummary s = studies.login(new StudyLoginInput(product, specVersion, lot.number(),
                    start.minusDays(25), null, start, "REGISTRATION", "36M", null, "Registration batch "
                    + lot.number().substring(2), List.of(new ConditionInput(longTerm, "CH-01")), null)).getFirst();
            StudyDetails attested = studies.attestBackEntry(s.id(), 0, "Placed on stability on " + start
                    + "; tracked on paper (logbook STB-2025-11) until ArrheniQ went live.");
            studies.submit(s.id(), attested.version());
            out.add(s.id());
        }
        return out;
    }

    /**
     * Initial to 12M pulled on their pull dates (back-entered, from the logbook); never before the on-stability date
     * (a weekend rule can move the Initial pull date before it).
     */
    private void pulled(UUID study) {
        LocalDate start = studies.get(study).study().onStabilityDate();
        for (String label : LABELS) {
            StudyTimepointView tp = timepoint(study, label);
            LocalDate on = tp.pullDate().isBefore(start) ? start : tp.pullDate();
            pulls.record(new PullService.Request(on, List.of(new PullService.Item(tp.id(), tp.version(), null,
                    null)), "Recorded from logbook STB-2025-11"));
        }
    }

    /** Testing started the day after each pull; every result entered two days later and submitted. */
    private void entered(UUID study, Lot lot, LocalDate today) {
        for (int index = 0; index < LABELS.size(); index++) {
            String label = LABELS.get(index);
            UUID tp = timepoint(study, label).id();
            TestingService.Item item = testing.worklist().stream().filter(i -> i.timepointId().equals(tp))
                    .findFirst().orElseThrow(() -> new IllegalStateException(label + " not pulled"));
            LocalDate started = item.pulledOn().plusDays(1).isAfter(today) ? today : item.pulledOn().plusDays(1);
            testing.start(new TestingService.StartRequest(started, List.of(new TestingService.StartItem(tp,
                    item.version()))));
            LocalDate tested = started.plusDays(2).isAfter(today) ? today : started.plusDays(2);
            int month = label.equals("Initial") ? 0 : Integer.parseInt(label.substring(0, label.length() - 1));
            Map<UUID, String> codes = testCodes(tp);
            for (ResultEntryService.TestResult r : results.timepoint(tp).results()) {
                List<String> replicates = values(Objects.requireNonNull(codes.get(r.id())), lot, index, month);
                ResultEntryService.TimepointResults saved = results.save(r.id(), new ResultEntryService.Draft(
                        r.version(), Arrays.asList(replicates.toArray(new String[0])), null, tested,
                        "LIMS-" + lot.number() + "-" + label));
                long version = saved.results().stream().filter(x -> x.id().equals(r.id())).findFirst()
                        .orElseThrow().version();
                results.submit(r.id(), version);
            }
        }
    }

    /** Level-1 review (Rita) or final approval (Quinn) of every result of every time point, one signature each. */
    private void signed(UUID study, boolean finalStep) {
        for (String label : LABELS) {
            UUID tp = timepoint(study, label).id();
            ResultEntryService.TimepointResults now = results.timepoint(tp);
            List<ResultReviewService.Selected> all = now.results().stream()
                    .map(r -> new ResultReviewService.Selected(r.id(), r.version())).toList();
            ResultReviewService.Decision decision = new ResultReviewService.Decision(now.timepointVersion(), all,
                    finalStep ? "Approved (demo data)" : "Reviewed (demo data)");
            Supplier<ReauthEvidence> evidence = () -> users.demoEvidence("STUDY_TIMEPOINT", tp, now.timepointVersion());
            if (finalStep) {
                review.approve(tp, decision, evidence);
            } else {
                review.review(tp, decision, evidence);
            }
        }
    }

    /** Replicates of a test at a month: the lot's line plus a small fixed scatter. */
    private static List<String> values(String code, Lot lot, int index, int month) {
        double scatter = SCATTER[(index + lot.scatter()) % SCATTER.length];
        return switch (code) {
            case "ASSAY" -> {
                double v = lot.assay0() + lot.assaySlope() * month + scatter;
                yield List.of(fmt(v - 0.15, 1), fmt(v + 0.15, 1));
            }
            case "IMP-TOT" -> List.of(fmt(lot.imp0() + lot.impSlope() * month + scatter / 40, 2));
            case "DISS" -> {
                List<String> units = new ArrayList<>();
                for (int u = 0; u < 6; u++) {
                    units.add(fmt(93 - month * 0.15 + ((u * 5 + month) % 7) - 3, 0));
                }
                yield units;
            }
            default -> List.of("Conforms");
        };
    }

    private static String fmt(double v, int decimals) {
        return BigDecimal.valueOf(v).setScale(decimals, RoundingMode.HALF_UP).toPlainString();
    }

    // ------------------------------------------------------------------ helpers

    private StudyTimepointView timepoint(UUID study, String label) {
        return schedules.schedule(study).timepoints().stream().filter(t -> t.label().equals(label)).findFirst()
                .orElseThrow(() -> new IllegalStateException("no " + label + " in study " + study));
    }

    /** Result id → test code of the time point's results. */
    private Map<UUID, String> testCodes(UUID timepoint) {
        Map<UUID, String> out = new HashMap<>();
        Objects.requireNonNull(tx.execute(_ -> {
            jdbc.sql("""
                    SELECT r.id, m.code FROM app.test_result r
                      JOIN app.spec_test st ON st.tenant_id = r.tenant_id AND st.id = r.spec_test_id
                      JOIN app.test_method m ON m.tenant_id = st.tenant_id AND m.id = st.test_method_id
                     WHERE r.study_timepoint_id = ?
                    """)
                .param(timepoint)
                .query(rs -> {
                    out.put(rs.getObject("id", UUID.class), rs.getString("code"));
                });
            return Boolean.TRUE;
        }));
        return out;
    }

    /** A read in the current user's tenant (inside {@code users.runAs}). */
    private <T> T read(Supplier<T> query) {
        return Objects.requireNonNull(tx.execute(_ -> query.get()));
    }

    /**
     * Sets the tenant's study approval to NONE ({@code restore} null) or back to {@code restore}; audited as a
     * system change. Answers the value before the change.
     */
    private String approval(UUID tenant, @Nullable String restore) {
        return inTenant(tenant, () -> {
            audit.open("demo.approval-settings");
            String old = jdbc.sql("""
                    SELECT value #>> '{}' FROM app.tenant_setting
                     WHERE setting_key = ? AND site_id IS NULL AND deleted_at IS NULL
                    """).param(APPROVAL).query(String.class).single();
            String value = restore == null ? "NONE" : restore;
            if (!value.equals(old)) {
                jdbc.sql("""
                        UPDATE app.tenant_setting SET value = CAST(? AS jsonb), version = version + 1,
                               updated_at = clock_timestamp()
                         WHERE setting_key = ? AND site_id IS NULL AND deleted_at IS NULL
                        """).params("\"" + value + "\"", APPROVAL).update();
                audit.record(SEED, new AuditEventDraft("UPDATE", "TENANT_SETTING", tenant, null, APPROVAL, null,
                        List.of(new FieldChange(APPROVAL, old, value)), null, restore == null
                                ? "Local demo data: approving the demo studies without signatures"
                                : "Local demo data: approval setting restored", null));
            }
            return old;
        });
    }

    /** The S4 demo data exist (P-2604's results), the E-lots don't, and the demo users do. */
    private boolean ready(UUID tenant) {
        return inTenant(tenant, () -> jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM app.test_result r
                                 JOIN app.study_timepoint t ON t.tenant_id = r.tenant_id AND t.id = r.study_timepoint_id
                                 JOIN app.study s ON s.tenant_id = t.tenant_id AND s.id = t.study_id
                                WHERE s.lot_number = 'P-2604' AND r.status <> 'PLANNED')
                   AND NOT EXISTS (SELECT 1 FROM app.study WHERE lot_number = 'E-2501')
                   AND EXISTS (SELECT 1 FROM app.app_user WHERE username IN ('aanalyst', 'rreviewer', 'qapprover')
                                HAVING count(*) = 3)
                """).query(Boolean.class).single());
    }

    private <T> T inTenant(UUID tenant, Supplier<T> work) {
        return Objects.requireNonNull(TenantContextHolder.callAs(TenantContext.system(tenant),
                () -> tx.execute(_ -> work.get())));
    }
}
