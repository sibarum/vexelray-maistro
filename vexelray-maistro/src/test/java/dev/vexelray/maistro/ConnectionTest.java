package dev.vexelray.maistro;

import dev.vexelray.maistro.author.Author;
import dev.vexelray.maistro.agent.AgentEvent;
import dev.vexelray.maistro.agent.Json;
import dev.vexelray.maistro.assets.Asset;
import dev.vexelray.maistro.data.Change;
import dev.vexelray.maistro.chat.Turn;
import dev.vexelray.maistro.host.Host;
import dev.vexelray.maistro.host.HostServer;
import dev.vexelray.maistro.host.Launch;
import dev.vexelray.maistro.session.SessionFold;
import dev.vexelray.maistro.session.SessionState;
import dev.vexelray.maistro.tools.McpServer;
import dev.vexelray.maistro.tools.Toolset;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The window's connection to its session host (docs/sessions.md, slice 3a): starting, attached and paused; messages
 * held until a host is attached; Stop; a host that dies; and Resume carrying the conversation on in a new host. Hosts
 * are in this process ({@link HostOpener.InProcess}), and the account is never checked, so no agent process starts:
 * what an agent says is fed to the host's lane by hand.
 */
class ConnectionTest {

    @TempDir
    Path home;

    private HostOpener.InProcess hosts;
    private Model model;
    private Client client;

    @BeforeEach
    void setUp() {
        hosts = new HostOpener.InProcess(new Launch(home.resolve("no-claude.exe").toString(), "", "", ""),
                (folder, desk) -> new Toolset(List.of(new McpServer("maistro", "test", List.of())),
                        folder.resolve("mcp.json")),
                home.resolve("sessions"));
        model = new Model();
        client = new Client(model, hosts, "");
    }

    @AfterEach
    void tearDown() {
        client.close();
        hosts.close();
    }

    private Host host() {
        return hosts.current().host();
    }

    private void feed(AgentEvent e) throws InterruptedException {
        host().lane(Host.MAIN).onEvent(e);
        assertTrue(client.sync());
    }

