package dev.vexelray.maistro.data;

import dev.vexelray.maistro.author.Author;
import dev.vexelray.maistro.agent.JsonValue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Session data as JSON and back, field by field (nothing reflects): a {@link Change} as a line of {@code data.jsonl},
 * and the {@link SessionData} folded from them as a session's snapshot carries it.
 */
public final class DataCodec {

    private DataCodec() {
    }

    /** {@code c} as a line of the log: only the fields its op uses, so the file reads as what was done. */
    public static JsonValue change(Change c) {
        JsonValue.Obj.Builder b = JsonValue.Obj.builder().put("op", c.op().label());
        if (!c.id().isEmpty()) {
            b.put("id", c.id());
        }
        if (!c.heading().isEmpty()) {
            b.put("heading", c.heading());
        }
        if (!c.text().isEmpty()) {
            b.put("text", c.text());
        }
        if (c.op() == Change.Op.TICK_ITEM || c.op() == Change.Op.RESTORE_ITEM) {
            b.put("done", c.done());
        }
        if (c.position() != Change.END) {
            b.put("position", c.position());
        }
        if (c.undoes() != 0) {
            b.put("undoes", c.undoes());
        }
        return b.put("by", c.by().label()).put("against", c.against()).put("at", c.at()).build();
    }

    /** The change a line says; empty for one whose op this build does not know. */
    public static Optional<Change> change(JsonValue v) {
        return Change.Op.named(v.get("op").asString()).map(op -> new Change(op, v.get("id").asString(),
                v.get("heading").asString(), v.get("text").asString(), v.get("done").asBool(false),
                (int) v.get("position").asLong(Change.END), Author.named(v.get("by").asString()),
                v.get("against").asLong(0), v.get("at").asLong(0), v.get("undoes").asLong(0)));
    }

    /** {@code d} whole: each heading with its items, who changed each last, and the version. */
    public static JsonValue data(SessionData d) {
        List<JsonValue> headings = new ArrayList<>();
        for (SessionData.Heading h : d.headings()) {
            List<JsonValue> items = new ArrayList<>();
            for (SessionData.Item i : h.items()) {
                items.add(JsonValue.Obj.builder()
                        .put("id", i.id())
                        .put("text", i.text())
                        .put("done", i.done())
                        .put("by", i.by().label())
                        .put("changed", i.changed())
                        .put("changedBy", i.changedBy().label())
                        .build());
            }
            headings.add(JsonValue.Obj.builder()
                    .put("id", h.id())
                    .put("name", h.name())
                    .put("items", new JsonValue.Arr(items))
                    .put("changed", h.changed())
                    .put("changedBy", h.changedBy().label())
                    .build());
        }
        List<JsonValue> undo = new ArrayList<>();
        for (SessionData.Step s : d.undoable()) {
            undo.add(step(s));
        }
        JsonValue.Obj.Builder b = JsonValue.Obj.builder().put("version", d.version())
                .put("headings", new JsonValue.Arr(headings)).put("undo", new JsonValue.Arr(undo));
        if (d.undoing() != null) {
            b.put("undoing", step(d.undoing()));
        }
        return b.build();
    }

    private static JsonValue step(SessionData.Step s) {
        List<JsonValue> inverses = new ArrayList<>();
        for (Change c : s.inverses()) {
            inverses.add(change(c));
        }
        List<JsonValue> addedBy = new ArrayList<>();
        for (Map.Entry<String, Author> e : new TreeMap<>(s.addedBy()).entrySet()) {
            addedBy.add(JsonValue.Obj.builder().put("id", e.getKey()).put("by", e.getValue().label()).build());
        }
        return JsonValue.Obj.builder()
                .put("version", s.version())
                .put("what", s.what())
                .put("by", s.by().label())
                .put("inverses", new JsonValue.Arr(inverses))
                .put("addedBy", new JsonValue.Arr(addedBy))
                .build();
    }

    private static SessionData.Step step(JsonValue s) {
        List<Change> inverses = new ArrayList<>();
        for (JsonValue c : s.get("inverses").items()) {
            change(c).ifPresent(inverses::add);
        }
        Map<String, Author> addedBy = new HashMap<>();
        for (JsonValue a : s.get("addedBy").items()) {
            addedBy.put(a.get("id").asString(), Author.named(a.get("by").asString()));
        }
        return new SessionData.Step(s.get("version").asLong(0), s.get("what").asString(),
                Author.named(s.get("by").asString()), inverses, addedBy);
    }

    /** The data {@code v} says; {@link SessionData#START} when it says none (a snapshot from before there was any). */
    public static SessionData data(JsonValue v) {
        if (!v.isObject()) {
            return SessionData.START;
        }
        List<SessionData.Heading> headings = new ArrayList<>();
        for (JsonValue h : v.get("headings").items()) {
            List<SessionData.Item> items = new ArrayList<>();
            for (JsonValue i : h.get("items").items()) {
                items.add(new SessionData.Item(i.get("id").asString(), i.get("text").asString(),
                        i.get("done").asBool(false), Author.named(i.get("by").asString()),
                        i.get("changed").asLong(0), Author.named(i.get("changedBy").asString())));
            }
            headings.add(new SessionData.Heading(h.get("id").asString(), h.get("name").asString(), items,
                    h.get("changed").asLong(0), Author.named(h.get("changedBy").asString())));
        }
        List<SessionData.Step> undo = new ArrayList<>();
        for (JsonValue s : v.get("undo").items()) {
            undo.add(step(s));
        }
        SessionData.Step undoing = v.get("undoing").isObject() ? step(v.get("undoing")) : null;
        return new SessionData(headings, v.get("version").asLong(0), undo, undoing);
    }
}
