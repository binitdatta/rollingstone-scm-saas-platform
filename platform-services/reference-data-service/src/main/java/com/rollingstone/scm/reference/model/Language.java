package com.rollingstone.scm.reference.model;

import java.util.Optional;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A language/locale offered for documents, labels and the user interface (BCP 47 tag). */
@Entity
@Table(name = "`language`")
public class Language extends CodedEntity {

    @Column(name = "locale_tag", nullable = false, length = 35)
    private String localeTag;

    protected Language() {
    }

    public Language(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(String localeTag) {
        this.localeTag = localeTag;
    }

    public String getLocaleTag() { return localeTag; }

    public interface Repository extends CodedRepository<Language> {
        Optional<Language> findByTenantIdAndLocaleTag(String tenantId, String localeTag);
    }
}
