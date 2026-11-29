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
import com.arrheniq.kernel.security.SiteScope;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The scheduling settings screen (URS-SCH-002, URS-TEN-003): per site, the Saturday, Sunday and holiday rules, the
 * pull window and the holiday calendar. Needs {@code config.manage} at the site. A change is stored as the site's own
 * setting, is audited, and applies to schedules generated afterwards; existing schedules keep their dates.
 */
@Service
public class SchedulingSettingsService {

    static final int MAX_HOLIDAYS = 500;

    /** What the screen sends. */
    public record Input(@Nullable Long expectedVersion, @Nullable String saturdayRule, @Nullable String sundayRule,
                        @Nullable String holidayRule, @Nullable Integer pullWindowDays,
                        @Nullable List<String> holidays, @Nullable String reason) { }

    private record SiteRow(UUID id, String code, String name, String timeZone, long version) { }

    private final JdbcClient jdbc;
    private final SchedulingSettings settings;
    private final AuditService audit;
    private final Access access;

    SchedulingSettingsService(JdbcClient jdbc, SchedulingSettings settings, AuditService audit, Access access) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.audit = audit;
        this.access = access;
    }

    @RequirePermission("config.manage")
    @Transactional(readOnly = true)
    public List<SiteScheduling> list() {
        SiteScope scope = CurrentUserHolder.require().grants().scopeOf("config.manage");
        return sites().stream()
                .filter(s -> scope.allSites() || scope.siteIds().contains(s.id()))
                .map(this::view)
                .toList();
    }

    @RequirePermission("config.manage")
    @Transactional
    public SiteScheduling update(UUID siteId, Input in) {
        access.requireAt("config.manage", siteId);
        SiteRow site = sites().stream().filter(s -> s.id().equals(siteId)).findFirst()
                .orElseThrow(() -> ApiException.notFound("Site"));
        if (in.expectedVersion() == null || in.expectedVersion() != site.version()) {
            throw ApiException.versionConflict();
        }
        List<FieldError> errors = new ArrayList<>();
        DateRule saturday = rule(errors, "saturdayRule", in.saturdayRule());
        DateRule sunday = rule(errors, "sundayRule", in.sundayRule());
        DateRule holiday = rule(errors, "holidayRule", in.holidayRule());
        Integer window = in.pullWindowDays();
        if (window == null || window < 0 || window > 60) {
            errors.add(new FieldError("pullWindowDays", window == null ? "REQUIRED" : "OUT_OF_RANGE", "0..60 days"));
        }
        TreeSet<LocalDate> holidays = new TreeSet<>();
        List<String> given = in.holidays() == null ? List.of() : in.holidays();
        if (given.size() > MAX_HOLIDAYS) {
            errors.add(new FieldError("holidays", "OUT_OF_RANGE", "at most " + MAX_HOLIDAYS));
        }
        for (int i = 0; i < given.size() && i < MAX_HOLIDAYS; i++) {
            try {
                LocalDate d = LocalDate.parse(given.get(i).trim());
                if (d.getYear() < 1990 || d.getYear() > 2100) {
                    errors.add(new FieldError("holidays[" + i + "]", "OUT_OF_RANGE", "1990–2100"));
                } else if (!holidays.add(d)) {
                    errors.add(new FieldError("holidays[" + i + "]", "DUPLICATE", d + " is listed twice"));
                }
            } catch (DateTimeParseException | NullPointerException e) {
                errors.add(new FieldError("holidays[" + i + "]", "FORMAT", "a date, yyyy-mm-dd"));
            }
        }
        String reason = in.reason() == null || in.reason().isBlank() ? null : in.reason().trim();
        if (reason != null && reason.length() > 1000) {
            errors.add(new FieldError("reason", "TOO_LONG", "at most 1000 characters"));
        }
        if (!errors.isEmpty()) {
            throw ApiException.invalid(errors);
        }

        SiteScheduling before = view(site);
        List<FieldChange> changes = new ArrayList<>();
        Map<String, String> writes = new LinkedHashMap<>();     // setting key → JSON value
        changed(changes, writes, SchedulingSettings.SATURDAY, before.saturdayRule().name(),
                Objects.requireNonNull(saturday).name(), true);
        changed(changes, writes, SchedulingSettings.SUNDAY, before.sundayRule().name(),
                Objects.requireNonNull(sunday).name(), true);
        changed(changes, writes, SchedulingSettings.HOLIDAY, before.holidayRule().name(),
                Objects.requireNonNull(holiday).name(), true);
        changed(changes, writes, SchedulingSettings.WINDOW, String.valueOf(before.pullWindowDays()),
                String.valueOf(window), false);
        String oldCalendar = before.holidays().stream().map(LocalDate::toString).collect(Collectors.joining(" "));
        String newCalendar = holidays.stream().map(LocalDate::toString).collect(Collectors.joining(" "));
        if (!oldCalendar.equals(newCalendar)) {
            changes.add(new FieldChange("holidayCalendar", oldCalendar, newCalendar));
        }
        if (changes.isEmpty()) {
            return before;
        }
        // the audit context comes first: GxP tables refuse writes without it (require_audit_context)
        audit.open("scheduling.settings");
        CurrentUser me = CurrentUserHolder.require();
        audit.record(new AuditActor(me.userId(), me.displayName(), AuditActor.Type.USER),
                new AuditEventDraft("UPDATE", "SITE", site.id(), site.version() + 1, site.code(), site.id(), changes,
                        null, reason, null));
        writes.forEach((key, json) -> write(site.id(), key, json));
        String json = holidays.stream().map(d -> "\"" + d + "\"").collect(Collectors.joining(",", "[", "]"));
        int n = jdbc.sql("""
                UPDATE app.site SET holiday_calendar = CAST(? AS jsonb), version = version + 1,
                       updated_at = clock_timestamp(), updated_by = ?
                 WHERE id = ? AND version = ?
                """)
            .params(json, me.userId(), site.id(), site.version())
            .update();
        if (n != 1) {
            throw ApiException.versionConflict();
        }
        return view(sites().stream().filter(s -> s.id().equals(siteId)).findFirst().orElseThrow());
    }

    /** Notes a setting whose new value differs from the effective one; it becomes the site's own value. */
    private static void changed(List<FieldChange> changes, Map<String, String> writes, String key, String before,
                                String after, boolean text) {
        if (!before.equals(after)) {
            changes.add(new FieldChange(key, before, after));
            writes.put(key, text ? "\"" + after + "\"" : after);
        }
    }

    /** Writes the site's own value for a setting (updates its row, or adds one). */
    private void write(UUID siteId, String key, String json) {
        UUID me = CurrentUserHolder.require().userId();
        int n = jdbc.sql("""
                UPDATE app.tenant_setting SET value = CAST(? AS jsonb), version = version + 1,
                       updated_at = clock_timestamp(), updated_by = ?
                 WHERE setting_key = ? AND site_id = ? AND deleted_at IS NULL
                """)
            .params(json, me, key, siteId).update();
        if (n == 0) {
            jdbc.sql("""
                    INSERT INTO app.tenant_setting (tenant_id, id, created_by, setting_key, site_id, value)
                    VALUES (app.current_tenant(), ?, ?, ?, ?, CAST(? AS jsonb))
                    """)
                .params(UUID.randomUUID(), me, key, siteId, json).update();
        }
    }

    private SiteScheduling view(SiteRow s) {
        SchedulingRules rules = settings.forSite(s.id());
        return new SiteScheduling(s.id(), s.code(), s.name(), s.timeZone(), s.version(), rules.saturday(),
                rules.sunday(), rules.holiday(), settings.windowDays(s.id()), List.copyOf(rules.holidays()),
                settings.siteOverrides(s.id()));
    }

    private List<SiteRow> sites() {
        return jdbc.sql("SELECT id, code, name, time_zone, version FROM app.site WHERE deleted_at IS NULL ORDER BY code")
                .query((rs, _) -> new SiteRow(rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getString("name"), rs.getString("time_zone"), rs.getLong("version")))
                .list();
    }

    private static @Nullable DateRule rule(List<FieldError> errors, String field, @Nullable String value) {
        if (value == null) {
            errors.add(new FieldError(field, "REQUIRED", null));
            return null;
        }
        try {
            return DateRule.parse(value);
        } catch (IllegalArgumentException e) {
            errors.add(new FieldError(field, "INVALID_VALUE", "LEAVE, MOVE_BEFORE or MOVE_AFTER"));
            return null;
        }
    }
}
