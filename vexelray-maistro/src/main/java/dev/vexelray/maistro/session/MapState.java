package dev.vexelray.maistro.session;

import dev.vexelray.maistro.map.Edge;
import dev.vexelray.maistro.map.Layout;
import dev.vexelray.maistro.map.MapGraph;
import dev.vexelray.maistro.map.Node;

import java.util.Map;

/**
 * The mind map: the concept graph the agent's replies grow, where each node sits, and how many times the human has
 * spoken (the turn a node is stamped with, so the last turn's nodes can be told apart).
 *
 * <p>The positions are kept beside the graph rather than worked out by the view, because a layout is only stable
 * against the one before it ({@link Layout#next}), and that history belongs to the session, not to the widgets: every
 * client that folds the same events lays the map out the same way.
 */
public record MapState(MapGraph graph, Map<String, Layout.Point> positions, int turn) {

    public static final MapState EMPTY = new MapState(MapGraph.EMPTY, Map.of(), 0);

    /** The width of one character of a node's label, and its padding, in layout units. */
    public static final double CHAR = 7.5;
    public static final double PAD = 24;
    public static final double HEIGHT = 30;

    public MapState {
        positions = Map.copyOf(positions);
    }

    /** A node's box in layout units: its label's rough width. The view draws at the same estimate. */
    public static Layout.Size size(Node node) {
        return new Layout.Size(node.shownLabel().length() * CHAR + PAD, HEIGHT);
    }

    /** The human spoke: a new turn. */
    public MapState said() {
        return new MapState(graph, positions, turn + 1);
    }

    /** The same map with {@code id} focused; unchanged if there is no such node. Nothing moves. */
    public MapState focused(String id) {
        return graph.contains(id) ? new MapState(graph.focus(id), positions, turn) : this;
    }

    /** The graph changed: lay it out against where everything was. Pure, so it may run inside a commit. */
    public MapState with(MapGraph next) {
        return new MapState(next, Layout.next(positions, next, MapState::size), turn);
    }

    /**
     * The map as it would be with {@code branch}'s staged nodes and links on it, for drawing a branch: the main map's
     * nodes stay where they are and keep their labels, and the branch's new ones are laid out around them. Nothing
     * here is committed; merging is a separate step.
     */
    public MapState staging(MapGraph branch) {
        MapGraph union = graph;
        for (Node n : branch.nodes()) {
            if (!union.contains(n.id())) {
                union = union.withNode(n);
            }
        }
        for (Edge e : branch.edges()) {
            if (union.edge(e.from(), e.to()).isEmpty()) {
                union = union.withEdge(e);
            }
        }
        return union == graph ? this : new MapState(union, Layout.next(positions, union, MapState::size), turn);
    }
}
