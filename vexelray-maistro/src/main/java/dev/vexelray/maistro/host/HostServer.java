package dev.vexelray.maistro.host;

import dev.vexelray.maistro.author.Author;
import dev.vexelray.maistro.archive.ConversationFiles;
import dev.vexelray.maistro.data.Change;
import dev.vexelray.maistro.data.DataFile;
import dev.vexelray.maistro.data.SessionData;
import dev.vexelray.maistro.session.Forking;
import dev.vexelray.maistro.session.MapState;
import dev.vexelray.maistro.session.Meta;
import dev.vexelray.maistro.session.SessionCodec;
import dev.vexelray.maistro.session.SessionFold;
import dev.vexelray.maistro.session.SessionState;
import dev.vexelray.maistro.session.Strand;
import dev.vexelray.maistro.tools.SessionDesk;
import dev.vexelray.maistro.tools.Toolset;
import dev.vexelray.maistro.wire.Down;
import dev.vexelray.maistro.wire.Up;
import dev.vexelray.maistro.wire.Wire;
import sibarum.elektro.queue.Conduit;
import sibarum.elektro.queue.ElektroException;
import sibarum.elektro.queue.message.MessageType;
import sibarum.elektro.queue.message.PeerId;
import sibarum.elektro.queue.transport.PeerListener;
import sibarum.elektro.queue.DefaultConduit;
import sibarum.elektro.queue.transport.Transport;
import sibarum.elektro.queue.transport.local.LocalTransport;
import sibarum.probe.Log;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongFunction;
import java.util.function.Supplier;

/**
 * A {@link Host} on the wire: an elektro-Q conduit that hears {@link Down} commands from its clients and sends them
 * the host's {@link Up} events, numbered, in one order, kept so a client attaching late is told what it missed.
 *
 * <p>The conduit is on elektro-Q's in-VM transport when the host lives in the window's process (a test, or
 * {@code --host=local}), and on a Unix-domain socket when it is a process of its own ({@link HostProcess},
 * docs/sessions.md, slice 2). Nothing else differs between them.
 *
 * <h2>Threads</h2>
 *
 * <p>Commands are heard on the conduit's receive thread, one at a time and in the order sent, and handed to the host,
 * which returns at once. Events are numbered and sent under this object's lock, from whichever thread made them; a
 * send blocks only while a client's inbox is full, and on a socket for at most {@link Endpoint#SEND_TIMEOUT}, after
 * which that client is let go; and a client's thread folding events never waits on this one, so
 * nothing here can wait in a circle.
 */
public final class HostServer implements Events, SessionHost {

    private static final Log LOG = Log.of("vexelray-maistro.host");

    /** Set once the conduit has started, since a TCP port is known only then. */
    private volatile String endpoint;
    private final Conduit conduit;
    /** The host's own threads for its processes, shut down with it; null when it was handed its executor. */
    private final ExecutorService owned;
    private final Host host;

    /**
     * How many events are kept for a client reattaching from a number (slice 3) to be sent what it missed. One asking
     * from further back is sent a snapshot instead.
     */
    static final int KEPT = 1000;

    /**
     * The newest events, oldest first, at most {@link #KEPT}, back no further than the last that started the
     * conversation over. Guarded by this.
     */
    private final ArrayDeque<Kept<?>> log = new ArrayDeque<>();
    /** The number of the newest event; 0 before the first. Guarded by this. */
    private long seq;
    /** The session, every event so far folded into it ({@link SessionFold}). Guarded by this. */
    private SessionState state = SessionState.startingAt(System.currentTimeMillis());
    /** Keeps the conversation on disk; null for a host that keeps nothing (a test). */
    private final Keeper keeper;
    /** The clients hearing events. Guarded by this. */
    private final Set<PeerId> attached = new LinkedHashSet<>();

    private HostServer(Conduit conduit, Launch launch, Function<SessionDesk, Toolset> tools, Executor work,
                       ExecutorService owned, Path folder, Keeper keeper) {
        this.conduit = conduit;
        this.owned = owned;
        this.keeper = keeper;
        this.host = new Host(launch, tools, this, work);
        if (folder != null) {
            // A session folder is named by its conversation's id, so a new one is that conversation from the start.
            long now = System.currentTimeMillis();
            this.state = new SessionState(new Meta(folder.getFileName().toString(), "", now),
                    java.util.List.of(Strand.MAIN_EMPTY), MapState.EMPTY);
        }
        this.state = state.withCompaction(host.compaction());
    }

