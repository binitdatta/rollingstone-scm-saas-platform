package com.rollingstone.scm.enterprise.catalog.handlers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.enterprise.catalog.CodedHandler;
import com.rollingstone.scm.enterprise.catalog.DetailHandler;
import com.rollingstone.scm.enterprise.catalog.FieldSpec;
import com.rollingstone.scm.enterprise.catalog.Lookups;
import com.rollingstone.scm.enterprise.catalog.MasterType;
import com.rollingstone.scm.enterprise.catalog.Requests;
import com.rollingstone.scm.enterprise.common.error.ApiException;
import com.rollingstone.scm.enterprise.model.*;
import com.rollingstone.scm.enterprise.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.enterprise.reference.ReferenceDataClient;
import com.rollingstone.scm.enterprise.reference.ReferenceDataClient.Ref;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.format.TextStyle;
import java.util.Locale;

import com.rollingstone.scm.enterprise.functions.OpeningWindow;

/**
 * One opening window on one weekday (1 = Monday .. 7 = Sunday) in the facility's local time. Windows past midnight
 * set nextDay. Windows of a facility may not overlap (DRAFT and ACTIVE ones are compared, across midnight and the
 * Sunday-to-Monday wrap): two shifts are two windows that touch, 06:00-14:00 and 14:00-22:00.
 */
@Component
public class FacilityOperatingHoursHandler extends DetailHandler<FacilityOperatingHours, Requests.FacilityOperatingHoursRequest> {

    private final FacilityOperatingHours.Repository repository;
    private final Facility.Repository facilities;

    public FacilityOperatingHoursHandler(Lookups lookups, FacilityOperatingHours.Repository repository, Facility.Repository facilities) {
        super(lookups);
        this.repository = repository;
        this.facilities = facilities;
    }

    @Override public MasterType type() { return MasterType.FACILITY_OPERATING_HOURS; }
    @Override public Class<Requests.FacilityOperatingHoursRequest> requestType() { return Requests.FacilityOperatingHoursRequest.class; }
    @Override public FacilityOperatingHours.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("facilityCode", "Facility", MasterType.FACILITY, null).fixed(),
                FieldSpec.number("weekday", "Weekday", true, "1 = Monday ... 7 = Sunday (ISO-8601)").fixed(),
                FieldSpec.text("opensAt", "Opens at", true, "HH:mm, facility local time").fixed(),
                FieldSpec.text("closesAt", "Closes at", true, "HH:mm"),
                FieldSpec.bool("nextDay", "Closes the next day", "Tick for a window past midnight, e.g. 22:00 - 06:00"));
    }

    @Override
    public FacilityOperatingHours create(String tenantId, Requests.FacilityOperatingHoursRequest r) {
        FacilityOperatingHours h = new FacilityOperatingHours(tenantId);
        apply(h, r);
        return h;
    }

    @Override
    public void apply(FacilityOperatingHours h, Requests.FacilityOperatingHoursRequest r) {
        Facility f = lookups.require(facilities, h.getTenantId(), r.facilityCode(), MasterType.FACILITY, "facilityCode");
        OpeningWindow w = new OpeningWindow(r.weekday(), LocalTime.parse(r.opensAt()), LocalTime.parse(r.closesAt()), Boolean.TRUE.equals(r.nextDay()));
        String problem = w.problem();
        if (problem != null) {
            throw new ApiException.BusinessRule("INVALID_HOURS", problem);
        }
        for (FacilityOperatingHours other : repository.findByTenantIdAndFacilityId(h.getTenantId(), f.getId())) {
            if (other.getId().equals(h.getId())) {
                continue;
            }
            if (other.getWeekday().equals(w.weekday()) && other.getOpensAt().equals(w.opens())) {
                throw new ApiException.Conflict("HOURS_EXIST", "Facility " + f.getCode() + " already has a window opening "
                        + day(w.weekday()) + " " + w.opens() + " (#" + other.getId() + ", " + other.getLifecycleStatus() + ")");
            }
            if ((other.getLifecycleStatus() == Lifecycle.ACTIVE || other.getLifecycleStatus() == Lifecycle.DRAFT) && window(other).overlaps(w)) {
                throw new ApiException.Conflict("HOURS_OVERLAP", day(w.weekday()) + " " + w.opens() + "-" + w.closes() + " overlaps window #"
                        + other.getId() + " (" + label(other) + ")");
            }
        }
        h.update(f.getId(), w.weekday(), w.opens(), w.closes(), w.nextDay());
    }

    public static OpeningWindow window(FacilityOperatingHours h) {
        return new OpeningWindow(h.getWeekday(), h.getOpensAt(), h.getClosesAt(), Boolean.TRUE.equals(h.getNextDay()));
    }

    static String day(int weekday) {
        return DayOfWeek.of(weekday).getDisplayName(TextStyle.FULL, Locale.ENGLISH);
    }

    static String label(FacilityOperatingHours h) {
        return day(h.getWeekday()) + " " + h.getOpensAt() + "-" + h.getClosesAt() + (Boolean.TRUE.equals(h.getNextDay()) ? " (+1 day)" : "");
    }

    @Override
    protected void describe(FacilityOperatingHours h, Map<String, Object> v) {
        v.put("facilityCode", lookups.code(facilities, h.getFacilityId()));
        v.put("weekday", h.getWeekday());
        v.put("day", h.getWeekday() == null ? null : day(h.getWeekday()));
        v.put("opensAt", h.getOpensAt() == null ? null : h.getOpensAt().toString());
        v.put("closesAt", h.getClosesAt() == null ? null : h.getClosesAt().toString());
        v.put("nextDay", h.getNextDay());
    }

    @Override
    public List<GovernedEntity> parents(FacilityOperatingHours h) {
        return List.of(facilities.findById(h.getFacilityId()).orElseThrow());
    }

    @Override
    public String summary(FacilityOperatingHours h) {
        return lookups.code(facilities, h.getFacilityId()) + " " + label(h);
    }
}
