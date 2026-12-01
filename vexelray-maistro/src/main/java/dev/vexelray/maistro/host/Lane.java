package dev.vexelray.maistro.host;

import dev.vexelray.maistro.author.Author;
import dev.vexelray.maistro.agent.AgentEvent;
import dev.vexelray.maistro.agent.AgentListener;
import dev.vexelray.maistro.agent.AgentSession;
import dev.vexelray.maistro.agent.ClaudeCli;
import dev.vexelray.maistro.agent.JsonValue;
import dev.vexelray.maistro.agent.Suggestion;
import dev.vexelray.maistro.assets.Assets;
import dev.vexelray.maistro.data.SessionData;
import dev.vexelray.maistro.wire.Down;
import dev.vexelray.maistro.wire.Up;
import dev.vexelray.maistro.wire.Wire;
import sibarum.elektro.queue.message.MessageType;
import sibarum.probe.Log;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongFunction;

/**
 * One strand's Claude Code process, and its bookkeeping: the messages on their way to it, the ones kept back for
 * sign-in, the tool calls it has open and the asks it waits on, and the session id to resume it with. What its
 * process says becomes {@link Up} events about strand {@link #id} and nothing else.
 *
 * <h2>A process resumed when it goes, and ignored once replaced</h2>
 *
 * <p>A process lives for its strand. If it exits (a crash, a kill, an auth failure), the strand's next message starts
 * a new one with {@code --resume} and the session id the last one reported. A process this lane is done with (a new
 * conversation, an abandoned branch) still reports its end; the lane's generation has moved on by then, so that
 * report, and anything else it still says, is dropped. A lane retired says nothing at all.
 *
 * <h2>Order</h2>
 *
 * <p>Messages are queued in the order they were said, and one drain at a time writes them, on the host's
 * {@code work} executor, so two said quickly reach the agent in that order.
 */
public final class Lane implements AgentListener {

    private static final Log LOG = Log.of("vexelray-maistro.agent");

    private final Host host;
    private final String id;
    /** The tool calls this lane's process has started and not finished, by tool-use id. */
    private final Set<String> tools = ConcurrentHashMap.newKeySet();
    /** The permission asks waiting on the human, by ask id (the CLI's request id): what answering one needs. */
    private final Map<String, Asked> asks = new ConcurrentHashMap<>();

    /** Messages said while sign-in held them, as they will be sent; see {@link #send}. Guarded by this. */
    private final List<String> held = new ArrayList<>();
    /** Messages on their way to the process, in order: written by {@link #drain}. Guarded by this. */
    private final List<String> outbox = new ArrayList<>();
    /** Whether a drain has been asked for and has not yet emptied {@link #outbox}. Guarded by this. */
    private boolean asked;
    /** Whether a {@link #drain} is running: there is only ever one, so the messages keep their order. */
    private boolean draining;
    /** Set by {@link #retire}: a retired lane starts nothing and says nothing, whatever is still on its way to it. */
    private volatile boolean closed;
    /**
     * The messages written to the process whose turns have not ended yet, oldest first: each turn's end takes one
     * off. The oldest is the one a sign-in failure is about, kept to send again ({@link #onApiError}). Guarded by this.
     */
    private final ArrayDeque<String> unanswered = new ArrayDeque<>();
    /** The turn in progress failed for want of a sign-in; its end says nothing more. Guarded by this. */
    private boolean lostSignIn;
    /** Whether a run of thinking has been said already, so its every piece is not. */
    private volatile boolean thinking;

    private AgentSession session;
    /**
     * What the running process was started with changed since (the session's assets, docs/sessions.md, <i>Assets</i>,
     * or its compaction): before its next message it is started again, with {@code --resume}, given what is current.
     * Guarded by this.
     */
    private boolean stale;
    /** What changed, for the log. Guarded by this. */
    private String staleWhy = "";
    /**
     * The running process was started with {@code --resume}, or has compacted its conversation since its last message:
     * its next message carries the session's data, once, as the start of what it knows (docs/sessions.md, <i>How the
     * main agent uses it</i>). Guarded by this.
     */
    private boolean brief;
    private String lastSessionId = "";
    /** Which of this lane's processes is current; events from an older one are dropped. */
    private int generation;
    /**
     * What the running process has said it spent so far. Claude Code's {@code total_cost_usd} counts from the
     * process's start, not from the turn's, and a process started with {@code --resume} counts from nothing again; a
     * turn costs what that total grew by. Guarded by this.
     */
    private double spent;

