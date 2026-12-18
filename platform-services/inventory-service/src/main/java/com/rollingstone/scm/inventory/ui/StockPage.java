package com.rollingstone.scm.inventory.ui;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * View model of the generic stock pages (ui/stock-list, ui/stock-detail): tables of cells with optional links,
 * key/value facts, and command forms described as data. The controller turns the same maps the REST API returns into
 * this, so a page never shows something the API would not.
 */
public final class StockPage {

    private StockPage() {
    }

    public record Cell(String text, String link, boolean status) {
        static Cell of(Object value) {
            return new Cell(StockPage.text(value), null, false);
        }
    }

    public record Table(String title, String note, List<String> headers, List<List<Cell>> rows) {
    }

    public record Fact(String label, Cell value) {
    }

    /** One input. type: text, number, datetime, date, select, textarea, hidden, checkbox. */
    public record Field(String name, String label, String type, List<String> options, String value, boolean required, String help) {
        public static Field text(String name, String label, boolean required, String help) {
            return new Field(name, label, "text", List.of(), null, required, help);
        }

        public static Field number(String name, String label, boolean required, String help) {
            return new Field(name, label, "number", List.of(), null, required, help);
        }

        public static Field select(String name, String label, Collection<String> options, boolean required, String help) {
            return new Field(name, label, "select", List.copyOf(options), null, required, help);
        }

        public static Field area(String name, String label, boolean required, String help) {
            return new Field(name, label, "textarea", List.of(), null, required, help);
        }

        public static Field datetime(String name, String label, String help) {
            return new Field(name, label, "datetime", List.of(), null, false, help);
        }

        public static Field date(String name, String label, String help) {
            return new Field(name, label, "date", List.of(), null, false, help);
        }

        public static Field hidden(String name, String value) {
            return new Field(name, null, "hidden", List.of(), value, false, null);
        }

        public Field value(Object v) {
            return new Field(name, label, type, options, v == null ? null : StockPage.text(v), required, help);
        }
    }

    /** A command form. Every one carries a fresh Idempotency-Key: submitting it twice replays the first result. */
    public record Form(String id, String title, String url, String button, String style, String note, List<Field> fields) {
        public static Form of(String id, String title, String url, String button, String style, String note, Field... fields) {
            List<Field> list = new ArrayList<>(List.of(fields));
            list.add(Field.hidden("idem", "ui-" + UUID.randomUUID()));
            return new Form(id, title, url, button, style, note, list);
        }
    }

    /** Filter bar of a list page (GET). */
    public record Filter(String url, List<Field> fields) {
    }

    public static String text(Object v) {
        if (v == null) {
            return "-";
        }
        if (v instanceof BigDecimal d) {
            return d.stripTrailingZeros().toPlainString();
        }
        if (v instanceof Instant i) {
            String s = i.toString();
            return s.length() >= 19 ? s.substring(0, 19).replace('T', ' ') : s;
        }
        if (v instanceof LocalDate d) {
            return d.toString();
        }
        if (v instanceof Map<?, ?> m) {
            return summary(m);
        }
        if (v instanceof Collection<?> c) {
            return c.isEmpty() ? "-" : String.join(", ", c.stream().map(StockPage::text).toList());
        }
        return v.toString();
    }

    /** A nested map in one line: a balance as "COLA-330-CAN lot L-1 AVAILABLE @ WH-... on hand 96", others as k=v. */
    @SuppressWarnings("unchecked")
    public static String summary(Map<?, ?> m) {
        if (m.containsKey("itemCode") && m.containsKey("locationCode") && m.containsKey("onHand")) {
            StringBuilder sb = new StringBuilder();
            sb.append('#').append(m.get("id")).append(' ').append(m.get("itemCode"));
            if (m.get("lotCode") != null) {
                sb.append(" lot ").append(m.get("lotCode"));
            }
            sb.append(' ').append(m.get("statusCode")).append(" @ ").append(m.get("locationCode"));
            if (m.get("lpn") != null) {
                sb.append(" on ").append(m.get("lpn"));
            }
            sb.append(" · on hand ").append(text(m.get("onHand"))).append(", available ").append(text(m.get("available")));
            return sb.toString();
        }
        if (m.containsKey("onHand") && m.containsKey("allocated") && m.containsKey("held") && m.size() == 3) {
            return "on hand " + text(m.get("onHand")) + " · allocated " + text(m.get("allocated")) + " · held " + text(m.get("held"));
        }
        List<String> parts = new ArrayList<>();
        ((Map<Object, Object>) m).forEach((k, v) -> parts.add(k + " " + text(v)));
        return String.join(" · ", parts);
    }

