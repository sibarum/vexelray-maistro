package dev.vexelray.maistro.data;

import dev.vexelray.maistro.assets.Asset;

import java.util.Optional;

/**
 * One change to a session's data (docs/sessions.md, <i>Session data</i>): a line of {@code data.jsonl}, as asked for
 * and, once applied, as kept. Which fields count depends on the {@link Op}; the rest are empty.
 *
 * @param op       what it does
 * @param id       the item or heading it changes; for an add, the one it made (empty when asked, given when applied)
 * @param heading  for {@link Op#ADD_ITEM} and {@link Op#MOVE_ITEM}, the heading the item goes under
 * @param text     an item's text, or a heading's name
 * @param done     for {@link Op#TICK_ITEM}, whether the item is done
 * @param position where it goes among its siblings, from 0; {@link #END} for last
 * @param by       who made it
 * @param against  the version of the data it was made against: a change of the agent's touching what someone else
 *                 has changed since then is refused
 * @param at       when it was made, in epoch milliseconds
 */
public record Change(Op op, String id, String heading, String text, boolean done, int position, Asset.By by,
                     long against, long at) {

    /** A position past the last: the end of the list. */
    public static final int END = -1;

    public Change {
        id = id == null ? "" : id;
        heading = heading == null ? "" : heading;
        text = text == null ? "" : text;
        by = by == null ? Asset.By.PERSON : by;
    }

    /** What a change does. Items are changed by their id, and so are headings. */
    public enum Op {
        ADD_ITEM("add_item") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.addItem(c, next);
            }
        },
        EDIT_ITEM("edit_item") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.changeItem(c, next);
            }
        },
        TICK_ITEM("tick_item") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.changeItem(c, next);
            }
        },
        REMOVE_ITEM("remove_item") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.removeItem(c, next);
            }
        },
        MOVE_ITEM("move_item") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.moveItem(c, next);
            }
        },
        ADD_HEADING("add_heading") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.addHeading(c, next);
            }
        },
        RENAME_HEADING("rename_heading") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.renameHeading(c, next);
            }
        },
        REMOVE_HEADING("remove_heading") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.removeHeading(c, next);
            }
        },
        MOVE_HEADING("move_heading") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.moveHeading(c, next);
            }
        };

        private final String label;

        Op(String label) {
            this.label = label;
        }

        /** As it is written in the log and on the wire. */
        public String label() {
            return label;
        }

        /** Whether it makes something, so is given an id as it is applied. */
        public boolean adds() {
            return this == ADD_ITEM || this == ADD_HEADING;
        }

        /** The op written {@code label}; empty for one this build does not know. */
        /** Apply a change of this kind to {@code d}, as its version {@code next}. */
        abstract SessionData.Applied apply(SessionData d, Change c, long next);

        public static Optional<Op> named(String label) {
            for (Op o : values()) {
                if (o.label.equals(label)) {
                    return Optional.of(o);
                }
            }
            return Optional.empty();
        }
    }

    // ------------------------------------------------------------------ as the person asks for them

    public static Change addItem(String heading, String text) {
        return asked(Op.ADD_ITEM, "", heading, text, false, END);
    }

    public static Change editItem(String id, String text) {
        return asked(Op.EDIT_ITEM, id, "", text, false, END);
    }

    public static Change tickItem(String id, boolean done) {
        return asked(Op.TICK_ITEM, id, "", "", done, END);
    }

    public static Change removeItem(String id) {
        return asked(Op.REMOVE_ITEM, id, "", "", false, END);
    }

    public static Change moveItem(String id, String heading, int position) {
        return asked(Op.MOVE_ITEM, id, heading, "", false, position);
    }

    public static Change addHeading(String name, int position) {
        return asked(Op.ADD_HEADING, "", "", name, false, position);
    }

    public static Change renameHeading(String id, String name) {
        return asked(Op.RENAME_HEADING, id, "", name, false, END);
    }

    public static Change removeHeading(String id) {
        return asked(Op.REMOVE_HEADING, id, "", "", false, END);
    }

    public static Change moveHeading(String id, int position) {
        return asked(Op.MOVE_HEADING, id, "", "", false, position);
    }

    private static Change asked(Op op, String id, String heading, String text, boolean done, int position) {
        return new Change(op, id, heading, text, done, position, Asset.By.PERSON, 0, 0);
    }

    /** This change made by {@code by}, against version {@code against}, at {@code at}. */
    public Change madeBy(Asset.By by, long against, long at) {
        return new Change(op, id, heading, text, done, position, by, against, at);
    }

    /** This change, giving what it adds the id {@code made}. */
    Change withId(String made) {
        return new Change(op, made, heading, text, done, position, by, against, at);
    }

    /** This change with its text as it is kept. */
    Change withText(String kept) {
        return new Change(op, id, heading, kept, done, position, by, against, at);
    }
}
