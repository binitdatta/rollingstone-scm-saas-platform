package com.rollingstone.scm.carrier.catalog.handlers;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.carrier.catalog.FieldSpec;
import com.rollingstone.scm.carrier.catalog.MasterType;
import com.rollingstone.scm.carrier.catalog.Requests;
import com.rollingstone.scm.carrier.catalog.TypeHandler;
import com.rollingstone.scm.carrier.common.error.ApiException;
import com.rollingstone.scm.carrier.model.GovernedEntity;
import com.rollingstone.scm.carrier.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.carrier.model.TransportLane;
import com.rollingstone.scm.carrier.model.TransportZone;
import com.rollingstone.scm.carrier.model.TransportZoneMember;
import com.rollingstone.scm.carrier.remote.OwnerServices;
import com.rollingstone.scm.carrier.remote.OwnerServices.Ref;

/**
 * A transport zone, addressed by its code: postal codes of one country grouped by prefix (see the zone's members).
 * Lanes run from zone to zone; a zone with ACTIVE lanes cannot be deactivated.
 */
@Component
public class TransportZoneHandler extends TypeHandler<TransportZone, Requests.TransportZoneRequest> {

    private final TransportZone.Repository repository;
    private final TransportZoneMember.Repository members;
    private final TransportLane.Repository lanes;
    private final OwnerServices owners;

    public TransportZoneHandler(TransportZone.Repository repository, TransportZoneMember.Repository members, TransportLane.Repository lanes,
                                OwnerServices owners) {
        this.repository = repository;
        this.members = members;
        this.lanes = lanes;
        this.owners = owners;
    }

    @Override public MasterType type() { return MasterType.TRANSPORT_ZONE; }
    @Override public Class<Requests.TransportZoneRequest> requestType() { return Requests.TransportZoneRequest.class; }
    @Override public TransportZone.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("code", "Code", true, "Upper-case letters, digits, '.', '_' or '-'. Cannot change later.").fixed(),
                FieldSpec.text("name", "Name", true, null),
                FieldSpec.text("countryCode", "Country", true, "ISO 3166 alpha-2; every postal prefix of the zone is in it").locked());
    }

    @Override
    public TransportZone create(String tenantId, Requests.TransportZoneRequest r) {
        if (r.code() == null || r.code().isBlank()) {
            throw new ApiException.BadRequest("CODE_REQUIRED", "code is required when creating a TransportZone");
        }
        if (repository.existsByTenantIdAndZoneCode(tenantId, r.code())) {
            throw new ApiException.Conflict("CODE_ALREADY_EXISTS", "TransportZone '" + r.code() + "' already exists");
        }
        TransportZone z = new TransportZone(tenantId, r.code());
        fill(z, r);
        return z;
    }

    @Override
    public void apply(TransportZone z, Requests.TransportZoneRequest r) {
        if (r.code() != null && !r.code().equals(z.getZoneCode())) {
            throw new ApiException.BusinessRule("CODE_IMMUTABLE", "The code of a TransportZone can never change");
        }
        if (!r.countryCode().equals(z.getCountryCode()) && members.findByTenantIdAndZoneId(z.getTenantId(), z.getId()).stream().anyMatch(Rules::live)) {
            throw new ApiException.BusinessRule("ZONE_HAS_MEMBERS", "Zone " + z.getZoneCode() + " has postal prefixes in " + z.getCountryCode()
                    + "; archive them before moving the zone to another country");
        }
        fill(z, r);
    }

    private void fill(TransportZone z, Requests.TransportZoneRequest r) {
        if (!r.countryCode().equals(z.getCountryCode())) {
            owners.requireActive(z.getTenantId(), List.of(Ref.country(r.countryCode(), "countryCode")));
        }
        z.setName(r.name().trim());
        z.setCountryCode(r.countryCode());
    }

    @Override
    protected void describe(TransportZone z, Map<String, Object> v) {
        v.put("code", z.getZoneCode());
        v.put("name", z.getName());
        v.put("countryCode", z.getCountryCode());
        v.put("postalPrefixes", members.findByTenantIdAndZoneId(z.getTenantId(), z.getId()).stream()
                .filter(m -> m.getLifecycleStatus() != Lifecycle.ARCHIVED).map(TransportZoneMember::getPostalPrefix).sorted().toList());
    }

    @Override
    public Optional<TransportZone> find(String tenantId, String key) {
        return key == null ? Optional.empty() : repository.findByTenantIdAndZoneCode(tenantId, key.trim().toUpperCase(Locale.ROOT));
    }

    @Override
    public Page<TransportZone> search(String tenantId, Lifecycle lifecycle, String q, Pageable pageable) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
        return repository.search(tenantId, lifecycle, like, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by("zoneCode")));
    }

    @Override
    public String key(TransportZone z) {
        return z.getZoneCode();
    }

    @Override
    public String summary(TransportZone z) {
        return z.getZoneCode() + " - " + z.getName() + " (" + z.getCountryCode() + ")";
    }

    @Override
    public long activeDependents(TransportZone z) {
        return lanes.findByTenantIdAndOriginZoneId(z.getTenantId(), z.getId()).stream().filter(GovernedEntity::isActive).count()
                + lanes.findByTenantIdAndDestinationZoneId(z.getTenantId(), z.getId()).stream().filter(GovernedEntity::isActive).count();
    }
}
