package dev.vexelray.maistro;

import dev.vexelray.maistro.host.HostServer;
import dev.vexelray.maistro.host.Launch;
import dev.vexelray.maistro.tools.Toolset;
import sibarum.atchung.Sender;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Where the {@link Client} gets a session host to attach to (docs/sessions.md, slice 3a): at startup, the one this
 * window should show, and on Resume, a new one. Asked on the GUI thread, so it never waits on a process: an answer it
 * can give at once is returned, and one it cannot comes back later as {@link Work.HostOpened}.
 */
interface HostOpener extends AutoCloseable {

    /**
     * A host for attempt {@code attempt}: running already if {@code fresh} is false and one fits, else a new one.
     *
     * @return its address now, or empty when the answer comes later as {@link Work.HostOpened}
     */
    Optional<String> open(long attempt, boolean fresh);

    /** The window is closing: a host this opener runs in the window's process ends with it. */
    @Override
    default void close() {
    }

    /**
     * Hosts in processes of their own ({@code --host=process}), found or started under {@code sessions} by the
     * {@link OpenSessionHost} job, since starting one is a process to wait on.
     */
    final class Processes implements HostOpener {

        private final Sender<Work.OpenHost> opens;
        private final Path sessions;
        private final Launch launch;

        Processes(Sender<Work.OpenHost> opens, Path sessions, Launch launch) {
            this.opens = opens;
            this.sessions = sessions;
            this.launch = launch;
        }

        @Override
        public Optional<String> open(long attempt, boolean fresh) {
            opens.send(new Work.OpenHost(attempt, sessions, launch, fresh));
            return Optional.empty();
        }
    }

    /**
     * A host in the window's process ({@code --host=local}, and the headless tests): started at once on the in-VM
     * transport, a new one each time, the last ended when the next starts, when it is told to stop, or when the window
     * closes.
     */
    final class InProcess implements HostOpener {

        private final Launch launch;
        private final Supplier<Toolset> tools;
        private final Path conversations;
        /** The host running now, or null. Guarded by this. */
        private HostServer current;

        InProcess(Launch launch, Supplier<Toolset> tools, Path conversations) {
            this.launch = launch;
            this.tools = tools;
            this.conversations = conversations;
        }

        @Override
        public Optional<String> open(long attempt, boolean fresh) {
            HostServer next;
            synchronized (this) {
                if (current != null && !fresh) {
                    return Optional.of(current.endpoint());
                }
                end();
                next = HostServer.start("maistro-session-" + UUID.randomUUID(), launch, tools.get(), conversations);
                current = next;
            }
            next.whenStopped(() -> ended(next));
            return Optional.of(next.endpoint());
        }

        /** The host running now, for a test to drive as a process's reader would; null before the first. */
        synchronized HostServer current() {
            return current;
        }

        private void ended(HostServer server) {
            synchronized (this) {
                if (current == server) {
                    current = null;
                }
            }
            server.close();
        }

        private void end() {
            if (current != null) {
                HostServer was = current;
                current = null;
                was.close();
            }
        }

        @Override
        public synchronized void close() {
            end();
        }
    }

    /** One host already running at {@code endpoint}: a test's. Resume attaches to it again. */
    record Fixed(String endpoint) implements HostOpener {

        @Override
        public Optional<String> open(long attempt, boolean fresh) {
            return Optional.of(endpoint);
        }
    }
}
