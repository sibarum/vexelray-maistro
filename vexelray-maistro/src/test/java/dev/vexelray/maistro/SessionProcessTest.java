package dev.vexelray.maistro;

import dev.vexelray.maistro.chat.Turn;
import dev.vexelray.maistro.host.HostDiscovery;
import dev.vexelray.maistro.host.HostServer;
import dev.vexelray.maistro.host.Launch;
import dev.vexelray.maistro.host.RemoteHost;
import dev.vexelray.maistro.tools.McpServer;
import dev.vexelray.maistro.tools.Toolset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The session host over a process boundary (docs/sessions.md, slice 2): the same conversation over a Unix-domain socket
 * (or loopback TCP) as over the in-VM wire, and a real host process, started detached, that outlives the tree that
 * started it and is found again by its discovery file.
 */
class SessionProcessTest {

    @TempDir
    Path home;

    private final List<Runnable> queued = new CopyOnWriteArrayList<>();

    private Launch launch() {
        return new Launch(home.resolve("no-claude.exe").toString(), "", "", "");
    }

    private Toolset tools() {
        return new Toolset(List.of(new McpServer("maistro", "test", List.of())), home.resolve("mcp.json"));
    }

    private static void signedIn(Client client) throws InterruptedException {
        client.accountChecked(client.checkAccount().check(),
                new Doc.Account(Doc.Account.State.SIGNED_IN, "test", "", ""));
        assertTrue(client.sync());
    }

    private static List<String> transcript(Model model) {
        return model.doc().strand(Doc.MAIN).orElseThrow().transcript().turns().stream().map(Turn::text).toList();
    }

    /** A message, its turn, and a second window attaching late, all over {@code server}'s socket. */
    private void conversationOver(HostServer server) throws Exception {
        Model model = new Model();
        try (Client client = Client.connect(model, server.endpoint(), "")) {
            signedIn(client);
            client.send("hello");
            assertTrue(client.sync());
            assertEquals(List.of("hello"), transcript(model));
            assertEquals(1, queued.size(), "the host started the message's delivery");
        }
        Model second = new Model();
        try (Client late = Client.connect(second, server.endpoint(), "")) {
            assertTrue(late.sync());
            assertEquals(List.of("hello"), transcript(second), "a window opened later sees where it got to");
        }
    }

    @Test
    void overAUnixSocketTheConversationIsTheSame() throws Exception {
        try (HostServer server = HostServer.listen(home.resolve("s").resolve("host.sock"), launch(), desk -> tools(),
                queued::add, null)) {
            assertTrue(server.endpoint().startsWith("uds:"), server.endpoint());
            conversationOver(server);
        }
    }

    @Test
    void aSocketPathTooLongForAfUnixListensOnLoopbackTcp() throws Exception {
        Path deep = home;
        while (deep.toAbsolutePath().toString().length() < 120) {
            deep = deep.resolve("a-folder-deep-enough");
        }
        try (HostServer server = HostServer.listen(deep.resolve("host.sock"), launch(), desk -> tools(), queued::add, null)) {
            assertTrue(server.endpoint().startsWith("tcp:"), server.endpoint());
            conversationOver(server);
        }
    }

    @Test
    void aWindowLeavingDoesNotEndTheHostAndIsQuietThen() throws Exception {
        try (HostServer server = HostServer.listen(home.resolve("s").resolve("host.sock"), launch(), desk -> tools(),
                queued::add, null)) {
            Client client = Client.connect(new Model(), server.endpoint(), "");
            assertTrue(client.sync());
            assertFalse(server.quiet(), "a window is attached");
            client.close();
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!server.quiet() && System.nanoTime() < until) {
                Thread.onSpinWait();
            }
            assertTrue(server.quiet(), "no window, and nothing working");
        }
    }

    /** This test JVM's java, class path and Maistro's main: the program a window would start the host with. */
    private List<String> program() {
        List<String> p = new ArrayList<>();
        p.add(ProcessHandle.current().info().command().orElseThrow());
        p.add("--enable-native-access=ALL-UNNAMED");
        p.add("-Dmaistro.home=" + home.resolve("home"));
        p.add("-Dbuild.dir=" + home.resolve("build"));
        p.add("-cp");
        p.add(System.getProperty("java.class.path"));
        p.add(Maistro.class.getName());
        return p;
    }

    @Test
    void aHostStartedDetachedOutlivesTheTreeThatStartedItAndIsFoundAgain() throws Exception {
        Path sessions = home.resolve("sessions");
        RemoteHost started = RemoteHost.start(sessions.resolve("s1"), launch(), program());
        ProcessHandle host = ProcessHandle.of(started.pid()).orElseThrow();
        try {
            assertTrue(host.isAlive());
            assertTrue(ProcessHandle.current().descendants().noneMatch(p -> p.pid() == started.pid()),
                    "the host is no descendant of what started it, so ending that tree leaves it running");

            Model model = new Model();
            try (Client client = Client.connect(model, started.endpoint(), "")) {
                assertTrue(client.sync(), "the window attached to the host process and heard back");
                client.send("hello");
                assertTrue(client.sync());
                assertEquals(List.of("hello"), transcript(model));
            }
            started.close();
            assertTrue(host.isAlive(), "the window let it go, and it goes on");

            assertTrue(HostDiscovery.live(sessions).stream().noneMatch(e -> e.launch().equals(
                    new Launch("other-claude.exe", "", "", ""))), "a window on another CLI would not attach to it");
            try (RemoteHost again = RemoteHost.attachOrStart(sessions, launch())) {
                assertEquals(started.pid(), again.pid(), "a window opened later finds the same host");
                Model second = new Model();
                try (Client late = Client.connect(second, again.endpoint(), "")) {
                    assertTrue(late.sync());
                    assertEquals(List.of("hello"), transcript(second));
                }
            }
        } finally {
            // Stopped as a window stops it, so it takes its icon out of the notification area on the way: killed,
            // a process leaves its icon there until the pointer passes over it.
            try (Client stopper = Client.connect(new Model(), started.endpoint(), "")) {
                stopper.stop();
                host.onExit().get(30, TimeUnit.SECONDS);
            } catch (RuntimeException | java.util.concurrent.TimeoutException e) {
                host.destroy();
                host.onExit().get(30, TimeUnit.SECONDS);
            }
        }
        // Windows lets go of an ended process's file locks "depending upon available system resources" (LockFileEx),
        // so a moment after it has exited, not at once.
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (HostDiscovery.read(sessions.resolve("s1")).isPresent() && System.nanoTime() < until) {
            Thread.sleep(50);
        }
        assertTrue(HostDiscovery.read(sessions.resolve("s1")).isEmpty(), "an ended host is found no more");
    }
}
