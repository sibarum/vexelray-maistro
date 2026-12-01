package dev.vexelray.maistro.wire;

import sibarum.elektro.queue.message.ArrayMessageRegistry;
import sibarum.elektro.queue.message.MessageRegistry;
import sibarum.elektro.queue.message.MessageType;

import java.util.function.Consumer;

/**
 * The session wire's message types, and the registry both ends build their conduits on. One place, so a host and a
 * client cannot register different sets. The records are {@link Down}'s and {@link Up}'s; their codecs are generated
 * by intrabuf's processor, so nothing here reflects.
 */
public final class Wire {

    private Wire() {
    }

    // ---- down

    public static final MessageType<Down.Attach> ATTACH = MessageType.of(Down_AttachIntrabuf.CODEC, Down.Attach.class);
    public static final MessageType<Down.Sync> SYNC = MessageType.of(Down_SyncIntrabuf.CODEC, Down.Sync.class);
    public static final MessageType<Down.Synced> SYNCED = MessageType.of(Down_SyncedIntrabuf.CODEC, Down.Synced.class);
    public static final MessageType<Down.AccountState> ACCOUNT_STATE =
            MessageType.of(Down_AccountStateIntrabuf.CODEC, Down.AccountState.class);
    public static final MessageType<Down.Say> SAY = MessageType.of(Down_SayIntrabuf.CODEC, Down.Say.class);
    public static final MessageType<Down.Interrupt> INTERRUPT =
            MessageType.of(Down_InterruptIntrabuf.CODEC, Down.Interrupt.class);
    public static final MessageType<Down.Answer> ANSWER = MessageType.of(Down_AnswerIntrabuf.CODEC, Down.Answer.class);
    public static final MessageType<Down.AnswerAlways> ANSWER_ALWAYS =
            MessageType.of(Down_AnswerAlwaysIntrabuf.CODEC, Down.AnswerAlways.class);
    public static final MessageType<Down.Branch> BRANCH = MessageType.of(Down_BranchIntrabuf.CODEC, Down.Branch.class);
    public static final MessageType<Down.Merge> MERGE = MessageType.of(Down_MergeIntrabuf.CODEC, Down.Merge.class);
    public static final MessageType<Down.Abandon> ABANDON =
            MessageType.of(Down_AbandonIntrabuf.CODEC, Down.Abandon.class);
    public static final MessageType<Down.Resume> RESUME = MessageType.of(Down_ResumeIntrabuf.CODEC, Down.Resume.class);
    public static final MessageType<Down.Stop> STOP = MessageType.of(Down_StopIntrabuf.CODEC, Down.Stop.class);
    public static final MessageType<Down.AddAsset> ADD_ASSET =
            MessageType.of(Down_AddAssetIntrabuf.CODEC, Down.AddAsset.class);
    public static final MessageType<Down.RemoveAsset> REMOVE_ASSET =
            MessageType.of(Down_RemoveAssetIntrabuf.CODEC, Down.RemoveAsset.class);
    public static final MessageType<Down.NoteAsset> NOTE_ASSET =
            MessageType.of(Down_NoteAssetIntrabuf.CODEC, Down.NoteAsset.class);
    public static final MessageType<Down.ChangeData> CHANGE_DATA =
            MessageType.of(Down_ChangeDataIntrabuf.CODEC, Down.ChangeData.class);
    public static final MessageType<Down.SetForking> SET_FORKING =
            MessageType.of(Down_SetForkingIntrabuf.CODEC, Down.SetForking.class);
    public static final MessageType<Down.RunFork> RUN_FORK =
            MessageType.of(Down_RunForkIntrabuf.CODEC, Down.RunFork.class);
    public static final MessageType<Down.SetCompaction> SET_COMPACTION =
            MessageType.of(Down_SetCompactionIntrabuf.CODEC, Down.SetCompaction.class);
    public static final MessageType<Down.UndoData> UNDO_DATA =
            MessageType.of(Down_UndoDataIntrabuf.CODEC, Down.UndoData.class);

