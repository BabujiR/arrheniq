package com.arrheniq.study;

import com.arrheniq.identity.UserInvitationService;
import com.arrheniq.kernel.audit.AuditActor;
import com.arrheniq.kernel.audit.AuditService;
import com.arrheniq.kernel.security.SecurityTestSupport;
import com.arrheniq.kernel.security.UserDirectory;
import com.arrheniq.kernel.tenancy.TenantContext;
import com.arrheniq.kernel.tenancy.TenantContextHolder;
import com.arrheniq.scheduling.PullReminders;
import com.arrheniq.testsupport.PostgresIntegrationTest;
import com.arrheniq.testsupport.Requirement;
import com.arrheniq.testsupport.StubStatsEngine;
import jakarta.servlet.http.Cookie;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Study login over the real HTTP API, security and database (URS-STU-001/002/004/005, URS-SCH-001/002): one login,
 * one study per condition with its own study ID; approval by e-signature generates the schedule in the same
 * transaction; an approved study without a schedule can't be committed; IDs stay unique under parallel logins.
 */
@Requirement({"URS-STU-001", "URS-STU-002", "URS-STU-004", "URS-STU-005", "URS-SCH-001", "URS-SCH-002",
        "URS-ESG-001", "URS-ESG-002"})
class StudyIT extends PostgresIntegrationTest {

    private static final Pattern ID = Pattern.compile("\"id\":\"([0-9a-f-]{36})\"");
    private static final Pattern FIRST_VERSION_ID = Pattern.compile("\"versions\":\\[\\{\"id\":\"([0-9a-f-]{36})\"");
    private static final Pattern STUDY_CODE = Pattern.compile("\"studyCode\":\"([^\"]+)\"");

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private UserInvitationService invitations;
    @Autowired
    private UserDirectory users;
    @Autowired
    private AuditService audit;
    @Autowired
    private PlatformTransactionManager txManager;
    @Autowired
    private PullReminders reminders;

    private MockMvc mvc;
    private UUID tenant;
    private Actor manager;      // STABILITY_MANAGER at S1 (study.create)
    private Actor approver;     // APPROVER_QA at S1 (study.approve)
    private Actor both;
    private Actor managerS2;
    private UUID product;
    private String specVersion;
    private String specification;
    private String longTerm;    // approved protocol version, 25C60RH, 0..36 months
    private String accelerated; // approved protocol version, 40C75RH, 0..6 months
    private String assay;       // test method

