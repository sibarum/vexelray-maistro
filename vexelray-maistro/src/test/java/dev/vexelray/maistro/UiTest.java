package dev.vexelray.maistro;

import dev.vexelray.maistro.session.MapState;
import dev.vexelray.maistro.session.Strand;
import dev.vexelray.framework.shell.Shell;
import dev.vexelray.framework.shell.VexelApplication;
import dev.vexelray.maistro.agent.AgentEvent;
import dev.vexelray.maistro.agent.Json;
import dev.vexelray.maistro.chat.Turn;
import dev.vexelray.maistro.data.Change;
import dev.vexelray.maistro.data.SessionData;
import dev.vexelray.maistro.host.Host;
import dev.vexelray.maistro.host.HostServer;
import dev.vexelray.maistro.host.Lane;
import dev.vexelray.maistro.map.Edge;
import dev.vexelray.maistro.map.MapGraph;
import dev.vexelray.maistro.map.Node;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import java.util.List;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Maistro's real tree, built headless by the generated wiring (no window, no GPU), with Claude Code's events fed to
 * the session host's lanes by hand in the order the CLI sends them, and what the host makes of them folded back
 * over the real wire before each look. No process is started: the account is never checked here, so it holds.
 */
class UiTest {

    /**
     * The application's home for this test: the host in the tree keeps conversations there as a turn ends, and none
     * of them belong in the real one.
     */
    @TempDir
    Path home;

    private Shell shell;
    private MaistroAppWiring wiring;

    @BeforeEach
    void build() {
        System.setProperty("maistro.home", home.toString());
        wiring = new MaistroAppWiring();
        shell = VexelApplication.tree(wiring, new String[] {"--host=local"});
        wiring.client().open("");
    }

    @AfterEach
    void dispose() {
        shell.disposer().close();
        System.clearProperty("maistro.home");
    }

    private Host host() {
        return ((HostOpener.InProcess) wiring.hosts()).current().host();
    }

