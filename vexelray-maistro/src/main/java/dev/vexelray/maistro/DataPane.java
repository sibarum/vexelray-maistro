package dev.vexelray.maistro;

import dev.vexelray.maistro.author.Author;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Keyed;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.input.Menu;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.icons.Icon;
import dev.vexelray.gui.widget.Button;
import dev.vexelray.gui.widget.IconButton;
import dev.vexelray.gui.widget.TextField;
import dev.vexelray.maistro.data.Change;
import dev.vexelray.maistro.data.SessionData;
import dev.vexelray.maistro.session.Forking;
import sibarum.atchung.Sender;
import sibarum.atchung.Subscription;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * The session's data in the context pane (docs/sessions.md, <i>Session data</i>): a section for each heading, its items
 * under it, each editable in place, and a field for a new heading at the end.
 *
 * <p>The sections and the items are kept in step with the data by key ({@link Keyed}): a heading or an item that is
 * still there keeps its node, changed in place, so a field being typed in is not lost to a change elsewhere, the
 * agent's included. Every edit is a {@link Change} handed to {@link #onChange}'s sender, which says whether it went;
 * nothing here changes the data itself: what the host applies comes back and is shown.
 *
 * <p>A row's less frequent actions (rename or edit, remove) are in its ⋯ menu rather than icons of their own, so an item
 * in this narrow column keeps the width to read on one or two lines. A menu line sends a {@link ListAction}, which
 * {@link Screen} hands back to {@link #act} on the GUI thread.
 */
final class DataPane {

    private final Gui gui;
    private final Sender<ListAction> lists;
    private final Node root;
    private final Keyed<SessionData.Heading> sections;
    private final Map<String, HeadingView> headings = new HashMap<>();
    private final TextField headingField;
    /** Says while the fork keeps the lists current, and why the last one could not; hidden otherwise. */
    private final Node chip;
    private Forking forkShown;
    /** The conversation's switch: on, a fork brings the lists in line after each turn. Shows the model; a press asks. */
    private final IconButton keep;
    private volatile Predicate<Change> send = c -> false;
    private volatile java.util.function.Consumer<Boolean> switchTo = on -> { };
    private volatile Runnable updateNow = () -> { };
    private volatile java.util.function.LongConsumer undo = version -> { };
    /** Undo and what it would undo, under the lists; hidden while there is nothing to undo. */
    private final Node undoRow;
    private final Node undoWhat;
    /** The version of the change Undo names: what a press asks the host to undo. */
    private volatile long undoVersion;
    private volatile String undoSaid = "";
    private SessionData shown;
    /** How many headings, and how many items under each, the landmarks were last set for: the rest are cleared. */
    private final List<Integer> marked = new ArrayList<>();

    DataPane(Gui gui, Sender<ListAction> lists) {
        this.gui = gui;
        this.lists = lists;
        Node list = gui.column().width(Length.FILL).gap(Type.TIGHT).alignItems(AlignItems.STRETCH);
        sections = list.keyed(SessionData.Heading::id, this::build);
        headingField = new TextField(gui, "");
        headingField.node().width(Length.FILL).font(Type.UI).textSize(Type.CODE);
        Presses.submitted(gui, headingField, text -> {
            if (send.test(Change.addHeading(text, Change.END))) {
                headingField.text("");
            }
        });
        gui.landmark(Landmarks.DATA_HEADING_FIELD, headingField.node());
        chip = gui.text("").font(Type.MONO).textSize(Type.LABEL).textColor(gui.theme().color(Role.DIM))
                .wordWrap(true).width(Length.FILL).visible(false);
        gui.landmark(Landmarks.DATA_FORK, chip);
        // A toggle that shows what the host last said, not one that flips itself: a press asks for the other state,
        // and the switch moves when the host says it did, as the items' ticks do.
        keep = new IconButton(gui, Icon.CHECK, "Keep the lists current").size(Type.TARGET, Type.ICON)
                .toggle(true).on(true);
        Presses.on(gui, keep, () -> switchTo.accept(!keep.on()));
        gui.landmark(Landmarks.DATA_FORK_SWITCH, keep.node());
        Node keepWords = gui.text("keep the lists current").font(Type.UI).textSize(Type.LABEL)
                .textColor(gui.theme().color(Role.DIM)).wordWrap(true).width(Length.grow(1f));
        Button now = new Button(gui, "Update now").kind(Button.Kind.GHOST);
        Presses.on(gui, now, () -> updateNow.run());
        gui.landmark(Landmarks.DATA_FORK_NOW, now.node());
        Button undoButton = new Button(gui, "Undo").kind(Button.Kind.GHOST);
        Presses.on(gui, undoButton, () -> undo.accept(undoVersion));
        gui.landmark(Landmarks.DATA_UNDO, undoButton.node());
        undoWhat = gui.text("").font(Type.UI).textSize(Type.LABEL).textColor(gui.theme().color(Role.DIM))
                .wordWrap(true).width(Length.grow(1f));
        gui.landmark(Landmarks.DATA_UNDO_WHAT, undoWhat);
        undoRow = gui.row().width(Length.FILL).gap(Type.TIGHT).alignItems(AlignItems.CENTER)
                .children(undoButton.node(), undoWhat).visible(false);
        Node keeping = gui.row().width(Length.FILL).gap(Type.TIGHT).alignItems(AlignItems.CENTER)
                .children(keep.node(), keepWords, now.node());
        root = gui.column().width(Length.FILL).gap(Type.TIGHT).alignItems(AlignItems.STRETCH)
                .padding(Type.TIGHT, Type.GUTTER)
                .children(keeping, chip, list, undoRow, faint("Add a heading:"), headingField.node());
        gui.landmark(Landmarks.CONTEXT_DATA, root);
    }

    Node node() {
        return root;
    }

    /** Where each edit goes: true when it was sent, so a field it was typed in can be emptied. */
    void onChange(Predicate<Change> sender) {
        this.send = sender;
    }

    /** What the switch asks for (keep the lists current after each turn, or not), and what Update now does. */
    void onFork(java.util.function.Consumer<Boolean> switchTo, Runnable updateNow) {
        this.switchTo = switchTo;
        this.updateNow = updateNow;
    }

    /** What Undo does: asks the host to undo the change made at the version it is given. */
    void onUndo(java.util.function.LongConsumer undo) {
        this.undo = undo;
    }

    /** Do what a row's menu line asked, if its heading or item is still there. */
    void act(ListAction a) {
        a.op().on(this, a);
    }

    void rename(String heading) {
        HeadingView v = headings.get(heading);
        if (v != null) {
            v.rename();
        }
    }

    void removeHeading(String heading) {
        send.test(Change.removeHeading(heading));
    }

    void edit(String heading, String item) {
        HeadingView v = headings.get(heading);
        ItemView i = v == null ? null : v.items.get(item);
        if (i != null) {
            i.edit();
        }
    }

    void removeItem(String item) {
        send.test(Change.removeItem(item));
    }

    /** One place up ({@code by} -1) or down (+1) its heading's list; nothing at either end. */
    void moveItem(String item, int by) {
        for (SessionData.Heading h : shown.headings()) {
            int at = index(h.items(), item, SessionData.Item::id);
            if (at >= 0) {
                int to = at + by;
                if (to >= 0 && to < h.items().size()) {
                    send.test(Change.moveItem(item, h.id(), to));
                }
                return;
            }
        }
    }

    /** To the end of heading {@code to}'s list. */
    void moveItemTo(String item, String to) {
        send.test(Change.moveItem(item, to, Change.END));
    }

    /** One place up ({@code by} -1) or down (+1) the headings; nothing at either end. */
    void moveHeading(String heading, int by) {
        List<SessionData.Heading> hs = shown.headings();
        int to = index(hs, heading, SessionData.Heading::id) + by;
        if (to >= 0 && to < hs.size() && to - by >= 0) {
            send.test(Change.moveHeading(heading, to));
        }
    }

    /** Where the one with {@code id} is in {@code list}; -1 if it is not there. */
    private static <T> int index(List<T> list, String id, java.util.function.Function<T, String> idOf) {
        for (int i = 0; i < list.size(); i++) {
            if (idOf.apply(list.get(i)).equals(id)) {
                return i;
            }
        }
        return -1;
    }

    /** Bring the lists up to {@code data}. Called on every change to the model; does nothing unless the data changed. */
    synchronized void show(SessionData data) {
        if (data.equals(shown)) {
            return;
        }
        shown = data;
        List<SessionData.Heading> hs = data.headings();
        sections.reconcile(hs, (h, node) -> headings.get(h.id()).show(h, hs));
        mark(data);
        showUndo(data);
    }

    /** Name what Undo would undo, and whose it was when not the person's; hide it when there is nothing. */
    private void showUndo(SessionData data) {
        data.nextUndo().ifPresentOrElse(s -> {
            undoVersion = s.version();
            undoWhat.text(undoSaid = s.what() + (s.by() == Author.PERSON ? "" : " (" + s.by().says() + ")"));
            undoRow.visible(true);
        }, () -> {
            undoSaid = "";
            undoRow.visible(false);
        });
    }

    /** What the Undo line names; empty while it is hidden, there being nothing to undo. */
    String undoSays() {
        return undoSaid;
    }

    /**
     * Say what the fork that keeps the lists current is doing: running, or why the last one failed or stopped. Nothing
     * once one has ended well, since its changes show in the lists themselves. The switch shows whether one runs after
     * each turn.
     */
    synchronized void show(Forking fork) {
        if (fork.equals(forkShown)) {
            return;
        }
        forkShown = fork;
        keep.on(fork.on()).tip(fork.on() ? "On: the lists are brought in line once the conversation rests. Press to stop."
                : "Off: the lists change only when you or the agent change them. Press to keep them current.");
        if (fork.running()) {
            chip.text("keeping the lists current…").visible(true);
        } else if (fork.failed()) {
            chip.text("the lists could not be kept current: " + fork.detail()).visible(true);
        } else if (fork.stopped()) {
            chip.text("stopped: what it changed before then stays").visible(true);
        } else if (fork.on() && fork.behind() > 0) {
            chip.text((fork.behind() == 1 ? "1 turn" : fork.behind() + " turns")
                    + " not in the lists yet, until the conversation rests").visible(true);
        } else {
            chip.visible(false);
        }
    }

    /** Point each landmark at the heading or item now in its place, and clear those past the end. */
    private void mark(SessionData data) {
        List<SessionData.Heading> hs = data.headings();
        for (int h = 0; h < Math.max(hs.size(), marked.size()); h++) {
            int had = h < marked.size() ? marked.get(h) : -1;
            if (h < hs.size()) {
                headings.get(hs.get(h).id()).mark(h + 1, had);
            } else {
                clearHeading(h + 1, had);
            }
        }
        marked.clear();
        for (SessionData.Heading h : hs) {
            marked.add(h.items().size());
        }
    }

    private void clearHeading(int h, int items) {
        for (String l : new String[] {Landmarks.data(h), Landmarks.dataName(h), Landmarks.dataMore(h),
                Landmarks.dataNameField(h), Landmarks.dataAdd(h), Landmarks.dataField(h)}) {
            gui.clearLandmark(l);
        }
        for (int i = 1; i <= items; i++) {
            clearItem(h, i);
        }
    }

    private void clearItem(int h, int i) {
        for (String l : new String[] {Landmarks.dataItem(h, i), Landmarks.dataTick(h, i), Landmarks.dataText(h, i),
                Landmarks.dataItemMore(h, i), Landmarks.dataTextField(h, i)}) {
            gui.clearLandmark(l);
        }
    }

    /** A heading's node, made once for its id; a node made again for it (the old one gone) lets the old view go. */
    private Node build(SessionData.Heading h) {
        HeadingView old = headings.remove(h.id());
        if (old != null) {
            old.close();
        }
        HeadingView v = new HeadingView(h.id());
        headings.put(h.id(), v);
        return v.root;
    }

    // ------------------------------------------------------------------ a heading

    private final class HeadingView {

        final String id;
        final Node root;
        final Node name;
        /** Rename, and Remove while it has no items. */
        final IconButton more;
        final TextField nameField;
        final IconButton add;
        final Node top;
        final TextField field;
        final Keyed<SessionData.Item> rows;
        final Map<String, ItemView> items = new HashMap<>();
        final List<Subscription> presses = new ArrayList<>();
        SessionData.Heading now;

        HeadingView(String id) {
            this.id = id;
            // Named as the pane's own sections are, so a heading reads as one and not as an item.
            name = gui.text("").font(Type.MONO).textSize(Type.LABEL).textColor(gui.theme().color(Role.DIM))
                    .wordWrap(true).width(Length.grow(1f));
            add = new IconButton(gui, Icon.PLUS, "Add an item").size(Type.TARGET, Type.ICON);
            more = new IconButton(gui, Icon.MORE, "More").size(Type.TARGET, Type.ICON);
            nameField = new TextField(gui, "");
            nameField.node().width(Length.FILL).font(Type.UI).textSize(Type.CODE).visible(false);
            top = gui.row().width(Length.FILL).gap(Type.TIGHT).alignItems(AlignItems.CENTER)
                    .children(name, add.node(), more.node());
            Node list = gui.column().width(Length.FILL).alignItems(AlignItems.STRETCH);
            rows = list.keyed(SessionData.Item::id, this::build);
            field = new TextField(gui, "");
            field.node().width(Length.FILL).font(Type.UI).textSize(Type.CODE).visible(false);
            presses.add(Presses.submitted(gui, nameField, text -> {
                nameField.node().visible(false);
                top.visible(true);
                if (!text.isBlank() && !text.strip().equals(now.name())) {
                    send.test(Change.renameHeading(id, text));
                }
            }));
            presses.add(Presses.on(gui, add, () -> {
                field.node().visible(true);
                gui.focus(field.node());
            }));
            // Enter adds and leaves the field open for the next; Enter on nothing closes it.
            presses.add(Presses.submitted(gui, field, text -> {
                if (text.isBlank()) {
                    field.node().visible(false);
                } else if (send.test(Change.addItem(id, text))) {
                    field.text("");
                }
            }));
            root = gui.column().width(Length.FILL).alignItems(AlignItems.STRETCH)
                    .children(top, nameField.node(), list, field.node());
        }

        /** Show {@code h}, one of {@code all}: where it is among them says which way it can move. */
        void show(SessionData.Heading h, List<SessionData.Heading> all) {
            now = h;
            name.text(h.name());
            add.tip("Add an item to " + h.name());
            more.tip("Rename, move or remove " + h.name());
            int at = index(all, id, SessionData.Heading::id);
            // A line that cannot apply stays in the menu, greyed, so the menu does not change shape as things move.
            more.menu(Menu.builder()
                    .item(Icon.EDIT, "Rename", lists, new ListAction(ListAction.Op.RENAME, id, ""))
                    .item(Icon.ARROW_UP, "Move up", at > 0, lists, new ListAction(ListAction.Op.HEADING_UP, id, ""))
                    .item(Icon.ARROW_DOWN, "Move down", at < all.size() - 1, lists,
                            new ListAction(ListAction.Op.HEADING_DOWN, id, ""))
                    .separator()
                    .item(Icon.CLOSE, h.items().isEmpty() ? "Remove" : "Remove (take its items out first)",
                            h.items().isEmpty(), lists, new ListAction(ListAction.Op.REMOVE_HEADING, id, ""))
                    .build());
            List<SessionData.Item> is = h.items();
            rows.reconcile(is, (i, node) -> items.get(i.id()).show(i, index(is, i.id(), SessionData.Item::id),
                    is.size(), all));
        }

        /** Turn the name into a field to change it in. */
        void rename() {
            nameField.text(now.name());
            top.visible(false);
            nameField.node().visible(true);
            gui.focus(nameField.node());
        }

        void mark(int h, int had) {
            gui.landmark(Landmarks.data(h), root);
            gui.landmark(Landmarks.dataName(h), name);
            gui.landmark(Landmarks.dataMore(h), more.node());
            gui.landmark(Landmarks.dataNameField(h), nameField.node());
            gui.landmark(Landmarks.dataAdd(h), add.node());
            gui.landmark(Landmarks.dataField(h), field.node());
            List<SessionData.Item> is = now.items();
            for (int i = 0; i < Math.max(is.size(), had); i++) {
                if (i < is.size()) {
                    items.get(is.get(i).id()).mark(h, i + 1);
                } else {
                    clearItem(h, i + 1);
                }
            }
        }

        private Node build(SessionData.Item i) {
            ItemView old = items.remove(i.id());
            if (old != null) {
                old.close();
            }
            ItemView v = new ItemView(id, i.id());
            items.put(i.id(), v);
            return v.root;
        }

        void close() {
            presses.forEach(Subscription::close);
            items.values().forEach(ItemView::close);
        }
    }

    // ------------------------------------------------------------------ an item

    private final class ItemView {

        final Node root;
        final IconButton tick;
        final Node text;
        /** Edit, move and remove: the row's one button besides its tick, so the text keeps the width. */
        final IconButton more;
        final TextField field;
        final Node who;
        final List<Subscription> presses = new ArrayList<>();
        final String heading;
        final String id;
        SessionData.Item now;

        ItemView(String heading, String id) {
            this.heading = heading;
            this.id = id;
            tick = new IconButton(gui, Icon.CHECK, "Done").size(Type.TARGET, Type.ICON).toggle(true);
            // Plain wrapping text, edited from the row's menu as a heading is renamed from its own: a long item wraps
            // rather than running into the button beside it.
            text = gui.text("").font(Type.UI).textSize(Type.CODE).textColor(gui.theme().color(Role.INK))
                    .wordWrap(true).width(Length.FILL);
            field = new TextField(gui, "");
            field.node().width(Length.FILL).font(Type.UI).textSize(Type.CODE).visible(false);
            who = gui.text("added by the agent").font(Type.MONO).textSize(Type.LABEL)
                    .textColor(gui.theme().color(Role.DIM));
            // Its menu is declared as it is shown, since where it can move depends on where it is.
            more = new IconButton(gui, Icon.MORE, "More").size(Type.TARGET, Type.ICON)
                    .tip("Edit, move or remove this item");
            presses.add(Presses.on(gui, tick, () -> send.test(Change.tickItem(id, !now.done()))));
            presses.add(Presses.submitted(gui, field, t -> {
                field.node().visible(false);
                text.visible(true);
                if (!t.isBlank() && !t.strip().equals(now.text())) {
                    send.test(Change.editItem(id, t));
                }
            }));
            Node words = gui.column().width(Length.grow(1f)).alignItems(AlignItems.STRETCH)
                    .children(text, field.node(), who);
            // Who added it goes under the text, not beside it, so a long item never runs into it.
            root = gui.row().width(Length.FILL).gap(Type.TIGHT).alignItems(AlignItems.CENTER)
                    .children(tick.node(), words, more.node());
        }

        /** Turn the text into a field to change it in. */
        void edit() {
            field.text(now.text());
            text.visible(false);
            field.node().visible(true);
            gui.focus(field.node());
        }

        /** Show {@code i}, at {@code at} of {@code count} under its heading, which is one of {@code all}. */
        void show(SessionData.Item i, int at, int count, List<SessionData.Heading> all) {
            now = i;
            Menu.Builder to = Menu.builder();
            for (SessionData.Heading h : all) {
                if (!h.id().equals(heading)) {
                    to.item(h.name(), lists, new ListAction(ListAction.Op.ITEM_TO, heading, id, h.id()));
                }
            }
            more.menu(Menu.builder()
                    .item(Icon.EDIT, "Edit", lists, new ListAction(ListAction.Op.EDIT, heading, id))
                    .item(Icon.ARROW_UP, "Move up", at > 0, lists, new ListAction(ListAction.Op.ITEM_UP, heading, id))
                    .item(Icon.ARROW_DOWN, "Move down", at < count - 1, lists,
                            new ListAction(ListAction.Op.ITEM_DOWN, heading, id))
                    .submenu("Move to", to.build())
                    .separator()
                    .item(Icon.CLOSE, "Remove", lists, new ListAction(ListAction.Op.REMOVE_ITEM, heading, id))
                    .build());
            // Not done, the tick is drawn faint, so a list reads at a glance as what is left and what is done.
            tick.ink(i.done() ? Role.DIM : Role.FAINT);
            tick.on(i.done()).tip(i.done() ? "Done: press to mark it not done" : "Press to mark it done");
            text.text(i.text());
            who.text(i.by() == Author.FORK ? "added by the fork" : "added by the agent").visible(i.by() != Author.PERSON);
        }

        void mark(int h, int i) {
            gui.landmark(Landmarks.dataItem(h, i), root);
            gui.landmark(Landmarks.dataTick(h, i), tick.node());
            gui.landmark(Landmarks.dataText(h, i), text);
            gui.landmark(Landmarks.dataItemMore(h, i), more.node());
            gui.landmark(Landmarks.dataTextField(h, i), field.node());
        }

        void close() {
            presses.forEach(Subscription::close);
        }
    }

    private Node faint(String words) {
        return gui.text(words).font(Type.UI).textSize(Type.CODE).textColor(gui.theme().color(Role.FAINT))
                .wordWrap(true).width(Length.FILL);
    }
}
