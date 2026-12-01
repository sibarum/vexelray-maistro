package dev.vexelray.maistro.host;

import dev.vexelray.maistro.author.Author;
import dev.vexelray.maistro.agent.AgentEvent;
import dev.vexelray.maistro.agent.AgentSession;
import dev.vexelray.maistro.agent.Compaction;
import dev.vexelray.maistro.archive.ConversationCodec;
import dev.vexelray.maistro.session.SessionState;
import dev.vexelray.maistro.agent.Json;
import dev.vexelray.maistro.assets.AssetDesk;
import dev.vexelray.maistro.data.Change;
import dev.vexelray.maistro.data.DataFile;
import dev.vexelray.maistro.data.SessionData;
import dev.vexelray.maistro.tools.McpServer;
import dev.vexelray.maistro.tools.Toolset;
import dev.vexelray.maistro.wire.Down;
import dev.vexelray.maistro.wire.Up;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sibarum.elektro.queue.message.MessageType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.LongFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The host with no window and no wire: commands are called as the server would call them, a process's events are fed
 * to a lane as its reader would, and what comes out is the list of events. Work the host hands its executor waits in a
 * queue until the test runs it, so "a message starts nothing until a drain runs" can be seen.
 */
class HostTest {

    @TempDir
    Path home;

    private final List<Up.Event> events = new ArrayList<>();
    private final List<Runnable> queued = new ArrayList<>();
    private Host host;

    /** Every event, numbered in the order made; {@code over} marks one that started the log again. */
    private final class Recorded implements Events {

        private long seq;

        @Override
        public synchronized <T extends Up.Event> void emit(MessageType<T> type, LongFunction<T> event) {
            events.add(event.apply(++seq));
        }

        @Override
        public synchronized <T extends Up.Event> void startOver(MessageType<T> type, LongFunction<T> event) {
            events.add(event.apply(++seq));
        }
    }

    @BeforeEach
    void setUp() {
        Toolset tools = new Toolset(List.of(new McpServer("maistro", "test", List.of())), home.resolve("mcp.json"));
        host = new Host(new Launch(home.resolve("no-claude.exe").toString(), "", "", ""), desk -> tools, new Recorded(),
                queued::add);
    }

    @AfterEach
    void tearDown() {
        host.close();
    }

    private <T> List<T> of(Class<T> kind) {
        return events.stream().filter(kind::isInstance).map(kind::cast).toList();
    }

    private void runQueued() {
        List<Runnable> now = new ArrayList<>(queued);
        queued.clear();
        now.forEach(Runnable::run);
    }

    private static Down.Say say(String strand, String text) {
        return new Down.Say(strand, text, text, List.of(), 0);
    }

    private boolean saysNotFound() {
        return of(Up.Failed.class).stream().anyMatch(f -> f.text().startsWith("Claude Code was not found"));
    }

    @Test
    void untilAClientSaysOtherwiseAMessageIsHeld() {
        host.say(say(Host.MAIN, "hello"));
        assertTrue(of(Up.HumanSaid.class).getFirst().held());
        assertTrue(queued.isEmpty(), "nothing is on its way to a process");

        host.account(false);
        assertEquals(1, of(Up.Released.class).size());
        assertEquals(1, queued.size(), "let go, it is delivered");
    }

    @Test
    void sayingSomethingStartsNothingAndAsksForOneDrain() {
        host.account(false);
        host.say(say(Host.MAIN, "one"));
        host.say(say(Host.MAIN, "two"));
        assertEquals(List.of("one", "two"), of(Up.HumanSaid.class).stream().map(Up.HumanSaid::text).toList());
        assertFalse(of(Up.HumanSaid.class).getFirst().held());
        assertEquals(1, queued.size(), "one drain carries both");
        assertFalse(saysNotFound(), "nothing looked for the CLI on the thread commands arrive on");
    }

    @Test
    void theDrainIsWhatLooksForTheCli() {
        host.account(false);
        host.say(say(Host.MAIN, "one"));
        runQueued();
        assertTrue(saysNotFound());
    }

    @Test
    void aMessageAfterADrainAsksForAnother() {
        host.account(false);
        host.say(say(Host.MAIN, "one"));
        runQueued();
        host.say(say(Host.MAIN, "two"));
        assertEquals(1, queued.size());
    }

