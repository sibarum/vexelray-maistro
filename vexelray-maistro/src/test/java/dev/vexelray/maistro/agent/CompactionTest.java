package dev.vexelray.maistro.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CompactionTest {

    @Test
    void saidNothingClaudeCodesOwnThresholdWithTheDefaultInstructions() {
        Compaction c = Compaction.parse("", "", "");
        assertEquals(Compaction.CLAUDE_CODE, c);
        assertTrue(c.environment().isEmpty(), "the person's own variables are left as they are");
        assertTrue(c.prompt().startsWith("## Compact Instructions\n"));
        assertTrue(c.prompt().contains("error messages"));
    }

    @Test
    void aShareAndAWindowBecomeClaudeCodesVariables() {
        Compaction c = Compaction.parse("70%", "200k", "");
        Map<String, String> env = c.environment();
        assertEquals("70", env.get("CLAUDE_AUTOCOMPACT_PCT_OVERRIDE"));
        assertEquals("200000", env.get("CLAUDE_CODE_AUTO_COMPACT_WINDOW"));
        assertTrue(env.containsKey("DISABLE_AUTO_COMPACT"), "one inherited would undo the share");
        assertEquals(null, env.get("DISABLE_AUTO_COMPACT"));
        assertEquals(50, Compaction.parse(" 50 ", "", "").percent());
        assertEquals(1_000_000, Compaction.parse("", "1m", "").window());
    }

    @Test
    void offTurnsAutomaticCompactionOffAndNothingElse() {
        Compaction c = Compaction.parse("OFF", "200000", "");
        assertFalse(c.auto());
        assertEquals(Map.of("DISABLE_AUTO_COMPACT", "1"), c.environment());
    }

    @Test
    void whatTheSummaryKeepsCanBeSaidOrDropped() {
        assertEquals("## Compact Instructions\nKeep every path.", Compaction.parse("", "", "Keep every path.").prompt());
        assertEquals("", Compaction.parse("", "", "none").prompt());
    }

    @Test
    void whatDoesNotReadIsClaudeCodesOwn() {
        for (String at : new String[] {"0%", "101%", "seventy", "%"}) {
            assertEquals(0, Compaction.parse(at, "", "").percent(), at);
            assertTrue(Compaction.parse(at, "", "").auto(), at);
        }
        for (String window : new String[] {"-5", "lots", "k", "0"}) {
            assertEquals(0, Compaction.parse("", window, "").window(), window);
        }
    }

    @Test
    void whatTheWindowShowsReadsBackAsItself() {
        for (Compaction c : new Compaction[] {Compaction.CLAUDE_CODE, new Compaction(false, 0, 0, ""),
                new Compaction(true, 70, 0, ""), new Compaction(true, 70, 200_000, ""),
                new Compaction(true, 0, 200_000, "")}) {
            assertEquals(Optional.of(c), Compaction.fromSaid(c.said(), c.keep()), c.said());
        }
        assertEquals("Claude Code's", Compaction.CLAUDE_CODE.said());
        assertEquals("70% of 200,000", new Compaction(true, 70, 200_000, "").said());
        assertEquals("off", new Compaction(false, 50, 200_000, "").said(), "off says nothing of a threshold");
    }

    @Test
    void whatAPersonTypesReads() {
        assertEquals(Optional.of(new Compaction(true, 60, 150_000, "k")), Compaction.fromSaid(" 60 % of 150k ", "k"));
        assertEquals(Optional.of(new Compaction(true, 0, 0, "k")), Compaction.fromSaid("Default", "k"));
        assertEquals(Optional.of(new Compaction(true, 0, 0, "k")), Compaction.fromSaid("claude code’s", "k"));
        assertEquals(Optional.of(new Compaction(false, 0, 0, "k")), Compaction.fromSaid("OFF", "k"));
        for (String bad : new String[] {"seventy", "70", "0%", "101%", "70% of", "70% of lots", "off of 200k"}) {
            assertEquals(Optional.empty(), Compaction.fromSaid(bad, "k"), bad);
        }
    }

    @Test
    void theChildGetsTheVariablesAndLosesAnInheritedOff() {
        Map<String, String> inherited = new HashMap<>(Map.of("DISABLE_AUTO_COMPACT", "1", "PATH", "x"));
        Map<String, String> env = AgentSession.Options.of(java.nio.file.Path.of("claude.exe"))
                .withEnvironment(Compaction.parse("60%", "", "").environment()).childEnvironment(inherited);
        assertEquals("60", env.get("CLAUDE_AUTOCOMPACT_PCT_OVERRIDE"));
        assertFalse(env.containsKey("DISABLE_AUTO_COMPACT"));
        assertEquals("x", env.get("PATH"));
    }
}
