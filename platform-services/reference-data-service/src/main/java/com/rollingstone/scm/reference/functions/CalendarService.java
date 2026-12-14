package com.rollingstone.scm.reference.functions;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.reference.catalog.HandlerRegistry;
import com.rollingstone.scm.reference.catalog.RefType;
import com.rollingstone.scm.reference.catalog.ReferenceHandler;
import com.rollingstone.scm.reference.change.BusinessAudit;
import com.rollingstone.scm.reference.change.ChangeRecorder;
import com.rollingstone.scm.reference.common.error.ApiException;
import com.rollingstone.scm.reference.common.security.CurrentActor;
import com.rollingstone.scm.reference.common.web.ETags;
import com.rollingstone.scm.reference.model.BusinessCalendar;
import com.rollingstone.scm.reference.model.CalendarException;
import com.rollingstone.scm.reference.model.CalendarWeekday;
import com.rollingstone.scm.reference.model.GovernedEntity;
import com.rollingstone.scm.reference.tenant.TenantContext;

/**
 * Working-day arithmetic for planning: "ship in 3 working days", "is 24 Dec a working day at the Chicago DC?".
 * A day is a working day when an ACTIVE exception says so, otherwise when its weekday is a working day.
 * Holidays are maintained as exceptions; removing one archives it (history is never deleted).
 */
@Service
public class CalendarService {

    static final int MAX_RANGE_DAYS = 366;
    static final int MAX_OFFSET_DAYS = 3650;

    public record Day(LocalDate date, DayOfWeek dayOfWeek, boolean working, String reason) {
    }

    public record WorkingDays(String calendar, LocalDate from, LocalDate to, int workingDays, int calendarDays, List<Day> days) {
    }

    public record Shift(String calendar, LocalDate start, int workingDays, LocalDate result, List<Day> skipped) {
    }

    public record Schedule(Map<String, Object> calendar, List<Map<String, Object>> weekdays, List<Map<String, Object>> exceptions) {
    }

    /** The rules of one calendar, loaded once for a computation. */
    record Rules(boolean[] working, Map<LocalDate, CalendarException> exceptions) {
        Day day(LocalDate d) {
            CalendarException ex = exceptions.get(d);
            if (ex != null) {
                return new Day(d, d.getDayOfWeek(), ex.isWorkingDay(), ex.getReason());
            }
            boolean w = working[d.getDayOfWeek().getValue()];
            return new Day(d, d.getDayOfWeek(), w, w ? null : "weekend");
        }

        boolean anyWorkingWeekday() {
            for (int i = 1; i <= 7; i++) {
                if (working[i]) {
                    return true;
                }
            }
            return false;
        }
    }

    private final TenantContext tenants;
    private final BusinessCalendar.Repository calendars;
    private final CalendarWeekday.Repository weekdays;
    private final CalendarException.Repository exceptions;
    private final HandlerRegistry handlers;
    private final ChangeRecorder recorder;
    private final CurrentActor currentActor;
    private final Clock clock;

    public CalendarService(TenantContext tenants, BusinessCalendar.Repository calendars, CalendarWeekday.Repository weekdays,
                           CalendarException.Repository exceptions, HandlerRegistry handlers, ChangeRecorder recorder,
                           CurrentActor currentActor, Clock clock) {
        this.tenants = tenants;
        this.calendars = calendars;
        this.weekdays = weekdays;
        this.exceptions = exceptions;
        this.handlers = handlers;
        this.recorder = recorder;
        this.currentActor = currentActor;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ computations

    @Transactional(readOnly = true)
    public WorkingDays workingDays(String tenant, String code, LocalDate from, LocalDate to) {
        TenantContext.Scope scope = tenants.read(tenant);
        if (from == null || to == null || to.isBefore(from)) {
            throw new ApiException.BadRequest("INVALID_RANGE", "from and to are required and from must not be after to");
        }
        if (ChronoUnit.DAYS.between(from, to) >= MAX_RANGE_DAYS) {
            throw new ApiException.BadRequest("RANGE_TOO_LARGE", "At most " + MAX_RANGE_DAYS + " days per request");
        }
        BusinessCalendar cal = activeCalendar(scope.tenantId(), code);
        Rules rules = rules(cal, from, to);
        List<Day> days = new ArrayList<>();
        int working = 0;
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            Day day = rules.day(d);
            days.add(day);
            if (day.working()) {
                working++;
            }
        }
        return new WorkingDays(cal.getCode(), from, to, working, days.size(), days);
    }

