package dev.vexelray.maistro.session;

import dev.vexelray.maistro.agent.Compaction;
import dev.vexelray.maistro.archive.Conversation;
import dev.vexelray.maistro.assets.Assets;
import dev.vexelray.maistro.data.SessionData;
import dev.vexelray.maistro.map.MapGraph;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;

/**
 * A session's conversation as one immutable value: which conversation it is, its strands, and the main map. What the
 * session host keeps, saves and sends a window that attaches ({@link SessionCodec}), and what every window folds the
 * host's events into ({@link SessionFold}), with the same code on both sides (docs/sessions.md, <i>What is folded
 * where</i>). What only a window has (which strand it shows, the node it picked, its panes) is not here.
 *
 * @param meta    which conversation this is: its id, title and when it started
 * @param strands the main strand, first, then each branch, in the order they were started
 * @param map     the main map
 * @param assets  what the session works on (docs/sessions.md, <i>Assets</i>)
 * @param data    its lists: objectives, tasks and the rest (docs/sessions.md, <i>Session data</i>). Kept in a log of
 *                its own, not in the saved conversation
 * @param fork    the fork that keeps the data current: running or not, and what it has cost
 * @param compaction when Claude Code compacts each strand's conversation, and what its summary keeps: the
 *                conversation's setting, saved with it (docs/sessions.md, <i>Compaction</i>)
 */
