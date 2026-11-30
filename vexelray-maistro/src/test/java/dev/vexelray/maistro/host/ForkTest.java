package dev.vexelray.maistro.host;

import dev.vexelray.maistro.agent.AgentProcess;
import dev.vexelray.maistro.agent.FakeProcess;
import dev.vexelray.maistro.author.Author;
import dev.vexelray.maistro.data.SessionData;
import dev.vexelray.maistro.session.Forking;
import dev.vexelray.maistro.tools.McpServer;
import dev.vexelray.maistro.tools.SessionTools;
import dev.vexelray.maistro.tools.Toolset;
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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.LongFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The fork that keeps the session's data current, run against a stand-in for Claude Code that plays a fork's part:
 * what it is started with, what it may use, what its changes are, and what it says and keeps of each run.
 */
class ForkTest {

    @TempDir
    Path home;

    private final List<Up.Event> events = new CopyOnWriteArrayList<>();
    /** Each command a fork was started with. */
    private final List<List<String>> commands = new CopyOnWriteArrayList<>();
    /** The stand-ins started, in order. */
    private final List<FakeProcess> processes = new CopyOnWriteArrayList<>();
    private final List<Runnable> queued = new ArrayList<>();
    private Host host;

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
    void setUp() throws Exception {
        Path claude = Files.writeString(home.resolve("claude.exe"), "");
        host = new Host(new Launch(claude.toString(), "", "", ""), desk -> new Toolset(List.of(
                new McpServer("maistro-session", "test", new SessionTools(desk).tools())), home.resolve("mcp.json")),
                new Recorded(), queued::add);
        host.keepDataIn(dev.vexelray.maistro.data.DataFile.in(home));
    }

    @AfterEach
    void tearDown() {
        host.close();
    }

    private void runQueued() {
        while (!queued.isEmpty()) {
            List<Runnable> now = new ArrayList<>(queued);
            queued.clear();
            now.forEach(Runnable::run);
        }
    }

    private <T> List<T> of(Class<T> kind) {
        return events.stream().filter(kind::isInstance).map(kind::cast).toList();
    }

    private static String request(String id, String body) {
        return "{\"type\":\"control_request\",\"request_id\":\"" + id + "\",\"request\":" + body + "}\n";
    }

    private static final String RESULT = "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,"
            + "\"duration_ms\":10,\"duration_api_ms\":10,\"num_turns\":2,\"result\":\"done\",\"session_id\":\"f1\","
            + "\"total_cost_usd\":0.0125,\"usage\":{\"input_tokens\":5,\"cache_creation_input_tokens\":70,"
            + "\"cache_read_input_tokens\":9000,\"output_tokens\":30}}\n";

    /**
     * A stand-in that, told its task, asks for Bash (to be refused), then for change_data, calls it to add a task,
     * and ends with a result. {@code during} runs as it is told its task.
     */
    private AgentProcess.Launcher playing(Runnable during) {
        return (command, dir, env) -> {
            commands.add(command);
            FakeProcess p = new FakeProcess();
            processes.add(p);
            p.exitOnStdinClose = true;
            p.responder = line -> {
                if (line.contains("background copy")) {
                    during.run();
                    p.out.feed(request("r1", "{\"subtype\":\"can_use_tool\",\"tool_name\":\"Bash\","
                            + "\"input\":{\"command\":\"ls\"},\"tool_use_id\":\"t1\"}"));
                } else if (line.contains("\"r1\"")) {
                    p.out.feed(request("r2", "{\"subtype\":\"can_use_tool\","
                            + "\"tool_name\":\"mcp__maistro-session__change_data\",\"input\":{},\"tool_use_id\":\"t2\"}"));
                } else if (line.contains("\"r2\"")) {
                    p.out.feed(request("r3", "{\"subtype\":\"mcp_message\",\"server_name\":\"maistro-session\","
                            + "\"message\":{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{"
                            + "\"name\":\"change_data\",\"arguments\":{\"against\":0,\"changes\":[{\"op\":\"add_item\","
                            + "\"heading\":\"tasks\",\"text\":\"Fix the build\"}]}}}}"));
                } else if (line.contains("\"r3\"")) {
                    p.out.feed(RESULT);
                }
            };
            return p;
        };
    }

