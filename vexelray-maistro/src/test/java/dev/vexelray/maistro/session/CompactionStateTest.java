package dev.vexelray.maistro.session;

import dev.vexelray.maistro.agent.Compaction;
import dev.vexelray.maistro.archive.Conversation;
import dev.vexelray.maistro.archive.ConversationCodec;
import dev.vexelray.maistro.wire.Up;
import dev.vexelray.maistro.wire.Wire;
import org.junit.jupiter.api.Test;
import sibarum.elektro.queue.message.MessageType;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * The conversation's compaction (docs/sessions.md, <i>Compaction</i>): folded from the host's events, carried whole in
 * a snapshot, saved with the conversation, and taken back on a resume.
 */
class CompactionStateTest {

    private static final Map<MessageType<?>, BiFunction<SessionState, Up.Event, SessionState>> FOLDS = new HashMap<>();

    static {
        SessionFold.each(new SessionFold.Sink() {
            @Override
            @SuppressWarnings("unchecked")
            public <T extends Up.Event> void on(MessageType<T> type, BiFunction<SessionState, T, SessionState> fold) {
                FOLDS.put(type, (st, e) -> fold.apply(st, (T) e));
            }
        });
    }

    private static SessionState fold(SessionState st, MessageType<?> type, Up.Event e) {
        return FOLDS.get(type).apply(st, e);
    }

    private static final Compaction SEVENTY = new Compaction(true, 70, 200_000, Compaction.KEEP);

    @Test
    void aNewConversationCompactsAsClaudeCodeDoesUntilTheHostSaysOtherwise() {
        SessionState st = SessionState.startingAt(1);
        assertEquals(Compaction.CLAUDE_CODE, st.compaction());
        st = fold(st, Wire.COMPACTION_SET, new Up.CompactionSet(1, "", true, 70, 200_000, Compaction.KEEP));
        assertEquals(SEVENTY, st.compaction());
    }

    @Test
    void compactingIsWhatTheStrandIsDoingUntilTheTurnGoesOn() {
        SessionState st = SessionState.startingAt(1);
        st = fold(st, Wire.COMPACTING, new Up.Compacting(1, SessionState.MAIN));
        assertEquals(SessionFold.COMPACTING, st.main().activity());
        assertEquals(true, st.main().busy());
        st = fold(st, Wire.THINKING, new Up.Thinking(2, SessionState.MAIN));
        assertEquals("thinking", st.main().activity());
    }

    @Test
    void aSnapshotCarriesIt() {
        SessionState st = SessionState.startingAt(1).withCompaction(new Compaction(false, 0, 0, "Keep every path."));
        assertEquals(st.compaction(), SessionCodec.decode(SessionCodec.encode(st)).compaction());
    }

    @Test
    void itIsSavedWithTheConversationAndAnOlderFileCompactsAsClaudeCodeDoes() {
        Conversation saved = SessionState.startingAt(1).withCompaction(SEVENTY).saved(2);
        assertEquals(SEVENTY, saved.compaction());
        String json = ConversationCodec.encode(saved);
        assertFalse(json.contains("\"keep\""), "the default instructions are not written into every file");
        assertEquals(SEVENTY, ConversationCodec.decode(json).compaction());
        assertEquals(Compaction.CLAUDE_CODE, ConversationCodec.decode("{\"id\":\"x\",\"format\":4}").compaction());
        Compaction none = new Compaction(true, 0, 0, "");
        assertEquals(none, ConversationCodec.decode(ConversationCodec.encode(
                SessionState.startingAt(1).withCompaction(none).saved(2))).compaction(), "keeping nothing is kept");
    }

    @Test
    void resumingTakesTheConversationsCompaction() {
        String json = ConversationCodec.encode(SessionState.startingAt(1).withCompaction(SEVENTY).saved(2));
        SessionState resumed = fold(SessionState.startingAt(3), Wire.RESUMED, new Up.Resumed(5, "", json));
        assertEquals(SEVENTY, resumed.compaction());
    }
}