public record SessionState(Meta meta, List<Strand> strands, MapState map, Assets assets, SessionData data,
                           Forking fork, Compaction compaction) {

    /** The main strand's id. */
    public static final String MAIN = "main";

    public SessionState {
        strands = List.copyOf(strands);
        assets = assets == null ? Assets.NONE : assets;
        data = data == null ? SessionData.START : data;
        fork = fork == null ? Forking.NONE : fork;
        compaction = compaction == null ? Compaction.CLAUDE_CODE : compaction;
    }

    /** A session compacting as Claude Code does by itself. */
    public SessionState(Meta meta, List<Strand> strands, MapState map, Assets assets, SessionData data,
                        Forking fork) {
        this(meta, strands, map, assets, data, fork, Compaction.CLAUDE_CODE);
    }

    /** A session whose fork has not run. */
    public SessionState(Meta meta, List<Strand> strands, MapState map, Assets assets, SessionData data) {
        this(meta, strands, map, assets, data, Forking.NONE);
    }

    /** A session whose data is as it starts. */
    public SessionState(Meta meta, List<Strand> strands, MapState map, Assets assets) {
        this(meta, strands, map, assets, SessionData.START);
    }

    /** A session with no assets. */
    public SessionState(Meta meta, List<Strand> strands, MapState map) {
        this(meta, strands, map, Assets.NONE, SessionData.START);
    }

    /** A new conversation, started at {@code now}: nothing said, no map, no agent. */
    public static SessionState startingAt(long now) {
        return new SessionState(Meta.startingAt(now), List.of(Strand.MAIN_EMPTY), MapState.EMPTY);
    }

    /**
     * Conversation {@code c}, as it was saved, its data as it starts (the data is not in it, but in a log of its own),
     * and its fork switched as it was saved, none run (what forks cost is in a log of its own too).
     * The agents are not running; each strand's next message starts its
     * agent with {@code --resume}. A message saved while it was held back is not held any more (nothing is keeping
     * it), so it loses that chip.
     */
    public static SessionState resumed(Conversation c) {
        List<Strand> next = new ArrayList<>();
        next.add(new Strand(MAIN, "", "Main", c.transcript().without(SessionFold.HELD), "not started", false,
                AgentInfo.of(c.agent()), MapGraph.EMPTY, c.news()));
        for (Conversation.Branch b : c.branches()) {
            next.add(new Strand(b.id(), b.from(), b.label(), b.transcript().without(SessionFold.HELD), "not started",
                    false, AgentInfo.of(b.agent()), b.graph(), List.of()));
        }
        return new SessionState(new Meta(c.id(), c.title(), c.started()), next,
                new MapState(c.graph(), c.positions(), c.mindTurn()), c.assets(), SessionData.START,
                Forking.NONE.switched(c.keepLists()), c.compaction());
    }

    /** As it is saved at {@code savedAt}: what is still streaming loads as finished, an open ask as lapsed. */
    public Conversation saved(long savedAt) {
        List<Conversation.Branch> branches = new ArrayList<>();
        for (Strand s : strands) {
            if (!s.isMain()) {
                branches.add(new Conversation.Branch(s.id(), s.from(), s.label(), s.agent().saved(), s.transcript(),
                        s.graph()));
            }
        }
        Strand main = main();
        return new Conversation(meta.id(), meta.title(), meta.started(), savedAt, main.agent().saved(),
                main.transcript(), map.graph(), map.positions(), map.turn(), branches, main.news(), assets,
                fork.on(), compaction);
    }

    /**
     * Whether there is anything to keep: something said in any strand, an asset, a change to the data, or the lists'
     * switch turned off. A
     * conversation with none is not saved, so opening one and leaving leaves nothing behind; one set up with its assets
     * or its lists before anything is said is.
     */
    public boolean worthKeeping() {
        if (!assets.isEmpty() || data.changed() || !fork.on()) {
            return true;
        }
        for (Strand s : strands) {
            if (s.transcript().size() > 0) {
                return true;
            }
        }
        return false;
    }

    public Strand main() {
        return strands.getFirst();
    }

    /** The strand with {@code id}, if it is still there. */
    public Optional<Strand> strand(String id) {
        for (Strand s : strands) {
            if (s.id().equals(id)) {
                return Optional.of(s);
            }
        }
        return Optional.empty();
    }

    /**
     * An ask waiting on the person: an agent stopped to ask permission to run a tool.
     *
     * @param strand the strand it is in: the main one, or a branch
     * @param askId  what an answer names
     * @param tool   the tool it would run
     * @param detail what it would do, in a line ({@code rm -rf build})
     */
    public record WaitingAsk(String strand, String askId, String tool, String detail) {
    }

    /** Every ask waiting on the person, strand by strand, oldest first. */
    public List<WaitingAsk> waitingAsks() {
        List<WaitingAsk> out = new ArrayList<>();
        for (Strand s : strands) {
            for (dev.vexelray.maistro.chat.Turn t : s.transcript().asking()) {
                out.add(new WaitingAsk(s.id(), t.askId(), t.title(), t.text()));
            }
        }
        return out;
    }

    /** Some strand's agent has a turn in progress. */
    public boolean anyBusy() {
        for (Strand s : strands) {
            if (s.busy()) {
                return true;
            }
        }
        return false;
    }

    /** Every strand's running totals, added up. */
    public AgentInfo totals() {
        AgentInfo sum = AgentInfo.NONE;
        for (Strand s : strands) {
            AgentInfo a = s.agent();
            sum = sum.plus(a.costUsd(), a.turns(), a.inputTokens(), a.outputTokens());
        }
        return sum;
    }

    /** Change strand {@code id}; unchanged if it has gone (an event from a branch abandoned meanwhile). */
    public SessionState withStrand(String id, UnaryOperator<Strand> change) {
        List<Strand> next = new ArrayList<>(strands.size());
        for (Strand s : strands) {
            next.add(s.id().equals(id) ? change.apply(s) : s);
        }
        return new SessionState(meta, next, map, assets, data, fork, compaction);
    }

    /** Add a branch. */
    public SessionState withBranch(Strand branch) {
        List<Strand> next = new ArrayList<>(strands);
        next.add(branch);
        return new SessionState(meta, next, map, assets, data, fork, compaction);
    }

    /** Take branch {@code id} away, its staged map with it. Never the main strand. */
    public SessionState withoutBranch(String id) {
        if (id.equals(MAIN)) {
            return this;
        }
        List<Strand> next = new ArrayList<>(strands);
        next.removeIf(s -> s.id().equals(id));
        return new SessionState(meta, next, map, assets, data, fork, compaction);
    }

    public SessionState withMap(UnaryOperator<MapState> change) {
        return new SessionState(meta, strands, change.apply(map), assets, data, fork, compaction);
    }

    public SessionState withAssets(UnaryOperator<Assets> change) {
        return new SessionState(meta, strands, map, change.apply(assets), data, fork, compaction);
    }

    public SessionState withData(UnaryOperator<SessionData> change) {
        return new SessionState(meta, strands, map, assets, change.apply(data), fork, compaction);
    }

    public SessionState withFork(UnaryOperator<Forking> change) {
        return new SessionState(meta, strands, map, assets, data, change.apply(fork), compaction);
    }

    public SessionState withCompaction(Compaction next) {
        return new SessionState(meta, strands, map, assets, data, fork, next);
    }

    public SessionState withMeta(UnaryOperator<Meta> change) {
        return new SessionState(change.apply(meta), strands, map, assets, data, fork, compaction);
    }
}