    private record Actor(UUID id, OAuth2AuthenticationToken auth, MockHttpSession session, Cookie xsrf) { }

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        tenant = provisionTenant("stu");
        UUID site1 = siteId("S1");
        addSite("S2", "Second site");
        manager = actor("mgr", "Sam Manager", List.of(role("STABILITY_MANAGER", "S1")));
        approver = actor("qa", "Quinn Approver", List.of(role("APPROVER_QA", "S1")));
        both = actor("both", "Bo Both", List.of(role("STABILITY_MANAGER", "S1"), role("APPROVER_QA", "S1")));
        managerS2 = actor("mgr2", "Max Manager", List.of(role("STABILITY_MANAGER", "S2")));
        // master data approved without signatures here (approval.* = NONE); studies keep SINGLE approval
        ownerSql("""
                UPDATE app.tenant_setting SET value = '"NONE"'
                 WHERE setting_key IN ('approval.product', 'approval.specification', 'approval.protocol')""");
        ownerSql("""
                INSERT INTO app.dictionary_value (tenant_id, id, dictionary_id, code, label)
                SELECT app.current_tenant(), gen_random_uuid(), d.id, v.code, v.label
                  FROM app.dictionary d, (VALUES ('CH-01', 'Chamber 1 (25/60)'), ('CH-02', 'Chamber 2 (40/75)')) v(code, label)
                 WHERE d.code = 'STORAGE_LOCATION'""");
        assay = created(send(manager, post("/api/v1/test-methods"), """
                {"code":"ASSAY","name":"Assay (HPLC)","resultsFormat":"NUMERIC","unitCode":"%LC","replicates":2}"""));
        product = UUID.fromString(created(send(manager, post("/api/v1/products"), """
                {"siteId":"%s","code":"MET-500","name":"Metformin","productType":"DRUG_PRODUCT",
                 "expirationValue":24,"expirationUnit":"MONTH"}""".formatted(site1))));
        ok(send(manager, post("/api/v1/products/" + product + "/submit"), "{\"expectedVersion\":0}"));
        MvcResult spec = send(manager, post("/api/v1/specifications"), """
                {"productId":"%s","specNumber":"SPEC-MET-500","title":"Stability"}""".formatted(product));
        assertEquals(201, spec.getResponse().getStatus(), body(spec));
        specVersion = first(FIRST_VERSION_ID, body(spec));
        specification = first(ID, body(spec));
        ok(send(manager, put("/api/v1/spec-versions/" + specVersion), """
                {"expectedVersion":0,"data":{"tests":[{"testMethodId":"%s","lowerLimit":95,"upperLimit":105}]}}"""
                .formatted(assay)));
        ok(send(manager, post("/api/v1/spec-versions/" + specVersion + "/submit"), "{\"expectedVersion\":1}"));
        longTerm = approvedProtocol("PRT-LT", "LT_ZONE_II_36M");
        accelerated = approvedProtocol("PRT-ACC", "ACC_40_75_6M");
    }

    @Test
    void oneLoginCreatesAStudyPerConditionAndApprovalGeneratesTheSchedule() throws Exception {
        LocalDate start = LocalDate.now(ZoneId.of("America/New_York")).plusDays(7);
        MvcResult login = send(manager, post("/api/v1/studies"), loginJson(start, longTerm, "CH-01", accelerated,
                "CH-02"));
        assertEquals(201, login.getResponse().getStatus(), body(login));
        List<String> codes = all(STUDY_CODE, body(login));
        String yy = String.format("%02d", LocalDate.now(ZoneId.of("America/New_York")).getYear() % 100);
        assertEquals(List.of(yy + "0001", yy + "0002"), codes, "YYnnnn, one per condition: " + body(login));
        assertTrue(body(login).contains("\"conditionCode\":\"25C60RH\"")
                && body(login).contains("\"conditionCode\":\"40C75RH\"") && body(login).contains("\"status\":\"DRAFT\""),
                body(login));
        String study = all(ID, body(login)).getFirst();

        String details = body(call(manager, get("/api/v1/studies/" + study)));
        assertTrue(details.contains("\"siblings\":[{") && details.contains("\"storageLocationCode\":\"CH-01\"")
                && details.contains("\"reasonLabel\":"), details);
        String none = body(call(manager, get("/api/v1/studies/" + study + "/schedule")));
        assertTrue(none.contains("\"timepoints\":[]") && none.contains("\"algorithm\":null"),
                "no schedule before approval: " + none);

        ok(send(manager, post("/api/v1/studies/" + study + "/submit"), "{\"expectedVersion\":0}"));
        assertEquals(403, approve(manager, study, 1).getResponse().getStatus(), "a manager can't approve");
        MvcResult approved = approve(approver, study, 1);
        assertEquals(200, approved.getResponse().getStatus(), body(approved));
        assertTrue(body(approved).contains("\"status\":\"APPROVED\"")
                && body(approved).contains("\"scheduleAlgorithm\":\"schedule.pull-dates@1.0.0\""), body(approved));

        String schedule = body(call(manager, get("/api/v1/studies/" + study + "/schedule")));
        assertEquals(8, count(schedule, "\"status\":\"SCHEDULED\""), "0 3 6 9 12 18 24 36 months: " + schedule);
        assertTrue(schedule.contains("\"label\":\"Initial\"") && schedule.contains("\"label\":\"36M\"")
                && schedule.contains("\"calculatedDate\":\"" + start.plusMonths(36) + "\""), schedule);
        List<String> trail = auditTrail("STUDY", UUID.fromString(study));
        assertTrue(trail.stream().anyMatch(a -> a.startsWith("SCHEDULE_GENERATE") && a.contains("tp.36M.pullDate")),
                "schedule generation is audited: " + trail);
        assertTrue(trail.getLast().startsWith("RESULTS_PLANNED"), "then the tests are planned: " + trail);
        assertTrue(body(call(manager, get("/api/v1/studies?productId=" + product))).contains("\"nextPullDate\":"),
                "list shows the next pull");
    }

    @Test
    void loginMistakesAreRejected() throws Exception {
        LocalDate start = LocalDate.now(ZoneId.of("America/New_York")).plusDays(7);
        String draftProtocol = first(FIRST_VERSION_ID, body(send(manager, post("/api/v1/protocols"), """
                {"productId":"%s","protocolNumber":"PRT-DRAFT","name":"draft","templateCode":"INT_30_65_12M"}"""
                .formatted(product))));
        MvcResult bad = send(manager, post("/api/v1/studies"), loginJson(start, longTerm, "CH-99", draftProtocol,
                "CH-02"));
        assertEquals(400, bad.getResponse().getStatus(), body(bad));
        assertTrue(body(bad).contains("conditions[0].storageLocationCode")
                && body(bad).contains("conditions[1].protocolVersionId") && body(bad).contains("NOT_APPROVED"), body(bad));
        MvcResult twice = send(manager, post("/api/v1/studies"), loginJson(start, longTerm, "CH-01", longTerm, "CH-02"));
        assertEquals(400, twice.getResponse().getStatus(), body(twice));
        assertTrue(body(twice).contains("DUPLICATE"), body(twice));
        MvcResult noLot = send(manager, post("/api/v1/studies"), loginJson(start, longTerm, "CH-01", null, null)
                .replace("\"LOT-001\"", "\" \""));
        assertEquals(400, noLot.getResponse().getStatus());
        assertTrue(body(noLot).contains("lotNumber"), body(noLot));
    }

    @Test
    void segregationOfDutiesAndSiteScope() throws Exception {
        // the person who logged in and submitted can't approve
        LocalDate start = LocalDate.now(ZoneId.of("America/New_York")).plusDays(7);
        String mine = all(ID, body(send(both, post("/api/v1/studies"), loginJson(start, accelerated, "CH-02", null,
                null)))).getFirst();
        ok(send(both, post("/api/v1/studies/" + mine + "/submit"), "{\"expectedVersion\":0}"));
        MvcResult sod = approve(both, mine, 1);
        assertEquals(403, sod.getResponse().getStatus(), body(sod));
        assertTrue(body(sod).contains("ARQ-SOD-001"), body(sod));
        assertEquals(404, call(managerS2, get("/api/v1/studies/" + mine)).getResponse().getStatus());
        assertEquals(404, call(managerS2, get("/api/v1/studies/" + mine + "/schedule")).getResponse().getStatus());

    }

    @Test
    void anApprovedStudyWithoutAScheduleCannotBeCommitted() throws Exception {
        LocalDate start = LocalDate.now(ZoneId.of("America/New_York")).plusDays(7);
        String study = all(ID, body(send(manager, post("/api/v1/studies"), loginJson(start, accelerated, "CH-02", null,
                null)))).getFirst();
        SQLException e = assertThrows(SQLException.class,
                () -> ownerSql("UPDATE app.study SET status = 'APPROVED' WHERE id = '" + study + "'"));
        assertTrue(e.getMessage().contains("ARQ-STU-001"), e.getMessage());
    }

    @Test
    void parallelLoginsGetUniqueStudyIds() throws Exception {
        LocalDate start = LocalDate.now(ZoneId.of("America/New_York")).plusDays(7);
        int n = 20;
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            List<Future<MvcResult>> results = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                String json = loginJson(start, accelerated, "CH-02", null, null).replace("LOT-001", "LOT-P" + i);
                results.add(pool.submit(() -> send(manager, post("/api/v1/studies"), json)));
            }
            Set<String> codes = new HashSet<>();
            for (Future<MvcResult> f : results) {
                MvcResult r = f.get();
                assertEquals(201, r.getResponse().getStatus(), body(r));
                codes.addAll(all(STUDY_CODE, body(r)));
            }
            assertEquals(n, codes.size(), "unique study IDs: " + codes);
        }
    }

    /** URS-SCH-003/004: move a pull date, add and cancel time points; each needs a reason and is audited. */
    @Test
    @Requirement({"URS-SCH-003", "URS-SCH-004"})
    void anApprovedScheduleIsChangedWithReasons() throws Exception {
        String study = approvedStudy(longTerm, "CH-01");
        String schedule = body(call(manager, get("/api/v1/studies/" + study + "/schedule")));
        String threeM = chunk(schedule, "\"label\":\"3M\"");
        String tp = first(ID, threeM);
        long version = Long.parseLong(first(Pattern.compile("\"version\":(\\d+)"), threeM));
        LocalDate pull = LocalDate.parse(first(Pattern.compile("\"pullDate\":\"([0-9-]+)\""), threeM));
        String url = "/api/v1/study-timepoints/" + tp + "/pull-date";

        assertEquals(400, send(manager, put(url), change(version, pull.plusDays(1), null)).getResponse().getStatus());
        assertEquals(400, send(manager, put(url), change(version, LocalDate.now(ZoneId.of("America/New_York"))
                .minusDays(1), "too early")).getResponse().getStatus());
        MvcResult late = send(manager, put(url), change(version, pull.plusMonths(4), "after 6M"));
        assertEquals(400, late.getResponse().getStatus());
        assertTrue(body(late).contains("must be before 6M"), body(late));
        assertEquals(403, send(approver, put(url), change(version, pull.plusDays(1), "QA")).getResponse().getStatus(),
                "QA has no schedule.change_date");
        MvcResult moved = send(manager, put(url), change(version, pull.plusDays(1), "Chamber maintenance"));
        assertEquals(200, moved.getResponse().getStatus(), body(moved));
        String movedTp = chunk(body(moved), "\"label\":\"3M\"");
        assertTrue(movedTp.contains("\"pullDate\":\"" + pull.plusDays(1) + "\"") && movedTp.contains("\"ruleApplied\":\"MANUAL\"")
                && movedTp.contains("\"statusReason\":\"Chamber maintenance\""), movedTp);

        MvcResult added = send(manager, post("/api/v1/studies/" + study + "/timepoints"),
                "{\"value\":1,\"unit\":\"MONTH\",\"unitsPlanned\":2,\"reason\":\"Extra pull requested by QA\"}");
        assertEquals(200, added.getResponse().getStatus(), body(added));
        assertEquals(9, count(body(added), "\"seq\":"));
        assertTrue(chunk(body(added), "\"label\":\"1M\"").contains("\"seq\":1")
                && chunk(body(added), "\"label\":\"1M\"").contains("\"fromProtocol\":false"), "in date order: " + body(added));
        assertEquals(400, send(manager, post("/api/v1/studies/" + study + "/timepoints"),
                "{\"value\":1,\"unit\":\"MONTH\",\"reason\":\"again\"}").getResponse().getStatus());

        String sixM = chunk(body(added), "\"label\":\"6M\"");
        long sixVersion = Long.parseLong(first(Pattern.compile("\"version\":(\\d+)"), sixM));
        MvcResult cancelled = send(manager, post("/api/v1/study-timepoints/" + first(ID, sixM) + "/cancel"),
                "{\"expectedVersion\":" + sixVersion + ",\"reason\":\"Not needed for this lot\"}");
        assertEquals(200, cancelled.getResponse().getStatus(), body(cancelled));
        assertTrue(chunk(body(cancelled), "\"label\":\"6M\"").contains("\"state\":\"CANCELLED\""), body(cancelled));

        List<String> trail = auditTrail("STUDY", UUID.fromString(study));
        assertEquals(3, trail.stream().filter(e -> e.startsWith("SCHEDULE_CHANGE")).count(), trail.toString());

        // an overdue pull shows on the study list and in the schedule
        ownerSql("UPDATE app.study_timepoint SET scheduled_date = current_date - 10 WHERE id = '" + tp + "'");
        assertTrue(body(call(manager, get("/api/v1/studies?productId=" + product))).contains("\"overdueCount\":1"));
        assertTrue(chunk(body(call(manager, get("/api/v1/studies/" + study + "/schedule"))), "\"label\":\"3M\"")
                .contains("\"state\":\"OVERDUE\""));
    }

    /** URS-SCH-002, URS-TEN-003: per-site settings, audited, for new schedules only. */
    @Test
    @Requirement({"URS-SCH-002", "URS-TEN-003"})
    void siteSchedulingSettingsAreAuditedAndOnlyAffectNewSchedules() throws Exception {
        Actor admin = actor("admin", "Ada Admin", List.of(role("TENANT_ADMIN", null)));
        String study = approvedStudy(accelerated, "CH-02");
        String before = body(call(manager, get("/api/v1/studies/" + study + "/schedule")));

        assertEquals(403, call(manager, get("/api/v1/scheduling-settings")).getResponse().getStatus());
        String list = body(call(admin, get("/api/v1/scheduling-settings")));
        String s1 = chunk(list, "\"siteCode\":\"S1\"");
        assertTrue(s1.contains("\"sundayRule\":\"MOVE_BEFORE\"") && s1.contains("\"pullWindowDays\":3")
                && s1.contains("\"siteOverrides\":[]"), "tenant defaults: " + s1);
        String site = first(Pattern.compile("\"siteId\":\"([0-9a-f-]{36})\""), s1);
        long version = Long.parseLong(first(Pattern.compile("\"version\":(\\d+)"), s1));
        String url = "/api/v1/scheduling-settings/" + site;

        assertEquals(400, send(admin, put(url), settings(version, "[\"2030-12-25\",\"2030-12-25\"]")).getResponse()
                .getStatus(), "a holiday listed twice");
        MvcResult saved = send(admin, put(url), settings(version, "[\"2030-12-25\",\"2030-01-01\"]"));
        assertEquals(200, saved.getResponse().getStatus(), body(saved));
        assertTrue(body(saved).contains("\"pullWindowDays\":5") && body(saved).contains("\"saturdayRule\":\"MOVE_AFTER\"")
                && body(saved).contains("\"holidays\":[\"2030-01-01\",\"2030-12-25\"]")
                && body(saved).contains("scheduling.pull_window_days"), body(saved));
        assertEquals(409, send(admin, put(url), settings(version, "[]")).getResponse().getStatus(), "stale version");
        assertEquals(before, body(call(manager, get("/api/v1/studies/" + study + "/schedule"))),
                "existing schedules keep their dates and windows");
        assertTrue(auditTrail("SITE", UUID.fromString(site)).getLast().contains("holidayCalendar"));
    }

    /** URS-STU-007: a study with past pull dates needs an attested back-entry; past pulls are flagged. */
    @Test
    @Requirement("URS-STU-007")
    void aBackEntryIsAttestedThenApprovedWithFlaggedPulls() throws Exception {
        LocalDate start = LocalDate.now(ZoneId.of("America/New_York")).minusDays(100);
        String old = all(ID, body(send(manager, post("/api/v1/studies"), loginJson(start, accelerated, "CH-02", null,
                null)))).getFirst();
        MvcResult refused = send(manager, post("/api/v1/studies/" + old + "/submit"), "{\"expectedVersion\":0}");
        assertEquals(400, refused.getResponse().getStatus(), body(refused));
        assertTrue(body(refused).contains("BACK_ENTRY"), body(refused));
        String draft = body(call(manager, get("/api/v1/studies/" + old)));
        assertTrue(draft.contains("\"attested\":false") && draft.contains("\"pastPullDates\":[\"3M ("), draft);

        assertEquals(400, send(manager, post("/api/v1/studies/" + old + "/back-entry"), "{\"expectedVersion\":0}")
                .getResponse().getStatus(), "the attestation needs its text");
        assertEquals(403, send(approver, post("/api/v1/studies/" + old + "/back-entry"),
                "{\"expectedVersion\":0,\"reason\":\"x\"}").getResponse().getStatus());
        MvcResult attested = send(manager, post("/api/v1/studies/" + old + "/back-entry"),
                "{\"expectedVersion\":0,\"reason\":\"Started on paper before ArrheniQ; samples placed on " + start + "\"}");
        assertEquals(200, attested.getResponse().getStatus(), body(attested));
        assertTrue(body(attested).contains("\"attested\":true") && body(attested).contains("\"attestedBy\":\"Sam Manager\""),
                body(attested));

        ok(send(manager, post("/api/v1/studies/" + old + "/submit"), "{\"expectedVersion\":1}"));
        MvcResult approved = approve(approver, old, 2);
        assertEquals(200, approved.getResponse().getStatus(), body(approved));
        String schedule = body(call(manager, get("/api/v1/studies/" + old + "/schedule")));
        assertTrue(chunk(schedule, "\"label\":\"3M\"").contains("\"backEntered\":true")
                && chunk(schedule, "\"label\":\"3M\"").contains("\"state\":\"BACK_ENTRY\""), schedule);
        assertTrue(chunk(schedule, "\"label\":\"6M\"").contains("\"backEntered\":false"), schedule);
        assertTrue(chunk(body(call(manager, get("/api/v1/studies?productId=" + product))), "\"id\":\"" + old + "\"")
                .contains("\"overdueCount\":0"), "back-entered pulls aren't overdue");

        // changing the on-stability date of an attested draft withdraws the attestation
        String other = all(ID, body(send(manager, post("/api/v1/studies"), loginJson(start, accelerated, "CH-02", null,
                null)))).getFirst();
        ok(send(manager, post("/api/v1/studies/" + other + "/back-entry"), "{\"expectedVersion\":0,\"reason\":\"late\"}"));
        MvcResult moved = send(manager, put("/api/v1/studies/" + other), """
                {"expectedVersion":1,"lotNumber":"LOT-001","onStabilityDate":"%s","reasonCode":"REGISTRATION",
                 "studyLengthCode":"36M","storageLocationCode":"CH-02"}""".formatted(start.minusDays(1)));
        assertEquals(200, moved.getResponse().getStatus(), body(moved));
        assertTrue(body(moved).contains("\"attested\":false"), body(moved));
    }

    /** URS-STU-009: termination needs a reason and a signature; remaining pulls stop. */
    @Test
    @Requirement("URS-STU-009")
    void anApprovedStudyIsTerminatedWithAReasonAndSignature() throws Exception {
        String study = approvedStudy(longTerm, "CH-01");
        assertEquals(400, terminate(manager, study, 2, null).getResponse().getStatus(), "a reason is required");
        assertEquals(403, terminate(approver, study, 2, "QA cannot").getResponse().getStatus());
        MvcResult done = terminate(manager, study, 2, "Product discontinued");
        assertEquals(200, done.getResponse().getStatus(), body(done));
        assertTrue(body(done).contains("\"status\":\"TERMINATED\"") && body(done).contains("\"meaning\":\"TERMINATED\"")
                && body(done).contains("\"reason\":\"Product discontinued\""), body(done));
        String schedule = body(call(manager, get("/api/v1/studies/" + study + "/schedule")));
        assertEquals(8, count(schedule, "\"status\":\"TERMINATED\""), schedule);
        String tp = first(ID, chunk(schedule, "\"label\":\"6M\""));
        assertEquals(409, send(manager, post("/api/v1/study-timepoints/" + tp + "/cancel"),
                "{\"expectedVersion\":1,\"reason\":\"x\"}").getResponse().getStatus(), "no changes after termination");
        assertTrue(auditTrail("STUDY", UUID.fromString(study)).stream().anyMatch(e -> e.startsWith("SCHEDULE_TERMINATE")));
    }

    /** URS-STU-006: a login copied from another study records where it came from. */
    @Test
    @Requirement("URS-STU-006")
    void aCopiedLoginRecordsItsSource() throws Exception {
        String source = approvedStudy(longTerm, "CH-01");
        String json = loginJson(LocalDate.now(ZoneId.of("America/New_York")).plusDays(7), longTerm, "CH-01", null, null)
                .replace("\"LOT-001\"", "\"LOT-002\"").replace("]}", "],\"copiedFromStudyId\":\"" + source + "\"}");
        String copy = all(ID, body(send(manager, post("/api/v1/studies"), json))).getFirst();
        String code = first(STUDY_CODE, body(call(manager, get("/api/v1/studies/" + source))));
        assertTrue(auditTrail("STUDY", UUID.fromString(copy)).getFirst().contains(code), "copiedFrom " + code);
    }

    /** URS-MD-005: a new specification version shows how it differs and which studies it affects. */
    @Test
    @Requirement("URS-MD-005")
    void aNewSpecificationVersionShowsItsImpact() throws Exception {
        String running = approvedStudy(longTerm, "CH-01");
        String draft = all(ID, body(send(manager, post("/api/v1/studies"), loginJson(
                LocalDate.now(ZoneId.of("America/New_York")).plusDays(7), accelerated, "CH-02", null, null)))).getFirst();
        MvcResult next = send(manager, post("/api/v1/specifications/" + specification + "/versions"), "");
        assertEquals(201, next.getResponse().getStatus(), body(next));
        String v2 = first(ID, body(next));
        ok(send(manager, put("/api/v1/spec-versions/" + v2), """
                {"expectedVersion":0,"data":{"tests":[{"testMethodId":"%s","lowerLimit":97,"upperLimit":103}]}}"""
                .formatted(assay)));

        MvcResult impact = call(approver, get("/api/v1/spec-versions/" + v2 + "/impact"));
        assertEquals(200, impact.getResponse().getStatus(), body(impact));
        String json = body(impact);
        assertTrue(json.contains("\"direction\":\"TIGHTER\"") && json.contains("\"field\":\"lowerLimit\"")
                && json.contains("\"before\":\"95\"") && json.contains("\"after\":\"97\"")
                && json.contains("\"comparedWithVersionNo\":1"), json);
        assertTrue(chunk(json, "\"id\":\"" + running + "\"").contains("\"consequence\":\"KEEPS_ITS_VERSION\""), json);
        assertTrue(chunk(json, "\"id\":\"" + draft + "\"").contains("\"consequence\":\"LOG_IN_AGAIN\""), json);
        assertEquals(404, call(managerS2, get("/api/v1/spec-versions/" + v2 + "/impact")).getResponse().getStatus());
        assertTrue(body(call(manager, get("/api/v1/studies/" + draft))).contains("\"status\":\"DRAFT\""),
                "the preview changes nothing");
    }

    /**
     * URS-SCH-005: the pull work list shows the pulls in a range across studies, every overdue pull whatever its
     * date (first), only at the user's sites, and refuses ranges over three months.
     */
    @Test
    @Requirement("URS-SCH-005")
    void thePullListShowsPullsInRangeAndEveryOverduePullFirst() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));
        LocalDate start = today.minusDays(5);   // the initial pull's window (± 3 days) has passed
        String study = all(ID, body(send(manager, post("/api/v1/studies"), loginJson(start, accelerated, "CH-02",
                null, null)))).getFirst();
        ok(send(manager, post("/api/v1/studies/" + study + "/submit"), "{\"expectedVersion\":0}"));
        ok(approve(approver, study, 1));

        LocalDate threeMonths = start.plusMonths(3);
        String range = "from=" + threeMonths.minusDays(5) + "&to=" + threeMonths.plusDays(5);
        String json = body(call(manager, get("/api/v1/pulls?" + range)));
        assertTrue(chunk(json, "\"label\":\"Initial\"").contains("\"state\":\"OVERDUE\""),
                "overdue although outside the range: " + json);
        assertTrue(chunk(json, "\"label\":\"3M\"").contains("\"state\":\"UPCOMING\"")
                && chunk(json, "\"label\":\"3M\"").contains("\"storageLocationCode\":\"CH-02\""), json);
        assertTrue(json.indexOf("\"label\":\"Initial\"") < json.indexOf("\"label\":\"3M\""), "overdue first: " + json);
        assertEquals(-1, json.indexOf("\"label\":\"6M\""), "6M is outside the range: " + json);

        assertTrue(body(call(manager, get("/api/v1/pulls?" + range + "&storageLocation=CH-01")))
                .contains("\"pulls\":[]"), "filtered by chamber");
        assertTrue(body(call(managerS2, get("/api/v1/pulls?" + range))).contains("\"pulls\":[]"),
                "only the user's sites");
        assertEquals(400, call(manager, get("/api/v1/pulls?from=" + today + "&to=" + today.plusDays(94)))
                .getResponse().getStatus(), "at most 93 days");
        assertEquals(400, call(manager, get("/api/v1/pulls?from=" + today + "&to=" + today.minusDays(1)))
                .getResponse().getStatus());
    }

    /**
     * URS-INV-001: approving a study places its units (for testing + reserve) in the ledger; the ledger is never
     * changed, its balance never goes below zero and a reversal must mirror its entry (V18).
     */
    @Test
    @Requirement("URS-INV-001")
    void approvalPlacesTheUnitsInAnAppendOnlyLedger() throws Exception {
        String study = approvedStudy(protocolWithUnits(), "CH-02");     // 3 + 2 + 2 for testing, 4 reserve
        String inventory = body(call(manager, get("/api/v1/studies/" + study + "/inventory")));
        assertTrue(inventory.contains("\"placed\":11") && inventory.contains("\"remaining\":11")
                && inventory.contains("\"reserveAvailable\":4") && inventory.contains("\"stillNeeded\":7")
                && inventory.contains("\"shortfall\":0") && inventory.contains("\"fillUnitCode\":\"BLISTER\""),
                inventory);
        assertTrue(chunk(inventory, "\"type\":\"PLACE\"").contains("\"quantity\":11")
                && chunk(inventory, "\"type\":\"PLACE\"").contains("\"performedBy\":\"Quinn Approver\""), inventory);
        assertTrue(auditTrail("STUDY", UUID.fromString(study)).stream().anyMatch(a -> a.startsWith("INVENTORY_PLACE")));
        assertEquals(404, call(managerS2, get("/api/v1/studies/" + study + "/inventory")).getResponse().getStatus());

        SQLException changed = assertThrows(SQLException.class,
                () -> ownerSql("UPDATE app.inventory_entry SET quantity = 12 WHERE study_id = '" + study + "'"));
        assertTrue(changed.getMessage().contains("ARQ-INV-001"), changed.getMessage());
        String pull = """
                INSERT INTO app.inventory_entry (tenant_id, id, study_id, study_timepoint_id, entry_type, quantity,
                                                 performed_on, performed_by, reverses_entry_id)
                SELECT app.current_tenant(), gen_random_uuid(), t.study_id, t.id, '%s', %d, current_date, '%s', %s
                  FROM app.study_timepoint t WHERE t.study_id = '%s' AND t.seq = 0""";
        SQLException tooMany = assertThrows(SQLException.class,
                () -> ownerSql(pull.formatted("PULL", -12, manager.id(), "NULL", study)));
        assertTrue(tooMany.getMessage().contains("ARQ-INV-002"), tooMany.getMessage());
        SQLException badReversal = assertThrows(SQLException.class, () -> ownerSql(pull.formatted("REVERSAL", 5,
                manager.id(), "(SELECT id FROM app.inventory_entry WHERE entry_type = 'PLACE' AND study_id = '"
                        + study + "')", study)));
        assertTrue(badReversal.getMessage().contains("ARQ-INV-003"), badReversal.getMessage());

        ownerSql(pull.formatted("PULL", -3, manager.id(), "NULL", study));
        String after = body(call(manager, get("/api/v1/studies/" + study + "/inventory")));
        assertTrue(after.contains("\"pulled\":3") && after.contains("\"remaining\":8")
                && chunk(after, "\"label\":\"Initial\"").contains("\"unitsPulled\":3"), after);
    }

    /**
     * URS-INV-002, URS-SCH-007: a pull takes the planned units out of the ledger and moves the time point to
     * PULLED; a wrong barcode, a partial pull (unless enabled), more than planned, a future date, no permission
     * and another site's study are refused; outside the window a comment is required and the pull is flagged.
     */
    @Test
    @Requirement({"URS-INV-002", "URS-SCH-007", "URS-INV-004"})
    void aPullTakesThePlannedUnitsAndMovesTheTimePointToPulled() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));
        String study = approvedStudy(protocolWithUnits(), "CH-02", today.minusDays(1));   // initial due now
        String code = first(STUDY_CODE, body(call(manager, get("/api/v1/studies/" + study))));
        String initial = timepoint(study, "Initial");

        assertError(pull(manager, today, initial, 0, null, code + "-01", null), "SCAN_MISMATCH");
        assertError(pull(manager, today, initial, 0, 2, null, null), "PARTIAL_NOT_ALLOWED");
        assertError(pull(manager, today, initial, 0, 4, null, null), "OUT_OF_RANGE");
        assertError(pull(manager, today.plusDays(1), initial, 0, null, null, null), "IN_THE_FUTURE");
        assertEquals(403, pull(approver, today, initial, 0, null, null, null).getResponse().getStatus());
        assertEquals(404, pull(managerS2, today, initial, 0, null, null, null).getResponse().getStatus());

        MvcResult pulled = pull(manager, today, initial, 0, null, " " + code.toLowerCase() + "-00 ", null);
        assertEquals(200, pulled.getResponse().getStatus(), body(pulled));
        assertTrue(body(pulled).contains("\"units\":3") && body(pulled).contains("\"outOfWindow\":null"), body(pulled));
        String tp = chunk(body(call(manager, get("/api/v1/studies/" + study + "/schedule"))), "\"label\":\"Initial\"");
        assertTrue(tp.contains("\"status\":\"PULLED\"") && tp.contains("\"pulledOn\":\"" + today + "\"")
                && tp.contains("\"pulledBy\":\"Sam Manager\""), tp);
        String inventory = body(call(manager, get("/api/v1/studies/" + study + "/inventory")));
        assertTrue(inventory.contains("\"pulled\":3") && inventory.contains("\"remaining\":8")
                && chunk(inventory, "\"type\":\"PULL\"").contains("\"scannedLabel\":\"" + code.toLowerCase() + "-00\""),
                inventory);
        assertTrue(auditTrail("STUDY", UUID.fromString(study)).stream()
                .anyMatch(a -> a.startsWith("PULL") && a.contains("PULLED")));
        assertEquals(409, pull(manager, today, initial, 0, null, null, null).getResponse().getStatus(),
                "already pulled (version changed)");

        // 3M is months away: early, so a comment is needed, and it is flagged
        String threeM = timepoint(study, "3M");
        assertError(pull(manager, today, threeM, 0, null, null, null), "OUT_OF_WINDOW");
        ok(pull(manager, today, threeM, 0, null, null, "Pulled early for the method transfer"));
        assertTrue(chunk(body(call(manager, get("/api/v1/studies/" + study + "/schedule"))), "\"label\":\"3M\"")
                .contains("\"pulledOutOfWindow\":\"EARLY\""));

        // partial pulls once the site allows them (BR-038)
        ownerSql("UPDATE app.tenant_setting SET value = 'true' WHERE setting_key = 'inventory.partial_pull_allowed'");
        ok(pull(manager, today, timepoint(study, "6M"), 0, 1, null, "Early, one unit for the method transfer"));
        String after = body(call(manager, get("/api/v1/studies/" + study + "/inventory")));
        assertTrue(after.contains("\"pulled\":6") && after.contains("\"remaining\":5")
                && after.contains("\"reserveAvailable\":4"), after);
    }

    /** URS-INV-002: two people recording the same pull at the same time: one succeeds, the other gets a conflict. */
    @Test
    @Requirement("URS-INV-002")
    void concurrentPullsOfOneTimePointRecordItOnce() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));
        String study = approvedStudy(protocolWithUnits(), "CH-02", today.minusDays(1));
        String initial = timepoint(study, "Initial");
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<MvcResult> a = pool.submit(() -> pull(manager, today, initial, 0, null, null, null));
            Future<MvcResult> b = pool.submit(() -> pull(both, today, initial, 0, null, null, null));
            List<Integer> statuses = new ArrayList<>(List.of(a.get().getResponse().getStatus(),
                    b.get().getResponse().getStatus()));
            statuses.sort(null);
            assertEquals(List.of(200, 409), statuses);
        }
        assertTrue(body(call(manager, get("/api/v1/studies/" + study + "/inventory"))).contains("\"pulled\":3"));
    }

    /**
     * URS-INV-003/005: an extra pull needs the setting, a comment and reserve left; a pull is undone by a reversal
     * entry (the original stays), which puts the time point back to SCHEDULED so it can be pulled again.
     */
    @Test
    @Requirement({"URS-INV-003", "URS-INV-005"})
    void extraPullsComeFromTheReserveAndAReversedPullCanBePulledAgain() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));
        String study = approvedStudy(protocolWithUnits(), "CH-02", today.minusDays(1));   // 11 = 7 + 4 reserve
        String initial = timepoint(study, "Initial");
        ok(pull(manager, today, initial, 0, null, null, null));

        assertError(extra(manager, initial, 2, "Retest of assay"), "EXTRAS_NOT_ALLOWED");
        ownerSql("UPDATE app.tenant_setting SET value = 'true' WHERE setting_key = 'inventory.extras_allowed'");
        assertError(extra(manager, initial, 2, null), "REQUIRED");
        assertError(extra(manager, initial, 5, "Retest of assay"), "NOT_ENOUGH_RESERVE");
        assertError(extra(manager, timepoint(study, "3M"), 1, "Retest of assay"), "NOT_PULLED");
        assertEquals(403, extra(approver, initial, 1, "Retest of assay").getResponse().getStatus());
        MvcResult extra = extra(manager, initial, 2, "Retest of assay");
        assertEquals(200, extra.getResponse().getStatus(), body(extra));
        String inv = body(extra);
        assertTrue(inv.contains("\"extraPulled\":2") && inv.contains("\"reserveAvailable\":2")
                && inv.contains("\"remaining\":6"), inv);

        String pullEntry = first(ID, chunk(inv, "\"type\":\"PULL\""));
        String placeEntry = first(ID, chunk(inv, "\"type\":\"PLACE\""));
        assertEquals(403, reverse(approver, pullEntry, "Wrong study pulled").getResponse().getStatus());
        assertError(reverse(manager, pullEntry, null), "REQUIRED");
        assertEquals(409, reverse(manager, placeEntry, "Wrong study").getResponse().getStatus(),
                "the placement can't be reversed");
        MvcResult reversed = reverse(manager, pullEntry, "Wrong study pulled");
        assertEquals(200, reversed.getResponse().getStatus(), body(reversed));
        assertTrue(body(reversed).contains("\"pulled\":0") && body(reversed).contains("\"remaining\":9")
                && chunk(body(reversed), "\"type\":\"PULL\"").contains("\"reversedBy\":\"")
                && chunk(body(reversed), "\"type\":\"REVERSAL\"").contains("\"comment\":\"Wrong study pulled\""),
                body(reversed));
        assertEquals(409, reverse(manager, pullEntry, "Again").getResponse().getStatus(), "only once");
        String tp = chunk(body(call(manager, get("/api/v1/studies/" + study + "/schedule"))), "\"label\":\"Initial\"");
        assertTrue(tp.contains("\"status\":\"SCHEDULED\"") && tp.contains("\"pulledOn\":null")
                && tp.contains("\"version\":2"), tp);

        ok(pull(manager, today, initial, 2, null, null, null));
        String after = body(call(manager, get("/api/v1/studies/" + study + "/inventory")));
        assertTrue(after.contains("\"pulled\":3") && after.contains("\"extraPulled\":2")
                && after.contains("\"remaining\":6"), after);
        List<String> trail = auditTrail("STUDY", UUID.fromString(study));
        assertTrue(trail.stream().anyMatch(a -> a.startsWith("EXTRA_PULL"))
                && trail.stream().anyMatch(a -> a.startsWith("REVERSAL") && a.contains("SCHEDULED")), trail.toString());
    }

    /**
     * URS-INV-006: a destruction names units, method and a witness and is e-signed by the person destroying the
     * units; a running study can only destroy what no open time point needs; the named witness (and only they)
     * signs afterwards.
     */
    @Test
    @Requirement("URS-INV-006")
    void aDestructionIsSignedByTheDestroyerAndThenByTheWitness() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));
        // started yesterday, so today is a valid destruction date; 11 placed, 7 still needed → 4 spare
        String study = approvedStudy(protocolWithUnits(), "CH-02", today.minusDays(1));
        long version = Long.parseLong(first(Pattern.compile("\"version\":(\\d+)"),
                body(call(manager, get("/api/v1/studies/" + study)))));
        String witnesses = body(call(manager, get("/api/v1/studies/" + study + "/destruction-witnesses")));
        assertTrue(witnesses.contains("Quinn Approver") && witnesses.contains("Bo Both")
                && !witnesses.contains("Sam Manager") && !witnesses.contains("Max Manager"), witnesses);

        SecurityTestSupport.grantSigningReauth(manager.session(), tenant, manager.id(), "STUDY", UUID.fromString(study),
                version);
        assertError(destroy(study, version, 5, approver.id()), "TOO_MANY");
        assertError(destroy(study, version, 2, manager.id()), "NOT_YOURSELF");
        assertError(destroy(study, version, 2, managerS2.id()), "NOT_ALLOWED");
        MvcResult destroyed = destroy(study, version, 4, approver.id());
        assertEquals(200, destroyed.getResponse().getStatus(), body(destroyed));
        String entry = chunk(body(destroyed), "\"type\":\"DESTROY\"");
        assertTrue(body(destroyed).contains("\"destroyed\":4") && body(destroyed).contains("\"remaining\":7")
                && entry.contains("\"method\":\"Incineration\"") && entry.contains("\"witness\":\"Quinn Approver\"")
                && entry.contains("\"performerSignature\":{\"name\":\"Sam Manager\"")
                && entry.contains("\"witnessSignature\":null"), entry);
        String entryId = first(ID, entry);

        assertTrue(body(call(approver, get("/api/v1/destructions/awaiting-my-witness"))).contains(entryId));
        assertEquals("[]", body(call(manager, get("/api/v1/destructions/awaiting-my-witness"))));
        assertEquals(403, send(manager, post("/api/v1/inventory-entries/" + entryId + "/witness"), "{}")
                .getResponse().getStatus(), "only the named witness signs");
        SecurityTestSupport.grantSigningReauth(approver.session(), tenant, approver.id(), "INVENTORY_ENTRY",
                UUID.fromString(entryId), 0);
        MvcResult witnessed = send(approver, post("/api/v1/inventory-entries/" + entryId + "/witness"), "{}");
        assertEquals(200, witnessed.getResponse().getStatus(), body(witnessed));
        assertTrue(chunk(body(witnessed), "\"type\":\"DESTROY\"")
                .contains("\"witnessSignature\":{\"name\":\"Quinn Approver\""), body(witnessed));
        assertEquals("[]", body(call(approver, get("/api/v1/destructions/awaiting-my-witness"))));
        assertEquals(409, send(approver, post("/api/v1/inventory-entries/" + entryId + "/witness"), "{}")
                .getResponse().getStatus(), "signed once");
        List<String> trail = auditTrail("STUDY", UUID.fromString(study));
        assertTrue(trail.stream().anyMatch(a -> a.startsWith("DESTROY") && a.contains("Incineration"))
                && trail.stream().anyMatch(a -> a.startsWith("WITNESS")), trail.toString());
    }

    /**
     * URS-LBL-002/003/004: with the setting on, a study can't be approved before its labels are printed; labels
     * print from the planned time points with the barcodes the stored schedule keeps; every job is logged; printing
     * a barcode again is a reprint that needs a reason.
     */
    @Test
    @Requirement({"URS-LBL-002", "URS-LBL-003", "URS-LBL-004"})
    void labelsArePrintedBeforeApprovalLoggedAndReprintedWithAReason() throws Exception {
        ownerSql("UPDATE app.tenant_setting SET value = 'true' WHERE setting_key = 'labels.required_for_study_approval'");
        LocalDate start = LocalDate.now(ZoneId.of("America/New_York")).plusDays(7);
        String study = all(ID, body(send(manager, post("/api/v1/studies"), loginJson(start, protocolWithUnits(),
                "CH-02", null, null)))).getFirst();
        String code = first(STUDY_CODE, body(call(manager, get("/api/v1/studies/" + study))));
        ok(send(manager, post("/api/v1/studies/" + study + "/submit"), "{\"expectedVersion\":0}"));
        assertError(approve(approver, study, 1), "LABELS_REQUIRED");

        String options = body(call(manager, get("/api/v1/studies/" + study + "/labels")));
        assertTrue(options.contains("\"planned\":true") && options.contains("\"requiredForApproval\":true")
                && chunk(options, "\"barcode\":\"" + code + "-00\"").contains("\"unitsPlanned\":3")
                && options.contains("\"code\":\"STD_2D\"") && options.contains("\"code\":\"LARGE_2D\""), options);
        assertEquals(403, send(approver, post("/api/v1/studies/" + study + "/labels/print"), "{}")
                .getResponse().getStatus(), "QA can't print labels");
        MvcResult pdf = send(manager, post("/api/v1/studies/" + study + "/labels/print"), """
                {"templateCode":"STD_2D","format":"PDF_LABELS","items":[{"seq":0},{"seq":1,"copies":2}]}""");
        assertEquals(200, pdf.getResponse().getStatus(), body(pdf));
        assertEquals("application/pdf", pdf.getResponse().getContentType());
        assertTrue(new String(pdf.getResponse().getContentAsByteArray(), StandardCharsets.ISO_8859_1)
                .startsWith("%PDF-1.4"));
        assertNotNull(pdf.getResponse().getHeader("X-Label-Job"));

        MvcResult approved = approve(approver, study, 1);
        assertEquals(200, approved.getResponse().getStatus(), body(approved));
        String after = body(call(manager, get("/api/v1/studies/" + study + "/labels")));
        assertTrue(after.contains("\"planned\":false")
                && chunk(after, "\"barcode\":\"" + code + "-00\"").contains("\"printed\":3")
                && chunk(after, "\"barcode\":\"" + code + "-01\"").contains("\"printed\":2")
                && after.contains("\"labelCount\":5") && after.contains("\"reprint\":false"),
                "the stored schedule keeps the planned barcodes: " + after);

        String again = "{\"templateCode\":\"STD_1D\",\"format\":\"ZPL\",\"items\":[{\"seq\":0,\"copies\":1}]";
        assertError(send(manager, post("/api/v1/studies/" + study + "/labels/print"), again + "}"), "REPRINT_REASON");
        MvcResult zpl = send(manager, post("/api/v1/studies/" + study + "/labels/print"),
                again + ",\"reason\":\"Label damaged in the chamber\"}");
        assertEquals(200, zpl.getResponse().getStatus(), body(zpl));
        assertTrue(zpl.getResponse().getContentType().startsWith("application/vnd.zebra-zpl")
                && new String(zpl.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8)
                        .contains("^BCN,70,N,N,N^FD" + code + "-00^FS"));
        String log = body(call(manager, get("/api/v1/studies/" + study + "/labels")));
        assertTrue(log.contains("\"reprint\":true") && log.contains("\"reason\":\"Label damaged in the chamber\""), log);
        assertEquals(404, call(managerS2, get("/api/v1/studies/" + study + "/labels")).getResponse().getStatus());
        List<String> trail = auditTrail("STUDY", UUID.fromString(study));
        assertTrue(trail.stream().anyMatch(a -> a.startsWith("LABEL_PRINT"))
                && trail.stream().anyMatch(a -> a.startsWith("LABEL_REPRINT")), trail.toString());
    }

    /**
     * URS-SCH-006: reminders go to the people who pull at the site, once per time point and pull date; a due pull
     * becomes overdue when its window has passed; the job takes the date, so the test moves time forward.
     */
    @Test
    @Requirement("URS-SCH-006")
    void pullRemindersReachThePullersOnceAndTurnOverdue() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));
        LocalDate start = today.minusDays(1);
        String study = approvedStudy(protocolWithUnits(), "CH-02", start);
        String code = first(STUDY_CODE, body(call(manager, get("/api/v1/studies/" + study))));

        assertTrue(reminders.run(tenant, today) >= 1);
        assertEquals(0, reminders.run(tenant, today), "each reminder once");
        String inbox = body(call(manager, get("/api/v1/notifications")));
        assertTrue(inbox.contains("\"unread\":1") && inbox.contains("\"kind\":\"PULL_DUE\"")
                && inbox.contains("Pull due: " + code + " Initial") && inbox.contains("/studies/" + study), inbox);
        assertTrue(body(call(approver, get("/api/v1/notifications"))).contains("\"items\":[]"), "QA doesn't pull");
        assertTrue(body(call(managerS2, get("/api/v1/notifications"))).contains("\"items\":[]"), "other site");

        reminders.run(tenant, today.plusDays(5));               // the initial window (± 3 days) has passed
        inbox = body(call(manager, get("/api/v1/notifications")));
        assertTrue(inbox.contains("\"unread\":2") && inbox.contains("Pull overdue: " + code + " Initial")
                && !inbox.contains(code + " 3M"), inbox);
        reminders.run(tenant, start.plusMonths(3));              // the 3M window is open
        inbox = body(call(manager, get("/api/v1/notifications")));
        assertTrue(inbox.contains("\"unread\":3") && inbox.contains("Pull due: " + code + " 3M"), inbox);

        String overdue = first(ID, chunk(inbox, "\"kind\":\"PULL_OVERDUE\""));
        assertEquals(404, send(approver, post("/api/v1/notifications/" + overdue + "/read"), "{}")
                .getResponse().getStatus(), "only one's own");
        assertTrue(body(send(manager, post("/api/v1/notifications/" + overdue + "/read"), "{}"))
                .contains("\"unread\":2"));
        assertTrue(body(send(manager, post("/api/v1/notifications/read-all"), "{}")).contains("\"unread\":0"));
    }

    /**
     * URS-RES-001, URS-SCH-007: approval plans the tests of each time point from the protocol matrix; pulled time
     * points wait on the testing work list (and remind the analysts), and an analyst starts testing on a date
     * between the pull and today; a pull in testing can't be reversed.
     */
    @Test
    @Requirement({"URS-RES-001", "URS-SCH-007", "URS-SCH-006"})
    void pulledSamplesGoIntoTestingWithTheirPlannedTests() throws Exception {
        Actor analyst = actor("ana", "Ann Analyst", List.of(role("ANALYST", "S1")));
        LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));
        String study = approvedStudy(protocolWithUnits(), "CH-02", today.minusDays(1));
        String code = first(STUDY_CODE, body(call(manager, get("/api/v1/studies/" + study))));
        String initial = timepoint(study, "Initial");
        ok(pull(manager, today, initial, 0, null, null, null));

        String list = body(call(analyst, get("/api/v1/testing")));
        String row = chunk(list, "\"label\":\"Initial\"");
        assertTrue(row.contains("\"status\":\"PULLED\"") && row.contains("\"testsPlanned\":1")
                && row.contains("\"testsEntered\":0") && row.contains("\"version\":1"), list);
        assertEquals("[]", body(call(managerS2, get("/api/v1/testing"))), "other site");

        reminders.run(tenant, today.plusDays(2));                 // one day after the pull, testing hasn't started
        assertTrue(body(call(analyst, get("/api/v1/notifications"))).contains("Testing not started: " + code
                + " Initial"));
        assertFalse(body(call(manager, get("/api/v1/notifications"))).contains("Testing not started"),
                "testing reminders go to who enters results");

        assertEquals(403, startTesting(manager, today, initial, 1).getResponse().getStatus(), "managers don't test");
        assertError(startTesting(analyst, today.minusDays(2), initial, 1), "BEFORE_PULL");
        assertError(startTesting(analyst, today.plusDays(1), initial, 1), "IN_THE_FUTURE");
        MvcResult started = startTesting(analyst, today, initial, 1);
        assertEquals(200, started.getResponse().getStatus(), body(started));
        assertTrue(chunk(body(started), "\"label\":\"Initial\"").contains("\"status\":\"IN_TESTING\"")
                && body(started).contains("\"testingStartedBy\":\"Ann Analyst\""), body(started));
        assertEquals(409, startTesting(analyst, today, initial, 2).getResponse().getStatus(), "already in testing");
        assertTrue(chunk(body(call(manager, get("/api/v1/studies/" + study + "/schedule"))), "\"label\":\"Initial\"")
                .contains("\"status\":\"IN_TESTING\""));

        String inventory = body(call(manager, get("/api/v1/studies/" + study + "/inventory")));
        assertError(reverse(manager, first(ID, chunk(inventory, "\"type\":\"PULL\"")), "Wrong sample"),
                "TESTING_STARTED");
        List<String> trail = auditTrail("STUDY", UUID.fromString(study));
        assertTrue(trail.stream().anyMatch(a -> a.startsWith("RESULTS_PLANNED"))
                && trail.stream().anyMatch(a -> a.startsWith("TESTING_START")), trail.toString());
    }

    /**
     * URS-RES-002/003/004: an analyst enters replicates (numbers, qualifiers), the server parses them and calculates
     * the reportable result (mean, unrounded kept; qualified replicates excluded and flagged), submits a complete
     * result, or records a test as not performed with a reason; managers can look but not enter.
     */
    @Test
    @Requirement({"URS-RES-002", "URS-RES-003", "URS-RES-004"})
    void anAnalystEntersReplicatesAndTheServerCalculatesTheReportableResult() throws Exception {
        Actor analyst = actor("ana", "Ann Analyst", List.of(role("ANALYST", "S1")));
        LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));
        String study = approvedStudy(protocolWithUnits(), "CH-02", today.minusDays(1));
        String initial = timepoint(study, "Initial");
        ok(pull(manager, today, initial, 0, null, null, null));
        ok(startTesting(analyst, today, initial, 1));

        String view = body(call(analyst, get("/api/v1/study-timepoints/" + initial + "/results")));
        assertTrue(view.contains("\"editable\":true") && view.contains("\"replicatesRequired\":2")
                && view.contains("\"status\":\"PLANNED\"") && view.contains("\"testName\":\"Assay (HPLC)\""), view);
        String result = first(ID, view);
        assertTrue(body(call(manager, get("/api/v1/study-timepoints/" + initial + "/results")))
                .contains("\"editable\":false"), "managers look but don't enter");

        MvcResult bad = saveResult(analyst, result, 0, "\"12,5\", \"\"", today);
        assertEquals(400, bad.getResponse().getStatus(), body(bad));
        assertTrue(body(bad).contains("\"field\":\"replicates[0]\"") && body(bad).contains("INVALID_VALUE"), body(bad));
        assertEquals(403, saveResult(manager, result, 0, "\"98.7\"", today).getResponse().getStatus());

        String one = body(saveResult(analyst, result, 0, "\"98.7\", \"\"", today));
        assertTrue(one.contains("\"status\":\"IN_PROGRESS\"") && one.contains("\"reportableNumeric\":98.7"), one);
        assertError(send(analyst, post("/api/v1/test-results/" + result + "/submit"), "{\"expectedVersion\":1}"),
                "INCOMPLETE");
        String mixed = body(saveResult(analyst, result, 1, "\"98.7\", \"<LOQ\"", today));
        assertTrue(mixed.contains("\"mixed\":true") && mixed.contains("\"reportableNumeric\":98.7")
                && mixed.contains("\"display\":\"<LOQ\""), mixed);
        String two = body(saveResult(analyst, result, 2, "\"98.7\", \"99.2\"", today));
        assertTrue(two.contains("\"reportableNumeric\":98.95") && two.contains("\"mixed\":false")
                && two.contains("\"analystName\":\"Ann Analyst\""), two);
        MvcResult submitted = send(analyst, post("/api/v1/test-results/" + result + "/submit"), "{\"expectedVersion\":3}");
        assertEquals(200, submitted.getResponse().getStatus(), body(submitted));
        assertTrue(body(submitted).contains("\"status\":\"SUBMITTED\"") && body(submitted).contains("\"submittedAt\":\""),
                body(submitted));
        assertEquals(409, saveResult(analyst, result, 4, "\"1\", \"2\"", today).getResponse().getStatus(),
                "a submitted result isn't edited");

        // 3M pulled early and tested: the test wasn't performed
        String threeM = timepoint(study, "3M");
        ok(pull(manager, today, threeM, 0, null, null, "Pulled early for the method transfer"));
        ok(startTesting(analyst, today, threeM, 1));
        String other = first(ID, body(call(analyst, get("/api/v1/study-timepoints/" + threeM + "/results"))));
        assertError(send(analyst, post("/api/v1/test-results/" + other + "/not-tested"), "{\"expectedVersion\":0}"),
                "REQUIRED");
        String notTested = body(send(analyst, post("/api/v1/test-results/" + other + "/not-tested"),
                "{\"expectedVersion\":0,\"reason\":\"Sample container broken\"}"));
        assertTrue(notTested.contains("\"status\":\"NOT_TESTED\"")
                && notTested.contains("\"notTestedReason\":\"Sample container broken\""), notTested);

        List<String> trail = auditTrail("STUDY", UUID.fromString(study));
        assertTrue(trail.stream().anyMatch(a -> a.startsWith("RESULT_SAVE") && a.contains("Assay (HPLC).replicate2"))
                && trail.stream().anyMatch(a -> a.startsWith("RESULT_SUBMIT"))
                && trail.stream().anyMatch(a -> a.startsWith("RESULT_NOT_TESTED")), trail.toString());
    }

    /**
     * S4.3: every save flags the result against the specification (OOS), the alert limits and the previous time
     * point (OOT, legacy % change), replicates included where the specification has replicate limits; submitting
     * an OOS result notifies the users who manage investigations, who list it and link it to an investigation.
     */
    @Test
    @Requirement({"URS-RES-005", "URS-OOT-001", "URS-OOT-002", "URS-OOT-004"})
    void resultsAreFlaggedOosAlertAndOotAndInvestigationsAreLinked() throws Exception {
        ownerSql("""
                UPDATE app.spec_test SET alert_lower = 97, alert_upper = 103, variance_lower_pct = 2,
                       variance_upper_pct = 2, decimals = 1, replicate_rule = '{"lower": 90, "upper": 110}'""");
        Actor analyst = actor("ana", "Ann Analyst", List.of(role("ANALYST", "S1")));
        LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));
        String study = approvedStudy(protocolWithUnits(), "CH-02", today.minusDays(1));
        String initial = timepoint(study, "Initial");
        ok(pull(manager, today, initial, 0, null, null, null));
        ok(startTesting(analyst, today, initial, 1));
        String first = first(ID, body(call(analyst, get("/api/v1/study-timepoints/" + initial + "/results"))));
        String clean = body(saveResult(analyst, first, 0, "\"99.0\", \"99.4\"", today));
        assertTrue(clean.contains("\"oos\":false") && clean.contains("\"alert\":false")
                && clean.contains("\"oot\":false") && clean.contains("\"flagReason\":null"), clean);
        ok(send(analyst, post("/api/v1/test-results/" + first + "/submit"), "{\"expectedVersion\":1}"));

        String threeM = timepoint(study, "3M");
        ok(pull(manager, today, threeM, 0, null, null, "Pulled early for the method transfer"));
        ok(startTesting(analyst, today, threeM, 1));
        String result = first(ID, body(call(analyst, get("/api/v1/study-timepoints/" + threeM + "/results"))));
        String low = body(saveResult(analyst, result, 0, "\"96.4\", \"96.8\"", today));
        assertTrue(low.contains("\"oos\":false") && low.contains("\"alert\":true") && low.contains("\"oot\":true")
                && low.contains("\"ootPrevious\":99.2") && low.contains("\"ootChangePct\":2.62"), low);
        String out = body(saveResult(analyst, result, 1, "\"88.0\", \"99.0\"", today));
        assertTrue(out.contains("\"oos\":true") && out.contains("1 replicate outside 90")
                && out.contains("93.5 outside the specification 95"), out);
        assertTrue(chunk(out, "\"no\":1").contains("\"oos\":true")
                && chunk(out, "\"no\":2").contains("\"oos\":false"), out);
        ok(send(analyst, post("/api/v1/test-results/" + result + "/submit"), "{\"expectedVersion\":2}"));

        String inbox = body(call(approver, get("/api/v1/notifications")));
        assertTrue(inbox.contains("RESULT_OOS") && inbox.contains("/results/" + threeM), inbox);
        assertFalse(body(call(analyst, get("/api/v1/notifications"))).contains("RESULT_OOS"), "analysts don't investigate");

        String oos = body(call(approver, get("/api/v1/results/flagged?flag=OOS")));
        assertTrue(oos.contains(result) && !oos.contains(first), oos);
        assertTrue(body(call(approver, get("/api/v1/results/flagged"))).contains(result));
        assertEquals(400, call(approver, get("/api/v1/results/flagged?flag=BAD")).getResponse().getStatus());
        assertEquals("[]", body(call(managerS2, get("/api/v1/results/flagged"))), "other site");

        String link = "/api/v1/test-results/" + result + "/investigation";
        assertEquals(403, send(analyst, post(link), "{\"expectedVersion\":3,\"reference\":\"DEV-1\"}")
                .getResponse().getStatus());
        String linked = body(send(approver, post(link), "{\"expectedVersion\":3,\"reference\":\"DEV-2026-0142\"}"));
        assertTrue(linked.contains("\"investigationRef\":\"DEV-2026-0142\""), linked);
        assertError(send(approver, post(link), "{\"expectedVersion\":4,\"reference\":\"DEV-2026-0150\"}"),
                "REQUIRED");

        List<String> trail = auditTrail("STUDY", UUID.fromString(study));
        assertTrue(trail.stream().anyMatch(a -> a.startsWith("RESULT_SAVE") && a.contains("Assay (HPLC).flags"))
                && trail.stream().anyMatch(a -> a.startsWith("RESULT_INVESTIGATION_LINK")), trail.toString());
    }

    /**
     * S4.4: the template lists the open results; an upload is validated row by row into a preview (rejected rows
     * say why, file problems reject the whole file); applying saves the valid rows as drafts, all or nothing, and a
     * result changed since the preview stops the import; uploads and applies are audited.
     */
    @Test
    @Requirement("URS-RES-007")
    void resultsAreImportedFromAFileAfterAPreview() throws Exception {
        Actor analyst = actor("ana", "Ann Analyst", List.of(role("ANALYST", "S1")));
        Actor other = actor("ana2", "Al Analyst", List.of(role("ANALYST", "S1")));
        LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));
        String study = approvedStudy(protocolWithUnits(), "CH-02", today.minusDays(1));
        String code = first(STUDY_CODE, body(call(manager, get("/api/v1/studies/" + study))));
        String initial = timepoint(study, "Initial");
        ok(pull(manager, today, initial, 0, null, null, null));
        ok(startTesting(analyst, today, initial, 1));

        MvcResult csvTemplate = send(analyst, post("/api/v1/results/import-template"), "{\"format\":\"csv\"}");
        String template = body(csvTemplate);
        assertTrue(template.contains("Study,Time point,Test code,Test,Unit,Specification,Replicate 1,Replicate 2,"
                + "Test date,Reference,Analyst") && template.contains(code + ",Initial,ASSAY,Assay (HPLC)"), template);
        MvcResult xlsx = send(analyst, post("/api/v1/results/import-template"), "{\"format\":\"xlsx\"}");
        assertEquals(200, xlsx.getResponse().getStatus());
        assertEquals('P', (char) xlsx.getResponse().getContentAsByteArray()[0], "a zip (xlsx)");
        assertEquals(403, send(manager, post("/api/v1/results/import-template"), "{}").getResponse().getStatus());

        String csv = """
                Study,Time point,Test code,Replicate 1,Replicate 2,Test date,Reference,Analyst
                %1$s,Initial,ASSAY,98.7,99.1,%2$s,NB-IMP-1,
                %1$s,Initial,ASSAY,1,2,%2$s,NB-IMP-1,
                %1$s,3M,ASSAY,1,2,%2$s,,
                NOPE-1,Initial,ASSAY,1,2,,,
                %1$s,Initial,XYZ,12,5,,,
                """.formatted(code, today);
        String job = body(upload(analyst, "results.csv", csv));
        assertTrue(job.contains("\"status\":\"VALIDATED\"") && job.contains("\"rowsTotal\":5")
                && job.contains("\"rowsValid\":1") && job.contains("\"reportable\":\"98.9\""), job);
        assertTrue(job.contains("the same result as line 2") && job.contains("time point 3M isn't in testing")
                && job.contains("study NOPE-1 not found") && job.contains("no test XYZ planned"), job);
        String jobId = first(ID, job);
        assertEquals(404, call(other, get("/api/v1/results/imports/" + jobId)).getResponse().getStatus(), "mine only");
        String result = first(ID, body(call(analyst, get("/api/v1/study-timepoints/" + initial + "/results"))));
        assertTrue(body(call(analyst, get("/api/v1/study-timepoints/" + initial + "/results")))
                .contains("\"status\":\"PLANNED\""), "nothing saved by the preview");

        String applied = body(send(analyst, post("/api/v1/results/imports/" + jobId + "/apply"), "{\"expectedVersion\":0}"));
        assertTrue(applied.contains("\"status\":\"APPLIED\"") && applied.contains("\"appliedAt\":\""), applied);
        String saved = body(call(analyst, get("/api/v1/study-timepoints/" + initial + "/results")));
        assertTrue(saved.contains("\"status\":\"IN_PROGRESS\"") && saved.contains("\"reportableNumeric\":98.9")
                && saved.contains("\"reference\":\"NB-IMP-1\""), saved);
        assertEquals(409, send(analyst, post("/api/v1/results/imports/" + jobId + "/apply"), "{\"expectedVersion\":1}")
                .getResponse().getStatus(), "applied once");

        // a result changed after the preview: nothing is imported
        String again = first(ID, body(upload(analyst, "again.csv", """
                Study,Time point,Test code,Replicate 1,Replicate 2,Test date,Reference
                %s,Initial,ASSAY,97.0,97.2,%s,NB-IMP-2
                """.formatted(code, today))));
        ok(saveResult(analyst, result, 1, "\"98.0\", \"98.2\"", today));
        assertEquals(409, send(analyst, post("/api/v1/results/imports/" + again + "/apply"), "{\"expectedVersion\":0}")
                .getResponse().getStatus());
        assertTrue(body(call(analyst, get("/api/v1/study-timepoints/" + initial + "/results")))
                .contains("\"reportableNumeric\":98.1"), "the change stays");
        ok(send(analyst, post("/api/v1/results/imports/" + again + "/cancel"), "{\"expectedVersion\":0}"));

        String pdf = body(upload(analyst, "results.pdf", "%PDF-1.7"));
        assertTrue(pdf.contains("\"status\":\"REJECTED\"") && pdf.contains("only .csv and .xlsx"), pdf);
        String noColumn = body(upload(analyst, "x.csv", "Study,Replicate 1\n" + code + ",1\n"));
        assertTrue(noColumn.contains("REJECTED") && noColumn.contains("“Time point” is missing"), noColumn);

        List<String> trail = auditTrail("IMPORT_JOB", UUID.fromString(jobId));
        assertTrue(trail.size() == 2 && trail.get(0).startsWith("IMPORT_UPLOAD") && trail.get(1).startsWith("IMPORT_APPLY"),
                trail.toString());
        assertTrue(auditTrail("STUDY", UUID.fromString(study)).stream()
                .anyMatch(a -> a.startsWith("RESULT_SAVE") && a.contains("NB-IMP-1")));
    }

    private MvcResult upload(Actor who, String fileName, String content) throws Exception {
        return send(who, post("/api/v1/results/imports"), "{\"fileName\":\"" + fileName + "\",\"content\":\""
                + Base64.getEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8)) + "\"}");
    }

    /**
     * S4.5: with double approval a submitted result is reviewed (level 1) and approved (final) by e-signatures on
     * the time point, by people who didn't enter it; approved results are locked and the time point completed;
     * an approved result is reopened with a reason, corrected, and a reviewer rejects it back to the analyst.
     */
    @Test
    @Requirement({"URS-REV-001", "URS-REV-002", "URS-REV-003", "URS-REV-004", "URS-REV-005"})
    void resultsAreReviewedApprovedLockedReopenedAndRejected() throws Exception {
        Actor analyst = actor("ana", "Ann Analyst", List.of(role("ANALYST", "S1"), role("REVIEWER_L1", "S1")));
        Actor reviewer = actor("rev", "Rita Reviewer", List.of(role("REVIEWER_L1", "S1")));
        LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));
        String study = approvedStudy(protocolWithUnits(), "CH-02", today.minusDays(1));
        String initial = timepoint(study, "Initial");
        String results = "/api/v1/study-timepoints/" + initial + "/results";
        ok(pull(manager, today, initial, 0, null, null, null));
        ok(startTesting(analyst, today, initial, 1));
        String result = first(ID, body(call(analyst, get(results))));
        ok(saveResult(analyst, result, 0, "\"98.7\", \"99.1\"", today));
        ok(send(analyst, post("/api/v1/test-results/" + result + "/submit"), "{\"expectedVersion\":1}"));

        assertTrue(body(call(reviewer, get("/api/v1/notifications"))).contains("REVIEW_L1"), "reviewers are told");
        String queue = body(call(reviewer, get("/api/v1/review")));
        assertTrue(queue.contains(initial) && queue.contains("\"nextStep\":\"REVIEW\"")
                && queue.contains("\"awaitingReview\":1"), queue);
        assertEquals("[]", body(call(managerS2, get("/api/v1/review"))), "other site");
        String view = body(call(reviewer, get(results)));
        assertTrue(view.contains("\"approvalLevel\":\"DOUBLE\"") && view.contains("\"canReview\":true")
                && view.contains("\"stage\":\"AWAITING_REVIEW\""), view);

        // the analyst may review, but not what she entered (segregation of duties)
        assertEquals(403, sign(analyst, "review", initial, version(view), result, 2).getResponse().getStatus());
        assertEquals(403, sign(reviewer, "approve-results", initial, version(view), result, 2).getResponse().getStatus(),
                "level 1 reviewers don't approve");
        assertEquals(409, sign(reviewer, "review", initial, version(view), result, 1).getResponse().getStatus(),
                "the result changed");
        String reviewed = body(sign(reviewer, "review", initial, version(view), result, 2));
        assertTrue(reviewed.contains("\"status\":\"L1_APPROVED\"") && reviewed.contains("\"l1By\":\"Rita Reviewer\"")
                && reviewed.contains("\"stage\":\"AWAITING_APPROVAL\""), reviewed);
        assertTrue(body(call(approver, get("/api/v1/notifications"))).contains("REVIEW_FINAL"), "approvers are told");
        assertTrue(body(call(approver, get("/api/v1/review"))).contains("\"nextStep\":\"APPROVE\""));

        String approved = body(sign(approver, "approve-results", initial, version(reviewed), result, 3));
        assertTrue(approved.contains("\"status\":\"APPROVED\"") && approved.contains("\"stage\":\"APPROVED\"")
                && approved.contains("\"approvedBy\":\"Quinn Approver\"") && approved.contains("\"status\":\"COMPLETED\"")
                && approved.contains("\"testingCompletedOn\":\"" + today + "\""), approved);
        assertEquals(409, saveResult(analyst, result, 4, "\"1\", \"2\"", today).getResponse().getStatus(), "locked");
        SQLException locked = assertThrows(SQLException.class, () -> ownerSql(
                "UPDATE app.test_result SET reference = 'changed' WHERE id = '" + result + "'"));
        assertTrue(locked.getMessage().contains("ARQ-RES-001"), locked.getMessage());
        assertEquals("[]", body(call(approver, get("/api/v1/review"))), "nothing left to approve");

        // reopened with a reason, corrected and submitted again; a reviewer sends it back
        String reopen = "/api/v1/test-results/" + result + "/reopen";
        assertEquals(403, send(reviewer, post(reopen), "{\"expectedVersion\":4,\"reason\":\"Typo\"}")
                .getResponse().getStatus());
        assertError(send(approver, post(reopen), "{\"expectedVersion\":4}"), "REQUIRED");
        String reopened = body(send(approver, post(reopen),
                "{\"expectedVersion\":4,\"reason\":\"Replicate 2 transcribed wrongly (NB-12/34 p. 7)\"}"));
        assertTrue(reopened.contains("\"status\":\"IN_PROGRESS\"") && reopened.contains("\"status\":\"IN_TESTING\"")
                && reopened.contains("\"reopenCount\":1") && reopened.contains("REOPENED"), reopened);
        assertTrue(body(call(analyst, get("/api/v1/notifications"))).contains("RESULT_REOPENED"));
        ok(saveResult(analyst, result, 5, "\"98.7\", \"98.9\"", today));
        ok(send(analyst, post("/api/v1/test-results/" + result + "/submit"), "{\"expectedVersion\":6}"));
        String reject = "/api/v1/study-timepoints/" + initial + "/reject-results";
        String selection = "\"results\":[{\"resultId\":\"" + result + "\",\"expectedVersion\":7}]";
        assertError(send(reviewer, post(reject), "{" + selection + "}"), "REQUIRED");
        assertEquals(403, send(manager, post(reject), "{" + selection + ",\"reason\":\"Not mine\"}")
                .getResponse().getStatus(), "managers don't review");
        String rejected = body(send(reviewer, post(reject),
                "{" + selection + ",\"reason\":\"Attach the chromatogram for replicate 2\"}"));
        assertTrue(rejected.contains("\"status\":\"REJECTED\"")
                && rejected.contains("\"rejectedReason\":\"Attach the chromatogram for replicate 2\""), rejected);
        assertTrue(body(call(analyst, get("/api/v1/notifications"))).contains("RESULT_REJECTED"));
        String again = body(saveResult(analyst, result, 8, "\"98.7\", \"98.9\"", today));
        assertTrue(again.contains("\"status\":\"IN_PROGRESS\"") && again.contains("REJECTED_BEFORE")
                && again.contains("EDITED"), again);

        List<String> trail = auditTrail("STUDY", UUID.fromString(study));
        for (String action : List.of("RESULT_REVIEW", "RESULT_APPROVE", "RESULT_REOPEN", "RESULT_REJECT")) {
            assertTrue(trail.stream().anyMatch(a -> a.startsWith(action)), action + " in " + trail);
        }
        List<String> signed = auditTrail("STUDY_TIMEPOINT", UUID.fromString(initial));
        assertEquals(2, signed.stream().filter(a -> a.startsWith("SIGN")).count(), signed.toString());
    }

    /**
     * S5.6: a study is completed when none of its time points is left to pull or test (completed, terminated or
     * cancelled); the stability managers are told; reopening an approved result puts it back in progress.
     */
    @Test
    @Requirement({"URS-STU-005", "URS-REV-005"})
    void aStudyIsCompletedWhenNothingIsLeftAndReopenedWithAResult() throws Exception {
        Actor analyst = actor("ana", "Ann Analyst", List.of(role("ANALYST", "S1")));
        Actor reviewer = actor("rev", "Rita Reviewer", List.of(role("REVIEWER_L1", "S1")));
        LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));
        String study = approvedStudy(protocolWithUnits(), "CH-02", today.minusDays(1));
        String sixM = chunk(body(call(manager, get("/api/v1/studies/" + study + "/schedule"))), "\"label\":\"6M\"");
        ok(send(manager, post("/api/v1/study-timepoints/" + first(ID, sixM) + "/cancel"), "{\"expectedVersion\":"
                + first(Pattern.compile("\"version\":(\\d+)"), sixM) + ",\"reason\":\"Not needed for this lot\"}"));
        assertTrue(body(call(manager, get("/api/v1/studies/" + study))).contains("\"status\":\"APPROVED\""),
                "Initial and 3M are still to do");

        String last = null;
        for (String label : List.of("Initial", "3M")) {
            String tp = timepoint(study, label);
            ok(pull(manager, today, tp, 0, null, null, label.equals("3M") ? "Pulled early, last pull" : null));
            ok(startTesting(analyst, today, tp, 1));
            String path = "/api/v1/study-timepoints/" + tp + "/results";
            last = first(ID, body(call(analyst, get(path))));
            ok(saveResult(analyst, last, 0, "\"99.6\", \"100.0\"", today));
            ok(send(analyst, post("/api/v1/test-results/" + last + "/submit"), "{\"expectedVersion\":1}"));
            ok(sign(reviewer, "review", tp, version(body(call(reviewer, get(path)))), last, 2));
            ok(sign(approver, "approve-results", tp, version(body(call(approver, get(path)))), last, 3));
        }
        String completed = body(call(manager, get("/api/v1/studies/" + study)));
        assertTrue(completed.contains("\"status\":\"COMPLETED\"") && completed.contains("\"completion\":{\"at\":")
                && completed.contains("\"by\":\"Quinn Approver\""), completed);
        assertTrue(body(call(manager, get("/api/v1/notifications"))).contains("Study completed: "),
                "the stability managers are told");

        String reopened = body(send(approver, post("/api/v1/test-results/" + last + "/reopen"),
                "{\"expectedVersion\":4,\"reason\":\"Replicate 2 transcribed wrongly\"}"));
        assertTrue(reopened.contains("\"status\":\"IN_TESTING\""), reopened);
        String again = body(call(manager, get("/api/v1/studies/" + study)));
        assertTrue(again.contains("\"status\":\"APPROVED\"") && again.contains("\"completion\":null"), again);
        List<String> trail = auditTrail("STUDY", UUID.fromString(study));
        assertTrue(trail.stream().anyMatch(a -> a.startsWith("STUDY_COMPLETE"))
                && trail.stream().anyMatch(a -> a.startsWith("STUDY_REOPEN")), trail.toString());
    }

    /**
     * S5.5: approved results become an evaluation: the choices and data offered, the input snapshot sent to the
     * statistics engine with its hash, the output stored (or the engine's refusal, FAILED), immutable, and signed by
     * someone other than who ran it.
     */
    @Test
    @Requirement({"URS-EVA-001", "URS-EVA-004", "URS-EVA-005", "URS-EVA-010"})
    void approvedResultsAreEvaluatedStoredImmutablyAndSigned() throws Exception {
        StubStatsEngine engine = StubStatsEngine.get();
        Actor analyst = actor("ana", "Ann Analyst", List.of(role("ANALYST", "S1")));
        Actor reviewer = actor("rev", "Rita Reviewer", List.of(role("REVIEWER_L1", "S1")));
        Actor statistician = actor("sta", "Stan Statistician", List.of(role("STATISTICIAN", "S1")));
        LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));
        String study = approvedStudy(protocolWithUnits(), "CH-02", today.minusDays(1));
        String[][] plan = {{"Initial", "\"99.8\", \"100.2\"", null},
                           {"3M", "\"98.9\", \"99.3\"", "Pulled early for the evaluation"}};
        for (String[] step : plan) {
            String tp = timepoint(study, step[0]);
            ok(pull(manager, today, tp, 0, null, null, step[2]));
            ok(startTesting(analyst, today, tp, 1));
            String path = "/api/v1/study-timepoints/" + tp + "/results";
            String result = first(ID, body(call(analyst, get(path))));
            ok(saveResult(analyst, result, 0, step[1], today));
            ok(send(analyst, post("/api/v1/test-results/" + result + "/submit"), "{\"expectedVersion\":1}"));
            ok(sign(reviewer, "review", tp, version(body(call(reviewer, get(path)))), result, 2));
            ok(sign(approver, "approve-results", tp, version(body(call(approver, get(path)))), result, 3));
        }

        String choices = body(call(statistician, get("/api/v1/evaluations/choices")));
        assertTrue(choices.contains("\"testCode\":\"ASSAY\"") && choices.contains("\"results\":2")
                && choices.contains("\"conditionCode\":\"40C75RH\""), choices);
        String data = body(call(statistician, get("/api/v1/evaluations/data?productId=" + product + "&testMethodId="
                + assay + "&conditionCode=40C75RH")));
        assertTrue(data.contains("\"lotNumber\":\"LOT-001\"") && data.contains("\"time\":0")
                && data.contains("\"time\":3") && data.contains("\"lowerLimit\":95"), data);
        assertTrue(body(call(statistician, get("/api/v1/evaluations/engine"))).contains("\"available\":true"));

        String run = """
                {"productId":"%s","testMethodId":"%s","conditionCode":"40C75RH","studyIds":["%s"],"mode":"Q1E",
                 "storage":"ROOM_TEMPERATURE","acceleratedSignificantChange":false,"longTermLittleChange":false,
                 "statisticalAnalysis":true}""".formatted(product, assay, study);
        assertEquals(403, send(analyst, post("/api/v1/evaluations"), run).getResponse().getStatus());
        engine.status = 200;
        engine.answer = "{\"proposedShelfLife\":24,\"estimate\":{\"time\":31.25}}";
        String completed = body(send(statistician, post("/api/v1/evaluations"), run));
        assertTrue(completed.contains("\"status\":\"COMPLETED\"") && completed.contains("\"algorithm\":\"q1e.shelf-life\"")
                && completed.contains("\"proposedShelfLife\": 24") && completed.contains("\"canSign\":false"), completed);
        assertTrue(engine.lastBody.contains("\"batches\":[{\"id\":\"LOT-001\",\"points\":[{\"time\":0,\"value\":100}")
                && engine.lastBody.contains("\"timePoints\":[0,3,6]"), engine.lastBody);
        Matcher hash = Pattern.compile("\"inputHash\":\"([0-9a-f]{64})\"").matcher(completed);
        assertTrue(hash.find() && engine.lastBody.contains(hash.group(1)), "the engine got the stored input");
        String evaluation = first(ID, completed);

        engine.status = 422;
        engine.answer = "[{\"code\":\"INSUFFICIENT_DATA\",\"message\":\"at least 3 results\",\"field\":\"points\"}]";
        String failed = body(send(statistician, post("/api/v1/evaluations"), run.replace("\"Q1E\"", "\"ESTAR\"")));
        assertTrue(failed.contains("\"status\":\"FAILED\"") && failed.contains("INSUFFICIENT_DATA")
                && failed.contains("\"algorithm\":\"estar.single-regression\"") && failed.contains("\"parityMode\":true"),
                failed);
        engine.status = 200;

        String signPath = "/api/v1/evaluations/" + evaluation + "/sign";
        SecurityTestSupport.grantSigningReauth(statistician.session(), tenant, statistician.id(), "EVALUATION",
                UUID.fromString(evaluation), 0);
        assertEquals(403, send(statistician, post(signPath), "{\"expectedVersion\":0}").getResponse().getStatus(),
                "not who ran it");
        SecurityTestSupport.grantSigningReauth(approver.session(), tenant, approver.id(), "EVALUATION",
                UUID.fromString(evaluation), 0);
        String signed = body(send(approver, post(signPath), "{\"expectedVersion\":0,\"comment\":\"Reviewed\"}"));
        assertTrue(signed.contains("\"status\":\"SIGNED\"") && signed.contains("\"meaning\":\"APPROVED\""), signed);
        assertTrue(body(call(approver, get("/api/v1/evaluations"))).contains(evaluation));
        assertEquals("[]", body(call(managerS2, get("/api/v1/evaluations"))), "other site");

        SQLException immutable = assertThrows(SQLException.class, () -> ownerSql(
                "UPDATE app.evaluation SET output = '{}' WHERE id = '" + evaluation + "'"));
        assertTrue(immutable.getMessage().contains("ARQ-EVA-001"), immutable.getMessage());
        List<String> trail = auditTrail("EVALUATION", UUID.fromString(evaluation));
        assertTrue(trail.stream().anyMatch(a -> a.startsWith("EVALUATION_RUN"))
                && trail.stream().anyMatch(a -> a.startsWith("EVALUATION_SIGN")), trail.toString());
    }

    private static long version(String timepointResults) {
        Matcher m = Pattern.compile("\"timepointVersion\":(\\d+)").matcher(timepointResults);
        assertTrue(m.find(), timepointResults);
        return Long.parseLong(m.group(1));
    }

    /** Reviews or approves one result with a signature on the time point at its version. */
    private MvcResult sign(Actor who, String step, String timepoint, long tpVersion, String result, long version)
            throws Exception {
        SecurityTestSupport.grantSigningReauth(who.session(), tenant, who.id(), "STUDY_TIMEPOINT",
                UUID.fromString(timepoint), tpVersion);
        return send(who, post("/api/v1/study-timepoints/" + timepoint + "/" + step), "{\"expectedVersion\":" + tpVersion
                + ",\"results\":[{\"resultId\":\"" + result + "\",\"expectedVersion\":" + version + "}]}");
    }

    // ------------------------------------------------------------------ helpers

    private MvcResult terminate(Actor who, String studyId, long version, @Nullable String reason) throws Exception {
        SecurityTestSupport.grantSigningReauth(who.session(), tenant, who.id(), "STUDY", UUID.fromString(studyId),
                version);
        return send(who, post("/api/v1/studies/" + studyId + "/terminate"), "{\"expectedVersion\":" + version
                + (reason == null ? "" : ",\"reason\":\"" + reason + "\"") + "}");
    }


    /** The id of the time point with this label in the study's schedule. */
    private String timepoint(String study, String label) throws Exception {
        return first(ID, chunk(body(call(manager, get("/api/v1/studies/" + study + "/schedule"))),
                "\"label\":\"" + label + "\""));
    }

    private MvcResult pull(Actor who, LocalDate on, String timepoint, long version, @Nullable Integer units,
                           @Nullable String scanned, @Nullable String comment) throws Exception {
        String item = "{\"timepointId\":\"" + timepoint + "\",\"expectedVersion\":" + version
                + (units == null ? "" : ",\"units\":" + units)
                + (scanned == null ? "" : ",\"scannedLabel\":\"" + scanned + "\"") + "}";
        return send(who, post("/api/v1/pulls/record"), "{\"pulledOn\":\"" + on + "\",\"items\":[" + item + "]"
                + (comment == null ? "" : ",\"comment\":\"" + comment + "\"") + "}");
    }

    private MvcResult extra(Actor who, String timepoint, int units, @Nullable String comment) throws Exception {
        return send(who, post("/api/v1/study-timepoints/" + timepoint + "/extra-pull"), "{\"units\":" + units
                + (comment == null ? "" : ",\"comment\":\"" + comment + "\"") + "}");
    }

    private MvcResult reverse(Actor who, String entry, @Nullable String reason) throws Exception {
        return send(who, post("/api/v1/inventory-entries/" + entry + "/reverse"),
                reason == null ? "{}" : "{\"reason\":\"" + reason + "\"}");
    }

    private MvcResult destroy(String study, long version, int units, UUID witness) throws Exception {
        return send(manager, post("/api/v1/studies/" + study + "/destroy"), """
                {"expectedVersion":%d,"units":%d,"method":"Incineration","witnessUserId":"%s",
                 "comment":"Surplus units"}""".formatted(version, units, witness));
    }

    private MvcResult startTesting(Actor who, LocalDate on, String timepoint, long version) throws Exception {
        return send(who, post("/api/v1/testing/start"), "{\"startedOn\":\"" + on + "\",\"items\":[{\"timepointId\":\""
                + timepoint + "\",\"expectedVersion\":" + version + "}]}");
    }

    private MvcResult saveResult(Actor who, String result, long version, String replicates, LocalDate testDate)
            throws Exception {
        return send(who, put("/api/v1/test-results/" + result), "{\"expectedVersion\":" + version
                + ",\"replicates\":[" + replicates + "],\"testDate\":\"" + testDate + "\",\"reference\":\"NB-12/34\"}");
    }

    private static void assertError(MvcResult r, String code) throws Exception {
        assertEquals(400, r.getResponse().getStatus(), body(r));
        assertTrue(body(r).contains("\"" + code + "\""), code + " expected: " + body(r));
    }

    /** An approved accelerated protocol with units: 0, 3, 6 months with 3, 2, 2 units, 4 reserve, blisters. */
    private String protocolWithUnits() throws Exception {
        MvcResult created = send(manager, post("/api/v1/protocols"), """
                {"productId":"%s","protocolNumber":"PRT-INV","name":"With units","templateCode":"ACC_40_75_6M",
                 "specVersionId":"%s"}""".formatted(product, specVersion));
        assertEquals(201, created.getResponse().getStatus(), body(created));
        String version = first(FIRST_VERSION_ID, body(created));
        ok(send(manager, put("/api/v1/protocol-versions/" + version), """
                {"expectedVersion":0,"data":{"studyType":"ACCELERATED","conditionCode":"40C75RH","reserveUnits":4,
                 "fillUnitCode":"BLISTER","timepoints":[{"value":0,"unit":"MONTH","unitsPlanned":3},
                 {"value":3,"unit":"MONTH","unitsPlanned":2},{"value":6,"unit":"MONTH","unitsPlanned":2}],
                 "tests":[{"testMethodId":"%s","at":[0,1,2]}]}}""".formatted(assay)));
        MvcResult submitted = send(manager, post("/api/v1/protocol-versions/" + version + "/submit"),
                "{\"expectedVersion\":1}");
        assertTrue(body(submitted).contains("\"status\":\"APPROVED\""), body(submitted));
        return version;
    }

    private String approvedStudy(String protocolVersion, String location) throws Exception {
        return approvedStudy(protocolVersion, location, LocalDate.now(ZoneId.of("America/New_York")).plusDays(7));
    }

    private String approvedStudy(String protocolVersion, String location, LocalDate start) throws Exception {
        String study = all(ID, body(send(manager, post("/api/v1/studies"), loginJson(start, protocolVersion, location,
                null, null)))).getFirst();
        ok(send(manager, post("/api/v1/studies/" + study + "/submit"), "{\"expectedVersion\":0}"));
        ok(approve(approver, study, 1));
        return study;
    }

    private static String change(long version, LocalDate date, @Nullable String reason) {
        return "{\"expectedVersion\":" + version + ",\"pullDate\":\"" + date + "\""
                + (reason == null ? "" : ",\"reason\":\"" + reason + "\"") + "}";
    }

    private static String settings(long version, String holidays) {
        return """
                {"expectedVersion":%d,"saturdayRule":"MOVE_AFTER","sundayRule":"MOVE_AFTER","holidayRule":"MOVE_AFTER",
                 "pullWindowDays":5,"holidays":%s,"reason":"New site calendar"}""".formatted(version, holidays);
    }

    /** The JSON object (between "},{") of a list that contains {@code marker}. */
    private static String chunk(String json, String marker) {
        for (String c : json.split("},\\{")) {
            if (c.contains(marker)) {
                return c;
            }
        }
        throw new AssertionError("nothing with " + marker + " in " + json);
    }


    private String loginJson(LocalDate start, String protocol1, String location1, @Nullable String protocol2,
                                    @Nullable String location2) {
        String second = protocol2 == null ? "" : ",{\"protocolVersionId\":\"%s\",\"storageLocationCode\":\"%s\"}"
                .formatted(protocol2, location2);
        return """
                {"productId":"%s","specVersionId":"%s","lotNumber":"LOT-001","manufactureDate":"%s",
                 "onStabilityDate":"%s","reasonCode":"REGISTRATION","studyLengthCode":"36M",
                 "conditions":[{"protocolVersionId":"%s","storageLocationCode":"%s"}%s]}"""
                .formatted(product, specVersion, start.minusDays(30), start, protocol1, location1, second);
    }

    private String approvedProtocol(String number, String template) throws Exception {
        MvcResult created = send(manager, post("/api/v1/protocols"), """
                {"productId":"%s","protocolNumber":"%s","name":"%s","templateCode":"%s","specVersionId":"%s"}"""
                .formatted(product, number, number, template, specVersion));
        assertEquals(201, created.getResponse().getStatus(), body(created));
        String version = first(FIRST_VERSION_ID, body(created));
        MvcResult submitted = send(manager, post("/api/v1/protocol-versions/" + version + "/submit"),
                "{\"expectedVersion\":0}");
        assertTrue(body(submitted).contains("\"status\":\"APPROVED\""), body(submitted));
        return version;
    }

    private MvcResult approve(Actor who, String studyId, long version) throws Exception {
        SecurityTestSupport.grantSigningReauth(who.session(), tenant, who.id(), "STUDY", UUID.fromString(studyId),
                version);
        return send(who, post("/api/v1/studies/" + studyId + "/approve"), "{\"expectedVersion\":" + version + "}");
    }

    private static String created(MvcResult r) throws Exception {
        assertEquals(201, r.getResponse().getStatus(), body(r));
        return first(ID, body(r));
    }

    private static void ok(MvcResult r) throws Exception {
        assertEquals(200, r.getResponse().getStatus(), body(r));
    }

    private static List<String> all(Pattern p, String s) {
        List<String> out = new ArrayList<>();
        Matcher m = p.matcher(s);
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    private static int count(String s, String what) {
        return s.split(Pattern.quote(what), -1).length - 1;
    }

    private void ownerSql(String sql) throws SQLException {
        try (Connection c = tenantOwnerConnection(); PreparedStatement s = c.prepareStatement(sql)) {
            s.executeUpdate();
            c.commit();
        }
    }

    private MvcResult send(Actor who, MockHttpServletRequestBuilder request, String json) throws Exception {
        return mvc.perform(request.contentType(MediaType.APPLICATION_JSON).content(json)
                .cookie(who.xsrf()).header("X-XSRF-TOKEN", who.xsrf().getValue())
                .with(authentication(who.auth())).session(who.session())).andReturn();
    }

    private MvcResult call(Actor who, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(authentication(who.auth())).session(who.session())).andReturn();
    }

    private Actor actor(String username, String name, List<UserInvitationService.RoleAssignment> roles)
            throws Exception {
        String subject = "sub-" + UUID.randomUUID();
        TransactionTemplate tx = new TransactionTemplate(txManager);
        UUID id = TenantContextHolder.callAs(TenantContext.system(tenant), () -> tx.execute(_ -> {
            audit.open("it.invite");
            UUID uid = invitations.invite(AuditActor.system("it"), new UserInvitationService.Invitation(
                    username, username + "@stu.test", name, roles));
            users.linkInvitation(users.findById(uid).orElseThrow(), SecurityTestSupport.ISSUER, subject);
            return uid;
        }));
        OAuth2AuthenticationToken auth = SecurityTestSupport.authentication(tenant, "stu", id, subject, username,
                name);
        MockHttpSession session = SecurityTestSupport.activeSession();
        Cookie xsrf = mvc.perform(get("/api/v1/me").with(authentication(auth)).session(session))
                .andReturn().getResponse().getCookie("XSRF-TOKEN");
        assertNotNull(xsrf, "CSRF cookie");
        return new Actor(id, auth, session, xsrf);
    }

    private static UserInvitationService.RoleAssignment role(String code, @Nullable String site) {
        return new UserInvitationService.RoleAssignment(code, site);
    }

    private UUID siteId(String code) throws SQLException {
        try (Connection c = tenantOwnerConnection();
             PreparedStatement q = c.prepareStatement("SELECT id FROM app.site WHERE code = ?")) {
            q.setString(1, code);
            try (ResultSet rs = q.executeQuery()) {
                rs.next();
                UUID id = rs.getObject(1, UUID.class);
                c.commit();
                return id;
            }
        }
    }

    private void addSite(String code, String name) throws SQLException {
        try (Connection c = tenantOwnerConnection();
             PreparedStatement i = c.prepareStatement(
                     "INSERT INTO app.site (tenant_id, id, code, name) VALUES (app.current_tenant(), ?, ?, ?)")) {
            i.setObject(1, UUID.randomUUID());
            i.setString(2, code);
            i.setString(3, name);
            i.executeUpdate();
            c.commit();
        }
    }

    /** Audit events (action + changes JSON) of one record, in order. */
    private List<String> auditTrail(String recordType, UUID recordId) throws SQLException {
        try (Connection c = tenantOwnerConnection();
             PreparedStatement q = c.prepareStatement("SELECT action || ' ' || changes::text FROM audit.audit_event"
                     + " WHERE record_type = ? AND record_id = ? ORDER BY seq")) {
            q.setString(1, recordType);
            q.setObject(2, recordId);
            List<String> out = new ArrayList<>();
            try (ResultSet rs = q.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
            c.commit();
            return out;
        }
    }

    private Connection tenantOwnerConnection() throws SQLException {
        Connection c = ownerConnection();
        c.setAutoCommit(false);
        try (PreparedStatement t = c.prepareStatement(
                "SELECT set_config('app.tenant_id', ?, true), set_config('app.audit_ctx', 'it|setup', true)")) {
            t.setString(1, tenant.toString());
            t.execute();
        }
        return c;
    }

    private static String body(MvcResult r) throws Exception {
        return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private static String first(Pattern p, String s) {
        Matcher m = p.matcher(s);
        assertTrue(m.find(), "no " + p + " in " + s);
        return m.group(1);
    }
}
