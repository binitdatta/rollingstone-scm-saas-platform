package com.rollingstone.scm.inventory.stock;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.LockModeType;
import jakarta.persistence.Table;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;

/**
 * How much of one item one owner has at one place, in one condition: the unit of stock. The place and condition are
 * its identity ({@link StockKey}: facility, owner, item, location, handling unit, lot, status) - a balance never
 * changes them; moving stock takes it off one balance and puts it on another.
 *
 * <p>{@code onHand} is physically there; {@code allocated} of it is reserved for orders, {@code held} is blocked by
 * holds; the rest is available. Only {@link com.rollingstone.scm.inventory.engine.StockLedger} changes these numbers,
 * and every change is a ledger line with the before and after values. MySQL enforces
 * {@code allocated + held <= onHand} and no negatives.</p>
 */
@Entity
@Table(name = "stock_balance")
public class StockBalance extends GovernedEntity {

    @Column(name = "facility_ref", nullable = false, updatable = false, length = 64)
    private String facilityRef;

    @Column(name = "owner_id", nullable = false, updatable = false)
    private Long ownerId;

    @Column(name = "item_ref", nullable = false, updatable = false, length = 64)
    private String itemRef;

    @Column(name = "location_ref", nullable = false, updatable = false, length = 64)
    private String locationRef;

    @Column(name = "hu_id", updatable = false)
    private Long huId;

    @Column(name = "lot_id", updatable = false)
    private Long lotId;

    @Column(name = "status_id", nullable = false, updatable = false)
    private Long statusId;

    @Column(name = "stock_key", nullable = false, updatable = false, columnDefinition = "binary(32)", length = 32)
    private byte[] stockKey;

    @Column(name = "base_uom", nullable = false, updatable = false, length = 64)
    private String baseUom;

    @Column(name = "on_hand", nullable = false, precision = 20, scale = 6)
    private BigDecimal onHand;

    @Column(name = "allocated", nullable = false, precision = 20, scale = 6)
    private BigDecimal allocated;

    @Column(name = "held", nullable = false, precision = 20, scale = 6)
    private BigDecimal held;

    protected StockBalance() {
    }

    public String getFacilityRef() { return facilityRef; }
    public Long getOwnerId() { return ownerId; }
    public String getItemRef() { return itemRef; }
    public String getLocationRef() { return locationRef; }
    public Long getHuId() { return huId; }
    public Long getLotId() { return lotId; }
    public Long getStatusId() { return statusId; }
    public byte[] getStockKey() { return stockKey; }
    public String getBaseUom() { return baseUom; }
    public BigDecimal getOnHand() { return onHand; }
    public BigDecimal getAllocated() { return allocated; }
    public BigDecimal getHeld() { return held; }

    /** On hand that is neither allocated nor held. */
    public BigDecimal available() {
        return onHand.subtract(allocated).subtract(held);
    }

    /** Only the ledger calls this, after checking the result; MySQL checks it again. */
    public void apply(BigDecimal deltaOnHand, BigDecimal deltaAllocated, BigDecimal deltaHeld) {
        this.onHand = onHand.add(deltaOnHand);
        this.allocated = allocated.add(deltaAllocated);
        this.held = held.add(deltaHeld);
    }

    public interface Repository extends GovernedRepository<StockBalance> {

        Optional<StockBalance> findByTenantIdAndStockKey(String tenantId, byte[] stockKey);

        /** Row lock for a posting: concurrent commands on the same balance queue up instead of overwriting each other. */
        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select b from StockBalance b where b.tenantId = :tenantId and b.id in :ids order by b.id")
        List<StockBalance> lockAll(@Param("tenantId") String tenantId, @Param("ids") List<Long> ids);

        /**
         * Creates the balance row for a stock key if it does not exist yet (no-op otherwise). Native so that two
         * commands creating the same balance at once do not fail: the second simply finds the first one's row.
         */
        @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true, clearAutomatically = false)
        @Query(value = """
                INSERT INTO stock_balance (tenant_id, facility_ref, owner_id, item_ref, location_ref, hu_id, lot_id, status_id, stock_key,
                                           base_uom, on_hand, allocated, held, lifecycle_status, created_by, updated_by)
                VALUES (:tenantId, :facility, :ownerId, :item, :location, :huId, :lotId, :statusId, :stockKey, :uom, 0, 0, 0, 'ACTIVE', :by, :by)
                ON DUPLICATE KEY UPDATE id = id""", nativeQuery = true)
        int insertIfAbsent(@Param("tenantId") String tenantId, @Param("facility") String facility, @Param("ownerId") Long ownerId,
                           @Param("item") String item, @Param("location") String location, @Param("huId") Long huId,
                           @Param("lotId") Long lotId, @Param("statusId") Long statusId, @Param("stockKey") byte[] stockKey,
                           @Param("uom") String uom, @Param("by") String by);

