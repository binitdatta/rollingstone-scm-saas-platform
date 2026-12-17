package com.rollingstone.scm.store.catalog.handlers;

import java.util.Locale;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.store.common.error.ApiException;
import com.rollingstone.scm.store.model.GovernedEntity;
import com.rollingstone.scm.store.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.store.model.RetailStore;
import com.rollingstone.scm.store.model.StoreCluster;
import com.rollingstone.scm.store.model.StoreDepartment;
import com.rollingstone.scm.store.model.StoreFormat;
import com.rollingstone.scm.store.model.StoreShelf;
import com.rollingstone.scm.store.model.StoreStorageArea;

/**
 * Resolves the references between store records: a code in a request to the record (rejecting unknown and ARCHIVED
 * ones with 422), and an id back to the code a view shows. Areas, departments and shelves are coded within their store.
 */
@Component
public class StoreRefs {

    private final RetailStore.Repository stores;
    private final StoreFormat.Repository formats;
    private final StoreCluster.Repository clusters;
    private final StoreDepartment.Repository departments;
    private final StoreStorageArea.Repository areas;
    private final StoreShelf.Repository shelves;

    public StoreRefs(RetailStore.Repository stores, StoreFormat.Repository formats, StoreCluster.Repository clusters,
                     StoreDepartment.Repository departments, StoreStorageArea.Repository areas, StoreShelf.Repository shelves) {
        this.stores = stores;
        this.formats = formats;
        this.clusters = clusters;
        this.departments = departments;
        this.areas = areas;
        this.shelves = shelves;
    }

    // ------------------------------------------------------------------ in: code -> record

    public RetailStore store(String tenantId, String code) {
        return usable(stores.findByTenantIdAndStoreCode(tenantId, norm(code)), "storeCode", "no store " + code);
    }

    public StoreFormat format(String tenantId, String code) {
        return usable(formats.findByTenantIdAndCode(tenantId, norm(code)), "formatCode", "no store format " + code);
    }

    public StoreCluster cluster(String tenantId, String code) {
        return usable(clusters.findByTenantIdAndCode(tenantId, norm(code)), "clusterCode", "no store cluster " + code);
    }

    public StoreDepartment department(RetailStore s, String code) {
        return usable(departments.findByTenantIdAndStoreIdAndCode(s.getTenantId(), s.getId(), norm(code)), "departmentCode",
                "store " + s.getStoreCode() + " has no department " + code);
    }

    public StoreStorageArea area(RetailStore s, String code, String field) {
        return usable(areas.findByTenantIdAndStoreIdAndCode(s.getTenantId(), s.getId(), norm(code)), field,
                "store " + s.getStoreCode() + " has no storage area " + code);
    }

    public StoreShelf shelf(RetailStore s, String code) {
        return usable(shelves.findByTenantIdAndStoreIdAndShelfCode(s.getTenantId(), s.getId(), norm(code)), "shelfCode",
                "store " + s.getStoreCode() + " has no shelf " + code);
    }

    // ------------------------------------------------------------------ out: id -> record / code

    public RetailStore storeById(Long id) { return stores.findById(id).orElseThrow(); }
    public StoreFormat formatById(Long id) { return formats.findById(id).orElseThrow(); }
    public StoreCluster clusterById(Long id) { return clusters.findById(id).orElseThrow(); }
    public StoreStorageArea areaById(Long id) { return areas.findById(id).orElseThrow(); }
    public StoreShelf shelfById(Long id) { return shelves.findById(id).orElseThrow(); }
    public Optional<StoreDepartment> departmentById(Long id) { return id == null ? Optional.empty() : departments.findById(id); }

    public String storeCode(Long id) { return id == null ? null : stores.findById(id).map(RetailStore::getStoreCode).orElse("#" + id); }
    public String formatCode(Long id) { return id == null ? null : formats.findById(id).map(StoreFormat::getCode).orElse("#" + id); }
    public String clusterCode(Long id) { return id == null ? null : clusters.findById(id).map(StoreCluster::getCode).orElse("#" + id); }
    public String areaCode(Long id) { return id == null ? null : areas.findById(id).map(StoreStorageArea::getCode).orElse("#" + id); }
    public String departmentCode(Long id) { return id == null ? null : departments.findById(id).map(StoreDepartment::getCode).orElse("#" + id); }
    public String shelfCode(Long id) { return id == null ? null : shelves.findById(id).map(StoreShelf::getShelfCode).orElse("#" + id); }

    // ------------------------------------------------------------------ helpers

    public static ApiException unknown(String field, String why) {
        return new ApiException.BusinessRule("UNKNOWN_REFERENCE", field + ": " + why);
    }

    private static <E extends GovernedEntity> E usable(Optional<E> found, String field, String missing) {
        E e = found.orElseThrow(() -> unknown(field, missing + " in this tenant"));
        if (e.getLifecycleStatus() == Lifecycle.ARCHIVED) {
            throw new ApiException.BusinessRule("REFERENCE_ARCHIVED", field + ": " + e.getClass().getSimpleName() + " #" + e.getId() + " is archived");
        }
        return e;
    }

    static String norm(String code) {
        return code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
    }
}
