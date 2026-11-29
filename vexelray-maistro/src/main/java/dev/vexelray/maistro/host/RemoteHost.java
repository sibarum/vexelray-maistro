package dev.vexelray.maistro.host;

import dev.vexelray.maistro.session.Meta;
import sibarum.probe.Log;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A session host in a process of its own, as the window holds it (docs/sessions.md, slice 2): found running by its
 * discovery file ({@link HostDiscovery}), or started detached ({@link HostProcess}) and waited for. Closing it only
 * lets it go: the host goes on without the window, and the next window attaches to it again.
 *
 * <p>Each session is a folder under {@code sessions}, named by its conversation's id, which holds the conversation
 * ({@code conversation.json}) and, while its host runs, the host's discovery files, its socket, its MCP config and the
 * hop's output ({@code hop.log}).
 */
public final class RemoteHost implements SessionHost {

    private static final Log LOG = Log.of("vexelray-maistro.host");

    /** How long a host just started is given to say where it listens. */
    static final Duration START_WAIT = Duration.ofSeconds(30);

    /** How often the folder is looked at meanwhile. */
    private static final Duration POLL = Duration.ofMillis(25);

    private final HostDiscovery.Entry entry;

    private RemoteHost(HostDiscovery.Entry entry) {
        this.entry = entry;
    }

    /**
     * The newest host running under {@code sessions} that was started with {@code launch}, or a new one started on a
     * new session with it. Only the same launch is attached to: a window started on another CLI (a stand-in, say), or
     * in another folder, never takes over a conversation running on this one. Blocks while a host starts, which is
     * why the window does this before it opens: the <i>starting</i> state that lets it open first is slice 3's.
     *
     * @throws IOException when no such host was running and none could be started
     */
    public static RemoteHost attachOrStart(Path sessions, Launch launch) throws IOException {
        List<HostDiscovery.Entry> live = HostDiscovery.live(sessions).stream()
                .filter(e -> e.launch().equals(launch)).toList();
        if (!live.isEmpty()) {
            HostDiscovery.Entry e = live.getLast();
            LOG.info("attaching to the session host running as pid {} for {}", e.pid(), e.dir());
            return new RemoteHost(e);
        }
        return start(sessions.resolve(newConversationId()), launch, HostCommand.current());
    }

    /**
     * The host of the conversation in session folder {@code folder}: the one running there, whatever launch it was
     * started with, since this is the conversation asked for by name; or one started on it, which carries on with the
     * conversation saved there, or begins it if nothing is.
     *
     * @throws IOException when none was running there and none could be started
     */
    public static RemoteHost open(Path folder, Launch launch) throws IOException {
        Optional<HostDiscovery.Entry> running = HostDiscovery.read(folder);
        if (running.isPresent()) {
            LOG.info("attaching to the session host running as pid {} for {}", running.get().pid(), folder);
            return new RemoteHost(running.get());
        }
        return start(folder, launch, HostCommand.current());
    }

    /** A new conversation's id, which names its session folder: sorts by time, safe as a file name. */
    public static String newConversationId() {
        return Meta.startingAt(System.currentTimeMillis()).id();
    }

    /**
     * Start the host of {@code sessionDir} with {@code program} (this program, {@link HostCommand#current}, or a
     * test's), by way of the hop, and wait until it says where it listens.
     *
     * @throws IOException when the hop failed, or the host did not come up within {@link #START_WAIT}
     */
    public static RemoteHost start(Path sessionDir, Launch launch, List<String> program) throws IOException {
        Files.createDirectories(sessionDir);
        List<String> command = new ArrayList<>(program);
        command.addAll(HostProcess.hopArguments(sessionDir, launch));
        Path hopLog = sessionDir.resolve("hop.log");
        Process hop = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(hopLog.toFile())
                .start();
        hop.getOutputStream().close();
        LOG.info("starting a session host for {}", sessionDir);
        LOG.debug("hop command: {}", command);
        long deadline = System.nanoTime() + START_WAIT.toNanos();
        while (System.nanoTime() < deadline) {
            Optional<HostDiscovery.Entry> e = HostDiscovery.read(sessionDir);
            if (e.isPresent()) {
                LOG.info("the session host is up as pid {}, at {}", e.get().pid(), e.get().endpoint());
                LOG.debug("the hop said: {}", said(hopLog));
                return new RemoteHost(e.get());
            }
            if (!hop.isAlive() && hop.exitValue() != 0) {
                throw new IOException("the session host could not be started: " + said(hopLog));
            }
            try {
                Thread.sleep(POLL);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted waiting for the session host to start", ie);
            }
        }
        throw new IOException("the session host for " + sessionDir + " did not say where it listens within "
                + START_WAIT.toSeconds() + "s; its log is " + "<app>-host.log, the hop said: " + said(hopLog));
    }

    private static String said(Path hopLog) {
        try {
            String s = Files.readString(hopLog, StandardCharsets.UTF_8).strip();
            return s.isEmpty() ? "nothing" : s;
        } catch (IOException e) {
            return "nothing readable (" + e.getMessage() + ")";
        }
    }

    @Override
    public String endpoint() {
        return entry.endpoint();
    }

    /** The host's process. */
    public long pid() {
        return entry.pid();
    }

    /** Its session's folder. */
    public Path dir() {
        return entry.dir();
    }

    /** Lets the host go, and leaves it running. */
    @Override
    public void close() {
        LOG.info("leaving the session host for {} running as pid {}", entry.dir(), entry.pid());
    }
}