    Lane(Host host, String id) {
        this.host = host;
        this.id = id;
    }

    public String id() {
        return id;
    }

    /** Emit an event about this strand, unless the lane has been retired. */
    private <T extends Up.Event> void emit(MessageType<T> type, LongFunction<T> event) {
        if (closed) {
            return;
        }
        thinking = false;
        host.emit(type, event);
    }

    /** The Claude Code session this strand last ran in: what {@code --resume} carries on, and a fork copies. */
    synchronized String lastSessionId() {
        return lastSessionId;
    }

    synchronized void resumeFrom(String sessionId) {
        lastSessionId = sessionId == null ? "" : sessionId;
    }

    /**
     * What a process is started with changed ({@code why}, for the log): the one running now was given the old, so
     * it is started again before the strand's next message, carrying on with {@code --resume}. A turn in progress is
     * not cut off; the process is replaced once one is not.
     */
    synchronized void startAgain(String why) {
        stale = session != null;
        staleWhy = why;
    }

    /**
     * Say {@code say}'s prompt to this strand's agent; starts its process the first time. While sign-in holds
     * ({@link Host#holds}), the message is kept, and {@link #release} sends it later. Whether to hold is read again
     * after it is kept, so a sign-in landing meanwhile either finds it kept or never sees it held.
     */
    void send(Down.Say say) {
        boolean hold = host.holds();
        emit(Wire.HUMAN_SAID, seq -> new Up.HumanSaid(seq, id, say.text(), say.chips(), hold, say.toldNews()));
        if (hold) {
            synchronized (this) {
                held.add(say.prompt());
            }
            if (!host.holds()) {
                release();
            }
            return;
        }
        sendNow(List.of(say.prompt()));
    }

    /** Send the messages kept back for sign-in, in the order they were said. Does nothing when none are kept. */
    void release() {
        List<String> out;
        synchronized (this) {
            if (held.isEmpty()) {
                return;
            }
            out = List.copyOf(held);
            held.clear();
        }
        emit(Wire.RELEASED, seq -> new Up.Released(seq, id));
        sendNow(out);
    }

    /** Queue {@code prompts}, and have a drain deliver them unless one already will. Returns at once. */
    private void sendNow(List<String> prompts) {
        boolean ask;
        synchronized (this) {
            if (closed) {
                return;
            }
            outbox.addAll(prompts);
            ask = !asked;
            asked = true;
        }
        if (ask) {
            host.work().execute(this::drain);
        }
    }

    /**
     * Write the queued messages to the process, starting it first if it is not running, until the queue is empty.
     * Blocks on starting a process: the host's {@code work}. A drain already running carries on with whatever is
     * queued meanwhile, so a second one returns at once and the messages keep their order.
     */
    public void drain() {
        synchronized (this) {
            if (draining) {
                return;
            }
            draining = true;
        }
        while (true) {
            List<String> batch;
            synchronized (this) {
                // Both flags drop in the one block that sees the queue empty, so a message queued just after
                // either finds this drain still going (and is in its next batch) or asks for a new one.
                if (closed || outbox.isEmpty()) {
                    outbox.clear();
                    asked = false;
                    draining = false;
                    return;
                }
                batch = List.copyOf(outbox);
                outbox.clear();
            }
            AgentSession s = sessionOrStart();
            if (s == null) {
                synchronized (this) {
                    outbox.clear();
                }
                continue;
            }
            for (String p : batch) {
                wrote(p);
                if (!s.send(briefed(p))) {
                    synchronized (this) {
                        outbox.clear();
                        unanswered.pollLast();
                    }
                    failed("Could not write to Claude Code: its process has gone.");
                    break;
                }
            }
        }
    }

