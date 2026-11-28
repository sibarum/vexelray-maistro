package dev.vexelray.maistro;

import dev.vexelray.maistro.archive.Conversation;
import dev.vexelray.maistro.archive.ConversationCodec;
import dev.vexelray.maistro.chat.Transcript;
import dev.vexelray.maistro.chat.Turn;
import dev.vexelray.maistro.map.MapDelta;
import dev.vexelray.maistro.map.MapGraph;
import dev.vexelray.maistro.map.MapProtocol;
import dev.vexelray.maistro.map.Merge;
import dev.vexelray.maistro.map.Node;
import dev.vexelray.maistro.wire.Up;
import dev.vexelray.maistro.wire.Wire;
import sibarum.probe.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * The session host's events, folded into the {@link Model}: one commit per event, in the order the host made them
 * (docs/sessions.md, <i>What is folded where</i>). This is where a reply becomes a transcript turn, a map block grows
 * the map, a branch is given its neighbourhood and a merge is worked out. The host sends what happened; what it means
 * for what is shown is worked out here, from the event and what has been folded so far, so every client that folds
 * the same events shows the same thing.
 *
 * <h2>Threads</h2>
 *
 * <p>Called on the conduit's receive thread, one event at a time, in order, as each process's reader thread called
 * the conductor before the host was split off. It commits and returns; it sends nothing to the host, so the host's
 * threads never wait on it while it waits on them.
 */
final class Fold {

    private static final Log LOG = Log.of("vexelray-maistro.agent");

    /** What a strand is doing while its messages are kept back until Claude Code is signed in. */
    static final String WAITING_FOR_SIGN_IN = "waiting for sign-in";

    /** How far from a node its neighbourhood reaches: the node and what it links to directly. */
    static final int NEIGHBOURHOOD = 1;

    /** The longest stretch of a branch's last reply the main agent is told. */
    static final int NEWS_REPLY_MAX = 1500;

    private final Model model;
    private final Object lock = new Object();
    /** The number of the last event folded. Guarded by {@link #lock}. */
    private long folded;

    Fold(Model model) {
        this.model = model;
    }

    /** Put a handler for each event where it will be heard. */
    void hear(Wire.Hearing h) {
        h.on(Wire.HUMAN_SAID, this::humanSaid);
        h.on(Wire.RELEASED, this::released);
        h.on(Wire.STARTED, this::started);
        h.on(Wire.THINKING, this::thinking);
        h.on(Wire.TEXT_DELTA, this::textDelta);
        h.on(Wire.ASSISTANT_TEXT, this::assistantText);
        h.on(Wire.TOOL_STARTED, this::toolStarted);
        h.on(Wire.TOOL_ENDED, this::toolEnded);
        h.on(Wire.ASK_OPENED, this::askOpened);
        h.on(Wire.ASK_SETTLED, this::askSettled);
        h.on(Wire.NOTE, this::note);
        h.on(Wire.FAILED, this::failed);
        h.on(Wire.SIGN_IN_LOST, this::signInLost);
        h.on(Wire.TURN_ENDED, this::turnEnded);
        h.on(Wire.PROCESS_ENDED, this::processEnded);
        h.on(Wire.BRANCHED, this::branched);
        h.on(Wire.MERGED, this::merged);
        h.on(Wire.ABANDONED, this::abandoned);
        h.on(Wire.RESTARTED, this::restarted);
        h.on(Wire.RESUMED, this::resumed);
        h.on(Wire.STATUS, this::status);
    }

    /** The number of the last event folded; 0 before the first. */
    long folded() {
        synchronized (lock) {
            return folded;
        }
    }

    /** Wait until event {@code seq} has been folded, for at most {@code millis}. Whether it has. */
    boolean awaitFolded(long seq, long millis) throws InterruptedException {
        long until = System.nanoTime() + millis * 1_000_000L;
        synchronized (lock) {
            while (folded < seq) {
                long left = (until - System.nanoTime()) / 1_000_000L;
                if (left <= 0) {
                    return false;
                }
                lock.wait(left);
            }
            return true;
        }
    }

