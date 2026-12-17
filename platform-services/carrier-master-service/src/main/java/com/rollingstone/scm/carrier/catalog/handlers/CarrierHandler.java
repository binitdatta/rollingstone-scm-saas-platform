package com.rollingstone.scm.carrier.catalog.handlers;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.context.annotation.Lazy;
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
import com.rollingstone.scm.carrier.model.Carrier;
import com.rollingstone.scm.carrier.model.CarrierContact;
import com.rollingstone.scm.carrier.model.CarrierContract;
import com.rollingstone.scm.carrier.model.CarrierLane;
import com.rollingstone.scm.carrier.model.CarrierService;
import com.rollingstone.scm.carrier.model.GovernedEntity;
import com.rollingstone.scm.carrier.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.carrier.remote.OwnerServices;
import com.rollingstone.scm.carrier.remote.OwnerServices.Ref;

/**
 * A carrier, addressed by its code. The SCAC (Standard Carrier Alpha Code) is unique in the tenant when given. The record
 * becomes ACTIVE once it has a contact and a service; whether freight may be tendered to it is its qualification status
 * ({@link CarrierQualification}): ACTIVE is "the record is complete", APPROVED is "insured and authorized".
 */
@Component
public class CarrierHandler extends TypeHandler<Carrier, Requests.CarrierRequest> {

    private final Carrier.Repository repository;
    private final CarrierContact.Repository contacts;
    private final CarrierService.Repository services;
    private final CarrierContract.Repository contracts;
    private final CarrierLane.Repository carrierLanes;
    private final OwnerServices owners;
    private final CarrierQualification qualification;

    public CarrierHandler(Carrier.Repository repository, CarrierContact.Repository contacts, CarrierService.Repository services,
                          CarrierContract.Repository contracts, CarrierLane.Repository carrierLanes, OwnerServices owners,
                          @Lazy CarrierQualification qualification) {
        this.repository = repository;
        this.contacts = contacts;
        this.services = services;
        this.contracts = contracts;
        this.carrierLanes = carrierLanes;
        this.owners = owners;
        this.qualification = qualification;
    }

