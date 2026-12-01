package dev.vexelray.maistro.host;

import dev.vexelray.maistro.author.Author;
import dev.vexelray.maistro.agent.AgentSession;
import dev.vexelray.maistro.agent.Compaction;
import dev.vexelray.maistro.agent.JsonValue;
import dev.vexelray.maistro.agent.Suggestion;
import dev.vexelray.maistro.archive.Conversation;
import dev.vexelray.maistro.archive.ConversationCodec;
import dev.vexelray.maistro.assets.Asset;
import dev.vexelray.maistro.assets.AssetCheck;
import dev.vexelray.maistro.assets.AssetDesk;
import dev.vexelray.maistro.assets.Assets;
import dev.vexelray.maistro.data.Change;
import dev.vexelray.maistro.data.DataFile;
import dev.vexelray.maistro.data.SessionData;
import dev.vexelray.maistro.map.MapProtocol;
import dev.vexelray.maistro.session.Forking;
import dev.vexelray.maistro.spi.FileNames;
import dev.vexelray.maistro.tools.SessionDesk;
import dev.vexelray.maistro.tools.Toolset;
import dev.vexelray.maistro.wire.Down;
import dev.vexelray.maistro.wire.Up;
import dev.vexelray.maistro.wire.Wire;
import sibarum.elektro.queue.message.MessageType;
import sibarum.probe.Log;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.LongFunction;
import java.util.function.Supplier;

/**
 * A session's agents (docs/sessions.md, <i>The session host</i>): a Claude Code process for each strand, the main one
 * and every branch, each with its {@link Lane}, and the tools they reach. It knows nothing of a window. What it is
 * told comes as commands ({@link Down}'s, one method each); what happens comes out as {@link Up} events, through
 * {@link Events}, and a client folds them into what it shows.
 *
 * <h2>Threads</h2>
 *
 * <p>Commands arrive one at a time, on the thread the server hears its clients on, and return at once: starting a
 * process and writing to it, and ending one, are {@code work}'s, so a slow CLI never holds up the next command. Each
 * process's events arrive on its own reader thread. Every one of them becomes an event emitted on that thread; the
 * {@link Events} put them in one order.
 *
 * <h2>What it decides</h2>
 *
 * <p>Whether a message is held for sign-in ({@link #account}), what a branch is called, and whether a strand is
 * working when a merge, a new conversation or a resume would cut it off. A client checks those too, against what it
 * has folded, so it can say no at once; the host's word is the one that counts.
 */
public final class Host implements AutoCloseable {

    private static final Log LOG = Log.of("vexelray-maistro.host");

    /** Appended to Claude Code's system prompt: where it is running, and what is around it. */
    public static final String CONTEXT = """
            You are running inside Maistro, a desktop client for Claude Code built on the VexelRay stack. The human \
            reads your replies in a conversation pane beside a mind map of the conversation, so prefer short \
            sections with clear headings over long walls of text. Maistro's own tools look at the running VexelRay \
            desktop applications: apps lists them, tree and find read a window's semantic tree, and shot shows you a \
            window. Use them when asked about one of those applications. Its maistro-fs tools read files and \
            folders without a shell: stat, list, tree, read and search, each answering in structured JSON, with \
            text decoded only in an encoding it names. Prefer them to Bash for looking at files. \
            Its maistro-session tools keep the session's assets, what the session works on: assets lists them, \
            add_asset and remove_asset change the list once the human allows it, and note_asset says what one is \
            for. A folder asset is somewhere you may work besides the working folder. \
            The same tools keep the session's data, lists of short items under headings (objectives, tasks, \
            requirements, decisions, open questions) that the human reads at a glance: data reads them, and \
            change_data records what was decided or asked for and ticks off what was done, against the version \
            you read. Read them when the work needs them; they are not given to you every turn. \
            To drive an application (keys, clicks, typing), use \
            ottermate through the shell (C:/Users/User/Documents/GitHub/vexelray-gui/vexelray-gui-automation-cli/ottermate, \
            guide at vexelray-gui/docs/guides/ottermate.md).""";

