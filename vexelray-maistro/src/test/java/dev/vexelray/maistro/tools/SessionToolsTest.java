package dev.vexelray.maistro.tools;

import dev.vexelray.maistro.author.Author;
import dev.vexelray.maistro.agent.Json;
import dev.vexelray.maistro.agent.JsonValue;
import dev.vexelray.maistro.assets.Asset;
import dev.vexelray.maistro.assets.AssetDesk;
import dev.vexelray.maistro.assets.Assets;
import dev.vexelray.maistro.data.SessionData;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The {@code maistro-session} tools against a desk that records what it is asked (docs/sessions.md, <i>Assets</i>). */
class SessionToolsTest {

    private static final Asset LIB = new Asset(Asset.Kind.FOLDER, "C:/lib", "the library", Author.PERSON, 1L);

    /** A desk that says yes to all, or what {@link #answer} says, and remembers each change asked for. */
    private static final class Recording implements SessionDesk {

        Assets assets = Assets.NONE.with(LIB);
        final List<String> asked = new ArrayList<>();
        CompletableFuture<Change> answer;

        @Override
        public Assets assets() {
            return assets;
        }

        @Override
        public CompletableFuture<Change> add(String given, String note, Author by) {
            asked.add("add " + given + " | " + note + " | " + by.label());
            Asset a = new Asset(Asset.Kind.URL, given, note, by, 2L);
            return answer != null ? answer
                    : CompletableFuture.completedFuture(Change.made("Listed url " + given + ".", a, assets.with(a)));
        }

        @Override
        public CompletableFuture<Change> remove(String address) {
            asked.add("remove " + address);
            return answer != null ? answer
                    : CompletableFuture.completedFuture(Change.made("Took it out.", null, assets.without(address)));
        }

        @Override
        public CompletableFuture<Change> note(String address, String note) {
            asked.add("note " + address + " | " + note);
            return answer != null ? answer : CompletableFuture.completedFuture(Change.made("Noted.",
                    LIB.withNote(note), assets.noted(address, note)));
        }

        SessionData data = SessionData.START;
        final List<dev.vexelray.maistro.data.Change> changed = new ArrayList<>();

        @Override
        public SessionData data() {
            return data;
        }

        @Override
        public CompletableFuture<SessionData.Applied> change(dev.vexelray.maistro.data.Change c) {
            changed.add(c);
            SessionData.Applied a = data.apply(c);
            data = a.data();
            return CompletableFuture.completedFuture(a);
        }
    }

    private final Recording desk = new Recording();

    private McpServer server(Duration wait) {
        return new McpServer("maistro-session", "test", new SessionTools(desk, wait).tools());
    }

    private JsonValue call(McpServer s, String tool, String args) {
        return s.answer(Json.parse("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\""
                + tool + "\",\"arguments\":" + args + "}}")).get("result");
    }

    private JsonValue call(String tool, String args) {
        return call(server(Duration.ofSeconds(5)), tool, args);
    }

    private static String text(JsonValue result) {
        return result.get("content").items().getFirst().get("text").asString();
    }

    @Test
    void onlyAddingAndTakingOutAsk() {
        assertEquals(List.of("mcp__maistro-session__assets", "mcp__maistro-session__note_asset",
                        "mcp__maistro-session__data", "mcp__maistro-session__change_data"),
                server(Duration.ofSeconds(1)).readOnlyNames());
    }

    @Test
    void theListIsEachAssetAsJson() {
        JsonValue r = call("assets", "{}");
        assertFalse(r.get("isError").asBool(false), r.toJson());
        JsonValue one = r.get("structuredContent").get("assets").items().getFirst();
        assertEquals("folder", one.get("kind").asString());
        assertEquals("C:/lib", one.get("address").asString());
        assertEquals("the library", one.get("note").asString());
        assertEquals("person", one.get("added_by").asString());
        assertEquals("1 asset.", text(r));
    }

    @Test
    void anAddIsTheAgentsAndAnswersWithWhatItCameTo() {
        JsonValue r = call("add_asset", "{\"address\":\"https://x.dev\",\"note\":\"the docs\"}");
        assertEquals(List.of("add https://x.dev | the docs | agent"), desk.asked);
        assertFalse(r.get("isError").asBool(false), r.toJson());
        assertEquals("Listed url https://x.dev.", text(r));
        assertEquals("agent", r.get("structuredContent").get("asset").get("added_by").asString());
        assertEquals(2, r.get("structuredContent").get("assets").items().size());
    }