    /**
     * The date {@code days} working days after (or, if negative, before) {@code date}; the start date itself does not
     * count. With 0 the result is {@code date} if it is a working day, else the next working day.
     */
    @Transactional(readOnly = true)
    public Shift addWorkingDays(String tenant, String code, LocalDate date, int days) {
        TenantContext.Scope scope = tenants.read(tenant);
        if (date == null) {
            throw new ApiException.BadRequest("DATE_REQUIRED", "date is required");
        }
        if (Math.abs(days) > MAX_OFFSET_DAYS) {
            throw new ApiException.BadRequest("OFFSET_TOO_LARGE", "days must be between -" + MAX_OFFSET_DAYS + " and " + MAX_OFFSET_DAYS);
        }
        BusinessCalendar cal = activeCalendar(scope.tenantId(), code);
        int span = Math.abs(days) * 3 + 30;
        Rules rules = rules(cal, date.minusDays(days < 0 ? span : 0), date.plusDays(days >= 0 ? span : 0));
        if (!rules.anyWorkingWeekday()) {
            throw new ApiException.BusinessRule("NO_WORKING_DAYS", "Calendar " + cal.getCode() + " has no working weekdays");
        }
        List<Day> skipped = new ArrayList<>();
        LocalDate d = date;
        if (days == 0) {
            while (!rules.day(d).working()) {
                skipped.add(rules.day(d));
                d = d.plusDays(1);
            }
            return new Shift(cal.getCode(), date, 0, d, skipped);
        }
        int step = days > 0 ? 1 : -1;
        int remaining = Math.abs(days);
        while (remaining > 0) {
            d = d.plusDays(step);
            Day day = rules.day(d);
            if (day.working()) {
                remaining--;
            } else {
                skipped.add(day);
            }
        }
        return new Shift(cal.getCode(), date, days, d, skipped);
    }

    /** Next working day on or after {@code date} (used by payment term schedules). */
    @Transactional(readOnly = true)
    public LocalDate onOrAfter(String tenantId, String code, LocalDate date) {
        BusinessCalendar cal = activeCalendar(tenantId, code);
        Rules rules = rules(cal, date, date.plusDays(60));
        if (!rules.anyWorkingWeekday()) {
            return date;
        }
        LocalDate d = date;
        while (!rules.day(d).working()) {
            d = d.plusDays(1);
        }
        return d;
    }

    @Transactional(readOnly = true)
    public Schedule schedule(String tenant, String code) {
        TenantContext.Scope scope = tenants.read(tenant);
        BusinessCalendar cal = calendar(scope.tenantId(), code);
        return schedule(cal);
    }

    // ------------------------------------------------------------------ maintenance (steward)

