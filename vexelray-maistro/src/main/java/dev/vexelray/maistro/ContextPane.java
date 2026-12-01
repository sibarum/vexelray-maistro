package dev.vexelray.maistro;

import dev.vexelray.maistro.agent.Compaction;
import dev.vexelray.maistro.author.Author;
import dev.vexelray.maistro.session.AgentInfo;
import dev.vexelray.maistro.session.Forking;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.gui.core.layout.LayoutEnums.Justify;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.icons.Icon;
import dev.vexelray.gui.widget.Button;
import dev.vexelray.gui.widget.IconButton;
import dev.vexelray.gui.widget.TextField;
import dev.vexelray.maistro.assets.Asset;
import dev.vexelray.maistro.assets.Assets;
import dev.vexelray.maistro.map.Edge;
import dev.vexelray.maistro.map.MapGraph;
import sibarum.atchung.Sender;
import sibarum.atchung.Subscription;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * The context stream: the machinery made visible.
 *
 * <p>The canvas puts four things here: the focus, the entropic KV cache, the vector index's nearest hits and the
 * session graph's counts. Only what Maistro actually knows is shown as a value. Today that is the agent's own
 * session (model, folder, turns, cost, tokens), read from Claude Code's init and result lines. The other sections
 * are named, and say they are not connected, rather than drawing numbers nothing produced.
 */
final class ContextPane {

    private final Gui gui;
    private final Node root;
    private final Node model;
    private final Node session;
    private final Node folder;
    private final Node turns;
    private final Node cost;
    private final Node tokens;
    private final Node focus;
    private final Node links;
    private final Node branch;
    private final Node all;
    private final Node allRow;
    private final Node forks;
    /** When the conversation compacts, as {@link Compaction#said} shows it; typed in and Enter to change it. */
    private final TextField compactField;
    /** What the field was last set to from the session, so a value being typed survives an unrelated change. */
    private String compactShown = "";
    private volatile Consumer<String> compactAs = text -> { };

    private volatile Runnable branchAction = () -> { };

    /** The session data's lists, after the assets. */
    private final DataPane data;

    /** The ASSETS section's rows, one for each asset, rebuilt only when the list changes. */
    private final Node assetRows;
    private final Node assetsNone;
    private final TextField assetField;
    private final List<Node> assetNodes = new ArrayList<>();
    private final List<Subscription> assetPresses = new ArrayList<>();
    private List<Asset> assetsShown = List.of();
    private volatile Consumer<String> addAsset = text -> { };
    private volatile Consumer<String> removeAsset = address -> { };
    private volatile BiConsumer<String, String> noteAsset = (address, note) -> { };

    ContextPane(Gui gui, Sender<ListAction> lists) {
        this.gui = gui;
        assetRows = gui.column().width(Length.FILL).gap(Type.TIGHT).alignItems(AlignItems.STRETCH);
        assetsNone = note("Nothing yet. A folder here is one the agent may change things in, as in its working "
                + "folder; a file or a web address is one it is told of.");
        assetField = new TextField(gui, "");
        assetField.node().width(Length.grow(1f)).font(Type.UI).textSize(Type.CODE);
        Presses.submitted(gui, assetField, text -> addAsset.accept(text));
        gui.landmark(Landmarks.ASSET_FIELD, assetField.node());
        Button addButton = new Button(gui, "Add").kind(Button.Kind.SECONDARY);
        Presses.on(gui, addButton, () -> addAsset.accept(assetField.text()));
        gui.landmark(Landmarks.ASSET_ADD, addButton.node());
        Node addRow = gui.row().width(Length.FILL).gap(Type.TIGHT).alignItems(AlignItems.CENTER)
                .children(assetField.node(), addButton.node());
        Node assetsSection = section("ASSETS", assetRows, assetsNone,
                note("Add a folder, a file or a web address:"), addRow);
        gui.landmark(Landmarks.CONTEXT_ASSETS, assetsSection);
        data = new DataPane(gui, lists);
        focus = gui.text("").font(Type.UI).textSize(Type.BODY).textColor(gui.theme().color(Role.INK))
                .wordWrap(true).width(Length.FILL);
        gui.landmark(Landmarks.CONTEXT_FOCUS, focus);
        links = note("");
        Button branchButton = new Button(gui, "Branch from here (Ctrl+B)").kind(Button.Kind.SECONDARY);
        Presses.on(gui, branchButton, () -> branchAction.run());
        gui.landmark(Landmarks.CONTEXT_BRANCH, branchButton.node());
        this.branch = branchButton.node();
        all = value();
        model = value();
        session = value();
        folder = value();
        turns = value();
        cost = value();
        gui.landmark(Landmarks.CONTEXT_COST, cost);
        tokens = value();
        forks = value();
        gui.landmark(Landmarks.CONTEXT_FORKS, forks);
        compactField = new TextField(gui, "");
        compactField.node().width(Length.grow(1f)).font(Type.MONO).textSize(Type.CODE);
        Presses.submitted(gui, compactField, text -> {
            compactAs.accept(text);
            compactField.text(compactShown);
        });
        gui.landmark(Landmarks.CONTEXT_COMPACT, compactField.node());

        Node sessionSection = section("SESSION",
                readout("model", model),
                readout("session", session),
                readout("folder", folder),
                readout("turns", turns),
                readout("cost", cost),
                readout("tokens", tokens),
                allRow = readout("all strands", all),
                readout("lists kept", forks),
                readout("compacts at", compactField.node()));
        gui.landmark(Landmarks.CONTEXT_SESSION, sessionSection);

        root = gui.column()
                .width(Type.CONTEXT).height(Length.FILL)
                .background(gui.theme().color(Role.PANEL))
                .border(Length.dp(1), Look.RULE)
                .alignItems(AlignItems.STRETCH)
                .scroll(false, true)
                .children(ConversationPane.header(gui, "CONTEXT STREAM"),
                        assetsSection,
                        data.node(),
                        section("FOCUS", focus, links, this.branch),
                        sessionSection,
                        section("KV CACHE", note("Not connected yet.")),
                        section("VECTOR INDEX", note("Not connected yet.")),
                        section("SESSION GRAPH", note("Not connected yet.")));
        gui.landmark(Landmarks.CONTEXT, root);
        show(AgentInfo.NONE);
        show(MapGraph.EMPTY);
        showTotals(AgentInfo.NONE, 1);
    }

