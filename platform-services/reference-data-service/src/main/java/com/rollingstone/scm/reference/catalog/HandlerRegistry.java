package com.rollingstone.scm.reference.catalog;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.reference.common.error.ApiException;
import com.rollingstone.scm.reference.model.GovernedEntity;

/** Finds the handler of a reference type (by enum or by REST collection name). */
@Component
public class HandlerRegistry {

    private final Map<RefType, ReferenceHandler<?, ?>> handlers = new EnumMap<>(RefType.class);

    public HandlerRegistry(List<ReferenceHandler<?, ?>> all) {
        all.forEach(h -> handlers.put(h.type(), h));
        for (RefType t : RefType.values()) {
            if (!handlers.containsKey(t)) {
                throw new IllegalStateException("No handler for reference type " + t);
            }
        }
    }

    @SuppressWarnings("unchecked")
    public <E extends GovernedEntity, R> ReferenceHandler<E, R> get(RefType type) {
        return (ReferenceHandler<E, R>) handlers.get(type);
    }

    public RefType byPath(String collection) {
        return RefType.byPath(collection).orElseThrow(() -> new ApiException.NotFound("Reference type", collection));
    }

    public RefType byName(String name) {
        for (RefType t : RefType.values()) {
            if (t.name().equalsIgnoreCase(name) || t.path().equalsIgnoreCase(name)) {
                return t;
            }
        }
        return null;
    }
}
