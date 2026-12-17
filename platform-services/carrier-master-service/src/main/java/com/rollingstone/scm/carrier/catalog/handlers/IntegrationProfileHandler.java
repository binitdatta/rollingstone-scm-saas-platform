package com.rollingstone.scm.carrier.catalog.handlers;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.carrier.catalog.DetailHandler;
import com.rollingstone.scm.carrier.catalog.FieldSpec;
import com.rollingstone.scm.carrier.catalog.Lookups;
import com.rollingstone.scm.carrier.catalog.MasterType;
import com.rollingstone.scm.carrier.catalog.Requests;
import com.rollingstone.scm.carrier.common.error.ApiException;
import com.rollingstone.scm.carrier.model.Carrier;
import com.rollingstone.scm.carrier.model.CarrierIntegrationProfile;
import com.rollingstone.scm.carrier.model.CarrierIntegrationProfile.Channel;
import com.rollingstone.scm.carrier.model.GovernedEntity;

/**
 * How tenders (EDI 204), status messages (214) and labels are exchanged with a carrier. The endpoint is an https URL
 * or a configuration reference, never with a user and password in it; credentials are a vault reference, required for
 * API and SFTP. Both are redacted in history and events.
 */
@Component
public class IntegrationProfileHandler extends DetailHandler<CarrierIntegrationProfile, Requests.IntegrationProfileRequest> {

    private final CarrierIntegrationProfile.Repository repository;
    private final CarrierRefs refs;

    public IntegrationProfileHandler(Lookups lookups, CarrierIntegrationProfile.Repository repository, CarrierRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.INTEGRATION_PROFILE; }
    @Override public Class<Requests.IntegrationProfileRequest> requestType() { return Requests.IntegrationProfileRequest.class; }
    @Override public CarrierIntegrationProfile.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("carrierCode", "Carrier", MasterType.CARRIER, null).fixed(),
                FieldSpec.options("channel", "Channel", List.of("API", "EDI", "SFTP", "PORTAL"), null).fixed(),
                FieldSpec.text("partnerIdentifier", "Partner identifier", true, "EDI: 02:GLFT (SCAC qualifier) · API: client id · SFTP: user").fixed(),
                FieldSpec.text("endpointRef", "Endpoint", false, "https://... or config://carriers/glf/edi - never with credentials in it"),
                FieldSpec.text("secretRef", "Credentials (vault reference)", false, "vault://... - required for API and SFTP"));
    }

    @Override
    public CarrierIntegrationProfile create(String tenantId, Requests.IntegrationProfileRequest r) {
        Carrier carrier = refs.carrier(tenantId, r.carrierCode());
        Channel channel = Rules.oneOf(r.channel(), Channel.class, "channel");
        String partner = r.partnerIdentifier().trim();
        Rules.partnerIdentifier(channel, partner);
        repository.findByTenantIdAndCarrierId(tenantId, carrier.getId()).stream()
                .filter(o -> o.getChannel() == channel && o.getPartnerIdentifier().equals(partner))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("INTEGRATION_EXISTS", carrier.getCarrierCode() + " already has " + channel + " " + partner + " (#" + o.getId() + ", " + o.getLifecycleStatus() + ")");
                });
        CarrierIntegrationProfile p = new CarrierIntegrationProfile(tenantId);
        p.setCarrierId(carrier.getId());
        p.setChannel(channel);
        p.setPartnerIdentifier(partner);
        fill(p, r);
        return p;
    }

    @Override
    public void apply(CarrierIntegrationProfile p, Requests.IntegrationProfileRequest r) {
        fill(p, r);
    }

    private void fill(CarrierIntegrationProfile p, Requests.IntegrationProfileRequest r) {
        String endpoint = blankToNull(r.endpointRef());
        if (endpoint != null) {
            if (Rules.credentialsInUrl(endpoint)) {
                throw new ApiException.BusinessRule("CREDENTIALS_IN_ENDPOINT", "endpointRef contains a user name and password; keep"
                        + " credentials in the vault and reference them in secretRef");
            }
            if (endpoint.regionMatches(true, 0, "http://", 0, 7)) {
                throw new ApiException.BusinessRule("INSECURE_ENDPOINT", "endpointRef must use https (or be a config:// reference):"
                        + " tenders carry addresses and contents");
            }
        }
        String secret = Rules.secretRef(r.secretRef(), "secretRef");
        if (secret == null && (p.getChannel() == Channel.API || p.getChannel() == Channel.SFTP)) {
            throw new ApiException.BusinessRule("CREDENTIAL_REQUIRED", p.getChannel() + " needs credentials: give secretRef (vault://...)");
        }
        p.setEndpointRef(endpoint);
        p.setSecretRef(secret);
    }

    @Override
    protected void describe(CarrierIntegrationProfile p, Map<String, Object> v) {
        v.put("carrierCode", refs.carrierCode(p.getCarrierId()));
        v.put("channel", p.getChannel().name());
        v.put("partnerIdentifier", p.getPartnerIdentifier());
        v.put("endpointRef", p.getEndpointRef());
        v.put("secretRef", p.getSecretRef());
    }

    @Override
    public List<GovernedEntity> parents(CarrierIntegrationProfile p) {
        return List.of(refs.carrierById(p.getCarrierId()));
    }

    @Override
    public Set<String> redactedFields() {
        return Set.of("endpointRef", "secretRef");
    }

    @Override
    public String summary(CarrierIntegrationProfile p) {
        return refs.carrierCode(p.getCarrierId()) + " " + p.getChannel() + " " + p.getPartnerIdentifier();
    }
}