    /** Stop the turn in progress; the process stays up for the next message. Whether there was one to stop. */
    boolean interrupt() {
        AgentSession s = current();
        return s != null && !s.interrupt().isEmpty();
    }

    /** A turn is open, or messages are on their way to one: a merge or a new conversation would cut it off. */
    synchronized boolean busy() {
        return !unanswered.isEmpty() || !outbox.isEmpty() || draining;
    }

    private synchronized AgentSession current() {
        return session;
    }

    /** {@code prompt} is being written to the process: its turn is open until a result ends it. */
    public synchronized void wrote(String prompt) {
        unanswered.addLast(prompt);
    }

    /**
     * The running process, or a new one. Only {@link #drain} calls this, one at a time, so two never start at once.
     * The lane's lock is not held while a process starts, so a command queueing a message, or interrupting, never
     * waits on it; a lane retired meanwhile gets no process, and the one just started is ended.
     */
    private AgentSession sessionOrStart() {
        int g;
        String resume;
        String why;
        AgentSession replaced = null;
        synchronized (this) {
            if (session != null && session.isRunning()) {
                if (!stale || !unanswered.isEmpty() || lastSessionId.isEmpty()) {
                    return session;
                }
                // Started with what has changed since, and between turns: replaced, and nothing more it says counts.
                replaced = session;
                session = null;
                generation++;
            }
            if (closed) {
                return null;
            }
            why = staleWhy;
            stale = false;
            spent = 0;
            g = generation;
            resume = lastSessionId;
        }
        if (replaced != null) {
            LOG.info("starting strand {}'s Claude Code again: {}", id, why);
            replaced.close();
        }
        AgentSession started = start(g, resume);
        if (started == null) {
            return null;
        }
        boolean kept;
        synchronized (this) {
            kept = !closed && generation == g;
            if (kept) {
                session = started;
                brief = !resume.isBlank();
            }
        }
        if (!kept) {
            started.close();
            return null;
        }
        return started;
    }

    /**
     * {@code prompt} as it is written to the process: the first message to a process started with {@code --resume}, or
     * the first after a compaction, begins with the session's data, when there is any, since the agent then knows it
     * only from before, or from a summary; every other message as it is. A slash command ({@link #isCommand}) goes as
     * it is too, and the data waits for the message after it. The transcript keeps what was said, not this.
     */
    private String briefed(String prompt) {
        synchronized (this) {
            if (!brief || isCommand(prompt)) {
                return prompt;
            }
            brief = false;
        }
        SessionData data = host.data();
        if (!data.changed()) {
            return prompt;
        }
        LOG.info("giving strand {}'s Claude Code the session's data at version {}", id, data.version());
        return "[Maistro: " + data.prompt() + "]\n\n" + prompt;
    }

    /**
     * Whether {@code prompt} is a slash command, such as {@code /compact}: Claude Code runs one only when it begins
     * the message, so nothing may go in front of it.
     */
    static boolean isCommand(String prompt) {
        return prompt.stripLeading().startsWith("/");
    }

    /** Start a process whose events count while the lane is at generation {@code g}. Blocks. */
    private AgentSession start(int g, String resume) {
        Launch launch = host.launch();
        ClaudeCli.Result found = ClaudeCli.locate(launch.claude());
        if (!found.isFound()) {
            failed("Claude Code was not found: " + found.reason()
                    + ". Pass --claude=<path to claude.exe> to say where it is.");
            return null;
        }
        Path exe = found.location().orElseThrow().executable();
        AgentSession.Options options = host.agentOptions(exe).withResume(Host.blankToNull(resume));
        try {
            options = options.withMcpServer(host.toolset().config(), host.toolset().allowed());
        } catch (IOException e) {
            LOG.warn("could not write the tools' config; starting Claude Code without them", e);
        }
        try {
            AgentSession s = AgentSession.start(options, new Current(g));
            LOG.info("started Claude Code for strand {} from {} ({})", id, exe, found.reason());
            return s;
        } catch (IOException e) {
            LOG.warn("could not start {}", exe, e);
            failed("Could not start Claude Code: " + e.getMessage());
            return null;
        }
    }

