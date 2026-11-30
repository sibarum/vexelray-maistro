package dev.vexelray.maistro.host;

import dev.vexelray.maistro.author.Author;
import dev.vexelray.maistro.assets.Asset;
import dev.vexelray.maistro.archive.Conversation;
import dev.vexelray.maistro.archive.ConversationCodec;
import dev.vexelray.maistro.archive.ConversationFiles;
import dev.vexelray.maistro.chat.Turn;
import dev.vexelray.maistro.session.SessionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The session host's saving: when it writes, what it skips, and what it writes as the host ends. */
class KeeperTest {

    @TempDir
    Path dir;

    /** Counts the saves: the clock is read once for each conversation written. */
    private final AtomicInteger saves = new AtomicInteger();

    private Keeper keeper() {
        return new Keeper(dir, () -> 1000L + saves.incrementAndGet());
    }

    private static SessionState said(SessionState s, String text) {
        return s.withStrand(SessionState.MAIN, x -> x.withTranscript(t -> t.append(id -> Turn.human(id, text))))
                .withMeta(m -> m.titled(text));
    }

    private Conversation read(SessionState s) throws Exception {
        return ConversationCodec.decode(ConversationFiles.read(dir).orElseThrow());
    }

    /** Wait for the writer: the last offer is written once {@code n} saves have been made. */
    private void awaitSaves(int n) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (saves.get() < n && System.nanoTime() < until) {
            Thread.sleep(5);
        }
        assertEquals(n, saves.get());
    }

    @Test
    void whatIsOfferedIsWrittenOnTheWriterAndAgainOnlyIfSomethingChanged() throws Exception {
        Keeper k = keeper();
        SessionState one = said(SessionState.startingAt(1), "Fix the build");
        k.offer(one);
        awaitSaves(1);
        assertEquals("Fix the build", read(one).title());

        k.offer(one.withStrand(SessionState.MAIN, s -> s.withActivity("stopped", false)));
        SessionState two = said(one, "and the tests");
        k.offer(two);
        awaitSaves(2);
        Thread.sleep(50);
        assertEquals(2, saves.get(), "what an agent is doing is not worth a save of its own");
        assertEquals(2, read(two).transcript().size());
        k.close(two);
        assertEquals(2, saves.get(), "nothing new to write as it ends");
    }

    @Test
    void anAssetIsWorthASaveWithNothingSaidAndEachChangeIsWritten() throws Exception {
        Keeper k = keeper();
        Asset lib = new Asset(Asset.Kind.FOLDER, "C:/lib", "", Author.PERSON, 5L);
        SessionState one = SessionState.startingAt(1).withAssets(a -> a.with(lib));
        k.offer(one);
        awaitSaves(1);
        SessionState two = one.withAssets(a -> a.with(new Asset(Asset.Kind.URL, "https://x.dev", "", Author.PERSON,
                6L)));
        k.offer(two);
        awaitSaves(2);
        SessionState three = two.withAssets(a -> a.noted("C:/lib", "the library"));
        k.offer(three);
        awaitSaves(3);
        assertEquals(three.assets(), read(three).assets(), "each change, though nothing else did");
    }

    @Test
    void theListsSwitchIsWrittenEachTimeItMoves() throws Exception {
        Keeper k = keeper();
        SessionState one = said(SessionState.startingAt(1), "plan the release");
        k.offer(one);
        awaitSaves(1);
        SessionState off = one.withFork(f -> f.switched(false));
        k.offer(off);
        awaitSaves(2);
        assertFalse(read(off).keepLists(), "a switch turned with nothing else changed is still saved");
        k.offer(off.withFork(f -> f.switched(true)));
        awaitSaves(3);
        k.close(off.withFork(f -> f.switched(true)));
    }

    @Test
    void aConversationWithNothingSaidIsNotWritten() throws Exception {
        Keeper k = keeper();
        SessionState empty = SessionState.startingAt(1);
        k.offer(empty);
        k.close(empty);
        assertEquals(0, saves.get());
        assertFalse(Files.exists(dir.resolve(ConversationFiles.FILE)));
    }

    @Test
    void endingWritesTheLastStateEvenMidTurnAndNothingAfter() throws Exception {
        Keeper k = keeper();
        SessionState busy = said(SessionState.startingAt(1), "hello")
                .withStrand(SessionState.MAIN, s -> s.withActivity("writing", true)
                        .withTranscript(t -> t.append(id -> Turn.agent(id, "Half a rep", true))));
        k.close(busy);
        Conversation c = read(busy);
        assertEquals(2, c.transcript().size());
        assertFalse(c.transcript().last().live(), "what was streaming is saved as finished");

        k.offer(said(busy, "too late"));
        Thread.sleep(50);
        assertEquals(2, read(busy).transcript().size(), "an offer after the end is not written");
    }
}