    /**
     * Carry on with the conversation saved in {@code folder}, if it has one: each strand's next message resumes its
     * Claude Code session. Its data is read from its own log first, so the resume finds it there. Before the conduit
     * starts, so no client sees the session before it.
     */
    private void load(Path folder) {
        if (folder == null) {
            return;
        }
        SessionData data = host.keepDataIn(DataFile.in(folder));
        Forking forks = host.keepForksIn(ForkLog.in(folder));
        synchronized (this) {
            state = state.withData(d -> data).withFork(f -> forks);
        }
        try {
            ConversationFiles.read(folder).ifPresent(json -> {
                LOG.info("carrying on with the conversation saved in {}", folder);
                host.resume(json);
            });
        } catch (java.io.IOException e) {
            LOG.warn("could not read the conversation saved in " + folder + "; starting it empty", e);
        }
    }

    /**
     * Start a host serving at {@code name} in this process's in-VM switch, with the toolset {@code tools} makes from its
     * assets for its agents: the window's own host when it runs one in its process ({@code --host=local}), and a
     * test's. It owns that toolset, and closes it. Its processes are started and written to on virtual threads of its own.
     */
    public static HostServer start(String name, Launch launch, Function<SessionDesk, Toolset> tools, Path folder) {
        ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
        return start(name, launch, tools, threads, threads, folder);
    }

    /**
     * As {@link #start(String, Launch, Function, Path)}, with the host's processes started and written to on
     * {@code work}: for a test that runs that work itself, when it chooses. {@code folder} null keeps nothing.
     */
    public static HostServer start(String name, Launch launch, Function<SessionDesk, Toolset> tools, Executor work,
                                   Path folder) {
        return start(name, launch, tools, work, null, folder);
    }

    private static HostServer start(String name, Launch launch, Function<SessionDesk, Toolset> tools, Executor work,
                                    ExecutorService owned, Path folder) {
        String endpoint = Endpoint.local(name);
        return open(LocalTransport.listening(name), () -> endpoint, launch, tools, work, owned, folder);
    }

    /**
     * Start a host serving on the Unix-domain socket {@code socket}, or on a loopback TCP port when that path is too
     * long for {@code AF_UNIX}: a host in a process of its own (docs/sessions.md, slice 2), or a test of one. A stale
     * socket file left by a host that crashed is cleared; a live one there is a failure. It owns the toolset
     * {@code tools} makes, and closes it.
     */
    public static HostServer listen(Path socket, Launch launch, Function<SessionDesk, Toolset> tools, Path folder) {
        ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
        return listen(socket, launch, tools, threads, threads, folder);
    }

    /**
     * As {@link #listen(Path, Launch, Function, Path)}, with the host's processes started and written to on
     * {@code work}. {@code folder} null keeps nothing.
     */
    public static HostServer listen(Path socket, Launch launch, Function<SessionDesk, Toolset> tools, Executor work,
                                    Path folder) {
        return listen(socket, launch, tools, work, null, folder);
    }

    private static HostServer listen(Path socket, Launch launch, Function<SessionDesk, Toolset> tools, Executor work,
                                     ExecutorService owned, Path folder) {
        if (!Endpoint.fitsSocket(socket.toAbsolutePath())) {
            LOG.info("{} is longer than an AF_UNIX path may be; listening on loopback TCP", socket.toAbsolutePath());
        }
        Endpoint.Listening l = Endpoint.listening(socket);
        return open(l.transport(), l.endpoint(), launch, tools, work, owned, folder);
    }