    /** Keys whose values link to the record they name. */
    private static final Map<String, String> LINKS = Map.ofEntries(
            Map.entry("balanceId", "/ui/stock/"),
            Map.entry("transactionNumber", "/ui/transactions/"),
            Map.entry("reverses", "/ui/transactions/"),
            Map.entry("reversalOf", "/ui/transactions/"),
            Map.entry("reversedBy", "/ui/transactions/"),
            Map.entry("allocationKey", "/ui/allocations/"),
            Map.entry("holdNumber", "/ui/holds/"),
            Map.entry("movementNumber", "/ui/movements/"),
            Map.entry("adjustmentNumber", "/ui/adjustments/"),
            Map.entry("planNumber", "/ui/counts/"),
            Map.entry("recallNumber", "/ui/recalls/"),
            Map.entry("runNumber", "/ui/reconciliations/"));

    private static final java.util.Set<String> STATUS_KEYS = java.util.Set.of("status", "type", "holdStatus", "varianceStatus", "serialStatus",
            "huStatus", "decision", "allocationStatus");

    public static Cell cell(String key, Object value) {
        String t = text(value);
        if (value instanceof Map<?, ?> m && m.get("id") != null && m.containsKey("onHand")) {
            return new Cell(t, "/ui/stock/" + m.get("id"), false);
        }
        String base = LINKS.get(key);
        return new Cell(t, base == null || value == null ? null : base + value, STATUS_KEYS.contains(key) && value != null);
    }

    /** A table from rows of maps; columns are the given keys (labels = headers). */
    public static Table table(String title, String note, List<? extends Map<String, ?>> rows, List<String> keys, List<String> headers) {
        List<List<Cell>> out = new ArrayList<>();
        for (Map<String, ?> r : rows) {
            List<Cell> cells = new ArrayList<>();
            for (String k : keys) {
                cells.add(cell(k, r.get(k)));
            }
            out.add(cells);
        }
        return new Table(title, note, headers, out);
    }

    /** A table with the row's own link on the first column. */
    public static Table linked(String title, String note, List<? extends Map<String, ?>> rows, List<String> keys, List<String> headers,
                               java.util.function.Function<Map<String, ?>, String> link) {
        Table t = table(title, note, rows, keys, headers);
        for (int i = 0; i < rows.size(); i++) {
            List<Cell> cells = t.rows().get(i);
            Cell first = cells.getFirst();
            cells.set(0, new Cell(first.text(), link.apply(rows.get(i)), first.status()));
        }
        return t;
    }

    /** The scalar and nested-map entries of a view as facts; lists are left for tables. */
    public static List<Fact> facts(Map<String, Object> view, java.util.Set<String> skip) {
        List<Fact> facts = new ArrayList<>();
        view.forEach((k, v) -> {
            if (skip.contains(k) || v instanceof List<?>) {
                return;
            }
            facts.add(new Fact(label(k), cell(k, v)));
        });
        return facts;
    }

    /** camelCase to words: "allocationKey" -> "Allocation key". */
    public static String label(String key) {
        String s = key.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase(java.util.Locale.ROOT);
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** Auto columns from the first row of a list (nested maps become summaries). */
    @SuppressWarnings("unchecked")
    public static Table auto(String title, String note, Object list) {
        List<Map<String, Object>> rows = list instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
        List<String> keys = rows.isEmpty() ? List.of() : new ArrayList<>(rows.getFirst().keySet());
        return table(title, note, rows, keys, keys.stream().map(StockPage::label).toList());
    }

    public static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
}
