package com.rollingstone.scm.inbound.asn;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;

/**
 * A package of an ASN (pallet, case); parent_id nests cases on pallets. SSCC is unique in the tenant.
 */
@Entity
@Table(name = "asn_handling_unit", catalog = "scm_asn_db")
public class AsnHandlingUnit extends GovernedEntity {

    @Column(name = "asn_id", nullable = false, updatable = false)
    private Long asnId;

    @Column(name = "parent_id")
    private Long parentId;

    @Column(name = "package_code", nullable = false, length = 64)
    private String packageCode;

    @Column(name = "sscc", length = 18)
    private String sscc;

    @Column(name = "package_type", nullable = false, length = 64)
    private String packageType;

    @Column(name = "gross_weight", precision = 20, scale = 6)
    private BigDecimal grossWeight;

    @Column(name = "weight_uom", length = 64)
    private String weightUom;

    @Column(name = "volume", precision = 20, scale = 6)
    private BigDecimal volume;

    protected AsnHandlingUnit() {
    }

    public AsnHandlingUnit(String tenantId, Long asnId, String packageCode) {
        super(tenantId);
        this.asnId = asnId;
        this.packageCode = packageCode;
    }

    public Long getAsnId() { return asnId; }
    public Long getParentId() { return parentId; }
    public void setParentId(Long parentId) { this.parentId = parentId; }
    public String getPackageCode() { return packageCode; }
    public void setPackageCode(String packageCode) { this.packageCode = packageCode; }
    public String getSscc() { return sscc; }
    public void setSscc(String sscc) { this.sscc = sscc; }
    public String getPackageType() { return packageType; }
    public void setPackageType(String packageType) { this.packageType = packageType; }
    public BigDecimal getGrossWeight() { return grossWeight; }
    public void setGrossWeight(BigDecimal grossWeight) { this.grossWeight = grossWeight; }
    public String getWeightUom() { return weightUom; }
    public void setWeightUom(String weightUom) { this.weightUom = weightUom; }
    public BigDecimal getVolume() { return volume; }
    public void setVolume(BigDecimal volume) { this.volume = volume; }

    public interface Repository extends GovernedRepository<AsnHandlingUnit> {
        List<AsnHandlingUnit> findByTenantIdAndAsnIdOrderById(String tenantId, Long asnId);

        boolean existsByTenantIdAndSscc(String tenantId, String sscc);

        Optional<AsnHandlingUnit> findByTenantIdAndAsnIdAndPackageCode(String tenantId, Long asnId, String packageCode);
    }
}
