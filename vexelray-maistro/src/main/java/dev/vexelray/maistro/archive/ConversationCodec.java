package dev.vexelray.maistro.archive;

import dev.vexelray.maistro.author.Author;
import dev.vexelray.maistro.agent.Compaction;
import dev.vexelray.maistro.agent.Json;
import dev.vexelray.maistro.assets.Asset;
import dev.vexelray.maistro.assets.Assets;
import dev.vexelray.maistro.agent.JsonException;
import dev.vexelray.maistro.agent.JsonValue;
import dev.vexelray.maistro.chat.Transcript;
import dev.vexelray.maistro.chat.Turn;
import dev.vexelray.maistro.map.Carve;
import dev.vexelray.maistro.map.Edge;
import dev.vexelray.maistro.map.Kind;
import dev.vexelray.maistro.map.Layout;
import dev.vexelray.maistro.map.MapGraph;
import dev.vexelray.maistro.map.Node;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A {@link Conversation} as JSON and back, written out field by field: nothing reflects, so the native image needs no
 * metadata for it.
 *
 * <h2>Reading is forgiving, within reason</h2>
 *
 * <p>A file is the application's own, but it may be from an older build or cut short by a crash. A missing field
 * reads as its default, an edge or node that does not hold together is skipped, and only a file that is not JSON
 * or has no id is refused, with an {@link IllegalArgumentException} saying why. Nothing comes back live: a turn
 * saved mid-stream is finished, and an ask nobody answered has lapsed, because the process it waited on is gone.
 */
public final class ConversationCodec {

    /** Written into every file, so a later build can tell which shape it is reading. */
    /**
     * 2 added {@code branches}; a file of format 1 has none, and reads as a conversation without branches. 3 added
     * {@code assets}; a file of an earlier format has none. 4 added {@code keepLists}; a file of an earlier format
     * keeps its lists current, as every conversation did then. 5 added {@code compaction}; a file of an earlier
     * format compacts as Claude Code does by itself.
     */
    public static final int FORMAT = 5;

    private ConversationCodec() {
    }

    public static String encode(Conversation c) {
        List<JsonValue> branches = new ArrayList<>();
        for (Conversation.Branch b : c.branches()) {
            branches.add(JsonValue.Obj.builder()
                    .put("id", b.id())
                    .put("from", b.from())
                    .put("label", b.label())
                    .put("agent", agent(b.agent()))
                    .put("transcript", transcript(b.transcript()))
                    .put("map", map(b.graph(), Map.of(), 0))
                    .build());
        }
        return JsonValue.Obj.builder()
                .put("format", FORMAT)
                .put("id", c.id())
                .put("title", c.title())
                .put("started", c.started())
                .put("saved", c.saved())
                .put("agent", agent(c.agent()))
                .put("transcript", transcript(c.transcript()))
                .put("map", map(c.graph(), c.positions(), c.mindTurn()))
                .put("branches", new JsonValue.Arr(branches))
                .put("news", JsonValue.Arr.ofStrings(c.news()))
                .put("assets", assets(c.assets()))
                .put("keepLists", c.keepLists())
                .put("compaction", compaction(c.compaction()))
                .build()
                .toJson();
    }

    public static List<String> strings(JsonValue v) {
        List<String> out = new ArrayList<>();
        for (JsonValue s : v.items()) {
            out.add(s.asString());
        }
        return out;
    }

    public static JsonValue agent(Conversation.Agent a) {
        return JsonValue.Obj.builder()
                .put("sessionId", a.sessionId())
                .put("model", a.model())
                .put("cwd", a.cwd())
                .put("costUsd", a.costUsd())
                .put("turns", a.turns())
                .put("inputTokens", a.inputTokens())
                .put("outputTokens", a.outputTokens())
                .build();
    }

    public static Conversation.Agent agent(JsonValue a) {
        return new Conversation.Agent(a.get("sessionId").asString(), a.get("model").asString(),
                a.get("cwd").asString(), a.get("costUsd").asDouble(0), (int) a.get("turns").asLong(0),
                a.get("inputTokens").asLong(0), a.get("outputTokens").asLong(0));
    }

