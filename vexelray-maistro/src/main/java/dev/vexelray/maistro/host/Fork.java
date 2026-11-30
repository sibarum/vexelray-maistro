package dev.vexelray.maistro.host;

import dev.vexelray.maistro.agent.AgentEvent;
import dev.vexelray.maistro.agent.AgentListener;
import dev.vexelray.maistro.agent.AgentProcess;
import dev.vexelray.maistro.agent.AgentSession;
import dev.vexelray.maistro.agent.ClaudeCli;
import dev.vexelray.maistro.agent.JsonValue;
import dev.vexelray.maistro.author.Author;
import dev.vexelray.maistro.data.SessionData;
import dev.vexelray.maistro.session.Forking;
import dev.vexelray.maistro.tools.McpServer;
import dev.vexelray.maistro.tools.SessionDesk;
import dev.vexelray.maistro.tools.SessionTools;
import dev.vexelray.maistro.wire.Up;
import dev.vexelray.maistro.wire.Wire;
import sibarum.probe.Log;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The fork that keeps a session's data current (docs/sessions.md, <i>The fork that keeps it current</i>): after a turn
 * of the main strand ends, a throwaway copy of the conversation is run once, asked to bring the lists in line with it,
 * and ended. Its changes are the fork's ({@link Author#FORK}), made against the version it read, so it never undoes
 * what the person or the agent changed meanwhile.
 *
 * <h2>Begun as the strand was, gated by the permission prompt</h2>
 *
 * <p>Claude Code's prompt cache holds the start of a request, and the start of a request is its system prompt and its
 * tool definitions. So the fork is started as the main strand is ({@link Host#agentOptions}, the same MCP config),
 * which lets it read the conversation from the cache, and it is kept to the data by the permission prompt instead of by
 * taking its tools away: every tool it asks for is refused but {@code data} and {@code change_data}. Started with no
 * tools but those two ({@link Setup#LEAN}) it would read the whole conversation afresh. Which is cheaper is measured,
 * each run's usage written to {@link ForkLog}; {@code -Dmaistro.fork=lean} chooses the other, and {@code off} none.
 *
 * <h2>One at a time</h2>
 *
 * <p>A turn that ends while a fork runs gets no fork of its own: one more runs when the current one ends, from the
 * conversation as it is then. A fork runs on the host's {@code work}; its process's events arrive on its reader thread.
 *
 * <h2>The person's switch</h2>
 *
 * <p>Whether one runs after each turn is the conversation's to say ({@link #switchTo}), saved with it; turned off, the
 * one running is ended and none waiting runs. {@link #now} runs one whatever the switch says. {@link Setup#OFF} is this
 * run of Maistro's, for tests and measurement, and no switch turns it back on.
 */
final class Fork implements AutoCloseable {

    private static final Log LOG = Log.of("vexelray-maistro.fork");

    /** The tools the fork may use; every other it asks for is refused. */
    static final Set<String> ALLOWED = Set.of("mcp__maistro-session__data", "mcp__maistro-session__change_data");

    /** What the fork is told when it asks for any other tool. */
    static final String GATED = "This is the fork that keeps the session's data current: it may use only the "
            + "maistro-session tools data and change_data. Use those, then answer done.";

    /** What a fork that was ended because the switch was turned off says it came to. */
    static final String STOPPED = "it was stopped when the lists were turned off";

    /** Why Update now does nothing in a run of Maistro with forks off. */
    static final String OFF_HERE = "Forks are off in this run of Maistro (-Dmaistro.fork=off).";

    /** Why Update now does nothing before the agent has answered. */
    static final String NOTHING_YET = "There is nothing to bring the lists in line with yet: the agent has not answered.";

    /** How long closing waits for a run whose process it ended to finish ending: it writes its log line, then goes. */
    static final Duration CLOSING = Duration.ofSeconds(10);

    /** How long a fork may run before it is ended and said to have failed. */
    static final Duration LIMIT = Duration.ofMinutes(5);

    /** The message a fork is given: what it is for, and the one thing it may do. */
    static final String TASK = """
            [Maistro] You are a background copy of this conversation, run once after its last turn to keep the \
            session's data current. Nobody reads your reply. Call the maistro-session tool data, then bring the \
            lists in line with the conversation with change_data, against the version data gave you: add what \
            was decided or asked for, tick off what was done, and correct what has become wrong. Change nothing \
            the conversation does not support, and do not add an item that is already there in other words. You \
            may use no other tool. When the lists are current, or already were, answer with the one word: done.""";

    /** How a fork is started. */
    enum Setup {
        /** As the main strand is, its tools gated by the permission prompt: reads the conversation from the cache. */
        SAME("same"),
        /** With no built-in tools and only {@code maistro-session}: a different prompt, read afresh. */
        LEAN("lean"),
        /** No fork runs. */
        OFF("off");

        final String label;

        Setup(String label) {
            this.label = label;
        }

        /** The setup {@code -Dmaistro.fork} names; {@link #SAME} when it names none this build knows. */
        static Setup named(String label) {
            for (Setup s : values()) {
                if (s.label.equals(label)) {
                    return s;
                }
            }
            return SAME;
        }
    }

    private final Host host;
    private final Setup setup;
    private final AgentProcess.Launcher launcher;
    /** The fork's {@code maistro-session}: the same tools the agent has, its changes the fork's. */
    private final McpServer tools;
    private final AtomicInteger changes = new AtomicInteger();
    private final ExecutorService calls =
            Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("maistro-fork-tool-", 0).factory());
    private volatile ForkLog log = ForkLog.NONE;

    /** Guarded by this. */
    private boolean running;
    private boolean again;
    private boolean closed;
    /** Whether one runs after each turn: the conversation's switch. */
    private boolean on = true;
    /** The switch was turned off while this run went on: it is ended, and says so. */
    private boolean stopping;
    /** The thread a run is on, from when it begins until it has ended and said so: what {@link #close} waits for. */
    private Thread runner;
    private String session = "";
    private AgentSession process;
    private Forking totals = Forking.NONE;
    /** How many turns of the main strand have ended since a run last began. */
    private int behind;
    /** Cancels the run waiting for the conversation to rest; null when none waits. */
    private Runnable resting;
    /** What the last run came to, said again with each change to {@link #behind}. */
    private String lastState = Forking.IDLE;
    private String lastDetail = "";

    private final Pacing pacing;
    private final Pacing.Later later;

    Fork(Host host, SessionDesk desk, String app) {
        this(host, desk, app, Setup.named(System.getProperty("maistro.fork", "")), null, Pacing.fromProperties(),
                Pacing.Later.timer());
    }

    /**
     * After every turn, as a test of what a run does wants it.
     *
     * @param launcher what starts the fork's process: null for Claude Code itself, a stand-in in a test
     */
    Fork(Host host, SessionDesk desk, String app, Setup setup, AgentProcess.Launcher launcher) {
        this(host, desk, app, setup, launcher, Pacing.EACH_TURN, Pacing.Later.timer());
    }

    /**
     * @param pacing when a run follows a turn ({@link Pacing})
     * @param later  what waits for the conversation to rest: a timer, or a test's hand
     */
    Fork(Host host, SessionDesk desk, String app, Setup setup, AgentProcess.Launcher launcher, Pacing pacing,
         Pacing.Later later) {
        this.host = host;
        this.setup = setup;
        this.launcher = launcher;
        this.pacing = pacing;
        this.later = later;
        this.tools = new McpServer("maistro-session", app, new SessionTools(new Counting(desk), Author.FORK).tools());
        LOG.debug("a fork runs {} after a turn, or at once after {} without one", pacing.rest(), pacing.every());
    }

    /** Keep each run's cost in {@code log}, and carry on the totals already there. Before any turn ends. */
    synchronized Forking keepIn(ForkLog log) {
        this.log = log;
        totals = log.totals();
        return totals;
    }

    /**
     * A turn of the main strand ended, in Claude Code session {@code sessionId}: a fork runs once the conversation has
     * rested ({@link Pacing}), or now if too many turns have ended without one, or one more after the one running.
     * Returns at once.
     */
    void after(String sessionId) {
        if (setup == Setup.OFF || sessionId.isEmpty()) {
            return;
        }
        boolean now;
        synchronized (this) {
            if (closed || !on) {
                return;
            }
            session = sessionId;
            behind++;
            cancelRest();
            now = pacing.now(behind);
            if (!now) {
                resting = later.after(pacing.rest(), this::rested);
            }
        }
        if (now) {
            run(sessionId, false);
        } else {
            sayAgain();
        }
    }

    /** The person said something to the main strand: the conversation is not resting, so the run waits for it to. */
    void turnStarted() {
        synchronized (this) {
            cancelRest();
        }
    }

    /** The conversation rested: the run that waited for it. On the timer's thread; the run is on {@code work}. */
    private void rested() {
        String sid;
        synchronized (this) {
            resting = null;
            if (closed || !on || behind == 0) {
                return;
            }
            sid = session;
        }
        run(sid, false);
    }

    /** Guarded by this. */
    private void cancelRest() {
        if (resting != null) {
            resting.run();
            resting = null;
        }
    }

    /**
     * Run one now, of Claude Code session {@code sessionId}, whatever the switch says; one more after the one running,
     * if one is. Returns at once: why none will run, or empty.
     */
    String now(String sessionId) {
        if (setup == Setup.OFF) {
            return OFF_HERE;
        }
        if (sessionId.isEmpty()) {
            return NOTHING_YET;
        }
        synchronized (this) {
            cancelRest();
        }
        run(sessionId, true);
        return "";
    }

    /**
     * Whether one runs after each turn. Turned off, none waiting runs, and the one running is ended, on a thread of its
     * own (not {@code work}, where the run itself is waiting for its process to end); what it changed stays.
     */
    void switchTo(boolean on) {
        AgentSession s;
        boolean wasBehind;
        synchronized (this) {
            this.on = on;
            if (on) {
                return;
            }
            // Off, nothing is waiting to catch up: a run waiting to rest does not, and the turns behind are no one's.
            cancelRest();
            wasBehind = behind > 0;
            behind = 0;
            s = null;
            if (running) {
                again = false;
                stopping = true;
                s = process;
            }
        }
        if (wasBehind) {
            sayAgain();
        }
        if (s != null) {
            try {
                calls.execute(s::close);
            } catch (RejectedExecutionException closing) {
                s.close();
            }
        }
    }

    private void run(String sessionId, boolean always) {
        synchronized (this) {
            if (closed || !(on || always)) {
                return;
            }
            session = sessionId;
            if (running) {
                again = true;
                return;
            }
            running = true;
        }
        try {
            host.work().execute(this::runWhileAsked);
        } catch (RejectedExecutionException e) {
            synchronized (this) {
                running = false;
            }
        }
    }

    private void runWhileAsked() {
        synchronized (this) {
            runner = Thread.currentThread();
        }
        try {
            runEach();
        } finally {
            synchronized (this) {
                running = false;
                runner = null;
                notifyAll();
            }
        }
    }

    private void runEach() {
        while (true) {
            String sid;
            synchronized (this) {
                if (closed) {
                    running = false;
                    return;
                }
                if (stopping) {
                    // Turned off before this one began: it does not, unless one was asked for since.
                    stopping = false;
                    if (!again) {
                        running = false;
                        return;
                    }
                }
                sid = session;
                again = false;
                behind = 0;
            }
            runOnce(sid);
            synchronized (this) {
                if (!again || closed) {
                    running = false;
                    return;
                }
            }
        }
    }

    /** One fork of session {@code sid}, from start to end. Blocks, on {@code work}. */
    private void runOnce(String sid) {
        say(Forking.RUNNING, "");
        changes.set(0);
        long started = System.currentTimeMillis();
        ClaudeCli.Result found = ClaudeCli.locate(host.launch().claude());
        if (!found.isFound()) {
            notStarted("Claude Code was not found: " + found.reason());
            return;
        }
        AgentSession.Options options;
        try {
            options = options(found.location().orElseThrow().executable(), sid);
        } catch (IOException e) {
            notStarted("its tools' config could not be written: " + e.getMessage());
            return;
        }
        Listener listener = new Listener();
        AgentSession s;
        try {
            s = launcher == null ? AgentSession.start(options, listener)
                    : AgentSession.start(options, listener, launcher);
        } catch (IOException e) {
            notStarted("Claude Code could not be started: " + e.getMessage());
            return;
        }
        boolean early;
        synchronized (this) {
            if (closed) {
                s.close();
                return;
            }
            process = s;
            early = stopping;
        }
        if (early) {
            // Turned off between the start and now: ended as it would have been had it been running then.
            s.close();
        }
        LOG.info("a fork of {} started ({})", sid, setup.label);
        AgentEvent.Result result = null;
        String why = "";
        if (!s.send(TASK)) {
            why = "it could not be told what to do: its process had gone";
        } else {
            try {
                result = listener.done.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                if (result == null) {
                    why = "its process ended without a result";
                }
            } catch (TimeoutException e) {
                why = "it took longer than " + LIMIT.toMinutes() + " minutes";
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                why = "it was interrupted";
            } catch (ExecutionException e) {
                why = String.valueOf(e.getCause());
            }
        }
        boolean stopped;
        synchronized (this) {
            process = null;
            stopped = stopping;
            stopping = false;
        }
        s.close();
        boolean ok = result != null && result.success();
        if (result != null && !result.success()) {
            why = result.resultText().isEmpty() ? result.subtype() : result.resultText();
        }
        if (stopped && !ok) {
            why = STOPPED;
        }
        ended(started, ok, stopped && !ok, why, result);
    }

    private AgentSession.Options options(java.nio.file.Path exe, String sid) throws IOException {
        AgentSession.Options base = host.agentOptions(exe).withResume(sid);
        List<String> forking = List.of("--fork-session", "--no-session-persistence");
        if (setup == Setup.LEAN) {
            Path config = host.toolset().config().resolveSibling("fork-mcp.json");
            Files.writeString(config, JsonValue.Obj.builder().put("mcpServers", JsonValue.Obj.builder()
                    .put("maistro-session", tools.configEntry()).build()).build().toJson(), StandardCharsets.UTF_8);
            AgentSession.Options lean = base.withMcpServer(config, List.copyOf(ALLOWED));
            return lean.withExtraArgs(concat(lean, List.of("--tools", "", "--strict-mcp-config"), forking));
        }
        // The same config the strand has, and no tool allowed without asking: the gate answers each.
        AgentSession.Options same = base.withMcpServer(host.toolset().config(), List.of());
        return same.withExtraArgs(concat(same, forking, List.of()));
    }

    private static List<String> concat(AgentSession.Options o, List<String> a, List<String> b) {
        java.util.ArrayList<String> out = new java.util.ArrayList<>(o.extraArgs());
        out.addAll(a);
        out.addAll(b);
        return out;
    }

    /**
     * A fork that never started a process failed, and says why, but is not a run: it cost nothing to measure, and nothing
     * is written for it.
     */
    private void notStarted(String why) {
        LOG.warn("a fork could not start: {}", why);
        say(Forking.FAILED, why);
    }

    /**
     * One run ended: written to the log, counted, and said. One that was stopped is a run like a failed one; Claude Code
     * says what a run cost only in its result, so one stopped before that is counted as costing nothing.
     */
    private void ended(long started, boolean ok, boolean stopped, String why, AgentEvent.Result r) {
        int made = changes.get();
        long took = System.currentTimeMillis() - started;
        AgentEvent.Usage u = r == null ? AgentEvent.Usage.NONE : r.usage();
        double cost = r == null ? 0 : r.costUsd();
        String detail = ok ? (made == 0 ? "no changes" : made == 1 ? "1 change" : made + " changes") : why;
        log.append(new ForkLog.Run(started, setup.label, ok, detail, made, cost, u.inputTokens(),
                u.cacheReadInputTokens(), u.cacheCreationInputTokens(), u.outputTokens(), took));
        LOG.info("a fork ended {} after {} ms: {}; ${} ({} in, {} read from the cache, {} written to it, {} out)",
                ok ? "well" : "badly", took, detail, cost, u.inputTokens(), u.cacheReadInputTokens(),
                u.cacheCreationInputTokens(), u.outputTokens());
        synchronized (this) {
            totals = new Forking(Forking.IDLE, "", totals.runs() + 1, totals.cost() + cost);
        }
        say(ok ? Forking.DONE : stopped ? Forking.STOPPED : Forking.FAILED, detail);
    }

    private void say(String state, String detail) {
        Forking t;
        int b;
        synchronized (this) {
            t = totals;
            b = behind;
            lastState = state;
            lastDetail = detail;
        }
        host.emit(Wire.FORK_STATE, seq -> new Up.ForkState(seq, "", state, detail, t.runs(), t.cost(), b));
    }

    /** Say the last run's state again, with how many turns are behind it now. */
    private void sayAgain() {
        String state;
        String detail;
        synchronized (this) {
            state = lastState;
            detail = lastDetail;
        }
        say(state, detail);
    }

    /**
     * End the fork: its process, if one runs, and then wait for its run to finish ending, so nothing of it is written
     * into the session's folder after the host has gone. A run asked for and not yet begun never begins.
     */
    @Override
    public void close() {
        AgentSession s;
        synchronized (this) {
            closed = true;
            s = process;
            process = null;
            cancelRest();
        }
        later.close();
        if (s != null) {
            s.close();
        }
        synchronized (this) {
            long until = System.nanoTime() + CLOSING.toNanos();
            while (runner != null && runner != Thread.currentThread()) {
                long left = until - System.nanoTime();
                if (left <= 0) {
                    LOG.warn("a fork's run had not ended {} s after it was closed", CLOSING.toSeconds());
                    break;
                }
                try {
                    wait(Math.max(1, left / 1_000_000));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        calls.shutdownNow();
    }

    // ------------------------------------------------------------------ the fork's process

    /** Hears one fork's process: answers its asks and its tool calls, and waits for its result. */
    private final class Listener implements AgentListener {

        final CompletableFuture<AgentEvent.Result> done = new CompletableFuture<>();

        private AgentSession process() {
            synchronized (Fork.this) {
                return process;
            }
        }

        @Override
        public void onToolUse(AgentEvent.ToolUse e) {
            LOG.info("the fork uses {}", e.name());
        }

        @Override
        public void onPermissionRequest(AgentEvent.PermissionRequest e) {
            AgentSession s = process();
            if (s == null) {
                return;
            }
            if (ALLOWED.contains(e.toolName())) {
                s.allow(e.requestId(), e.input());
            } else {
                LOG.info("the fork asked for {}; refused", e.toolName());
                s.deny(e.requestId(), GATED);
            }
        }

        /**
         * Its {@code maistro-session} is the fork's own, so its changes are the fork's; every other server the strand's,
         * which answers the handshake and lists the same tools (a call to one is refused before it is made).
         */
        @Override
        public void onMcpMessage(AgentEvent.McpMessage e) {
            AgentSession s = process();
            if (s == null) {
                return;
            }
            if (e.serverName().equals("maistro-session")) {
                try {
                    calls.execute(() -> s.answerMcp(e.requestId(), tools.answer(e.message())));
                } catch (RejectedExecutionException closing) {
                    s.refuse(e.requestId(), "the fork is ending");
                }
            } else if (host.toolset().serves(e.serverName())) {
                host.toolset().handle(e.serverName(), e.message(), reply -> s.answerMcp(e.requestId(), reply));
            } else {
                s.refuse(e.requestId(), "Maistro has no MCP server " + e.serverName());
            }
        }

        @Override
        public void onControlRequest(AgentEvent.ControlRequest e) {
            AgentSession s = process();
            if (s != null) {
                s.refuse(e.requestId(), "Maistro does not handle " + e.subtype());
            }
        }

        @Override
        public void onResult(AgentEvent.Result e) {
            done.complete(e);
        }

        @Override
        public void onProcessExit(AgentEvent.ProcessExit e) {
            done.complete(null);
        }
    }

    /** The host's desk, counting the fork's data changes that were made, for what a run says it came to. */
    private final class Counting implements SessionDesk {

        private final SessionDesk desk;

        Counting(SessionDesk desk) {
            this.desk = desk;
        }

        @Override
        public dev.vexelray.maistro.assets.Assets assets() {
            return desk.assets();
        }

        @Override
        public CompletableFuture<Change> add(String given, String note, Author by) {
            return desk.add(given, note, by);
        }

        @Override
        public CompletableFuture<Change> remove(String address) {
            return desk.remove(address);
        }

        @Override
        public CompletableFuture<Change> note(String address, String note) {
            return desk.note(address, note);
        }

        @Override
        public SessionData data() {
            return desk.data();
        }

        @Override
        public CompletableFuture<SessionData.Applied> change(dev.vexelray.maistro.data.Change c) {
            return desk.change(c).thenApply(a -> {
                if (a.ok()) {
                    changes.incrementAndGet();
                }
                return a;
            });
        }
    }
}
