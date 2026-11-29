package dev.vexelray.maistro.host;

import dev.vexelray.maistro.spi.Tray;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a session host's icon says, and the window its Open in Maistro starts (docs/sessions.md, slice 3c). */
class HostIconTest {

    @Test
    void theTooltipNamesTheConversation() {
        assertEquals("Maistro · a new conversation", HostProcess.tooltip(""));
        assertEquals("Maistro · Fix the build", HostProcess.tooltip("Fix the build"));
        assertTrue(Tray.fit(HostProcess.tooltip("z".repeat(500))).length() <= Tray.TIP_MAX,
                "cut to what the notification area shows");
    }

    @Test
    void openInMaistroStartsAWindowOnThisConversationWithTheHostsLaunch() {
        Launch launch = new Launch("C:/x/claude.exe", "opus", "acceptEdits", "C:/work");
        assertEquals(List.of("--open=20261129-101500-ab12", "--claude=C:/x/claude.exe", "--model=opus",
                "--permissionMode=acceptEdits", "--cwd=C:/work"),
                HostProcess.windowArguments("20261129-101500-ab12", launch));
        assertEquals(List.of(HostProcess.OPEN, HostProcess.STOP), List.of("Open in Maistro", "Stop"));
    }

    @Test
    void theIconIsNamedByItsConversation() {
        assertEquals("maistro-session 20261129-101500-ab12", HostProcess.iconName("20261129-101500-ab12"));
    }
}
