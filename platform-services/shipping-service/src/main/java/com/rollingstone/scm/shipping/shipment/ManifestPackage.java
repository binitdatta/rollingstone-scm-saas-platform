package com.rollingstone.scm.shipping.shipment;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * A package on a manifest (a package is on one manifest only).
 */
@Entity
@Table(name = "manifest_package")
public class ManifestPackage extends GovernedEntity {

    @Column(name = "manifest_id", nullable = false, updatable = false)
    private Long manifestId;

    @Column(name = "package_id", nullable = false, updatable = false)
    private Long packageId;

    protected ManifestPackage() {
    }

    public ManifestPackage(String tenantId, Long manifestId, Long packageId) {
        super(tenantId);
        this.manifestId = manifestId;
        this.packageId = packageId;
    }

    public Long getManifestId() { return manifestId; }
    public Long getPackageId() { return packageId; }

    public interface Repository extends GovernedRepository<ManifestPackage> {
        List<ManifestPackage> findByTenantIdAndManifestIdOrderById(String tenantId, Long manifestId);

        Optional<ManifestPackage> findByTenantIdAndPackageId(String tenantId, Long packageId);

        long countByTenantIdAndManifestId(String tenantId, Long manifestId);
    }
}