    // ------------------------------------------------------------------ committing

    private void commit(Up.Event e, UnaryOperator<Doc> change) {
        model.change(change);
        synchronized (lock) {
            folded = Math.max(folded, e.seq());
            lock.notifyAll();
        }
    }

    /** Change the event's strand; nothing if it has gone. */
    private void strand(Up.Event e, UnaryOperator<Doc.Strand> change) {
        commit(e, d -> d.withStrand(e.strand(), change));
    }

    /** Change the session, given the event's strand; nothing if the strand has gone. */
    private void update(Up.Event e, BiFunction<Doc, Doc.Strand, Doc> change) {
        commit(e, d -> d.strand(e.strand()).map(s -> change.apply(d, s)).orElse(d));
    }

    private static Optional<Turn> find(Doc.Strand s, Predicate<Turn> which) {
        return s.transcript().turns().stream().filter(which).findFirst();
    }

    // ------------------------------------------------------------------ the events

    /**
     * The human spoke. The main strand's turn counter moves on and the conversation takes its title from the first
     * thing said; the news the message carried is let go. A message kept back for sign-in wears that chip, and its
     * strand waits rather than works.
     */
    void humanSaid(Up.HumanSaid e) {
        update(e, (d, s) -> {
            List<String> chips = new ArrayList<>(e.chips());
            if (e.held()) {
                chips.add(Doc.Account.HELD);
            }
            Doc next = d.withStrand(s.id(), x -> x.withTranscript(t -> t.append(n -> Turn.human(n, e.text())
                            .withChips(chips)))
                    .withActivity(e.held() ? WAITING_FOR_SIGN_IN : "thinking", !e.held())
                    .told(e.toldNews()));
            return s.isMain() ? next.withMind(Doc.Mind::said).withMeta(m -> m.titled(e.text())) : next;
        });
    }

    /** The messages kept back went: their chips come off, and the strand works. */
    void released(Up.Released e) {
        strand(e, x -> x.withTranscript(t -> t.without(Doc.Account.HELD)).withActivity("thinking", true));
    }

    void started(Up.Started e) {
        strand(e, s -> s.withAgent(a -> a.started(e.sessionId(), e.model(), e.cwd())));
    }

    void thinking(Up.Thinking e) {
        strand(e, s -> s.busy() && "thinking".equals(s.activity()) ? s : s.withActivity("thinking", true));
    }

    /** A piece of the reply being written: grow the live reply, or start one. */
    void textDelta(Up.TextDelta e) {
        strand(e, s -> {
            Turn live = s.transcript().liveReply();
            Doc.Strand next = live == null
                    ? s.withTranscript(t -> t.append(n -> Turn.agent(n, e.text(), true)))
                    : s.withTranscript(t -> t.change(live.id(), r -> r.withText(r.text() + e.text())));
            return next.withActivity("writing", true);
        });
    }

    /**
     * A whole text block of the reply. With partial messages on, the deltas already built it, so this is the
     * authoritative copy and ends the live reply; without them, it is the reply.
     *
     * <p>This is where a map grows: the block's {@code maistro-map} statements are applied, the transcript keeps the
     * prose, and the reply wears a chip saying what it added. The main strand's grow the map; a branch's grow its own,
     * staged, and its chips say {@code staged}.
     */
    void assistantText(Up.AssistantText e) {
        MapProtocol.Parsed parsed = MapProtocol.parse(e.text());
        for (MapDelta.Problem p : parsed.delta().problems()) {
            LOG.debug("map block, line {}: {} ({})", p.line(), p.text(), p.reason());
        }
        update(e, (d, s) -> {
            MapGraph.Applied applied = s.isMain()
                    ? d.mind().graph().applyReport(parsed.delta(), d.mind().turn())
                    : s.graph().applyReport(parsed.delta(), s.spoken());
            Optional<String> before = (s.isMain() ? d.mind().graph() : s.graph()).focus();
            List<String> chips = s.isMain() ? chips(applied, before) : staged(chips(applied, before));
            Turn live = s.transcript().liveReply();
            Doc next = d.withStrand(s.id(), x -> {
                Doc.Strand told = live == null
                        ? x.withTranscript(t -> t.append(n -> Turn.agent(n, parsed.prose(), false).withChips(chips)))
                        : x.withTranscript(t -> t.change(live.id(),
                                r -> r.withText(parsed.prose()).withChips(chips).finished(false)));
                return s.isMain() || parsed.delta().isEmpty() ? told : told.withGraph(applied.graph());
            });
            return s.isMain() && !parsed.delta().isEmpty() ? next.withMind(m -> m.with(applied.graph())) : next;
        });
    }