    /** Stands in for the timer: what waits for the conversation to rest runs when the test says it rested. */
    private static final class Hand implements Pacing.Later {

        final List<Runnable> waiting = new ArrayList<>();
        final List<java.time.Duration> asked = new ArrayList<>();

        @Override
        public synchronized Runnable after(java.time.Duration delay, Runnable task) {
            asked.add(delay);
            waiting.add(task);
            return () -> {
                synchronized (this) {
                    waiting.remove(task);
                }
            };
        }

        void rest() {
            List<Runnable> now;
            synchronized (this) {
                now = new ArrayList<>(waiting);
                waiting.clear();
            }
            now.forEach(Runnable::run);
        }

        @Override
        public void close() {
        }
    }

    private Fork paced(Pacing pacing, Hand hand) {
        Fork f = new Fork(host, host.desk(), "test", Fork.Setup.SAME, playing(() -> { }), pacing, hand);
        f.keepIn(ForkLog.in(home));
        return f;
    }

    private Fork fork(Fork.Setup setup, AgentProcess.Launcher launcher) {
        Fork f = new Fork(host, host.desk(), "test", setup, launcher);
        f.keepIn(ForkLog.in(home));
        return f;
    }

    @Test
    void aForkMayChangeOnlyTheDataAndItsChangesAreItsOwn() throws Exception {
        try (Fork f = fork(Fork.Setup.SAME, playing(() -> { }))) {
            f.after("s1");
            runQueued();
        }
        FakeProcess p = processes.getFirst();
        assertTrue(p.received.stream().anyMatch(l -> l.contains("\"r1\"") && l.contains("\"deny\"")
                && l.contains("may use only")), "Bash refused: " + p.received);
        assertTrue(p.received.stream().anyMatch(l -> l.contains("\"r2\"") && l.contains("\"allow\"")),
                "change_data allowed");
        SessionData.Item made = host.data().item("i1").orElseThrow();
        assertEquals(Author.FORK, made.by());
        assertEquals(List.of(Forking.RUNNING, Forking.DONE), of(Up.ForkState.class).stream().map(Up.ForkState::state)
                .toList());
        Up.ForkState done = of(Up.ForkState.class).getLast();
        assertEquals("1 change", done.detail());
        assertEquals(1, done.runs());
        assertEquals(0.0125, done.cost(), 1e-9);

        String line = Files.readAllLines(home.resolve(ForkLog.FILE)).getFirst();
        assertTrue(line.contains("\"setup\":\"same\"") && line.contains("\"cacheRead\":9000")
                && line.contains("\"cacheCreation\":70") && line.contains("\"output\":30"), line);
        assertEquals(new Forking(Forking.IDLE, "", 1, 0.0125), ForkLog.in(home).totals(), "a new host carries it on");
    }

    @Test
    void aForkIsStartedAsTheStrandIsUnlessItIsLean() {
        try (Fork f = fork(Fork.Setup.SAME, playing(() -> { }))) {
            f.after("s1");
            runQueued();
        }
        List<String> same = commands.getFirst();
        assertTrue(same.containsAll(List.of("--resume", "s1", "--fork-session", "--no-session-persistence")), "" + same);
        assertFalse(same.contains("--allowedTools"), "nothing runs without the gate");
        assertFalse(same.contains("--tools"), "the strand's tools, so the strand's prompt and its cache");

        commands.clear();
        try (Fork f = fork(Fork.Setup.LEAN, playing(() -> { }))) {
            f.after("s2");
            runQueued();
        }
        List<String> lean = commands.getFirst();
        int tools = lean.indexOf("--tools");
        assertEquals("", lean.get(tools + 1));
        assertTrue(lean.contains("--strict-mcp-config"));
        assertTrue(lean.get(lean.indexOf("--mcp-config") + 1).endsWith("fork-mcp.json"));
    }

