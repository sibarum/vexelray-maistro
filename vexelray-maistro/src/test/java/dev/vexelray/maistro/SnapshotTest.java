package dev.vexelray.maistro;

import dev.vexelray.maistro.agent.AgentEvent;
import dev.vexelray.maistro.agent.Json;
import dev.vexelray.maistro.archive.ConversationCodec;
import dev.vexelray.maistro.archive.ConversationFiles;
import dev.vexelray.maistro.chat.Turn;
import dev.vexelray.maistro.host.Endpoint;
import dev.vexelray.maistro.host.Host;
import dev.vexelray.maistro.host.HostServer;
import dev.vexelray.maistro.host.Launch;
import dev.vexelray.maistro.session.SessionCodec;
import dev.vexelray.maistro.tools.McpServer;
import dev.vexelray.maistro.tools.Toolset;
import dev.vexelray.maistro.wire.Down;
import dev.vexelray.maistro.wire.Wire;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sibarum.elektro.queue.Conduit;
import sibarum.elektro.queue.DefaultConduit;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The session host folds its own events (docs/sessions.md, slice 2b): a window attaching late is sent the session as
 * one snapshot rather than every event since the conversation began, live state and all, and the host keeps the
 * conversation on disk itself.
 */
class SnapshotTest {

    @TempDir
    Path home;

    /** The session folder the host serves: named, as every one is, by its conversation's id. */
    private static final String FOLDER = "20261128-120000-ab12";

    private Path folder() {
        return home.resolve("sessions").resolve(FOLDER);
    }

    private final List<Runnable> queued = new CopyOnWriteArrayList<>();
    private HostServer server;
    private Model model;
    private Client client;

    @BeforeEach
    void setUp() throws Exception {
        Toolset tools = new Toolset(List.of(new McpServer("maistro", "test", List.of())), home.resolve("mcp.json"));
        server = HostServer.start("snapshot-test-" + UUID.randomUUID(),
                new Launch(home.resolve("no-claude.exe").toString(), "", "", ""), desk -> tools, queued::add,
                folder());
        model = new Model();
        client = Client.connect(model, server.endpoint(), "");
        client.accountChecked(client.checkAccount().check(),
                new Doc.Account(Doc.Account.State.SIGNED_IN, "test", "", ""));
        assertTrue(client.sync());
    }

    @AfterEach
    void tearDown() {
        client.close();
        server.close();
    }

    private Host host() {
        return server.host();
    }

    private void feed(AgentEvent e) throws InterruptedException {
        host().lane(Host.MAIN).onEvent(e);
        assertTrue(client.sync());
    }

    private static AgentEvent.Result result() {
        return new AgentEvent.Result(true, "success", "", "s-1", 0.5, 10, 8, 1, new AgentEvent.Usage(1, 2, 0, 0), "",
                Json.parse("{}"));
    }

    /** A second window, attached now, with every event folded. */
    private Model late() throws InterruptedException {
        Model second = new Model();
        Client c = Client.connect(second, server.endpoint(), "");
        try {
            assertTrue(c.sync());
        } finally {
            c.close();
        }
        return second;
    }

    @Test
    void aWindowAttachingLateIsSentOneSnapshotNotEveryDelta() throws Exception {
        client.send("hello");
        assertTrue(client.sync());
        for (int i = 0; i < 300; i++) {
            host().lane(Host.MAIN).onEvent(new AgentEvent.TextDelta(0, "word ", ""));
        }
        feed(new AgentEvent.AssistantText("m1", "Done.\n\n```maistro-map\nnode a \"Alpha\"\nfocus a\n```", ""));
        feed(result());

        AtomicInteger snapshots = new AtomicInteger();
        AtomicInteger deltas = new AtomicInteger();
        Conduit raw = new DefaultConduit("raw-window", Endpoint.connecting(server.endpoint()), Wire.registry(),
                Duration.ofSeconds(5));
        raw.subscribe(Wire.SNAPSHOT, (m, ctx) -> snapshots.incrementAndGet());
        raw.subscribe(Wire.TEXT_DELTA, (m, ctx) -> deltas.incrementAndGet());
        try {
            raw.start().toCompletableFuture().get(5, TimeUnit.SECONDS);
            var host = raw.peers().stream().findFirst().orElseThrow();
            raw.action(Wire.ATTACH).emit(new Down.Attach(0), host);
            raw.action(Wire.SYNC).request(new Down.Sync(), host, Wire.SYNCED).toCompletableFuture()
                    .get(5, TimeUnit.SECONDS);
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (snapshots.get() == 0 && System.nanoTime() < until) {
                Thread.sleep(5);
            }
        } finally {
            raw.close();
        }
        assertEquals(1, snapshots.get());
        assertEquals(0, deltas.get(), "not one of the 300 deltas");

        Model second = late();
        assertEquals(model.doc().session(), second.doc().session(), "and it folds to the same session");
    }

