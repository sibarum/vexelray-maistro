package dev.vexelray.maistro.data;

import dev.vexelray.maistro.author.Author;
import dev.vexelray.maistro.agent.Json;
import dev.vexelray.maistro.session.SessionCodec;
import dev.vexelray.maistro.session.SessionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A session's data as a fold of its changes, who wins, and its log on disk (docs/sessions.md, <i>Session data</i>). */
class SessionDataTest {

    @TempDir
    Path dir;

    /** Every change applied, as kept, so a test can fold them again. */
    private final List<Change> kept = new ArrayList<>();

    private SessionData ok(SessionData d, Change c) {
        SessionData.Applied a = d.apply(c);
        assertTrue(a.ok(), a.refused());
        kept.add(a.change());
        return a.data();
    }

    private static String refused(SessionData d, Change c) {
        SessionData.Applied a = d.apply(c);
        assertFalse(a.ok(), "applied, though it should not have been: " + c);
        assertTrue(a.data() == d, "a refusal changes nothing");
        return a.refused();
    }

    private static Change agent(Change c, long against) {
        return c.madeBy(Author.AGENT, against, 0);
    }

    private static List<String> texts(SessionData d, String heading) {
        return d.heading(heading).orElseThrow().items().stream().map(SessionData.Item::text).toList();
    }

    @Test
    void aSessionStartsWithFiveEmptyHeadingsAndNothingToKeep() {
        assertEquals(List.of("Objectives", "Tasks", "Requirements", "Decisions", "Open questions"),
                SessionData.START.headings().stream().map(SessionData.Heading::name).toList());
        assertFalse(SessionData.START.changed());
        assertFalse(SessionState.startingAt(1).worthKeeping());
        assertTrue(SessionState.startingAt(1).withData(d -> ok(d, Change.addItem("tasks", "x"))).worthKeeping(),
                "a list changed is worth keeping, though nothing was said");
    }

    @Test
    void itemsAreAddedEditedTickedMovedAndTakenOut() {
        SessionData d = ok(SessionData.START, Change.addItem("tasks", "  Fix the\n build "));
        String fix = d.heading("tasks").orElseThrow().items().getFirst().id();
        assertEquals("i1", fix, "named by the version that made it");
        assertEquals(List.of("Fix the build"), texts(d, "tasks"), "one line, trimmed");
        d = ok(d, Change.addItem("tasks", "Write the tests"));
        d = ok(d, Change.moveItem(fix, "tasks", Change.END));
        assertEquals(List.of("Write the tests", "Fix the build"), texts(d, "tasks"));
        d = ok(d, Change.tickItem(fix, true));
        d = ok(d, Change.editItem(fix, "Fix the release build"));
        SessionData.Item i = d.item(fix).orElseThrow();
        assertTrue(i.done(), "an edit keeps the tick");
        assertEquals("Fix the release build", i.text());
        d = ok(d, Change.moveItem(fix, "decisions", 0));
        assertEquals(List.of("Fix the release build"), texts(d, "decisions"));
        d = ok(d, Change.removeItem(fix));
        assertTrue(d.item(fix).isEmpty());
        assertEquals(7, d.version());
        assertEquals(d, SessionData.fold(kept), "the data is its changes folded");
    }

    @Test
    void headingsAreAddedRenamedMovedAndTakenOutWithTheirItems() {
        SessionData d = ok(SessionData.START, Change.addHeading("Risks", 0));
        String risks = d.headings().getFirst().id();
        assertEquals("Risks", d.headings().getFirst().name());
        assertTrue(refused(d, Change.addHeading("risks", Change.END)).contains("already a heading called Risks"));
        d = ok(d, Change.renameHeading(risks, "Known risks"));
        d = ok(d, Change.moveHeading(risks, Change.END));
        assertEquals("Known risks", d.headings().getLast().name());
        d = ok(d, Change.addItem(risks, "The disk fills"));
        String disk = d.heading(risks).orElseThrow().items().getFirst().id();
        d = ok(d, Change.removeHeading(risks));
        assertTrue(d.item(disk).isEmpty(), "its items go with it");
        d = ok(d, Change.removeHeading("open-questions"));
        assertEquals(4, d.headings().size(), "one of the five offered at first, taken out like any other");
        assertEquals(d, SessionData.fold(kept));
    }

    @Test
    void whatCannotBeDoneIsRefusedSayingWhy() {
        SessionData d = SessionData.START;
        assertTrue(refused(d, Change.addItem("tasks", "  ")).contains("empty"));
        assertTrue(refused(d, Change.addItem("nowhere", "x")).startsWith("There is no heading nowhere"));
        assertTrue(refused(d, Change.tickItem("i9", true)).startsWith("There is no item i9"));
        assertTrue(refused(d, Change.renameHeading("tasks", "Objectives")).contains("already a heading"));
        assertEquals(SessionData.ITEM_MAX,
                ok(d, Change.addItem("tasks", "x".repeat(900))).item("i1").orElseThrow().text().length());
    }