    @Test
    void aRefusalIsAnErrorSayingWhy() {
        desk.answer = CompletableFuture.completedFuture(AssetDesk.Change.refused("There is nothing at C:/no.",
                desk.assets));
        JsonValue r = call("add_asset", "{\"address\":\"C:/no\"}");
        assertTrue(r.get("isError").asBool(false));
        assertEquals("There is nothing at C:/no.", text(r));
    }

    @Test
    void argumentsThatDoNotReadAskTheDeskNothing() {
        assertTrue(call("add_asset", "{}").get("isError").asBool(false));
        assertTrue(call("remove_asset", "{\"address\":\"C:/lib\",\"force\":true}").get("isError").asBool(false));
        assertTrue(call("note_asset", "{\"address\":\"C:/lib\"}").get("isError").asBool(false));
        assertTrue(call("assets", "{\"all\":true}").get("isError").asBool(false));
        assertEquals(List.of(), desk.asked, "nothing changed on a call that did not read");
    }

    @Test
    void removingAndNotingGoToTheDesk() {
        assertFalse(call("remove_asset", "{\"address\":\"C:/lib\"}").get("isError").asBool(false));
        assertFalse(call("note_asset", "{\"address\":\"C:/lib\",\"note\":\"\"}").get("isError").asBool(false));
        assertEquals(List.of("remove C:/lib", "note C:/lib | "), desk.asked);
    }

    @Test
    void aChangeThatTakesTooLongIsSaidToBeUnderWay() {
        desk.answer = new CompletableFuture<>();
        JsonValue r = call(server(Duration.ofMillis(20)), "add_asset", "{\"address\":\"//slow/share\"}");
        assertTrue(r.get("isError").asBool(false));
        assertTrue(text(r).contains("call assets to see"), text(r));
    }

    @Test
    void theDataIsEachHeadingWithItsItemsAndTheVersion() {
        desk.data = desk.data.apply(dev.vexelray.maistro.data.Change.addItem("tasks", "Fix the build")).data();
        JsonValue r = call("data", "{}");
        assertFalse(r.get("isError").asBool(false), r.toJson());
        assertEquals(1, r.get("structuredContent").get("version").asLong(0));
        JsonValue tasks = r.get("structuredContent").get("headings").items().get(1);
        assertEquals("tasks", tasks.get("id").asString());
        assertEquals("i1", tasks.get("items").items().getFirst().get("id").asString());
        assertEquals("person", tasks.get("items").items().getFirst().get("added_by").asString());
        assertEquals("Version 1: 5 headings, 1 item.", text(r));
    }

    @Test
    void changesAreTheAgentsMadeInOrderAgainstTheVersionGiven() {
        JsonValue r = call("change_data", "{\"against\":0,\"changes\":[{\"op\":\"add_item\",\"heading\":\"tasks\","
                + "\"text\":\"Fix the build\"},{\"op\":\"tick_item\",\"id\":\"i1\",\"done\":true},"
                + "{\"op\":\"add_heading\",\"text\":\"Decisions\"}]}");
        assertFalse(r.get("isError").asBool(false), r.toJson());
        assertEquals(3, desk.changed.size());
        assertTrue(desk.changed.stream().allMatch(c -> c.by() == Author.AGENT && c.against() == 0));
        List<JsonValue> results = r.get("structuredContent").get("results").items();
        assertEquals("i1", results.get(0).get("id").asString());
        assertTrue(results.get(1).get("applied").asBool(false));
        assertFalse(results.get(2).get("applied").asBool(true), "a heading named as one there already is not added");
        assertTrue(text(r).startsWith("Made 2 of 3 changes; the data is at version 2. Refused: change 3: There is already a heading called Decisions"),
                text(r));
        assertTrue(desk.data.item("i1").orElseThrow().done());
    }

    @Test
    void changesThatAllFailOrDoNotReadAreErrors() {
        assertTrue(call("change_data", "{\"against\":0,\"changes\":[{\"op\":\"tick_item\",\"id\":\"i9\"}]}")
                .get("isError").asBool(false), "nothing made");
        assertTrue(call("change_data", "{\"changes\":[{\"op\":\"add_item\"}]}").get("isError").asBool(false));
        assertTrue(call("change_data", "{\"against\":7,\"changes\":[{\"op\":\"add_item\"}]}").get("isError")
                .asBool(false), "a version past the data's is not one the agent read");
        JsonValue bad = call("change_data", "{\"against\":0,\"changes\":[{\"op\":\"teleport\"},"
                + "{\"op\":\"add_item\",\"colour\":\"red\"}]}");
        assertTrue(text(bad).contains("'op' is one of add_item"), text(bad));
        assertTrue(text(bad).contains("'colour' is not an argument of change 2"), text(bad));
        assertEquals(1, desk.changed.size(), "only the call that read cleanly asked the desk for anything");
    }
}
