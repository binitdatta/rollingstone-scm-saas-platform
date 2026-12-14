package com.rollingstone.scm.item.catalog.handlers;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.item.catalog.CodedHandler;
import com.rollingstone.scm.item.catalog.DetailHandler;
import com.rollingstone.scm.item.catalog.FieldSpec;
import com.rollingstone.scm.item.catalog.Lookups;
import com.rollingstone.scm.item.catalog.MasterType;
import com.rollingstone.scm.item.catalog.Requests;
import com.rollingstone.scm.item.common.error.ApiException;
import com.rollingstone.scm.item.model.*;
import com.rollingstone.scm.item.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.item.remote.OwnerServices;
import com.rollingstone.scm.item.remote.OwnerServices.Ref;

/**
 * A document about an item kept in object storage: the key and the SHA-256 of the file (so a swapped file is noticed).
 * The document type is checked with reference-data-service. An already expired document cannot be registered.
 */
@Component
public class ItemDocumentHandler extends DetailHandler<ItemDocument, Requests.ItemDocumentRequest> {

    private final ItemDocument.Repository repository;
    private final Item.Repository items;
    private final OwnerServices owners;
    private final java.time.Clock clock;

    public ItemDocumentHandler(Lookups lookups, ItemDocument.Repository repository, Item.Repository items, OwnerServices owners, java.time.Clock clock) {
        super(lookups);
        this.repository = repository;
        this.items = items;
        this.owners = owners;
        this.clock = clock;
    }

    @Override public MasterType type() { return MasterType.ITEM_DOCUMENT; }
    @Override public Class<Requests.ItemDocumentRequest> requestType() { return Requests.ItemDocumentRequest.class; }
    @Override public ItemDocument.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("itemCode", "Item", MasterType.ITEM, null).fixed(),
                FieldSpec.text("documentType", "Document type", true, "From reference data: SDS (safety data sheet), CERT_OF_ORIGIN ..."),
                FieldSpec.text("objectKey", "Object storage key", true, "e.g. items/PAINT-WHITE-1L/sds-2026.pdf"),
                FieldSpec.text("sha256", "SHA-256", true, "64 hex characters (shasum -a 256 file)"),
                FieldSpec.of("expiresOn", "Expires on", "DATE", false, "Empty when it does not expire"));
    }

    @Override
    public ItemDocument create(String tenantId, Requests.ItemDocumentRequest r) {
        ItemDocument d = new ItemDocument(tenantId);
        fill(d, r);
        return d;
    }

    @Override
    public void apply(ItemDocument d, Requests.ItemDocumentRequest r) {
        fill(d, r);
    }

    private void fill(ItemDocument d, Requests.ItemDocumentRequest r) {
        Item item = lookups.require(items, d.getTenantId(), r.itemCode(), MasterType.ITEM, "itemCode");
        if (r.expiresOn() != null && !r.expiresOn().equals(d.getExpiresOn()) && !r.expiresOn().isAfter(java.time.LocalDate.now(clock))) {
            throw new ApiException.BusinessRule("DOCUMENT_EXPIRED", "expiresOn " + r.expiresOn() + " is not in the future; register the current version of the document");
        }
        if (!r.documentType().equals(d.getDocumentType())) {
            owners.requireActive(d.getTenantId(), List.of(Ref.documentType(r.documentType(), "documentType")));
        }
        d.update(item.getId(), r.documentType(), r.objectKey(), java.util.HexFormat.of().parseHex(r.sha256().toLowerCase(java.util.Locale.ROOT)), r.expiresOn());
    }

    @Override
    protected void describe(ItemDocument d, Map<String, Object> v) {
        v.put("itemCode", lookups.code(items, d.getItemId()));
        v.put("documentType", d.getDocumentType());
        v.put("objectKey", d.getObjectKey());
        v.put("sha256", d.getSha256() == null ? null : java.util.HexFormat.of().formatHex(d.getSha256()));
        v.put("expiresOn", d.getExpiresOn());
    }

    @Override
    public List<GovernedEntity> parents(ItemDocument d) {
        return List.of(items.findById(d.getItemId()).orElseThrow());
    }

    @Override
    public String summary(ItemDocument d) {
        return lookups.code(items, d.getItemId()) + " " + d.getDocumentType() + " " + d.getObjectKey();
    }
}
