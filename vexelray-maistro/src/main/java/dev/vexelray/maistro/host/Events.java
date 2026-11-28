package dev.vexelray.maistro.host;

import dev.vexelray.maistro.wire.Up;
import sibarum.elektro.queue.message.MessageType;

import java.util.function.LongFunction;

/**
 * Where a {@link Host}'s events go: numbered, kept, and sent to every client attached ({@link HostServer}), or in a
 * test, folded on the spot. The event is made from its number, so the number and the order it is sent in are the
 * same: called from several threads at once (each strand's reader, the thread commands arrive on), an implementation
 * numbers and sends under one lock.
 */
public interface Events {

    /** Number the event {@code event} makes, keep it, and send it. */
    <T extends Up.Event> void emit(MessageType<T> type, LongFunction<T> event);

    /**
     * As {@link #emit}, for an event that begins the conversation again (a new one, or a resumed one): everything kept
     * before it is let go, since a client folding from here needs none of it.
     */
    <T extends Up.Event> void startOver(MessageType<T> type, LongFunction<T> event);
}
