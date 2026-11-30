package com.arrheniq.devsupport;

import com.arrheniq.kernel.audit.AuditActor;
import com.arrheniq.kernel.audit.AuditEventDraft;
import com.arrheniq.kernel.audit.AuditService;
import com.arrheniq.kernel.audit.FieldChange;
import com.arrheniq.kernel.security.LocalUserContext;
import com.arrheniq.kernel.tenancy.TenantContext;
import com.arrheniq.kernel.tenancy.TenantContextHolder;
import com.arrheniq.scheduling.InventoryActionService;
import com.arrheniq.scheduling.InventoryEntryType;
import com.arrheniq.scheduling.InventoryService;
import com.arrheniq.scheduling.LabelService;
import com.arrheniq.scheduling.PullReminders;
import com.arrheniq.scheduling.PullService;
import com.arrheniq.scheduling.ScheduleService;
import com.arrheniq.scheduling.StudyInventory;
import com.arrheniq.scheduling.StudyTimepointView;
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

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Demo data for the S3 walkthrough ({@code docs/delivery/s3-demo.md}) on top of the S2 studies of PAR-500:
 * extra pulls allowed at NJ; lot P-2611's accelerated 3M pulled on time; the back-entered lot P-2604's initial, 3M
 * and 6M pulls recorded on their dates, an extra pull for a retest and a second one reversed as a mistake; labels
 * printed for lot P-2611's long-term study and its 3M label reprinted; then the pull reminders run, so smanager's
 * bell has due and overdue pulls. The overdue P-2612 pull, destruction and its witness signature (e-signatures)
 * are left for the live walkthrough. Everything goes through the real, audited services as smanager; runs once,
 * when PAR-500 exists and nothing has been pulled for it yet.
 */
