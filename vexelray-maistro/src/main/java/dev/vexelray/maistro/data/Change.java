package dev.vexelray.maistro.data;

import dev.vexelray.maistro.author.Author;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * One change to a session's data (docs/sessions.md, <i>Session data</i>): a line of {@code data.jsonl}, as asked for
 * and, once applied, as kept. Which fields count depends on the {@link Op}; the rest are empty.
 *
 * @param op       what it does
 * @param id       the item or heading it changes; for an add, the one it made (empty when asked, given when applied)
 * @param heading  for {@link Op#ADD_ITEM}, {@link Op#MOVE_ITEM} and {@link Op#RESTORE_ITEM}, the heading the item goes
 *                 under
 * @param text     an item's text, or a heading's name
 * @param done     for {@link Op#TICK_ITEM} and {@link Op#RESTORE_ITEM}, whether the item is done
 * @param position where it goes among its siblings, from 0; {@link #END} for last
 * @param by       who made it
 * @param against  the version of the data it was made against: a change of the agent's touching what someone else
 *                 has changed since then is refused
 * @param at       when it was made, in epoch milliseconds
 * @param undoes   for an undo, the version of the change it undoes ({@link SessionData#nextUndo}); 0 for any other
 */
public record Change(Op op, String id, String heading, String text, boolean done, int position, Author by,
                     long against, long at, long undoes) {

    /** A position past the last: the end of the list. */
    public static final int END = -1;

    public Change {
        id = id == null ? "" : id;
        heading = heading == null ? "" : heading;
        text = text == null ? "" : text;
        by = by == null ? Author.PERSON : by;
    }

    /** A change that undoes nothing. */
    public Change(Op op, String id, String heading, String text, boolean done, int position, Author by, long against,
                  long at) {
        this(op, id, heading, text, done, position, by, against, at, 0);
    }

    /**
     * What a change does. Items are changed by their id, and so are headings. Each kind says how it is applied, what
     * undoes it, and how the Undo line names it, so there is no switch to keep in step with this list.
     */
    public enum Op {
        ADD_ITEM("add_item") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.addItem(c, next);
            }

            @Override
            Change inverse(SessionData before, Change kept) {
                return removeItem(kept.id());
            }

            @Override
            String said(SessionData before, Change kept) {
                return "added " + quoted(kept.text());
            }
        },
        EDIT_ITEM("edit_item") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.changeItem(c, next);
            }

            @Override
            Change inverse(SessionData before, Change kept) {
                return editItem(kept.id(), before.item(kept.id()).map(SessionData.Item::text).orElse(""));
            }

            @Override
            String said(SessionData before, Change kept) {
                return "edited " + quoted(kept.text());
            }
        },
        TICK_ITEM("tick_item") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.changeItem(c, next);
            }

            @Override
            Change inverse(SessionData before, Change kept) {
                return tickItem(kept.id(), before.item(kept.id()).map(SessionData.Item::done).orElse(false));
            }

            @Override
            String said(SessionData before, Change kept) {
                return (kept.done() ? "ticked " : "unticked ") + quoted(itemText(before, kept.id()));
            }
        },
        REMOVE_ITEM("remove_item") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.removeItem(c, next);
            }

            @Override
            Change inverse(SessionData before, Change kept) {
                SessionData.Heading under = before.headingOf(kept.id()).orElseThrow();
                SessionData.Item i = before.item(kept.id()).orElseThrow();
                return restoreItem(i.id(), under.id(), i.text(), i.done(), SessionData.index(under.items(), i.id()));
            }

            @Override
            String said(SessionData before, Change kept) {
                return "removed " + quoted(itemText(before, kept.id()));
            }
        },
        MOVE_ITEM("move_item") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.moveItem(c, next);
            }

            @Override
            Change inverse(SessionData before, Change kept) {
                SessionData.Heading under = before.headingOf(kept.id()).orElseThrow();
                return moveItem(kept.id(), under.id(), SessionData.index(under.items(), kept.id()));
            }

            @Override
            String said(SessionData before, Change kept) {
                return "moved " + quoted(itemText(before, kept.id()));
            }
        },
        ADD_HEADING("add_heading") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.addHeading(c, next);
            }

            @Override
            Change inverse(SessionData before, Change kept) {
                return removeHeading(kept.id());
            }

            @Override
            String said(SessionData before, Change kept) {
                return "added the heading " + kept.text();
            }
        },
        RENAME_HEADING("rename_heading") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.renameHeading(c, next);
            }

            @Override
            Change inverse(SessionData before, Change kept) {
                return renameHeading(kept.id(), headingName(before, kept.id()));
            }

            @Override
            String said(SessionData before, Change kept) {
                return "renamed " + headingName(before, kept.id()) + " to " + kept.text();
            }
        },
        REMOVE_HEADING("remove_heading") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.removeHeading(c, next);
            }

            @Override
            Change inverse(SessionData before, Change kept) {
                return restoreHeading(kept.id(), headingName(before, kept.id()),
                        SessionData.headingIndex(before.headings(), kept.id()));
            }

            @Override
            List<Change> inverses(SessionData before, Change kept) {
                List<Change> out = new ArrayList<>(List.of(inverse(before, kept)));
                List<SessionData.Item> items = before.heading(kept.id()).map(SessionData.Heading::items).orElse(List.of());
                for (int n = 0; n < items.size(); n++) {
                    SessionData.Item i = items.get(n);
                    out.add(restoreItem(i.id(), kept.id(), i.text(), i.done(), n));
                }
                return out;
            }

            @Override
            String said(SessionData before, Change kept) {
                return "removed the heading " + headingName(before, kept.id()) + withItems(before, kept.id());
            }
        },
        MOVE_HEADING("move_heading") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.moveHeading(c, next);
            }

            @Override
            Change inverse(SessionData before, Change kept) {
                return moveHeading(kept.id(), SessionData.headingIndex(before.headings(), kept.id()));
            }

            @Override
            String said(SessionData before, Change kept) {
                return "moved the heading " + headingName(before, kept.id());
            }
        },
        /** An item put back as it was before it was removed: its id, its heading, its place, its text and tick. */
        RESTORE_ITEM("restore_item") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.restoreItem(c, next);
            }

            @Override
            Change inverse(SessionData before, Change kept) {
                return removeItem(kept.id());
            }

            @Override
            String said(SessionData before, Change kept) {
                return "put back " + quoted(kept.text());
            }

            @Override
            public boolean asked() {
                return false;
            }
        },
        /** A heading put back, empty as it was when it was removed, with its id and in its place. */
        RESTORE_HEADING("restore_heading") {
            @Override
            SessionData.Applied apply(SessionData d, Change c, long next) {
                return d.restoreHeading(c, next);
            }

            @Override
            Change inverse(SessionData before, Change kept) {
                return removeHeading(kept.id());
            }

            @Override
            String said(SessionData before, Change kept) {
                return "put back the heading " + kept.text();
            }

            @Override
            public boolean asked() {
                return false;
            }
        };

        /** How much of an item's text the Undo line quotes. */
        private static final int SAID_MAX = 40;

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

        /**
         * Whether anyone may ask for it: true but for the restores, which only an undo makes, since only an undo knows
         * what was there. The agent's tool offers only these.
         */
        public boolean asked() {
            return true;
        }

        /** Apply a change of this kind to {@code d}, as its version {@code next}. */
        abstract SessionData.Applied apply(SessionData d, Change c, long next);

        /** The change that puts {@code before} back, once {@code kept} has been applied to it. */
        abstract Change inverse(SessionData before, Change kept);

        /**
         * Every change that puts {@code before} back, in order: {@link #inverse}, and for a heading removed with its
         * items, each item after it.
         */
        List<Change> inverses(SessionData before, Change kept) {
            return List.of(inverse(before, kept));
        }

        /** What {@code kept}, applied to {@code before}, did, as the Undo line names it: "removed "Fix the build"". */
        abstract String said(SessionData before, Change kept);

        /** The op written {@code label}; empty for one this build does not know. */
        public static Optional<Op> named(String label) {
            for (Op o : values()) {
                if (o.label.equals(label)) {
                    return Optional.of(o);
                }
            }
            return Optional.empty();
        }

        private static String itemText(SessionData d, String id) {
            return d.item(id).map(SessionData.Item::text).orElse(id);
        }

        private static String headingName(SessionData d, String id) {
            return d.heading(id).map(SessionData.Heading::name).orElse(id);
        }

        private static String withItems(SessionData d, String heading) {
            int n = d.heading(heading).map(h -> h.items().size()).orElse(0);
            return n == 0 ? "" : n == 1 ? " and its item" : " and its " + n + " items";
        }

        private static String quoted(String text) {
            return "\"" + (text.length() > SAID_MAX ? text.substring(0, SAID_MAX).strip() + "…" : text) + "\"";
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

    /** Item {@code id} back under {@code heading} at {@code position}, saying {@code text}, ticked or not. */
    public static Change restoreItem(String id, String heading, String text, boolean done, int position) {
        return asked(Op.RESTORE_ITEM, id, heading, text, done, position);
    }

    /** Heading {@code id} back, empty, called {@code name}, at {@code position}. */
    public static Change restoreHeading(String id, String name, int position) {
        return asked(Op.RESTORE_HEADING, id, "", name, false, position);
    }

    private static Change asked(Op op, String id, String heading, String text, boolean done, int position) {
        return new Change(op, id, heading, text, done, position, Author.PERSON, 0, 0);
    }

    /** This change made by {@code by}, against version {@code against}, at {@code at}. */
    public Change madeBy(Author by, long against, long at) {
        return new Change(op, id, heading, text, done, position, by, against, at, undoes);
    }

    /** This change as the undo of the one made at version {@code version}. */
    public Change undoing(long version) {
        return new Change(op, id, heading, text, done, position, by, against, at, version);
    }

    /** This change, giving what it adds the id {@code made}. */
    Change withId(String made) {
        return new Change(op, made, heading, text, done, position, by, against, at, undoes);
    }

    /** This change with its text as it is kept. */
    Change withText(String kept) {
        return new Change(op, id, heading, kept, done, position, by, against, at, undoes);
    }
}