    @Test
    void eventsAreNumberedInTheOrderTheyWereMade() {
        host.say(say(Host.MAIN, "one"));
        host.lane(Host.MAIN).onTextDelta(new AgentEvent.TextDelta(0, "a", ""));
        host.lane(Host.MAIN).onTextDelta(new AgentEvent.TextDelta(0, "b", ""));
        assertEquals(List.of(1L, 2L, 3L), events.stream().map(Up.Event::seq).toList());
        assertEquals(Host.MAIN, events.getLast().strand());
    }

    /** As the CLI ends a turn it could not take for want of a sign-in (real-not-logged-in.jsonl). */
    private void notLoggedIn() {
        String why = "Not logged in · Please run /login";
        host.lane(Host.MAIN).onApiError(new AgentEvent.ApiError(Host.AUTHENTICATION_FAILED, why));
        host.lane(Host.MAIN).onResult(new AgentEvent.Result(false, "success", why, "s-1", 0, 0, 0, 1,
                new AgentEvent.Usage(0, 0, 0, 0), "", Json.parse("{}")));
    }

    @Test
    void losingTheSignInKeepsTheMessageThatFailedAndHoldsWhatComesNext() {
        host.account(false);
        host.say(say(Host.MAIN, "one"));
        host.lane(Host.MAIN).wrote("one");
        host.say(say(Host.MAIN, "two"));
        host.lane(Host.MAIN).wrote("two");
        notLoggedIn();

        Up.SignInLost lost = of(Up.SignInLost.class).getFirst();
        assertTrue(lost.kept());
        assertEquals(1, lost.later(), "the one that failed is the one with a message said after it");
        Up.TurnEnded ended = of(Up.TurnEnded.class).getFirst();
        assertTrue(ended.waiting());
        assertTrue(ended.signedOut(), "the sign-in card says it; the end of the turn says nothing more");
        assertTrue(host.holds());

        host.say(say(Host.MAIN, "three"));
        assertTrue(of(Up.HumanSaid.class).getLast().held());
    }

    /** A turn ended as the CLI ends one: {@code total} is what its process has spent since it started. */
    private void ended(double total) {
        host.lane(Host.MAIN).onResult(new AgentEvent.Result(true, "success", "", "s-1", total, 0, 0, 1,
                new AgentEvent.Usage(0, 0, 0, 0), "", Json.parse("{}")));
    }

    @Test
    void aTurnCostsWhatItsProcesssTotalGrewByAndANewProcessCountsFromNothing() {
        ended(0.1073);
        ended(0.1659);
        host.account(false);
        host.say(say(Host.MAIN, "again"));
        runQueued();                              // another process is looked for: what it says counts from nothing
        ended(0.0500);
        List<Double> costs = of(Up.TurnEnded.class).stream().map(Up.TurnEnded::costUsd).toList();
        assertEquals(3, costs.size());
        assertEquals(0.1073, costs.get(0), 1e-9);
        assertEquals(0.0586, costs.get(1), 1e-9);
        assertEquals(0.0500, costs.get(2), 1e-9);
    }

    @Test
    void aCompactionIsNotedInTheTranscript() {
        host.lane(Host.MAIN).onCompacted(new AgentEvent.Compacted("manual", 5664, 2245, "s-1"));
        host.lane(Host.MAIN).onCompacted(new AgentEvent.Compacted("auto", 180000, 31000, "s-1"));
        List<Up.Note> notes = of(Up.Note.class);
        assertEquals(List.of("Compacted the conversation: 5,664 tokens to 2,245, as a summary.",
                        "The conversation filled the context and was compacted: 180,000 tokens to 31,000, as a summary."),
                notes.stream().map(Up.Note::text).toList());
        assertFalse(notes.getFirst().failed());
        assertEquals(Host.MAIN, notes.getFirst().strand());
    }

    @Test
    void aSlashCommandIsOneOnlyAtTheStart() {
        assertTrue(Lane.isCommand("/compact"));
        assertTrue(Lane.isCommand("  /compact keep the paths"));
        assertFalse(Lane.isCommand("[Maistro: the lists]\n\n/compact"));
        assertFalse(Lane.isCommand("compact /now"));
    }