    private synchronized void remember(String sessionId) {
        if (!sessionId.isEmpty()) {
            lastSessionId = sessionId;
        }
    }

    /**
     * Retire this lane: whatever its process says after this is dropped, and it says nothing more. Returns the
     * process, for the caller to end where waiting on it is no one's trouble; null if there was none.
     */
    AgentSession retire() {
        AgentSession s;
        synchronized (this) {
            s = session;
            session = null;
            generation++;
            held.clear();
            unanswered.clear();
            outbox.clear();
            closed = true;
        }
        tools.clear();
        asks.clear();
        return s;
    }

    private synchronized boolean isCurrent(int g) {
        return g == generation;
    }

    /** Hands a process's events to this lane while that process is the lane's current one. */
    private final class Current implements AgentListener {

        private final int generation;

        Current(int generation) {
            this.generation = generation;
        }

        @Override
        public void onEvent(AgentEvent event) {
            if (isCurrent(generation)) {
                event.to(Lane.this);
            }
        }
    }

    // ---- events, on the reader thread

    @Override
    public void onSessionInit(AgentEvent.SessionInit e) {
        remember(e.sessionId());
        emit(Wire.STARTED, seq -> new Up.Started(seq, id, e.sessionId(), e.model(), e.cwd()));
    }

    /**
     * Claude Code says how it is getting on: compacting the conversation is shown as the strand's activity, and a
     * compaction that failed as a note, since the conversation then goes on as it was and nothing else would say so
     * (real-compact-failed.jsonl). Every other status is the turn's own business.
     */
    @Override
    public void onStatus(AgentEvent.Status e) {
        if (e.status().equals("compacting")) {
            emit(Wire.COMPACTING, seq -> new Up.Compacting(seq, id));
        } else if (e.compactionFailed()) {
            String why = e.compactError().isEmpty() ? "" : " (" + e.compactError() + ")";
            LOG.info("strand {}'s Claude Code could not compact its conversation{}", id, why);
            emit(Wire.NOTE, seq -> new Up.Note(seq, id,
                    "Claude Code could not compact the conversation" + why + ": it goes on as it was.", false));
        }
    }

    /**
     * Claude Code compacted the conversation: what the agent read of the lists is now at most a summary of it, so its
     * next message is given them again, as after a {@code --resume}. An automatic compaction comes at the start of a
     * turn, after the message that set it off was written (real-auto-compact.jsonl), so that turn goes without them;
     * the agent can still read them with {@code data}, and its summary was told to leave them to Maistro
     * ({@link dev.vexelray.maistro.agent.Compaction#KEEP}). The transcript says so, as a note: a compaction is the
     * agent forgetting, and nothing it does is hidden.
     */
    @Override
    public void onCompacted(AgentEvent.Compacted e) {
        synchronized (this) {
            brief = true;
        }
        LOG.info("strand {}'s Claude Code compacted its conversation ({}, {} tokens to {}): the session's data goes "
                + "with its next message", id, e.trigger(), e.preTokens(), e.postTokens());
        emit(Wire.NOTE, seq -> new Up.Note(seq, id, compacted(e), false));
    }

    /** The transcript's note of a compaction: who started it, and how much of the conversation is left. */
    static String compacted(AgentEvent.Compacted e) {
        String why = e.trigger().equals("manual") ? "Compacted the conversation"
                : "The conversation filled the context and was compacted";
        return e.preTokens() <= 0 ? why + "."
                : String.format(Locale.ROOT, "%s: %,d tokens to %,d, as a summary.", why, e.preTokens(),
                        e.postTokens());
    }

    @Override
    public void onThinkingDelta(AgentEvent.ThinkingDelta e) {
        if (e.parentToolUseId().isEmpty() && !thinking) {
            emit(Wire.THINKING, seq -> new Up.Thinking(seq, id));
            thinking = true;
        }
    }

