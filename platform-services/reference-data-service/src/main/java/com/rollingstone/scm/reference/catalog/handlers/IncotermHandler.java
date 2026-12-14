package com.rollingstone.scm.reference.catalog.handlers;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import com.rollingstone.scm.reference.catalog.CodedHandler;
import com.rollingstone.scm.reference.catalog.FieldSpec;
import com.rollingstone.scm.reference.catalog.Lookups;
import com.rollingstone.scm.reference.catalog.RefType;
import com.rollingstone.scm.reference.catalog.Requests;
import com.rollingstone.scm.reference.model.Incoterm;

/** ICC Incoterms rules; edition and transport scope are locked once ACTIVE. */
@Component
public class IncotermHandler extends CodedHandler<Incoterm, Requests.IncotermRequest> {

    private final Incoterm.Repository repository;

    public IncotermHandler(Lookups lookups, Incoterm.Repository repository) {
        super(lookups);
        this.repository = repository;
    }

    @Override
    public RefType type() {
        return RefType.INCOTERM;
    }

    @Override
    public Class<Requests.IncotermRequest> requestType() {
        return Requests.IncotermRequest.class;
    }

    @Override
    public Incoterm.Repository repository() {
        return repository;
    }

    @Override
    protected Incoterm newEntity(String tenantId, String code) {
        return new Incoterm(tenantId, code);
    }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.number("editionYear", "Edition", true, "e.g. 2020").locked(),
                FieldSpec.options("transportScope", "Transport", List.of("ANY", "SEA_INLAND_WATERWAY"), "FOB, FAS, CFR and CIF are sea only").locked());
    }

    @Override
    protected void applyFields(Incoterm e, Requests.IncotermRequest r) {
        e.update(r.editionYear(), r.transportScope());
    }

    @Override
    protected void describe(Incoterm e, Map<String, Object> v) {
        v.put("editionYear", e.getEditionYear());
        v.put("transportScope", e.getTransportScope().name());
    }
}
