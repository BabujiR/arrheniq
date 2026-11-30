package com.arrheniq.devsupport;

import com.arrheniq.kernel.security.LocalUserContext;
import com.arrheniq.kernel.tenancy.TenantContext;
import com.arrheniq.kernel.tenancy.TenantContextHolder;
import com.arrheniq.masterdata.TestMethod;
import com.arrheniq.masterdata.TestMethodInput;
import com.arrheniq.masterdata.TestMethodService;
import com.arrheniq.results.ResultEntryService;
import com.arrheniq.results.ResultReviewService;
import com.arrheniq.results.TestingService;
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
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Demo data for the S4 walkthrough ({@code docs/delivery/s4-demo.md}) on top of the S3 pulls of PAR-500. The
 * back-entered lot P-2604 (long term) has its Initial, 3M and 6M pulls; Ana Analyst tests them:
 * <ul>
 *   <li>Initial: all four tests entered and submitted, waiting for the level-1 review;</li>
 *   <li>3M: submitted, the assay out of trend against the initial (OOT limits of ± 2 % set on the assay in the test
 *       library); Rita Reviewer rejects the total impurities back to Ana with a reason;</li>
 *   <li>6M: testing started late; the assay OOS and OOT and submitted (Sam Manager is notified to investigate), the
 *       total impurities a draft "&lt;0.05", the dissolution left for the import step.</li>
 * </ul>
 * Lot P-2611's accelerated 3M (pulled by the S3 data) waits for its testing to start. Reviews and approvals are
 * e-signatures, so they are left for the live walkthrough. Everything goes through the real, audited services as
 * the demo users; runs once, when P-2604's pulls exist and none of PAR-500's results was entered yet.
 */