    /** Sets which weekdays are working days. Body: {"1": true, ..., "7": false} (ISO: 1 = Monday). */
    @Transactional
    public Schedule setWeekdays(String tenant, String code, Long expectedVersion, Map<Integer, Boolean> pattern) {
        TenantContext.Scope scope = tenants.write(tenant);
        BusinessCalendar cal = editable(scope.tenantId(), code);
        ETags.check("BusinessCalendar", ETags.requireVersionValue(expectedVersion), cal.version());
        if (pattern == null || pattern.isEmpty() || pattern.keySet().stream().anyMatch(k -> k == null || k < 1 || k > 7)
                || pattern.values().stream().anyMatch(v -> v == null)) {
            throw new ApiException.BadRequest("INVALID_WEEKDAYS", "Give weekday numbers 1 (Monday) to 7 (Sunday) with true or false");
        }
        Map<Integer, CalendarWeekday> current = new HashMap<>();
        weekdays.findByTenantIdAndCalendarIdOrderByWeekday(scope.tenantId(), cal.getId()).forEach(w -> current.put(w.getWeekday(), w));
        Map<String, Object> changes = new LinkedHashMap<>();
        String who = currentActor.get().auditName();
        for (Map.Entry<Integer, Boolean> e : pattern.entrySet()) {
            CalendarWeekday w = current.get(e.getKey());
            String day = DayOfWeek.of(e.getKey()).name();
            if (w == null) {
                w = new CalendarWeekday(scope.tenantId(), cal.getId(), e.getKey(), e.getValue());
                w.initialize(GovernedEntity.Lifecycle.ACTIVE, who, clock.instant());
                weekdays.save(w);
                current.put(e.getKey(), w);
                changes.put("weekday." + day, change(null, e.getValue() ? "working" : "closed"));
            } else if (w.isWorkingDay() != e.getValue()) {
                changes.put("weekday." + day, change(w.isWorkingDay() ? "working" : "closed", e.getValue() ? "working" : "closed"));
                w.setWorkingDay(e.getValue());
                w.touch(who, clock.instant());
            }
        }
        if (current.values().stream().noneMatch(CalendarWeekday::isWorkingDay)) {
            throw new ApiException.BusinessRule("NO_WORKING_DAYS", "A calendar needs at least one working weekday");
        }
        if (!changes.isEmpty()) {
            touchAndRecord(cal, changes);
        }
        return schedule(cal);
    }

    /** Adds a holiday (workingDay=false) or an extra working day (true) on a date. */
    @Transactional
    public Schedule addException(String tenant, String code, Long expectedVersion, LocalDate date, boolean workingDay, String reason) {
        TenantContext.Scope scope = tenants.write(tenant);
        BusinessCalendar cal = editable(scope.tenantId(), code);
        if (expectedVersion != null) {
            ETags.check("BusinessCalendar", expectedVersion, cal.version());
        }
        if (date == null || reason == null || reason.isBlank() || reason.length() > 255) {
            throw new ApiException.BadRequest("INVALID_EXCEPTION", "date and a reason (at most 255 characters) are required");
        }
        String who = currentActor.get().auditName();
        CalendarException ex = exceptions.findByTenantIdAndCalendarIdAndExceptionDate(scope.tenantId(), cal.getId(), date).orElse(null);
        if (ex != null && ex.isActive()) {
            throw new ApiException.Conflict("EXCEPTION_EXISTS", date + " already has an exception (" + ex.getReason() + "); remove it first");
        }
        if (ex == null) {
            ex = new CalendarException(scope.tenantId(), cal.getId(), date, workingDay, reason.trim());
            ex.initialize(GovernedEntity.Lifecycle.ACTIVE, who, clock.instant());
        } else {
            ex.update(workingDay, reason.trim());
            ex.changeStatus(GovernedEntity.Lifecycle.ACTIVE, clock.instant());
            ex.touch(who, clock.instant());
        }
        exceptions.save(ex);
        touchAndRecord(cal, Map.of("exception." + date, change(null, (workingDay ? "working: " : "closed: ") + reason.trim())));
        return schedule(cal);
    }

    @Transactional
    public Schedule removeException(String tenant, String code, Long expectedVersion, LocalDate date) {
        TenantContext.Scope scope = tenants.write(tenant);
        BusinessCalendar cal = editable(scope.tenantId(), code);
        if (expectedVersion != null) {
            ETags.check("BusinessCalendar", expectedVersion, cal.version());
        }
        CalendarException ex = exceptions.findByTenantIdAndCalendarIdAndExceptionDate(scope.tenantId(), cal.getId(), date)
                .filter(GovernedEntity::isActive)
                .orElseThrow(() -> new ApiException.NotFound("Calendar exception", cal.getCode() + "/" + date));
        ex.changeStatus(GovernedEntity.Lifecycle.ARCHIVED, clock.instant());
        ex.touch(currentActor.get().auditName(), clock.instant());
        touchAndRecord(cal, Map.of("exception." + date, change((ex.isWorkingDay() ? "working: " : "closed: ") + ex.getReason(), null)));
        return schedule(cal);
    }