    // ---- up

    public static final MessageType<Up.HumanSaid> HUMAN_SAID =
            MessageType.of(Up_HumanSaidIntrabuf.CODEC, Up.HumanSaid.class);
    public static final MessageType<Up.Released> RELEASED =
            MessageType.of(Up_ReleasedIntrabuf.CODEC, Up.Released.class);
    public static final MessageType<Up.Started> STARTED = MessageType.of(Up_StartedIntrabuf.CODEC, Up.Started.class);
    public static final MessageType<Up.Thinking> THINKING =
            MessageType.of(Up_ThinkingIntrabuf.CODEC, Up.Thinking.class);
    public static final MessageType<Up.TextDelta> TEXT_DELTA =
            MessageType.of(Up_TextDeltaIntrabuf.CODEC, Up.TextDelta.class);
    public static final MessageType<Up.AssistantText> ASSISTANT_TEXT =
            MessageType.of(Up_AssistantTextIntrabuf.CODEC, Up.AssistantText.class);
    public static final MessageType<Up.ToolStarted> TOOL_STARTED =
            MessageType.of(Up_ToolStartedIntrabuf.CODEC, Up.ToolStarted.class);
    public static final MessageType<Up.ToolEnded> TOOL_ENDED =
            MessageType.of(Up_ToolEndedIntrabuf.CODEC, Up.ToolEnded.class);
    public static final MessageType<Up.AskOpened> ASK_OPENED =
            MessageType.of(Up_AskOpenedIntrabuf.CODEC, Up.AskOpened.class);
    public static final MessageType<Up.AskSettled> ASK_SETTLED =
            MessageType.of(Up_AskSettledIntrabuf.CODEC, Up.AskSettled.class);
    public static final MessageType<Up.Note> NOTE = MessageType.of(Up_NoteIntrabuf.CODEC, Up.Note.class);
    public static final MessageType<Up.Failed> FAILED = MessageType.of(Up_FailedIntrabuf.CODEC, Up.Failed.class);
    public static final MessageType<Up.SignInLost> SIGN_IN_LOST =
            MessageType.of(Up_SignInLostIntrabuf.CODEC, Up.SignInLost.class);
    public static final MessageType<Up.TurnEnded> TURN_ENDED =
            MessageType.of(Up_TurnEndedIntrabuf.CODEC, Up.TurnEnded.class);
    public static final MessageType<Up.ProcessEnded> PROCESS_ENDED =
            MessageType.of(Up_ProcessEndedIntrabuf.CODEC, Up.ProcessEnded.class);
    public static final MessageType<Up.Branched> BRANCHED =
            MessageType.of(Up_BranchedIntrabuf.CODEC, Up.Branched.class);
    public static final MessageType<Up.Merged> MERGED = MessageType.of(Up_MergedIntrabuf.CODEC, Up.Merged.class);
    public static final MessageType<Up.Abandoned> ABANDONED =
            MessageType.of(Up_AbandonedIntrabuf.CODEC, Up.Abandoned.class);
    public static final MessageType<Up.Resumed> RESUMED = MessageType.of(Up_ResumedIntrabuf.CODEC, Up.Resumed.class);
    public static final MessageType<Up.Status> STATUS = MessageType.of(Up_StatusIntrabuf.CODEC, Up.Status.class);
    public static final MessageType<Up.Snapshot> SNAPSHOT =
            MessageType.of(Up_SnapshotIntrabuf.CODEC, Up.Snapshot.class);
    public static final MessageType<Up.Stopping> STOPPING =
            MessageType.of(Up_StoppingIntrabuf.CODEC, Up.Stopping.class);
    public static final MessageType<Up.AssetAdded> ASSET_ADDED =
            MessageType.of(Up_AssetAddedIntrabuf.CODEC, Up.AssetAdded.class);
    public static final MessageType<Up.AssetRemoved> ASSET_REMOVED =
            MessageType.of(Up_AssetRemovedIntrabuf.CODEC, Up.AssetRemoved.class);
    public static final MessageType<Up.AssetNoted> ASSET_NOTED =
            MessageType.of(Up_AssetNotedIntrabuf.CODEC, Up.AssetNoted.class);
    public static final MessageType<Up.DataChanged> DATA_CHANGED =
            MessageType.of(Up_DataChangedIntrabuf.CODEC, Up.DataChanged.class);
    public static final MessageType<Up.ForkState> FORK_STATE =
            MessageType.of(Up_ForkStateIntrabuf.CODEC, Up.ForkState.class);
    public static final MessageType<Up.ForkSwitched> FORK_SWITCHED =
            MessageType.of(Up_ForkSwitchedIntrabuf.CODEC, Up.ForkSwitched.class);
    public static final MessageType<Up.CompactionSet> COMPACTION_SET =
            MessageType.of(Up_CompactionSetIntrabuf.CODEC, Up.CompactionSet.class);
    public static final MessageType<Up.Compacting> COMPACTING =
            MessageType.of(Up_CompactingIntrabuf.CODEC, Up.Compacting.class);

