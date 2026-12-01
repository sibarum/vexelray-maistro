package dev.vexelray.maistro;

import dev.vexelray.maistro.data.Change;
import dev.vexelray.maistro.host.RemoteHost;
import dev.vexelray.maistro.session.MapState;
import dev.vexelray.maistro.session.Meta;
import dev.vexelray.maistro.session.SessionState;
import dev.vexelray.maistro.session.Strand;
import dev.vexelray.maistro.agent.AgentProcess;
import dev.vexelray.maistro.agent.AgentSession;
import dev.vexelray.maistro.agent.AuthLogin;
import dev.vexelray.maistro.agent.AuthStatus;
import dev.vexelray.maistro.agent.ClaudeCli;
import dev.vexelray.maistro.agent.Compaction;
import dev.vexelray.maistro.archive.ConversationCodec;
import dev.vexelray.maistro.chat.Turn;
import dev.vexelray.maistro.map.MapGraph;
import dev.vexelray.maistro.map.MapProtocol;
import dev.vexelray.maistro.map.Node;
import dev.vexelray.maistro.wire.Down;
import dev.vexelray.maistro.wire.Wire;
import sibarum.elektro.queue.Conduit;
import sibarum.elektro.queue.DefaultConduit;
import sibarum.elektro.queue.ElektroException;
import sibarum.elektro.queue.message.MessageType;
import sibarum.elektro.queue.message.PeerId;
import sibarum.elektro.queue.transport.PeerListener;
import dev.vexelray.maistro.host.Endpoint;
import sibarum.probe.Log;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * The window's side of a session (docs/sessions.md): attached to a session host over an elektro-Q conduit, it sends
 * the host the human's commands and folds what the host says back into the {@link Model} ({@link Fold}). The agents
 * themselves, their processes, tools and asks, are the host's; nothing here starts a process for a conversation.
 *
 * <p>What stays here is what is the window's: what a message is sent with (the node it starts from, the branches
 * merged since, a branch's opening), which strand is on screen, and Claude Code's account, which is the machine's
 * rather than a session's (<i>Signing in stays the window's</i>). The host is told whether the account holds messages
 * back whenever that changes, and as each host is attached.
 *
 * <h2>The connection (slice 3a)</h2>
 *
 * <p>The window opens before it has a host. {@link #open} asks the {@link HostOpener} for one, which answers at once
 * or later ({@link #opened}); the conduit then connects without waiting, and the window is <i>attached</i> once it
 * has. A message said meanwhile is held and goes as soon as it is. A host that ends, told to ({@link #stop}) or not,
 * leaves the conversation <i>paused</i>, and {@link #resumeHost} carries it on in a new host, which is given the
 * conversation as this window last had it. Each connection is a {@link Link}; only the newest counts, so an old one's
 * late events or its going away change nothing.
 *
 * <h2>Threads</h2>
 *
 * <p>Commands are called on the GUI thread and return at once: a command is a message put on the conduit. Events are
 * folded on the conduit's receive thread. Nothing waits on the GUI thread: finding or starting a host is the
 * opener's (a job, for a process), and a conduit's start is not waited for but finished by its own completion.
 */
final class Client implements AutoCloseable {

    private static final Log LOG = Log.of("vexelray-maistro.client");

    /** How long a request to the host ({@link #sync}) waits for its answer. */
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    /** One connection to one host. */
    private final class Link {

        final long attempt;
        final String endpoint;
        final Conduit conduit;
        final Fold fold;
        /** The host's peer, once the conduit is up and the host attached; null before. Guarded by the client. */
        PeerId host;
        /** Closed, superseded, or the host went: nothing more is sent on it, and its events fold nothing. */
        volatile boolean gone;
        /** Counted down once attached, or once it failed to be. */
        final CountDownLatch settled = new CountDownLatch(1);

        Link(long attempt, String endpoint) {
            this.attempt = attempt;
            this.endpoint = endpoint;
            this.conduit = new DefaultConduit("maistro-window", Endpoint.connecting(endpoint), Wire.registry(),
                    REQUEST_TIMEOUT);
            this.fold = new Fold(model, () -> !gone && link == this);
            fold.hear(new Wire.Hearing() {
                @Override
                public <T> void on(MessageType<T> type, Consumer<T> handler) {
                    conduit.subscribe(type, (message, context) -> handler.accept(message));
                }
            });
            conduit.addPeerListener(new PeerListener() {
                @Override
                public void onConnected(PeerId peer) {
                }

                @Override
                public void onDisconnected(PeerId peer) {
                    lost(Link.this);
                }
            });
        }

        void close() {
            gone = true;
            settled.countDown();
            conduit.close();
        }
    }

    private final Model model;
    private final HostOpener opener;
    private final String claude;
    /** The conversation to open on first: {@code --open}'s id, or empty. */
    private final String first;
    /** Whether {@link #first} is to be shown on its waiting ask ({@code --openOnAsk}): its host's notice was clicked. */
    private final boolean firstOnAsk;
    private final AtomicLong attempts = new AtomicLong();
    private final AtomicLong checks = new AtomicLong();
    private final AtomicLong signIns = new AtomicLong();
    /** The newest connection, or null before the first. */
    private volatile Link link;
    /** Messages said while no host was attached, in order, to go once one is. Guarded by this. */
    private final List<Down.Say> held = new ArrayList<>();
    /** The conversation the next host is to carry on with, as saved JSON; null for none. Guarded by this. */
    private String resumeWith;
    private volatile boolean closing;

    /**
     * A client of the hosts {@code opener} gives, folding into {@code model}. Attached to none until {@link #open}.
     *
     * @param claude the CLI the account is checked with; empty to find it
     * @param first  the conversation the window opens on ({@code --open}); empty for the newest running
     * @param onAsk  whether to show {@code first} on its waiting ask ({@code --openOnAsk})
     */
    Client(Model model, HostOpener opener, String claude, String first, boolean onAsk) {
        this.model = model;
        this.opener = opener;
        this.claude = claude;
        this.first = first == null ? "" : first.strip();
        this.firstOnAsk = onAsk && !this.first.isEmpty();
    }

    /** As {@link #Client(Model, HostOpener, String, String, boolean)}, opening on the newest running conversation. */
    Client(Model model, HostOpener opener, String claude) {
        this(model, opener, claude, "", false);
    }

    /** The conversation the window opens on: {@code --open}'s, else the newest running. Once the window is open. */
    void openFirst() {
        if (first.isEmpty()) {
            open("");
        } else {
            openConversation(first, "Opening the conversation…", firstOnAsk);
        }
    }

    /**
     * Attach to the host serving at {@code endpoint} and wait until attached: a test's, or a tool's. Resume attaches
     * to the same address again.
     *
     * @throws ElektroException if it could not attach within the request timeout
     */
    static Client connect(Model model, String endpoint, String claude) {
        Client c = new Client(model, new HostOpener.Fixed(endpoint), claude);
        c.open("");
        try {
            if (!c.awaitAttached()) {
                c.close();
                throw new ElektroException("could not attach to the session host at " + endpoint + ": "
                        + model.doc().connection().why());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            c.close();
            throw new ElektroException("interrupted attaching to " + endpoint, e);
        }
        return c;
    }

    // ------------------------------------------------------------------ the connection

    /**
     * Find this window a host and attach to it: the host of conversation {@code conversation}, started on its folder
     * if none runs it; or, empty, the newest running for this window, else one on a new conversation. Returns at once;
     * the window is <i>starting</i> until it is attached or paused.
     */
    void open(String conversation) {
        long attempt = attempts.incrementAndGet();
        model.change(d -> d.withConnection(Doc.Connection.STARTING));
        opener.open(attempt, conversation).ifPresent(endpoint -> opened(attempt, endpoint, ""));
    }

    /** Attempt {@code attempt}'s host is at {@code endpoint}, or there is none, for {@code problem}. */
    void opened(long attempt, String endpoint, String problem) {
        if (attempt != attempts.get() || closing) {
            return;
        }
        if (!problem.isEmpty()) {
            pause(problem);
            return;
        }
        Link next;
        try {
            next = new Link(attempt, endpoint);
        } catch (ElektroException e) {
            pause("The session host's address did not read: " + e.getMessage());
            return;
        }
        Link was = link;
        link = next;
        if (was != null) {
            was.close();
        }
        next.conduit.start().whenComplete((ok, failed) -> started(next, failed));
    }

    /** {@code l}'s conduit is up, or could not come up: attach, and send what waited for it. */
    private void started(Link l, Throwable failed) {
        if (l != link || l.gone) {
            l.close();
            return;
        }
        Optional<PeerId> peer = failed != null ? Optional.empty() : l.conduit.peers().stream().findFirst();
        if (peer.isEmpty()) {
            l.gone = true;
            l.settled.countDown();
            pause("Could not reach the session host at " + l.endpoint
                    + (failed != null ? ": " + failed.getMessage() : "."));
            return;
        }
        String resume;
        List<Down.Say> waiting;
        synchronized (this) {
            l.host = peer.get();
            resume = resumeWith;
            resumeWith = null;
            waiting = new ArrayList<>(held);
            held.clear();
        }
        // Resume before attaching, so the snapshot the host answers with is of the conversation carried on.
        if (resume != null) {
            emit(l, Wire.RESUME, new Down.Resume(resume));
        }
        emit(l, Wire.ATTACH, new Down.Attach(0));
        emit(l, Wire.ACCOUNT_STATE, new Down.AccountState(model.doc().account().state().holds()));
        for (Down.Say say : waiting) {
            emit(l, Wire.SAY, say);
        }
        model.change(d -> d.withConnection(Doc.Connection.ATTACHED)
                .withStatus(resume != null ? "Resumed in a new session host." : d.status()));
        LOG.info("attached to the session host at {}", l.endpoint);
        l.settled.countDown();
    }

    /** {@code l}'s host went. Unless the window let it go, or the host said it was stopping, it died: paused. */
    private void lost(Link l) {
        if (closing || l.gone || l != link) {
            return;
        }
        l.gone = true;
        l.settled.countDown();
        if (model.doc().connection().isPaused()) {
            return;
        }
        LOG.warn("the session host at {} went without being stopped", l.endpoint);
        pause("The session host ended unexpectedly. Resume carries on with this conversation in a new one.");
    }

    private void pause(String why) {
        LOG.info("paused: {}", why);
        model.change(d -> d.withConnection(Doc.Connection.paused(why)).withStatus(why));
    }

    /**
     * Stop the session host: its agents end, a turn in progress is ended as interrupted, the conversation is saved,
     * and the host goes. The conversation is then paused. Says why not when there is no host to stop.
     *
     * @return whether the host was told
     */
    boolean stop() {
        if (!down(Wire.STOP, new Down.Stop())) {
            model.say("There is no session host to stop.");
            return false;
        }
        model.say("Stopping the session host…");
        return true;
    }

    /**
     * Carry on with the paused conversation in a new host: it is given the conversation as this window last had it,
     * and each strand's next message resumes its Claude Code session. Nothing when not paused.
     *
     * @return whether a new host was asked for
     */
    boolean resumeHost() {
        Doc d = model.doc();
        if (!d.connection().isPaused()) {
            return false;
        }
        SessionState s = d.session();
        synchronized (this) {
            resumeWith = s.worthKeeping() ? ConversationCodec.encode(s.saved(System.currentTimeMillis())) : null;
        }
        model.say("Starting a session host…");
        open(s.meta().id());
        return true;
    }

    /** Whether a host is attached now. */
    private boolean attached(Link l) {
        synchronized (this) {
            return l != null && !l.gone && l.host != null;
        }
    }

    /** Send {@code message} to the attached host; false, sending nothing, when none is. */
    private <T> boolean down(MessageType<T> type, T message) {
        Link l = link;
        return attached(l) && emit(l, type, message);
    }

    private <T> boolean emit(Link l, MessageType<T> type, T message) {
        try {
            l.conduit.action(type).emit(message, l.host);
            return true;
        } catch (ElektroException e) {
            LOG.debug("not sent, the host went: {}", e.getMessage());
            return false;
        }
    }

    /** Send {@code say}, or hold it until a host is attached; paused, holding it starts one. */
    private void sayOrHold(Down.Say say) {
        Link l = link;
        boolean now;
        synchronized (this) {
            now = attached(l);
            if (!now) {
                held.add(say);
            }
        }
        if (now && emit(l, Wire.SAY, say)) {
            return;
        }
        if (now) {
            synchronized (this) {
                held.add(say);
            }
        }
        if (model.doc().connection().isPaused()) {
            resumeHost();
        }
    }

    /** Wait until attached, or until attaching failed. Blocks: for tests. */
    boolean awaitAttached() throws InterruptedException {
        long until = System.nanoTime() + REQUEST_TIMEOUT.toNanos();
        while (System.nanoTime() < until) {
            Link l = link;
            if (l != null) {
                l.settled.await(Math.max(1, until - System.nanoTime()), TimeUnit.NANOSECONDS);
                if (l == link) {
                    return attached(l);
                }
            } else {
                Thread.sleep(5);
            }
        }
        return false;
    }

    /**
     * Wait until every command sent so far has been handled by the host and everything it said in handling them has
     * been folded. Blocks: for tests, and for nothing on the GUI thread.
     *
     * @return whether it got there within the timeout
     */
    boolean sync() throws InterruptedException {
        if (!awaitAttached()) {
            return false;
        }
        Link l = link;
        long seq;
        try {
            seq = l.conduit.action(Wire.SYNC).request(new Down.Sync(), l.host, Wire.SYNCED)
                    .toCompletableFuture().get(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).seq();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            LOG.warn("the session host did not answer a sync", e);
            return false;
        }
        return l.fold.awaitFolded(seq, REQUEST_TIMEOUT.toMillis());
    }


    // ------------------------------------------------------------------ talking to the agent, on the GUI thread

    /**
     * Say {@code text} in the strand on screen.
     *
     * <p>If the human picked a node, the message starts from it ({@link #fromNode}), the transcript shows the text with
     * a {@code from · <label>} chip, and the anchor is let go. The branches merged since the strand last spoke are
     * told first, and a branch's first message also tells its agent what it is and gives it its map
     * ({@link #branchStart}). All of it is read inside the commit that lets the anchor go, so a click landing
     * meanwhile is either in this message or kept for the next. A commit's function may run more than once, and the
     * last run is the one committed, so the message it leaves is the one that matches the transcript.
     */
    void send(String text) {
        AtomicReference<Down.Say> say = new AtomicReference<>();
        model.change(d -> {
            Strand s = d.shown();
            Optional<Node> from = d.anchorNode();
            String body = from.map(n -> fromNode(d.mind().graph(), n, text)).orElse(text);
            if (!s.news().isEmpty()) {
                body = String.join("\n\n", s.news()) + "\n\n" + body;
            }
            String prompt = !s.isMain() && s.spoken() == 0 ? branchStart(s, body) : body;
            List<String> chips = new ArrayList<>();
            from.ifPresent(n -> chips.add("from · " + n.shownLabel()));
            if (!s.news().isEmpty()) {
                int n = s.news().size();
                chips.add("told · " + n + (n == 1 ? " merged branch" : " merged branches"));
            }
            say.set(new Down.Say(s.id(), text, prompt, chips, s.news().size()));
            return d.unanchored();
        });
        sayOrHold(say.get());
    }

    /** Stop the turn in progress in the strand on screen. */
    void interrupt() {
        down(Wire.INTERRUPT, new Down.Interrupt(model.doc().shown().id()));
    }

    /** The turn {@code turn} on screen, if it is waiting on the human. */
    private Optional<Turn> asking(long turn) {
        return model.doc().transcript().turns().stream().filter(t -> t.id() == turn && t.asking()).findFirst();
    }

    /** Answer the ask on turn {@code turn} of the strand on screen: allow it, or deny it. */
    void answer(long turn, boolean allow) {
        String strand = model.doc().shown().id();
        asking(turn).ifPresent(t -> down(Wire.ANSWER, new Down.Answer(strand, t.askId(), allow)));
    }

    /** Allow the ask on turn {@code turn} of the strand on screen, and take its offer {@code n} with it. */
    void answerAlways(long turn, int n) {
        String strand = model.doc().shown().id();
        asking(turn).ifPresent(t -> down(Wire.ANSWER_ALWAYS, new Down.AnswerAlways(strand, t.askId(), n)));
    }

    /** What the status line says when an asset change has no host to go to. */
    static final String NO_HOST_FOR_ASSETS = "No session host is attached: the assets can change once one is.";

    /**
     * Add {@code address} to the session's assets (docs/sessions.md, <i>Assets</i>), with no note. The host checks it
     * against its disk, and lists it or says why not.
     *
     * @return whether it was sent: false, with a word on the status line, when it is empty or no host is attached
     */
    boolean addAsset(String address) {
        if (address.isBlank()) {
            model.say("Type a folder, a file or a web address to add.");
            return false;
        }
        if (!down(Wire.ADD_ASSET, new Down.AddAsset(address.strip(), ""))) {
            model.say(NO_HOST_FOR_ASSETS);
            return false;
        }
        return true;
    }

    /** Take the asset at {@code address} out of the session's assets. Whether it was sent. */
    boolean removeAsset(String address) {
        if (!down(Wire.REMOVE_ASSET, new Down.RemoveAsset(address))) {
            model.say(NO_HOST_FOR_ASSETS);
            return false;
        }
        return true;
    }

    /** The asset at {@code address} says {@code note} now; empty for none. Whether it was sent. */
    boolean noteAsset(String address, String note) {
        if (!down(Wire.NOTE_ASSET, new Down.NoteAsset(address, note.strip()))) {
            model.say(NO_HOST_FOR_ASSETS);
            return false;
        }
        return true;
    }

    /** What the status line says when a change to the lists has no host to go to. */
    static final String NO_HOST_FOR_DATA = "No session host is attached: the lists can change once one is.";

    /**
     * Make change {@code c} to the session's data (docs/sessions.md, <i>Session data</i>), as the person. The host
     * applies it and every window shows it, or the status line says why not.
     *
     * @return whether it was sent: false, with a word on the status line, when it adds nothing or no host is attached
     */
    boolean changeData(Change c) {
        if (c.op() == Change.Op.ADD_ITEM && c.text().isBlank()) {
            model.say("Type the item to add.");
            return false;
        }
        if (c.op() == Change.Op.ADD_HEADING && c.text().isBlank()) {
            model.say("Type the new heading's name.");
            return false;
        }
        if (!down(Wire.CHANGE_DATA, new Down.ChangeData(c.op().label(), c.id(), c.heading(), c.text().strip(),
                c.done(), c.position()))) {
            model.say(NO_HOST_FOR_DATA);
            return false;
        }
        return true;
    }

    /**
     * Undo the change to the session's data made at {@code version}: the one the Undo line names. The host undoes it,
     * if it is still the latest, and every window shows it; or the status line says why not.
     */
    void undoData(long version) {
        if (!down(Wire.UNDO_DATA, new Down.UndoData(version))) {
            model.say(NO_HOST_FOR_DATA);
        }
    }

    /**
     * Keep the lists current after each turn, or stop: the conversation's switch. The switch moves when the host says
     * it did; with no host attached, the status line says so.
     */
    void keepListsCurrent(boolean on) {
        if (!down(Wire.SET_FORKING, new Down.SetForking(on))) {
            model.say(NO_HOST_FOR_DATA);
        }
    }

    /**
     * Compact the conversation from now on as {@code text} says (what {@link Compaction#said} shows). It changes when
     * the host says it did; what does not read, or has no host to go to, the status line says.
     */
    void compactAs(String text) {
        Optional<Compaction> c = Compaction.fromSaid(text, "");
        if (c.isEmpty()) {
            model.say("Compact at off, Claude Code's, or a share such as 70%, with \"of 200k\" for the window: not \""
                    + text.strip() + "\".");
            return;
        }
        Compaction at = c.get();
        if (!down(Wire.SET_COMPACTION, new Down.SetCompaction(at.auto(), at.percent(), at.window()))) {
            model.say(NO_HOST_FOR_COMPACTION);
        }
    }

    /** What the status line says when the compaction has no host to go to. */
    static final String NO_HOST_FOR_COMPACTION = "No session host is attached: the compaction can change once one is.";

    /** Bring the lists in line with the conversation now; the host says on the status line if it cannot. */
    void updateListsNow() {
        if (!down(Wire.RUN_FORK, new Down.RunFork())) {
            model.say(NO_HOST_FOR_DATA);
        }
    }

    /**
     * Start a branch from the focused node of the map; the host names it, and it is shown once it is made. Its
     * process starts with its first message.
     *
     * @return false, with a word on the status line, if no node is focused
     */
    boolean branch() {
        MapGraph graph = model.doc().mind().graph();
        Optional<Node> node = graph.focus().flatMap(graph::node);
        if (node.isEmpty()) {
            model.say("Click a node in the map first: a branch starts from one.");
            return false;
        }
        down(Wire.BRANCH, new Down.Branch(node.get().id()));
        return true;
    }

    /**
     * Merge branch {@code id} into the main strand ({@link Fold#merged} says what that does). Refused while the
     * branch's agent is mid-turn.
     *
     * @return whether the merge was asked for
     */
    boolean merge(String id) {
        Optional<Strand> b = model.doc().strand(id).filter(s -> !s.isMain());
        if (b.isEmpty()) {
            return false;
        }
        if (b.get().busy()) {
            model.say("The branch is working. Interrupt it (Escape) or wait for its reply, then merge.");
            return false;
        }
        down(Wire.MERGE, new Down.Merge(id));
        return true;
    }

    /** Close branch {@code id}: its process ends, and it goes, its staged map with it. Not the main strand. */
    boolean abandon(String id) {
        if (id.equals(Doc.MAIN)) {
            return false;
        }
        down(Wire.ABANDON, new Down.Abandon(id));
        return true;
    }

    /** Put strand {@code id} on screen. Which strand is on screen is this window's, not the session's. */
    void show(String id) {
        model.change(d -> d.showing(id));
    }

    /**
     * Start a new conversation, in a host of its own on a new session folder (docs/sessions.md, slice 3b). The
     * conversation on screen is left as it is: its host goes on, mid-turn or not, and Ctrl+O lists it as running.
     */
    void newConversation() {
        openConversation(RemoteHost.newConversationId(), "New conversation", false);
    }

    /**
     * Show conversation {@code id}: attach to its host if one runs it, else start one on its folder, which carries on
     * with the conversation saved there. The one on screen goes on in its own host. Picking the one on screen while
     * attached changes nothing.
     *
     * @return whether it switched
     */
    boolean openConversation(String id) {
        return openConversation(id, false);
    }

    /**
     * As {@link #openConversation(String)}, and with {@code onAsk} lands on the strand holding the conversation's
     * waiting ask once its snapshot is in (docs/sessions.md, slice 4b): its host's notice was clicked. On the one on
     * screen while attached, that is at once.
     *
     * @return whether it switched
     */
    boolean openConversation(String id, boolean onAsk) {
        Doc d = model.doc();
        if (id.equals(d.meta().id()) && d.connection().isAttached()) {
            if (onAsk) {
                model.change(doc -> doc.landingOnAsk().landed());
            }
            return false;
        }
        openConversation(id, "Opening the conversation…", onAsk);
        return true;
    }

    /**
     * Leave the conversation on screen and open {@code id}: the window clears to it, named but empty, says
     * {@code says}, and the host's snapshot fills it in once attached. A message held for the one left is dropped, since
     * it was said to that conversation, and the status line says so. With {@code onAsk}, its snapshot lands it on the
     * strand holding its waiting ask.
     */
    private void openConversation(String id, String says, boolean onAsk) {
        Link was;
        int dropped;
        synchronized (this) {
            was = link;
            link = null;
            dropped = held.size();
            held.clear();
            resumeWith = null;
        }
        if (was != null) {
            was.close();
        }
        SessionState empty = new SessionState(new Meta(id, "", System.currentTimeMillis()),
                List.of(Strand.MAIN_EMPTY), MapState.EMPTY);
        String status = dropped == 0 ? says
                : says + " (" + dropped + (dropped == 1 ? " message" : " messages")
                        + " said while the last was starting did not go)";
        model.change(doc -> onAsk ? doc.became(empty, status).landingOnAsk() : doc.became(empty, status));
        open(id);
    }

    // ------------------------------------------------------------------ the account, on the GUI thread

    /** Tell the host whether the account, as it stands, holds messages back. After every change made here. */
    private void tellAccount() {
        down(Wire.ACCOUNT_STATE, new Down.AccountState(model.doc().account().state().holds()));
    }

    /**
     * Start asking the CLI whether it is signed in: say so in the model, and return the request for the
     * {@link CheckAccount} job, which runs {@code claude auth status} on the job lane, since it blocks for as long as
     * the CLI takes. Its answer comes back to {@link #accountChecked}.
     */
    Work.AccountCheck checkAccount() {
        // Two checks may overlap (startup, and Check again pressed at once); only the last one started may answer.
        long n = checks.incrementAndGet();
        model.change(d -> d.withAccount(Doc.Account::checking));
        tellAccount();
        return new Work.AccountCheck(n, claude);
    }

    /** What the CLI {@code claude} (empty: find it) says about its account. Blocks on a process: the job lane's. */
    static Doc.Account account(String claude) {
        ClaudeCli.Result found = ClaudeCli.locate(claude);
        if (!found.isFound()) {
            return new Doc.Account(Doc.Account.State.NO_CLI, "", "", found.reason());
        }
        Path exe = found.location().orElseThrow().executable();
        AuthStatus s = AuthStatus.check(exe, AgentSession.Options.of(exe).childEnvironment(System.getenv()),
                AgentProcess.SYSTEM);
        Doc.Account.State state = !s.known() ? Doc.Account.State.UNKNOWN
                : s.signedIn() ? Doc.Account.State.SIGNED_IN : Doc.Account.State.SIGNED_OUT;
        return new Doc.Account(state, s.signedIn() ? s.method() : "", exe.toString(), s.detail());
    }

    /**
     * The CLI answered check {@code n}: show the account, and tell the host, which lets the messages kept back go once
     * nothing more is to be waited for (signed in, no CLI to wait on, or a CLI that did not say). An answer to a check
     * that a later one overtook says nothing.
     */
    void accountChecked(long n, Doc.Account account) {
        if (checks.get() != n) {
            return;
        }
        model.change(d -> d.withAccount(a -> account));
        tellAccount();
    }

    /**
     * Start signing in, in the browser, with {@code method}: say so in the model, and return the request for the
     * {@link SignInWithBrowser} source. A check still out says nothing once this starts, so its answer cannot put the
     * card back to signed out under the sign-in. Its link comes back to {@link #signInLink}, its end to
     * {@link #signInEnded}.
     */
    Work.SignIn signIn(AuthLogin.Method method) {
        checks.incrementAndGet();
        long n = signIns.incrementAndGet();
        model.change(d -> d.withAccount(Doc.Account::signingIn));
        tellAccount();
        return new Work.SignIn(n, claude, method);
    }

    /**
     * Cancel the sign-in in progress: signed out again at once, and whatever the run says when it ends says nothing.
     * False when no sign-in is in progress, so there is nothing to stop.
     */
    boolean cancelSignIn() {
        if (model.doc().account().state() != Doc.Account.State.SIGNING_IN) {
            return false;
        }
        signIns.incrementAndGet();
        model.change(d -> d.withAccount(a -> a.lost("")));
        tellAccount();
        return true;
    }

    /** Sign-in {@code n}'s page is at {@code url}. Said of a sign-in cancelled or overtaken, it says nothing. */
    void signInLink(long n, String url) {
        if (signIns.get() != n || model.doc().account().state() != Doc.Account.State.SIGNING_IN) {
            return;
        }
        model.change(d -> d.withAccount(a -> a.withLink(url)));
    }

    /**
     * Sign-in {@code n} ended. Signed in, true: the account is to be checked again ({@link #checkAccount}), which is
     * what says so and lets the kept messages go. Otherwise signed out, with the CLI's reason on the card. Said of a
     * sign-in cancelled or overtaken, it says nothing.
     */
    boolean signInEnded(long n, boolean stopped, boolean signedIn, String problem) {
        if (signIns.get() != n || model.doc().account().state() != Doc.Account.State.SIGNING_IN) {
            return false;
        }
        if (signedIn) {
            return true;
        }
        model.change(d -> d.withAccount(a -> a.lost(stopped ? "" : problem)));
        tellAccount();
        return false;
    }

    @Override
    public void close() {
        closing = true;
        Link l = link;
        if (l != null) {
            l.close();
        }
    }

    // ------------------------------------------------------------------ what a message is sent with

    /**
     * What the agent is told when a message starts from {@code node}: which node, its neighbourhood as a
     * {@code maistro-map} block, and then the message. The whole conversation is still the agent's; this says where
     * to look.
     */
    static String fromNode(MapGraph graph, Node node, String text) {
        return "This message starts from the map node \"" + node.shownLabel() + "\" (" + node.id() + "). "
                + "Answer from that part of the map. Its neighbourhood:\n\n"
                + MapProtocol.render(graph.neighbourhood(node.id(), Fold.NEIGHBOURHOOD))
                + "\n" + text;
    }

    /**
     * What a branch's agent is told before its first message: what a branch is, the map it was given, and that what
     * it adds is kept apart until the human merges it. It is told nothing of the conversation that grew the map.
     */
    static String branchStart(Strand branch, String text) {
        return "You are a branch of a larger conversation, started at the map node \"" + branch.label() + "\" ("
                + branch.from() + "). You see only this part of its map, not the conversation that grew it:\n\n"
                + MapProtocol.render(branch.graph())
                + "\nWork within it. Add to the map with maistro-map blocks as usual: what you add is kept apart "
                + "until the human merges this branch back.\n\n" + text;
    }
}
