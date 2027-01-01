package com.rollingstone.scm.ordermanagement.returns;

import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * The parcel the customer sends back, as they told us: carrier and tracking number.
 */
@Entity
@Table(name = "return_transport", catalog = "scm_returns_db")
public class ReturnTransport extends GovernedEntity {

    @Column(name = "authorization_id", nullable = false, updatable = false)
    private Long authorizationId;

    @Column(name = "carrier_ref", length = 64)
    private String carrierRef;

    @Column(name = "tracking_number", length = 100)
    private String trackingNumber;

    @Column(name = "status", nullable = false, length = 64)
    private String status;

    protected ReturnTransport() {
    }

    public ReturnTransport(String tenantId, Long authorizationId) {
        super(tenantId);
        this.authorizationId = authorizationId;
    }

    public Long getAuthorizationId() { return authorizationId; }
    public String getCarrierRef() { return carrierRef; }
    public void setCarrierRef(String carrierRef) { this.carrierRef = carrierRef; }
    public String getTrackingNumber() { return trackingNumber; }
    public void setTrackingNumber(String trackingNumber) { this.trackingNumber = trackingNumber; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public interface Repository extends GovernedRepository<ReturnTransport> {
        Optional<ReturnTransport> findByTenantIdAndAuthorizationId(String tenantId, Long authorizationId);
    }
}
