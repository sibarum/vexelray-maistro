package dev.vexelray.maistro.wire;

import dev.vexelray.maistro.author.Author;
import sibarum.intrabuf.Compat;
import sibarum.intrabuf.annotation.Field;
import sibarum.intrabuf.annotation.IntrabufMessage;

import java.util.List;

/**
 * What a session host tells its clients: the conversation as a log of events, each numbered ({@link Event#seq}) in
 * the order the host made them. A client folds them, in that order, into what it shows; every client folds the same
 * events the same way, so a branch's map, a merge's result and a resumed conversation are worked out on each side
 * from the event rather than sent as a result.
 *
 * <p>An event is about one strand ({@link Event#strand}), or about the whole conversation, whose strand is empty.
 * One about a strand that has gone (a branch abandoned meanwhile) changes nothing.
 *
 * <p>Ids are fixed, in 2100 to 2199; a record grows only by a field added at its end.
 */
public final class Up {

    private Up() {
    }

    /** What every event has: its number in the log, and the strand it is about (empty for the conversation). */
    public interface Event {

        long seq();

        String strand();
    }

    /**
     * The human said {@code text}. {@code held}: it is kept back until Claude Code is signed in, so it wears that
     * chip and the strand waits rather than works. {@code toldNews}: how many of the strand's news items went with it.
     */
    @IntrabufMessage(name = "maistro.HumanSaid", id = 2100, compat = Compat.BACKWARD)
    public record HumanSaid(long seq, @Field(nonNull = true) String strand, @Field(nonNull = true) String text,
                            @Field(nonNull = true) List<String> chips, boolean held, int toldNews) implements Event {
    }

    /** The messages kept back in {@code strand} have gone to the agent: their chips come off, and it works. */
    @IntrabufMessage(name = "maistro.Released", id = 2101, compat = Compat.BACKWARD)
    public record Released(long seq, @Field(nonNull = true) String strand) implements Event {
    }

    /** The strand's Claude Code started, or started again: its session, model and folder. */
    @IntrabufMessage(name = "maistro.Started", id = 2102, compat = Compat.BACKWARD)
    public record Started(long seq, @Field(nonNull = true) String strand, @Field(nonNull = true) String sessionId,
                          @Field(nonNull = true) String model, @Field(nonNull = true) String cwd) implements Event {
    }

    /** The agent is thinking. Sent once for a run of thinking, not for every piece of it. */
    @IntrabufMessage(name = "maistro.Thinking", id = 2103, compat = Compat.BACKWARD)
    public record Thinking(long seq, @Field(nonNull = true) String strand) implements Event {
    }

    /** A piece of the reply being written. */
    @IntrabufMessage(name = "maistro.TextDelta", id = 2104, compat = Compat.BACKWARD)
    public record TextDelta(long seq, @Field(nonNull = true) String strand, @Field(nonNull = true) String text)
            implements Event {
    }

    /**
     * A whole text block of the reply, as the agent wrote it, map blocks and all: the authoritative copy of what the
     * pieces built, and what grows a map when it is folded.
     */
    @IntrabufMessage(name = "maistro.AssistantText", id = 2105, compat = Compat.BACKWARD)
    public record AssistantText(long seq, @Field(nonNull = true) String strand, @Field(nonNull = true) String text)
            implements Event {
    }

    /** The agent started tool {@code name} (call {@code toolUseId}), on what {@code detail} says. */
    @IntrabufMessage(name = "maistro.ToolStarted", id = 2106, compat = Compat.BACKWARD)
    public record ToolStarted(long seq, @Field(nonNull = true) String strand,
                              @Field(nonNull = true) String toolUseId, @Field(nonNull = true) String name,
                              @Field(nonNull = true) String detail) implements Event {
    }

    /** Tool call {@code toolUseId} returned: the first line of what it said, and whether it was an error. */
    @IntrabufMessage(name = "maistro.ToolEnded", id = 2107, compat = Compat.BACKWARD)
    public record ToolEnded(long seq, @Field(nonNull = true) String strand, @Field(nonNull = true) String toolUseId,
                            @Field(nonNull = true) String preview, boolean isError) implements Event {
    }

    /**
     * The agent asks to run {@code tool}, and waits for the human: on the call {@code toolUseId}'s own turn if a
     * client has one, else on a turn of its own. {@code offers} are the CLI's standing permissions, in words.
     */
    @IntrabufMessage(name = "maistro.AskOpened", id = 2108, compat = Compat.BACKWARD)
    public record AskOpened(long seq, @Field(nonNull = true) String strand, @Field(nonNull = true) String askId,
                            @Field(nonNull = true) String toolUseId, @Field(nonNull = true) String tool,
                            @Field(nonNull = true) String detail, @Field(nonNull = true) List<String> offers)
            implements Event {
    }

