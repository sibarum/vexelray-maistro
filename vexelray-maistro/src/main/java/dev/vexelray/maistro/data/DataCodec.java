package dev.vexelray.maistro.data;

import dev.vexelray.maistro.agent.JsonValue;
import dev.vexelray.maistro.assets.Asset;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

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
        if (c.op() == Change.Op.TICK_ITEM) {
            b.put("done", c.done());
        }
        if (c.position() != Change.END) {
            b.put("position", c.position());
        }
        return b.put("by", c.by().label()).put("against", c.against()).put("at", c.at()).build();
    }

    /** The change a line says; empty for one whose op this build does not know. */
    public static Optional<Change> change(JsonValue v) {
        return Change.Op.named(v.get("op").asString()).map(op -> new Change(op, v.get("id").asString(),
                v.get("heading").asString(), v.get("text").asString(), v.get("done").asBool(false),
                (int) v.get("position").asLong(Change.END), Asset.By.named(v.get("by").asString()),
                v.get("against").asLong(0), v.get("at").asLong(0)));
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
        return JsonValue.Obj.builder().put("version", d.version()).put("headings", new JsonValue.Arr(headings))
                .build();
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
                        i.get("done").asBool(false), Asset.By.named(i.get("by").asString()),
                        i.get("changed").asLong(0), Asset.By.named(i.get("changedBy").asString())));
            }
            headings.add(new SessionData.Heading(h.get("id").asString(), h.get("name").asString(), items,
                    h.get("changed").asLong(0), Asset.By.named(h.get("changedBy").asString())));
        }
        return new SessionData(headings, v.get("version").asLong(0));
    }
}
