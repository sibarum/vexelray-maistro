package dev.vexelray.maistro;

import dev.vexelray.maistro.archive.Summary;
import dev.vexelray.maistro.chat.Transcript;
import dev.vexelray.maistro.map.Node;
import dev.vexelray.maistro.session.AgentInfo;
import dev.vexelray.maistro.session.MapState;
import dev.vexelray.maistro.session.Meta;
import dev.vexelray.maistro.session.SessionFold;
import dev.vexelray.maistro.session.SessionState;
import dev.vexelray.maistro.session.Strand;

import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;

/**
 * Everything this window knows, in one immutable value: the session it shows ({@link SessionState}: the conversation,
 * what each agent is doing, the map), and what is the window's own: which strand is on screen, the node the next
 * message starts from, which panes are on show, the list of saved conversations, Claude Code's account, and the last
 * thing the status line was told.
 *
 * <h2>Why a record, and why one</h2>
 *
 * <p>A snapshot rather than a set of fields somebody mutates. The host's events are folded into it on the conduit's
 * thread, handlers write it from workers, and the window, the status line and the remembered session read it, and a
 * record handed over by a single reference swap is the whole synchronisation story: there is no instant at which a
 * reader sees half an edit. Add fields here rather than adding state elsewhere: to {@link SessionState} if the host
 * and every window should agree on it, here if it is this window's alone.
 *
 * <h2>Strands</h2>
 *
 * <p>A conversation is one or more {@link Strand}s: the main one, first, and a branch for each line of thought started
 * from a node of the map. {@link #transcript()}, {@link #activity()}, {@link #busy()} and {@link #agent()} answer for
 * the strand on screen, which is what the window and a command acting on "this conversation" want; anything acting on
 * one strand in particular names it.
 *
 * @param session the session as this window has folded it
 * @param showing which strand is on screen, by id
 * @param panes   which panes are on show
 * @param anchor  the node the human clicked, which the next message starts from; empty when there is none. Kept apart
 *                from the map's focus because the agent moves the focus too, and a message should be scoped to a node
 *                only when the human picked it. One whose node has gone is let go.
 * @param status  the last thing the status line was told
 * @param library the list of saved conversations, when it is open
 * @param account    whether Claude Code is signed in
 * @param connection whether this window is attached to a session host
 * @param landOnAsk  whether the session coming in is to be shown on its first waiting ask ({@link #landed})
 */
