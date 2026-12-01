package dev.vexelray.maistro.session;

import dev.vexelray.maistro.agent.Compaction;
import dev.vexelray.maistro.author.Author;
import dev.vexelray.maistro.assets.Asset;
import dev.vexelray.maistro.data.Change;
import dev.vexelray.maistro.data.SessionData;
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
import sibarum.elektro.queue.message.MessageType;
import sibarum.probe.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * The session host's events, folded into a {@link SessionState}: where a reply becomes a transcript turn, a map block
 * grows the map, a branch is given its neighbourhood and a merge is worked out. Pure: the state before and the event
 * give the state after, so the host (which keeps the state it saves and sends) and every window (which shows it) fold
 * the same events into the same state (docs/sessions.md, <i>What is folded where</i>).
 *
 * <p>{@link #each} lists every event with its fold, once, for both sides.
 */
public final class SessionFold {

    private static final Log LOG = Log.of("vexelray-maistro.agent");

    /** The chip on a message kept back until Claude Code is signed in. */
    public static final String HELD = "held · sends once Claude Code is signed in";

    /** What a strand is doing while its messages are kept back until Claude Code is signed in. */
    public static final String WAITING_FOR_SIGN_IN = "waiting for sign-in";
    /** What a strand is doing while Claude Code compacts its conversation, until the turn goes on or ends. */
    public static final String COMPACTING = "compacting the conversation";

    /** How far from a node its neighbourhood reaches: the node and what it links to directly. */
    public static final int NEIGHBOURHOOD = 1;

    /** The longest stretch of a branch's last reply the main agent is told. */
    public static final int NEWS_REPLY_MAX = 1500;

    private SessionFold() {
    }

    /** Where each event's fold is put: the host's table, or a window's subscription. */
    public interface Sink {

        <T extends Up.Event> void on(MessageType<T> type, BiFunction<SessionState, T, SessionState> fold);
    }

    /** Every event the host sends, each with its fold. */
    public static void each(Sink s) {
        s.on(Wire.HUMAN_SAID, SessionFold::humanSaid);
        s.on(Wire.RELEASED, SessionFold::released);
        s.on(Wire.STARTED, SessionFold::started);
        s.on(Wire.THINKING, SessionFold::thinking);
        s.on(Wire.TEXT_DELTA, SessionFold::textDelta);
        s.on(Wire.ASSISTANT_TEXT, SessionFold::assistantText);
        s.on(Wire.TOOL_STARTED, SessionFold::toolStarted);
        s.on(Wire.TOOL_ENDED, SessionFold::toolEnded);
        s.on(Wire.ASK_OPENED, SessionFold::askOpened);
        s.on(Wire.ASK_SETTLED, SessionFold::askSettled);
        s.on(Wire.NOTE, SessionFold::note);
        s.on(Wire.FAILED, SessionFold::failed);
        s.on(Wire.SIGN_IN_LOST, SessionFold::signInLost);
        s.on(Wire.TURN_ENDED, SessionFold::turnEnded);
        s.on(Wire.PROCESS_ENDED, SessionFold::processEnded);
        s.on(Wire.BRANCHED, SessionFold::branched);
        s.on(Wire.MERGED, SessionFold::merged);
        s.on(Wire.ABANDONED, SessionFold::abandoned);
        s.on(Wire.RESUMED, SessionFold::resumed);
        s.on(Wire.STATUS, (st, e) -> st);
        s.on(Wire.SNAPSHOT, SessionFold::snapshot);
        s.on(Wire.STOPPING, SessionFold::stopping);
        s.on(Wire.ASSET_ADDED, (st, e) -> st.withAssets(a -> a.with(new Asset(Asset.Kind.named(e.kind()),
                e.address(), e.note(), Author.named(e.by()), e.added()))));
        s.on(Wire.ASSET_REMOVED, (st, e) -> st.withAssets(a -> a.without(e.address())));
        s.on(Wire.ASSET_NOTED, (st, e) -> st.withAssets(a -> a.noted(e.address(), e.note())));
        s.on(Wire.DATA_CHANGED, SessionFold::dataChanged);
        s.on(Wire.FORK_STATE, (st, e) -> st.withFork(f -> new Forking(e.state(), e.detail(), e.runs(), e.cost(),
                f.on(), e.behind())));
        s.on(Wire.FORK_SWITCHED, (st, e) -> st.withFork(f -> f.switched(e.on())));
        s.on(Wire.COMPACTING, (st, e) -> strand(st, e, x -> x.withActivity(COMPACTING, true)));
        s.on(Wire.COMPACTION_SET, (st, e) -> st.withCompaction(
                new Compaction(e.auto(), e.percent(), e.window(), e.keep())));
    }

    // ------------------------------------------------------------------ helpers

    /** Change the event's strand; nothing if it has gone. */
    private static SessionState strand(SessionState st, Up.Event e, UnaryOperator<Strand> change) {
        return st.withStrand(e.strand(), change);
    }

    /** Change the session, given the event's strand; nothing if the strand has gone. */
    private static SessionState update(SessionState st, Up.Event e, BiFunction<SessionState, Strand, SessionState> f) {
        return st.strand(e.strand()).map(s -> f.apply(st, s)).orElse(st);
    }

    private static Optional<Turn> find(Strand s, Predicate<Turn> which) {
        return s.transcript().turns().stream().filter(which).findFirst();
    }

    // ------------------------------------------------------------------ the events

    /**
     * The human spoke. The main strand's turn counter moves on and the conversation takes its title from the first
     * thing said; the news the message carried is let go. A message kept back for sign-in wears that chip, and its
     * strand waits rather than works.
     */
    public static SessionState humanSaid(SessionState st, Up.HumanSaid e) {
        return update(st, e, (d, s) -> {
            List<String> chips = new ArrayList<>(e.chips());
            if (e.held()) {
                chips.add(HELD);
            }
            SessionState next = d.withStrand(s.id(), x -> x.withTranscript(t -> t.append(n -> Turn.human(n, e.text())
                            .withChips(chips)))
                    .withActivity(e.held() ? WAITING_FOR_SIGN_IN : "thinking", !e.held())
                    .told(e.toldNews()));
            return s.isMain() ? next.withMap(MapState::said).withMeta(m -> m.titled(e.text())) : next;
        });
    }

    /** The messages kept back went: their chips come off, and the strand works. */
    public static SessionState released(SessionState st, Up.Released e) {
        return strand(st, e, x -> x.withTranscript(t -> t.without(HELD)).withActivity("thinking", true));
    }

    public static SessionState started(SessionState st, Up.Started e) {
        return strand(st, e, s -> s.withAgent(a -> a.started(e.sessionId(), e.model(), e.cwd())));
    }

    public static SessionState thinking(SessionState st, Up.Thinking e) {
        return strand(st, e, s -> s.busy() && "thinking".equals(s.activity()) ? s : s.withActivity("thinking", true));
    }

    /** A piece of the reply being written: grow the live reply, or start one. */
    public static SessionState textDelta(SessionState st, Up.TextDelta e) {
        return strand(st, e, s -> {
            Turn live = s.transcript().liveReply();
            Strand next = live == null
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
    public static SessionState assistantText(SessionState st, Up.AssistantText e) {
        MapProtocol.Parsed parsed = MapProtocol.parse(e.text());
        for (MapDelta.Problem p : parsed.delta().problems()) {
            LOG.debug("map block, line {}: {} ({})", p.line(), p.text(), p.reason());
        }
        return update(st, e, (d, s) -> {
            MapGraph.Applied applied = s.isMain()
                    ? d.map().graph().applyReport(parsed.delta(), d.map().turn())
                    : s.graph().applyReport(parsed.delta(), s.spoken());
            Optional<String> before = (s.isMain() ? d.map().graph() : s.graph()).focus();
            List<String> chips = s.isMain() ? chips(applied, before) : staged(chips(applied, before));
            Turn live = s.transcript().liveReply();
            SessionState next = d.withStrand(s.id(), x -> {
                Strand told = live == null
                        ? x.withTranscript(t -> t.append(n -> Turn.agent(n, parsed.prose(), false).withChips(chips)))
                        : x.withTranscript(t -> t.change(live.id(),
                                r -> r.withText(parsed.prose()).withChips(chips).finished(false)));
                return s.isMain() || parsed.delta().isEmpty() ? told : told.withGraph(applied.graph());
            });
            return s.isMain() && !parsed.delta().isEmpty() ? next.withMap(m -> m.with(applied.graph())) : next;
        });
    }

    /** A tool call: the reply before it stops growing, and the call is a turn of its own, named by its id. */
    public static SessionState toolStarted(SessionState st, Up.ToolStarted e) {
        return strand(st, e, s -> {
            Turn live = s.transcript().liveReply();
            Strand settled = live == null ? s
                    : s.withTranscript(t -> t.change(live.id(), r -> r.finished(false)));
            return settled.withTranscript(t -> t.append(n -> Turn.tool(n, e.name(), e.detail(), e.toolUseId())))
                    .withActivity("running " + e.name(), true);
        });
    }

    public static SessionState toolEnded(SessionState st, Up.ToolEnded e) {
        return strand(st, e, s -> find(s, t -> t.toolUseId().equals(e.toolUseId()))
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
    public static SessionState askOpened(SessionState st, Up.AskOpened e) {
        return strand(st, e, s -> {
            Optional<Turn> known = e.toolUseId().isEmpty() ? Optional.empty()
                    : find(s, t -> t.toolUseId().equals(e.toolUseId()));
            Strand next = known.isPresent() ? s
                    : s.withTranscript(t -> t.append(n -> Turn.tool(n, e.tool(), e.detail(), e.toolUseId())));
            long turn = known.map(Turn::id).orElseGet(() -> next.transcript().last().id());
            return next.withTranscript(t -> t.change(turn, r -> r.asking(e.askId(), e.offers())))
                    .withActivity("waiting for you: " + e.tool(), true);
        });
    }

    /** An ask was answered: its turn says how, and wears the standing permission if one was taken. */
    public static SessionState askSettled(SessionState st, Up.AskSettled e) {
        return strand(st, e, s -> find(s, t -> t.asking() && t.askId().equals(e.askId()))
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

    public static SessionState note(SessionState st, Up.Note e) {
        return strand(st, e, s -> s.withTranscript(t -> t.append(n -> Turn.note(n, e.text(), e.failed()))));
    }

    /** The agent could not be started: the strand says why, and is not working. */
    public static SessionState failed(SessionState st, Up.Failed e) {
        return strand(st, e, x -> x.withTranscript(t -> t.append(n -> Turn.note(n, e.text(), true)))
                .withActivity("not started", false));
    }

    /**
     * Claude Code lost its sign-in: the message that failed (the human turn with {@code later} more said after it)
     * wears the chip saying it is kept. What it means for the account is the window's.
     */
    public static SessionState signInLost(SessionState st, Up.SignInLost e) {
        return !e.kept() ? st : strand(st, e, x -> x.withTranscript(t -> held(t, e.later())));
    }

    private static Transcript held(Transcript t, int later) {
        List<Turn> humans = t.turns().stream().filter(turn -> turn.who() == Turn.Who.HUMAN).toList();
        int at = humans.size() - 1 - later;
        Turn human = at >= 0 ? humans.get(at) : null;
        if (human == null || human.chips().contains(HELD)) {
            return t;
        }
        List<String> chips = new ArrayList<>(human.chips());
        chips.add(HELD);
        return t.change(human.id(), r -> r.withChips(chips));
    }

    /** The end of a turn: everything still growing stops, and the totals move on. */
    public static SessionState turnEnded(SessionState st, Up.TurnEnded e) {
        return strand(st, e, s -> {
            Strand next = s.withTranscript(Transcript::settle)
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

    public static SessionState processEnded(SessionState st, Up.ProcessEnded e) {
        String note = e.exitCode() == 0
                ? "Claude Code's process ended. The next message starts it again and resumes the conversation."
                : "Claude Code's process ended with exit code " + e.exitCode()
                        + ". The next message starts it again and resumes the conversation.";
        return strand(st, e, s -> s.withTranscript(t -> t.settle().append(n -> Turn.note(n, note, e.exitCode() != 0)))
                .withActivity("stopped", false));
    }

    /** A branch from a node, given the node's neighbourhood as its map and nothing of the conversation. */
    public static SessionState branched(SessionState st, Up.Branched e) {
        Optional<Node> node = st.map().graph().node(e.nodeId());
        if (node.isEmpty()) {
            return st;
        }
        MapGraph given = st.map().graph().neighbourhood(node.get().id(), NEIGHBOURHOOD);
        return st.withBranch(Strand.branch(e.strand(), node.get(), given));
    }

    /**
     * A branch merged into the main strand: its staged map joins the map ({@link Merge}: a branch only adds, and an
     * id it reused for something else is renamed), the main transcript gets a note saying what came in ({@link
     * #mergeNote}), and the main agent is to be told, with its next message, what the branch last said and what it
     * added. Then the branch goes.
     */
    public static SessionState merged(SessionState st, Up.Merged e) {
        Optional<Strand> b = st.strand(e.strand()).filter(s -> !s.isMain());
        if (b.isEmpty()) {
            return st;
        }
        Strand s = b.get();
        Merge m = merge(st, s);
        String note = mergeNote(s, m);
        return st.withoutBranch(s.id())
                .withMap(map -> m.isEmpty() ? map : map.with(m.graph()))
                .withStrand(SessionState.MAIN, x -> x.withTranscript(t -> t.append(n -> Turn.note(n, note, false)))
                        .toldNext(mergeNews(s, m)));
    }

    /** What merging {@code branch} into {@code st}'s map comes to. */
    public static Merge merge(SessionState st, Strand branch) {
        return Merge.of(st.map().graph(), branch.graph(), branch.id(), st.map().turn());
    }

    public static SessionState abandoned(SessionState st, Up.Abandoned e) {
        return st.withoutBranch(e.strand());
    }

    /** The conversation became the saved one the event carries; unchanged if it does not read. */
    public static SessionState resumed(SessionState st, Up.Resumed e) {
        try {
            // The data is not in the conversation but in its own log, which the same host keeps: it carries over, and
            // so does what the forks have cost. Whether they run is the conversation's own switch.
            SessionData data = st.data();
            Forking fork = st.fork();
            return SessionState.resumed(ConversationCodec.decode(e.conversation())).withData(d -> data)
                    .withFork(f -> fork.switched(f.on()));
        } catch (IllegalArgumentException x) {
            return st;
        }
    }

    /**
     * A change was made to the session's data, as the host applied it: applied here the same way. One that does not
     * apply here (it cannot, folded from the same changes in the same order) is dropped, and said in the log.
     */
    public static SessionState dataChanged(SessionState st, Up.DataChanged e) {
        Optional<Change.Op> op = Change.Op.named(e.op());
        if (op.isEmpty()) {
            LOG.warn("a data change of a kind this build does not know: {}", e.op());
            return st;
        }
        Change c = new Change(op.get(), e.id(), e.heading(), e.text(), e.done(), e.position(),
                Author.named(e.by()), e.against(), e.at(), e.undoes());
        SessionData.Applied a = st.data().apply(c);
        if (!a.ok()) {
            LOG.warn("the host's data change did not apply here: {}", a.refused());
            return st;
        }
        return st.withData(d -> a.data());
    }

    /** What a strand that was working is told when the session is stopped under it. */
    public static final String STOPPED = "Stopped: the session was ended mid-turn. Resume carries on from here.";

    /**
     * The host is ending ({@code Down.Stop}): what was growing stops, an ask waiting lapses, a strand that was working
     * says it was stopped, and none is working any more.
     */
    public static SessionState stopping(SessionState st, Up.Stopping e) {
        SessionState next = st;
        for (Strand s : st.strands()) {
            next = next.withStrand(s.id(), x -> {
                Strand settled = x.withTranscript(Transcript::settle);
                if (x.busy()) {
                    settled = settled.withTranscript(t -> t.append(n -> Turn.note(n, STOPPED, false)));
                }
                return settled.withActivity("stopped", false);
            });
        }
        return next;
    }

    /** The session as the host has it, all at once: what a window attaching is given in place of the events. */
    public static SessionState snapshot(SessionState st, Up.Snapshot e) {
        try {
            return SessionCodec.decode(e.state());
        } catch (IllegalArgumentException x) {
            LOG.warn("the session host's snapshot did not read: {}", x.getMessage());
            return st;
        }
    }

    // ------------------------------------------------------------------ what the events say, in words

    /** What {@code s}'s agent is doing once {@code answered} is: still waiting on another ask, or {@code otherwise}. */
    private static String waitingOr(Strand s, long answered, String otherwise) {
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
    public static List<String> chips(MapGraph.Applied applied, Optional<String> before) {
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
    public static String mergeNote(Strand branch, Merge m) {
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
    public static String mergeNews(Strand branch, Merge m) {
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