    @Override
    public void onTextDelta(AgentEvent.TextDelta e) {
        if (e.parentToolUseId().isEmpty()) {
            emit(Wire.TEXT_DELTA, seq -> new Up.TextDelta(seq, id, e.text()));
        }
    }

    @Override
    public void onAssistantText(AgentEvent.AssistantText e) {
        if (e.parentToolUseId().isEmpty()) {
            emit(Wire.ASSISTANT_TEXT, seq -> new Up.AssistantText(seq, id, e.text()));
        }
    }

    @Override
    public void onToolUse(AgentEvent.ToolUse e) {
        if (!e.parentToolUseId().isEmpty()) {
            return;
        }
        tools.add(e.id());
        String detail = Host.describe(e.name(), e.input());
        emit(Wire.TOOL_STARTED, seq -> new Up.ToolStarted(seq, id, e.id(), e.name(), detail));
    }

    @Override
    public void onToolResult(AgentEvent.ToolResult e) {
        if (!tools.remove(e.toolUseId())) {
            return;
        }
        String preview = Host.firstLine(e.text());
        emit(Wire.TOOL_ENDED, seq -> new Up.ToolEnded(seq, id, e.toolUseId(), preview, e.isError()));
    }

    /**
     * The agent wants to run a tool that needs the human's say-so. The ask is recorded before it is said, so no answer
     * finds it missing; the CLI waits for the answer, the reader thread does not.
     */
    @Override
    public void onPermissionRequest(AgentEvent.PermissionRequest e) {
        List<Suggestion> offers = e.suggestions();
        List<String> labels = offers.stream().map(Host::offerLabel).toList();
        asks.put(e.requestId(), new Asked(e.requestId(), e.toolName(), e.input(), offers));
        String toolUseId = tools.contains(e.toolUseId()) ? e.toolUseId() : "";
        String detail = Host.describe(e.toolName(), e.input());
        emit(Wire.ASK_OPENED, seq -> new Up.AskOpened(seq, id, e.requestId(), toolUseId, e.toolName(), detail,
                labels));
    }

    /**
     * A message for Maistro's tools. Answered on a tool thread, to the process that asked even if the lane has moved
     * on by then (its write then fails quietly); this returns at once.
     */
    @Override
    public void onMcpMessage(AgentEvent.McpMessage e) {
        AgentSession s = current();
        if (s == null) {
            return;
        }
        if (!host.toolset().serves(e.serverName())) {
            s.refuse(e.requestId(), "Maistro has no MCP server " + e.serverName());
            return;
        }
        host.toolset().handle(e.serverName(), e.message(), reply -> s.answerMcp(e.requestId(), reply));
    }

    /** A request Maistro has no answer for gets an error rather than silence, which would stall the CLI. */
    @Override
    public void onControlRequest(AgentEvent.ControlRequest e) {
        LOG.debug("refusing control request {} ({})", e.requestId(), e.subtype());
        AgentSession s = current();
        if (s != null) {
            s.refuse(e.requestId(), "Maistro does not handle " + e.subtype());
        }
    }

    /** The human allowed, or denied, ask {@code askId}. A second answer to it (a double click) does nothing. */
    void answer(String askId, boolean allow) {
        Asked a = asks.remove(askId);
        if (a == null) {
            return;
        }
        AgentSession s = current();
        boolean sent = s != null && (allow ? s.allow(a.requestId(), a.input()) : s.deny(a.requestId(), Host.DENIED));
        if (!sent) {
            failed("Could not answer Claude Code: its process has gone.");
            return;
        }
        emit(Wire.ASK_SETTLED, seq -> new Up.AskSettled(seq, id, askId, allow, "", a.tool()));
    }

