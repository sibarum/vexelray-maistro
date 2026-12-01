package dev.vexelray.maistro.session;

import dev.vexelray.maistro.agent.Json;
import dev.vexelray.maistro.agent.JsonException;
import dev.vexelray.maistro.agent.JsonValue;
import dev.vexelray.maistro.archive.ConversationCodec;
import dev.vexelray.maistro.data.DataCodec;

import java.util.ArrayList;
import java.util.List;

/**
 * A {@link SessionState} as JSON and back, live state and all: the snapshot a session host sends a window that
 * attaches ({@code Up.Snapshot}). Unlike a saved conversation ({@link ConversationCodec}, whose pieces it reuses), it
 * keeps what only a running session has: what each strand's agent is doing and whether it is mid-turn, a reply still
 * streaming, an ask still waiting on an answer, with its offers and the ids an answer names, and the session's data,
 * which is kept in a log of its own. Written field by
 * field: nothing reflects.
 */
public final class SessionCodec {

    /** Written into every snapshot, so a window from another build can tell which shape it is reading. */
    public static final int FORMAT = 1;

    private SessionCodec() {
    }

    public static String encode(SessionState s) {
        List<JsonValue> strands = new ArrayList<>();
        for (Strand x : s.strands()) {
            strands.add(JsonValue.Obj.builder()
                    .put("id", x.id())
                    .put("from", x.from())
                    .put("label", x.label())
                    .put("activity", x.activity())
                    .put("busy", x.busy())
                    .put("agent", ConversationCodec.agent(x.agent().saved()))
                    .put("transcript", ConversationCodec.transcript(x.transcript(), true))
                    .put("map", ConversationCodec.map(x.graph(), java.util.Map.of(), 0))
                    .put("news", JsonValue.Arr.ofStrings(x.news()))
                    .build());
        }
        return JsonValue.Obj.builder()
                .put("format", FORMAT)
                .put("id", s.meta().id())
                .put("title", s.meta().title())
                .put("started", s.meta().started())
                .put("strands", new JsonValue.Arr(strands))
                .put("map", ConversationCodec.map(s.map().graph(), s.map().positions(), s.map().turn()))
                .put("assets", ConversationCodec.assets(s.assets()))
                .put("data", DataCodec.data(s.data()))
                .put("fork", JsonValue.Obj.builder().put("state", s.fork().state()).put("detail", s.fork().detail())
                        .put("runs", s.fork().runs()).put("cost", s.fork().cost()).put("on", s.fork().on())
                        .put("behind", s.fork().behind()).build())
                .put("compaction", ConversationCodec.compaction(s.compaction()))
                .build()
                .toJson();
    }

    /** @throws IllegalArgumentException if {@code json} is not JSON, names no conversation, or has no main strand */
    public static SessionState decode(String json) {
        JsonValue v;
        try {
            v = Json.parse(json);
        } catch (JsonException e) {
            throw new IllegalArgumentException("not JSON: " + e.getMessage(), e);
        }
        String id = v.get("id").asString();
        if (id.isBlank()) {
            throw new IllegalArgumentException("no conversation id");
        }
        List<Strand> strands = new ArrayList<>();
        for (JsonValue x : v.get("strands").items()) {
            strands.add(new Strand(x.get("id").asString(), x.get("from").asString(), x.get("label").asString(),
                    ConversationCodec.transcript(x.get("transcript"), true), x.get("activity").asString(),
                    x.get("busy").asBool(false), AgentInfo.of(ConversationCodec.agent(x.get("agent"))),
                    ConversationCodec.graph(x.get("map")), ConversationCodec.strings(x.get("news"))));
        }
        if (strands.isEmpty() || !strands.getFirst().id().equals(SessionState.MAIN)) {
            throw new IllegalArgumentException("no main strand");
        }
        JsonValue m = v.get("map");
        return new SessionState(new Meta(id, v.get("title").asString(), v.get("started").asLong(0)), strands,
                new MapState(ConversationCodec.graph(m), ConversationCodec.positions(m.get("positions")),
                        (int) m.get("turn").asLong(0)), ConversationCodec.assets(v.get("assets")),
                DataCodec.data(v.get("data")), new Forking(v.get("fork").get("state").asString(),
                v.get("fork").get("detail").asString(), (int) v.get("fork").get("runs").asLong(0),
                v.get("fork").get("cost").asDouble(0), v.get("fork").get("on").asBool(true),
                (int) v.get("fork").get("behind").asLong(0)), ConversationCodec.compaction(v.get("compaction")));
    }
}
