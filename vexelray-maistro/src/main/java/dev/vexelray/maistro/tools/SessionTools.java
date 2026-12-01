package dev.vexelray.maistro.tools;

import dev.vexelray.maistro.author.Author;
import dev.vexelray.maistro.agent.Json;
import dev.vexelray.maistro.agent.JsonValue;
import dev.vexelray.maistro.assets.Asset;
import dev.vexelray.maistro.assets.AssetDesk;
import dev.vexelray.maistro.assets.Assets;
import dev.vexelray.maistro.data.Change;
import dev.vexelray.maistro.data.SessionData;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The tools that read and change the session itself ({@code maistro-session}, docs/sessions.md, <i>Assets</i> and
 * <i>Session data</i>): {@code assets} lists what the session works on, {@code add_asset} and {@code remove_asset}
 * change the list, and {@code note_asset} changes what one says; {@code data} reads the session's lists and
 * {@code change_data} changes them.
 *
 * <p>Adding or taking out a folder changes where the agent may work, so those two go through the human's say-so; the
 * list, a note and the data change nothing outside Maistro, so they run without asking. Every change is the host's
 * to make, by the same rule as the person's own ({@link SessionDesk}), and the tool waits for what it came to so the
 * agent reads that, not what it asked for. A change to the data is the agent's, made against the version it read,
 * so it is refused rather than made over what the person changed since.
 */
public final class SessionTools {

    /** How long a change may take before the agent is told it is still being made: a path on a server gone quiet. */
    static final Duration WAIT = Duration.ofSeconds(30);

    private final SessionDesk desk;
    private final Duration wait;
    /** Who the changes made through these tools are said to be by: the main agent, or the fork. */
    private final Author author;

    /** The main agent's tools. */
    public SessionTools(SessionDesk desk) {
        this(desk, WAIT, Author.AGENT);
    }

    /** The tools of {@code author}, which is the agent or the fork. */
    public SessionTools(SessionDesk desk, Author author) {
        this(desk, WAIT, author);
    }

    SessionTools(SessionDesk desk, Duration wait) {
        this(desk, wait, Author.AGENT);
    }

    SessionTools(SessionDesk desk, Duration wait, Author author) {
        this.desk = desk;
        this.wait = wait;
        this.author = author;
    }

    /** The six tools, in the order they are listed to the agent. */
    public List<Tool> tools() {
        return List.of(
                tool("assets", """
                        Lists this session's assets: the folders, repositories, files and web addresses the human \
                        and you have said the session works on, each with its note and who added it. The folders \
                        are where you may work besides the working folder.""",
                        NO_ARGS, Set.of(), true, LIST_OUT,
                        a -> a.failed() ? Tool.Result.error(a.problems()) : listed(desk.assets())),
                tool("add_asset", """
                        Adds a folder, a file or a web address to this session's assets, with an optional one-line \
                        note on what it is for. A path is absolute or relative to the working folder and must exist; \
                        a folder becomes somewhere you may work from your next turn. The human is asked first. Add \
                        what the work needs, not everything you look at.""",
                        ADD_IN, Set.of("address", "note"), false, CHANGE_OUT,
                        a -> {
                            String address = a.string("address");
                            String note = a.string("note", "");
                            return changed(a, () -> desk.add(address, note, author));
                        }),
                tool("remove_asset", """
                        Takes a folder, a file or a web address out of this session's assets, whoever added it. The \
                        human is asked first.""",
                        ADDRESS_IN, Set.of("address"), false, CHANGE_OUT,
                        a -> {
                            String address = a.string("address");
                            return changed(a, () -> desk.remove(address));
                        }),
                tool("note_asset", """
                        Changes the one-line note an asset has, saying what it is for. An empty note removes it.""",
                        NOTE_IN, Set.of("address", "note"), true, CHANGE_OUT,
                        a -> {
                            String address = a.string("address");
                            String note = a.string("note");
                            return changed(a, () -> desk.note(address, note));
                        }),
                tool("data", """
                        Reads this session's data: lists of short items under headings (at first Objectives, Tasks, \
                        Requirements, Decisions and Open questions), kept by the human and you, with each item's id, \
                        whether it is done, and who added it, and the version the data is at. Read it when the work \
                        needs it; it is not given to you every turn.""",
                        NO_ARGS, Set.of(), true, DATA_OUT,
                        a -> a.failed() ? Tool.Result.error(a.problems()) : shown(desk.data())),
                tool("change_data", """
                        Changes this session's data: one or more changes, made in order, against the version data \
                        gave you. Add an item under a heading, edit its text, tick it done (or not), move it, or take \
                        it out; add, rename, move or remove a heading (only once it is empty). A change to something \
                        the human changed after that version is refused, so you never undo what they just did: read \
                        the data again and decide afresh. Record what was decided or asked for and what was done, \
                        and change nothing the conversation does not support.""",
                        CHANGE_DATA_IN, Set.of("against", "changes"), true, CHANGE_DATA_OUT, this::changeData));
    }

