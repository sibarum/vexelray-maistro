package dev.vexelray.maistro.assets;

import dev.vexelray.maistro.author.Author;

import java.util.concurrent.CompletableFuture;

/**
 * Where a session's assets are changed (docs/sessions.md, <i>Assets</i>): the session host, which checks each change
 * against the disk, says it to every window and saves it. The window's edits and the agent's tools both come here, so
 * one rule holds for each.
 *
 * <p>Every change is made in order with the others, off the caller's thread, and its future completes once it is
 * made or refused. The window does not wait for it; a tool does, since the agent should read what happened.
 */
public interface AssetDesk {

    /** The assets as they stand. */
    Assets assets();

    /**
     * List {@code given}, a path or a web address, as what it is found to be on disk. One already listed keeps who
     * added it and when, and takes {@code note} unless it is empty.
     */
    CompletableFuture<Change> add(String given, String note, Author by);

    /** Take out the asset at {@code address}, as listed or as another spelling of the same path. */
    CompletableFuture<Change> remove(String address);

    /** The asset at {@code address} says {@code note} now. */
    CompletableFuture<Change> note(String address, String note);

    /**
     * What a change came to.
     *
     * @param done  true when it was made, or there was nothing to change
     * @param said  what happened, in a sentence, or why not
     * @param asset the asset it changed, as it now stands; null when it was refused or taken out
     * @param after the assets once it was made, or as they stand if it was not
     */
    record Change(boolean done, String said, Asset asset, Assets after) {

        public static Change made(String said, Asset asset, Assets after) {
            return new Change(true, said, asset, after);
        }

        public static Change refused(String why, Assets as) {
            return new Change(false, why, null, as);
        }
    }
}