    /** The CLI's error when it has no sign-in, or has lost it: {@code Not logged in · Please run /login}. */
    public static final String AUTHENTICATION_FAILED = "authentication_failed";

    /** What the agent is told when the human says no. */
    public static final String DENIED = "The human denied this in Maistro. Do not retry it; ask what they want instead.";

    /** Refusals, as the status line says them. */
    static final String BUSY = "The agent is working. Interrupt it (Escape) or wait for the reply, then switch.";
    static final String BRANCH_BUSY =
            "The branch is working. Interrupt it (Escape) or wait for its reply, then merge.";
    /** What a change to the assets or the data asked for as the host ends is answered. */
    static final String CLOSING = "The session is ending; nothing was changed.";

    private final Launch launch;
    /**
     * When Claude Code compacts each strand, and what its summary keeps: the conversation's setting, the same for
     * every strand of it. A new conversation starts with the launch's ({@link Compaction#fromProperties}).
     */
    private volatile Compaction compaction = Compaction.fromProperties();
    private final Toolset toolset;
    private final Events events;
    private final Executor work;
    private final Map<String, Lane> lanes = new ConcurrentHashMap<>();
    /** The number the next branch is called by: {@code b1}, {@code b2}, ... */
    private final AtomicInteger branches = new AtomicInteger(1);
    /** Whether a message said now is kept back for sign-in; until a client says, it is. */
    private volatile boolean holds = true;
    /** The session's assets, as the events this host made say them. Written under {@link #assetsLock}. */
    private volatile Assets assets = Assets.NONE;
    /** Held while an asset change is checked and said, so two changes are said in the order they were made. */
    private final Object assetsLock = new Object();
    /** The session's data, as the changes this host made say it. Written under {@link #dataLock}. */
    private volatile SessionData data = SessionData.START;
    /** Held while a data change is applied, written and said, so changes are said in the order they were made. */
    private final Object dataLock = new Object();
    /** Where the data's changes are kept: nowhere until the host is given its folder ({@link #keepDataIn}). */
    private volatile DataFile dataFile = DataFile.NONE;
    /**
     * The session desk: where changes to the assets and the data are made, one at a time and in order, off the thread
     * commands arrive on. An asset is checked against the disk there (a path on a server that has gone can take a long
     * time to answer), and a data change is written to its log there, so the commands after either never wait.
     */
    private final ExecutorService deskWork =
            Executors.newSingleThreadExecutor(Thread.ofVirtual().name("maistro-desk").factory());
    private final AssetCheck check;
    /** What refuses each change asked for and not yet made, as the host closes, so nobody waits on one. */
    private final Set<Runnable> pending = ConcurrentHashMap.newKeySet();
    private final SessionDesk desk = new Desk();
    /** The fork that keeps the session's data current after each turn of the main strand. */
    private final Fork fork;

    /**
     * @param tools the tools for this host's agents, made from where they change the session's assets ({@link #desk})
     * @param work  where processes are started, written to and ended: never the thread commands arrive on
     */
    public Host(Launch launch, Function<SessionDesk, Toolset> tools, Events events, Executor work) {
        this.launch = launch;
        this.events = events;
        this.work = work;
        this.check = new AssetCheck(FileNames.current(),
                (launch.cwd().isBlank() ? Path.of("") : Path.of(launch.cwd())).toAbsolutePath().normalize());
        this.toolset = tools.apply(desk);
        this.fork = new Fork(this, desk, "maistro");
    }

    /** The session's assets, as this host last said them: what a strand's process is started with. */
    public Assets assets() {
        return assets;
    }

    Launch launch() {
        return launch;
    }

    Toolset toolset() {
        return toolset;
    }

    Executor work() {
        return work;
    }

    boolean holds() {
        return holds;
    }

    <T extends Up.Event> void emit(MessageType<T> type, LongFunction<T> event) {
        events.emit(type, event);
    }

