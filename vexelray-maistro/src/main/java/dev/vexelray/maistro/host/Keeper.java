package dev.vexelray.maistro.host;

import dev.vexelray.maistro.archive.ConversationCodec;
import dev.vexelray.maistro.archive.ConversationFiles;
import dev.vexelray.maistro.session.SessionState;
import sibarum.probe.Log;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Keeps a session host's conversation on disk (docs/sessions.md, slices 2b and 3b): written into its session folder
 * ({@link ConversationFiles}) as each message is said, each time the session comes to rest with something new in it,
 * and once more as the host ends, whatever it was doing. The host, not a window, keeps it, so a turn that ends while no window is open
 * is saved, and so is the conversation of a host that ends itself.
 *
 * <h2>Threads</h2>
 *
 * <p>{@link #offer} is called by the host under its event lock and returns at once: it only notes the newest state.
 * Encoding and writing happen on a writer thread of this object's own, one write at a time, the newest state waiting
 * replacing any older one that waited, so no write ever lands over a newer one. {@link #close} stops the writer, waits
 * for a write in progress, and writes the last state itself.
 */
final class Keeper {

    private static final Log LOG = Log.of("vexelray-maistro.archive");

    private final Path dir;
    private final LongSupplier clock;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(
            Thread.ofVirtual().name("maistro-host-keeper").factory());

    /** The newest state offered and not yet taken by the writer, or null. Guarded by this. */
    private SessionState waiting;
    /** Whether a write is queued or running. Guarded by this. */
    private boolean scheduled;
    /** The last state written, to skip one that brings nothing new. Only the writer, or close after it, touch it. */
    private SessionState written;
    private boolean closed;

    /**
     * @param dir   the session's folder, whose {@code conversation.json} is written
     * @param clock the time each save is stamped with, in epoch milliseconds
     */
    Keeper(Path dir, LongSupplier clock) {
        this.dir = dir;
        this.clock = clock;
    }

    /** The session is at rest and has {@code s} in it: write it, soon, unless something newer is written first. */
    synchronized void offer(SessionState s) {
        if (closed) {
            return;
        }
        waiting = s;
        if (!scheduled) {
            scheduled = true;
            writer.execute(this::drain);
        }
    }

    private void drain() {
        while (true) {
            SessionState s;
            synchronized (this) {
                s = waiting;
                waiting = null;
                if (s == null) {
                    scheduled = false;
                    return;
                }
            }
            write(s);
        }
    }

    private void write(SessionState s) {
        if (!s.worthKeeping() || unchanged(s)) {
            return;
        }
        try {
            ConversationFiles.write(dir, ConversationCodec.encode(s.saved(clock.getAsLong())));
            written = s;
            LOG.debug("saved conversation {} in {}", s.meta().id(), dir);
        } catch (IOException e) {
            LOG.warn("could not save conversation " + s.meta().id() + " in " + dir, e);
        }
    }

    /** Whether {@code s} is what was last written in all that a save keeps: everything but what agents are doing. */
    private boolean unchanged(SessionState s) {
        SessionState w = written;
        if (w == null || !w.meta().equals(s.meta()) || !w.map().equals(s.map()) || !w.assets().equals(s.assets())
                || w.fork().on() != s.fork().on() || w.strands().size() != s.strands().size()) {
            return false;
        }
        for (int i = 0; i < s.strands().size(); i++) {
            var a = w.strands().get(i);
            var b = s.strands().get(i);
            if (!a.id().equals(b.id()) || !Objects.equals(a.transcript(), b.transcript())
                    || !a.agent().equals(b.agent()) || !a.graph().equals(b.graph()) || !a.news().equals(b.news())) {
                return false;
            }
        }
        return true;
    }

    /**
     * The host is ending: write {@code last} as it stands, mid-turn or not, on this thread, after any write in
     * progress. What was streaming is saved as finished and an open ask as lapsed, as a saved conversation keeps them.
     */
    void close(SessionState last) {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            waiting = null;
        }
        writer.shutdown();
        try {
            if (!writer.awaitTermination(5, TimeUnit.SECONDS)) {
                LOG.warn("a save of conversation {} did not finish in time", last.meta().id());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        write(last);
    }

}