    /**
     * The conduit on {@code transport}, started; {@code endpoint} is read once it has, since a TCP port is known only
     * then.
     */
    private static HostServer open(Transport transport, Supplier<String> endpoint, Launch launch,
                                   Function<SessionDesk, Toolset> tools, Executor work, ExecutorService owned,
                                   Path folder) {
        Conduit conduit = new DefaultConduit("maistro-host", transport, Wire.registry());
        HostServer server = new HostServer(conduit, launch, tools, work, owned, folder,
                folder == null ? null : new Keeper(folder, System::currentTimeMillis));
        server.listen();
        server.load(folder);
        try {
            conduit.start().toCompletableFuture().get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            server.close();
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new ElektroException("could not start the session host: " + cause.getMessage(), cause);
        }
        server.endpoint = endpoint.get();
        LOG.info("session host serving at {}", server.endpoint);
        return server;
    }

    @Override
    public String endpoint() {
        return endpoint;
    }

    /** The host itself, for a test to drive as a process's reader would. */
    public Host host() {
        return host;
    }

    /**
     * Whether no client is attached and no strand is working: what a host in a process of its own waits for before it
     * ends itself ({@link HostProcess}).
     */
    public boolean quiet() {
        synchronized (this) {
            if (!attached.isEmpty()) {
                return false;
            }
        }
        return !host.busy();
    }

    private void listen() {
        conduit.subscribe(Wire.ATTACH, (m, ctx) -> attach(ctx.source(), m.fromSeq()));
        conduit.subscribe(Wire.SYNC, (m, ctx) -> ctx.reply(Wire.SYNCED, new Down.Synced(newest())));
        conduit.subscribe(Wire.ACCOUNT_STATE, (m, ctx) -> host.account(m.holds()));
        conduit.subscribe(Wire.SAY, (m, ctx) -> host.say(m));
        conduit.subscribe(Wire.INTERRUPT, (m, ctx) -> host.interrupt(m.strand()));
        conduit.subscribe(Wire.ANSWER, (m, ctx) -> host.answer(m.strand(), m.askId(), m.allow()));
        conduit.subscribe(Wire.ANSWER_ALWAYS, (m, ctx) -> host.answerAlways(m.strand(), m.askId(), m.offer()));
        conduit.subscribe(Wire.BRANCH, (m, ctx) -> host.branch(m.nodeId()));
        conduit.subscribe(Wire.MERGE, (m, ctx) -> host.merge(m.strand()));
        conduit.subscribe(Wire.ABANDON, (m, ctx) -> host.abandon(m.strand()));
        conduit.subscribe(Wire.RESUME, (m, ctx) -> host.resume(m.conversation()));
        conduit.subscribe(Wire.STOP, (m, ctx) -> stop());
        conduit.subscribe(Wire.ADD_ASSET, (m, ctx) -> host.addAsset(m.address(), m.note(), Author.PERSON));
        conduit.subscribe(Wire.REMOVE_ASSET, (m, ctx) -> host.removeAsset(m.address()));
        conduit.subscribe(Wire.NOTE_ASSET, (m, ctx) -> host.noteAsset(m.address(), m.note()));
        conduit.subscribe(Wire.CHANGE_DATA, (m, ctx) -> Change.Op.named(m.op()).ifPresentOrElse(
                op -> host.changeData(new Change(op, m.id(), m.heading(), m.text(), m.done(), m.position(),
                        Author.PERSON, 0, 0)),
                () -> host.status("This session host does not know how to " + m.op() + ".")));
        conduit.subscribe(Wire.UNDO_DATA, (m, ctx) -> host.undoData(m.version()));
        conduit.subscribe(Wire.SET_FORKING, (m, ctx) -> host.keepListsCurrent(m.on()));
        conduit.subscribe(Wire.RUN_FORK, (m, ctx) -> host.updateListsNow());
        conduit.subscribe(Wire.SET_COMPACTION, (m, ctx) -> host.compactAs(m.auto(), m.percent(), m.window()));
        conduit.addPeerListener(new PeerListener() {
            @Override
            public void onConnected(PeerId peer) {
                LOG.debug("client {} connected", peer.handle());
            }

            @Override
            public void onDisconnected(PeerId peer) {
                detach(peer);
            }
        });
    }

    private synchronized long newest() {
        return seq;
    }

    /** What ends the host once it has been told to stop: its process, or, in the window's process, the server. */
    private volatile Runnable whenStopped = () -> { };