    /** Every type, down and up: a test walks this to round-trip each one. */
    public static final java.util.List<MessageType<?>> ALL = java.util.List.of(
            ATTACH, SYNC, SYNCED, ACCOUNT_STATE, SAY, INTERRUPT, ANSWER, ANSWER_ALWAYS, BRANCH, MERGE, ABANDON,
            RESUME, STOP, ADD_ASSET, REMOVE_ASSET, NOTE_ASSET, CHANGE_DATA, SET_FORKING,
            RUN_FORK, SET_COMPACTION, UNDO_DATA,
            HUMAN_SAID, RELEASED, STARTED, THINKING, TEXT_DELTA, ASSISTANT_TEXT, TOOL_STARTED, TOOL_ENDED,
            ASK_OPENED, ASK_SETTLED, NOTE, FAILED, SIGN_IN_LOST, TURN_ENDED, PROCESS_ENDED, BRANCHED, MERGED,
            ABANDONED, RESUMED, STATUS, SNAPSHOT, STOPPING, ASSET_ADDED, ASSET_REMOVED, ASSET_NOTED,
            DATA_CHANGED, FORK_STATE, FORK_SWITCHED, COMPACTION_SET, COMPACTING);

    // ---- a window's inbox (slice 4a): not a session's, so in a registry of its own

    public static final MessageType<Inbox.Show> SHOW = MessageType.of(Inbox_ShowIntrabuf.CODEC, Inbox.Show.class);
    public static final MessageType<Inbox.Showing> SHOWING =
            MessageType.of(Inbox_ShowingIntrabuf.CODEC, Inbox.Showing.class);

    /** Every inbox type: a test walks this to round-trip each one. */
    public static final java.util.List<MessageType<?>> INBOX = java.util.List.of(SHOW, SHOWING);

    /** A registry holding a window inbox's message types. */
    public static MessageRegistry inboxRegistry() {
        ArrayMessageRegistry r = new ArrayMessageRegistry();
        for (MessageType<?> t : INBOX) {
            r.register(t);
        }
        return r;
    }

    /** A registry holding every session message type. */
    public static MessageRegistry registry() {
        ArrayMessageRegistry r = new ArrayMessageRegistry();
        for (MessageType<?> t : ALL) {
            r.register(t);
        }
        return r;
    }

    /**
     * Where a handler for one type of message is put: a conduit's subscription, or in a test, a table that calls it
     * on the spot. Lets the code that handles the messages be written once for both.
     */
    public interface Hearing {

        <T> void on(MessageType<T> type, Consumer<T> handler);
    }
}