    @Test
    void aTurnEndingWhileAForkRunsGetsOneMoreAfterItNotOneOfItsOwn() {
        Fork[] f = new Fork[1];
        int[] told = new int[1];
        f[0] = fork(Fork.Setup.SAME, playing(() -> {
            if (told[0]++ == 0) {
                f[0].after("s2");
                f[0].after("s3");
            }
        }));
        f[0].after("s1");
        runQueued();
        f[0].close();
        assertEquals(2, commands.size(), "the one running, then one more for the two that ended meanwhile");
        assertTrue(commands.get(1).contains("s3"), "carrying on from the conversation as it is then");
    }

    @Test
    void aForkThatEndsWithoutAResultFailedAndSaysWhy() throws Exception {
        try (Fork f = fork(Fork.Setup.SAME, (command, dir, env) -> {
            FakeProcess p = new FakeProcess();
            p.responder = line -> p.exit(1);
            return p;
        })) {
            f.after("s1");
            runQueued();
        }
        Up.ForkState last = of(Up.ForkState.class).getLast();
        assertEquals(Forking.FAILED, last.state());
        assertEquals("its process ended without a result", last.detail());
        assertEquals(1, last.runs(), "a failed run counts");

        Files.delete(home.resolve("claude.exe"));
        try (Fork f = fork(Fork.Setup.SAME, playing(() -> { }))) {
            f.after("s2");
            runQueued();
        }
        Up.ForkState missing = of(Up.ForkState.class).getLast();
        assertTrue(missing.detail().startsWith("Claude Code was not found"), missing.detail());
        assertEquals(1, missing.runs(), "one that never started is not a run");
        assertEquals(1, Files.readAllLines(home.resolve(ForkLog.FILE)).size(), "and nothing is written for it");
    }

    @Test
    void withTheSwitchOffNoTurnGetsAForkButUpdateNowRunsOne() {
        try (Fork f = fork(Fork.Setup.SAME, playing(() -> { }))) {
            f.switchTo(false);
            f.after("s1");
            runQueued();
            assertTrue(commands.isEmpty(), "no fork after a turn");
            assertEquals("", f.now("s2"));
            runQueued();
        }
        assertEquals(1, commands.size());
        assertTrue(commands.getFirst().contains("s2"));
        assertEquals(Forking.DONE, of(Up.ForkState.class).getLast().state());
    }

    @Test
    void updateNowSaysWhyNotWithNothingToCopyOrForksOffInThisRun() {
        try (Fork f = fork(Fork.Setup.SAME, playing(() -> { }))) {
            assertEquals(Fork.NOTHING_YET, f.now(""));
        }
        try (Fork f = fork(Fork.Setup.OFF, playing(() -> { }))) {
            f.switchTo(true);
            assertEquals(Fork.OFF_HERE, f.now("s1"), "no switch turns a run's forks back on");
        }
        runQueued();
        assertTrue(commands.isEmpty());
    }

    @Test
    void turningTheSwitchOffEndsTheForkRunningAndNoneWaitingRuns() throws Exception {
        Fork[] f = new Fork[1];
        f[0] = fork(Fork.Setup.SAME, (command, dir, env) -> {
            commands.add(command);
            FakeProcess p = new FakeProcess();
            processes.add(p);
            p.exitOnStdinClose = true;
            p.responder = line -> {
                if (line.contains("background copy")) {
                    // Midway: a turn ends meanwhile, and then the person turns the lists off.
                    f[0].after("s2");
                    f[0].switchTo(false);
                }
            };
            return p;
        });
        f[0].after("s1");
        runQueued();
        f[0].close();
        assertEquals(1, commands.size(), "the turn that ended meanwhile gets none");
        assertTrue(processes.getFirst().stdinClosed, "its process was ended");
        Up.ForkState last = of(Up.ForkState.class).getLast();
        assertEquals(Forking.STOPPED, last.state());
        assertEquals(Fork.STOPPED, last.detail());
        assertEquals(1, last.runs(), "a stopped run counts");
        assertTrue(Files.readAllLines(home.resolve(ForkLog.FILE)).getFirst().contains(Fork.STOPPED));
    }

    @Test
    void theHostSaysTheSwitchAndUpdateNowSaysWhyNotWhenForksAreOffInThisRun() {
        host.keepListsCurrent(false);
        assertEquals(List.of(false), of(Up.ForkSwitched.class).stream().map(Up.ForkSwitched::on).toList());
        host.updateListsNow();
        // The build runs its tests with -Dmaistro.fork=off, which the host's own fork reads: the override wins.
        assertEquals(Fork.OFF_HERE, of(Up.Status.class).getLast().text());
    }

