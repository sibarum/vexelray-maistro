package dev.vexelray.maistro;

import dev.vexelray.maistro.session.Strand;
import dev.vexelray.maistro.agent.AgentProcess;
import dev.vexelray.maistro.agent.AgentSession;
import dev.vexelray.maistro.agent.AuthLogin;
import dev.vexelray.maistro.agent.AuthStatus;
import dev.vexelray.maistro.agent.ClaudeCli;
import dev.vexelray.maistro.archive.Conversation;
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
 * back whenever that changes.
 *
 * <h2>Threads</h2>
 *
 * <p>Commands are called on the GUI thread and return at once: a command is a message put on the conduit. Events are
 * folded on the conduit's receive thread. Nothing is sent to the host from that thread, so the two sides never wait on
 * each other in a circle.
 */
final class Client implements AutoCloseable {

    private static final Log LOG = Log.of("vexelray-maistro.client");

    /** How long a request to the host ({@link #sync}) waits for its answer. */
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    private final Model model;
    private final Conduit conduit;
    private final PeerId host;
    private final Fold fold;
    private final String claude;
    private final AtomicLong checks = new AtomicLong();
    private final AtomicLong signIns = new AtomicLong();
    private volatile boolean closing;

    private Client(Model model, Conduit conduit, PeerId host, Fold fold, String claude) {
        this.model = model;
        this.conduit = conduit;
        this.host = host;
        this.fold = fold;
        this.claude = claude;
    }

    /**
     * Attach to the host serving at {@code endpoint}, folding everything it has said so far and everything it says
     * from now on into {@code model}.
     *
     * @param claude the CLI the account is checked with; empty to find it
     */
    static Client connect(Model model, String endpoint, String claude) {
        Conduit conduit = new DefaultConduit("maistro-window", Endpoint.connecting(endpoint), Wire.registry(),
                REQUEST_TIMEOUT);
        Fold fold = new Fold(model);
        fold.hear(new Wire.Hearing() {
            @Override
            public <T> void on(MessageType<T> type, Consumer<T> handler) {
                conduit.subscribe(type, (message, context) -> handler.accept(message));
            }
        });
        try {
            conduit.start().toCompletableFuture().get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            conduit.close();
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new ElektroException("could not reach the session host at " + endpoint + ": " + cause.getMessage(),
                    cause);
        }
        PeerId host = conduit.peers().stream().findFirst()
                .orElseThrow(() -> new ElektroException("connected to " + endpoint + " but no host is there"));
        Client client = new Client(model, conduit, host, fold, claude);
        conduit.addPeerListener(new PeerListener() {
            @Override
            public void onConnected(PeerId peer) {
            }

            @Override
            public void onDisconnected(PeerId peer) {
                client.lost(peer);
            }
        });
        client.down(Wire.ATTACH, new Down.Attach(0));
        LOG.info("attached to the session host at {}", endpoint);
        return client;
    }

    private <T> void down(MessageType<T> type, T message) {
        conduit.action(type).emit(message, host);
    }

    /**
     * Wait until every command sent so far has been handled by the host and everything it said in handling them has
     * been folded. Blocks: for tests, and for nothing on the GUI thread.
     *
     * @return whether it got there within the timeout
     */
    boolean sync() throws InterruptedException {
        long seq;
        try {
            seq = conduit.action(Wire.SYNC).request(new Down.Sync(), host, Wire.SYNCED)
                    .toCompletableFuture().get(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).seq();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            LOG.warn("the session host did not answer a sync", e);
            return false;
        }
        return fold.awaitFolded(seq, REQUEST_TIMEOUT.toMillis());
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
        down(Wire.SAY, say.get());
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
     * Start a new conversation. Refused, with a word on the status line, while any strand's turn is running: nothing
     * the agent is doing is cut off without the human saying so (Escape). The conversation that ends was saved when
     * its last turn did ({@code Archive}).
     *
     * @return whether it was asked for
     */
    boolean restart() {
        if (refusedMidTurn()) {
            return false;
        }
        down(Wire.RESTART, new Down.Restart());
        return true;
    }

    /**
     * Carry on with saved conversation {@code c}: as {@link #restart}, but the session becomes {@code c}, and each
     * strand's next message resumes its Claude Code session.
     *
     * @return whether it was asked for; not while a turn is running
     */
    boolean resume(Conversation c) {
        if (refusedMidTurn()) {
            return false;
        }
        down(Wire.RESUME, new Down.Resume(ConversationCodec.encode(c)));
        return true;
    }

    private boolean refusedMidTurn() {
        if (model.doc().anyBusy()) {
            model.say("The agent is working. Interrupt it (Escape) or wait for the reply, then switch.");
            return true;
        }
        return false;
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

    /**
     * The host went: it ended, or stopped reading. Said on the status line; the paused state, with Resume, is slice
     * 3's. Not when this client is the one closing.
     */
    private void lost(PeerId peer) {
        if (closing || !peer.equals(host)) {
            return;
        }
        LOG.warn("the session host went away");
        model.say("The session host has ended. Restart Maistro to start a new one.");
    }

    @Override
    public void close() {
        closing = true;
        conduit.close();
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
