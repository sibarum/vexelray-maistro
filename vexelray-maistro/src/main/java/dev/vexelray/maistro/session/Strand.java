package dev.vexelray.maistro.session;

import dev.vexelray.maistro.chat.Transcript;
import dev.vexelray.maistro.chat.Turn;
import dev.vexelray.maistro.map.MapGraph;
import dev.vexelray.maistro.map.Node;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * One line of the conversation, with its own Claude Code process: the main one, or a branch started from a node.
 *
 * @param id         {@link SessionState#MAIN}, or {@code b1}, {@code b2}, ...
 * @param from       the node a branch was started from; empty for the main strand
 * @param label      what its tab says: the node's label for a branch
 * @param transcript what was said in it
 * @param activity   what its agent is doing, in a few words ({@code idle}, {@code thinking}, {@code running Bash})
 * @param busy       its agent has a turn in progress, so a second message waits and Escape interrupts
 * @param agent      what its agent's process said about itself
 * @param graph      a branch's own map: the neighbourhood it was given, grown by its replies, and not yet part of
 *                   the main map; empty for the main strand, whose replies grow {@link SessionState#map()} directly
 * @param news       what its agent is to be told ahead of the next message: for the main strand, the branches merged
 *                   into it since it last spoke, which it has not otherwise seen
 */
public record Strand(String id, String from, String label, Transcript transcript, String activity, boolean busy,
                     AgentInfo agent, MapGraph graph, List<String> news) {

    public Strand {
        news = List.copyOf(news);
    }

    public static final Strand MAIN_EMPTY =
            new Strand(SessionState.MAIN, "", "Main", Transcript.empty(), "not started", false, AgentInfo.NONE,
                    MapGraph.EMPTY, List.of());

    public boolean isMain() {
        return from.isEmpty();
    }

    /** A branch from {@code node}, given {@code neighbourhood} as its map. */
    public static Strand branch(String id, Node node, MapGraph neighbourhood) {
        return new Strand(id, node.id(), node.shownLabel(), Transcript.empty(), "not started", false,
                AgentInfo.NONE, neighbourhood, List.of());
    }

    /** How many times the human has spoken in it: the turn its own map's nodes are stamped with. */
    public int spoken() {
        int n = 0;
        for (Turn t : transcript.turns()) {
            if (t.who() == Turn.Who.HUMAN) {
                n++;
            }
        }
        return n;
    }

    public Strand withTranscript(UnaryOperator<Transcript> change) {
        return new Strand(id, from, label, change.apply(transcript), activity, busy, agent, graph, news);
    }

    public Strand withActivity(String value, boolean isBusy) {
        return new Strand(id, from, label, transcript, value, isBusy, agent, graph, news);
    }

    public Strand withAgent(UnaryOperator<AgentInfo> change) {
        return new Strand(id, from, label, transcript, activity, busy, change.apply(agent), graph, news);
    }

    public Strand withGraph(MapGraph value) {
        return new Strand(id, from, label, transcript, activity, busy, agent, value, news);
    }

    /** {@code item} to be told to this strand's agent with the next message. */
    public Strand toldNext(String item) {
        List<String> more = new ArrayList<>(news);
        more.add(item);
        return new Strand(id, from, label, transcript, activity, busy, agent, graph, more);
    }

    /** The first {@code n} news items have been told; any that came after the message was written stay. */
    public Strand told(int n) {
        return n <= 0 || news.isEmpty() ? this : new Strand(id, from, label, transcript, activity, busy, agent,
                graph, news.subList(Math.min(n, news.size()), news.size()));
    }
}