    /**
     * What every Claude Code process of this session is started with: each strand's, and the fork's. One place, so a
     * fork begins exactly as the strand it copies did (its system prompt, its folders, its model), which is what lets
     * Claude Code read the conversation it carries on from its prompt cache rather than afresh. The caller adds the
     * session to resume and the tools.
     */
    AgentSession.Options agentOptions(Path exe) {
        Assets a = assets;
        Compaction c = compaction;
        String prompt = CONTEXT + "\n\n" + MapProtocol.INSTRUCTIONS + (a.isEmpty() ? "" : "\n\n" + a.prompt())
                + (c.prompt().isEmpty() ? "" : "\n\n" + c.prompt());
        return AgentSession.Options.of(exe)
                .withAppendSystemPrompt(prompt)
                .withEnvironment(c.environment())
                .withAddedFolders(a.folders())
                .withPermissionPrompts()
                .withModel(blankToNull(launch.model()))
                .withPermissionMode(blankToNull(launch.permissionMode()))
                .withWorkingDirectory(launch.cwd().isBlank() ? null : Path.of(launch.cwd()));
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    /** Strand {@code id}'s lane, made the first time it is wanted. */
    public Lane lane(String id) {
        return lanes.computeIfAbsent(id, s -> new Lane(this, s));
    }

    /** The main strand's id. */
    public static final String MAIN = "main";

    // ------------------------------------------------------------------ commands

    /**
     * Whether a message said now is to be kept back. Let go, every lane's kept messages go, in the order they were
     * said.
     */
    public void account(boolean holdsNow) {
        holds = holdsNow;
        if (!holdsNow) {
            for (Lane l : new ArrayList<>(lanes.values())) {
                l.release();
            }
        }
    }

    /** Claude Code said it is not signed in: hold what is said from now until a client says otherwise. */
    void signInLost() {
        holds = true;
    }

    public void say(Down.Say say) {
        if (say.strand().equals(MAIN)) {
            fork.turnStarted();
        }
        lane(say.strand()).send(say);
    }

    public void interrupt(String strand) {
        Lane l = lanes.get(strand);
        if (l != null && l.interrupt()) {
            status("Interrupted");
        }
    }

    public void answer(String strand, String askId, boolean allow) {
        Lane l = lanes.get(strand);
        if (l != null) {
            l.answer(askId, allow);
        }
    }

    public void answerAlways(String strand, String askId, int offer) {
        Lane l = lanes.get(strand);
        if (l != null) {
            l.answerAlways(askId, offer);
        }
    }

    /** Start a branch from node {@code nodeId}, under the next name; its process starts with its first message. */
    public void branch(String nodeId) {
        String id = "b" + branches.getAndIncrement();
        emit(Wire.BRANCHED, seq -> new Up.Branched(seq, id, nodeId));
    }

    /** Merge branch {@code id}: its process ends and it goes. Not while it is working. */
    public void merge(String id) {
        if (id.equals(MAIN)) {
            return;
        }
        Lane l = lanes.get(id);
        if (l != null && l.busy()) {
            status(BRANCH_BUSY);
            return;
        }
        retire(id);
        emit(Wire.MERGED, seq -> new Up.Merged(seq, id));
    }

    /** Close branch {@code id}: its process ends, and it goes. Not the main strand. */
    public void abandon(String id) {
        if (id.equals(MAIN)) {
            return;
        }
        retire(id);
        emit(Wire.ABANDONED, seq -> new Up.Abandoned(seq, id));
    }

    /**
     * The host is to end ({@code Down.Stop}): every process ends, whatever it was doing, and the clients hear
     * {@link Up.Stopping}, the last event, so they know it was told to go. Ending the host itself is its server's.
     */
    public void stop() {
        retireAll();
        emit(Wire.STOPPING, seq -> new Up.Stopping(seq, ""));
    }

    /**
     * Carry on with the saved conversation {@code json}: every process ends, and each strand's next message starts
     * Claude Code with {@code --resume} and that strand's session id. Not while any strand is working.
     */
    public void resume(String json) {
        if (busy()) {
            status(BUSY);
            return;
        }
        Conversation c;
        try {
            c = ConversationCodec.decode(json);
        } catch (IllegalArgumentException e) {
            status("Could not open that conversation: " + e.getMessage());
            return;
        }
        retireAll();
        synchronized (assetsLock) {
            assets = c.assets();
        }
        fork.switchTo(c.keepLists());
        compaction = c.compaction();
        lane(MAIN).resumeFrom(c.agent().sessionId());
        int highest = 0;
        for (Conversation.Branch b : c.branches()) {
            lane(b.id()).resumeFrom(b.agent().sessionId());
            highest = Math.max(highest, number(b.id()));
        }
        branches.set(highest + 1);
        events.startOver(Wire.RESUMED, seq -> new Up.Resumed(seq, "", json));
    }

    /**
     * A turn of the main strand ended in Claude Code session {@code sessionId}: the fork brings the data in line with it
     * (docs/sessions.md, <i>The fork that keeps it current</i>). Returns at once.
     */
    void mainTurnEnded(String sessionId) {
        fork.after(sessionId);
    }

    /**
     * Keep the session's lists current after each turn of the main strand, or stop: the conversation's switch, saved
     * with it. Turned off, a fork running now is ended; what it changed stays.
     */
    public void keepListsCurrent(boolean on) {
        fork.switchTo(on);
        emit(Wire.FORK_SWITCHED, seq -> new Up.ForkSwitched(seq, "", on));
    }

    /** The conversation's compaction, as its strands are started with it. */
    public Compaction compaction() {
        return compaction;
    }

    /**
     * Compact the conversation from now on as said, what a summary keeps as it was: saved with it, and taken by each
     * strand's Claude Code when it next starts, which for one running is before its next message (Claude Code reads
     * these only as it starts). A threshold changed leaves the system prompt as it was, so the restart reads the
     * conversation from the prompt cache.
     */
    public void compactAs(boolean auto, int percent, long window) {
        Compaction next = new Compaction(auto, percent, window, compaction.keep());
        if (next.equals(compaction)) {
            return;
        }
        compaction = next;
        startAgain("the conversation's compaction changed");
        emit(Wire.COMPACTION_SET, seq -> new Up.CompactionSet(seq, "", next.auto(), next.percent(), next.window(),
                next.keep()));
    }

    /**
     * Bring the lists in line with the conversation now, switch on or off: one fork of the main strand as it last
     * ended. The status line says why not, when there is nothing to copy yet or forks are off for this run.
     */
    public void updateListsNow() {
        String why = fork.now(lane(MAIN).lastSessionId());
        if (!why.isEmpty()) {
            status(why);
        }
    }

    /** Keep each fork's cost in {@code log} from now on: what the forks have cost so far. As the host starts. */
    Forking keepForksIn(ForkLog log) {
        return fork.keepIn(log);
    }

    /** Where the session's assets are changed: the window's commands and the agent's {@code maistro-session} tools. */
    public SessionDesk desk() {
        return desk;
    }

    /**
     * Add {@code given} to the assets, saying {@code note} (docs/sessions.md, <i>Assets</i>): checked against the disk
     * on a thread of its own, then listed as what it was found to be, or refused. A refusal of the person's is said
     * in the status line; one of the agent's is said to it, by its tool. One already listed keeps who added it and
     * when, and takes {@code note} unless it is empty. Returns at once.
     */
    public CompletableFuture<AssetDesk.Change> addAsset(String given, String note, Author by) {
        return onDesk("assets", () -> {
            AssetCheck.Found f = check.check(given);
            if (!f.ok()) {
                LOG.info("not an asset: {} ({})", given, f.problem());
                if (by == Author.PERSON) {
                    status(f.problem());
                }
                return AssetDesk.Change.refused(f.problem(), assets);
            }
            Asset a;
            Assets after;
            boolean known;
            synchronized (assetsLock) {
                Optional<Asset> old = assets.find(f.address());
                known = old.isPresent();
                a = old.map(o -> note.isBlank() ? o : o.withNote(note))
                        .orElseGet(() -> new Asset(f.kind(), f.address(), note, by, System.currentTimeMillis()));
                if (known && a.equals(old.get())) {
                    return AssetDesk.Change.made(a.address() + " is already an asset.", a, assets);
                }
                assets = assets.with(a);
                after = assets;
                LOG.info("asset listed by {}: {} {}", by.label(), a.kind().label(), a.address());
                emit(Wire.ASSET_ADDED, seq -> new Up.AssetAdded(seq, "", a.kind().label(), a.address(), a.note(),
                        a.by().label(), a.added()));
            }
            assetsChanged();
            return AssetDesk.Change.made(known ? a.address() + " was already an asset; its note now says " + a.note()
                    + "." : "Listed " + a.kind().label() + " " + a.address() + " as an asset.", a, after);
        }, why -> AssetDesk.Change.refused(why, assets));
    }

    /**
     * Take the asset at {@code address} out of the list: as listed, or another spelling of the same path. Refused if
     * none is there. In order with the others.
     */
    public CompletableFuture<AssetDesk.Change> removeAsset(String address) {
        return onDesk("assets", () -> {
            Assets after;
            Asset a;
            synchronized (assetsLock) {
                Optional<Asset> found = located(address);
                if (found.isEmpty()) {
                    return AssetDesk.Change.refused(notListed(address), assets);
                }
                a = found.get();
                assets = assets.without(a.address());
                after = assets;
                LOG.info("asset taken out: {}", a.address());
                emit(Wire.ASSET_REMOVED, seq -> new Up.AssetRemoved(seq, "", a.address()));
            }
            assetsChanged();
            return AssetDesk.Change.made("Took " + a.address() + " out of the assets.", null, after);
        }, why -> AssetDesk.Change.refused(why, assets));
    }

    /** The asset at {@code address} says {@code note} now; refused if none is there. In order with the others. */
    public CompletableFuture<AssetDesk.Change> noteAsset(String address, String note) {
        return onDesk("assets", () -> {
            String n = Asset.note(note);
            Asset a;
            Assets after;
            synchronized (assetsLock) {
                Optional<Asset> found = located(address);
                if (found.isEmpty()) {
                    return AssetDesk.Change.refused(notListed(address), assets);
                }
                if (found.get().note().equals(n)) {
                    LOG.debug("no note to change at {}", address);
                    return AssetDesk.Change.made(found.get().address() + " already says that.", found.get(), assets);
                }
                a = found.get().withNote(n);
                assets = assets.with(a);
                after = assets;
                LOG.info("asset noted: {}", a.address());
                emit(Wire.ASSET_NOTED, seq -> new Up.AssetNoted(seq, "", a.address(), n));
            }
            assetsChanged();
            return AssetDesk.Change.made(n.isEmpty() ? a.address() + " has no note now."
                    : a.address() + " says " + n + " now.", a, after);
        }, why -> AssetDesk.Change.refused(why, assets));
    }

    /** The session's data, as this host last said it. */
    public SessionData data() {
        return data;
    }

    /**
     * Keep the session's data in {@code file} from now on, and read what it already holds: the data folded from its
     * log. Called once, as the host starts on its folder and before any client hears it. A log that cannot be read is
     * not written to either, so nothing is appended to a file whose start is unknown; the session starts its data
     * afresh and says why.
     */
    public SessionData keepDataIn(DataFile file) {
        synchronized (dataLock) {
            try {
                data = SessionData.fold(file.read());
                dataFile = file;
                LOG.info("the session's data is at version {}", data.version());
            } catch (IOException e) {
                LOG.warn("could not read the session's data; it starts afresh and is not kept", e);
                data = SessionData.START;
                status("The session's lists could not be read (" + e.getMessage() + "): changes to them are not kept.");
            }
            return data;
        }
    }

    /**
     * Make {@code asked} to the session's data (docs/sessions.md, <i>Session data</i>): applied on the session desk,
     * after the changes asked for before it, written to the log, and said to every client. The person's change is made
     * against the data as it stands, so it is never refused as stale; anyone else's is made against the version it
     * names, and is refused when what it touches has been changed since by someone else. A refusal of the person's is
     * said on the status line. Returns at once.
     */
    public CompletableFuture<SessionData.Applied> changeData(Change asked) {
        return onDesk("lists", () -> make(asked), why -> new SessionData.Applied(data, null, why));
    }

    /**
     * Undo the change made at {@code version} to the session's data, as the person (docs/sessions.md, <i>Undo</i>): if
     * it is still the latest not yet undone, the change that undoes it is made as any other is, and kept in the log as
     * the undo of that version. If something was changed since the window named it, nothing is undone and the status
     * line says so, since what Undo would do now is not what was asked. Returns at once.
     */
    public CompletableFuture<SessionData.Applied> undoData(long version) {
        return onDesk("lists", () -> {
            Optional<SessionData.Step> next;
            synchronized (dataLock) {
                next = data.nextUndo();
                if (next.isPresent() && next.get().version() == version) {
                    LOG.info("undoing data version {}: {}", version, next.get().what());
                    // Each of an undo's changes is kept and said in turn, under the lock, so nothing comes between.
                    SessionData.Applied a = null;
                    for (Change c : next.get().inverses()) {
                        a = make(c.undoing(version));
                        if (!a.ok()) {
                            break;
                        }
                    }
                    return a;
                }
            }
            String why = next.isEmpty() ? "There is nothing in the lists to undo."
                    : "The lists changed since: Undo now names the latest change, " + next.get().what() + ".";
            LOG.info("undo of data version {} refused: {}", version, why);
            status(why);
            return new SessionData.Applied(data, null, why);
        }, why -> new SessionData.Applied(data, null, why));
    }

    /** Apply {@code asked}, keep it and say it, or say why not: on the session desk's thread. */
    private SessionData.Applied make(Change asked) {
        SessionData.Applied a;
        synchronized (dataLock) {
            long against = asked.by() == Author.PERSON ? data.version() : asked.against();
            a = data.apply(asked.madeBy(asked.by(), against, System.currentTimeMillis()));
            if (a.ok()) {
                try {
                    dataFile.append(a.change());
                } catch (IOException e) {
                    LOG.warn("could not write a change to the session's data", e);
                    a = new SessionData.Applied(data, null, "The change could not be kept: " + e.getMessage());
                }
            }
            if (a.ok()) {
                data = a.data();
                Change c = a.change();
                LOG.info("data {} by {}: {} (version {})", c.op().label(), c.by().label(), c.id(),
                        data.version());
                emit(Wire.DATA_CHANGED, seq -> new Up.DataChanged(seq, "", c.op().label(), c.id(), c.heading(),
                        c.text(), c.done(), c.position(), c.by().label(), c.against(), c.at(), c.undoes()));
                return a;
            }
        }
        LOG.info("data change refused: {} ({})", asked.op().label(), a.refused());
        if (asked.by() == Author.PERSON) {
            status(a.refused());
        }
        return a;
    }

    /**
     * The asset {@code address} names: listed as given, or, for a path, listed as the real path it resolves to, so
     * the agent may name it as it likes. Reads the disk, so only on the assets' thread.
     */
    private Optional<Asset> located(String address) {
        String given = address.strip();
        Optional<Asset> exact = assets.find(given);
        if (exact.isPresent() || given.isEmpty()) {
            return exact;
        }
        AssetCheck.Found f = check.check(given);
        return f.ok() ? assets.find(f.address()) : Optional.empty();
    }

    private String notListed(String address) {
        return address.strip() + " is not an asset. The assets are: "
                + (assets.isEmpty() ? "none" : String.join(", ", assets.entries().stream().map(Asset::address)
                .toList())) + ".";
    }

    /**
     * Run {@code change} on the session desk's thread, after those already asked for, and complete the future with
     * what it came to. What goes wrong there is logged: nothing else would hear it, since the host's own output goes
     * nowhere; the future is completed with {@code refused} saying why. A change that never runs, because the host
     * closed first, is refused too, so nobody waits on it.
     */
    private <T> CompletableFuture<T> onDesk(String what, Supplier<T> change, Function<String, T> refused) {
        CompletableFuture<T> done = new CompletableFuture<>();
        Runnable closing = () -> done.complete(refused.apply(CLOSING));
        pending.add(closing);
        done.whenComplete((c, e) -> pending.remove(closing));
        try {
            deskWork.execute(() -> {
                try {
                    done.complete(change.get());
                } catch (RuntimeException e) {
                    LOG.warn("a change to the " + what + " failed", e);
                    String why = "The " + what + " could not be changed: " + e.getMessage();
                    status(why);
                    done.complete(refused.apply(why));
                }
            });
        } catch (RejectedExecutionException closed) {
            LOG.debug("a change to the {} came as the host closed; dropped", what);
            done.complete(refused.apply(CLOSING));
        }
        return done;
    }

    /** Every strand's process is given the new list before its next message. */
    private void assetsChanged() {
        startAgain("the session's assets changed");
    }

    /** Every strand's process is started again before its next message, given what is current. */
    private void startAgain(String why) {
        for (Lane l : lanes.values()) {
            l.startAgain(why);
        }
    }

    private static int number(String branch) {
        try {
            return branch.startsWith("b") ? Integer.parseInt(branch.substring(1)) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    void status(String text) {
        emit(Wire.STATUS, seq -> new Up.Status(seq, "", text));
    }

    /** Whether any strand is mid-turn. */
    public boolean busy() {
        for (Lane l : lanes.values()) {
            if (l.busy()) {
                return true;
            }
        }
        return false;
    }

    /** Lane {@code id} goes: nothing it says after this counts, and its process is ended by {@code work}. */
    private void retire(String id) {
        Lane l = lanes.remove(id);
        if (l != null) {
            AgentSession s = l.retire();
            if (s != null) {
                work.execute(s::close);
            }
        }
    }

    private void retireAll() {
        for (String id : new ArrayList<>(lanes.keySet())) {
            retire(id);
        }
    }

    /** Every process ends, waiting for each, and the tools close. */
    @Override
    public void close() {
        fork.close();
        deskWork.shutdownNow();
        for (Runnable refuse : List.copyOf(pending)) {
            refuse.run();
        }
        List<Lane> all = new ArrayList<>(lanes.values());
        lanes.clear();
        for (Lane l : all) {
            AgentSession s = l.retire();
            if (s != null) {
                s.close();
            }
        }
        toolset.close();
    }

    /** The host's assets and data as a desk: the same changes, the same order, the same events, whoever asks. */
    private final class Desk implements SessionDesk {

        @Override
        public Assets assets() {
            return assets;
        }

        @Override
        public CompletableFuture<Change> add(String given, String note, Author by) {
            return addAsset(given, note, by);
        }

        @Override
        public CompletableFuture<Change> remove(String address) {
            return removeAsset(address);
        }

        @Override
        public CompletableFuture<Change> note(String address, String note) {
            return noteAsset(address, note);
        }

        @Override
        public SessionData data() {
            return data;
        }

        @Override
        public CompletableFuture<SessionData.Applied> change(dev.vexelray.maistro.data.Change c) {
            return changeData(c);
        }
    }

    // ------------------------------------------------------------------ helpers

    /** An offer as a button says it; one written to a settings file says so, since it outlives the conversation. */
    public static String offerLabel(Suggestion s) {
        return s.persistent() ? s.label() + " (saved to settings)" : s.label();
    }

    /**
     * A tool call in one line: the argument that says what it does (a command, a path, a pattern), or the input as
     * JSON when none of those is there.
     */
    public static String describe(String tool, JsonValue input) {
        for (String key : new String[] {"command", "file_path", "path", "address", "pattern", "url", "query",
                "description"}) {
            String v = input.get(key).asString("");
            if (!v.isEmpty()) {
                return firstLine(v);
            }
        }
        String json = input.toJson();
        return json.length() > 200 ? json.substring(0, 200) + "…" : json;
    }

    static String firstLine(String s) {
        String t = s.strip();
        int nl = t.indexOf('\n');
        String line = nl < 0 ? t : t.substring(0, nl) + " …";
        return line.length() > 240 ? line.substring(0, 240) + "…" : line;
    }
}
