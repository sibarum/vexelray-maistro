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
 */
record ListAction(Op op, String heading, String item) {

    static final Topic<ListAction> TOPIC = Topic.edge(ListAction.class);

    ListAction {
        item = item == null ? "" : item;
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
        };

        abstract void on(DataPane pane, ListAction a);
    }
}