    // ------------------------------------------------------------------ helpers

    private void touchAndRecord(BusinessCalendar cal, Map<String, Object> changes) {
        cal.touch(currentActor.get().auditName(), clock.instant());
        calendars.saveAndFlush(cal);
        ReferenceHandler<GovernedEntity, Object> h = handlers.get(RefType.BUSINESS_CALENDAR);
        recorder.record(RefType.BUSINESS_CALENDAR, cal, cal.getCode(), BusinessAudit.Operation.UPDATE, "Updated", changes, null, h.view(cal));
    }

    private Schedule schedule(BusinessCalendar cal) {
        ReferenceHandler<GovernedEntity, Object> h = handlers.get(RefType.BUSINESS_CALENDAR);
        List<Map<String, Object>> week = weekdays.findByTenantIdAndCalendarIdOrderByWeekday(cal.getTenantId(), cal.getId()).stream()
                .map(w -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("weekday", w.getWeekday());
                    m.put("name", DayOfWeek.of(w.getWeekday()).name());
                    m.put("workingDay", w.isWorkingDay());
                    return m;
                }).toList();
        List<Map<String, Object>> holidays = exceptions.findByTenantIdAndCalendarIdAndLifecycleStatusOrderByExceptionDate(cal.getTenantId(),
                cal.getId(), GovernedEntity.Lifecycle.ACTIVE).stream().map(x -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("date", x.getExceptionDate());
                    m.put("dayOfWeek", x.getExceptionDate().getDayOfWeek().name());
                    m.put("workingDay", x.isWorkingDay());
                    m.put("reason", x.getReason());
                    return m;
                }).toList();
        return new Schedule(h.view(cal), week, holidays);
    }

    Rules rules(BusinessCalendar cal, LocalDate from, LocalDate to) {
        boolean[] working = new boolean[8];
        weekdays.findByTenantIdAndCalendarIdOrderByWeekday(cal.getTenantId(), cal.getId())
                .forEach(w -> working[w.getWeekday()] = w.isWorkingDay());
        Map<LocalDate, CalendarException> ex = new HashMap<>();
        exceptions.findByTenantIdAndCalendarIdAndExceptionDateBetweenOrderByExceptionDate(cal.getTenantId(), cal.getId(), from, to)
                .stream().filter(GovernedEntity::isActive).forEach(x -> ex.put(x.getExceptionDate(), x));
        return new Rules(working, ex);
    }

    private BusinessCalendar calendar(String tenantId, String code) {
        if (code == null) {
            throw new ApiException.NotFound("BusinessCalendar", "null");
        }
        return calendars.findByTenantIdAndCode(tenantId, code.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("BusinessCalendar", code));
    }

    private BusinessCalendar activeCalendar(String tenantId, String code) {
        BusinessCalendar cal = calendar(tenantId, code);
        if (!cal.isActive()) {
            throw new ApiException.BusinessRule("REFERENCE_NOT_ACTIVE", "Calendar " + cal.getCode() + " is " + cal.getLifecycleStatus());
        }
        return cal;
    }

    private BusinessCalendar editable(String tenantId, String code) {
        BusinessCalendar cal = calendar(tenantId, code);
        if (cal.getLifecycleStatus() == GovernedEntity.Lifecycle.ARCHIVED) {
            throw new ApiException.Conflict("RECORD_ARCHIVED", "Calendar " + cal.getCode() + " is archived and read-only");
        }
        return cal;
    }

    private static Map<String, Object> change(Object from, Object to) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("from", from);
        m.put("to", to);
        return m;
    }
}
