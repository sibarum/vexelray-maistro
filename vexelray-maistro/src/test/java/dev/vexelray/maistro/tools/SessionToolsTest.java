package dev.vexelray.maistro.tools;

import dev.vexelray.maistro.agent.Json;
import dev.vexelray.maistro.agent.JsonValue;
import dev.vexelray.maistro.assets.Asset;
import dev.vexelray.maistro.assets.AssetDesk;
import dev.vexelray.maistro.assets.Assets;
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

    private static final Asset LIB = new Asset(Asset.Kind.FOLDER, "C:/lib", "the library", Asset.By.PERSON, 1L);

    /** A desk that says yes to all, or what {@link #answer} says, and remembers each change asked for. */
    private static final class Recording implements AssetDesk {

        Assets assets = Assets.NONE.with(LIB);
        final List<String> asked = new ArrayList<>();
        CompletableFuture<Change> answer;

        @Override
        public Assets assets() {
            return assets;
        }

        @Override
        public CompletableFuture<Change> add(String given, String note, Asset.By by) {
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
        assertEquals(List.of("mcp__maistro-session__assets", "mcp__maistro-session__note_asset"),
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
}
