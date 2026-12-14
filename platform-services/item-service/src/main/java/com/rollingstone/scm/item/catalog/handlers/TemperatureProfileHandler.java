package com.rollingstone.scm.item.catalog.handlers;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.item.catalog.CodedHandler;
import com.rollingstone.scm.item.catalog.DetailHandler;
import com.rollingstone.scm.item.catalog.FieldSpec;
import com.rollingstone.scm.item.catalog.Lookups;
import com.rollingstone.scm.item.catalog.MasterType;
import com.rollingstone.scm.item.catalog.Requests;
import com.rollingstone.scm.item.common.error.ApiException;
import com.rollingstone.scm.item.model.*;
import com.rollingstone.scm.item.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.item.remote.OwnerServices;
import com.rollingstone.scm.item.remote.OwnerServices.Ref;

/**
 * A storage and transport temperature range in degrees Celsius. The range is locked while ACTIVE: every item using the
 * profile and every warehouse slotting decision depends on it; a different range is a new profile.
 */
@Component
public class TemperatureProfileHandler extends CodedHandler<TemperatureProfile, Requests.TemperatureProfileRequest> {

    private final TemperatureProfile.Repository repository;
    private final Item.Repository items;

    public TemperatureProfileHandler(Lookups lookups, TemperatureProfile.Repository repository, Item.Repository items) {
        super(lookups);
        this.repository = repository;
        this.items = items;
    }

    @Override public MasterType type() { return MasterType.TEMPERATURE_PROFILE; }
    @Override public Class<Requests.TemperatureProfileRequest> requestType() { return Requests.TemperatureProfileRequest.class; }
    @Override public TemperatureProfile.Repository repository() { return repository; }
    @Override protected TemperatureProfile newEntity(String tenantId, String code) { return new TemperatureProfile(tenantId, code); }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.decimal("minimumC", "Minimum °C", true, "-80 to 60").locked(),
                FieldSpec.decimal("maximumC", "Maximum °C", true, "At least the minimum").locked());
    }

    @Override
    protected void applyFields(TemperatureProfile p, Requests.TemperatureProfileRequest r) {
        if (r.minimumC().compareTo(r.maximumC()) > 0) {
            throw new ApiException.BusinessRule("TEMPERATURE_RANGE_INVALID", "minimumC (" + Rules.plain(r.minimumC())
                    + ") is above maximumC (" + Rules.plain(r.maximumC()) + ")");
        }
        p.update(r.minimumC().setScale(2), r.maximumC().setScale(2));
    }

    @Override
    protected void describe(TemperatureProfile p, Map<String, Object> v) {
        v.put("minimumC", Rules.num(p.getMinimumC()));
        v.put("maximumC", Rules.num(p.getMaximumC()));
    }

    @Override
    public long activeDependents(TemperatureProfile p) {
        return items.countByTenantIdAndTemperatureProfileIdAndLifecycleStatus(p.getTenantId(), p.getId(), Lifecycle.ACTIVE);
    }

    @Override
    public String summary(TemperatureProfile p) {
        return p.getCode() + " - " + p.getName() + " (" + Rules.plain(p.getMinimumC()) + " to " + Rules.plain(p.getMaximumC()) + " °C)";
    }
}