record Doc(SessionState session, String showing, Panes panes, String anchor, String status, Library library,
           Account account, Connection connection, boolean landOnAsk) {

    /** The main strand's id. */
    static final String MAIN = SessionState.MAIN;

    Doc {
        anchor = session.map().graph().contains(anchor) ? anchor : "";
    }

    static Doc initial() {
        return new Doc(SessionState.startingAt(System.currentTimeMillis()), MAIN, Panes.ALL, "", "",
                Library.CLOSED, Account.CHECKING, Connection.STARTING, false);
    }

    // ---- the session -------------------------------------------------------------------------------------------

    List<Strand> strands() {
        return session.strands();
    }

    Meta meta() {
        return session.meta();
    }

    /** The main map. */
    MapState mind() {
        return session.map();
    }

    Strand main() {
        return session.main();
    }

    /** The strand with {@code id}, if it is still there. */
    Optional<Strand> strand(String id) {
        return session.strand(id);
    }

    /** The strand on screen; the main one if {@link #showing} names one that has gone. */
    Strand shown() {
        return strand(showing).orElse(main());
    }

    /** The shown strand's transcript. */
    Transcript transcript() {
        return shown().transcript();
    }

    /** What the shown strand's agent is doing. */
    String activity() {
        return shown().activity();
    }

    /** The shown strand's agent has a turn in progress. */
    boolean busy() {
        return shown().busy();
    }

    /** What the shown strand's agent said about itself. */
    AgentInfo agent() {
        return shown().agent();
    }

    /** Some strand's agent has a turn in progress. */
    boolean anyBusy() {
        return session.anyBusy();
    }

    /** Every strand's running totals, added up. */
    AgentInfo totals() {
        return session.totals();
    }

    /** The node the next message starts from, if the human picked one. */
    Optional<Node> anchorNode() {
        return anchor.isEmpty() ? Optional.empty() : session.map().graph().node(anchor);
    }

    // ---- changes -----------------------------------------------------------------------------------------------

    /** The session changed; the window's own state stays, a strand on screen that has gone giving way to main. */
    Doc withSession(UnaryOperator<SessionState> change) {
        SessionState next = change.apply(session);
        return new Doc(next, next.strand(showing).isPresent() ? showing : MAIN, panes, anchor, status, library,
                account, connection, landOnAsk);
    }

    /**
     * The session became another conversation altogether ({@code next}): main on screen, nothing picked, the list
     * closed, and {@code says} on the status line; the panes and the account as they are.
     */
    Doc became(SessionState next, String says) {
        return new Doc(next, MAIN, panes, "", says, Library.CLOSED, account, connection, false);
    }

    /** Change strand {@code id}; unchanged if it has gone (an event from a branch abandoned meanwhile). */
    Doc withStrand(String id, UnaryOperator<Strand> change) {
        return withSession(s -> s.withStrand(id, change));
    }

    Doc withMeta(UnaryOperator<Meta> change) {
        return withSession(s -> s.withMeta(change));
    }

    Doc withMind(UnaryOperator<MapState> change) {
        return withSession(s -> s.withMap(change));
    }

    /** Put strand {@code id} on screen; unchanged if there is no such strand. */
    Doc showing(String id) {
        return strand(id).isPresent() ? new Doc(session, id, panes, anchor, status, library, account, connection, landOnAsk) : this;
    }

    /** The human picked a node of the map: focus it, and start the next message from it. Unchanged if it is not there. */
    Doc picked(String id) {
        return session.map().graph().contains(id)
                ? new Doc(session.withMap(m -> m.focused(id)), showing, panes, id, status, library, account, connection,
                        landOnAsk)
                : this;
    }

    /** The next message starts from nowhere in particular. */
    Doc unanchored() {
        return new Doc(session, showing, panes, "", status, library, account, connection, landOnAsk);
    }

    Doc withAccount(UnaryOperator<Account> change) {
        return new Doc(session, showing, panes, anchor, status, library, change.apply(account), connection, landOnAsk);
    }

    Doc withLibrary(UnaryOperator<Library> change) {
        return new Doc(session, showing, panes, anchor, status, change.apply(library), account, connection, landOnAsk);
    }

    Doc withPanes(Panes value) {
        return new Doc(session, showing, value, anchor, status, library, account, connection, landOnAsk);
    }

    Doc withStatus(String value) {
        return new Doc(session, showing, panes, anchor, value, library, account, connection, landOnAsk);
    }

    /**
     * Opened for an ask (slice 4b: a host's notice was clicked): once the host's session is in ({@link #landed}), the
     * strand holding the first ask waiting is put on screen, so Allow and Deny are there.
     */
    Doc landingOnAsk() {
        return new Doc(session, showing, panes, anchor, status, library, account, connection, true);
    }

    /**
     * Land, if landing on an ask: show the strand of the first ask waiting (a branch's, if that is where it is), and
     * stop landing. One answered meanwhile leaves the strand on screen as it was.
     */
    Doc landed() {
        if (!landOnAsk) {
            return this;
        }
        String target = session.waitingAsks().stream().map(SessionState.WaitingAsk::strand).findFirst()
                .filter(s -> strand(s).isPresent()).orElse(showing);
        return new Doc(session, target, panes, anchor, status, library, account, connection, false);
    }

    Doc withConnection(Connection value) {
        return new Doc(session, showing, panes, anchor, status, library, account, value, landOnAsk);
    }

    /** Which of the three panes are on show. Each toggles on its own; the map takes whatever room is left. */
    record Panes(boolean conversation, boolean map, boolean context) {

        static final Panes ALL = new Panes(true, true, true);

        Panes toggle(Pane pane) {
            return pane.toggle(this);
        }

        boolean shows(Pane pane) {
            return pane.shown(this);
        }
    }

    /** A pane, with how to read and flip it on a {@link Panes}: a method on the constant rather than a switch. */
    enum Pane {
        CONVERSATION {
            @Override
            Panes toggle(Panes p) {
                return new Panes(!p.conversation(), p.map(), p.context());
            }

            @Override
            boolean shown(Panes p) {
                return p.conversation();
            }
        },
        MAP {
            @Override
            Panes toggle(Panes p) {
                return new Panes(p.conversation(), !p.map(), p.context());
            }

            @Override
            boolean shown(Panes p) {
                return p.map();
            }
        },
        CONTEXT {
            @Override
            Panes toggle(Panes p) {
                return new Panes(p.conversation(), p.map(), !p.context());
            }

            @Override
            boolean shown(Panes p) {
                return p.context();
            }
        };

        abstract Panes toggle(Panes p);

        abstract boolean shown(Panes p);
    }


    /**
     * The list of saved conversations (Ctrl+O), shown in place of the transcript while it is open. Its rows are read
     * from disk when it opens, so it is open and {@code loading} until they land.
     */
    record Library(boolean open, boolean loading, List<Summary> rows) {

        static final Library CLOSED = new Library(false, false, List.of());
        static final Library OPENING = new Library(true, true, List.of());

        Library {
            rows = List.copyOf(rows);
        }

        /** The rows landed; ignored if the list was closed meanwhile. */
        Library loaded(List<Summary> value) {
            return open ? new Library(true, false, value) : this;
        }
    }

    /**
     * Whether Claude Code is signed in, as far as Maistro knows: asked of the CLI at startup and on Check again
     * ({@code claude auth status}), and the same for every strand, since every strand runs the same CLI.
     *
     * @param state  what is known
     * @param method how it is signed in, as the CLI says it ({@code claude.ai}, ...); empty when it did not say
     * @param cli    the CLI that was asked; empty until one was found
     * @param detail why nothing is known, why there is no CLI, or why it is signed out when the CLI said why (a
     *               sign-in that failed, one that lapsed mid-session); empty otherwise
     * @param link   while signing in, the sign-in page's address once the CLI has printed it; empty otherwise
     */
    record Account(State state, String method, String cli, String detail, String link) {

        static final Account CHECKING = new Account(State.CHECKING, "", "", "");

        Account(State state, String method, String cli, String detail) {
            this(state, method, cli, detail, "");
        }

        /** The chip on a message kept back until Claude Code is signed in. */
        static final String HELD = SessionFold.HELD;

        /**
         * What is known, with what follows from it on the constant rather than in a switch: what the status line
         * says, whether a message is kept back, and whether the conversation shows the sign-in card.
         */
        enum State {
            CHECKING("checking sign-in", true, false),
            SIGNED_IN("signed in", false, false),
            SIGNED_OUT("signed out", true, true),
            /** {@code claude auth login} is running, waiting on the person in the browser. */
            SIGNING_IN("signing in", true, true),
            /** No CLI was found; a message goes on to say so, as it did before there was a check. */
            NO_CLI("Claude Code not found", false, true),
            /** The CLI did not say (too old, too slow, or it could not be run); nothing is kept back. */
            UNKNOWN("sign-in unknown", false, false);

            private final String says;
            private final boolean holds;
            private final boolean card;

            State(String says, boolean holds, boolean card) {
                this.says = says;
                this.holds = holds;
                this.card = card;
            }

            /** A message sent now is kept back, to go when the account is signed in. */
            boolean holds() {
                return holds;
            }

            /** The conversation shows the card saying what is wrong and what to do. */
            boolean card() {
                return card;
            }
        }

        /** What the status line says: {@code signed in · claude.ai}, {@code signed out}, ... */
        String says() {
            return state == State.SIGNED_IN && !method.isEmpty() ? state.says + " · " + method : state.says;
        }

        /** Checking again, with the CLI last asked kept for the card. */
        Account checking() {
            return new Account(State.CHECKING, "", cli, "");
        }

        /**
         * Signed out, the CLI saying why ({@code detail}, empty when it did not): mid-session, or a sign-in that
         * failed or was cancelled. The CLI last asked is kept for the card.
         */
        Account lost(String detail) {
            return new Account(State.SIGNED_OUT, "", cli, detail);
        }

        /** Signing in, in the browser, with the CLI last asked; the page's address is not known yet. */
        Account signingIn() {
            return new Account(State.SIGNING_IN, "", cli, "");
        }

        /** The sign-in page is at {@code url}. */
        Account withLink(String url) {
            return new Account(state, method, cli, detail, url);
        }
    }


    /**
     * Whether this window is attached to a session host (docs/sessions.md, <i>Paused and Resume</i>), and if it is
     * paused, why. The status line says it; while paused, Resume takes Send's place.
     *
     * @param state what is known
     * @param why   why it is paused (stopped, the host went, none could start); empty otherwise
     */
    record Connection(State state, String why) {

        static final Connection STARTING = new Connection(State.STARTING, "");
        static final Connection ATTACHED = new Connection(State.ATTACHED, "");

        /** Paused, for {@code why}. */
        static Connection paused(String why) {
            return new Connection(State.PAUSED, why);
        }

        boolean isPaused() {
            return state == State.PAUSED;
        }

        boolean isAttached() {
            return state == State.ATTACHED;
        }

        /** What the status line says. */
        String says() {
            return state.says;
        }

        /** With what follows from it on the constant: what the status line says. */
        enum State {
            /** A host is being found or started, or attached to. Messages said meanwhile wait. */
            STARTING("host: starting"),
            /** A host is running and this window hears it. */
            ATTACHED("host: running"),
            /** No host: it was stopped, it went, or none could start. Resume starts one on the conversation. */
            PAUSED("host: paused");

            private final String says;

            State(String says) {
                this.says = says;
            }
        }
    }
}
