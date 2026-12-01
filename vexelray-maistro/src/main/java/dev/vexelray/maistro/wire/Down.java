package dev.vexelray.maistro.wire;

import sibarum.intrabuf.Compat;
import sibarum.intrabuf.annotation.Field;
import sibarum.intrabuf.annotation.IntrabufMessage;

import java.util.List;

/**
 * What a client says to a session host (docs/sessions.md, <i>Clients and the messages</i>): each record a command,
 * naming the strand it is for where it is for one. None of them is answered except {@link Sync}; what a command did
 * comes back as {@link Up} events, to every client, in the order the host made them.
 *
 * <p>Ids are fixed, in 2000 to 2099, so a host and a client from different builds still route each other's frames;
 * a record grows only by a field added at its end with {@code @Field(since = n)}.
 */
public final class Down {

    private Down() {
    }

    /**
     * Start hearing the session: every event from {@code fromSeq} on, then each new one as it happens. Events the host
     * no longer keeps (a new conversation drops what came before it) are not sent; the first one sent then resets.
     */
    @IntrabufMessage(name = "maistro.Attach", id = 2000, compat = Compat.BACKWARD)
    public record Attach(long fromSeq) {
    }

    /**
     * A barrier: answered with {@link Synced} once the host has handled every command sent before it, carrying the
     * number of the last event that handling made. A client that has folded that event has seen all of it.
     */
    @IntrabufMessage(name = "maistro.Sync", id = 2001, compat = Compat.BACKWARD)
    public record Sync() {
    }

    /** {@link Sync}'s answer: {@code seq} is the newest event made so far, or 0 for none. */
    @IntrabufMessage(name = "maistro.Synced", id = 2002, compat = Compat.BACKWARD)
    public record Synced(long seq) {
    }

    /**
     * Whether a message said now is kept back until Claude Code is signed in. The window checks the account (the
     * CLI's credentials are the machine's, not a session's) and says so whenever it changes; the host keeps back and
     * lets go. Until it hears this, a host holds.
     */
    @IntrabufMessage(name = "maistro.AccountState", id = 2003, compat = Compat.BACKWARD)
    public record AccountState(boolean holds) {
    }

    /**
     * Say {@code text} in strand {@code strand}.
     *
     * @param prompt   what the agent is sent: the text, with what the window adds around it (the node it starts from,
     *                 the branches merged since, a branch's opening)
     * @param chips    what the human turn wears ({@code from · Alpha})
     * @param toldNews how many of the strand's news items the prompt told, which the strand then drops
     */
    @IntrabufMessage(name = "maistro.Say", id = 2004, compat = Compat.BACKWARD)
    public record Say(@Field(nonNull = true) String strand, @Field(nonNull = true) String text,
                      @Field(nonNull = true) String prompt, @Field(nonNull = true) List<String> chips,
                      int toldNews) {
    }

    /** Stop the turn in progress in {@code strand}; its process stays up. */
    @IntrabufMessage(name = "maistro.Interrupt", id = 2005, compat = Compat.BACKWARD)
    public record Interrupt(@Field(nonNull = true) String strand) {
    }

    /** Allow, or deny, the ask {@code askId} in {@code strand}. */
    @IntrabufMessage(name = "maistro.Answer", id = 2006, compat = Compat.BACKWARD)
    public record Answer(@Field(nonNull = true) String strand, @Field(nonNull = true) String askId, boolean allow) {
    }

    /** Allow the ask {@code askId} in {@code strand}, and take its {@code offer}th standing permission with it. */
    @IntrabufMessage(name = "maistro.AnswerAlways", id = 2007, compat = Compat.BACKWARD)
    public record AnswerAlways(@Field(nonNull = true) String strand, @Field(nonNull = true) String askId,
                               int offer) {
    }

    /** Start a branch from map node {@code nodeId}; the host names it. */
    @IntrabufMessage(name = "maistro.Branch", id = 2008, compat = Compat.BACKWARD)
    public record Branch(@Field(nonNull = true) String nodeId) {
    }

    /** Merge branch {@code strand} into the main strand; refused while it is working. */
    @IntrabufMessage(name = "maistro.Merge", id = 2009, compat = Compat.BACKWARD)
    public record Merge(@Field(nonNull = true) String strand) {
    }

    /** Close branch {@code strand}, ending its process. */
    @IntrabufMessage(name = "maistro.Abandon", id = 2010, compat = Compat.BACKWARD)
    public record Abandon(@Field(nonNull = true) String strand) {
    }

