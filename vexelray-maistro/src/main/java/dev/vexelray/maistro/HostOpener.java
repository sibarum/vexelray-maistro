package dev.vexelray.maistro;

import dev.vexelray.maistro.archive.ConversationFiles;
import dev.vexelray.maistro.host.HostServer;
import dev.vexelray.maistro.host.Launch;
import dev.vexelray.maistro.host.RemoteHost;
import dev.vexelray.maistro.tools.SessionDesk;
import dev.vexelray.maistro.tools.Toolset;
import sibarum.atchung.Sender;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;

/**
 * Where the {@link Client} gets a session host to attach to (docs/sessions.md, slices 3a and 3b): one host per
 * conversation, each on the conversation's session folder. At startup, the one this window should show; then the one
 * of whichever conversation it opens. Asked on the GUI thread, so it never waits on a process: an answer it can give
 * at once is returned, and one it cannot comes back later as {@link Work.HostOpened}.
 */
interface HostOpener extends AutoCloseable {

    /**
     * A host for attempt {@code attempt}: the one of conversation {@code conversation}, started on its folder if none
     * runs it; or, {@code conversation} empty, the newest running for this window, else one on a new conversation.
     *
     * @return its address now, or empty when the answer comes later as {@link Work.HostOpened}
     */
    Optional<String> open(long attempt, String conversation);

    /**
     * This window's inbox, where hosts this opener's window attaches to ask it to show their conversation (slice 4a);
     * empty where those hosts show no icon to ask from (in this process, or a test's).
     */
    default Optional<Work.OpenInbox> inbox() {
        return Optional.empty();
    }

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
        private final Path old;
        private final Path windows;
        private final Launch launch;

        /**
         * @param old     where conversations were saved before session folders, moved into them before a host is opened
         * @param windows where the windows' inboxes are found, this one's among them
         */
        Processes(Sender<Work.OpenHost> opens, Path sessions, Path old, Path windows, Launch launch) {
            this.opens = opens;
            this.sessions = sessions;
            this.old = old;
            this.windows = windows;
            this.launch = launch;
        }

        @Override
        public Optional<String> open(long attempt, String conversation) {
            opens.send(new Work.OpenHost(attempt, sessions, old, launch, conversation));
            return Optional.empty();
        }

        @Override
        public Optional<Work.OpenInbox> inbox() {
            return Optional.of(new Work.OpenInbox(windows, launch));
        }
    }

    /**
     * Hosts in the window's process ({@code --host=local}, and the headless tests), one per conversation, each on its
     * session folder under {@code sessions} and on the in-VM transport, started at once. Each runs until it is told to
     * stop or the window closes, as one in a process of its own runs until its idle limit.
     */
    final class InProcess implements HostOpener {

        private final Launch launch;
        /** The tools for a host on a session folder, their config in that folder, changing that host's assets. */
        private final BiFunction<Path, SessionDesk, Toolset> tools;
        private final Path sessions;
        /** The hosts running, by conversation, oldest first. Guarded by this. */
        private final Map<String, HostServer> running = new LinkedHashMap<>();
        /** How many hosts are ending on a thread of their own, told to stop. Guarded by this. */
        private int ending;
        /** The host last opened, which the window is attached to. Guarded by this. */
        private HostServer current;

        InProcess(Launch launch, BiFunction<Path, SessionDesk, Toolset> tools, Path sessions) {
            this.launch = launch;
            this.tools = tools;
            this.sessions = sessions;
        }

        @Override
        public Optional<String> open(long attempt, String conversation) {
            HostServer host;
            boolean started = false;
            synchronized (this) {
                if (conversation.isEmpty()) {
                    host = current != null ? current : null;
                    conversation = host != null ? host.state().meta().id() : RemoteHost.newConversationId();
                } else {
                    host = running.get(conversation);
                }
                if (host == null) {
                    Path folder = ConversationFiles.folder(sessions, conversation);
                    host = HostServer.start("maistro-session-" + UUID.randomUUID(), launch,
                            desk -> tools.apply(folder, desk), folder);
                    running.put(conversation, host);
                    started = true;
                }
                current = host;
            }
            if (started) {
                HostServer h = host;
                String id = conversation;
                h.whenStopped(() -> ended(id, h));
            }
            return Optional.of(host.endpoint());
        }

        /** The host the window was last given, for a test to drive as a process's reader would; null before. */
        synchronized HostServer current() {
            return current;
        }

        /** The host of conversation {@code id}, if one runs it. */
        synchronized Optional<HostServer> running(String id) {
            return Optional.ofNullable(running.get(id));
        }

        /**
         * End the host of conversation {@code id}, if one runs it, as stopping it would: it saves and goes, and the
         * conversation is paused. For a test that wants a conversation only its folder holds.
         */
        void stop(String id) {
            HostServer h;
            synchronized (this) {
                h = running.get(id);
            }
            if (h != null) {
                ended(id, h);
            }
        }

        private void ended(String id, HostServer server) {
            synchronized (this) {
                running.remove(id, server);
                if (current == server) {
                    current = null;
                }
                ending++;
            }
            try {
                server.close();
            } finally {
                synchronized (this) {
                    ending--;
                    notifyAll();
                }
            }
        }

        /**
         * Every host ends, and this waits, a few seconds at most, for any still ending on a thread of its own (one
         * just told to stop), so nothing of theirs is written after the window has closed.
         */
        @Override
        public void close() {
            List<HostServer> all;
            synchronized (this) {
                all = new ArrayList<>(running.values());
                running.clear();
                current = null;
            }
            all.forEach(HostServer::close);
            long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            synchronized (this) {
                while (ending > 0) {
                    long left = (until - System.nanoTime()) / 1_000_000L;
                    if (left <= 0) {
                        break;
                    }
                    try {
                        wait(left);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }
    }

    /** One host already running at {@code endpoint}: a test's. Any conversation, and Resume, attach to it again. */
    record Fixed(String endpoint) implements HostOpener {

        @Override
        public Optional<String> open(long attempt, String conversation) {
            return Optional.of(endpoint);
        }
    }
}