    @Test
    void compactingIsSaidAndAFailureIsNoted() {
        Lane main = host.lane(Host.MAIN);
        main.onStatus(new AgentEvent.Status("compacting", "s-1"));
        main.onStatus(new AgentEvent.Status("", "s-1", "failed", "too_few_groups"));
        main.onStatus(new AgentEvent.Status("", "s-1", "success", ""));
        main.onStatus(new AgentEvent.Status("requesting", "s-1"));
        assertEquals(1, of(Up.Compacting.class).size());
        assertEquals(List.of("Claude Code could not compact the conversation (too_few_groups): it goes on as it was."),
                of(Up.Note.class).stream().map(Up.Note::text).toList());
        assertFalse(of(Up.Note.class).getFirst().failed(), "the conversation goes on; nothing failed that needs doing");
    }

    @Test
    void signingInAgainSendsTheKeptMessage() {
        host.account(false);
        host.say(say(Host.MAIN, "hello"));
        runQueued();                              // the drain is done with; here it finds no CLI
        host.lane(Host.MAIN).wrote("hello");      // as if it had written it
        notLoggedIn();
        assertTrue(queued.isEmpty());

        host.account(false);
        assertEquals(1, of(Up.Released.class).size());
        assertEquals(1, queued.size());
    }

    @Test
    void anotherErrorIsANote() {
        host.lane(Host.MAIN).onApiError(new AgentEvent.ApiError("rate_limit", "Slow down"));
        assertEquals("Slow down", of(Up.Note.class).getFirst().text());
        assertTrue(of(Up.SignInLost.class).isEmpty());
    }

    @Test
    void thinkingIsSaidOnceARun() {
        host.lane(Host.MAIN).onThinkingDelta(new AgentEvent.ThinkingDelta(0, "hm", ""));
        host.lane(Host.MAIN).onThinkingDelta(new AgentEvent.ThinkingDelta(0, "hm", ""));
        host.lane(Host.MAIN).onTextDelta(new AgentEvent.TextDelta(0, "So.", ""));
        host.lane(Host.MAIN).onThinkingDelta(new AgentEvent.ThinkingDelta(0, "hm", ""));
        assertEquals(2, of(Up.Thinking.class).size());
    }

    @Test
    void aToolsResultIsSaidOnlyForACallItSawStart() {
        host.lane(Host.MAIN).onToolResult(new AgentEvent.ToolResult("tu0", "x", Json.parse("null"), false, ""));
        host.lane(Host.MAIN).onToolUse(new AgentEvent.ToolUse("m1", "tu1", "Bash", Json.parse("{\"command\":\"ls\"}"),
                ""));
        host.lane(Host.MAIN).onToolResult(new AgentEvent.ToolResult("tu1", "a\nb", Json.parse("null"), false, ""));
        assertEquals("ls", of(Up.ToolStarted.class).getFirst().detail());
        assertEquals(List.of("tu1"), of(Up.ToolEnded.class).stream().map(Up.ToolEnded::toolUseId).toList());
        assertEquals("a …", of(Up.ToolEnded.class).getFirst().preview());
    }

    @Test
    void anAskNamesItsCallOnlyIfTheLaneSawIt() {
        host.lane(Host.MAIN).onToolUse(new AgentEvent.ToolUse("m1", "tu1", "Bash", Json.parse("{}"), ""));
        host.lane(Host.MAIN).onPermissionRequest(new AgentEvent.PermissionRequest("r1", "Bash", Json.parse("{}"), "tu1",
                Json.parse("{}")));
        host.lane(Host.MAIN).onPermissionRequest(new AgentEvent.PermissionRequest("r2", "Write", Json.parse("{}"), "tu9",
                Json.parse("{}")));
        List<Up.AskOpened> asks = of(Up.AskOpened.class);
        assertEquals("tu1", asks.get(0).toolUseId());
        assertEquals("", asks.get(1).toolUseId(), "a call this process never started gets a turn of its own");
    }

    @Test
    void anAnswerGoesOnlyToAnOpenAsk() {
        host.lane(Host.MAIN).onPermissionRequest(new AgentEvent.PermissionRequest("r1", "Bash", Json.parse("{}"), "",
                Json.parse("{}")));
        host.answer(Host.MAIN, "r9", true);
        assertTrue(of(Up.Failed.class).isEmpty(), "no such ask: nothing to say");
        host.answer(Host.MAIN, "r1", true);
        assertTrue(of(Up.Failed.class).getFirst().text().contains("process has gone"));
        host.answer(Host.MAIN, "r1", true);
        assertEquals(1, of(Up.Failed.class).size(), "a second answer does nothing");
    }

