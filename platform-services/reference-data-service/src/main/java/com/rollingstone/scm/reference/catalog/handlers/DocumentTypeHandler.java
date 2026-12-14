package com.rollingstone.scm.reference.catalog.handlers;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import com.rollingstone.scm.reference.catalog.CodedHandler;
import com.rollingstone.scm.reference.catalog.FieldSpec;
import com.rollingstone.scm.reference.catalog.Lookups;
import com.rollingstone.scm.reference.catalog.RefType;
import com.rollingstone.scm.reference.catalog.Requests;
import com.rollingstone.scm.reference.model.DocumentType;

/** Business document types and their retention period. */
@Component
public class DocumentTypeHandler extends CodedHandler<DocumentType, Requests.DocumentTypeRequest> {

    private final DocumentType.Repository repository;

    public DocumentTypeHandler(Lookups lookups, DocumentType.Repository repository) {
        super(lookups);
        this.repository = repository;
    }

    @Override
    public RefType type() {
        return RefType.DOCUMENT_TYPE;
    }

    @Override
    public Class<Requests.DocumentTypeRequest> requestType() {
        return Requests.DocumentTypeRequest.class;
    }

    @Override
    public DocumentType.Repository repository() {
        return repository;
    }

    @Override
    protected DocumentType newEntity(String tenantId, String code) {
        return new DocumentType(tenantId, code);
    }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(FieldSpec.number("retentionDays", "Retention (days)", false, "Keep documents of this type at least this long; empty = no rule"));
    }

    @Override
    protected void applyFields(DocumentType e, Requests.DocumentTypeRequest r) {
        e.update(r.retentionDays());
    }

    @Override
    protected void describe(DocumentType e, Map<String, Object> v) {
        v.put("retentionDays", e.getRetentionDays());
    }
}
