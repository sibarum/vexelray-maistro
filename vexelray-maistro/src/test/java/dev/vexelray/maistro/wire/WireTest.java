package dev.vexelray.maistro.wire;

import org.junit.jupiter.api.Test;
import sibarum.elektro.queue.message.MessageType;
import sibarum.elektro.queue.wire.WireBufferReader;
import sibarum.elektro.queue.wire.WireBufferWriter;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every session message survives its generated codec, and no two share an id. */
class WireTest {

    private static <T> void roundTrips(MessageType<T> type, T value) {
        WireBufferWriter out = new WireBufferWriter();
        type.codec().encode(value, out);
        T back = type.codec().decode(new WireBufferReader(out.toByteArray()));
        assertEquals(value, back, type.name());
    }

    @Test
    void everyDownMessageRoundTrips() {
        roundTrips(Wire.ATTACH, new Down.Attach(42));
        roundTrips(Wire.SYNC, new Down.Sync());
        roundTrips(Wire.SYNCED, new Down.Synced(7));
        roundTrips(Wire.ACCOUNT_STATE, new Down.AccountState(true));
        roundTrips(Wire.SAY, new Down.Say("b1", "Why?", "You are a branch...\n\nWhy?", List.of("from · Alpha"), 2));
        roundTrips(Wire.INTERRUPT, new Down.Interrupt("main"));
        roundTrips(Wire.ANSWER, new Down.Answer("main", "req-1", false));
        roundTrips(Wire.ANSWER_ALWAYS, new Down.AnswerAlways("main", "req-1", 1));
        roundTrips(Wire.BRANCH, new Down.Branch("kv-cache"));
        roundTrips(Wire.MERGE, new Down.Merge("b2"));
        roundTrips(Wire.ABANDON, new Down.Abandon("b2"));
        roundTrips(Wire.RESUME, new Down.Resume("{\"id\":\"x\"}"));
        roundTrips(Wire.ADD_ASSET, new Down.AddAsset("C:/work/lib", "the shared library"));
        roundTrips(Wire.REMOVE_ASSET, new Down.RemoveAsset("C:/work/lib"));
        roundTrips(Wire.NOTE_ASSET, new Down.NoteAsset("C:/work/lib", ""));
        roundTrips(Wire.CHANGE_DATA, new Down.ChangeData("add_item", "", "tasks", "Fix the build", false, -1));
    }

    @Test
    void everyUpEventRoundTrips() {
        roundTrips(Wire.HUMAN_SAID, new Up.HumanSaid(1, "main", "héllo · ✓", List.of("a", "b"), true, 1));
        roundTrips(Wire.RELEASED, new Up.Released(2, "main"));
        roundTrips(Wire.STARTED, new Up.Started(3, "main", "sess", "claude-opus-5-5", "C:/work"));
        roundTrips(Wire.THINKING, new Up.Thinking(4, "b1"));
        roundTrips(Wire.TEXT_DELTA, new Up.TextDelta(5, "main", "Hel"));
        roundTrips(Wire.ASSISTANT_TEXT, new Up.AssistantText(6, "main", "```maistro-map\nnode a \"A\"\n```"));
        roundTrips(Wire.TOOL_STARTED, new Up.ToolStarted(7, "main", "tu1", "Bash", "ls -la"));
        roundTrips(Wire.TOOL_ENDED, new Up.ToolEnded(8, "main", "tu1", "boom …", true));
        roundTrips(Wire.ASK_OPENED, new Up.AskOpened(9, "main", "r1", "tu1", "Bash", "rm -rf build", List.of()));
        roundTrips(Wire.ASK_SETTLED, new Up.AskSettled(10, "main", "r1", true, "Always allow Bash(ls)", "Bash"));
        roundTrips(Wire.NOTE, new Up.Note(11, "main", "Slow down", true));
        roundTrips(Wire.FAILED, new Up.Failed(12, "main", "Claude Code was not found"));
        roundTrips(Wire.SIGN_IN_LOST, new Up.SignInLost(13, "main", "Not logged in", 1, true));
        roundTrips(Wire.TURN_ENDED, new Up.TurnEnded(14, "main", false, "error_during_execution", 0.0123, 2, 12345L,
                678L, true, false));
        roundTrips(Wire.PROCESS_ENDED, new Up.ProcessEnded(15, "main", -1));
        roundTrips(Wire.BRANCHED, new Up.Branched(16, "b1", "a"));
        roundTrips(Wire.MERGED, new Up.Merged(17, "b1"));
        roundTrips(Wire.ABANDONED, new Up.Abandoned(18, "b1"));
        roundTrips(Wire.SNAPSHOT, new Up.Snapshot(20, "", "{\"format\":1}"));
        roundTrips(Wire.STOPPING, new Up.Stopping(21, ""));
        roundTrips(Wire.STOP, new Down.Stop());
        roundTrips(Wire.RESUMED, new Up.Resumed(20, "", "{}"));
        roundTrips(Wire.STATUS, new Up.Status(21, "", "Interrupted"));
        roundTrips(Wire.ASSET_ADDED, new Up.AssetAdded(22, "", "folder", "C:/work/lib", "the library", "person", 5L));
        roundTrips(Wire.ASSET_REMOVED, new Up.AssetRemoved(23, "", "C:/work/lib"));
        roundTrips(Wire.ASSET_NOTED, new Up.AssetNoted(24, "", "https://example.com", "docs"));
        roundTrips(Wire.DATA_CHANGED, new Up.DataChanged(25, "", "tick_item", "i3", "", "", true, -1, "agent", 2L, 9L, 0L));
        roundTrips(Wire.DATA_CHANGED, new Up.DataChanged(26, "", "restore_item", "i3", "tasks", "Fix it", true, 2, "person", 7L, 9L, 6L));
        roundTrips(Wire.FORK_STATE, new Up.ForkState(26, "", "done", "2 changes", 3, 0.0421, 2));
        roundTrips(Wire.FORK_SWITCHED, new Up.ForkSwitched(27, "", false));
        roundTrips(Wire.SET_FORKING, new Down.SetForking(false));
        roundTrips(Wire.RUN_FORK, new Down.RunFork());
        roundTrips(Wire.SET_COMPACTION, new Down.SetCompaction(true, 70, 200_000L));
        roundTrips(Wire.UNDO_DATA, new Down.UndoData(12L));
        roundTrips(Wire.COMPACTION_SET, new Up.CompactionSet(28, "", false, 0, 0L, "Keep every path."));
        roundTrips(Wire.COMPACTING, new Up.Compacting(29, "main"));
    }

    @Test
    void everyTypeHasAnIdOfItsOwnAndTheRegistryHoldsThemAll() {
        Set<Integer> ids = new HashSet<>();
        for (MessageType<?> t : Wire.ALL) {
            assertTrue(ids.add(t.id()), "id " + t.id() + " is taken twice, the second time by " + t.name());
            assertTrue(t.id() >= 2000 && t.id() < 2200, t.name() + " is outside the session's range");
        }
        assertEquals(51, ids.size(), "21 down and 30 up");
        Wire.registry();
    }
}
