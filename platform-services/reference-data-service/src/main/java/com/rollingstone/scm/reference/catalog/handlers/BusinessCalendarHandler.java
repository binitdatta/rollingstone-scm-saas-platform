package com.rollingstone.scm.reference.catalog.handlers;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import com.rollingstone.scm.reference.catalog.CodedHandler;
import com.rollingstone.scm.reference.catalog.FieldSpec;
import com.rollingstone.scm.reference.catalog.Lookups;
import com.rollingstone.scm.reference.catalog.RefType;
import com.rollingstone.scm.reference.catalog.Requests;
import com.rollingstone.scm.reference.common.error.ApiException;
import com.rollingstone.scm.reference.model.BusinessCalendar;
import com.rollingstone.scm.reference.model.CalendarWeekday;
import com.rollingstone.scm.reference.model.GovernedEntity;

/** Business calendars. A new calendar gets a Monday-Friday working week; holidays are added as exceptions. */
@Component
public class BusinessCalendarHandler extends CodedHandler<BusinessCalendar, Requests.BusinessCalendarRequest> {

    private final BusinessCalendar.Repository repository;
    private final CalendarWeekday.Repository weekdays;

    public BusinessCalendarHandler(Lookups lookups, BusinessCalendar.Repository repository, CalendarWeekday.Repository weekdays) {
        super(lookups);
        this.repository = repository;
        this.weekdays = weekdays;
    }

    @Override
    public RefType type() {
        return RefType.BUSINESS_CALENDAR;
    }

    @Override
    public Class<Requests.BusinessCalendarRequest> requestType() {
        return Requests.BusinessCalendarRequest.class;
    }

    @Override
    public BusinessCalendar.Repository repository() {
        return repository;
    }

    @Override
    protected BusinessCalendar newEntity(String tenantId, String code) {
        return new BusinessCalendar(tenantId, code);
    }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(FieldSpec.of("timeZone", "Time zone", "TIMEZONE", true, "IANA zone, e.g. America/Chicago"));
    }

    @Override
    protected void applyFields(BusinessCalendar e, Requests.BusinessCalendarRequest r) {
        try {
            ZoneId.of(r.timeZone());
        } catch (DateTimeException ex) {
            throw new ApiException.BusinessRule("INVALID_TIME_ZONE", "'" + r.timeZone() + "' is not an IANA time zone such as Europe/Berlin");
        }
        e.update(r.timeZone());
    }

    @Override
    protected void describe(BusinessCalendar e, Map<String, Object> v) {
        v.put("timeZone", e.getTimeZone());
    }

    @Override
    public void afterCreate(BusinessCalendar e, String who, Instant now) {
        for (int day = 1; day <= 7; day++) {
            CalendarWeekday w = new CalendarWeekday(e.getTenantId(), e.getId(), day, day <= 5);
            w.initialize(GovernedEntity.Lifecycle.ACTIVE, who, now);
            weekdays.save(w);
        }
    }
}