    @Test
    void aForkWaitsForTheConversationToRestAndCoversEveryTurnSince() {
        Hand hand = new Hand();
        try (Fork f = paced(Pacing.AT_REST, hand)) {
            f.after("s1");
            runQueued();
            assertTrue(commands.isEmpty(), "none straight after the turn");
            assertEquals(List.of(java.time.Duration.ofMinutes(3)), hand.asked);
            assertEquals(1, of(Up.ForkState.class).getLast().behind(), "the lists are a turn behind");

            f.turnStarted();
            assertTrue(hand.waiting.isEmpty(), "a new message: the conversation is not resting");
            f.after("s2");
            assertEquals(2, of(Up.ForkState.class).getLast().behind());
            hand.rest();
            runQueued();
        }
        assertEquals(1, commands.size(), "one fork for both turns");
        assertTrue(commands.getFirst().contains("s2"), "of the conversation as it is at rest");
        Up.ForkState last = of(Up.ForkState.class).getLast();
        assertEquals(Forking.DONE, last.state());
        assertEquals(0, last.behind());
    }

    @Test
    void tooManyTurnsWithoutOneRunOneAtOnce() {
        Hand hand = new Hand();
        try (Fork f = paced(new Pacing(java.time.Duration.ofMinutes(3), 2), hand)) {
            f.after("s1");
            f.turnStarted();
            f.after("s2");
            runQueued();
            assertTrue(hand.waiting.isEmpty(), "nothing left waiting to rest");
        }
        assertEquals(1, commands.size());
        assertTrue(commands.getFirst().contains("s2"));
    }

    @Test
    void turningItOffOrClosingDropsTheOneWaiting() {
        Hand hand = new Hand();
        try (Fork f = paced(Pacing.AT_REST, hand)) {
            f.after("s1");
            f.switchTo(false);
            assertTrue(hand.waiting.isEmpty());
            assertEquals(0, of(Up.ForkState.class).getLast().behind(), "off, nothing is behind");
            f.switchTo(true);
            f.after("s2");
        }
        assertTrue(hand.waiting.isEmpty(), "closing drops it: the turns behind are said, and caught up by Update now");
        hand.rest();
        runQueued();
        assertTrue(commands.isEmpty());
    }

    @Test
    void updateNowDoesNotWaitForRest() {
        Hand hand = new Hand();
        try (Fork f = paced(Pacing.AT_REST, hand)) {
            f.after("s1");
            assertEquals("", f.now("s1"));
            assertTrue(hand.waiting.isEmpty());
            runQueued();
        }
        assertEquals(1, commands.size());
    }

    @Test
    void aPacingIsReadFromWhatTheBuildWasStartedWith() {
        java.time.Duration three = java.time.Duration.ofMinutes(3);
        assertEquals(java.time.Duration.ofSeconds(90), Pacing.length("90s", three));
        assertEquals(java.time.Duration.ofMinutes(2), Pacing.length("2m", three));
        assertEquals(java.time.Duration.ofMillis(500), Pacing.length("500ms", three));
        assertEquals(java.time.Duration.ofMinutes(4), Pacing.length("PT4M", three));
        assertEquals(three, Pacing.length("soon", three));
        assertEquals(three, Pacing.length("", three));
        assertTrue(new Pacing(java.time.Duration.ZERO, 4).now(1), "no rest: after every turn");
        assertFalse(Pacing.AT_REST.now(3));
        assertTrue(Pacing.AT_REST.now(4));
    }

    @Test
    void noForkRunsWhenTurnedOffOrWithNoSession() {
        try (Fork f = fork(Fork.Setup.OFF, playing(() -> { }))) {
            f.after("s1");
            runQueued();
        }
        try (Fork f = fork(Fork.Setup.SAME, playing(() -> { }))) {
            f.after("");
            runQueued();
        }
        assertTrue(commands.isEmpty());
        assertTrue(of(Up.ForkState.class).isEmpty());
    }
}