    /** @throws IllegalArgumentException if {@code json} is not JSON, or names no conversation id */
    public static Conversation decode(String json) {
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
        JsonValue m = v.get("map");
        List<Conversation.Branch> branches = new ArrayList<>();
        for (JsonValue b : v.get("branches").items()) {
            try {
                branches.add(new Conversation.Branch(b.get("id").asString(), b.get("from").asString(),
                        b.get("label").asString(), agent(b.get("agent")), transcript(b.get("transcript")),
                        graph(b.get("map"))));
            } catch (IllegalArgumentException skipped) {
                // a branch with no id or no node to start from; the rest of the conversation still loads
            }
        }
        return new Conversation(id, v.get("title").asString(), v.get("started").asLong(0), v.get("saved").asLong(0),
                agent(v.get("agent")), transcript(v.get("transcript")), graph(m), positions(m.get("positions")),
                (int) m.get("turn").asLong(0), branches, strings(v.get("news")), assets(v.get("assets")),
                v.get("keepLists").asBool(true), compaction(v.get("compaction")));
    }

    // ---- the compaction ---------------------------------------------------------------------------------------------

    /** {@code c} as JSON; what its summary keeps only when that is not {@link Compaction#KEEP}. */
    public static JsonValue compaction(Compaction c) {
        JsonValue.Obj.Builder b = JsonValue.Obj.builder().put("auto", c.auto()).put("percent", c.percent())
                .put("window", c.window());
        if (!c.keep().equals(Compaction.KEEP)) {
            b.put("keep", c.keep());
        }
        return b.build();
    }

    /** As {@link #compaction(Compaction)} wrote it; {@link Compaction#CLAUDE_CODE} where it says nothing. */
    public static Compaction compaction(JsonValue v) {
        if (!v.isObject()) {
            return Compaction.CLAUDE_CODE;
        }
        JsonValue keep = v.get("keep");
        return new Compaction(v.get("auto").asBool(true), (int) v.get("percent").asLong(0), v.get("window").asLong(0),
                keep.isString() ? keep.asString() : Compaction.KEEP);
    }

    // ---- the assets ----------------------------------------------------------------------------------------------

    public static JsonValue assets(Assets assets) {
        List<JsonValue> out = new ArrayList<>();
        for (Asset a : assets.entries()) {
            out.add(JsonValue.Obj.builder()
                    .put("kind", a.kind().label())
                    .put("address", a.address())
                    .put("note", a.note())
                    .put("by", a.by().label())
                    .put("added", a.added())
                    .build());
        }
        return new JsonValue.Arr(out);
    }

    /** The assets in {@code v}; one with no address is skipped, and the rest still load. */
    public static Assets assets(JsonValue v) {
        Assets out = Assets.NONE;
        for (JsonValue a : v.items()) {
            String address = a.get("address").asString();
            if (!address.isBlank()) {
                out = out.with(new Asset(Asset.Kind.named(a.get("kind").asString()), address,
                        a.get("note").asString(), Author.named(a.get("by").asString()), a.get("added").asLong(0)));
            }
        }
        return out;
    }

    // ---- the transcript -----------------------------------------------------------------------------------------

    private static JsonValue transcript(Transcript t) {
        return transcript(t, false);
    }

    /**
     * {@code t} as JSON. {@code live} also keeps what only a running session has: a turn still streaming, an ask still
     * open, the offers under it and the ids an answer names ({@code session/SessionCodec}'s snapshot); a saved file
     * has none of it.
     */
    public static JsonValue transcript(Transcript t, boolean live) {
        List<JsonValue> turns = new ArrayList<>(t.size());
        for (Turn turn : t.turns()) {
            JsonValue.Obj.Builder b = JsonValue.Obj.builder()
                    .put("id", turn.id())
                    .put("who", turn.who().name())
                    .put("title", turn.title())
                    .put("text", turn.text())
                    .put("failed", turn.failed())
                    .put("chips", JsonValue.Arr.ofStrings(turn.chips()))
                    .put("ask", turn.ask().name());
            if (live) {
                b.put("live", turn.live())
                        .put("offers", JsonValue.Arr.ofStrings(turn.offers()))
                        .put("toolUseId", turn.toolUseId())
                        .put("askId", turn.askId());
            }
            turns.add(b.build());
        }
        return JsonValue.Obj.builder()
                .put("nextId", t.nextId())
                .put("turns", new JsonValue.Arr(turns))
                .build();
    }

    private static Transcript transcript(JsonValue v) {
        return transcript(v, false);
    }