    /**
     * Carry on with a saved conversation, {@code conversation} in the archive's JSON: each strand's next message
     * resumes its Claude Code session. Refused while any strand is working.
     */
    @IntrabufMessage(name = "maistro.Resume", id = 2012, compat = Compat.BACKWARD)
    public record Resume(@Field(nonNull = true) String conversation) {
    }

    /**
     * End the session host (docs/sessions.md, <i>Paused and Resume</i>): every agent's process ends, a turn in
     * progress ends as interrupted and an ask waiting lapses ({@link Up.Stopping} says so first), the conversation is
     * saved, and the host goes. The conversation is then paused, and Resume carries on with it in a new host.
     */
    @IntrabufMessage(name = "maistro.Stop", id = 2013, compat = Compat.BACKWARD)
    public record Stop() {
    }

    /**
     * Add {@code address} to the session's assets, saying {@code note} (docs/sessions.md, <i>Assets</i>): a folder, a
     * file or a web address, as the person typed it. The host checks it against its disk and lists it as what it found
     * ({@link Up.AssetAdded}), or says why not. One already listed takes the new note.
     */
    @IntrabufMessage(name = "maistro.AddAsset", id = 2014, compat = Compat.BACKWARD)
    public record AddAsset(@Field(nonNull = true) String address, @Field(nonNull = true) String note) {
    }

    /** Take the asset listed at {@code address} out of the session's assets. */
    @IntrabufMessage(name = "maistro.RemoveAsset", id = 2015, compat = Compat.BACKWARD)
    public record RemoveAsset(@Field(nonNull = true) String address) {
    }

    /** The asset listed at {@code address} says {@code note} now; empty for none. */
    @IntrabufMessage(name = "maistro.NoteAsset", id = 2016, compat = Compat.BACKWARD)
    public record NoteAsset(@Field(nonNull = true) String address, @Field(nonNull = true) String note) {
    }

    /**
     * Change the session's data (docs/sessions.md, <i>Session data</i>), as the person: {@code op} is a
     * {@code data.Change.Op}'s label, and the other fields are that change's ({@code data.Change}), empty where
     * it uses none. The host applies it ({@link Up.DataChanged}), or says on the status line why not.
     */
    @IntrabufMessage(name = "maistro.ChangeData", id = 2017, compat = Compat.BACKWARD)
    public record ChangeData(@Field(nonNull = true) String op, @Field(nonNull = true) String id,
                             @Field(nonNull = true) String heading, @Field(nonNull = true) String text, boolean done,
                             int position) {
    }

    /**
     * Keep the session's lists current after each turn of the main strand, or stop (docs/sessions.md, <i>The fork that
     * keeps it current</i>): the conversation's switch, saved with it. Turned off, a fork running now is ended.
     */
    @IntrabufMessage(name = "maistro.SetForking", id = 2018, compat = Compat.BACKWARD)
    public record SetForking(boolean on) {
    }

    /**
     * Bring the session's lists in line with the conversation now: one fork of the main strand as it stands, switch on
     * or off. One already running gets one more after it.
     */
    @IntrabufMessage(name = "maistro.RunFork", id = 2019, compat = Compat.BACKWARD)
    public record RunFork() {
    }

    /**
     * Compact each strand's conversation from now on as said (docs/sessions.md, <i>Compaction</i>): {@code auto}
     * off leaves only a {@code /compact}; {@code percent} is the share of the window at which Claude Code compacts
     * by itself and {@code window} that window in tokens, each 0 for Claude Code's own. A strand's Claude Code
     * takes it when it next starts, which for one running is before its next message. What a summary keeps stays
     * the host's.
     */
    @IntrabufMessage(name = "maistro.SetCompaction", id = 2020, compat = Compat.BACKWARD)
    public record SetCompaction(boolean auto, int percent, long window) {
    }

    /**
     * Undo the change made at {@code version} to the session's data, as the person (docs/sessions.md, <i>Undo</i>):
     * the one the window's Undo line named. The host undoes it if it is still the latest change not yet undone
     * ({@code data.SessionData#nextUndo}), and otherwise says on the status line that the lists changed since.
     */
    @IntrabufMessage(name = "maistro.UndoData", id = 2021, compat = Compat.BACKWARD)
    public record UndoData(long version) {
    }
}
