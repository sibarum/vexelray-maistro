package dev.vexelray.maistro.data;

import java.util.concurrent.CompletableFuture;

/**
 * Where a session's data is changed (docs/sessions.md, <i>Session data</i>): the session host, which applies each
 * change, writes it to the log and says it to every window. The window's edits and the agent's tools both come here.
 *
 * <p>Changes are made in the order asked for, off the caller's thread, and each future completes once its change is
 * made or refused.
 */
public interface DataDesk {

    /** The data as it stands. */
    SessionData data();

    /**
     * Make {@code c}, as {@code c.by()}, against {@code c.against()}: a change of anyone but the person is refused
     * when what it touches was changed since that version by someone else.
     */
    CompletableFuture<SessionData.Applied> change(Change c);
}
