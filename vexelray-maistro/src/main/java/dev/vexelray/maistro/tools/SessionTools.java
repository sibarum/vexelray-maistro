package dev.vexelray.maistro.tools;

import dev.vexelray.maistro.agent.Json;
import dev.vexelray.maistro.agent.JsonValue;
import dev.vexelray.maistro.assets.Asset;
import dev.vexelray.maistro.assets.AssetDesk;
import dev.vexelray.maistro.assets.Assets;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The tools that read and change the session itself ({@code maistro-session}, docs/sessions.md, <i>Assets</i>):
 * {@code assets} lists what the session works on, {@code add_asset} and {@code remove_asset} change the list, and
 * {@code note_asset} changes what one says.
 *
 * <p>Adding or taking out a folder changes where the agent may work, so those two go through the human's say-so; the
 * list and a note change nothing outside Maistro, so they run without asking. Every change is the host's to make, by
 * the same rule as the person's own ({@link AssetDesk}), and the tool waits for what it came to so the agent reads
 * that, not what it asked for.
 */
public final class SessionTools {

    /** How long a change may take before the agent is told it is still being made: a path on a server gone quiet. */
    static final Duration WAIT = Duration.ofSeconds(30);

    private final AssetDesk desk;
    private final Duration wait;

    public SessionTools(AssetDesk desk) {
        this(desk, WAIT);
    }

    SessionTools(AssetDesk desk, Duration wait) {
        this.desk = desk;
        this.wait = wait;
    }

    /** The four tools, in the order they are listed to the agent. */
    public List<Tool> tools() {
        return List.of(
                tool("assets", """
                        Lists this session's assets: the folders, repositories, files and web addresses the human \
                        and you have said the session works on, each with its note and who added it. The folders \
                        are where you may work besides the working folder.""",
                        NO_ARGS, Set.of(), true,
                        a -> a.failed() ? Tool.Result.error(a.problems()) : listed(desk.assets())),
                tool("add_asset", """
                        Adds a folder, a file or a web address to this session's assets, with an optional one-line \
                        note on what it is for. A path is absolute or relative to the working folder and must exist; \
                        a folder becomes somewhere you may work from your next turn. The human is asked first. Add \
                        what the work needs, not everything you look at.""",
                        ADD_IN, Set.of("address", "note"), false,
                        a -> {
                            String address = a.string("address");
                            String note = a.string("note", "");
                            return changed(a, () -> desk.add(address, note, Asset.By.AGENT));
                        }),
                tool("remove_asset", """
                        Takes a folder, a file or a web address out of this session's assets, whoever added it. The \
                        human is asked first.""",
                        ADDRESS_IN, Set.of("address"), false,
                        a -> {
                            String address = a.string("address");
                            return changed(a, () -> desk.remove(address));
                        }),
                tool("note_asset", """
                        Changes the one-line note an asset has, saying what it is for. An empty note removes it.""",
                        NOTE_IN, Set.of("address", "note"), true,
                        a -> {
                            String address = a.string("address");
                            String note = a.string("note");
                            return changed(a, () -> desk.note(address, note));
                        }));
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

    private static Tool tool(String name, String description, JsonValue in, Set<String> known, boolean readOnly,
                             Function<Args, Tool.Result> run) {
        JsonValue out = name.equals("assets") ? LIST_OUT : CHANGE_OUT;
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