    @Override public MasterType type() { return MasterType.CARRIER; }
    @Override public Class<Requests.CarrierRequest> requestType() { return Requests.CarrierRequest.class; }
    @Override public Carrier.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("code", "Code", true, "Upper-case letters, digits, '.', '_' or '-'. Cannot change later.").fixed(),
                FieldSpec.text("legalName", "Legal name", true, "As registered: contracts and claims are made out to it"),
                FieldSpec.text("scac", "SCAC", false, "Standard Carrier Alpha Code, 2-4 letters (US/Canada), e.g. GLFT").locked(),
                FieldSpec.options("carrierType", "Carrier type", List.of("PARCEL", "LTL", "FTL", "OCEAN", "AIR", "RAIL", "MULTIMODAL", "COURIER"),
                        "Decides which service modes it may sell").fixed(),
                FieldSpec.text("registrationCountry", "Registration country", true, "ISO 3166 alpha-2, checked with reference data").locked());
    }

    @Override
    public Carrier create(String tenantId, Requests.CarrierRequest r) {
        if (r.code() == null || r.code().isBlank()) {
            throw new ApiException.BadRequest("CODE_REQUIRED", "code is required when creating a Carrier");
        }
        if (repository.existsByTenantIdAndCarrierCode(tenantId, r.code())) {
            throw new ApiException.Conflict("CODE_ALREADY_EXISTS", "Carrier '" + r.code() + "' already exists");
        }
        Carrier c = new Carrier(tenantId, r.code());
        c.setCarrierType(Rules.oneOf(r.carrierType(), Carrier.CarrierType.class, "carrierType"));
        c.setQualificationStatus(Carrier.QualificationStatus.PENDING);
        fill(c, r);
        return c;
    }

    @Override
    public void apply(Carrier c, Requests.CarrierRequest r) {
        if (r.code() != null && !r.code().equals(c.getCarrierCode())) {
            throw new ApiException.BusinessRule("CODE_IMMUTABLE", "The code of a Carrier can never change");
        }
        Carrier.CarrierType type = Rules.oneOf(r.carrierType(), Carrier.CarrierType.class, "carrierType");
        if (type != c.getCarrierType()) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [carrierType]. Its services were"
                    + " checked against it; create a new carrier instead");
        }
        fill(c, r);
    }

    private void fill(Carrier c, Requests.CarrierRequest r) {
        String scac = Rules.upper(r.scac());
        if (scac != null) {
            repository.findByTenantIdAndScac(c.getTenantId(), scac).filter(o -> !o.getId().equals(c.getId())).ifPresent(o -> {
                throw new ApiException.Conflict("SCAC_TAKEN", "SCAC " + scac + " already identifies carrier " + o.getCarrierCode());
            });
        }
        if (!r.registrationCountry().equals(c.getRegistrationCountry())) {
            owners.requireActive(c.getTenantId(), List.of(Ref.country(r.registrationCountry(), "registrationCountry")));
        }
        c.setLegalName(r.legalName().trim());
        c.setScac(scac);
        c.setRegistrationCountry(r.registrationCountry());
    }

    @Override
    protected void describe(Carrier c, Map<String, Object> v) {
        v.put("code", c.getCarrierCode());
        v.put("legalName", c.getLegalName());
        v.put("scac", c.getScac());
        v.put("carrierType", c.getCarrierType().name());
        v.put("registrationCountry", c.getRegistrationCountry());
        v.put("qualificationStatus", c.getQualificationStatus() == null ? null : c.getQualificationStatus().name());
    }

    @Override
    public Optional<Carrier> find(String tenantId, String key) {
        return key == null ? Optional.empty() : repository.findByTenantIdAndCarrierCode(tenantId, key.trim().toUpperCase(Locale.ROOT));
    }

    @Override
    public Page<Carrier> search(String tenantId, Lifecycle lifecycle, String q, Pageable pageable) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
        return repository.search(tenantId, lifecycle, like, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by("carrierCode")));
    }

    @Override
    public String key(Carrier c) {
        return c.getCarrierCode();
    }

    @Override
    public String summary(Carrier c) {
        return c.getCarrierCode() + " - " + c.getLegalName();
    }

    @Override
    public void readyToActivate(Carrier c) {
        boolean contact = contacts.findByTenantIdAndCarrierId(c.getTenantId(), c.getId()).stream().anyMatch(Rules::pendingOrActive);
        boolean service = services.findByTenantIdAndCarrierId(c.getTenantId(), c.getId()).stream().anyMatch(Rules::pendingOrActive);
        if (!contact || !service) {
            throw new ApiException.BusinessRule("CARRIER_NOT_READY", "Carrier " + c.getCarrierCode() + " cannot become ACTIVE yet: it needs"
                    + (contact ? "" : " a contact") + (!contact && !service ? " and" : "") + (service ? "" : " a service")
                    + " (DRAFT is enough; they are approved after the carrier)");
        }
    }

    @Override
    public void onActivated(Carrier c, String who, Instant now, String comment, boolean reactivation) {
        c.setQualificationStatus(qualification.expected(c));
    }

    @Override
    public void onRejected(Carrier c, String who, Instant now, String comment) {
        if (c.getQualificationStatus() == Carrier.QualificationStatus.PENDING) {
            c.setQualificationStatus(Carrier.QualificationStatus.REJECTED);
        }
    }

    @Override
    public long activeDependents(Carrier c) {
        return contracts.findByTenantIdAndCarrierId(c.getTenantId(), c.getId()).stream().filter(GovernedEntity::isActive).count()
                + carrierLanes.findByTenantIdAndCarrierId(c.getTenantId(), c.getId()).stream().filter(GovernedEntity::isActive).count();
    }
}
