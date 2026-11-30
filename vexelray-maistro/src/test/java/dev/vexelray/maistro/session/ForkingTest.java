package dev.vexelray.maistro.session;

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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The conversation's switch for the fork that keeps its lists current (docs/sessions.md, <i>The fork that keeps it
 * current</i>): folded from the host's events, carried whole in a snapshot, and saved with the conversation.
 */
class ForkingTest {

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

    @Test
    void theSwitchIsFoldedAndARunsNewsLeavesItAsItWas() {
        SessionState st = SessionState.startingAt(1);
        assertTrue(st.fork().on(), "on until the person says otherwise");
        st = fold(st, Wire.FORK_SWITCHED, new Up.ForkSwitched(1, "", false));
        assertFalse(st.fork().on());
        st = fold(st, Wire.FORK_STATE, new Up.ForkState(2, "", Forking.STOPPED, "stopped", 2, 0.03, 0));
        assertEquals(new Forking(Forking.STOPPED, "stopped", 2, 0.03, false), st.fork());
        assertTrue(st.fork().stopped());
    }

    @Test
    void aSnapshotCarriesTheSwitch() {
        SessionState st = SessionState.startingAt(1).withFork(f -> new Forking(Forking.DONE, "1 change", 1, 0.1, false));
        assertEquals(st.fork(), SessionCodec.decode(SessionCodec.encode(st)).fork());
    }

    @Test
    void theSwitchIsSavedWithTheConversationAndAnOlderFileKeepsItsListsCurrent() {
        SessionState off = SessionState.startingAt(1).withFork(f -> f.switched(false));
        assertTrue(off.worthKeeping(), "turning it off is worth a save with nothing said");
        Conversation saved = off.saved(2);
        assertFalse(saved.keepLists());
        Conversation back = ConversationCodec.decode(ConversationCodec.encode(saved));
        assertFalse(back.keepLists());
        assertFalse(SessionState.resumed(back).fork().on());
        assertTrue(ConversationCodec.decode("{\"id\":\"x\",\"format\":3}").keepLists());
    }

    @Test
    void resumingTakesTheConversationsSwitchAndKeepsWhatTheForksCost() {
        SessionState st = SessionState.startingAt(1).withFork(f -> new Forking(Forking.IDLE, "", 3, 0.25, true));
        String json = ConversationCodec.encode(st.withFork(f -> f.switched(false)).saved(2));
        SessionState resumed = fold(st, Wire.RESUMED, new Up.Resumed(5, "", json));
        assertEquals(new Forking(Forking.IDLE, "", 3, 0.25, false), resumed.fork());
    }
}