    /**
     * What ends this host once a client has told it to stop and every client has heard so: a host in a process of its
     * own exits ({@link HostProcess}); one in the window's process is closed. Run on a thread of its own, not the one
     * commands arrive on, since it closes the conduit that thread reads.
     */
    public void whenStopped(Runnable end) {
        this.whenStopped = end;
    }

    /**
     * End this host as a client's {@code Down.Stop} does: every agent ends, the clients hear {@link Up.Stopping}, and
     * then {@link #whenStopped} runs on a thread of its own. Also what the host's icon's Stop does.
     */
    public void stop() {
        LOG.info("told to stop: ending every agent, saving, and going");
        host.stop();
        Thread.ofVirtual().name("maistro-host-stop").start(whenStopped);
    }

    /** Told the conversation's title each time it changes; null for nobody. */
    private volatile Consumer<String> titles;

    /**
     * Tell {@code watcher} the conversation's title each time it changes, on the thread that made the event, under
     * this server's lock: so it must return at once (the icon's tooltip). Once now, with the title as it stands.
     */
    public void onTitle(Consumer<String> watcher) {
        String now;
        synchronized (this) {
            titles = watcher;
            now = state.meta().title();
        }
        watcher.accept(now);
    }

    /** The session as this host has folded its own events, for a test. */
    public synchronized SessionState state() {
        return state;
    }

    /**
     * Client {@code peer} hears what it missed from event {@code fromSeq} on, then each new event. If those events are
     * still kept it is sent them; otherwise, and always for a client starting from nothing ({@code fromSeq} 0), it is
     * sent the session as it stands, as one {@link Up.Snapshot} numbered as the newest event, in place of every event
     * since the conversation began.
     */
    private synchronized void attach(PeerId peer, long fromSeq) {
        long oldest = log.isEmpty() ? seq + 1 : log.getFirst().seq();
        try {
            if (fromSeq > seq || (fromSeq > 0 && fromSeq >= oldest)) {
                for (Kept<?> k : log) {
                    if (k.seq() >= fromSeq) {
                        k.sendTo(conduit, peer);
                    }
                }
                LOG.info("client {} attached from event {}", peer.handle(), fromSeq);
            } else {
                conduit.action(Wire.SNAPSHOT).emit(new Up.Snapshot(seq, "", SessionCodec.encode(state)), peer);
                LOG.info("client {} attached with a snapshot at event {}", peer.handle(), seq);
            }
        } catch (ElektroException gone) {
            LOG.debug("client {} went before it was attached: {}", peer.handle(), gone.getMessage());
            return;
        }
        attached.add(peer);
    }

    private synchronized void detach(PeerId peer) {
        if (attached.remove(peer)) {
            LOG.info("client {} detached", peer.handle());
            checkAsks();
        }
    }

    @Override
    public <T extends Up.Event> void emit(MessageType<T> type, LongFunction<T> event) {
        send(type, event, false);
    }

    @Override
    public <T extends Up.Event> void startOver(MessageType<T> type, LongFunction<T> event) {
        send(type, event, true);
    }

    /**
     * Number the event, fold it into the session, keep it, and send it to every client attached; and once the session
     * is at rest, hand it to the {@link Keeper}. Folding is pure and quick, so it happens here, in the order the events
     * are numbered.
     */
    private synchronized <T extends Up.Event> void send(MessageType<T> type, LongFunction<T> event, boolean over) {
        T e = event.apply(++seq);
        String titleBefore = state.meta().title();
        state = fold(type).apply(state, e);
        Consumer<String> t = titles;
        if (t != null && !state.meta().title().equals(titleBefore)) {
            t.accept(state.meta().title());
        }
        if (over) {
            log.clear();
        }
        Kept<T> kept = new Kept<>(type, e, seq);
        log.addLast(kept);
        if (log.size() > KEPT) {
            log.removeFirst();
        }
        for (Iterator<PeerId> it = attached.iterator(); it.hasNext(); ) {
            PeerId p = it.next();
            try {
                kept.sendTo(conduit, p);
            } catch (ElektroException gone) {
                // Gone between its last event and this one; its disconnect is on its way. The others still hear it.
                LOG.debug("client {} went: {}", p.handle(), gone.getMessage());
                it.remove();
            }
        }
        // At rest, and as each message is said: a conversation still in its first turn is then on disk, so it is
        // listed (Ctrl+O), and a host that dies mid-turn leaves what was asked. An asset change is kept at once too:
        // the person made it, and expects it to last. So is the first change to the data, which makes a conversation
        // worth keeping though nothing is said; the data itself is in its own log.
        if (keeper != null && (!state.anyBusy() || type == Wire.HUMAN_SAID || type == Wire.ASSET_ADDED
                || type == Wire.ASSET_REMOVED || type == Wire.ASSET_NOTED || type == Wire.DATA_CHANGED)) {
            keeper.offer(state);
        }
        checkAsks();
    }