@Component
@Profile("local")
@Order(4)
class LocalInventoryDemoData implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(LocalInventoryDemoData.class);
    private static final AuditActor SEED = AuditActor.system("local-demo-data");

    private final boolean enabled;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final AuditService audit;
    private final LocalUserContext users;
    private final ScheduleService schedules;
    private final PullService pulls;
    private final InventoryActionService inventoryActions;
    private final InventoryService inventory;
    private final LabelService labels;
    private final PullReminders reminders;

    LocalInventoryDemoData(@Value("${arrheniq.dev.demo-data:true}") boolean enabled, JdbcClient jdbc,
                           PlatformTransactionManager txManager, AuditService audit, LocalUserContext users,
                           ScheduleService schedules, PullService pulls, InventoryActionService inventoryActions,
                           InventoryService inventory, LabelService labels, PullReminders reminders) {
        this.enabled = enabled;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.audit = audit;
        this.users = users;
        this.schedules = schedules;
        this.pulls = pulls;
        this.inventoryActions = inventoryActions;
        this.inventory = inventory;
        this.labels = labels;
        this.reminders = reminders;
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
            allowExtras(tenant);
            users.runAs(tenant, "smanager", () -> movements(today));
            reminders.run(tenant, null);
            LOG.info("Demo pulls, inventory and labels created (see docs/delivery/s3-demo.md)");
        } catch (RuntimeException e) {
            LOG.warn("Demo pulls incomplete; recreate the local database to try again", e);
        }
    }

    private void movements(LocalDate today) {
        // lot P-2611, accelerated: the 3M pull, on time
        UUID acc = study("P-2611", "40C75RH");
        StudyTimepointView threeM = timepoint(acc, "3M");
        boolean inWindow = !today.isBefore(threeM.windowFrom()) && !today.isAfter(threeM.windowTo());
        pull(today, threeM, inWindow ? null : "Pulled outside the window for the demo");

        // lot P-2604 was tracked on paper: its past pulls are recorded on their dates (back-entered, no window check)
        UUID paper = study("P-2604", "25C60RH");
        for (String label : List.of("Initial", "3M", "6M")) {
            StudyTimepointView tp = timepoint(paper, label);
            pull(tp.pullDate(), tp, "Recorded from logbook STB-2026-04");
        }
        UUID sixM = timepoint(paper, "6M").id();
        inventoryActions.extraPull(sixM, new InventoryActionService.ExtraPull(1, today,
                "Retest of dissolution for the investigation of the 6M result"));
        StudyInventory twice = inventoryActions.extraPull(sixM, new InventoryActionService.ExtraPull(2, today,
                "Retest of assay"));
        UUID mistake = twice.entries().stream()
                .filter(e -> e.type() == InventoryEntryType.EXTRA_PULL && e.quantity() == -2)
                .findFirst().orElseThrow().id();
        inventoryActions.reverse(mistake, "Entered against the wrong lot; no units were taken");

        // labels for lot P-2611's long-term study, and one reprint
        UUID longTerm = study("P-2611", "25C60RH");
        List<LabelService.PrintItem> all = labels.options(longTerm).timepoints().stream()
                .map(t -> new LabelService.PrintItem(t.seq(), null))
                .toList();
        labels.print(longTerm, new LabelService.PrintRequest("STD_2D", "PDF_LABELS", all, null));
        int threeMSeq = timepoint(longTerm, "3M").seq();
        labels.print(longTerm, new LabelService.PrintRequest("STD_2D", "PDF_LABELS",
                List.of(new LabelService.PrintItem(threeMSeq, 1)), "Label smudged while placing the samples"));
        LOG.debug("Demo inventory of {}: {}", paper, inventory.inventory(paper).balance());
    }

    // ------------------------------------------------------------------ helpers

    private void pull(LocalDate on, StudyTimepointView tp, @Nullable String comment) {
        pulls.record(new PullService.Request(on, List.of(new PullService.Item(tp.id(), tp.version(), null, null)),
                comment));
    }

    private StudyTimepointView timepoint(UUID study, String label) {
        return schedules.schedule(study).timepoints().stream().filter(t -> t.label().equals(label)).findFirst()
                .orElseThrow(() -> new IllegalStateException("no " + label + " in study " + study));
    }

    private UUID study(String lot, String condition) {
        return Objects.requireNonNull(tx.execute(_ -> jdbc.sql("""
                SELECT s.id FROM app.study s JOIN app.product p ON p.tenant_id = s.tenant_id AND p.id = s.product_id
                 WHERE p.code = 'PAR-500' AND s.lot_number = ? AND s.condition_code = ? AND s.status = 'APPROVED'
                """).params(lot, condition).query(UUID.class).single()));
    }

    /** PAR-500's approved studies exist and nothing was pulled for them yet. */
    private boolean ready(UUID tenant) {
        return inTenant(tenant, () -> jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM app.study s JOIN app.product p ON p.tenant_id = s.tenant_id
                                AND p.id = s.product_id WHERE p.code = 'PAR-500' AND s.status = 'APPROVED')
                   AND NOT EXISTS (SELECT 1 FROM app.inventory_entry e JOIN app.study s ON s.tenant_id = e.tenant_id
                                    AND s.id = e.study_id JOIN app.product p ON p.tenant_id = s.tenant_id
                                    AND p.id = s.product_id WHERE p.code = 'PAR-500' AND e.entry_type = 'PULL')
                   AND EXISTS (SELECT 1 FROM app.inventory_entry e WHERE e.entry_type = 'PLACE')
                """).query(Boolean.class).single());
    }

    /** {@code inventory.extras_allowed} = true for the tenant (audited, as the S2 demo does for approvals). */
    private void allowExtras(UUID tenant) {
        inTenant(tenant, () -> {
            String old = jdbc.sql("""
                    SELECT value #>> '{}' FROM app.tenant_setting
                     WHERE setting_key = 'inventory.extras_allowed' AND site_id IS NULL AND deleted_at IS NULL
                    """).query(String.class).optional().orElse("false");
            if (!old.equals("true")) {
                audit.open("demo.inventory-settings");
                jdbc.sql("""
                        UPDATE app.tenant_setting SET value = 'true'::jsonb, version = version + 1,
                               updated_at = clock_timestamp()
                         WHERE setting_key = 'inventory.extras_allowed' AND site_id IS NULL AND deleted_at IS NULL
                        """).update();
                audit.record(SEED, new AuditEventDraft("UPDATE", "TENANT_SETTING", tenant, null,
                        "inventory.extras_allowed", null,
                        List.of(new FieldChange("inventory.extras_allowed", old, "true")), null,
                        "Local demo data: extra pulls allowed for the S3 walkthrough", null));
            }
            return Boolean.TRUE;
        });
    }

    private <T> T inTenant(UUID tenant, Supplier<T> work) {
        return Objects.requireNonNull(TenantContextHolder.callAs(TenantContext.system(tenant),
                () -> tx.execute(_ -> work.get())));
    }
}