    // ------------------------------------------------------------------ the tools

    private static Tool.Result listed(Assets assets) {
        int n = assets.entries().size();
        String line = n == 0 ? "No assets: only the working folder." : n == 1 ? "1 asset." : n + " assets.";
        return Tool.Result.structured(line, JsonValue.Obj.builder().put("assets", entries(assets)).build());
    }

    /** Asks for {@code change} only when {@code a} read cleanly, waits for it, and answers with what it came to. */
    private Tool.Result changed(Args a, Supplier<CompletableFuture<AssetDesk.Change>> change) {
        if (a.failed()) {
            return Tool.Result.error(a.problems());
        }
        AssetDesk.Change c;
        try {
            c = change.get().get(wait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return Tool.Result.error("The change is still being checked after " + wait.toSeconds()
                    + " s (a path on a server that is slow to answer?). It will be made when the check ends; call "
                    + "assets to see whether it was.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Tool.Result.error("Interrupted while the change was made; call assets to see whether it was.");
        } catch (ExecutionException e) {
            return Tool.Result.error("The change failed: " + e.getCause());
        }
        if (!c.done()) {
            return Tool.Result.error(c.said());
        }
        JsonValue.Obj.Builder b = JsonValue.Obj.builder().put("said", c.said());
        if (c.asset() != null) {
            b.put("asset", entry(c.asset()));
        }
        return Tool.Result.structured(c.said(), b.put("assets", entries(c.after())).build());
    }

    /** The most changes one call makes: enough to bring the lists in line with a long turn, not a rewrite. */
    static final int MAX_CHANGES = 50;

    /** The names a change takes. */
    private static final Set<String> CHANGE_KEYS = Set.of("op", "id", "heading", "text", "done", "position");

    private static Tool.Result shown(SessionData d) {
        int items = 0;
        for (SessionData.Heading h : d.headings()) {
            items += h.items().size();
        }
        return Tool.Result.structured("Version " + d.version() + ": " + d.headings().size() + " headings, " + items
                + (items == 1 ? " item." : " items."), JsonValue.Obj.builder().put("version", d.version())
                .put("headings", headings(d)).build());
    }

    /**
     * Makes each change asked for, as the agent's, against the version given, in order, and answers with what each
     * came to and the data after. Nothing is asked for unless every change read cleanly.
     */
    private Tool.Result changeData(Args a) {
        long current = desk.data().version();
        long against = a.integer("against", -1, 0, Long.MAX_VALUE);
        if (!a.has("against")) {
            a.problem("'against' is required: the version data gave you");
        } else if (against > current) {
            a.problem("'against' is " + against + ", past the data's version " + current + ": read it again");
        }
        List<Change> asked = new ArrayList<>();
        int n = 0;
        for (JsonValue o : a.objects("changes", 1, MAX_CHANGES)) {
            n++;
            Args c = new Args("change " + n, o, CHANGE_KEYS);
            String op = c.string("op");
            Optional<Change.Op> kind = Change.Op.named(op);
            if (c.has("op") && (kind.isEmpty() || !kind.get().asked())) {
                c.problem("'op' is one of " + String.join(", ", OPS) + ", not " + op);
            }
            Change made = new Change(kind.orElse(Change.Op.ADD_ITEM), c.string("id", ""), c.string("heading", ""),
                    c.string("text", ""), c.bool("done", false),
                    (int) c.integer("position", Change.END, Change.END, 10_000), author, against, 0);
            if (c.failed()) {
                a.problem(c.problems());
            }
            asked.add(made);
        }
        if (a.failed()) {
            return Tool.Result.error(a.problems());
        }
        List<CompletableFuture<SessionData.Applied>> made = new ArrayList<>();
        for (Change c : asked) {
            made.add(desk.change(c));
        }
        long deadline = System.nanoTime() + wait.toNanos();
        List<JsonValue> results = new ArrayList<>();
        List<String> refused = new ArrayList<>();
        int applied = 0;
        for (int i = 0; i < made.size(); i++) {
            SessionData.Applied r;
            try {
                r = made.get(i).get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (TimeoutException e) {
                return Tool.Result.error("The changes are still being made after " + wait.toSeconds()
                        + " s; call data to see which were.");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Tool.Result.error("Interrupted while the changes were made; call data to see which were.");
            } catch (ExecutionException e) {
                return Tool.Result.error("The changes failed: " + e.getCause() + "; call data to see which were.");
            }
            JsonValue.Obj.Builder b = JsonValue.Obj.builder().put("op", asked.get(i).op().label())
                    .put("applied", r.ok());
            if (r.ok()) {
                applied++;
                b.put("id", r.change().id());
            } else {
                b.put("refused", r.refused());
                refused.add("change " + (i + 1) + ": " + r.refused());
            }
            results.add(b.build());
        }
        SessionData after = desk.data();
        String line = "Made " + applied + " of " + asked.size() + (asked.size() == 1 ? " change" : " changes")
                + "; the data is at version " + after.version() + "."
                + (refused.isEmpty() ? "" : " Refused: " + String.join(" ", refused));
        if (applied == 0) {
            return Tool.Result.error(line);
        }
        return Tool.Result.structured(line, JsonValue.Obj.builder().put("version", after.version())
                .put("results", new JsonValue.Arr(results)).put("headings", headings(after)).build());
    }

    private static JsonValue headings(SessionData d) {
        List<JsonValue> out = new ArrayList<>();
        for (SessionData.Heading h : d.headings()) {
            List<JsonValue> items = new ArrayList<>();
            for (SessionData.Item i : h.items()) {
                items.add(JsonValue.Obj.builder().put("id", i.id()).put("text", i.text()).put("done", i.done())
                        .put("added_by", i.by().label()).build());
            }
            out.add(JsonValue.Obj.builder().put("id", h.id()).put("name", h.name())
                    .put("items", new JsonValue.Arr(items)).build());
        }
        return new JsonValue.Arr(out);
    }

    /** Every op's label, as change_data takes them. */
    private static final List<String> OPS = ops();

    private static List<String> ops() {
        List<String> out = new ArrayList<>();
        for (Change.Op o : Change.Op.values()) {
            if (o.asked()) {
                out.add(o.label());
            }
        }
        return out;
    }

    private static JsonValue entries(Assets assets) {
        List<JsonValue> out = new ArrayList<>();
        for (Asset x : assets.entries()) {
            out.add(entry(x));
        }
        return new JsonValue.Arr(out);
    }

    private static JsonValue entry(Asset x) {
        return JsonValue.Obj.builder()
                .put("kind", x.kind().label())
                .put("address", x.address())
                .put("note", x.note())
                .put("added_by", x.by().label())
                .build();
    }

    // ------------------------------------------------------------------ schemas

    private static final String ENTRY = """
            {"type":"object","properties":{"kind":{"type":"string","enum":["folder","repository","file","url"]},\
            "address":{"type":"string"},"note":{"type":"string"},\
            "added_by":{"type":"string","enum":["person","agent"]}},\
            "required":["kind","address","note","added_by"]}""";

    static final JsonValue NO_ARGS = Json.parse("""
            {"type":"object","properties":{},"additionalProperties":false}""");

    static final JsonValue ADD_IN = Json.parse("""
            {"type":"object","properties":{\
            "address":{"type":"string","description":"a path, absolute or relative to the working folder, or an \
            http(s) address"},\
            "note":{"type":"string","maxLength":%d,"description":"what it is for, in a line"}},\
            "required":["address"],"additionalProperties":false}""".formatted(Asset.NOTE_MAX));

    static final JsonValue ADDRESS_IN = Json.parse("""
            {"type":"object","properties":{\
            "address":{"type":"string","description":"the asset's address, as assets lists it or another spelling \
            of the same path"}},\
            "required":["address"],"additionalProperties":false}""");

    static final JsonValue NOTE_IN = Json.parse("""
            {"type":"object","properties":{\
            "address":{"type":"string","description":"the asset's address, as assets lists it"},\
            "note":{"type":"string","maxLength":%d,"description":"what it is for, in a line; empty to remove"}},\
            "required":["address","note"],"additionalProperties":false}""".formatted(Asset.NOTE_MAX));

    static final JsonValue LIST_OUT = Json.parse("""
            {"type":"object","properties":{"assets":{"type":"array","items":%s}},"required":["assets"]}"""
            .formatted(ENTRY));

    static final JsonValue CHANGE_OUT = Json.parse("""
            {"type":"object","properties":{"said":{"type":"string"},"asset":%s,\
            "assets":{"type":"array","items":%s}},"required":["said","assets"]}""".formatted(ENTRY, ENTRY));

    private static final String HEADINGS = """
            {"type":"array","items":{"type":"object","properties":{"id":{"type":"string"},"name":{"type":"string"},\
            "items":{"type":"array","items":{"type":"object","properties":{"id":{"type":"string"},\
            "text":{"type":"string"},"done":{"type":"boolean"},\
            "added_by":{"type":"string","enum":["person","agent"]}},"required":["id","text","done","added_by"]}}},\
            "required":["id","name","items"]}}""";

    static final JsonValue DATA_OUT = Json.parse("""
            {"type":"object","properties":{"version":{"type":"integer"},"headings":%s},\
            "required":["version","headings"]}""".formatted(HEADINGS));

    static final JsonValue CHANGE_DATA_IN = Json.parse("""
            {"type":"object","properties":{\
            "against":{"type":"integer","minimum":0,"description":"the version data gave you"},\
            "changes":{"type":"array","minItems":1,"maxItems":%d,"description":"made in this order","items":{\
            "type":"object","properties":{\
            "op":{"type":"string","enum":[%s]},\
            "id":{"type":"string","description":"the item or heading changed (all but add_item and add_heading)"},\
            "heading":{"type":"string","description":"the heading's id an item is added or moved under"},\
            "text":{"type":"string","description":"an item's text, or a heading's name: one line"},\
            "done":{"type":"boolean","description":"for tick_item: done, or not"},\
            "position":{"type":"integer","minimum":-1,"description":"where among its siblings, from 0; -1 or \
            left out for last"}},\
            "required":["op"],"additionalProperties":false}}},\
            "required":["against","changes"],"additionalProperties":false}"""
            .formatted(MAX_CHANGES, String.join(",", OPS.stream().map(o -> "\"" + o + "\"").toList())));

    static final JsonValue CHANGE_DATA_OUT = Json.parse("""
            {"type":"object","properties":{"version":{"type":"integer"},\
            "results":{"type":"array","items":{"type":"object","properties":{"op":{"type":"string"},\
            "applied":{"type":"boolean"},"id":{"type":"string"},"refused":{"type":"string"}},\
            "required":["op","applied"]}},"headings":%s},\
            "required":["version","results","headings"]}""".formatted(HEADINGS));

    private static Tool tool(String name, String description, JsonValue in, Set<String> known, boolean readOnly,
                             JsonValue out, Function<Args, Tool.Result> run) {
        return new Tool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return description;
            }

            @Override
            public JsonValue inputSchema() {
                return in;
            }

            @Override
            public JsonValue outputSchema() {
                return out;
            }

            @Override
            public boolean readOnly() {
                return readOnly;
            }

            @Override
            public Tool.Result call(JsonValue arguments) {
                return run.apply(new Args(name, arguments, known));
            }
        };
    }
}