    /** Told of each ask that waits with no client attached; null for nobody. */
    private volatile Consumer<SessionState.WaitingAsk> unattended;
    /** Told whether any ask waits, each time that changes; null for nobody. */
    private volatile Consumer<Boolean> waits;
    /** The asks already told of, so each is told once. Guarded by this. */
    private final Set<String> toldAsks = new HashSet<>();
    /** Whether an ask waited, when last told. Guarded by this. */
    private boolean waitedLast;

    /**
     * Tell {@code unattended} of each ask that waits while no client is attached, once for each ask (slice 4b): as it
     * opens with nobody attached, or as the last client leaves while it waits. And tell {@code waiting} whether any ask
     * waits, now and each time that changes. Both are called under this server's lock, on the thread that made the
     * event or saw the client leave, so they must return at once (the icon's notice and tooltip).
     */
    public void onAsks(Consumer<SessionState.WaitingAsk> unattended, Consumer<Boolean> waiting) {
        synchronized (this) {
            this.unattended = unattended;
            this.waits = waiting;
            waiting.accept(waitedLast);
            checkAsks();
        }
    }

    /** Tell the watchers what changed in the asks waiting, and in whether anyone is attached. Under this lock. */
    private void checkAsks() {
        List<SessionState.WaitingAsk> waiting = state.waitingAsks();
        boolean waitsNow = !waiting.isEmpty();
        Consumer<Boolean> w = waits;
        if (w != null && waitsNow != waitedLast) {
            w.accept(waitsNow);
        }
        waitedLast = waitsNow;
        Set<String> open = new HashSet<>();
        for (SessionState.WaitingAsk a : waiting) {
            open.add(a.askId());
        }
        toldAsks.retainAll(open);
        Consumer<SessionState.WaitingAsk> u = unattended;
        if (u == null || !attached.isEmpty()) {
            return;
        }
        for (SessionState.WaitingAsk a : waiting) {
            if (toldAsks.add(a.askId())) {
                LOG.info("an ask waits with no window attached: {} {}", a.tool(), a.detail());
                u.accept(a);
            }
        }
    }

    /** Every process ends, the conversation is saved as it stands, the tools close and the clients are let go. */
    @Override
    public void close() {
        host.close();
        if (keeper != null) {
            keeper.close(state());
        }
        conduit.close();
        if (owned != null) {
            owned.shutdown();
        }
    }

    /** Each event's fold, by type: {@link SessionFold#each}, once. */
    private static final Map<MessageType<?>, BiFunction<SessionState, ?, SessionState>> FOLDS = folds();

    private static Map<MessageType<?>, BiFunction<SessionState, ?, SessionState>> folds() {
        Map<MessageType<?>, BiFunction<SessionState, ?, SessionState>> m = new IdentityHashMap<>();
        SessionFold.each(new SessionFold.Sink() {
            @Override
            public <T extends Up.Event> void on(MessageType<T> type, BiFunction<SessionState, T, SessionState> f) {
                m.put(type, f);
            }
        });
        return m;
    }

    @SuppressWarnings("unchecked") // put by folds() under the same type
    private static <T> BiFunction<SessionState, T, SessionState> fold(MessageType<T> type) {
        BiFunction<SessionState, ?, SessionState> f = FOLDS.get(type);
        return f == null ? (s, e) -> s : (BiFunction<SessionState, T, SessionState>) f;
    }

    /** An event as kept: its type, so it can be sent again without asking what it is. */
    private record Kept<T>(MessageType<T> type, T event, long seq) {

        void sendTo(Conduit conduit, PeerId peer) {
            conduit.action(type).emit(event, peer);
        }
    }
}
