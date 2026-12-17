package com.rollingstone.scm.carrier.catalog.handlers;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.carrier.catalog.DetailHandler;
import com.rollingstone.scm.carrier.catalog.FieldSpec;
import com.rollingstone.scm.carrier.catalog.Lookups;
import com.rollingstone.scm.carrier.catalog.MasterType;
import com.rollingstone.scm.carrier.catalog.Requests;
import com.rollingstone.scm.carrier.common.error.ApiException;
import com.rollingstone.scm.carrier.model.GovernedEntity;
import com.rollingstone.scm.carrier.model.TransportZone;
import com.rollingstone.scm.carrier.model.TransportZoneMember;

/**
 * A postal code prefix of a zone. A postal code belongs to the zone with the longest matching prefix (606 beats 60), so
 * nested prefixes in different zones are fine; the very same prefix in two zones of one country is not: a postal code
 * must land in exactly one zone (POSTAL_PREFIX_TAKEN).
 */
@Component
public class ZoneMemberHandler extends DetailHandler<TransportZoneMember, Requests.ZoneMemberRequest> {

    private final TransportZoneMember.Repository repository;
    private final CarrierRefs refs;

    public ZoneMemberHandler(Lookups lookups, TransportZoneMember.Repository repository, CarrierRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.ZONE_MEMBER; }
    @Override public Class<Requests.ZoneMemberRequest> requestType() { return Requests.ZoneMemberRequest.class; }
    @Override public TransportZoneMember.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("zoneCode", "Zone", MasterType.TRANSPORT_ZONE, null).fixed(),
                FieldSpec.text("postalPrefix", "Postal prefix", true, "The start of the postal codes, no spaces: 606, 0703, LS, M1").fixed());
    }

    @Override
    public TransportZoneMember create(String tenantId, Requests.ZoneMemberRequest r) {
        TransportZone zone = refs.zone(tenantId, r.zoneCode(), "zoneCode");
        String prefix = Rules.postal(r.postalPrefix());
        for (TransportZoneMember o : repository.findByTenantIdAndPostalPrefix(tenantId, prefix)) {
            if (o.getZoneId().equals(zone.getId())) {
                throw new ApiException.Conflict("POSTAL_PREFIX_EXISTS", "Zone " + zone.getZoneCode() + " already has prefix " + prefix
                        + " (#" + o.getId() + ", " + o.getLifecycleStatus() + ")");
            }
            if (!Rules.live(o)) {
                continue;
            }
            TransportZone other = refs.zoneById(o.getZoneId());
            if (other.getCountryCode().equals(zone.getCountryCode()) && Rules.live(other)) {
                throw new ApiException.Conflict("POSTAL_PREFIX_TAKEN", "Prefix " + prefix + " in " + zone.getCountryCode() + " already belongs"
                        + " to zone " + other.getZoneCode() + ": a postal code must fall into exactly one zone");
            }
        }
        TransportZoneMember m = new TransportZoneMember(tenantId);
        m.setZoneId(zone.getId());
        m.setPostalPrefix(prefix);
        return m;
    }

    @Override
    public void apply(TransportZoneMember m, Requests.ZoneMemberRequest r) {
        if (!Rules.postal(r.postalPrefix()).equals(m.getPostalPrefix())) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [postalPrefix]. Archive it and add another");
        }
    }

    @Override
    protected void describe(TransportZoneMember m, Map<String, Object> v) {
        v.put("zoneCode", refs.zoneCode(m.getZoneId()));
        v.put("postalPrefix", m.getPostalPrefix());
    }

    @Override
    public List<GovernedEntity> parents(TransportZoneMember m) {
        return List.of(refs.zoneById(m.getZoneId()));
    }

    @Override
    public String summary(TransportZoneMember m) {
        return refs.zoneCode(m.getZoneId()) + " " + m.getPostalPrefix() + "*";
    }
}
