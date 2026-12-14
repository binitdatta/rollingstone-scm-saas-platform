package com.rollingstone.scm.supplier.catalog.handlers;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.supplier.catalog.MasterType;
import com.rollingstone.scm.supplier.change.BusinessAudit;
import com.rollingstone.scm.supplier.change.ChangeRecorder;
import com.rollingstone.scm.supplier.change.MasterDataService;
import com.rollingstone.scm.supplier.model.Supplier;
import com.rollingstone.scm.supplier.model.Supplier.Qualification;

/**
 * Moves a supplier's qualification status as a consequence of another governed decision, in the same transaction:
 * a qualification approved (QUALIFIED) or rejected (REJECTED), a CRITICAL risk assessment approved (SUSPENDED).
 * The supplier gets its own history entry and a {@code SupplierQualificationChanged} event, so procurement and
 * accounts payable learn about it without asking.
 */
@Component
public class QualificationStatus {

    private final Supplier.Repository suppliers;
    private final ChangeRecorder recorder;
    private final SupplierHandler supplierHandler;

    public QualificationStatus(Supplier.Repository suppliers, ChangeRecorder recorder, @Lazy SupplierHandler supplierHandler) {
        this.suppliers = suppliers;
        this.recorder = recorder;
        this.supplierHandler = supplierHandler;
    }

    public void change(Supplier s, Qualification to, String who, Instant now, String why) {
        Qualification from = s.getQualificationStatus();
        if (from == to) {
            return;
        }
        s.qualify(to);
        s.touch(who, now);
        suppliers.saveAndFlush(s);
        Map<String, Object> change = new LinkedHashMap<>();
        change.put("from", from == null ? null : from.name());
        change.put("to", to.name());
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("qualificationStatus", change);
        recorder.record(MasterType.SUPPLIER, s, s.getCode(), BusinessAudit.Operation.UPDATE, "QualificationChanged", changes, why,
                MasterDataService.redact(supplierHandler, supplierHandler.view(s)));
    }
}