    /** Wait until everything the host made of what came before is folded into the model. */
    private void sync() {
        try {
            assertTrue(wiring.client().sync(), "the host answered, and its events were folded");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    /** {@code e}, as strand {@code strand}'s process would say it, and what the host makes of it folded. */
    private void feed(String strand, AgentEvent e) {
        host().lane(strand).onEvent(e);
        sync();
    }

    private void send(String text) {
        wiring.client().send(text);
        sync();
    }

    private void answer(long turn, boolean allow) {
        wiring.client().answer(turn, allow);
        sync();
    }

    private void answerAlways(long turn, int n) {
        wiring.client().answerAlways(turn, n);
        sync();
    }

    private void show(String id) {
        wiring.client().show(id);
    }

    /** Branch from the focus: the new branch's id once it is made, or empty if refused. */
    private String branch() {
        boolean asked = wiring.client().branch();
        sync();
        return asked ? wiring.model().doc().shown().id() : "";
    }

    private boolean merge(String id) {
        boolean asked = wiring.client().merge(id);
        sync();
        return asked;
    }

    private boolean abandon(String id) {
        boolean asked = wiring.client().abandon(id);
        sync();
        return asked;
    }

    private HostOpener.InProcess hosts() {
        return (HostOpener.InProcess) wiring.hosts();
    }

    /** Ctrl+N: a new conversation in a host of its own, attached to. */
    private void restart() {
        wiring.client().newConversation();
        sync();
    }

    /**
     * Carry on with saved conversation {@code c} as a paused one is carried on: no host runs it, its folder holds it,
     * and opening it starts a host there that reads it back.
     */
    private boolean resume(dev.vexelray.maistro.archive.Conversation c) {
        hosts().stop(c.id());
        Path folder = dev.vexelray.maistro.archive.ConversationFiles.folder(
                dev.vexelray.gui.core.app.AppHome.of(Maistro.APP).file("sessions"), c.id());
        try {
            dev.vexelray.maistro.archive.ConversationFiles.write(folder,
                    dev.vexelray.maistro.archive.ConversationCodec.encode(c));
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        boolean asked = wiring.client().openConversation(c.id());
        sync();
        return asked;
    }

    private static void eventually(String what, BooleanSupplier test) throws InterruptedException {
        long until = System.nanoTime() + 10_000_000_000L;
        while (!test.getAsBoolean()) {
            if (System.nanoTime() > until) {
                throw new AssertionError("timed out waiting for " + what);
            }
            Thread.sleep(10);
        }
    }

    @Test
    void itStartsWithAnEmptyConversationAndEveryPaneUp() {
        Doc doc = wiring.model().doc();
        assertEquals(0, doc.transcript().size());
        assertEquals(Doc.Panes.ALL, doc.panes());
        assertFalse(doc.busy());
    }

    @Test
    void aStreamedReplyBecomesOneAgentTurn() {
        feed(Doc.MAIN, new AgentEvent.SessionInit("abc-123", "claude-opus-5-5", "C:/work", "default", "2.1",
                List.of("Read"), Json.parse("{}")));
        feed(Doc.MAIN, new AgentEvent.TextDelta(0, "Hel", ""));
        feed(Doc.MAIN, new AgentEvent.TextDelta(0, "lo", ""));
        Doc mid = wiring.model().doc();
        assertEquals("Hello", mid.transcript().last().text());
        assertTrue(mid.transcript().last().live());
        assertTrue(mid.busy());

        feed(Doc.MAIN, new AgentEvent.AssistantText("m1", "Hello.", ""));
        feed(Doc.MAIN, result(true, 0.0123, 1));
        Doc end = wiring.model().doc();
        assertEquals(1, end.transcript().size());
        Turn reply = end.transcript().last();
        assertEquals(Turn.Who.AGENT, reply.who());
        assertEquals("Hello.", reply.text());
        assertFalse(reply.live());
        assertFalse(end.busy());
        assertEquals("idle", end.activity());
        assertEquals("claude-opus-5-5", end.agent().model());
        assertEquals(0.0123, end.agent().costUsd(), 1e-9);
    }

    @Test
    void aToolCallIsATurnOfItsOwnThatEndsWithItsResult() {
        feed(Doc.MAIN, new AgentEvent.TextDelta(0, "Looking.", ""));
        feed(Doc.MAIN, new AgentEvent.ToolUse("m1", "tu1", "Bash", Json.parse("{\"command\":\"ls -la\"}"), ""));
        Turn tool = wiring.model().doc().transcript().last();
        assertEquals("TOOL · Bash", tool.heading());
        assertEquals("ls -la", tool.text());
        assertTrue(tool.live());
        assertEquals("running Bash", wiring.model().doc().activity());
        assertFalse(wiring.model().doc().transcript().turns().getFirst().live(), "the reply before it stopped");

        feed(Doc.MAIN, new AgentEvent.ToolResult("tu1", "boom\nmore", Json.parse("null"), true, ""));
        Turn done = wiring.model().doc().transcript().last();
        assertFalse(done.live());
        assertTrue(done.failed());
        assertEquals("ls -la\n→ boom …", done.text());
    }

    @Test
    void aPermissionPromptWaitsOnItsToolTurnUntilTheTurnEnds() {
        feed(Doc.MAIN, new AgentEvent.ToolUse("m1", "tu1", "Bash", Json.parse("{\"command\":\"rm -rf build\"}"), ""));
        long tool = wiring.model().doc().transcript().last().id();
        feed(Doc.MAIN, new AgentEvent.PermissionRequest("r1", "Bash",
                Json.parse("{\"command\":\"rm -rf build\"}"), "tu1", Json.parse("{}")));
        Doc doc = wiring.model().doc();
        assertEquals(1, doc.transcript().size(), "the request lands on the tool's own turn");
        assertEquals(tool, doc.transcript().asking().getFirst().id());
        assertEquals("waiting for you: Bash", doc.activity());
        assertTrue(doc.busy());

        feed(Doc.MAIN, result(false, 0, 1));
        assertEquals(Turn.Ask.LAPSED, wiring.model().doc().transcript().turns().getFirst().ask());
        answer(tool, true);
        assertEquals(Turn.Ask.LAPSED, wiring.model().doc().transcript().turns().getFirst().ask(),
                "an answer after the turn ended changes nothing");
    }

    @Test
    void aPermissionPromptForAnUnseenToolMakesItsOwnTurn() {
        feed(Doc.MAIN, new AgentEvent.PermissionRequest("r1", "Write",
                Json.parse("{\"file_path\":\"a.txt\"}"), "", Json.parse("{}")));
        Turn turn = wiring.model().doc().transcript().last();
        assertEquals("TOOL · Write", turn.heading());
        assertEquals("a.txt", turn.text());
        assertTrue(turn.asking());
    }

    @Test
    void theClisOwnSuggestionsAreOfferedInWords() {
        feed(Doc.MAIN, new AgentEvent.PermissionRequest("r1", "Bash", Json.parse("{\"command\":\"ls\"}"), "",
                Json.parse("{\"permission_suggestions\":["
                        + "{\"type\":\"addRules\",\"behavior\":\"allow\",\"destination\":\"session\","
                        + "\"rules\":[{\"toolName\":\"Bash\",\"ruleContent\":\"ls\"}]},"
                        + "{\"type\":\"addRules\",\"behavior\":\"allow\",\"destination\":\"localSettings\","
                        + "\"rules\":[{\"toolName\":\"Bash\",\"ruleContent\":\"ls\"}]},"
                        + "{\"type\":\"mystery\",\"destination\":\"session\"}]}")));
        Turn turn = wiring.model().doc().transcript().last();
        assertEquals(List.of("Always allow Bash(ls) · until Claude Code restarts",
                "Always allow Bash(ls) · in this project, for me (saved to settings)"), turn.offers());

        answerAlways(turn.id(), 5);
        assertTrue(wiring.model().doc().transcript().last().asking(), "an offer that is not there does nothing");

        feed(Doc.MAIN, result(false, 0, 1));
        Turn lapsed = wiring.model().doc().transcript().turns().stream()
                .filter(t -> t.id() == turn.id()).findFirst().orElseThrow();
        assertEquals(Turn.Ask.LAPSED, lapsed.ask());
        assertTrue(lapsed.offers().isEmpty(), "what was on offer goes when the ask does");
    }

    @Test
    void anAskWithNoProcessToAnswerIsNoted() {
        feed(Doc.MAIN, new AgentEvent.PermissionRequest("r1", "Bash", Json.parse("{}"), "", Json.parse("{}")));
        long tool = wiring.model().doc().transcript().last().id();
        answer(tool, false);
        Turn note = wiring.model().doc().transcript().last();
        assertEquals(Turn.Who.NOTE, note.who());
        assertTrue(note.failed());
    }

    @Test
    void aNewConversationStartsEmptyAndKeepsThePanes() {
        feed(Doc.MAIN, new AgentEvent.AssistantText("m1", "Hi.\n\n```maistro-map\nnode a \"A\"\n```", ""));
        feed(Doc.MAIN, result(true, 0.5, 1));
        wiring.model().toggle(Doc.Pane.CONTEXT);
        String before = wiring.model().doc().meta().id();

        restart();
        Doc doc = wiring.model().doc();
        assertEquals(0, doc.transcript().size());
        assertTrue(doc.mind().graph().isEmpty());
        assertEquals(0, doc.agent().costUsd());
        assertFalse(doc.panes().context(), "the panes stay as they were");
        assertFalse(before.equals(doc.meta().id()), "it is a different conversation");
        assertEquals("", doc.meta().title());
    }

    @Test
    void resumingBringsBackTheConversationAsSaved() {
        feed(Doc.MAIN, new AgentEvent.SessionInit("sess-old", "claude-opus-5-5", "C:/work", "default", "2.1",
                List.of(), Json.parse("{}")));
        feed(Doc.MAIN, new AgentEvent.AssistantText("m1", "Hi.\n\n```maistro-map\nnode a \"A\"\nfocus a\n```", ""));
        feed(Doc.MAIN, result(true, 0.5, 1));
        dev.vexelray.maistro.archive.Conversation saved = wiring.model().doc().session().saved(System.currentTimeMillis());

        restart();
        wiring.model().change(d -> d.withLibrary(l -> Doc.Library.OPENING));
        assertTrue(resume(saved));
        Doc doc = wiring.model().doc();
        assertEquals(saved.transcript(), doc.transcript());
        assertEquals("a", doc.mind().graph().focus().orElseThrow());
        assertEquals("sess-old", doc.agent().sessionId());
        assertEquals(0.5, doc.agent().costUsd(), 1e-9);
        assertEquals(saved.id(), doc.meta().id());
        assertFalse(doc.library().open(), "resuming closes the list");
        assertFalse(doc.busy());
    }

    @Test
    void rowsLandingAfterTheListClosedAreIgnored() {
        assertFalse(Doc.Library.CLOSED.loaded(List.of()).open());
        assertTrue(Doc.Library.OPENING.loaded(List.of()).open());
        assertFalse(Doc.Library.OPENING.loaded(List.of()).loading());
    }

    /** a — b — c — d on the main map, with a focused. */
    private void chain() {
        feed(Doc.MAIN, new AgentEvent.AssistantText("m1", """
                ```maistro-map
                node a "Alpha"
                node b "Beta"
                node c "Gamma"
                node d "Delta"
                edge a b
                edge b c
                edge c d
                focus a
                ```""", ""));
        feed(Doc.MAIN, result(true, 0.25, 1));
    }

    @Test
    void aBranchNeedsAFocusedNode() {
        assertEquals("", branch());
        assertTrue(wiring.model().doc().status().contains("Click a node"));
        assertEquals(1, wiring.model().doc().strands().size());
    }

    @Test
    void aBranchStartsFromTheFocusWithItsNeighbourhoodAndIsShown() {
        chain();
        assertEquals("b1", branch());
        Doc doc = wiring.model().doc();
        assertEquals("b1", doc.shown().id());
        Strand b = doc.shown();
        assertEquals("a", b.from());
        assertEquals("Alpha", b.label());
        assertEquals(List.of("a", "b"), b.graph().nodes().stream().map(Node::id).toList(), "depth 1");
        assertEquals(0, doc.transcript().size(), "a branch starts with nothing said");
        assertEquals(1, doc.main().transcript().size(), "the main strand is as it was");
        assertEquals("b2", branch(), "a second branch from the same node is its own");

        String prompt = Client.branchStart(b, "Why?");
        assertTrue(prompt.contains("node b \"Beta\""), prompt);
        assertFalse(prompt.contains("Gamma"), "two links away is not given: " + prompt);
        assertTrue(prompt.endsWith("Why?"));
    }

    @Test
    void aBranchsMapIsStagedNotMerged() {
        chain();
        branch();
        feed("b1", new AgentEvent.AssistantText("m2", """
                Here.

                ```maistro-map
                node x "Xi"
                edge a x
                ```""", ""));
        Doc doc = wiring.model().doc();
        Strand b = doc.strand("b1").orElseThrow();
        assertTrue(b.graph().contains("x"));
        assertFalse(doc.mind().graph().contains("x"), "the main map does not have it until a merge");
        assertEquals(List.of("staged · +1 node, +1 links"), b.transcript().last().chips());
        assertEquals("Here.", b.transcript().last().text());

        MapState drawn = doc.mind().staging(b.graph());
        assertTrue(drawn.graph().contains("x"));
        assertTrue(drawn.positions().containsKey("x"), "a staged node is placed for drawing");
        assertEquals(doc.mind().positions().get("a"), drawn.positions().get("a"), "the map's nodes stay put");
        assertEquals(doc.mind().graph(), doc.mind().staging(MapGraph.EMPTY).graph());
    }

    @Test
    void abandoningABranchDropsItAndWhatItLaterSays() {
        chain();
        branch();
        Lane old = host().lane("b1");
        assertTrue(abandon("b1"));
        Doc doc = wiring.model().doc();
        assertTrue(doc.strand("b1").isEmpty());
        assertEquals(Doc.MAIN, doc.shown().id());
        old.onEvent(new AgentEvent.TextDelta(0, "late", ""));
        sync();
        assertEquals(doc.strands(), wiring.model().doc().strands(), "a late word from it lands nowhere");
        assertFalse(abandon(Doc.MAIN), "the main strand cannot be abandoned");
    }

    @Test
    void aBusyBranchDoesNotHoldOffANewConversationAndGoesOnInItsHost() {
        chain();
        branch();
        show(Doc.MAIN);
        feed("b1", new AgentEvent.TextDelta(0, "working", ""));
        String first = wiring.model().doc().meta().id();
        restart();
        assertFalse(first.equals(wiring.model().doc().meta().id()), "a new conversation");
        assertTrue(hosts().running(first).orElseThrow().state().strand("b1").orElseThrow().busy(),
                "the branch goes on working in the first conversation's host");
    }

    @Test
    void mergingABranchAddsItsMapNotesItAndTellsMainNext() {
        chain();
        branch();
        feed("b1", new AgentEvent.AssistantText("m2", """
                Beta is really Bee, and Xi follows.

                ```maistro-map
                node b "Bee"
                node x "Xi"
                edge b x
                ```""", ""));
        feed("b1", result(true, 0.1, 1));
        assertTrue(merge("b1"));

        Doc doc = wiring.model().doc();
        assertTrue(doc.strand("b1").isEmpty(), "a merged branch goes");
        assertEquals(Doc.MAIN, doc.shown().id());
        MapGraph map = doc.mind().graph();
        assertEquals("Beta", map.node("b").orElseThrow().label());
        assertEquals("Bee", map.node("b~b1").orElseThrow().label());
        assertTrue(map.edge("b~b1", "x").isPresent());
        assertTrue(doc.mind().positions().containsKey("x"), "laid out with the rest");

        Turn note = doc.main().transcript().last();
        assertEquals(Turn.Who.NOTE, note.who());
        // Two links: b~b1 to x, and the a—b the branch was given, which follows its b to b~b1.
        assertEquals("Merged the branch from Alpha: +2 nodes, +2 links; b came in as b~b1", note.text());
        assertTrue(map.edge("a", "b~b1").isPresent());
        assertEquals(1, doc.main().news().size());
        String news = doc.main().news().getFirst();
        assertTrue(news.contains("Its last reply:\n\nBeta is really Bee, and Xi follows."), news);
        assertTrue(news.contains("node x \"Xi\""), news);
        assertTrue(news.contains("b -> b~b1"), news);
        assertFalse(news.contains("node c"), "only what was added: " + news);

        dev.vexelray.maistro.archive.Conversation saved = dev.vexelray.maistro.archive.ConversationCodec.decode(
                dev.vexelray.maistro.archive.ConversationCodec.encode(doc.session().saved(System.currentTimeMillis())));
        assertEquals(doc.main().news(), saved.news(), "what main is still to be told is kept");
        assertFalse(merge("b1"), "it is not there to merge twice");
        assertFalse(merge(Doc.MAIN));
    }

    @Test
    void aWorkingBranchIsNotMerged() {
        chain();
        branch();
        feed("b1", new AgentEvent.TextDelta(0, "still going", ""));
        assertFalse(merge("b1"));
        assertTrue(wiring.model().doc().strand("b1").isPresent());
        assertTrue(wiring.model().doc().status().contains("merge"));
    }

    @Test
    void branchesAreSavedAndComeBack() {
        chain();
        branch();
        feed("b1", new AgentEvent.SessionInit("sess-b1", "m", "C:/w", "default", "2.1", List.of(),
                Json.parse("{}")));
        feed("b1", new AgentEvent.AssistantText("m2",
                "Hm.\n\n```maistro-map\nnode x \"Xi\"\n```", ""));
        feed("b1", result(true, 0.5, 1));
        dev.vexelray.maistro.archive.Conversation saved = dev.vexelray.maistro.archive.ConversationCodec.decode(
                dev.vexelray.maistro.archive.ConversationCodec.encode(wiring.model().doc().session().saved(System.currentTimeMillis())));
        assertEquals(1, saved.branches().size());

        restart();
        assertTrue(resume(saved));
        Doc doc = wiring.model().doc();
        Strand b = doc.strand("b1").orElseThrow();
        assertEquals("a", b.from());
        assertEquals("sess-b1", b.agent().sessionId());
        assertTrue(b.graph().contains("x"));
        assertEquals(0.75, doc.totals().costUsd(), 1e-9);
        assertEquals(Doc.MAIN, doc.shown().id());
    }

    @Test
    void aNewConversationMidTurnCutsNothingOff() {
        feed(Doc.MAIN, new AgentEvent.TextDelta(0, "half a rep", ""));
        String first = wiring.model().doc().meta().id();
        restart();
        assertEquals(0, wiring.model().doc().transcript().size(), "the new one is empty");
        HostServer firstHost = hosts().running(first).orElseThrow();
        assertEquals(1, firstHost.state().main().transcript().size(), "nothing was cut off");
        assertTrue(firstHost.state().anyBusy(), "the turn goes on in its host");
    }

    @Test
    void aFailedTurnSaysSo() {
        feed(Doc.MAIN, result(false, 0, 0));
        Turn note = wiring.model().doc().transcript().last();
        assertEquals(Turn.Who.NOTE, note.who());
        assertTrue(note.failed());
    }

    @Test
    void theProcessEndingIsNotedAndLeavesNothingLive() {
        feed(Doc.MAIN, new AgentEvent.TextDelta(0, "half a rep", ""));
        feed(Doc.MAIN, new AgentEvent.ProcessExit(1));
        Doc doc = wiring.model().doc();
        assertTrue(doc.transcript().turns().stream().noneMatch(Turn::live));
        assertTrue(doc.transcript().last().failed());
        assertFalse(doc.busy());
    }

    @Test
    void aReplysMapBlockGrowsTheMapAndLeavesTheProse() {
        String reply = """
                The cache evicts by surprise.

                ```maistro-map
                node kv-cache "KV cache"
                node surprise "Surprise score" concept 0.8
                edge surprise kv-cache "drives eviction"
                focus kv-cache
                ```
                """;
        feed(Doc.MAIN, new AgentEvent.TextDelta(0, reply, ""));
        feed(Doc.MAIN, new AgentEvent.AssistantText("m1", reply, ""));
        Doc doc = wiring.model().doc();
        Turn turn = doc.transcript().last();
        assertEquals("The cache evicts by surprise.", turn.text());
        assertEquals(List.of("map · +2 nodes, +1 links", "focus · kv-cache"), turn.chips());
        assertEquals(2, doc.mind().graph().nodeCount());
        assertEquals(2, doc.mind().positions().size(), "every node is placed");
    }

    @Test
    void focusingANodeMovesTheFocusAndNothingElse() {
        String reply = """
                ```maistro-map
                node kv-cache "KV cache"
                node surprise "Surprise score"
                focus kv-cache
                ```
                """;
        feed(Doc.MAIN, new AgentEvent.AssistantText("m1", reply, ""));
        MapState before = wiring.model().doc().mind();
        assertEquals("", wiring.model().doc().anchor(), "the agent's focus is not the human's pick");

        wiring.model().pick("surprise");
        MapState after = wiring.model().doc().mind();
        assertEquals("surprise", after.graph().focus().orElseThrow());
        assertEquals("surprise", wiring.model().doc().anchor());
        assertEquals(before.positions(), after.positions(), "nothing moved");

        wiring.model().pick("no-such-node");
        assertEquals(after, wiring.model().doc().mind());

        wiring.model().unanchor();
        assertEquals("", wiring.model().doc().anchor());
        assertEquals("surprise", wiring.model().doc().mind().graph().focus().orElseThrow(), "the focus stays");
    }

    @Test
    void anAnchorIsUsedOnceAndGoesWithItsNode() {
        MapGraph graph = MapGraph.EMPTY.withNode(Node.of("a", "KV cache", 1)).withNode(Node.of("b", "Other", 1));
        Doc picked = Doc.initial().withMind(m -> m.with(graph)).picked("a");
        assertEquals("KV cache", picked.anchorNode().orElseThrow().label());
        assertEquals("", picked.unanchored().anchor(), "a message written lets it go");
        assertEquals("a", picked.withMind(m -> m.with(graph.withNode(Node.of("c", "New", 2)))).anchor(),
                "a growing map keeps it");
        assertEquals("", picked.withMind(m -> m.with(graph.carve("a", "wrong", 2))).anchor(), "a carve takes it");
    }

    @Test
    void aMessageFromANodeCarriesItsNeighbourhood() {
        MapGraph graph = MapGraph.EMPTY
                .withNode(Node.of("a", "KV cache", 1))
                .withNode(Node.of("b", "Surprise score", 1))
                .withNode(Node.of("c", "Far away", 1))
                .withEdge(new Edge("b", "a", "drives", 1))
                .withEdge(new Edge("a", "c", "", 1));
        String prompt = Client.fromNode(graph, graph.node("b").orElseThrow(), "Why?");
        assertTrue(prompt.startsWith("This message starts from the map node \"Surprise score\" (b)."), prompt);
        assertTrue(prompt.contains("node a \"KV cache\""), prompt);
        assertTrue(prompt.contains("edge b a \"drives\""), prompt);
        assertFalse(prompt.contains("Far away"), "two links away is outside: " + prompt);
        assertTrue(prompt.endsWith("```\n\nWhy?"), prompt);
    }

    @Test
    void theFocusSaysWhatItLinksTo() {
        MapGraph graph = MapGraph.EMPTY
                .withNode(Node.of("a", "KV cache", 1))
                .withNode(Node.of("b", "Surprise score", 1))
                .withNode(Node.of("c", "Eviction", 1))
                .withEdge(new Edge("b", "a", "", 1))
                .withEdge(new Edge("a", "c", "", 1));
        assertEquals("linked to Surprise score, Eviction", ContextPane.linkedTo(graph, "a"));
        assertEquals("linked to KV cache", ContextPane.linkedTo(graph, "c"));
        assertEquals("linked to nothing yet",
                ContextPane.linkedTo(graph.withNode(Node.of("d", "Alone", 1)), "d"));
    }

    @Test
    void aMapNodesLandmarkHasNoSlash() {
        assertEquals("map.node.kv-cache", Landmarks.mapNode("kv-cache"));
        assertEquals("map.node.src:Main.java", Landmarks.mapNode("src/Main.java"));
    }

    @Test
    void aPaneToggleReachesTheModel() throws Exception {
        wiring.model().toggle(Doc.Pane.CONTEXT);
        eventually("the context pane to go", () -> !wiring.model().doc().panes().context());
        assertTrue(wiring.model().doc().panes().conversation());
    }

    @Test
    void untilTheAccountIsKnownAMessageIsHeldNotSent() {
        assertEquals(Doc.Account.State.CHECKING, wiring.model().doc().account().state(), "a tree built headless "
                + "never checks, so it stays checking, and sending here starts no process");
        send("hello");
        Doc doc = wiring.model().doc();
        Turn said = doc.transcript().last();
        assertEquals(Turn.Who.HUMAN, said.who());
        assertEquals(List.of(Doc.Account.HELD), said.chips());
        assertFalse(doc.busy(), "a held message is not a turn in progress");
        assertEquals(Fold.WAITING_FOR_SIGN_IN, doc.activity());
        restart();
        assertEquals("", wiring.model().doc().transcript().turns().stream().map(Turn::text).findFirst().orElse(""),
                "and it does not hold off a new conversation");
    }

    @Test
    void signedOutShowsTheCardAndItsCommand() {
        wiring.model().change(d -> d.withAccount(a -> new Doc.Account(Doc.Account.State.SIGNED_OUT, "",
                "C:/x/claude.exe", "")));
        Doc doc = wiring.model().doc();
        assertEquals("signed out", doc.account().says());
        assertTrue(doc.account().state().holds());
        assertTrue(doc.account().state().card());
        assertEquals("C:/x/claude.exe auth login", ConversationPane.signInCommand("C:/x/claude.exe"));
        assertEquals("& \"C:/Program Files/claude.exe\" auth login",
                ConversationPane.signInCommand("C:/Program Files/claude.exe"));
        assertEquals("signed in · claude.ai",
                new Doc.Account(Doc.Account.State.SIGNED_IN, "claude.ai", "", "").says());
    }

    @Test
    void aMessageSavedWhileHeldIsNotHeldWhenResumed() {
        send("hello");
        dev.vexelray.maistro.archive.Conversation saved = wiring.model().doc().session().saved(System.currentTimeMillis());
        restart();
        assertTrue(resume(saved));
        assertTrue(wiring.model().doc().transcript().last().chips().isEmpty());
    }

    @Test
    void aToolCallIsDescribedByWhatItActsOn() {
        assertEquals("src/Main.java", Host.describe("Read", Json.parse("{\"file_path\":\"src/Main.java\"}")));
        assertEquals("{\"x\":1}", Host.describe("Other", Json.parse("{\"x\":1}")));
    }

    /** The ids of heading {@code h}'s items, in order, as the model has them. */
    private List<String> itemsOf(String h) {
        return wiring.model().doc().session().data().headings().stream().filter(x -> x.id().equals(h)).findFirst()
                .orElseThrow().items().stream().map(SessionData.Item::text).toList();
    }

    private List<String> headingIds() {
        return wiring.model().doc().session().data().headings().stream().map(SessionData.Heading::id).toList();
    }

    private long dataVersion() {
        return wiring.model().doc().session().data().version();
    }

    /** Wait until the data has moved past {@code version}: a change is made on the host's desk, after a sync. */
    private void changedSince(long version) throws InterruptedException {
        eventually("the data to change", () -> { sync(); return dataVersion() > version; });
    }

    /** {@code a}, chosen from a row's ⋯ menu, done by the pane as it shows the model now; {@code moves} if it should. */
    private void choose(ListAction a, boolean moves) throws InterruptedException {
        long before = dataVersion();
        DataPane pane = wiring.ui().context().data();
        pane.show(wiring.model().doc().session().data());
        pane.act(a);
        sync();
        if (moves) {
            changedSince(before);
        }
    }

    private String itemId(String h, String text) {
        return wiring.model().doc().session().data().headings().stream().filter(x -> x.id().equals(h)).findFirst()
                .orElseThrow().items().stream().filter(i -> i.text().equals(text)).findFirst().orElseThrow().id();
    }

    @Test
    void aRowsMenuMovesItsItemAndItsHeadingAndNothingPastEitherEnd() throws InterruptedException {
        for (String t : List.of("one", "two", "three")) {
            long before = dataVersion();
            assertTrue(wiring.client().changeData(Change.addItem("tasks", t)));
            changedSince(before);
        }
        choose(new ListAction(ListAction.Op.ITEM_DOWN, "tasks", itemId("tasks", "one")), true);
        assertEquals(List.of("two", "one", "three"), itemsOf("tasks"));
        choose(new ListAction(ListAction.Op.ITEM_UP, "tasks", itemId("tasks", "three")), true);
        assertEquals(List.of("two", "three", "one"), itemsOf("tasks"));
        choose(new ListAction(ListAction.Op.ITEM_UP, "tasks", itemId("tasks", "two")), false);
        assertEquals(List.of("two", "three", "one"), itemsOf("tasks"), "the first goes no higher");
        choose(new ListAction(ListAction.Op.ITEM_TO, "tasks", itemId("tasks", "three"), "decisions"), true);
        assertEquals(List.of("two", "one"), itemsOf("tasks"));
        assertEquals(List.of("three"), itemsOf("decisions"));

        List<String> before = headingIds();
        choose(new ListAction(ListAction.Op.HEADING_DOWN, before.getFirst(), ""), true);
        assertEquals(List.of(before.get(1), before.getFirst()), headingIds().subList(0, 2));
        String last = headingIds().getLast();
        choose(new ListAction(ListAction.Op.HEADING_DOWN, last, ""), false);
        assertEquals(last, headingIds().getLast(), "the last goes no lower");
    }

    @Test
    void undoNamesTheLatestChangeAndUndoesIt() throws InterruptedException {
        DataPane pane = wiring.ui().context().data();
        pane.show(wiring.model().doc().session().data());
        assertEquals("", pane.undoSays(), "nothing to undo yet: the line is hidden");
        long before = dataVersion();
        assertTrue(wiring.client().changeData(Change.addItem("tasks", "Fix the build")));
        changedSince(before);
        choose(new ListAction(ListAction.Op.REMOVE_ITEM, "tasks", itemId("tasks", "Fix the build")), true);
        pane.show(wiring.model().doc().session().data());
        assertEquals("removed \"Fix the build\"", pane.undoSays());

        before = dataVersion();
        wiring.client().undoData(wiring.model().doc().session().data().nextUndo().orElseThrow().version());
        changedSince(before);
        assertEquals(List.of("Fix the build"), itemsOf("tasks"), "put back");
        pane.show(wiring.model().doc().session().data());
        assertEquals("added \"Fix the build\"", pane.undoSays(), "and the line goes one further back");
    }

    private static AgentEvent.Result result(boolean success, double cost, int turns) {
        return new AgentEvent.Result(success, success ? "success" : "error_during_execution", "", "abc-123", cost,
                10, 8, turns, new AgentEvent.Usage(12, 34, 0, 0), "", Json.parse("{}"));
    }
}
