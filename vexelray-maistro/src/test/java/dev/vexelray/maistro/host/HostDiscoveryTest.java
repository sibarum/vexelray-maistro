package dev.vexelray.maistro.host;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A host says where it listens while it holds its lock, and files it left behind are cleared, not followed. */
class HostDiscoveryTest {

    @TempDir
    Path sessions;

    private static final Launch LAUNCH = new Launch("C:/x/claude.exe", "opus", "default", "C:/work");

    @Test
    void aPublishedHostIsFoundUntilItCloses() throws Exception {
        Path dir = sessions.resolve("s1");
        try (HostDiscovery d = HostDiscovery.publish(dir, "uds:/tmp/x.sock", LAUNCH)) {
            Optional<HostDiscovery.Entry> e = HostDiscovery.read(dir);
            assertTrue(e.isPresent());
            assertEquals("uds:/tmp/x.sock", e.get().endpoint());
            assertEquals(ProcessHandle.current().pid(), e.get().pid());
            assertEquals(LAUNCH, e.get().launch());
            assertEquals(List.of(e.get()), HostDiscovery.live(sessions));
        }
        assertTrue(HostDiscovery.read(dir).isEmpty());
        assertFalse(Files.exists(dir.resolve(HostDiscovery.INFO)));
    }

    @Test
    void aSecondHostOfOneSessionIsRefused() throws Exception {
        Path dir = sessions.resolve("s1");
        try (HostDiscovery d = HostDiscovery.publish(dir, "tcp:1", LAUNCH)) {
            assertThrows(java.io.IOException.class, () -> HostDiscovery.publish(dir, "tcp:2", LAUNCH));
        }
    }

    @Test
    void filesLeftByAHostThatEndedAreClearedAndNotFollowed() throws Exception {
        Path dir = Files.createDirectories(sessions.resolve("crashed"));
        Files.writeString(dir.resolve(HostDiscovery.INFO), "protocol=" + HostDiscovery.PROTOCOL
                + "\npid=1\nstarted=x\nendpoint=uds:/gone\n");
        Files.writeString(dir.resolve(HostDiscovery.LOCK), "");
        Files.writeString(dir.resolve(HostDiscovery.SOCKET), "");
        assertTrue(HostDiscovery.live(sessions).isEmpty());
        assertFalse(Files.exists(dir.resolve(HostDiscovery.INFO)));
        assertFalse(Files.exists(dir.resolve(HostDiscovery.LOCK)));
        assertFalse(Files.exists(dir.resolve(HostDiscovery.SOCKET)));
        assertTrue(Files.isDirectory(dir), "the session's folder stays: it is the session's, not the host's");
    }

    @Test
    void everyRunningHostIsListed() throws Exception {
        try (HostDiscovery a = HostDiscovery.publish(sessions.resolve("a"), "tcp:1", LAUNCH);
             HostDiscovery b = HostDiscovery.publish(sessions.resolve("b"), "tcp:2", LAUNCH)) {
            assertEquals(2, HostDiscovery.live(sessions).size());
        }
    }
}