    /** A tool call: the reply before it stops growing, and the call is a turn of its own, named by its id. */
    void toolStarted(Up.ToolStarted e) {
        strand(e, s -> {
            Turn live = s.transcript().liveReply();
            Doc.Strand settled = live == null ? s
                    : s.withTranscript(t -> t.change(live.id(), r -> r.finished(false)));
            return settled.withTranscript(t -> t.append(n -> Turn.tool(n, e.name(), e.detail(), e.toolUseId())))
                    .withActivity("running " + e.name(), true);
        });
    }

    void toolEnded(Up.ToolEnded e) {
        strand(e, s -> find(s, t -> t.toolUseId().equals(e.toolUseId()))
                .map(turn -> s.withTranscript(t -> t.change(turn.id(), r -> {
                    String text = e.preview().isEmpty() ? r.text() : r.text() + "\n→ " + e.preview();
                    return r.withText(text).finished(e.isError());
                })).withActivity("thinking", true))
                .orElse(s));
    }

    /**
     * The agent waits on the human to run a tool: its tool turn (or a new one, if the host named no call a turn here
     * shows) waits with Allow and Deny under it, and the CLI's own offers.
     */
    void askOpened(Up.AskOpened e) {
        strand(e, s -> {
            Optional<Turn> known = e.toolUseId().isEmpty() ? Optional.empty()
                    : find(s, t -> t.toolUseId().equals(e.toolUseId()));
            Doc.Strand next = known.isPresent() ? s
                    : s.withTranscript(t -> t.append(n -> Turn.tool(n, e.tool(), e.detail(), e.toolUseId())));
            long turn = known.map(Turn::id).orElseGet(() -> next.transcript().last().id());
            return next.withTranscript(t -> t.change(turn, r -> r.asking(e.askId(), e.offers())))
                    .withActivity("waiting for you: " + e.tool(), true);
        });
    }

    /** An ask was answered: its turn says how, and wears the standing permission if one was taken. */
    void askSettled(Up.AskSettled e) {
        strand(e, s -> find(s, t -> t.asking() && t.askId().equals(e.askId()))
                .map(turn -> {
                    Turn.Ask how = !e.allowed() ? Turn.Ask.DENIED
                            : e.standing().isEmpty() ? Turn.Ask.ALLOWED : Turn.Ask.ALWAYS;
                    String otherwise = e.allowed() ? "running " + e.tool() : "thinking";
                    return s.withTranscript(t -> t.change(turn.id(), r -> {
                                Turn settled = r.settled(how);
                                if (e.standing().isEmpty()) {
                                    return settled;
                                }
                                List<String> chips = new ArrayList<>(r.chips());
                                chips.add(e.standing());
                                return settled.withChips(chips);
                            }))
                            .withActivity(waitingOr(s, turn.id(), otherwise), true);
                })
                .orElse(s));
    }

    void note(Up.Note e) {
        strand(e, s -> s.withTranscript(t -> t.append(n -> Turn.note(n, e.text(), e.failed()))));
    }

    void failed(Up.Failed e) {
        update(e, (d, s) -> d.withStrand(s.id(), x -> x.withTranscript(t -> t.append(n -> Turn.note(n, e.text(), true)))
                .withActivity("not started", false)).withStatus(e.text()));
    }