@Component
@Profile("local")
@Order(5)
class LocalResultsDemoData implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(LocalResultsDemoData.class);
    private static final String REFERENCE = "LIMS-2604";

    private final boolean enabled;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final LocalUserContext users;
    private final TestMethodService testMethods;
    private final TestingService testing;
    private final ResultEntryService results;
    private final ResultReviewService review;

    LocalResultsDemoData(@Value("${arrheniq.dev.demo-data:true}") boolean enabled, JdbcClient jdbc,
                         PlatformTransactionManager txManager, LocalUserContext users, TestMethodService testMethods,
                         TestingService testing, ResultEntryService results, ResultReviewService review) {
        this.enabled = enabled;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.users = users;
        this.testMethods = testMethods;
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
            users.runAs(tenant, "smanager", this::ootLimits);
            users.runAs(tenant, "aanalyst", () -> analyst(today));
            users.runAs(tenant, "rreviewer", this::reviewer);
            LOG.info("Demo results created (see docs/delivery/s4-demo.md)");
        } catch (RuntimeException e) {
            LOG.warn("Demo results incomplete; recreate the local database to try again", e);
        }
    }

    /** OOT limits of ± 2 % on the assay in the test library (eSTAR's alert variance), as a manager sets them. */
    private void ootLimits() {
        TestMethod m = testMethods.list(null, "ASSAY", 10, 0).stream().filter(t -> t.code().equals("ASSAY"))
                .findFirst().orElseThrow();
        BigDecimal two = new BigDecimal("2");
        testMethods.update(m.id(), m.version(), new TestMethodInput(m.code(), m.name(), m.methodReference(),
                m.labNumber(), m.resultsFormat(), m.unitCode(), m.replicates(), m.decimals(), m.defaultLowerLimit(),
                m.defaultUpperLimit(), m.defaultTextLimit(), m.defaultAlertLower(), m.defaultAlertUpper(), two, two,
                m.trendable()), "OOT limits: change of 2 % or more between time points (demo data)");
    }

    private void analyst(LocalDate today) {
        UUID paper = study("P-2604");
        UUID initial = timepoint(paper, "Initial");
        UUID threeM = timepoint(paper, "3M");
        UUID sixM = timepoint(paper, "6M");

        start(initial, 0);
        enter(initial, Map.of(
                "APPEAR", List.of("Conforms"),
                "ASSAY", List.of("99.4", "99.8"),
                "IMP-TOT", List.of("0.12"),
                "DISS", List.of("92", "95", "91", "94", "93", "96")), true, today);

        start(threeM, 0);
        enter(threeM, Map.of(
                "APPEAR", List.of("Conforms"),
                "ASSAY", List.of("97.2", "97.6"),              // 97.4: fell 2.2 % since the initial, OOT
                "IMP-TOT", List.of("0.18")), true, today);

        start(sixM, 5);                                         // started late: shown to the reviewer
        enter(sixM, Map.of(
                "APPEAR", List.of("Conforms"),
                "ASSAY", List.of("94.1", "94.5")), true, today);  // 94.3: OOS and OOT
        enter(sixM, Map.of("IMP-TOT", List.of("<0.05")), false, today);
    }

    private void reviewer() {
        UUID threeM = timepoint(study("P-2604"), "3M");
        ResultEntryService.TestResult impurities = result(threeM, "Total impurities (HPLC)");
        review.reject(threeM, new ResultReviewService.Rejection(List.of(
                new ResultReviewService.Selected(impurities.id(), impurities.version())),
                "Re-integrate the peak at RRT 0.82 and attach the chromatogram"));
    }

    // ------------------------------------------------------------------ helpers

    /** Starts the time point's testing {@code daysAfterPull} after its pull. */
    private void start(UUID timepoint, int daysAfterPull) {
        TestingService.Item item = testing.worklist().stream().filter(i -> i.timepointId().equals(timepoint))
                .findFirst().orElseThrow(() -> new IllegalStateException("time point " + timepoint + " not pulled"));
        testing.start(new TestingService.StartRequest(item.pulledOn().plusDays(daysAfterPull),
                List.of(new TestingService.StartItem(timepoint, item.version()))));
    }

    /** Enters the tests (by test code), tested two days after testing started; submitted if {@code submit}. */
    private void enter(UUID timepoint, Map<String, List<String>> values, boolean submit, LocalDate today) {
        ResultEntryService.TimepointResults tp = results.timepoint(timepoint);
        LocalDate started = Objects.requireNonNull(tp.testingStartedOn());
        LocalDate tested = started.plusDays(2).isAfter(today) ? today : started.plusDays(2);
        Map<UUID, String> codes = testCodes(timepoint);
        for (ResultEntryService.TestResult r : tp.results()) {
            List<String> replicates = values.get(codes.get(r.id()));
            if (replicates == null) {
                continue;
            }
            List<@Nullable String> inputs = Arrays.asList(replicates.toArray(new String[0]));
            ResultEntryService.TimepointResults saved = results.save(r.id(), new ResultEntryService.Draft(
                    r.version(), inputs, null, tested, REFERENCE + "-" + tp.label()));
            if (submit) {
                long version = saved.results().stream().filter(x -> x.id().equals(r.id())).findFirst()
                        .orElseThrow().version();
                results.submit(r.id(), version);
            }
        }
    }

    private ResultEntryService.TestResult result(UUID timepoint, String testName) {
        return results.timepoint(timepoint).results().stream().filter(r -> r.testName().equals(testName))
                .findFirst().orElseThrow(() -> new IllegalStateException("no " + testName));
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

    private UUID timepoint(UUID study, String label) {
        return Objects.requireNonNull(tx.execute(_ -> jdbc.sql("""
                SELECT id FROM app.study_timepoint WHERE study_id = ? AND label = ? AND deleted_at IS NULL
                """).params(study, label).query(UUID.class).single()));
    }

    private UUID study(String lot) {
        return Objects.requireNonNull(tx.execute(_ -> jdbc.sql("""
                SELECT s.id FROM app.study s JOIN app.product p ON p.tenant_id = s.tenant_id AND p.id = s.product_id
                 WHERE p.code = 'PAR-500' AND s.lot_number = ? AND s.status = 'APPROVED'
                """).param(lot).query(UUID.class).single()));
    }

    /** P-2604's 6M is pulled and no result of PAR-500 was entered yet. */
    private boolean ready(UUID tenant) {
        return inTenant(tenant, () -> jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM app.study_timepoint t
                                 JOIN app.study s ON s.tenant_id = t.tenant_id AND s.id = t.study_id
                                WHERE s.lot_number = 'P-2604' AND t.label = '6M' AND t.status = 'PULLED')
                   AND NOT EXISTS (SELECT 1 FROM app.test_result r
                                     JOIN app.study_timepoint t ON t.tenant_id = r.tenant_id
                                                               AND t.id = r.study_timepoint_id
                                     JOIN app.study s ON s.tenant_id = t.tenant_id AND s.id = t.study_id
                                     JOIN app.product p ON p.tenant_id = s.tenant_id AND p.id = s.product_id
                                    WHERE p.code = 'PAR-500' AND r.status <> 'PLANNED')
                   AND EXISTS (SELECT 1 FROM app.app_user WHERE username IN ('aanalyst', 'rreviewer')
                                HAVING count(*) = 2)
                """).query(Boolean.class).single());
    }

    private <T> T inTenant(UUID tenant, Supplier<T> work) {
        return Objects.requireNonNull(TenantContextHolder.callAs(TenantContext.system(tenant),
                () -> tx.execute(_ -> work.get())));
    }
}
