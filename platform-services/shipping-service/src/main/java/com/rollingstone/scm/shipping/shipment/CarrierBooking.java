package com.rollingstone.scm.shipping.shipment;

import java.time.Instant;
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
 * One booking attempt of a shipment with a carrier service (by the built-in carrier simulator until carrier
 * integrations exist): BOOKED with a booking reference, REFUSED with a reason (the carrier is not active, the service is
 * not offered, a package is over the service's weight limit), or VOIDED by a supervisor. request_uuid counts it once.
 */
@Entity
@Table(name = "carrier_booking")
public class CarrierBooking extends GovernedEntity {

    public enum Status { BOOKED, REFUSED, VOIDED }

    @Column(name = "shipment_id", nullable = false, updatable = false)
    private Long shipmentId;

    @Column(name = "request_uuid", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] requestUuid;

    @Column(name = "booking_reference", length = 255)
    private String bookingReference;

    @Column(name = "carrier_ref", nullable = false, updatable = false, length = 64)
    private String carrierRef;

    @Column(name = "carrier_service_ref", nullable = false, updatable = false, length = 64)
    private String carrierServiceRef;

    @Column(name = "reason_code", length = 64)
    private String reasonCode;

    @Column(name = "detail", length = 1000)
    private String detail;

    @Column(name = "booked_at")
    private Instant bookedAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    protected CarrierBooking() {
    }

    public CarrierBooking(String tenantId, Long shipmentId, byte[] requestUuid, String carrierRef, String carrierServiceRef) {
        super(tenantId);
        this.shipmentId = shipmentId;
        this.requestUuid = requestUuid;
        this.carrierRef = carrierRef;
        this.carrierServiceRef = carrierServiceRef;
    }

    public Long getShipmentId() { return shipmentId; }
    public byte[] getRequestUuid() { return requestUuid; }
    public String getBookingReference() { return bookingReference; }
    public void setBookingReference(String bookingReference) { this.bookingReference = bookingReference; }
    public String getCarrierRef() { return carrierRef; }
    public String getCarrierServiceRef() { return carrierServiceRef; }
    public String getReasonCode() { return reasonCode; }
    public void setReasonCode(String reasonCode) { this.reasonCode = reasonCode; }
    public String getDetail() { return detail; }
    public void setDetail(String detail) { this.detail = detail; }
    public Instant getBookedAt() { return bookedAt; }
    public void setBookedAt(Instant bookedAt) { this.bookedAt = bookedAt; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public interface Repository extends GovernedRepository<CarrierBooking> {
        List<CarrierBooking> findByTenantIdAndShipmentIdOrderById(String tenantId, Long shipmentId);

        Optional<CarrierBooking> findFirstByTenantIdAndShipmentIdAndStatusOrderByIdDesc(String tenantId, Long shipmentId, Status status);
    }
}