    /**
     * Claude Code lost its sign-in: the account turns to signed out, which shows the sign-in card, and the message
     * that failed (the human turn with {@code later} more said after it) wears the chip saying it is kept.
     */
    void signInLost(Up.SignInLost e) {
        update(e, (d, s) -> {
            Doc next = d.withAccount(a -> a.lost(e.why()));
            return !e.kept() ? next : next.withStrand(s.id(), x -> x.withTranscript(t -> held(t, e.later())));
        });
    }

    private static Transcript held(Transcript t, int later) {
        List<Turn> humans = t.turns().stream().filter(turn -> turn.who() == Turn.Who.HUMAN).toList();
        int at = humans.size() - 1 - later;
        Turn human = at >= 0 ? humans.get(at) : null;
        if (human == null || human.chips().contains(Doc.Account.HELD)) {
            return t;
        }
        List<String> chips = new ArrayList<>(human.chips());
        chips.add(Doc.Account.HELD);
        return t.change(human.id(), r -> r.withChips(chips));
    }

    /** The end of a turn: everything still growing stops, and the totals move on. */
    void turnEnded(Up.TurnEnded e) {
        strand(e, s -> {
            Doc.Strand next = s.withTranscript(Transcript::settle)
                    .withActivity(e.waiting() ? WAITING_FOR_SIGN_IN : "idle", false)
                    .withAgent(a -> a.plus(e.costUsd(), e.turns(), e.inputTokens(), e.outputTokens()));
            Turn last = s.transcript().last();
            boolean alreadySaid = last != null && last.who() == Turn.Who.NOTE && last.text().equals(e.why());
            if (!e.success() && !alreadySaid && !e.signedOut()) {
                next = next.withTranscript(t -> t.append(n -> Turn.note(n, "The turn failed: " + e.why(), true)));
            }
            return next;
        });
    }

    void processEnded(Up.ProcessEnded e) {
        String note = e.exitCode() == 0
                ? "Claude Code's process ended. The next message starts it again and resumes the conversation."
                : "Claude Code's process ended with exit code " + e.exitCode()
                        + ". The next message starts it again and resumes the conversation.";
        strand(e, s -> s.withTranscript(t -> t.settle().append(n -> Turn.note(n, note, e.exitCode() != 0)))
                .withActivity("stopped", false));
    }

    /** A branch from a node, given the node's neighbourhood as its map and nothing of the conversation, and shown. */
    void branched(Up.Branched e) {
        commit(e, d -> {
            Optional<Node> node = d.mind().graph().node(e.nodeId());
            if (node.isEmpty()) {
                return d.withStatus("The node to branch from has gone.");
            }
            MapGraph given = d.mind().graph().neighbourhood(node.get().id(), NEIGHBOURHOOD);
            return d.withBranch(Doc.Strand.branch(e.strand(), node.get(), given))
                    .withStatus("Branch from " + node.get().shownLabel());
        });
    }

    /**
     * A branch merged into the main strand: its staged map joins the map ({@link Merge}: a branch only adds, and an
     * id it reused for something else is renamed), the main transcript gets a note saying what came in, and the main
     * agent is to be told, with its next message, what the branch last said and what it added. Then the branch goes.
     */
    void merged(Up.Merged e) {
        commit(e, d -> {
            Optional<Doc.Strand> b = d.strand(e.strand()).filter(s -> !s.isMain());
            if (b.isEmpty()) {
                return d;
            }
            Doc.Strand s = b.get();
            Merge m = Merge.of(d.mind().graph(), s.graph(), s.id(), d.mind().turn());
            String note = mergeNote(s, m);
            return d.withoutBranch(s.id())
                    .withMind(mind -> m.isEmpty() ? mind : mind.with(m.graph()))
                    .withStrand(Doc.MAIN, x -> x.withTranscript(t -> t.append(n -> Turn.note(n, note, false)))
                            .toldNext(mergeNews(s, m)))
                    .withStatus(note);
        });
    }

    void abandoned(Up.Abandoned e) {
        commit(e, d -> d.strand(e.strand())
                .map(s -> d.withoutBranch(s.id()).withStatus("Abandoned the branch from " + s.label()))
                .orElse(d));
    }

