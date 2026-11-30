package dev.vexelray.maistro;

import dev.vexelray.maistro.archive.ConversationCodec;
import dev.vexelray.maistro.session.SessionFold;
import dev.vexelray.maistro.session.SessionState;
import dev.vexelray.maistro.wire.Up;
import dev.vexelray.maistro.wire.Wire;
import sibarum.elektro.queue.message.MessageType;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;

/**
 * The session host's events, folded into the {@link Model}: one commit per event, in the order the host made them
 * (docs/sessions.md, <i>What is folded where</i>). What an event does to the session is {@link SessionFold}'s, the same
 * code the host folds its own events with, so this window and the host agree on what the session is. What is added
 * here is only what an event means for the window itself: the status line, the account, which strand is on screen.
 *
 * <h2>Threads</h2>
 *
 * <p>Called on the conduit's receive thread, one event at a time, in order. It commits and returns; it sends nothing
 * to the host, so the host's threads never wait on it while it waits on them.
 */
final class Fold {

    /** What a strand is doing while its messages are kept back until Claude Code is signed in. */
    static final String WAITING_FOR_SIGN_IN = SessionFold.WAITING_FOR_SIGN_IN;

    /** How far from a node its neighbourhood reaches: the node and what it links to directly. */
    static final int NEIGHBOURHOOD = SessionFold.NEIGHBOURHOOD;

    /** What an event does to the window beside what it does to the session: given the doc before and after. */
    private interface Extra<T> {

        Doc apply(Doc before, Doc after, T event);
    }

    private final Model model;
    /** Whether this fold's connection is still the one that counts; once not, its events change nothing. */
    private final BooleanSupplier live;
    private final Object lock = new Object();
    /** The number of the last event folded. Guarded by {@link #lock}. */
    private long folded;
    /** The events that touch the window's own state, by type. Filled in the constructor, read only after. */
    private final Map<MessageType<?>, Extra<?>> extras = new IdentityHashMap<>();

    Fold(Model model, BooleanSupplier live) {
        this.model = model;
        this.live = live;
        extra(Wire.FAILED, (before, after, e) -> after.withStatus(e.text()));
        // Claude Code lost its sign-in: the account turns to signed out, which shows the sign-in card.
        extra(Wire.SIGN_IN_LOST, (before, after, e) -> after.withAccount(a -> a.lost(e.why())));
        // A branch is shown as it is made.
        extra(Wire.BRANCHED, (before, after, e) -> before.mind().graph().node(e.nodeId())
                .map(n -> after.showing(e.strand()).withStatus("Branch from " + n.shownLabel()))
                .orElseGet(() -> after.withStatus("The node to branch from has gone.")));
        extra(Wire.MERGED, (before, after, e) -> before.strand(e.strand()).filter(s -> !s.isMain())
                .map(s -> after.withStatus(SessionFold.mergeNote(s, SessionFold.merge(before.session(), s))))
                .orElse(after));
        extra(Wire.ABANDONED, (before, after, e) -> before.strand(e.strand())
                .map(s -> after.withStatus("Abandoned the branch from " + s.label()))
                .orElse(after));
        extra(Wire.RESUMED, (before, after, e) -> after.session() == before.session()
                ? after.withStatus("Could not open that conversation: " + unreadable(e.conversation()))
                : before.became(after.session(), "Resumed: "
                        + (after.meta().title().isEmpty() ? "(untitled)" : after.meta().title())));
        extra(Wire.STATUS, (before, after, e) -> after.withStatus(e.text()));
        // The host was told to go: paused, and not taken for a host that died when it goes.
        // Opened for an ask: the snapshot is the session, so it is now that the ask's strand can be put on screen.
        extra(Wire.SNAPSHOT, (before, after, e) -> after.landed());
        extra(Wire.STOPPING, (before, after, e) -> after.withConnection(Doc.Connection.paused("Stopped."))
                .withStatus("Stopped. Resume carries on with this conversation in a new session host."));
    }

    private <T> void extra(MessageType<T> type, Extra<T> extra) {
        extras.put(type, extra);
    }

    @SuppressWarnings("unchecked") // put by extra(), under the same type
    private <T> Extra<T> extraFor(MessageType<T> type) {
        Extra<?> x = extras.get(type);
        return x == null ? (before, after, e) -> after : (Extra<T>) x;
    }

    /** Why {@code json} would not read as a saved conversation. */
    private static String unreadable(String json) {
        try {
            ConversationCodec.decode(json);
            return "it did not load";
        } catch (IllegalArgumentException x) {
            return x.getMessage();
        }
    }

    /** Put a handler for each event where it will be heard: the session's fold, then the window's own part. */
    void hear(Wire.Hearing h) {
        SessionFold.each(new SessionFold.Sink() {
            @Override
            public <T extends Up.Event> void on(MessageType<T> type,
                                                BiFunction<SessionState, T, SessionState> fold) {
                Extra<T> extra = extraFor(type);
                h.on(type, e -> commit(e, d -> extra.apply(d, d.withSession(s -> fold.apply(s, e)), e)));
            }
        });
    }

    /** The number of the last event folded; 0 before the first. */
    long folded() {
        synchronized (lock) {
            return folded;
        }
    }

    /** Wait until event {@code seq} has been folded, for at most {@code millis}. Whether it has. */
    boolean awaitFolded(long seq, long millis) throws InterruptedException {
        long until = System.nanoTime() + millis * 1_000_000L;
        synchronized (lock) {
            while (folded < seq) {
                long left = (until - System.nanoTime()) / 1_000_000L;
                if (left <= 0) {
                    return false;
                }
                lock.wait(left);
            }
            return true;
        }
    }

    private void commit(Up.Event e, java.util.function.UnaryOperator<Doc> change) {
        model.change(d -> live.getAsBoolean() ? change.apply(d) : d);
        synchronized (lock) {
            folded = Math.max(folded, e.seq());
            lock.notifyAll();
        }
    }
}