    /** A transcript read back; {@code live} as {@link #transcript(Transcript, boolean)} wrote it. */
    public static Transcript transcript(JsonValue v, boolean live) {
        List<Turn> turns = new ArrayList<>();
        long highest = 0;
        for (JsonValue t : v.get("turns").items()) {
            long id = t.get("id").asLong(0);
            List<String> chips = new ArrayList<>();
            for (JsonValue c : t.get("chips").items()) {
                chips.add(c.asString());
            }
            Turn.Ask ask = ask(t.get("ask").asString());
            if (live) {
                turns.add(new Turn(id, who(t.get("who").asString()), t.get("title").asString(),
                        t.get("text").asString(), t.get("live").asBool(false), t.get("failed").asBool(false), chips,
                        ask, strings(t.get("offers")), t.get("toolUseId").asString(), t.get("askId").asString()));
            } else {
                turns.add(new Turn(id, who(t.get("who").asString()), t.get("title").asString(),
                        t.get("text").asString(), false, t.get("failed").asBool(false), chips,
                        ask == Turn.Ask.PENDING ? Turn.Ask.LAPSED : ask, List.of()));
            }
            highest = Math.max(highest, id);
        }
        // Never hand out an id a saved turn has, whatever the file says.
        return new Transcript(turns, Math.max(v.get("nextId").asLong(1), highest + 1));
    }

    private static Turn.Who who(String name) {
        for (Turn.Who w : Turn.Who.values()) {
            if (w.name().equals(name)) {
                return w;
            }
        }
        return Turn.Who.NOTE;
    }

    private static Turn.Ask ask(String name) {
        for (Turn.Ask a : Turn.Ask.values()) {
            if (a.name().equals(name)) {
                return a;
            }
        }
        return Turn.Ask.NONE;
    }

    // ---- the map --------------------------------------------------------------------------------------------------

    public static JsonValue map(MapGraph g, Map<String, Layout.Point> positions, int turn) {
        List<JsonValue> nodes = new ArrayList<>();
        for (Node n : g.nodes()) {
            nodes.add(JsonValue.Obj.builder()
                    .put("id", n.id())
                    .put("label", n.label())
                    .put("kind", n.kind().word())
                    .put("turn", n.turn())
                    .put("surprise", n.surprise())
                    .build());
        }
        List<JsonValue> edges = new ArrayList<>();
        for (Edge e : g.edges()) {
            edges.add(JsonValue.Obj.builder()
                    .put("from", e.from())
                    .put("to", e.to())
                    .put("label", e.label())
                    .put("turn", e.turn())
                    .build());
        }
        List<JsonValue> carves = new ArrayList<>();
        for (Carve c : g.carves()) {
            carves.add(JsonValue.Obj.builder()
                    .put("id", c.id())
                    .put("reason", c.reason())
                    .put("turn", c.turn())
                    .build());
        }
        JsonValue.Obj.Builder at = JsonValue.Obj.builder();
        positions.forEach((id, p) -> at.put(id, JsonValue.Arr.of(JsonValue.Num.of(p.x()), JsonValue.Num.of(p.y()))));
        return JsonValue.Obj.builder()
                .put("turn", turn)
                .put("focus", g.focus().orElse(""))
                .put("nodes", new JsonValue.Arr(nodes))
                .put("edges", new JsonValue.Arr(edges))
                .put("carves", new JsonValue.Arr(carves))
                .put("positions", at.build())
                .build();
    }

    public static MapGraph graph(JsonValue m) {
        MapGraph g = MapGraph.EMPTY;
        for (JsonValue n : m.get("nodes").items()) {
            try {
                g = g.withNode(new Node(n.get("id").asString(), n.get("label").asString(),
                        Kind.parse(n.get("kind").asString()).orElse(Kind.CONCEPT), (int) n.get("turn").asLong(0),
                        n.get("surprise").asDouble(0)));
            } catch (IllegalArgumentException skipped) {
                // a node whose id is not one; the rest of the map still loads
            }
        }
        for (JsonValue e : m.get("edges").items()) {
            try {
                g = g.withEdge(new Edge(e.get("from").asString(), e.get("to").asString(), e.get("label").asString(),
                        (int) e.get("turn").asLong(0)));
            } catch (IllegalArgumentException skipped) {
                // an edge whose ends are not ids
            }
        }
        for (JsonValue c : m.get("carves").items()) {
            try {
                g = g.carve(c.get("id").asString(), c.get("reason").asString(), (int) c.get("turn").asLong(0));
            } catch (IllegalArgumentException skipped) {
                // a carve whose id is not one
            }
        }
        String focus = m.get("focus").asString();
        return focus.isEmpty() ? g : g.focus(focus);
    }

    public static Map<String, Layout.Point> positions(JsonValue v) {
        Map<String, Layout.Point> out = new LinkedHashMap<>();
        v.members().forEach((id, p) -> {
            if (p.size() == 2) {
                out.put(id, new Layout.Point(p.get(0).asDouble(0), p.get(1).asDouble(0)));
            }
        });
        return out;
    }
}