    @Test
    void aWindowAttachingMidTurnAndMidAskSeesThemLiveAndFollowsOn() throws Exception {
        client.send("clean up");
        assertTrue(client.sync());
        feed(new AgentEvent.TextDelta(0, "Looking", ""));
        feed(new AgentEvent.ToolUse("m1", "tu1", "Bash", Json.parse("{\"command\":\"rm -rf build\"}"), ""));
        feed(new AgentEvent.PermissionRequest("r1", "Bash", Json.parse("{\"command\":\"rm -rf build\"}"), "tu1",
                Json.parse("{\"permission_suggestions\":[]}")));

        Model second = new Model();
        try (Client c = Client.connect(second, server.endpoint(), "")) {
            assertTrue(c.sync());
            assertEquals(model.doc().session(), second.doc().session());
            assertTrue(second.doc().busy(), "mid-turn");
            Turn asking = second.doc().transcript().asking().getFirst();
            assertEquals("tu1", asking.toolUseId());
            assertFalse(asking.askId().isEmpty(), "the ask can be answered from this window");

            host().lane(Host.MAIN).onEvent(result());
            assertTrue(c.sync());
            assertTrue(client.sync());
            assertEquals(model.doc().session(), second.doc().session(), "the events after the snapshot follow on");
            assertFalse(second.doc().busy());
        }
    }

    /** How many turns the conversation saved in {@code file} has; -1 while it does not read. */
    private static int saved(Path file) {
        try {
            return ConversationCodec.decode(Files.readString(file)).transcript().size();
        } catch (java.io.IOException | IllegalArgumentException e) {
            return -1;
        }
    }

    @Test
    void theHostSavesTheConversationWhenATurnEndsWithNoWindowNeeded() throws Exception {
        client.send("hello");
        assertTrue(client.sync());
        client.close();
        host().lane(Host.MAIN).onEvent(new AgentEvent.AssistantText("m1", "Hi.", ""));
        host().lane(Host.MAIN).onEvent(result());
        String id = server.state().meta().id();
        Path file = folder().resolve(ConversationFiles.FILE);
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        // The message alone is worth a save, so the file may be there before the reply is in it: wait for the reply.
        while (System.nanoTime() < until && (!Files.exists(file) || saved(file) < 2)) {
            Thread.sleep(5);
        }
        assertEquals(2, saved(file));
        client = Client.connect(model = new Model(), server.endpoint(), "");
    }

    @Test
    void aHostOnAFolderIsThatConversationAndANewOneThereCarriesItOn() throws Exception {
        assertEquals(FOLDER, server.state().meta().id(), "named by its folder");
        assertEquals(server.state().meta(), model.doc().meta(), "and its window agrees");

        client.send("hello");
        assertTrue(client.sync());
        feed(new AgentEvent.SessionInit("sess-1", "opus", "C:/work", "default", "2.1", List.of(), Json.parse("{}")));
        feed(new AgentEvent.AssistantText("m1", "Hi.", ""));
        feed(result());
        client.close();
        server.close();

        server = HostServer.start("snapshot-test-again-" + UUID.randomUUID(), new Launch("", "", "", ""),
                desk -> new Toolset(List.of(), home.resolve("mcp2.json")), queued::add, folder());
        assertEquals(FOLDER, server.state().meta().id());
        assertEquals(List.of("hello", "Hi."),
                server.state().main().transcript().turns().stream().map(Turn::text).toList(),
                "it carries on with what was saved there");
        assertEquals("sess-1", server.state().main().agent().sessionId(), "and resumes its Claude Code session");
        client = Client.connect(model = new Model(), server.endpoint(), "");
        assertTrue(client.sync());
        assertEquals(2, model.doc().transcript().size());
    }

    @Test
    void aSnapshotReadsBackAsTheSessionItWasMadeFrom() throws Exception {
        client.send("hello");
        assertTrue(client.sync());
        feed(new AgentEvent.TextDelta(0, "Half", ""));
        var s = server.state();
        assertEquals(s, SessionCodec.decode(SessionCodec.encode(s)));
    }
}
