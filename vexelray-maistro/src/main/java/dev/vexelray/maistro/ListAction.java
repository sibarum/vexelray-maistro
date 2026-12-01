package dev.vexelray.maistro;

import sibarum.atchung.Topic;

/**
 * A line chosen from a list row's menu in the context pane (its ⋯ button), heard by {@link Screen} on the GUI thread and
 * done by {@link DataPane}. A menu line sends a message rather than running a callback, as a chord does
 * ({@link Intent}), so this is that message.
 *
 * @param op      what was chosen
 * @param heading the heading's id: the one chosen for, or the one its item is under
 * @param item    the item's id; empty for a heading's own line
 * @param to      for {@link Op#ITEM_TO}, the heading it goes to; empty otherwise
 */
record ListAction(Op op, String heading, String item, String to) {

    static final Topic<ListAction> TOPIC = Topic.edge(ListAction.class);

    ListAction {
        item = item == null ? "" : item;
        to = to == null ? "" : to;
    }

    /** A line that goes nowhere else. */
    ListAction(Op op, String heading, String item) {
        this(op, heading, item, "");
    }

    /** Each line is a method on the pane, so there is no switch to keep in step with this list. */
    enum Op {
        /** Turn the heading's name into a field to change it in. */
        RENAME {
            @Override
            void on(DataPane pane, ListAction a) {
                pane.rename(a.heading());
            }
        },
        /** Take the heading out; offered only while it has no items. */
        REMOVE_HEADING {
            @Override
            void on(DataPane pane, ListAction a) {
                pane.removeHeading(a.heading());
            }
        },
        /** Turn the item's text into a field to change it in. */
        EDIT {
            @Override
            void on(DataPane pane, ListAction a) {
                pane.edit(a.heading(), a.item());
            }
        },
        /** Take the item out. */
        REMOVE_ITEM {
            @Override
            void on(DataPane pane, ListAction a) {
                pane.removeItem(a.item());
            }
        },
        /** One place up its heading's list. */
        ITEM_UP {
            @Override
            void on(DataPane pane, ListAction a) {
                pane.moveItem(a.item(), -1);
            }
        },
        /** One place down its heading's list. */
        ITEM_DOWN {
            @Override
            void on(DataPane pane, ListAction a) {
                pane.moveItem(a.item(), 1);
            }
        },
        /** To the end of another heading's list. */
        ITEM_TO {
            @Override
            void on(DataPane pane, ListAction a) {
                pane.moveItemTo(a.item(), a.to());
            }
        },
        /** One place up the headings. */
        HEADING_UP {
            @Override
            void on(DataPane pane, ListAction a) {
                pane.moveHeading(a.heading(), -1);
            }
        },
        /** One place down the headings. */
        HEADING_DOWN {
            @Override
            void on(DataPane pane, ListAction a) {
                pane.moveHeading(a.heading(), 1);
            }
        };

        abstract void on(DataPane pane, ListAction a);
    }
}