    Node node() {
        return root;
    }

    /** The session data's lists. */
    DataPane data() {
        return data;
    }

    /** Write the session's readouts. */
    void show(AgentInfo info) {
        model.text(orDash(info.model()));
        session.text(info.sessionId().isEmpty() ? "-" : shortId(info.sessionId()));
        folder.text(tail(info.cwd()));
        turns.text(Integer.toString(info.turns()));
        cost.text(String.format(Locale.ROOT, "$%.4f", info.costUsd()));
        tokens.text(info.inputTokens() + " in / " + info.outputTokens() + " out");
    }

    /**
     * What the ASSETS section does: add what was typed (handed the field's text), take one out, and note one (each
     * handed the asset's address).
     */
    void onAssets(Consumer<String> add, Consumer<String> remove, BiConsumer<String, String> note) {
        this.addAsset = add;
        this.removeAsset = remove;
        this.noteAsset = note;
    }

    /** What Enter in the "compacts at" field does: handed what was typed. */
    void onCompaction(Consumer<String> compactAs) {
        this.compactAs = compactAs;
    }

    /**
     * Show when the conversation compacts. The field is set only when that changes, so what is being typed in it is
     * not lost to an unrelated change.
     */
    void show(Compaction compaction) {
        String said = compaction.said();
        if (!said.equals(compactShown)) {
            compactShown = said;
            compactField.text(said);
        }
    }

    /** Empty the field assets are typed into: what was typed was sent. */
    void clearAssetField() {
        assetField.text("");
    }

    /**
     * Bring the ASSETS section up to {@code assets}: a row for each, its kind, where it is, its note (pressed, it turns
     * into a field to change it in), who added it when the agent did, and a button taking it out. Rebuilt only when
     * the list changes, so a note being typed is not lost to an unrelated change.
     */
    synchronized void show(Assets assets) {
        List<Asset> all = assets.entries();
        if (all.equals(assetsShown)) {
            return;
        }
        for (int i = 0; i < assetNodes.size(); i++) {
            gui.clearLandmark(Landmarks.asset(i + 1));
            gui.clearLandmark(Landmarks.assetRemove(i + 1));
            gui.clearLandmark(Landmarks.assetNote(i + 1));
            gui.clearLandmark(Landmarks.assetNoteField(i + 1));
            assetNodes.get(i).remove();
        }
        assetNodes.clear();
        assetPresses.forEach(Subscription::close);
        assetPresses.clear();
        int n = 0;
        for (Asset a : all) {
            n++;
            Node row = assetRow(n, a);
            assetRows.append(row);
            assetNodes.add(row);
        }
        assetsShown = all;
        assetsNone.visible(all.isEmpty());
    }

