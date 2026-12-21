package com.rollingstone.scm.warehouseoutbound.catalog;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.warehouseoutbound.common.error.ApiException;
import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;

/** Finds the handler of a master data type (by enum or by REST collection name). */
@Component
public class HandlerRegistry {

    private final Map<MasterType, TypeHandler<?, ?>> handlers = new EnumMap<>(MasterType.class);

    public HandlerRegistry(List<TypeHandler<?, ?>> all) {
        all.forEach(h -> handlers.put(h.type(), h));
        for (MasterType t : MasterType.values()) {
            if (!handlers.containsKey(t)) {
                throw new IllegalStateException("No handler for master data type " + t);
            }
        }
    }

    @SuppressWarnings("unchecked")
    public <E extends GovernedEntity, R> TypeHandler<E, R> get(MasterType type) {
        return (TypeHandler<E, R>) handlers.get(type);
    }

    public MasterType byPath(String collection) {
        return MasterType.byPath(collection).orElseThrow(() -> new ApiException.NotFound("Reference type", collection));
    }

    public MasterType byName(String name) {
        for (MasterType t : MasterType.values()) {
            if (t.name().equalsIgnoreCase(name) || t.path().equalsIgnoreCase(name)) {
                return t;
            }
        }
        return null;
    }
}