    /**
     * Ask {@code askId} was answered: allowed or denied, and if allowed with a standing permission, that permission in
     * words ({@code standing}, empty for none).
     */
    @IntrabufMessage(name = "maistro.AskSettled", id = 2109, compat = Compat.BACKWARD)
    public record AskSettled(long seq, @Field(nonNull = true) String strand, @Field(nonNull = true) String askId,
                             boolean allowed, @Field(nonNull = true) String standing,
                             @Field(nonNull = true) String tool) implements Event {
    }

    /** A note in the strand's transcript: an error the CLI made up itself, say. */
    @IntrabufMessage(name = "maistro.Note", id = 2110, compat = Compat.BACKWARD)
    public record Note(long seq, @Field(nonNull = true) String strand, @Field(nonNull = true) String text,
                       boolean failed) implements Event {
    }

    /**
     * Something stopped the strand's agent from starting or hearing: no CLI, a process that would not start, one
     * that went while being written to. A failed note, and the status line says it too.
     */
    @IntrabufMessage(name = "maistro.Failed", id = 2111, compat = Compat.BACKWARD)
    public record Failed(long seq, @Field(nonNull = true) String strand, @Field(nonNull = true) String text)
            implements Event {
    }

    /**
     * Claude Code said it is not signed in ({@code why}). {@code kept}: the message the turn was for is kept, to go
     * again once it is; it is the human turn with {@code later} more said after it.
     */
    @IntrabufMessage(name = "maistro.SignInLost", id = 2112, compat = Compat.BACKWARD)
    public record SignInLost(long seq, @Field(nonNull = true) String strand, @Field(nonNull = true) String why,
                             int later, boolean kept) implements Event {
    }

    /**
     * A turn ended. {@code why}: what the CLI said of a turn that did not succeed. {@code waiting}: messages are kept
     * back for sign-in, so the strand waits rather than idles. {@code signedOut}: it ended for want of a sign-in,
     * which {@link SignInLost} already said.
     */
    @IntrabufMessage(name = "maistro.TurnEnded", id = 2113, compat = Compat.BACKWARD)
    public record TurnEnded(long seq, @Field(nonNull = true) String strand, boolean success,
                            @Field(nonNull = true) String why, double costUsd, int turns, long inputTokens,
                            long outputTokens, boolean waiting, boolean signedOut) implements Event {
    }

    /** The strand's process ended, with {@code exitCode}; its next message starts another and resumes. */
    @IntrabufMessage(name = "maistro.ProcessEnded", id = 2114, compat = Compat.BACKWARD)
    public record ProcessEnded(long seq, @Field(nonNull = true) String strand, int exitCode) implements Event {
    }

    /** Branch {@code strand} was started from map node {@code nodeId}, given its neighbourhood as its map. */
    @IntrabufMessage(name = "maistro.Branched", id = 2115, compat = Compat.BACKWARD)
    public record Branched(long seq, @Field(nonNull = true) String strand, @Field(nonNull = true) String nodeId)
            implements Event {
    }

    /** Branch {@code strand} was merged into the main strand, and has gone. */
    @IntrabufMessage(name = "maistro.Merged", id = 2116, compat = Compat.BACKWARD)
    public record Merged(long seq, @Field(nonNull = true) String strand) implements Event {
    }

    /** Branch {@code strand} was abandoned, and has gone. */
    @IntrabufMessage(name = "maistro.Abandoned", id = 2117, compat = Compat.BACKWARD)
    public record Abandoned(long seq, @Field(nonNull = true) String strand) implements Event {
    }

    /**
     * The conversation became {@code conversation}, in the archive's JSON, as it was saved. Every event before this
     * one is let go.
     */
    @IntrabufMessage(name = "maistro.Resumed", id = 2119, compat = Compat.BACKWARD)
    public record Resumed(long seq, @Field(nonNull = true) String strand,
                          @Field(nonNull = true) String conversation) implements Event {
    }

    /** A word for the status line: why a command was refused, or what it did. */
    @IntrabufMessage(name = "maistro.Status", id = 2120, compat = Compat.BACKWARD)
    public record Status(long seq, @Field(nonNull = true) String strand, @Field(nonNull = true) String text)
            implements Event {
    }

