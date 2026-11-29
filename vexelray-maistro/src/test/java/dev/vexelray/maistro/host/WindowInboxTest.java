package dev.vexelray.maistro.host;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A window's inbox (docs/sessions.md, slice 4a): a window listens and says where; a host started as it was asks it to
 * show a conversation, and it is told; once it closes, it is found no more and its folder is gone.
 */
class WindowInboxTest {

    @TempDir
    Path home;

    private static final Launch LAUNCH = new Launch("C:/x/claude.exe", "", "default", "");

    private Path windows() {
        return home.resolve("windows");
    }

    @Test
    void aHostAsksTheRunningWindowToShowAConversation() throws Exception {
        List<String> shown = new CopyOnWriteArrayList<>();
        Path folder;
        try (WindowInbox inbox = WindowInbox.listen(windows(), LAUNCH, shown::add)) {
            List<HostDiscovery.Entry> live = HostDiscovery.live(HostDiscovery.WINDOW, windows());
            assertEquals(1, live.size(), "the window says where its inbox is");
            assertEquals(ProcessHandle.current().pid(), live.getFirst().pid());
            assertEquals(inbox.endpoint(), live.getFirst().endpoint());
            folder = live.getFirst().dir();

            Optional<HostDiscovery.Entry> told = WindowInbox.show(windows(), LAUNCH, "20261129-101500-ab12");
            assertTrue(told.isPresent(), "it took it");
            assertEquals(List.of("20261129-101500-ab12"), shown);
        }
        assertTrue(HostDiscovery.live(HostDiscovery.WINDOW, windows()).isEmpty(), "closed, it is found no more");
        assertFalse(Files.exists(folder), "and its folder, its alone, is gone");
        assertTrue(WindowInbox.show(windows(), LAUNCH, "x").isEmpty(), "with no window running, nobody is told");
    }

    @Test
    void aWindowStartedOnAnotherLaunchIsNotAsked() throws Exception {
        List<String> shown = new CopyOnWriteArrayList<>();
        try (WindowInbox inbox = WindowInbox.listen(windows(), LAUNCH, shown::add)) {
            assertTrue(WindowInbox.show(windows(), new Launch("other-claude.exe", "", "", ""), "x").isEmpty());
            assertTrue(shown.isEmpty());
        }
    }

    @Test
    void aWindowThatEndedWithoutClosingLeavesNothingToAsk() throws Exception {
        Path stale = Files.createDirectories(windows().resolve("12345"));
        Files.writeString(stale.resolve("window.info"), "protocol=" + HostDiscovery.WINDOW.protocol()
                + "\npid=12345\nstarted=x\nendpoint=uds:/gone\n");
        Files.writeString(stale.resolve("window.lock"), "");
        assertTrue(WindowInbox.show(windows(), new Launch("", "", "", ""), "x").isEmpty());
        assertFalse(Files.exists(stale), "its files and its folder are cleared");
    }
}