    private Node assetRow(int n, Asset a) {
        String address = a.address();
        Node kind = gui.text(a.kind().label() + (a.by() == Author.AGENT ? " · agent" : ""))
                .font(Type.MONO).textSize(Type.LABEL).textColor(gui.theme().color(Role.DIM));
        Node where = gui.text(tail(address)).font(Type.MONO).textSize(Type.CODE)
                .textColor(gui.theme().color(Role.INK)).wordWrap(true).width(Length.grow(1f));
        IconButton remove = new IconButton(gui, Icon.CLOSE, "Remove").size(Type.TARGET, Type.ICON)
                .tip("Take " + address + " out of the assets");
        assetPresses.add(Presses.on(gui, remove, () -> removeAsset.accept(address)));
        gui.landmark(Landmarks.assetRemove(n), remove.node());
        Node top = gui.row().width(Length.FILL).gap(Type.TIGHT).alignItems(AlignItems.CENTER)
                .children(kind, where, remove.node());

        Button note = new Button(gui, a.note().isEmpty() ? "Add a note" : a.note()).kind(Button.Kind.GHOST);
        gui.landmark(Landmarks.assetNote(n), note.node());
        TextField field = new TextField(gui, a.note());
        field.node().width(Length.FILL).font(Type.UI).textSize(Type.CODE).visible(false);
        gui.landmark(Landmarks.assetNoteField(n), field.node());
        assetPresses.add(Presses.on(gui, note, () -> {
            note.node().visible(false);
            field.node().visible(true);
            gui.focus(field.node());
        }));
        assetPresses.add(Presses.submitted(gui, field, text -> {
            field.node().visible(false);
            note.node().visible(true);
            noteAsset.accept(address, text);
        }));
        Node row = gui.column().width(Length.FILL).alignItems(AlignItems.STRETCH)
                .children(top, note.node(), field.node());
        gui.landmark(Landmarks.asset(n), row);
        return row;
    }

    /** What "Branch from here" does. */
    void onBranch(Runnable action) {
        this.branchAction = action;
    }

    /** What the forks that keep the lists current have cost, in how many runs. */
    void show(Forking fork) {
        forks.text(fork.runs() == 0 ? "-" : String.format(Locale.ROOT, "$%.4f in %d", fork.cost(), fork.runs()));
        data.show(fork);
    }

    /** The cost of every strand together; shown only when there is more than the main one. */
    void showTotals(AgentInfo totals, int strands) {
        all.text(String.format(Locale.ROOT, "$%.4f in %d strands", totals.costUsd(), strands));
        allRow.visible(strands > 1);
    }

    /** Write the focus: the focused node's label and what it links to, or how to focus one. */
    void show(MapGraph graph) {
        dev.vexelray.maistro.map.Node node = graph.focus().flatMap(graph::node).orElse(null);
        if (node == null) {
            focus.visible(false).text("");
            branch.visible(false);
            links.text("Click a node in the map to focus it.");
            return;
        }
        focus.visible(true).text(node.shownLabel());
        branch.visible(true);
        links.text(linkedTo(graph, node.id()));
    }

    /** {@code linked to KV cache, Eviction}: the labels of the nodes one edge from {@code id}. */
    static String linkedTo(MapGraph graph, String id) {
        List<String> names = new ArrayList<>();
        for (Edge e : graph.edges()) {
            if (e.touches(id)) {
                graph.node(e.other(id)).ifPresent(n -> names.add(n.shownLabel()));
            }
        }
        return names.isEmpty() ? "linked to nothing yet" : "linked to " + String.join(", ", names);
    }

    private Node section(String label, Node... rows) {
        Node body = gui.column().width(Length.FILL).gap(Type.TIGHT).alignItems(AlignItems.STRETCH).children(rows);
        return gui.column()
                .width(Length.FILL)
                .padding(Type.TIGHT, Type.GUTTER)
                .gap(Type.TIGHT)
                .alignItems(AlignItems.STRETCH)
                .children(gui.text(label).font(Type.MONO).textSize(Type.LABEL)
                        .textColor(gui.theme().color(Role.DIM)), body);
    }

    private Node readout(String label, Node value) {
        return gui.row()
                .width(Length.FILL)
                .justify(Justify.SPACE_BETWEEN)
                .gap(Type.TIGHT)
                .children(gui.text(label).font(Type.MONO).textSize(Type.CODE)
                        .textColor(gui.theme().color(Role.FAINT)), value);
    }

    private Node value() {
        return gui.text("-").font(Type.MONO).textSize(Type.CODE).textColor(gui.theme().color(Role.INK));
    }

    private Node note(String text) {
        return gui.text(text).font(Type.UI).textSize(Type.CODE).textColor(gui.theme().color(Role.FAINT))
                .wordWrap(true).width(Length.FILL);
    }

    private static String orDash(String s) {
        return s == null || s.isEmpty() ? "-" : s;
    }

    /** The last two parts of a path: enough to tell which project, and short enough for the column. */
    static String tail(String path) {
        if (path == null || path.isEmpty()) {
            return "-";
        }
        String p = path.replace('\\', '/');
        int last = p.lastIndexOf('/', p.length() - 2);
        int before = last > 0 ? p.lastIndexOf('/', last - 1) : -1;
        return before >= 0 ? "…" + p.substring(before) : p;
    }

    /** A session id is a UUID; its first group is enough to tell two apart at a glance. */
    private static String shortId(String id) {
        int dash = id.indexOf('-');
        return dash > 0 ? id.substring(0, dash) : id;
    }
}