    void restarted(Up.Restarted e) {
        commit(e, Doc::restarted);
    }

    void resumed(Up.Resumed e) {
        commit(e, d -> {
            try {
                Conversation c = ConversationCodec.decode(e.conversation());
                return d.resumed(c);
            } catch (IllegalArgumentException x) {
                return d.withStatus("Could not open that conversation: " + x.getMessage());
            }
        });
    }

    void status(Up.Status e) {
        commit(e, d -> d.withStatus(e.text()));
    }

    // ------------------------------------------------------------------ what the events say, in words

    /** What {@code s}'s agent is doing once {@code answered} is: still waiting on another ask, or {@code otherwise}. */
    private static String waitingOr(Doc.Strand s, long answered, String otherwise) {
        for (Turn t : s.transcript().asking()) {
            if (t.id() != answered) {
                return "waiting for you: " + t.title();
            }
        }
        return otherwise;
    }

    /**
     * What a reply did to the map, as chips: {@code map · +3 nodes}, and {@code focus · kv-cache} when it moved the
     * focus from {@code before}.
     */
    static List<String> chips(MapGraph.Applied applied, Optional<String> before) {
        List<String> chips = new ArrayList<>();
        int nodes = applied.addedNodes().size();
        if (nodes > 0 || applied.addedEdges() > 0) {
            chips.add("map · +" + nodes + (nodes == 1 ? " node" : " nodes")
                    + (applied.addedEdges() > 0 ? ", +" + applied.addedEdges() + " links" : ""));
        }
        applied.graph().focus().filter(f -> !before.equals(Optional.of(f))).ifPresent(f -> chips.add("focus · " + f));
        return chips;
    }

    /** A branch's chips: what it added waits, staged, until it is merged. */
    private static List<String> staged(List<String> chips) {
        return chips.stream().map(c -> c.startsWith("map · ") ? "staged · " + c.substring(6) : c).toList();
    }

    /** What the main transcript says of a merge: {@code Merged the branch from X: +2 nodes, +1 links; ...}. */
    static String mergeNote(Doc.Strand branch, Merge m) {
        StringBuilder sb = new StringBuilder("Merged the branch from ").append(branch.label()).append(": ");
        if (m.isEmpty()) {
            sb.append("nothing new for the map");
        } else {
            sb.append('+').append(m.nodes()).append(m.nodes() == 1 ? " node" : " nodes")
                    .append(", +").append(m.links()).append(m.links() == 1 ? " link" : " links");
        }
        m.renamed().forEach((was, now) -> sb.append("; ").append(was).append(" came in as ").append(now));
        return sb.toString();
    }

    /**
     * What the main agent is told of a merge, ahead of its next message: which node the branch started from, what it
     * last said (cut to {@link #NEWS_REPLY_MAX}), and what it added to the map, as a {@code maistro-map} block. The
     * branch's history is not passed on; that is what a branch is for.
     */
    static String mergeNews(Doc.Strand branch, Merge m) {
        String last = "";
        for (Turn t : branch.transcript().turns()) {
            if (t.who() == Turn.Who.AGENT) {
                last = t.text();
            }
        }
        if (last.length() > NEWS_REPLY_MAX) {
            last = last.substring(0, NEWS_REPLY_MAX - 1) + "…";
        }
        StringBuilder sb = new StringBuilder("A branch of this conversation, started at the map node \"")
                .append(branch.label()).append("\" (").append(branch.from())
                .append("), ran in a session of its own and has been merged back. ");
        sb.append(last.isEmpty() ? "It said nothing." : "Its last reply:\n\n" + last);
        if (!m.isEmpty()) {
            sb.append("\n\nIt added to the map:\n\n").append(MapProtocol.render(m.added()));
        }
        if (!m.renamed().isEmpty()) {
            sb.append("\nIds it used for something else on the map were renamed: ");
            List<String> pairs = new ArrayList<>();
            m.renamed().forEach((was, now) -> pairs.add(was + " -> " + now));
            sb.append(String.join(", ", pairs)).append('.');
        }
        return sb.toString();
    }
}