    @Test
    void branchesAreNamedInTurn() {
        host.branch("a");
        host.branch("a");
        assertEquals(List.of("b1", "b2"), of(Up.Branched.class).stream().map(Up.Branched::strand).toList());
    }

    @Test
    void aWorkingBranchIsNotMerged() {
        host.account(false);
        host.branch("a");
        host.say(say("b1", "go"));          // queued for its process: a turn on its way
        host.merge("b1");
        assertTrue(of(Up.Merged.class).isEmpty());
        assertEquals(Host.BRANCH_BUSY, of(Up.Status.class).getLast().text());
    }

    @Test
    void theCompactionChangesForEveryStrandAndIsSaidOnce() {
        assertEquals(Compaction.CLAUDE_CODE, host.compaction(), "as the launch says, which here is nothing");
        host.compactAs(true, 70, 200_000);
        host.compactAs(true, 70, 200_000);
        List<Up.CompactionSet> set = of(Up.CompactionSet.class);
        assertEquals(1, set.size(), "the same again says nothing");
        assertEquals(70, set.getFirst().percent());
        assertEquals(Compaction.KEEP, set.getFirst().keep(), "what a summary keeps stays the host's");
        assertEquals(new Compaction(true, 70, 200_000, Compaction.KEEP), host.compaction());
        AgentSession.Options o = host.agentOptions(Path.of("claude.exe"));
        assertEquals("70", o.environment().get("CLAUDE_AUTOCOMPACT_PCT_OVERRIDE"));
        assertTrue(o.appendSystemPrompt().contains("## Compact Instructions"));
    }

    @Test
    void resumingTakesTheConversationsCompaction() {
        Compaction off = new Compaction(false, 0, 0, "Keep every path.");
        host.resume(ConversationCodec.encode(SessionState.startingAt(1).withCompaction(off).saved(2)));
        assertEquals(off, host.compaction());
        assertEquals("1", host.agentOptions(Path.of("claude.exe")).environment().get("DISABLE_AUTO_COMPACT"));
    }

    @Test
    void anAbandonedBranchSaysAndDeliversNothingMore() {
        host.account(false);
        host.branch("a");
        Lane b1 = host.lane("b1");
        host.say(say("b1", "go"));
        host.abandon("b1");
        assertEquals(1, of(Up.Abandoned.class).size());
        int before = events.size();
        runQueued();
        b1.onTextDelta(new AgentEvent.TextDelta(0, "late", ""));
        assertEquals(before, events.size(), "nothing from a retired lane, not even a missing CLI");
        host.abandon(Host.MAIN);
        assertEquals(1, of(Up.Abandoned.class).size(), "the main strand cannot be abandoned");
    }

    @Test
    void aConversationThatCannotBeReadIsNotResumed() {
        host.resume("not json");
        assertTrue(of(Up.Resumed.class).isEmpty());
        assertTrue(of(Up.Status.class).getFirst().text().startsWith("Could not open that conversation"));
    }

    @Test
    void aToolCallIsDescribedByWhatItActsOn() {
        assertEquals("src/Main.java", Host.describe("Read", Json.parse("{\"file_path\":\"src/Main.java\"}")));
        assertEquals("{\"x\":1}", Host.describe("Other", Json.parse("{\"x\":1}")));
    }

    // ------------------------------------------------------------------ the agent's assets

    private AssetDesk.Change made(CompletableFuture<AssetDesk.Change> f) throws Exception {
        return f.get(5, TimeUnit.SECONDS);
    }

    @Test
    void theAgentsRefusalIsSaidToItAndNotOnTheStatusLine() throws Exception {
        AssetDesk.Change c = made(host.desk().add("no-such-folder", "", Author.AGENT));
        assertFalse(c.done());
        assertTrue(c.said().startsWith("There is nothing at "), c.said());
        assertTrue(of(Up.Status.class).isEmpty(), "the agent reads it in its tool's answer");

        made(host.desk().add("no-such-folder", "", Author.PERSON));
        assertEquals(1, of(Up.Status.class).size(), "the person reads it on the status line");
    }

