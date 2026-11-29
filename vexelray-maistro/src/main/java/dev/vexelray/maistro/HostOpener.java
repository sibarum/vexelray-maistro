package dev.vexelray.maistro;

import dev.vexelray.maistro.archive.ConversationFiles;
import dev.vexelray.maistro.host.HostServer;
import dev.vexelray.maistro.host.Launch;
import dev.vexelray.maistro.host.RemoteHost;
import dev.vexelray.maistro.tools.Toolset;
import sibarum.atchung.Sender;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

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
        private final Launch launch;

        /**
         * @param old where conversations were saved before session folders, moved into them before a host is opened
         */
        Processes(Sender<Work.OpenHost> opens, Path sessions, Path old, Launch launch) {
            this.opens = opens;
            this.sessions = sessions;
            this.old = old;
            this.launch = launch;
        }

        @Override
        public Optional<String> open(long attempt, String conversation) {
            opens.send(new Work.OpenHost(attempt, sessions, old, launch, conversation));
            return Optional.empty();
        }
    }

    /**
     * Hosts in the window's process ({@code --host=local}, and the headless tests), one per conversation, each on its
     * session folder under {@code sessions} and on the in-VM transport, started at once. Each runs until it is told to
     * stop or the window closes, as one in a process of its own runs until its idle limit.
     */
    final class InProcess implements HostOpener {

        private final Launch launch;
        /** The tools for a host on a session folder, their config in that folder. */
        private final Function<Path, Toolset> tools;
        private final Path sessions;
        /** The hosts running, by conversation, oldest first. Guarded by this. */
        private final Map<String, HostServer> running = new LinkedHashMap<>();
        /** The host last opened, which the window is attached to. Guarded by this. */
        private HostServer current;

        InProcess(Launch launch, Function<Path, Toolset> tools, Path sessions) {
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
                    host = HostServer.start("maistro-session-" + UUID.randomUUID(), launch, tools.apply(folder),
                            folder);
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
            }
            server.close();
        }

        @Override
        public void close() {
            List<HostServer> all;
            synchronized (this) {
                all = new ArrayList<>(running.values());
                running.clear();
                current = null;
            }
            all.forEach(HostServer::close);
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
