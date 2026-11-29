package dev.vexelray.maistro;

import dev.vexelray.maistro.archive.ConversationCodec;
import dev.vexelray.maistro.archive.ConversationFiles;
import dev.vexelray.maistro.chat.Turn;
import dev.vexelray.maistro.session.SessionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sibarum.atchung.Sender;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The window's side of the saved conversations: listing them and reading one, through the jobs themselves, with the
 * job lane replaced by lists of requests the test runs by hand. Writing them is the session host's ({@code KeeperTest}).
 */
class ArchiveTest {

    @TempDir
    Path home;

    private final List<Work.ListAll> lists = new ArrayList<>();
    private final List<Work.Read> reads = new ArrayList<>();

    private Archive archive() {
        return new Archive(home.resolve("conversations"), Sender.collecting(Work.ListAll.TOPIC, lists),
                Sender.collecting(Work.Read.TOPIC, reads));
    }

    /** A conversation with {@code text} said in it, written as the host would write it. */
    private SessionState saved(Archive a, String text) throws Exception {
        SessionState s = SessionState.startingAt(System.currentTimeMillis())
                .withStrand(Doc.MAIN, x -> x.withTranscript(t -> t.append(id -> Turn.human(id, text))))
                .withMeta(m -> m.titled(text));
        ConversationFiles.write(a.dir(), s.meta().id(), ConversationCodec.encode(s.saved(1)));
        return s;
    }

    @Test
    void loadingHandsOverTheConversationOrSaysWhyNot() throws Exception {
        Archive a = archive();
        SessionState s = saved(a, "hello");
        a.load(s.meta().id());
        a.load("no-such");
        assertEquals(2, reads.size());
        Work.Loaded found = new ReadConversation().run(reads.get(0));
        Work.Loaded missing = new ReadConversation().run(reads.get(1));
        assertEquals("", found.problem());
        assertEquals("hello", ConversationCodec.decode(found.json()).title());
        assertTrue(missing.problem().startsWith("Could not"), missing.problem());
    }

    @Test
    void listingListsWhatTheHostWrote() throws Exception {
        Archive a = archive();
        saved(a, "one");
        saved(a, "two");
        a.list();
        Work.Listed listed = new ListConversations().run(lists.getFirst());
        assertEquals(2, listed.rows().size());
    }

    @Test
    void anEmptyFolderIsAnEmptyList() {
        assertTrue(archive().summaries().isEmpty());
    }
}