    @Test
    void theAgentsChangeToWhatThePersonChangedSinceIsRefusedButThePersonsAlwaysGoes() {
        SessionData d = ok(SessionData.START, agent(Change.addItem("tasks", "Fix the build"), 0));
        String fix = "i1";
        d = ok(d, Change.editItem(fix, "Fix the build on Linux"));
        String why = refused(d, agent(Change.tickItem(fix, true), 1));
        assertTrue(why.startsWith("The person changed item i1 at version 2, after version 1"), why);
        d = ok(d, agent(Change.tickItem(fix, true), 2));
        assertTrue(d.item(fix).orElseThrow().done(), "made against what it saw, it goes");
        d = ok(d, agent(Change.editItem(fix, "Fix both builds"), 2));
        assertEquals("Fix both builds", d.item(fix).orElseThrow().text(), "its own later change is not in its way");
        d = ok(d, Change.editItem(fix, "Fix every build").madeBy(Author.PERSON, 0, 0));
        assertEquals("Fix every build", d.item(fix).orElseThrow().text(), "the person's edits win");
    }

    @Test
    void theLogIsKeptLineByLineAndALineThatDoesNotReadIsSkipped() throws Exception {
        DataFile file = DataFile.in(dir);
        assertEquals(List.of(), file.read(), "none yet");
        SessionData d = ok(SessionData.START, Change.addItem("tasks", "Fix the build"));
        d = ok(d, agent(Change.tickItem("i1", true), 1));
        for (Change c : kept) {
            file.append(c);
        }
        Files.writeString(dir.resolve(DataFile.FILE), "{\"op\":\"teleport\"}\nnot json\n",
                java.nio.file.StandardOpenOption.APPEND);
        assertEquals(kept, file.read());
        assertEquals(d, SessionData.fold(file.read()));
        assertEquals(List.of(), DataFile.NONE.read());
    }

    /** The lists as they read: each heading's id and name, each item's id, text, tick and who added it. */
    private static List<String> shape(SessionData d) {
        List<String> out = new ArrayList<>();
        for (SessionData.Heading h : d.headings()) {
            out.add(h.id() + " " + h.name());
            for (SessionData.Item i : h.items()) {
                out.add("  " + i.id() + " " + i.text() + (i.done() ? " [x]" : " [ ]") + " by " + i.by().label());
            }
        }
        return out;
    }

    /** {@code d} with what Undo names undone, as the host makes it. */
    private SessionData undo(SessionData d) {
        SessionData.Step s = d.nextUndo().orElseThrow();
        for (Change c : s.inverses()) {
            d = ok(d, c.undoing(s.version()).madeBy(Author.PERSON, d.version(), 0));
        }
        return d;
    }

    @Test
    void eachKindOfChangeIsUndoneLatestFirstBackToHowItWas() {
        List<List<String>> before = new ArrayList<>();
        List<String> said = new ArrayList<>();
        SessionData d = SessionData.START;
        Change[] steps = {
                agent(Change.addItem("tasks", "Fix the build"), 0),
                Change.addItem("tasks", "Write the tests"),
                Change.editItem("i1", "Fix the release build"),
                Change.tickItem("i1", true),
                Change.moveItem("i1", "tasks", Change.END),
                Change.moveItem("i2", "decisions", 0),
                Change.addHeading("Risks", 1),
                Change.renameHeading("tasks", "To do"),
                Change.moveHeading("decisions", 0),
                Change.removeItem("i2"),
                Change.removeItem("i1"),
                Change.removeHeading("open-questions"),
        };
        for (Change c : steps) {
            before.add(shape(d));
            d = ok(d, c);
            said.add(d.nextUndo().orElseThrow().what());
        }
        assertEquals(List.of("added \"Fix the build\"", "added \"Write the tests\"", "edited \"Fix the release build\"",
                "ticked \"Fix the release build\"", "moved \"Fix the release build\"", "moved \"Write the tests\"",
                "added the heading Risks", "renamed Tasks to To do", "moved the heading Decisions",
                "removed \"Write the tests\"", "removed \"Fix the release build\"",
                "removed the heading Open questions"), said);
        assertEquals(Author.AGENT, d.undoable().getFirst().by(), "whose it was, so the line can say");
        for (int n = steps.length - 1; n >= 0; n--) {
            d = undo(d);
            assertEquals(before.get(n), shape(d), "undoing step " + (n + 1) + ", " + said.get(n));
            if (n == 10) {
                assertEquals(Author.AGENT, d.item("i1").orElseThrow().by(), "put back as the one who added it");
            }
        }
        assertTrue(d.nextUndo().isEmpty(), "nothing left to undo");
        assertEquals(shape(SessionData.START), shape(d));
        assertEquals(2 * steps.length, d.version(), "an undo is a change like any other: the log only grows");
        assertEquals(d, SessionData.fold(kept), "undos fold from the log like the rest, the stack with them");
        for (Change c : kept) {
            assertEquals(c, DataCodec.change(DataCodec.change(c)).orElseThrow(), "as a line of the log: " + c);
        }
    }

