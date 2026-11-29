package dev.vexelray.maistro;

import dev.vexelray.maistro.archive.ConversationCodec;
import dev.vexelray.maistro.archive.ConversationFiles;
import dev.vexelray.maistro.archive.Summary;
import dev.vexelray.maistro.chat.Turn;
import dev.vexelray.maistro.host.HostDiscovery;
import dev.vexelray.maistro.host.Launch;
import dev.vexelray.maistro.session.SessionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sibarum.atchung.Sender;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The conversations as the window lists them (docs/sessions.md, slice 3b): one session folder each, each saying
 * whether its host runs, the running ones first; and the saved conversations from before session folders moved in.
 * The job lane is replaced by a list of requests the test runs through the job itself. Writing them is the session
 * host's ({@code KeeperTest}).
 */
class ArchiveTest {

    @TempDir
    Path home;

    private final List<Work.ListAll> lists = new ArrayList<>();

    private Path sessions() {
        return home.resolve("sessions");
    }

    private Path old() {
        return home.resolve("conversations");
    }

    private Archive archive() {
        return new Archive(sessions(), old(), Sender.collecting(Work.ListAll.TOPIC, lists));
    }

    /** A conversation with {@code text} said in it, saved at {@code at}. */
    private static SessionState said(String text) {
        return SessionState.startingAt(System.currentTimeMillis())
                .withStrand(Doc.MAIN, x -> x.withTranscript(t -> t.append(id -> Turn.human(id, text))))
                .withMeta(m -> m.titled(text));
    }

    /** Written into its session folder, as its host would write it. */
    private SessionState saved(String text, long at) throws Exception {
        SessionState s = said(text);
        ConversationFiles.write(ConversationFiles.folder(sessions(), s.meta().id()),
                ConversationCodec.encode(s.saved(at)));
        return s;
    }

    private List<Summary> listed() {
        archive().list();
        return new ListConversations().run(lists.removeLast()).rows();
    }

    @Test
    void theListShowsEachConversationTheRunningOnesFirst() throws Exception {
        SessionState older = saved("older, running", 1000);
        saved("newer, paused", 2000);
        try (HostDiscovery d = HostDiscovery.publish(ConversationFiles.folder(sessions(), older.meta().id()),
                "tcp:1", new Launch("", "", "", ""))) {
            List<Summary> rows = listed();
            assertEquals(List.of("older, running", "newer, paused"), rows.stream().map(Summary::title).toList());
            assertTrue(rows.get(0).running());
            assertFalse(rows.get(1).running());
            assertTrue(rows.get(0).detail(java.time.ZoneOffset.UTC).startsWith("running · "));
        }
        assertFalse(listed().getFirst().running(), "its host gone, it is paused, and newest first again");
    }

    @Test
    void aFolderWithNothingSaidYetIsNotListed() throws Exception {
        Files.createDirectories(sessions().resolve("20261128-000000-0000"));
        assertTrue(listed().isEmpty());
    }

    @Test
    void conversationsSavedBeforeSessionFoldersAreMovedIntoThem() throws Exception {
        SessionState s = said("from before");
        Files.createDirectories(old());
        Files.writeString(old().resolve(s.meta().id() + ".json"), ConversationCodec.encode(s.saved(1)));

        assertEquals(List.of("from before"), listed().stream().map(Summary::title).toList());
        assertTrue(Files.exists(ConversationFiles.file(sessions(), s.meta().id())));
        assertFalse(Files.exists(old().resolve(s.meta().id() + ".json")), "moved, not copied");
        assertEquals(0, ConversationFiles.migrate(old(), sessions()), "and moving again moves nothing");
    }

    @Test
    void aSavedConversationWhoseFolderIsTakenStaysWhereItIs() throws Exception {
        SessionState s = saved("in its folder", 2000);
        Files.createDirectories(old());
        Path stale = old().resolve(s.meta().id() + ".json");
        Files.writeString(stale, ConversationCodec.encode(said("an older copy").saved(1)));

        assertEquals(0, ConversationFiles.migrate(old(), sessions()));
        assertTrue(Files.exists(stale), "nothing is written over");
        assertEquals("in its folder",
                ConversationCodec.decode(Files.readString(ConversationFiles.file(sessions(), s.meta().id()))).title());
    }

    @Test
    void anEmptyHomeIsAnEmptyList() {
        assertTrue(listed().isEmpty());
        assertTrue(archive().summaries().isEmpty());
    }
}
