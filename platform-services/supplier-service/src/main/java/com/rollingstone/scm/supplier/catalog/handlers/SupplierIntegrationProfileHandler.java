package com.rollingstone.scm.supplier.catalog.handlers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.supplier.catalog.CodedHandler;
import com.rollingstone.scm.supplier.catalog.DetailHandler;
import com.rollingstone.scm.supplier.catalog.FieldSpec;
import com.rollingstone.scm.supplier.catalog.Lookups;
import com.rollingstone.scm.supplier.catalog.MasterType;
import com.rollingstone.scm.supplier.catalog.Requests;
import com.rollingstone.scm.supplier.common.error.ApiException;
import com.rollingstone.scm.supplier.model.*;
import com.rollingstone.scm.supplier.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.supplier.remote.OwnerServices;
import com.rollingstone.scm.supplier.remote.OwnerServices.Ref;

/**
 * How the tenant exchanges documents with a supplier: EDI (X12 ISA id), API (client id), SFTP (user) or portal. The
 * endpoint and the credentials are references (to configuration and to the secrets vault): a password or a URL with
 * credentials in it is refused, and both references are "[redacted]" in history and events.
 */
@Component
public class SupplierIntegrationProfileHandler extends DetailHandler<SupplierIntegrationProfile, Requests.SupplierIntegrationProfileRequest> {

    private static final java.util.regex.Pattern CREDENTIALS_IN_URL = java.util.regex.Pattern.compile("://[^/@\\s]+:[^/@\\s]+@");

    private final SupplierIntegrationProfile.Repository repository;
    private final SupplierRefs refs;

    public SupplierIntegrationProfileHandler(Lookups lookups, SupplierIntegrationProfile.Repository repository, SupplierRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.SUPPLIER_INTEGRATION_PROFILE; }
    @Override public Class<Requests.SupplierIntegrationProfileRequest> requestType() { return Requests.SupplierIntegrationProfileRequest.class; }
    @Override public SupplierIntegrationProfile.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("supplierCode", "Supplier", MasterType.SUPPLIER, null).fixed(),
                FieldSpec.options("channel", "Channel", List.of("EDI", "API", "SFTP", "PORTAL"), null).fixed(),
                FieldSpec.text("partnerIdentifier", "Partner identifier", true, "EDI: ZZ:NORTHWIND01 · API: client id · SFTP: user").fixed(),
                FieldSpec.text("endpointConfigRef", "Endpoint configuration", false, "Reference to the endpoint settings, e.g. config://edi/northwind"),
                FieldSpec.text("credentialSecretRef", "Credentials (vault reference)", false, "vault://... - required for API and SFTP"));
    }

    @Override
    public SupplierIntegrationProfile create(String tenantId, Requests.SupplierIntegrationProfileRequest r) {
        SupplierIntegrationProfile p = new SupplierIntegrationProfile(tenantId);
        fill(p, r);
        return p;
    }

    @Override
    public void apply(SupplierIntegrationProfile p, Requests.SupplierIntegrationProfileRequest r) {
        fill(p, r);
    }

    private void fill(SupplierIntegrationProfile p, Requests.SupplierIntegrationProfileRequest r) {
        Supplier s = refs.supplier(p.getTenantId(), r.supplierCode());
        SupplierIntegrationProfile.Channel channel = SupplierIntegrationProfile.Channel.valueOf(r.channel());
        String partner = r.partnerIdentifier().trim();
        Rules.partnerIdentifier(channel, partner);
        String endpoint = blankToNull(r.endpointConfigRef());
        if (endpoint != null && CREDENTIALS_IN_URL.matcher(endpoint).find()) {
            throw new ApiException.BusinessRule("CREDENTIALS_IN_ENDPOINT", "endpointConfigRef contains a user name and password; keep"
                    + " credentials in the vault and reference them in credentialSecretRef");
        }
        String secret = Rules.secretRef(r.credentialSecretRef(), "credentialSecretRef");
        if (secret == null && (channel == SupplierIntegrationProfile.Channel.API || channel == SupplierIntegrationProfile.Channel.SFTP)) {
            throw new ApiException.BusinessRule("CREDENTIAL_REQUIRED", channel + " needs credentials: give credentialSecretRef (vault://...)");
        }
        repository.findByTenantIdAndSupplierIdAndChannelAndPartnerIdentifier(p.getTenantId(), s.getId(), channel, partner)
                .filter(o -> !o.getId().equals(p.getId()))
                .ifPresent(o -> {
                    throw new ApiException.Conflict("INTEGRATION_EXISTS", s.getCode() + " already has " + channel + " " + partner + " (#" + o.getId() + ")");
                });
        p.update(s.getId(), channel, partner, endpoint, secret);
    }

    @Override
    protected void describe(SupplierIntegrationProfile p, Map<String, Object> v) {
        v.put("supplierCode", refs.supplierCode(p.getSupplierId()));
        v.put("channel", p.getChannel().name());
        v.put("partnerIdentifier", p.getPartnerIdentifier());
        v.put("endpointConfigRef", p.getEndpointConfigRef());
        v.put("credentialSecretRef", p.getCredentialSecretRef());
    }

    @Override
    public List<GovernedEntity> parents(SupplierIntegrationProfile p) {
        return List.of(refs.supplierById(p.getSupplierId()));
    }

    @Override
    public Set<String> redactedFields() {
        return Set.of("endpointConfigRef", "credentialSecretRef");
    }

    @Override
    public String summary(SupplierIntegrationProfile p) {
        return refs.supplierCode(p.getSupplierId()) + " " + p.getChannel() + " " + p.getPartnerIdentifier();
    }
}
