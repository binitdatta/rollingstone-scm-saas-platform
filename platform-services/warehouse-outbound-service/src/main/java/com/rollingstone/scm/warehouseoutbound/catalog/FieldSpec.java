package com.rollingstone.scm.warehouseoutbound.catalog;

import java.util.List;

/**
 * Describes one field of a master data type, for the generic UI forms and for {@code GET /api/v1/catalog}.
 *
 * @param name             JSON property in requests and views
 * @param label            human label
 * @param kind             TEXT, NUMBER, DECIMAL, BOOLEAN, REF (code of another type), ENUM, DATETIME, TIMEZONE
 * @param required         must be present on create
 * @param ref              for REF: the referenced type
 * @param options          for ENUM: allowed values
 * @param lockedWhenActive cannot change once the record is ACTIVE (other services rely on it): deactivate and
 *                         create a new record instead
 * @param immutable        can never change after create
 * @param help             one-line hint shown under the input
 */
public record FieldSpec(String name, String label, String kind, boolean required, MasterType ref, List<String> options,
                        boolean lockedWhenActive, boolean immutable, String help) {

    public static FieldSpec text(String name, String label, boolean required, String help) {
        return new FieldSpec(name, label, "TEXT", required, null, List.of(), false, false, help);
    }

    public static FieldSpec number(String name, String label, boolean required, String help) {
        return new FieldSpec(name, label, "NUMBER", required, null, List.of(), false, false, help);
    }

    public static FieldSpec decimal(String name, String label, boolean required, String help) {
        return new FieldSpec(name, label, "DECIMAL", required, null, List.of(), false, false, help);
    }

    public static FieldSpec bool(String name, String label, String help) {
        return new FieldSpec(name, label, "BOOLEAN", false, null, List.of(), false, false, help);
    }

    public static FieldSpec ref(String name, String label, MasterType ref, String help) {
        return new FieldSpec(name, label, "REF", true, ref, List.of(), false, false, help);
    }

    public static FieldSpec options(String name, String label, List<String> options, String help) {
        return new FieldSpec(name, label, "ENUM", true, null, options, false, false, help);
    }

    public static FieldSpec of(String name, String label, String kind, boolean required, String help) {
        return new FieldSpec(name, label, kind, required, null, List.of(), false, false, help);
    }

    /** JSON object (shown as a text area in the UI). */
    public static FieldSpec json(String name, String label, String help) {
        return new FieldSpec(name, label, "JSON", false, null, List.of(), false, false, help);
    }

    /** Same field, but it may be left empty. */
    public FieldSpec optional() {
        return new FieldSpec(name, label, kind, false, ref, options, lockedWhenActive, immutable, help);
    }

    public FieldSpec locked() {
        return new FieldSpec(name, label, kind, required, ref, options, true, immutable, help);
    }

    public FieldSpec fixed() {
        return new FieldSpec(name, label, kind, required, ref, options, lockedWhenActive, true, help);
    }
}
