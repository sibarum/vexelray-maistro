package dev.vexelray.maistro;

import dev.vexelray.maistro.chat.Transcript;
import dev.vexelray.maistro.chat.Turn;
import dev.vexelray.maistro.map.MapGraph;
import dev.vexelray.maistro.session.AgentInfo;
import dev.vexelray.maistro.session.MapState;
import dev.vexelray.maistro.session.Meta;
import dev.vexelray.maistro.session.SessionState;
import dev.vexelray.maistro.session.Strand;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Opening a conversation on its waiting ask (docs/sessions.md, slice 4b): once the session is in, the strand holding
 * the ask is put on screen, once.
 */
class LandOnAskTest {

    /** A conversation whose branch {@code b1} waits on the human to allow a Bash command. */
    private static SessionState askingOnABranch() {
        Transcript asking = Transcript.empty()
                .append(id -> Turn.tool(id, "Bash", "rm -rf build\nand more", "tu1").asking("r1", List.of()));
        Strand branch = new Strand("b1", "n1", "Tests", asking, "waiting for you: Bash", true, AgentInfo.NONE,
                MapGraph.EMPTY, List.of());
        return new SessionState(new Meta("20261129-101500-ab12", "Fix the build", 1L),
                List.of(Strand.MAIN_EMPTY, branch), MapState.EMPTY);
    }

    @Test
    void theWaitingAsksSayWhereEachIs() {
        assertEquals(List.of(new SessionState.WaitingAsk("b1", "r1", "Bash", "rm -rf build\nand more")),
                askingOnABranch().waitingAsks());
        assertTrue(new SessionState(new Meta("x", "", 1L), List.of(Strand.MAIN_EMPTY), MapState.EMPTY)
                .waitingAsks().isEmpty());
    }

    @Test
    void landingShowsTheStrandHoldingTheAskOnce() {
        Doc landing = Doc.initial().landingOnAsk().withSession(s -> askingOnABranch());
        assertEquals(Doc.MAIN, landing.showing(), "not before the session is in");
        Doc landed = landing.landed();
        assertEquals("b1", landed.showing(), "the branch, where Allow and Deny are");
        assertFalse(landed.landOnAsk(), "and only once");
        assertEquals(Doc.MAIN, landed.showing(Doc.MAIN).landed().showing(), "a later snapshot leaves the strand be");
    }

    @Test
    void notLandingLeavesTheStrandOnScreen() {
        assertEquals(Doc.MAIN, Doc.initial().withSession(s -> askingOnABranch()).landed().showing());
    }

    @Test
    void landingWithNoAskWaitingStaysPut() {
        Doc landed = Doc.initial().landingOnAsk().landed();
        assertEquals(Doc.MAIN, landed.showing());
        assertFalse(landed.landOnAsk());
    }
}
