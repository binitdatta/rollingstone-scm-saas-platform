package com.rollingstone.scm.purchaseorder.order;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.model.GovernedRepository;

/**
 * When and where (facility) part of a line is to be delivered. Receiving reports against a schedule; the
 * supplier's acknowledgment may confirm a delivery date.
 */
@Entity
@Table(name = "po_delivery_schedule")
public class DeliverySchedule extends GovernedEntity {

    public enum Status { OPEN, PARTIAL, COMPLETE, CANCELLED }

    @Column(name = "po_id", nullable = false, updatable = false)
    private Long poId;

    @Column(name = "po_line_id", nullable = false, updatable = false)
    private Long poLineId;

    @Column(name = "schedule_number", nullable = false, updatable = false)
    private Integer scheduleNumber;

    @Column(name = "destination_facility_ref", nullable = false, length = 64)
    private String destinationFacilityRef;

    @Column(name = "ship_to_address_id")
    private Long shipToAddressId;

    @Column(name = "scheduled_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal scheduledQty;

    @Column(name = "cancelled_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal cancelledQty;

    @Column(name = "received_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal receivedQty;

    @Column(name = "requested_ship_date")
    private LocalDate requestedShipDate;

    @Column(name = "requested_delivery_date", nullable = false)
    private LocalDate requestedDeliveryDate;

    @Column(name = "confirmed_delivery_date")
    private LocalDate confirmedDeliveryDate;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    protected DeliverySchedule() {
    }

    public DeliverySchedule(String tenantId, Long poId, Long poLineId, Integer scheduleNumber) {
        super(tenantId);
        this.poId = poId;
        this.poLineId = poLineId;
        this.scheduleNumber = scheduleNumber;
    }

    public Long getPoId() { return poId; }
    public Long getPoLineId() { return poLineId; }
    public Integer getScheduleNumber() { return scheduleNumber; }
    public String getDestinationFacilityRef() { return destinationFacilityRef; }
    public void setDestinationFacilityRef(String destinationFacilityRef) { this.destinationFacilityRef = destinationFacilityRef; }
    public Long getShipToAddressId() { return shipToAddressId; }
    public void setShipToAddressId(Long shipToAddressId) { this.shipToAddressId = shipToAddressId; }
    public BigDecimal getScheduledQty() { return scheduledQty; }
    public void setScheduledQty(BigDecimal scheduledQty) { this.scheduledQty = scheduledQty; }
    public BigDecimal getCancelledQty() { return cancelledQty; }
    public void setCancelledQty(BigDecimal cancelledQty) { this.cancelledQty = cancelledQty; }
    public BigDecimal getReceivedQty() { return receivedQty; }
    public void setReceivedQty(BigDecimal receivedQty) { this.receivedQty = receivedQty; }
    public LocalDate getRequestedShipDate() { return requestedShipDate; }
    public void setRequestedShipDate(LocalDate requestedShipDate) { this.requestedShipDate = requestedShipDate; }
    public LocalDate getRequestedDeliveryDate() { return requestedDeliveryDate; }
    public void setRequestedDeliveryDate(LocalDate requestedDeliveryDate) { this.requestedDeliveryDate = requestedDeliveryDate; }
    public LocalDate getConfirmedDeliveryDate() { return confirmedDeliveryDate; }
    public void setConfirmedDeliveryDate(LocalDate confirmedDeliveryDate) { this.confirmedDeliveryDate = confirmedDeliveryDate; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public BigDecimal openQty() { return scheduledQty.subtract(cancelledQty).subtract(receivedQty).max(BigDecimal.ZERO); }

    /** What is still to arrive of one item in one unit of measure. */
    public record OpenTotal(String itemCode, String uomCode, Long deliveries, BigDecimal openQty, BigDecimal openBaseQty,
                            LocalDate firstDueDate, LocalDate lastDueDate) { }

    /** One delivery of the item an order search asks for. */
    public record ItemDelivery(Long poId, Integer lineNumber, String facilityCode, LocalDate dueDate, String uomCode, BigDecimal orderedQty,
                               BigDecimal openQty, BigDecimal baseUnitsPerUom) { }

    /** Sums of one item over the orders of a search, per order status, facility and unit. */
    public record ItemSum(PurchaseOrder.Status status, String facilityCode, String uomCode, Long deliveries, BigDecimal orderedQty,
                          BigDecimal orderedBaseQty, BigDecimal openQty, BigDecimal openBaseQty) { }

    public interface Repository extends GovernedRepository<DeliverySchedule> {
        List<DeliverySchedule> findByTenantIdAndPoIdOrderByPoLineIdAscScheduleNumberAsc(String tenantId, Long poId);

        List<DeliverySchedule> findByTenantIdAndPoLineIdOrderByScheduleNumber(String tenantId, Long poLineId);

        /** Open deliveries of orders the supplier has (issued, acknowledged, partly received): what receiving should expect. */
        @Query("""
                select s from DeliverySchedule s, PurchaseOrder p where s.tenantId = :tenantId and p.id = s.poId
                  and p.status in :statuses and s.status in :open
                  and (:facility is null or s.destinationFacilityRef = :facility)
                  and (:item is null or exists (select 1 from PurchaseOrderLine l where l.id = s.poLineId and l.itemRef = :item))
                  and (:from is null or coalesce(s.confirmedDeliveryDate, s.requestedDeliveryDate) >= :from)
                  and (:to is null or coalesce(s.confirmedDeliveryDate, s.requestedDeliveryDate) <= :to)
                order by coalesce(s.confirmedDeliveryDate, s.requestedDeliveryDate), s.poId, s.poLineId, s.scheduleNumber""")
        Page<DeliverySchedule> expected(@Param("tenantId") String tenantId, @Param("statuses") Collection<PurchaseOrder.Status> statuses,
                                        @Param("open") Collection<Status> open, @Param("facility") String facility,
                                        @Param("item") String item, @Param("from") LocalDate from, @Param("to") LocalDate to,
                                        Pageable pageable);

        /** The sums of {@link #expected} per item and unit, over every matching delivery (not one page of them). */
        @Query("""
                select new com.rollingstone.scm.purchaseorder.order.DeliverySchedule$OpenTotal(l.itemRef, l.uomCode, count(s),
                       sum(s.scheduledQty - s.cancelledQty - s.receivedQty),
                       sum((s.scheduledQty - s.cancelledQty - s.receivedQty) * l.baseUnitsPerUom),
                       min(coalesce(s.confirmedDeliveryDate, s.requestedDeliveryDate)), max(coalesce(s.confirmedDeliveryDate, s.requestedDeliveryDate)))
                from DeliverySchedule s, PurchaseOrder p, PurchaseOrderLine l
                where s.tenantId = :tenantId and p.id = s.poId and l.id = s.poLineId
                  and p.status in :statuses and s.status in :open and l.itemRef in :items
                  and s.scheduledQty - s.cancelledQty - s.receivedQty > 0
                  and (:facility is null or s.destinationFacilityRef = :facility)
                  and (:from is null or coalesce(s.confirmedDeliveryDate, s.requestedDeliveryDate) >= :from)
                  and (:to is null or coalesce(s.confirmedDeliveryDate, s.requestedDeliveryDate) <= :to)
                group by l.itemRef, l.uomCode order by l.itemRef, l.uomCode""")
        List<OpenTotal> expectedTotals(@Param("tenantId") String tenantId, @Param("statuses") Collection<PurchaseOrder.Status> statuses,
                                       @Param("open") Collection<Status> open, @Param("items") Collection<String> items,
                                       @Param("facility") String facility, @Param("from") LocalDate from, @Param("to") LocalDate to);

        /** The deliveries of {@code item} on the given orders; the open quantity is 0 once nothing more is to come. */
        @Query("""
                select new com.rollingstone.scm.purchaseorder.order.DeliverySchedule$ItemDelivery(s.poId, l.lineNumber, s.destinationFacilityRef,
                       coalesce(s.confirmedDeliveryDate, s.requestedDeliveryDate), l.uomCode, s.scheduledQty - s.cancelledQty,
                       case when p.status in :undelivered and s.status in :open and s.scheduledQty - s.cancelledQty - s.receivedQty > 0
                       then s.scheduledQty - s.cancelledQty - s.receivedQty else 0 end,
                       l.baseUnitsPerUom)
                from DeliverySchedule s, PurchaseOrder p, PurchaseOrderLine l
                where s.tenantId = :tenantId and p.id = s.poId and l.id = s.poLineId and s.poId in :poIds and l.itemRef = :item
                order by s.poId desc, l.lineNumber, s.scheduleNumber""")
        List<ItemDelivery> itemDeliveries(@Param("tenantId") String tenantId, @Param("poIds") Collection<Long> poIds, @Param("item") String item,
                                          @Param("undelivered") Collection<PurchaseOrder.Status> undelivered, @Param("open") Collection<Status> open);

        /** The item's quantities over every order that matches the filters of PurchaseOrder.Repository.search (not one page of them). */
        @Query("""
                select new com.rollingstone.scm.purchaseorder.order.DeliverySchedule$ItemSum(p.status, s.destinationFacilityRef, l.uomCode, count(s),
                       sum(s.scheduledQty - s.cancelledQty), sum((s.scheduledQty - s.cancelledQty) * l.baseUnitsPerUom),
                       sum(case when p.status in :undelivered and s.status in :open and s.scheduledQty - s.cancelledQty - s.receivedQty > 0
                       then s.scheduledQty - s.cancelledQty - s.receivedQty else 0 end),
                       sum(case when p.status in :undelivered and s.status in :open and s.scheduledQty - s.cancelledQty - s.receivedQty > 0
                       then (s.scheduledQty - s.cancelledQty - s.receivedQty) * l.baseUnitsPerUom else 0 end))
                from DeliverySchedule s, PurchaseOrder p, PurchaseOrderLine l
                where s.tenantId = :tenantId and p.id = s.poId and l.id = s.poLineId and l.itemRef = :item
                  and (:status is null or p.status = :status)
                  and (:supplier is null or p.supplierRef = :supplier) and (:buyer is null or lower(p.buyerSubject) like :buyer)
                  and (:q is null or lower(p.poNumber) like :q or lower(p.supplierRef) like :q
                       or exists (select 1 from PurchaseOrderLine x where x.tenantId = p.tenantId and x.poId = p.id
                                  and (lower(x.itemRef) like :q or lower(x.supplierItemRef) like :q)))
                group by p.status, s.destinationFacilityRef, l.uomCode order by p.status, s.destinationFacilityRef, l.uomCode""")
        List<ItemSum> itemSums(@Param("tenantId") String tenantId, @Param("item") String item, @Param("status") PurchaseOrder.Status status,
                               @Param("supplier") String supplier, @Param("buyer") String buyer, @Param("q") String q,
                               @Param("undelivered") Collection<PurchaseOrder.Status> undelivered, @Param("open") Collection<Status> open);
    }
}
