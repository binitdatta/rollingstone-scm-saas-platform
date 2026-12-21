package com.rollingstone.scm.shipping.shipment;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * The label of a package for one booking (label_version counts relabels). The simulator's label is a short text with
 * the tracking number; object_key stays empty until labels are stored as documents. ACTIVE, or VOID once its booking
 * is voided.
 */
@Entity
@Table(name = "carrier_label")
public class CarrierLabel extends GovernedEntity {

    public enum Status { ACTIVE, VOID }

    @Column(name = "package_id", nullable = false, updatable = false)
    private Long packageId;

    @Column(name = "request_uuid", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] requestUuid;

    @Column(name = "label_version", nullable = false, updatable = false)
    private Integer labelVersion;

    @Column(name = "tracking_number", length = 255)
    private String trackingNumber;

    @Column(name = "object_key", length = 255)
    private String objectKey;

    @Column(name = "label_text", length = 2000)
    private String labelText;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    protected CarrierLabel() {
    }

    public CarrierLabel(String tenantId, Long packageId, byte[] requestUuid, Integer labelVersion) {
        super(tenantId);
        this.packageId = packageId;
        this.requestUuid = requestUuid;
        this.labelVersion = labelVersion;
    }

    public Long getPackageId() { return packageId; }
    public byte[] getRequestUuid() { return requestUuid; }
    public Integer getLabelVersion() { return labelVersion; }
    public String getTrackingNumber() { return trackingNumber; }
    public void setTrackingNumber(String trackingNumber) { this.trackingNumber = trackingNumber; }
    public String getObjectKey() { return objectKey; }
    public void setObjectKey(String objectKey) { this.objectKey = objectKey; }
    public String getLabelText() { return labelText; }
    public void setLabelText(String labelText) { this.labelText = labelText; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public interface Repository extends GovernedRepository<CarrierLabel> {
        List<CarrierLabel> findByTenantIdAndPackageIdInOrderById(String tenantId, java.util.Collection<Long> packageIds);

        Optional<CarrierLabel> findFirstByTenantIdAndPackageIdOrderByLabelVersionDesc(String tenantId, Long packageId);
    }
}