    @Test
    void aHeadingRemovedWithItsItemsComesBackWithThemInOrderAsTheirs() {
        SessionData d = ok(SessionData.START, agent(Change.addItem("tasks", "Fix the build"), 0));
        d = ok(d, Change.addItem("tasks", "Write the tests"));
        d = ok(d, agent(Change.addItem("tasks", "Ship it"), 2));
        d = ok(d, Change.tickItem("i2", true));
        List<String> before = shape(d);

        String why = refused(d, agent(Change.removeHeading("tasks"), 3));
        assertTrue(why.startsWith("The person changed item i2 under Tasks at version 4"), why);
        d = ok(d, Change.removeHeading("tasks"));
        assertTrue(d.item("i1").isEmpty() && d.item("i2").isEmpty() && d.item("i3").isEmpty());
        SessionData.Step s = d.nextUndo().orElseThrow();
        assertEquals("removed the heading Tasks and its 3 items", s.what());
        assertEquals(4, s.inverses().size(), "the heading, then each item");

        SessionData mid = d.apply(s.inverses().getFirst().undoing(s.version())).data(); // a branch: not kept
        assertEquals(s, mid.undoing(), "the rest of the undo is still to come");
        assertEquals(mid, DataCodec.data(DataCodec.data(mid)), "and a snapshot taken now carries it");
        assertTrue(refused(mid.apply(Change.addItem("decisions", "x")).data(), s.inverses().get(1).undoing(s.version()))
                .startsWith("Only the latest"), "once anything else is changed, the undo is over");

        d = undo(d);
        assertEquals(before, shape(d), "every item back in its place, ticked as it was, as the one who added it");
        assertEquals(d, SessionData.fold(kept));
    }

    @Test
    void onlyTheLatestChangeIsUndoneAndOnlySoFarBack() {
        SessionData d = ok(SessionData.START, Change.addItem("tasks", "One"));
        d = ok(d, Change.addItem("tasks", "Two"));
        SessionData.Step first = d.undoable().getFirst();
        assertTrue(refused(d, first.inverses().getFirst().undoing(first.version())).startsWith("Only the latest change"),
                "the window named a change that is not the latest any more");
        assertTrue(refused(SessionData.START, Change.removeItem("i1").undoing(1)).startsWith("Only the latest"));
        for (int n = 0; n < SessionData.UNDO_DEPTH; n++) {
            d = ok(d, Change.tickItem("i1", n % 2 == 0));
        }
        assertEquals(SessionData.UNDO_DEPTH, d.undoable().size());
        assertEquals(3, d.undoable().getFirst().version(), "the oldest fall off the bottom");
        assertFalse(Change.Op.RESTORE_ITEM.asked() || Change.Op.RESTORE_HEADING.asked(),
                "only an undo puts something back: the agent is not offered it");
    }

    @Test
    void theDataGoesWholeInASnapshot() {
        SessionData d = ok(SessionData.START, agent(Change.addItem("tasks", "Fix the build"), 0));
        d = ok(d, Change.addHeading("Risks", 1));
        SessionData data = d;
        SessionState s = SessionState.startingAt(1).withData(x -> data);
        assertEquals(data, SessionCodec.decode(SessionCodec.encode(s)).data());
        assertEquals(SessionData.START, DataCodec.data(Json.parse("null")), "a snapshot from before there was data");
    }

    @Test
    void anAgentIsGivenEachHeadingAndItemWithItsIdAndTheVersion() {
        SessionData d = ok(SessionData.START, Change.addItem("tasks", "Fix the build"));
        d = ok(d, agent(Change.addItem("tasks", "Write the tests"), 1));
        d = ok(d, Change.tickItem("i1", true));
        String p = d.prompt();
        assertTrue(p.startsWith("The session's data, as Maistro keeps it, at version 3."), p);
        assertTrue(p.contains("\n\nTasks (tasks)\n- [x] Fix the build (i1)\n- [ ] Write the tests (i2, added by you)"), p);
        assertTrue(p.contains("\n\nObjectives (objectives): none yet"), p);
    }
}