    @Test
    void anAssetIsFoundByAnotherSpellingOfItsPath() throws Exception {
        Path lib = Files.createDirectories(home.resolve("lib"));
        AssetDesk.Change added = made(host.desk().add(lib.toString(), "", Author.AGENT));
        assertTrue(added.done(), added.said());
        assertEquals(Author.AGENT, added.asset().by());
        assertEquals("agent", of(Up.AssetAdded.class).getFirst().by());

        AssetDesk.Change noted = made(host.desk().note(lib + "/./", "the library"));
        assertTrue(noted.done(), noted.said());
        assertEquals("the library", host.assets().entries().getFirst().note());

        AssetDesk.Change again = made(host.desk().add(lib.toString(), "", Author.AGENT));
        assertTrue(again.said().contains("already an asset"), again.said());
        assertEquals(1, of(Up.AssetAdded.class).size(), "nothing changed, nothing said");

        AssetDesk.Change gone = made(host.desk().remove(lib + "/./"));
        assertTrue(gone.done(), gone.said());
        assertTrue(host.assets().isEmpty());
        AssetDesk.Change twice = made(host.desk().remove(lib.toString()));
        assertFalse(twice.done(), "what is not listed cannot be taken out");
        assertTrue(twice.said().endsWith("The assets are: none."), twice.said());
    }

    @Test
    void aChangeAskedForAsTheHostEndsIsRefusedNotLeftWaiting() throws Exception {
        host.close();
        AssetDesk.Change c = made(host.desk().add(home.toString(), "", Author.AGENT));
        assertFalse(c.done());
        assertEquals(Host.CLOSING, c.said());
    }

    @Test
    void aChangeToTheListsIsKeptInTheLogAndAPersonsRefusalIsOnTheStatusLine() throws Exception {
        Path folder = java.nio.file.Files.createDirectories(home.resolve("session"));
        assertEquals(SessionData.START, host.keepDataIn(DataFile.in(folder)));
        SessionData.Applied a = host.changeData(Change.addItem("tasks", "Fix the build")).get(5, TimeUnit.SECONDS);
        assertTrue(a.ok(), a.refused());
        assertEquals("i1", of(Up.DataChanged.class).getFirst().id());
        assertEquals("person", of(Up.DataChanged.class).getFirst().by());

        SessionData.Applied agent = host.changeData(Change.renameHeading("tasks", "Decisions").madeBy(Author.AGENT, 1, 0))
                .get(5, TimeUnit.SECONDS);
        assertFalse(agent.ok());
        assertTrue(of(Up.Status.class).isEmpty(), "the agent reads its refusal in its tool's answer");
        host.changeData(Change.renameHeading("tasks", "Decisions")).get(5, TimeUnit.SECONDS);
        assertEquals(1, of(Up.Status.class).size(), "the person reads it on the status line");

        assertEquals(1, DataFile.in(folder).read().size(), "only what was applied is kept");
        assertEquals(host.data(), SessionData.fold(DataFile.in(folder).read()));
    }

    @Test
    void anUndoIsKeptInTheLogAsTheUndoOfItsVersionAndOneNamedLateIsRefused() throws Exception {
        Path folder = java.nio.file.Files.createDirectories(home.resolve("session"));
        host.keepDataIn(DataFile.in(folder));
        host.changeData(Change.addItem("tasks", "Fix the build").madeBy(Author.AGENT, 0, 0)).get(5, TimeUnit.SECONDS);
        host.changeData(Change.removeItem("i1")).get(5, TimeUnit.SECONDS);
        assertEquals("removed \"Fix the build\"", host.data().nextUndo().orElseThrow().what());

        SessionData.Applied late = host.undoData(1).get(5, TimeUnit.SECONDS);
        assertFalse(late.ok(), "version 1 is not the latest any more");
        assertEquals(1, of(Up.Status.class).size(), "the person reads why on the status line");

        SessionData.Applied a = host.undoData(2).get(5, TimeUnit.SECONDS);
        assertTrue(a.ok(), a.refused());
        Up.DataChanged said = of(Up.DataChanged.class).getLast();
        assertEquals("restore_item", said.op());
        assertEquals(2, said.undoes());
        assertEquals("agent", host.data().item("i1").orElseThrow().by().label(), "put back as the agent's");
        assertTrue(host.undoData(1).get(5, TimeUnit.SECONDS).ok(), "and then the change before it");
        assertTrue(host.data().nextUndo().isEmpty());
        assertTrue(host.data().item("i1").isEmpty());

        List<Change> log = DataFile.in(folder).read();
        assertEquals(4, log.size(), "two changes and their two undos");
        assertEquals(host.data(), SessionData.fold(log));
    }
}
