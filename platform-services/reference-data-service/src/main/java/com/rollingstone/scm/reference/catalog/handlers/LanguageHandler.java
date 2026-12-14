package com.rollingstone.scm.reference.catalog.handlers;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;
import com.rollingstone.scm.reference.catalog.CodedHandler;
import com.rollingstone.scm.reference.catalog.FieldSpec;
import com.rollingstone.scm.reference.catalog.Lookups;
import com.rollingstone.scm.reference.catalog.RefType;
import com.rollingstone.scm.reference.catalog.Requests;
import com.rollingstone.scm.reference.common.error.ApiException;
import com.rollingstone.scm.reference.model.Language;

/** Languages by BCP 47 tag; the tag must be well-formed (en-US, de-DE, zh-Hans-CN). */
@Component
public class LanguageHandler extends CodedHandler<Language, Requests.LanguageRequest> {

    private final Language.Repository repository;

    public LanguageHandler(Lookups lookups, Language.Repository repository) {
        super(lookups);
        this.repository = repository;
    }

    @Override
    public RefType type() {
        return RefType.LANGUAGE;
    }

    @Override
    public Class<Requests.LanguageRequest> requestType() {
        return Requests.LanguageRequest.class;
    }

    @Override
    public Language.Repository repository() {
        return repository;
    }

    @Override
    protected Language newEntity(String tenantId, String code) {
        return new Language(tenantId, code);
    }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(FieldSpec.text("localeTag", "Locale tag (BCP 47)", true, "e.g. en-US, de-DE").locked());
    }

    @Override
    protected void applyFields(Language e, Requests.LanguageRequest r) {
        Locale locale = Locale.forLanguageTag(r.localeTag());
        if (locale.getLanguage().isEmpty() || !locale.toLanguageTag().equalsIgnoreCase(r.localeTag())) {
            throw new ApiException.BusinessRule("INVALID_LOCALE_TAG", "'" + r.localeTag() + "' is not a well-formed BCP 47 language tag");
        }
        String tag = locale.toLanguageTag();
        unique(repository.findByTenantIdAndLocaleTag(e.getTenantId(), tag), e, "localeTag", tag);
        e.update(tag);
    }

    @Override
    protected void describe(Language e, Map<String, Object> v) {
        v.put("localeTag", e.getLocaleTag());
    }
}
