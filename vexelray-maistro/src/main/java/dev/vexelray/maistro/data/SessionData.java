package dev.vexelray.maistro.data;

import dev.vexelray.maistro.author.Author;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * A session's data as it stands (docs/sessions.md, <i>Session data</i>): lists of short items, each under a heading,
 * folded from the log of every change made to them ({@code data.jsonl}). The host and every window fold with this same
 * code, so they agree on it by construction, as they do on the conversation.
 *
 * <h2>Versions, and whose change wins</h2>
 *
 * <p>The version is the number of changes applied. Each heading and item keeps the version that last changed it and
 * who made that change. A change of the agent's (or, later, the fork's) is made against a version, and is refused when
 * what it touches was changed since then by someone else: it never undoes what the person just did. The person's own
 * changes are never refused for that, since the person sees the lists as they are: the person's edits win.
 *
 * <h2>Undo</h2>
 *
 * <p>Each change applied is kept, with the changes that undo it, on a stack of at most {@link #UNDO_DEPTH}
 * ({@link #undoable}). An undo is those changes, made by the person, each naming the version it undoes: the first
 * applies only to the top of the stack, and takes it off ({@link #undoing} then); the rest of the same undo follow it
 * (a heading removed with its items is put back, then each item). Since everything after the top has been undone,
 * what an undo puts back is just as it was. The stack is folded from the log like the rest, so the window knows what
 * Undo would do without asking.
 *
 * @param headings the lists, in order
 * @param version  how many changes have been applied
 * @param undoable the changes that can be undone, the latest last
 * @param undoing  the one being undone, while the changes after an undo's first are still to come; null after any
 *                 other change
 */
public record SessionData(List<Heading> headings, long version, List<Step> undoable, Step undoing) {

    /** How many changes back Undo goes. */
    public static final int UNDO_DEPTH = 50;

    /** The most an item says, in characters: a line, not a document. */
    public static final int ITEM_MAX = 500;

    /** The most a heading's name says, in characters. */
    public static final int NAME_MAX = 60;

    /**
     * The lists a session starts with, before anything is changed: offered, and each renamed or removed at will. They
     * are the fold of an empty log, so a session that changes none writes nothing.
     */
    public static final SessionData START = new SessionData(List.of(
            start("objectives", "Objectives"),
            start("tasks", "Tasks"),
            start("requirements", "Requirements"),
            start("decisions", "Decisions"),
            start("open-questions", "Open questions")), 0);

    public SessionData {
        headings = List.copyOf(headings);
        undoable = List.copyOf(undoable);
    }

    /** Data with nothing to undo. */
    public SessionData(List<Heading> headings, long version) {
        this(headings, version, List.of(), null);
    }

    /**
     * A change that can be undone.
     *
     * @param version  the version it made
     * @param what     what it did, as the Undo line names it
     * @param by       who made it
     * @param inverses the changes that undo it, as asked for, in order: one, or for a heading removed with its items,
     *                 the heading and then each item
     * @param addedBy  for each item it removed, by id, who added it, so it is put back as theirs
     */
    public record Step(long version, String what, Author by, List<Change> inverses, Map<String, Author> addedBy) {

        public Step {
            inverses = List.copyOf(inverses);
            addedBy = Map.copyOf(addedBy);
        }
    }

    /** What Undo would undo now: the latest change not yet undone, if any is within {@link #UNDO_DEPTH}. */
    public Optional<Step> nextUndo() {
        return undoable.isEmpty() ? Optional.empty() : Optional.of(undoable.getLast());
    }

    private static Heading start(String id, String name) {
        return new Heading(id, name, List.of(), 0, Author.PERSON);
    }

    /**
     * A list, under its heading.
     *
     * @param changed   the version that last renamed or moved it (0 for one of {@link #START}'s, untouched)
     * @param changedBy who did
     */
    public record Heading(String id, String name, List<Item> items, long changed, Author changedBy) {

        public Heading {
            items = List.copyOf(items);
        }

        Heading with(List<Item> next) {
            return new Heading(id, name, next, changed, changedBy);
        }

        Heading touched(String newName, long version, Author by) {
            return new Heading(id, newName, items, version, by);
        }
    }

    /**
     * One item.
     *
     * @param by        who added it
     * @param changed   the version that last changed it
     * @param changedBy who did
     */
    public record Item(String id, String text, boolean done, Author by, long changed, Author changedBy) {

        Item touched(String newText, boolean newDone, long version, Author who) {
            return new Item(id, newText, newDone, by, version, who);
        }
    }

    /**
     * What a change came to.
     *
     * @param data    the data after it; this data, unchanged, when it was refused
     * @param change  the change as applied and kept, its id given and its text as kept; null when refused
     * @param refused why not, in a sentence; empty when it was applied
     */
    public record Applied(SessionData data, Change change, String refused) {

        public boolean ok() {
            return refused.isEmpty();
        }
    }

    /** The data the log {@code changes} folds to; a line that does not apply (a file edited by hand) is skipped. */
    public static SessionData fold(List<Change> changes) {
        SessionData d = START;
        for (Change c : changes) {
            d = d.apply(c).data();
        }
        return d;
    }

    /** Whether anything has been changed: a session whose data was changed is worth keeping. */
    public boolean changed() {
        return version > 0;
    }

    public Optional<Heading> heading(String id) {
        for (Heading h : headings) {
            if (h.id().equals(id)) {
                return Optional.of(h);
            }
        }
        return Optional.empty();
    }

    /** The heading item {@code id} is under. */
    public Optional<Heading> headingOf(String id) {
        for (Heading h : headings) {
            if (index(h.items(), id) >= 0) {
                return Optional.of(h);
            }
        }
        return Optional.empty();
    }

    /** Where item {@code id} is in {@code items}; -1 if it is not there. */
    static int index(List<Item> items, String id) {
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).id().equals(id)) {
                return i;
            }
        }
        return -1;
    }

    /** Where heading {@code id} is in {@code headings}; -1 if it is not there. */
    static int headingIndex(List<Heading> headings, String id) {
        for (int i = 0; i < headings.size(); i++) {
            if (headings.get(i).id().equals(id)) {
                return i;
            }
        }
        return -1;
    }

    /** The item {@code id}. */
    public Optional<Item> item(String id) {
        for (Heading h : headings) {
            for (Item i : h.items()) {
                if (i.id().equals(id)) {
                    return Optional.of(i);
                }
            }
        }
        return Optional.empty();
    }

    /**
     * The data as an agent is given it, once, as the start of what it knows when its process is started again
     * (docs/sessions.md, <i>How the main agent uses it</i>): each heading with its id, each item ticked or not with
     * its id, and the version, so a change can be made against it straight away.
     */
    public String prompt() {
        StringBuilder sb = new StringBuilder("The session's data, as Maistro keeps it, at version ").append(version)
                .append(". Read it again with the maistro-session tool data, and change it with change_data against ")
                .append("the version you read.");
        for (Heading h : headings) {
            sb.append("\n\n").append(h.name()).append(" (").append(h.id()).append(")");
            if (h.items().isEmpty()) {
                sb.append(": none yet");
            }
            for (Item i : h.items()) {
                sb.append("\n- [").append(i.done() ? 'x' : ' ').append("] ").append(i.text()).append(" (")
                        .append(i.id()).append(i.by() == Author.AGENT ? ", added by you" : "").append(")");
            }
        }
        return sb.toString();
    }

    /** {@code text} as an item or a name keeps it: one line, trimmed, at most {@code max} characters. */
    public static String line(String text, int max) {
        String one = text == null ? "" : text.strip().replaceAll("\\s*[\\r\\n]+\\s*", " ");
        return one.length() > max ? one.substring(0, max).strip() : one;
    }

    // ------------------------------------------------------------------ applying a change

    /** Apply {@code c}: the data after it and the change as kept, or why it was refused. */
    public Applied apply(Change c) {
        boolean first = c.undoes() != 0 && nextUndo().map(Step::version).orElse(0L) == c.undoes();
        boolean more = c.undoes() != 0 && undoing != null && undoing.version() == c.undoes();
        if (c.undoes() != 0 && !first && !more) {
            return refuse("Only the latest change not yet undone can be undone, and version " + c.undoes()
                    + " is not that.");
        }
        // An undo's changes are applied knowing what they undo, so an item comes back as the one who added it.
        SessionData base = first ? new SessionData(headings, version, undoable, undoable.getLast()) : this;
        Applied a = c.op().apply(base, c, version + 1);
        if (!a.ok()) {
            return a;
        }
        List<Step> steps = new ArrayList<>(undoable);
        Step now = null;
        if (first) {
            now = steps.removeLast();
        } else if (more) {
            now = undoing;
        } else {
            Change kept = a.change();
            Map<String, Author> addedBy = new HashMap<>();
            for (Heading h : headings) {
                for (Item i : h.items()) {
                    if (a.data().item(i.id()).isEmpty()) {
                        addedBy.put(i.id(), i.by());
                    }
                }
            }
            steps.add(new Step(version + 1, c.op().said(this, kept), kept.by(), c.op().inverses(this, kept),
                    addedBy));
            if (steps.size() > UNDO_DEPTH) {
                steps.removeFirst();
            }
        }
        SessionData after = a.data();
        return new Applied(new SessionData(after.headings(), after.version(), steps, now), a.change(), "");
    }

    Applied addItem(Change c, long next) {
        String text = line(c.text(), ITEM_MAX);
        if (text.isEmpty()) {
            return refuse("An item says something: its text is empty.");
        }
        Optional<Heading> under = heading(c.heading());
        if (under.isEmpty()) {
            return refuse(noHeading(c.heading()));
        }
        String id = c.id().isEmpty() ? "i" + next : c.id();
        if (item(id).isPresent() || heading(id).isPresent()) {
            return refuse("There is already something called " + id + ".");
        }
        Item made = new Item(id, text, false, c.by(), next, c.by());
        List<Item> items = new ArrayList<>(under.get().items());
        items.add(at(c.position(), items.size()), made);
        return made(replace(under.get().with(items)), c.withId(id).withText(text));
    }

    Applied changeItem(Change c, long next) {
        Optional<Item> found = item(c.id());
        if (found.isEmpty()) {
            return refuse(noItem(c.id()));
        }
        Item i = found.get();
        String stale = stale(c, "item " + i.id(), i.changed(), i.changedBy());
        if (!stale.isEmpty()) {
            return refuse(stale);
        }
        Item after;
        Change kept = c;
        if (c.op() == Change.Op.EDIT_ITEM) {
            String text = line(c.text(), ITEM_MAX);
            if (text.isEmpty()) {
                return refuse("An item says something: to take " + i.id() + " out, remove it.");
            }
            after = i.touched(text, i.done(), next, c.by());
            kept = c.withText(text);
        } else {
            after = i.touched(i.text(), c.done(), next, c.by());
        }
        return made(replaceItem(after), kept);
    }

    Applied removeItem(Change c, long next) {
        Optional<Item> found = item(c.id());
        if (found.isEmpty()) {
            return refuse(noItem(c.id()));
        }
        Item i = found.get();
        String stale = stale(c, "item " + i.id(), i.changed(), i.changedBy());
        if (!stale.isEmpty()) {
            return refuse(stale);
        }
        List<Heading> after = new ArrayList<>();
        for (Heading h : headings) {
            List<Item> items = new ArrayList<>(h.items());
            items.removeIf(x -> x.id().equals(i.id()));
            after.add(h.with(items));
        }
        return made(after, c);
    }

    Applied moveItem(Change c, long next) {
        Optional<Item> found = item(c.id());
        if (found.isEmpty()) {
            return refuse(noItem(c.id()));
        }
        if (heading(c.heading()).isEmpty()) {
            return refuse(noHeading(c.heading()));
        }
        Item i = found.get();
        String stale = stale(c, "item " + i.id(), i.changed(), i.changedBy());
        if (!stale.isEmpty()) {
            return refuse(stale);
        }
        Item moved = i.touched(i.text(), i.done(), next, c.by());
        List<Heading> after = new ArrayList<>();
        for (Heading h : headings) {
            List<Item> items = new ArrayList<>(h.items());
            items.removeIf(x -> x.id().equals(i.id()));
            if (h.id().equals(c.heading())) {
                items.add(at(c.position(), items.size()), moved);
            }
            after.add(h.with(items));
        }
        return made(after, c);
    }

    Applied restoreItem(Change c, long next) {
        String text = line(c.text(), ITEM_MAX);
        if (text.isEmpty()) {
            return refuse("An item says something: its text is empty.");
        }
        Optional<Heading> under = heading(c.heading());
        if (under.isEmpty()) {
            return refuse(noHeading(c.heading()));
        }
        if (item(c.id()).isPresent() || heading(c.id()).isPresent()) {
            return refuse("There is already something called " + c.id() + ".");
        }
        // Put back as the one who added it, when this undoes its removal.
        Author added = c.undoes() != 0 && undoing != null ? undoing.addedBy().getOrDefault(c.id(), c.by()) : c.by();
        Item back = new Item(c.id(), text, c.done(), added, next, c.by());
        List<Item> items = new ArrayList<>(under.get().items());
        items.add(at(c.position(), items.size()), back);
        return made(replace(under.get().with(items)), c.withText(text));
    }

    Applied restoreHeading(Change c, long next) {
        String name = line(c.text(), NAME_MAX);
        String clash = nameProblem(name, "");
        if (!clash.isEmpty()) {
            return refuse(clash);
        }
        if (item(c.id()).isPresent() || heading(c.id()).isPresent()) {
            return refuse("There is already something called " + c.id() + ".");
        }
        List<Heading> after = new ArrayList<>(headings);
        after.add(at(c.position(), after.size()), new Heading(c.id(), name, List.of(), next, c.by()));
        return made(after, c.withText(name));
    }

    Applied addHeading(Change c, long next) {
        String name = line(c.text(), NAME_MAX);
        String clash = nameProblem(name, "");
        if (!clash.isEmpty()) {
            return refuse(clash);
        }
        String id = c.id().isEmpty() ? "h" + next : c.id();
        if (item(id).isPresent() || heading(id).isPresent()) {
            return refuse("There is already something called " + id + ".");
        }
        List<Heading> after = new ArrayList<>(headings);
        after.add(at(c.position(), after.size()), new Heading(id, name, List.of(), next, c.by()));
        return made(after, c.withId(id).withText(name));
    }

    Applied renameHeading(Change c, long next) {
        Optional<Heading> found = heading(c.id());
        if (found.isEmpty()) {
            return refuse(noHeading(c.id()));
        }
        Heading h = found.get();
        String stale = stale(c, "heading " + h.name(), h.changed(), h.changedBy());
        if (!stale.isEmpty()) {
            return refuse(stale);
        }
        String name = line(c.text(), NAME_MAX);
        String clash = nameProblem(name, h.id());
        if (!clash.isEmpty()) {
            return refuse(clash);
        }
        return made(replace(h.touched(name, next, c.by())), c.withText(name));
    }

    Applied removeHeading(Change c, long next) {
        Optional<Heading> found = heading(c.id());
        if (found.isEmpty()) {
            return refuse(noHeading(c.id()));
        }
        Heading h = found.get();
        String stale = stale(c, "heading " + h.name(), h.changed(), h.changedBy());
        // Its items go with it, so the agent may not take one someone else changed since, any more than on its own.
        for (Item i : h.items()) {
            if (stale.isEmpty()) {
                stale = stale(c, "item " + i.id() + " under " + h.name(), i.changed(), i.changedBy());
            }
        }
        if (!stale.isEmpty()) {
            return refuse(stale);
        }
        List<Heading> after = new ArrayList<>(headings);
        after.removeIf(x -> x.id().equals(h.id()));
        return made(after, c);
    }

    Applied moveHeading(Change c, long next) {
        Optional<Heading> found = heading(c.id());
        if (found.isEmpty()) {
            return refuse(noHeading(c.id()));
        }
        Heading h = found.get();
        String stale = stale(c, "heading " + h.name(), h.changed(), h.changedBy());
        if (!stale.isEmpty()) {
            return refuse(stale);
        }
        List<Heading> after = new ArrayList<>(headings);
        after.removeIf(x -> x.id().equals(h.id()));
        after.add(at(c.position(), after.size()), h.touched(h.name(), next, c.by()));
        return made(after, c);
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Why {@code c} may not change {@code what}, last changed at {@code changed} by {@code changedBy}: someone else
     * changed it after the version {@code c} was made against. Empty when it may; always for the person's own.
     */
    private static String stale(Change c, String what, long changed, Author changedBy) {
        if (c.by() == Author.PERSON || changed <= c.against() || changedBy == c.by()) {
            return "";
        }
        return "The " + changedBy.label() + " changed " + what + " at version " + changed + ", after version "
                + c.against() + " this change was made against. Read the data again and decide afresh.";
    }

    private String nameProblem(String name, String self) {
        if (name.isEmpty()) {
            return "A heading has a name: it is empty.";
        }
        for (Heading h : headings) {
            if (!h.id().equals(self) && h.name().toLowerCase(Locale.ROOT).equals(name.toLowerCase(Locale.ROOT))) {
                return "There is already a heading called " + h.name() + ".";
            }
        }
        return "";
    }

    private String noItem(String id) {
        return "There is no item " + id + ".";
    }

    private String noHeading(String id) {
        List<String> ids = new ArrayList<>();
        for (Heading h : headings) {
            ids.add(h.id());
        }
        return "There is no heading " + id + "; the headings are " + String.join(", ", ids) + ".";
    }

    private static int at(int position, int size) {
        return position < 0 || position > size ? size : position;
    }

    private List<Heading> replace(Heading h) {
        List<Heading> next = new ArrayList<>(headings.size());
        for (Heading x : headings) {
            next.add(x.id().equals(h.id()) ? h : x);
        }
        return next;
    }

    private List<Heading> replaceItem(Item i) {
        List<Heading> next = new ArrayList<>(headings.size());
        for (Heading h : headings) {
            List<Item> items = new ArrayList<>(h.items().size());
            for (Item x : h.items()) {
                items.add(x.id().equals(i.id()) ? i : x);
            }
            next.add(h.with(items));
        }
        return next;
    }

    private Applied made(List<Heading> next, Change kept) {
        return new Applied(new SessionData(next, version + 1, undoable, undoing), kept, "");
    }

    private Applied refuse(String why) {
        return new Applied(this, null, why);
    }
}