    /**
     * The session as the host has it now, in {@code SessionCodec}'s JSON, live state and all: what a window attaching
     * is sent in place of every event since the conversation began. Its {@code seq} is the newest event it includes;
     * the events after it follow. Never kept in the host's log.
     */
    @IntrabufMessage(name = "maistro.Snapshot", id = 2121, compat = Compat.BACKWARD)
    public record Snapshot(long seq, @Field(nonNull = true) String strand, @Field(nonNull = true) String state)
            implements Event {
    }

    /**
     * The host is ending because it was told to ({@code Down.Stop}): every turn still in progress ends, interrupted,
     * and every ask waiting lapses. The last event a client hears from it; a client that hears the host go without it
     * knows the host died.
     */
    @IntrabufMessage(name = "maistro.Stopping", id = 2122, compat = Compat.BACKWARD)
    public record Stopping(long seq, @Field(nonNull = true) String strand) implements Event {
    }

    /**
     * An asset was added, or one at the same address changed: listed as {@code kind} ({@code Asset.Kind}'s label) at
     * {@code address}, saying {@code note}, added by {@code by} ({@code Author}'s label) at {@code added}.
     */
    @IntrabufMessage(name = "maistro.AssetAdded", id = 2123, compat = Compat.BACKWARD)
    public record AssetAdded(long seq, @Field(nonNull = true) String strand, @Field(nonNull = true) String kind,
                             @Field(nonNull = true) String address, @Field(nonNull = true) String note,
                             @Field(nonNull = true) String by, long added) implements Event {
    }

    /** The asset at {@code address} was taken out of the list. */
    @IntrabufMessage(name = "maistro.AssetRemoved", id = 2124, compat = Compat.BACKWARD)
    public record AssetRemoved(long seq, @Field(nonNull = true) String strand, @Field(nonNull = true) String address)
            implements Event {
    }

    /** The asset at {@code address} says {@code note} now. */
    @IntrabufMessage(name = "maistro.AssetNoted", id = 2125, compat = Compat.BACKWARD)
    public record AssetNoted(long seq, @Field(nonNull = true) String strand, @Field(nonNull = true) String address,
                             @Field(nonNull = true) String note) implements Event {
    }

    /**
     * A change was made to the session's data: the change as it was applied and kept, a line of {@code data.jsonl}
     * ({@code data.Change}), which every client folds as the host did. {@code undoes}, for an undo, is the version of
     * the change it undoes; 0 for any other.
     */
    @IntrabufMessage(name = "maistro.DataChanged", id = 2126, minor = 1, compat = Compat.BACKWARD)
    public record DataChanged(long seq, @Field(nonNull = true) String strand, @Field(nonNull = true) String op,
                              @Field(nonNull = true) String id, @Field(nonNull = true) String heading,
                              @Field(nonNull = true) String text, boolean done, int position,
                              @Field(nonNull = true) String by, long against, long at,
                              @Field(since = 1) long undoes) implements Event {
    }

    /**
     * The fork that keeps the session's data current ({@code session.Forking}) is {@code state} now: running, done or
     * failed, with what the last one came to, how many have run, and what they have cost together; and how many turns
     * of the main strand have ended since one last began (docs/sessions.md, <i>When it runs</i>).
     */
    @IntrabufMessage(name = "maistro.ForkState", id = 2127, minor = 1, compat = Compat.BACKWARD)
    public record ForkState(long seq, @Field(nonNull = true) String strand, @Field(nonNull = true) String state,
                            @Field(nonNull = true) String detail, int runs, double cost,
                            @Field(since = 1) int behind) implements Event {
    }

    /** The conversation's switch for the fork that keeps its lists current is {@code on} now ({@code session.Forking}). */
    @IntrabufMessage(name = "maistro.ForkSwitched", id = 2128, compat = Compat.BACKWARD)
    public record ForkSwitched(long seq, @Field(nonNull = true) String strand, boolean on) implements Event {
    }

    /**
     * Claude Code is compacting the strand's conversation: for a {@code /compact}, or at the start of a turn when it
     * has filled. What comes next says how it went: a note of the compaction, or of its failure.
     */
    @IntrabufMessage(name = "maistro.Compacting", id = 2130, compat = Compat.BACKWARD)
    public record Compacting(long seq, @Field(nonNull = true) String strand) implements Event {
    }

    /** The conversation compacts as said now ({@code agent.Compaction}): its setting, saved with it. */
    @IntrabufMessage(name = "maistro.CompactionSet", id = 2129, compat = Compat.BACKWARD)
    public record CompactionSet(long seq, @Field(nonNull = true) String strand, boolean auto, int percent, long window,
                                @Field(nonNull = true) String keep) implements Event {
    }
}
