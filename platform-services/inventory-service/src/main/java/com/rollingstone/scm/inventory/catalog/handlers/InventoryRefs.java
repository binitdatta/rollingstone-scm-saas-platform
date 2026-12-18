package com.rollingstone.scm.inventory.catalog.handlers;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.inventory.model.HandlingUnit;
import com.rollingstone.scm.inventory.model.InventoryLot;
import com.rollingstone.scm.inventory.model.InventoryOwner;
import com.rollingstone.scm.inventory.model.StockStatus;

/**
 * Resolves the setup records stock refers to, by code on the way in and back to codes on the way out. Used by the
 * setup handlers and by every stock command, so the rules (ARCHIVED is gone, only ACTIVE may take new stock) are the
 * same everywhere.
 */
@Component
public class InventoryRefs {

    private final InventoryOwner.Repository owners;
    private final StockStatus.Repository statuses;
    private final InventoryLot.Repository lots;
    private final HandlingUnit.Repository units;

    public InventoryRefs(InventoryOwner.Repository owners, StockStatus.Repository statuses, InventoryLot.Repository lots,
                         HandlingUnit.Repository units) {
        this.owners = owners;
        this.statuses = statuses;
        this.lots = lots;
        this.units = units;
    }

    public static String norm(String code) {
        return code == null || code.isBlank() ? null : code.trim().toUpperCase(Locale.ROOT);
    }

    public static String trim(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /** An owner that exists and is not archived (setup records may point at a DRAFT owner). */
    public InventoryOwner owner(String tenantId, String code, String field) {
        String c = norm(code);
        InventoryOwner o = c == null ? null : owners.findByTenantIdAndOwnerCode(tenantId, c).orElse(null);
        if (o == null) {
            throw new ApiException.BusinessRule("UNKNOWN_OWNER", field + ": there is no inventory owner '" + code + "' in this tenant");
        }
        if (o.getLifecycleStatus() == Lifecycle.ARCHIVED) {
            throw new ApiException.BusinessRule("REFERENCE_ARCHIVED", field + ": inventory owner '" + c + "' is archived");
        }
        return o;
    }

    /** An owner whose stock may move: ACTIVE. With {@code receiving}, also OPEN (BLOCKED owners take no new stock). */
    public InventoryOwner activeOwner(String tenantId, String code, String field, boolean receiving) {
        InventoryOwner o = owner(tenantId, code, field);
        if (!o.isActive()) {
            throw new ApiException.BusinessRule("OWNER_NOT_ACTIVE", field + ": inventory owner '" + o.getOwnerCode() + "' is "
                    + o.getLifecycleStatus() + "; it must be approved (ACTIVE) first");
        }
        if (receiving && InventoryOwner.BLOCKED.equals(o.getStatus())) {
            throw new ApiException.BusinessRule("OWNER_BLOCKED", field + ": inventory owner '" + o.getOwnerCode()
                    + "' is BLOCKED and takes no new stock");
        }
        return o;
    }

    /** An ACTIVE stock status (default AVAILABLE). */
    public StockStatus activeStatus(String tenantId, String code, String field) {
        String c = code == null || code.isBlank() ? StockStatus.AVAILABLE : norm(code);
        StockStatus s = statuses.findByTenantIdAndStatusCode(tenantId, c).orElse(null);
        if (s == null) {
            throw new ApiException.BusinessRule("UNKNOWN_STOCK_STATUS", field + ": there is no stock status '" + c + "' in this tenant");
        }
        if (!s.isActive()) {
            throw new ApiException.BusinessRule("STOCK_STATUS_NOT_ACTIVE", field + ": stock status '" + c + "' is " + s.getLifecycleStatus());
        }
        return s;
    }

    /** The handling unit with this LPN in the facility, ACTIVE. */
    public HandlingUnit activeUnit(String tenantId, String facility, String lpn, String field) {
        HandlingUnit u = units.findByTenantIdAndFacilityRefAndLpn(tenantId, facility, lpn.trim()).orElse(null);
        if (u == null) {
            throw new ApiException.BusinessRule("UNKNOWN_HANDLING_UNIT", field + ": there is no handling unit '" + lpn + "' in " + facility);
        }
        if (!u.isActive()) {
            throw new ApiException.BusinessRule("HANDLING_UNIT_NOT_ACTIVE", field + ": handling unit '" + lpn + "' is " + u.getLifecycleStatus());
        }
        return u;
    }

    // ------------------------------------------------------------------ id -> code, for views (cached per call site)

    /** Small per-request cache: views of many balances resolve the same few owners and statuses. */
    public Names names() {
        return new Names();
    }

    public final class Names {
        private final Map<Long, String> ownerCodes = new ConcurrentHashMap<>();
        private final Map<Long, String> statusCodes = new ConcurrentHashMap<>();
        private final Map<Long, InventoryLot> lotById = new ConcurrentHashMap<>();
        private final Map<Long, String> lpns = new ConcurrentHashMap<>();

        public String owner(Long id) {
            return id == null ? null : ownerCodes.computeIfAbsent(id, k -> owners.findById(k).map(InventoryOwner::getOwnerCode).orElse("#" + k));
        }

        public String status(Long id) {
            return id == null ? null : statusCodes.computeIfAbsent(id, k -> statuses.findById(k).map(StockStatus::getStatusCode).orElse("#" + k));
        }

        public InventoryLot lot(Long id) {
            return id == null ? null : lotById.computeIfAbsent(id, k -> lots.findById(k).orElse(null));
        }

        public String lotCode(Long id) {
            InventoryLot l = lot(id);
            return l == null ? null : l.getLotCode();
        }

        public String lpn(Long id) {
            return id == null ? null : lpns.computeIfAbsent(id, k -> units.findById(k).map(HandlingUnit::getLpn).orElse("#" + k));
        }
    }

    static <E extends GovernedEntity> E notArchived(E e, String field, String what) {
        if (e.getLifecycleStatus() == Lifecycle.ARCHIVED) {
            throw new ApiException.BusinessRule("REFERENCE_ARCHIVED", field + ": " + what + " is archived");
        }
        return e;
    }
}