    /**
     * The human allowed ask {@code askId} and took offer {@code n} with it: the tool runs, and the CLI's own suggestion
     * goes back unchanged so it stops asking for what that covers. A second answer, or an offer that is not there,
     * does nothing.
     */
    void answerAlways(String askId, int n) {
        Asked a = asks.get(askId);
        if (a == null || n < 0 || n >= a.offers().size() || !asks.remove(askId, a)) {
            return;
        }
        Suggestion offer = a.offers().get(n);
        AgentSession s = current();
        if (s == null || !s.allow(a.requestId(), a.input(), offer)) {
            failed("Could not answer Claude Code: its process has gone.");
            return;
        }
        LOG.info("allowed {} and set up: {}", a.tool(), offer.update().toJson());
        String standing = Host.offerLabel(offer);
        emit(Wire.ASK_SETTLED, seq -> new Up.AskSettled(seq, id, askId, true, standing, a.tool()));
        // A folder the person let the agent work in is one of the session's assets from now on (docs/sessions.md,
        // Assets), whatever the offer's scope: so it is shown, saved, and given to every strand's next process.
        for (String dir : offer.directories()) {
            host.addAsset(dir, "", Author.PERSON);
        }
    }

    /**
     * An error the CLI made up itself. {@link Host#AUTHENTICATION_FAILED} is not one to note: the host holds from now
     * on, and the message that failed is kept, as one said while held is, to go again once sign-in is let go.
     */
    @Override
    public void onApiError(AgentEvent.ApiError e) {
        if (Host.AUTHENTICATION_FAILED.equals(e.error())) {
            lostSignIn(e.text());
            return;
        }
        String what = e.text().isEmpty() ? e.error() : e.text();
        emit(Wire.NOTE, seq -> new Up.Note(seq, id, what, true));
    }

    private void lostSignIn(String why) {
        // Held from here, before the message is kept: a client letting go meanwhile either finds it kept or is
        // overtaken by the check below.
        host.signInLost();
        String prompt;
        int later;
        synchronized (this) {
            lostSignIn = true;
            prompt = unanswered.isEmpty() ? "" : unanswered.peekFirst();
            later = Math.max(0, unanswered.size() - 1);
            if (!prompt.isEmpty()) {
                held.add(prompt);
            }
        }
        LOG.info("Claude Code says it is not signed in ({}); strand {} keeps its message", why, id);
        boolean kept = !prompt.isEmpty();
        emit(Wire.SIGN_IN_LOST, seq -> new Up.SignInLost(seq, id, why, later, kept));
        if (!host.holds()) {
            release();
        }
    }

    /** The end of a turn: everything still growing stops, and the totals move on. */
    @Override
    public void onResult(AgentEvent.Result e) {
        remember(e.sessionId());
        tools.clear();
        asks.clear();
        boolean signedOut;
        boolean waiting;
        double cost;
        synchronized (this) {
            cost = Math.max(0, e.costUsd() - spent);
            spent = Math.max(spent, e.costUsd());
            signedOut = lostSignIn;
            lostSignIn = false;
            unanswered.pollFirst();
            waiting = !held.isEmpty();
        }
        String why = e.resultText().isEmpty() ? e.subtype() : e.resultText();
        emit(Wire.TURN_ENDED, seq -> new Up.TurnEnded(seq, id, e.success(), why, cost, e.numTurns(),
                e.usage().inputTokens(), e.usage().outputTokens(), waiting, signedOut));
        if (id.equals(Host.MAIN) && e.success()) {
            host.mainTurnEnded(e.sessionId());
        }
    }

    @Override
    public void onUnknown(AgentEvent.Unknown e) {
        LOG.debug("unrecognised line from Claude Code ({}): {}", e.reason(), e.line());
    }

    @Override
    public void onProcessExit(AgentEvent.ProcessExit e) {
        tools.clear();
        asks.clear();
        synchronized (this) {
            session = null;
            unanswered.clear();
        }
        emit(Wire.PROCESS_ENDED, seq -> new Up.ProcessEnded(seq, id, e.exitCode()));
    }

    private void failed(String message) {
        emit(Wire.FAILED, seq -> new Up.Failed(seq, id, message));
    }

    /**
     * What answering a permission request needs: its id, the input to let the tool run with, and the CLI's own
     * standing permissions on offer, in the order the turn shows them.
     */
    private record Asked(String requestId, String tool, JsonValue input, List<Suggestion> offers) {
    }
}
