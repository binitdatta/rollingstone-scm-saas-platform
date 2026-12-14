package com.rollingstone.scm.platform.organization;

import java.net.URI;
import java.util.List;

import jakarta.validation.Valid;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.scm.platform.common.web.ETags;
import com.rollingstone.scm.platform.organization.OrganizationDtos.BusinessUnitResponse;
import com.rollingstone.scm.platform.organization.OrganizationDtos.CreateBusinessUnitRequest;
import com.rollingstone.scm.platform.organization.OrganizationDtos.CreateOrganizationRequest;
import com.rollingstone.scm.platform.organization.OrganizationDtos.OrganizationResponse;
import com.rollingstone.scm.platform.organization.OrganizationDtos.UpdateBusinessUnitRequest;
import com.rollingstone.scm.platform.organization.OrganizationDtos.UpdateOrganizationRequest;

import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/v1/tenants/{tenantId}")
@Tag(name = "Organizations", description = "Enterprise / legal entity / division hierarchy and business units")
public class OrganizationController {

    private final OrganizationService organizations;

    public OrganizationController(OrganizationService organizations) {
        this.organizations = organizations;
    }

    @GetMapping("/organizations")
    public List<OrganizationResponse> list(@PathVariable String tenantId) {
        return organizations.list(tenantId);
    }

    @GetMapping("/organizations/{organizationId}")
    public ResponseEntity<OrganizationResponse> get(@PathVariable String tenantId, @PathVariable String organizationId) {
        OrganizationResponse org = organizations.get(tenantId, organizationId);
        return ETags.ok(org, org.version());
    }

    @PostMapping("/organizations")
    public ResponseEntity<OrganizationResponse> create(@PathVariable String tenantId,
                                                       @Valid @RequestBody CreateOrganizationRequest request) {
        OrganizationResponse org = organizations.create(tenantId, request);
        return ResponseEntity.created(URI.create("/api/v1/tenants/" + tenantId + "/organizations/" + org.organizationId()))
                .header(HttpHeaders.ETAG, ETags.of(org.version())).body(org);
    }

    @PutMapping("/organizations/{organizationId}")
    public ResponseEntity<OrganizationResponse> update(@PathVariable String tenantId, @PathVariable String organizationId,
                                                       @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                                       @Valid @RequestBody UpdateOrganizationRequest request) {
        long expected = ETags.requireVersion(ifMatch);
        OrganizationResponse org = organizations.update(tenantId, organizationId, request, expected);
        return ETags.ok(org, org.version());
    }

    @GetMapping("/business-units")
    public List<BusinessUnitResponse> businessUnits(@PathVariable String tenantId) {
        return organizations.listBusinessUnits(tenantId, null);
    }

    @GetMapping("/organizations/{organizationId}/business-units")
    public List<BusinessUnitResponse> businessUnitsOf(@PathVariable String tenantId, @PathVariable String organizationId) {
        return organizations.listBusinessUnits(tenantId, organizationId);
    }

    @GetMapping("/business-units/{businessUnitId}")
    public ResponseEntity<BusinessUnitResponse> businessUnit(@PathVariable String tenantId, @PathVariable String businessUnitId) {
        BusinessUnitResponse bu = organizations.getBusinessUnit(tenantId, businessUnitId);
        return ETags.ok(bu, bu.version());
    }

    @PostMapping("/organizations/{organizationId}/business-units")
    public ResponseEntity<BusinessUnitResponse> createBusinessUnit(@PathVariable String tenantId, @PathVariable String organizationId,
                                                                   @Valid @RequestBody CreateBusinessUnitRequest request) {
        BusinessUnitResponse bu = organizations.createBusinessUnit(tenantId, organizationId, request);
        return ResponseEntity.created(URI.create("/api/v1/tenants/" + tenantId + "/business-units/" + bu.businessUnitId()))
                .header(HttpHeaders.ETAG, ETags.of(bu.version())).body(bu);
    }

    @PutMapping("/business-units/{businessUnitId}")
    public ResponseEntity<BusinessUnitResponse> updateBusinessUnit(@PathVariable String tenantId, @PathVariable String businessUnitId,
                                                                   @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                                                   @Valid @RequestBody UpdateBusinessUnitRequest request) {
        long expected = ETags.requireVersion(ifMatch);
        BusinessUnitResponse bu = organizations.updateBusinessUnit(tenantId, businessUnitId, request, expected);
        return ETags.ok(bu, bu.version());
    }
}