    /** Wait until the model says {@code what}. */
    private void await(Predicate<Doc> what, String why) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!what.test(model.doc()) && System.nanoTime() < until) {
            Thread.sleep(5);
        }
        assertTrue(what.test(model.doc()), why + "; the window has: " + model.doc().connection());
    }

    private List<String> transcript() {
        return model.doc().strand(Doc.MAIN).orElseThrow().transcript().turns().stream().map(Turn::text).toList();
    }

    private void attached() throws InterruptedException {
        client.open("");
        assertTrue(client.awaitAttached());
        assertTrue(client.sync());
        assertEquals(Doc.Connection.State.ATTACHED, model.doc().connection().state());
    }

    @Test
    void theWindowStartsStartingAndIsAttachedOnceItHasAHost() throws Exception {
        assertEquals(Doc.Connection.State.STARTING, model.doc().connection().state());
        attached();
        assertEquals("host: running", model.doc().connection().says());
    }

    @Test
    void aMessageSaidBeforeTheHostIsAttachedWaitsAndThenGoes() throws Exception {
        // An opener whose answer comes later, as a process host's does from its job.
        HostServer[] later = new HostServer[1];
        HostOpener slow = (attempt, conversation) -> Optional.empty();
        try (Client c = new Client(model, slow, "")) {
            c.open("");
            c.send("early");
            assertTrue(transcript().isEmpty(), "nothing to say it to yet");
            later[0] = HostServer.start("connection-test-late", new Launch("", "", "", ""),
                    desk -> new Toolset(List.of(), home.resolve("late-mcp.json")), (Path) null);
            c.opened(1, later[0].endpoint(), "");
            assertTrue(c.sync());
            assertEquals(List.of("early"), transcript(), "it went once a host was attached");
        } finally {
            if (later[0] != null) {
                later[0].close();
            }
        }
    }

    @Test
    void stoppingEndsATurnInProgressPausesAndResumeCarriesOnInANewHost() throws Exception {
        attached();
        client.send("clean up");
        assertTrue(client.sync());
        feed(new AgentEvent.ToolUse("m1", "tu1", "Bash", Json.parse("{\"command\":\"rm -rf build\"}"), ""));
        feed(new AgentEvent.PermissionRequest("r1", "Bash", Json.parse("{\"command\":\"rm -rf build\"}"), "tu1",
                Json.parse("{}")));
        assertTrue(model.doc().busy());
        HostServer first = hosts.current();
        String id = model.doc().meta().id();

        assertTrue(client.stop());
        await(d -> d.connection().isPaused(), "stopped, it is paused");
        assertEquals("Stopped.", model.doc().connection().why(), "told to stop, not taken for a host that died");
        assertFalse(model.doc().busy(), "the turn in progress ended");
        assertEquals(Turn.Ask.LAPSED, model.doc().transcript().turns().get(1).ask(), "the ask waiting lapsed");
        assertEquals(SessionFold.STOPPED, model.doc().transcript().last().text());

        assertTrue(client.resumeHost());
        assertTrue(client.awaitAttached());
        assertTrue(client.sync());
        assertNotSame(first, hosts.current(), "a new host");
        assertEquals(id, model.doc().meta().id(), "carrying on the same conversation");
        assertEquals(id, hosts.current().state().meta().id(), "and the new host has it too");
        assertEquals("clean up", transcript().getFirst());
        assertEquals(Doc.Connection.State.ATTACHED, model.doc().connection().state());
    }

    @Test
    void aHostThatGoesWithoutBeingStoppedLeavesTheConversationPausedSayingSo() throws Exception {
        attached();
        client.send("hello");
        assertTrue(client.sync());
        hosts.current().close();
        await(d -> d.connection().isPaused(), "the host went");
        assertTrue(model.doc().connection().why().contains("ended unexpectedly"), model.doc().connection().why());
        assertEquals(List.of("hello"), transcript(), "what was folded stays");
    }

    @Test
    void aMessageSaidWhilePausedStartsAHostAndGoesThere() throws Exception {
        attached();
        client.send("one");
        assertTrue(client.sync());
        assertTrue(client.stop());
        await(d -> d.connection().isPaused(), "stopped");

        client.send("two");
        assertTrue(client.awaitAttached());
        assertTrue(client.sync());
        assertEquals("one", transcript().getFirst());
        assertEquals("two", transcript().getLast(), "said while paused, it went to the new host");
    }

    @Test
    void aNewConversationIsAHostOfItsOwnAndTheOldOneGoesOnMidTurn() throws Exception {
        attached();
        client.send("first");
        assertTrue(client.sync());
        feed(new AgentEvent.TextDelta(0, "Working", ""));
        String first = model.doc().meta().id();
        HostServer firstHost = hosts.current();
        assertTrue(model.doc().busy());

        client.newConversation();
        assertTrue(client.awaitAttached());
        assertTrue(client.sync());
        assertNotSame(firstHost, hosts.current(), "a host of its own");
        assertFalse(first.equals(model.doc().meta().id()), "a new conversation");
        assertEquals(hosts.current().state().meta().id(), model.doc().meta().id(), "named by its folder");
        assertTrue(transcript().isEmpty());
        assertEquals("New conversation", model.doc().status());
        assertTrue(hosts.running(first).isPresent(), "the first goes on");
        assertTrue(firstHost.state().anyBusy(), "mid-turn");
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        List<String> listed = List.of();
        while (!listed.contains(first) && System.nanoTime() < until) {
            listed = new ListConversations().run(new Work.ListAll(home.resolve("conversations"),
                    home.resolve("sessions"))).rows().stream().map(dev.vexelray.maistro.archive.Summary::id).toList();
        }
        assertTrue(listed.contains(first), "saved as it was said, so listed though its first turn is not over");

        assertTrue(client.openConversation(first));
        assertTrue(client.awaitAttached());
        assertTrue(client.sync());
        assertSameHost(firstHost);
        assertEquals(first, model.doc().meta().id());
        assertEquals(List.of("first", "Working"), transcript(), "back where it got to");
        assertTrue(model.doc().busy(), "still mid-turn");
        assertFalse(client.openConversation(first), "picking the one on screen changes nothing");
    }

    private void assertSameHost(HostServer expected) {
        assertTrue(expected == hosts.current(), "attached to the host already running it");
    }

    @Test
    void openingAPausedConversationStartsAHostOnItsFolderThatCarriesItOn() throws Exception {
        attached();
        client.send("hello");
        assertTrue(client.sync());
        feed(new AgentEvent.AssistantText("m1", "Hi.", ""));
        feed(new AgentEvent.Result(true, "success", "", "s-1", 0.1, 1, 1, 1, new AgentEvent.Usage(1, 1, 0, 0), "",
                Json.parse("{}")));
        String first = model.doc().meta().id();
        assertTrue(client.stop());
        await(d -> d.connection().isPaused(), "stopped");
        assertTrue(hosts.running(first).isEmpty(), "no host runs it now");

        client.newConversation();
        assertTrue(client.awaitAttached());
        assertTrue(client.openConversation(first));
        assertTrue(client.awaitAttached());
        assertTrue(client.sync());
        assertEquals(first, model.doc().meta().id());
        assertEquals(List.of("hello", "Hi."), transcript(), "read back from its folder by its new host");
    }

    @Test
    void aWindowStartedOnAConversationOpensThatOne() throws Exception {
        attached();
        client.send("the one to open");
        assertTrue(client.sync());
        String wanted = model.doc().meta().id();
        client.newConversation();
        assertTrue(client.awaitAttached());

        Model other = new Model();
        try (Client second = new Client(other, hosts, "", wanted, false)) {
            second.openFirst();
            assertTrue(second.awaitAttached());
            assertTrue(second.sync());
            assertEquals(wanted, other.doc().meta().id(), "--open's conversation, not the newest");
            assertEquals("the one to open", other.doc().transcript().turns().getFirst().text());
        }
    }

    @Test
    void anAskWaitingWithNoWindowIsToldOnceAndOpeningOnItLandsThere() throws Exception {
        attached();
        HostServer first = hosts.current();
        List<SessionState.WaitingAsk> told = new CopyOnWriteArrayList<>();
        List<Boolean> waits = new CopyOnWriteArrayList<>();
        first.onAsks(told::add, waits::add);
        client.send("clean up");
        assertTrue(client.sync());
        feed(new AgentEvent.ToolUse("m1", "tu1", "Bash", Json.parse("{\"command\":\"rm -rf build\"}"), ""));
        feed(new AgentEvent.PermissionRequest("r1", "Bash", Json.parse("{\"command\":\"rm -rf build\"}"), "tu1",
                Json.parse("{}")));
        assertTrue(told.isEmpty(), "a window is attached: it shows the ask itself");
        assertEquals(List.of(false, true), waits, "but the icon hears that an ask waits");
        String id = model.doc().meta().id();

        client.newConversation();
        assertTrue(client.awaitAttached());
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (told.isEmpty() && System.nanoTime() < until) {
            Thread.sleep(5);
        }
        assertEquals(1, told.size(), "the window left with the ask waiting: told of it");
        assertEquals(SessionState.MAIN, told.getFirst().strand());
        assertEquals("Bash", told.getFirst().tool());

        assertTrue(client.openConversation(id, true));
        assertTrue(client.awaitAttached());
        assertTrue(client.sync());
        assertEquals(id, model.doc().meta().id());
        assertEquals(Doc.MAIN, model.doc().showing(), "on the strand holding the ask");
        assertFalse(model.doc().landOnAsk(), "landed");
        assertEquals(1, model.doc().transcript().asking().size(), "with Allow and Deny there");

        client.newConversation();
        assertTrue(client.awaitAttached());
        Thread.sleep(50);
        assertEquals(1, told.size(), "the same ask is told of once");
    }

    @Test
    void theAssetsAreTheHostsToCheckAndOutliveIt() throws Exception {
        attached();
        Path lib = java.nio.file.Files.createDirectories(home.resolve("lib"));
        String real = lib.toRealPath().toString();

        assertTrue(client.addAsset(lib.toString()));
        await(d -> d.session().assets().find(real).isPresent(), "listed as the host found it");
        assertEquals(Asset.Kind.FOLDER, model.doc().session().assets().find(real).orElseThrow().kind());
        assertEquals(Author.PERSON, model.doc().session().assets().find(real).orElseThrow().by());

        assertTrue(client.addAsset(home.resolve("no-such").toString()));
        await(d -> d.status().startsWith("There is nothing at"), "refused, saying why");
        assertEquals(1, model.doc().session().assets().entries().size());

        assertTrue(client.addAsset("https://docs.example.com"));
        assertTrue(client.noteAsset(real, "the shared library"));
        await(d -> d.session().assets().entries().size() == 2
                && d.session().assets().find(real).orElseThrow().note().equals("the shared library"), "noted");
        assertEquals(hosts.current().state().assets(), model.doc().session().assets(), "the host has it too");
        assertTrue(client.removeAsset("https://docs.example.com"));
        await(d -> d.session().assets().entries().size() == 1, "taken out");
        assertTrue(hosts.current().host().assets().find(real).isPresent(), "what a strand would be started with");

        // Kept with nothing said yet, and carried on by a new host.
        assertTrue(client.stop());
        await(d -> d.connection().isPaused(), "stopped");
        assertTrue(client.resumeHost());
        assertTrue(client.awaitAttached());
        assertTrue(client.sync());
        assertEquals(List.of(real), model.doc().session().assets().folders());
        assertEquals(List.of(real), hosts.current().host().assets().folders());
    }

    @Test
    void theListsAreTheHostsToKeepAndOutliveIt() throws Exception {
        attached();
        assertTrue(client.changeData(Change.addItem("tasks", "Fix the build")));
        await(d -> d.session().data().heading("tasks").orElseThrow().items().size() == 1, "added");
        String id = model.doc().session().data().heading("tasks").orElseThrow().items().getFirst().id();
        assertTrue(client.changeData(Change.tickItem(id, true)));
        assertTrue(client.changeData(Change.addHeading("Risks", Change.END)));
        await(d -> d.session().data().version() == 3, "ticked, and a heading added");
        assertTrue(model.doc().session().data().item(id).orElseThrow().done());
        assertEquals("Risks", model.doc().session().data().headings().getLast().name());
        assertEquals(hosts.current().state().data(), model.doc().session().data(), "the host has it too");

        assertTrue(client.changeData(Change.renameHeading("tasks", "Risks")));
        await(d -> d.status().startsWith("There is already a heading called Risks"), "refused, saying why");
        assertEquals(3, model.doc().session().data().version());

        // Kept in its own log with nothing said, and read back by a new host.
        assertTrue(client.stop());
        await(d -> d.connection().isPaused(), "stopped");
        assertTrue(client.resumeHost());
        assertTrue(client.awaitAttached());
        assertTrue(client.sync());
        assertEquals(3, model.doc().session().data().version());
        assertTrue(model.doc().session().data().item(id).orElseThrow().done());
        assertEquals(3, hosts.current().host().data().version());
    }

    @Test
    void aListChangeWithNoHostSaysSo() {
        assertFalse(client.changeData(Change.addItem("tasks", "x")));
        assertEquals(Client.NO_HOST_FOR_DATA, model.doc().status());
        assertFalse(client.changeData(Change.addItem("tasks", " ")));
        assertEquals("Type the item to add.", model.doc().status());
    }

    @Test
    void anAssetChangeWithNoHostSaysSo() {
        assertFalse(client.addAsset("C:/x"));
        assertEquals(Client.NO_HOST_FOR_ASSETS, model.doc().status());
        assertFalse(client.addAsset("  "));
        assertEquals("Type a folder, a file or a web address to add.", model.doc().status());
    }

    @Test
    void stopWithNoHostSaysSo() {
        assertFalse(client.stop());
        assertEquals("There is no session host to stop.", model.doc().status());
    }
}