        @Query("""
                select b from StockBalance b where b.tenantId = :tenantId
                  and (:facility is null or b.facilityRef = :facility)
                  and (:item is null or b.itemRef = :item)
                  and (:location is null or b.locationRef = :location)
                  and (:ownerId is null or b.ownerId = :ownerId)
                  and (:statusId is null or b.statusId = :statusId)
                  and (:lotId is null or b.lotId = :lotId)
                  and (:huId is null or b.huId = :huId)
                  and (:includeEmpty = true or b.onHand > 0)""")
        Page<StockBalance> search(@Param("tenantId") String tenantId, @Param("facility") String facility, @Param("item") String item,
                                  @Param("location") String location, @Param("ownerId") Long ownerId, @Param("statusId") Long statusId,
                                  @Param("lotId") Long lotId, @Param("huId") Long huId, @Param("includeEmpty") boolean includeEmpty,
                                  Pageable pageable);

        /** Balances that can be reserved: allocatable status, something available. FEFO/FIFO ordering is done by the caller. */
        @Query("""
                select b from StockBalance b where b.tenantId = :tenantId and b.facilityRef = :facility and b.ownerId = :ownerId
                  and b.itemRef = :item and b.onHand - b.allocated - b.held > 0
                  and b.statusId in (select s.id from StockStatus s where s.tenantId = :tenantId and s.allocatable = true and s.lifecycleStatus = com.rollingstone.scm.inventory.model.GovernedEntity.Lifecycle.ACTIVE)""")
        List<StockBalance> allocatable(@Param("tenantId") String tenantId, @Param("facility") String facility,
                                       @Param("ownerId") Long ownerId, @Param("item") String item);

        List<StockBalance> findByTenantIdAndHuId(String tenantId, Long huId);

        List<StockBalance> findByTenantIdAndLotId(String tenantId, Long lotId);

        List<StockBalance> findByTenantIdAndFacilityRefAndLocationRef(String tenantId, String facilityRef, String locationRef);

        List<StockBalance> findByTenantIdAndOwnerIdAndItemRef(String tenantId, Long ownerId, String itemRef);

        List<StockBalance> findByTenantIdAndItemRef(String tenantId, String itemRef);

        List<StockBalance> findByTenantIdAndFacilityRefAndItemRef(String tenantId, String facilityRef, String itemRef);

        @Query("select b from StockBalance b where b.tenantId = :tenantId and b.facilityRef = :facility and b.onHand > 0 order by b.id")
        List<StockBalance> onHandAt(@Param("tenantId") String tenantId, @Param("facility") String facility);

        @Query("""
                select coalesce(sum(b.onHand), 0) from StockBalance b where b.tenantId = :tenantId and b.facilityRef = :facility
                  and b.ownerId = :ownerId and b.itemRef = :item""")
        BigDecimal onHandTotal(@Param("tenantId") String tenantId, @Param("facility") String facility, @Param("ownerId") Long ownerId,
                               @Param("item") String item);

        long countByTenantIdAndStatusIdAndOnHandGreaterThan(String tenantId, Long statusId, BigDecimal zero);

        long countByTenantIdAndOwnerIdAndOnHandGreaterThan(String tenantId, Long ownerId, BigDecimal zero);

        long countByTenantIdAndLotIdAndOnHandGreaterThan(String tenantId, Long lotId, BigDecimal zero);

        long countByTenantIdAndHuIdAndOnHandGreaterThan(String tenantId, Long huId, BigDecimal zero);

        @Query("select count(b) from StockBalance b where b.tenantId = :tenantId and b.onHand > 0")
        long countWithStock(@Param("tenantId") String tenantId);

        @Query("select coalesce(sum(b.onHand), 0), coalesce(sum(b.allocated), 0), coalesce(sum(b.held), 0) from StockBalance b where b.tenantId = :tenantId")
        List<Object[]> totals(@Param("tenantId") String tenantId);
    }
}
