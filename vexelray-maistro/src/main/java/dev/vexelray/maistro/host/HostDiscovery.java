package dev.vexelray.maistro.host;

import sibarum.probe.Log;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * How a window finds the session hosts running (docs/sessions.md, <i>Started detached</i>): each host writes, in its
 * session's folder, {@code host.info} saying where it listens, and holds {@code host.lock} locked for as long as it
 * runs.
 *
 * <p>Live means some process holds the lock. The operating system lets go of a lock when its process ends, however it
 * ends, so a host that crashed is told from one that runs without a pid, which Windows reuses. The lock is on a file
 * of its own because a lock on Windows is mandatory: a locked file could not be read. The same rule as the stack's
 * automation discovery (vexelray-gui-automation, {@code Discovery}), whose writer is the automation socket's own
 * (framework-notes FN-13).
 *
 * <p>{@code host.info} is {@code key=value} lines, written beside its name and moved over it, so it is never read
 * half-written: {@code protocol}, {@code pid}, {@code started}, {@code endpoint} ({@link Endpoint}), and the
 * {@link Launch} it was started with ({@code launch.claude}, {@code launch.model}, {@code launch.permissionMode},
 * {@code launch.cwd}), which a window matches before it attaches.
 */
public final class HostDiscovery implements AutoCloseable {

    private static final Log LOG = Log.of("vexelray-maistro.host");

    /**
     * What a host's info file says it speaks; a window refuses another. 2: a host serves one conversation, in the
     * session folder named by its id (slice 3b), where 1 switched conversations in place and saved elsewhere.
     */
    public static final String PROTOCOL = "maistro-host/2";

    static final String INFO = "host.info";
    static final String LOCK = "host.lock";
    static final String SOCKET = "host.sock";

    private final Path info;
    private final Path lockFile;
    private final FileChannel channel;
    private final FileLock lock;
    private final Thread hook;
    private boolean closed;

    private HostDiscovery(Path info, Path lockFile, FileChannel channel, FileLock lock) {
        this.info = info;
        this.lockFile = lockFile;
        this.channel = channel;
        this.lock = lock;
        // A host that ends without closing this still tidies up; one that crashes leaves the files, and the lock,
        // let go by the operating system, says they are stale.
        this.hook = new Thread(this::remove, "maistro-host-discovery");
        Runtime.getRuntime().addShutdownHook(hook);
    }

    /** Where a session folder's host listens, as a host in this process should listen there. */
    public static Path socket(Path sessionDir) {
        return sessionDir.resolve(SOCKET);
    }

    /**
     * Take {@code sessionDir}'s lock and say that this process is its host, listening at {@code endpoint}, started
     * with {@code launch}.
     *
     * @throws IOException when the folder cannot be written, or another process is its host already
     */
    public static HostDiscovery publish(Path sessionDir, String endpoint, Launch launch) throws IOException {
        Files.createDirectories(sessionDir);
        Path lockFile = sessionDir.resolve(LOCK);
        FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock lock;
        try {
            lock = channel.tryLock();
        } catch (IOException | OverlappingFileLockException e) {
            channel.close();
            throw new IOException("cannot lock " + lockFile + ": " + e.getMessage(), e);
        }
        if (lock == null) {
            channel.close();
            throw new IOException("another process is the host of " + sessionDir);
        }
        ProcessHandle self = ProcessHandle.current();
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("protocol", PROTOCOL);
        facts.put("pid", Long.toString(self.pid()));
        facts.put("started", self.info().startInstant().map(Instant::toString).orElse(Instant.now().toString()));
        facts.put("endpoint", endpoint);
        facts.put("launch.claude", launch.claude());
        facts.put("launch.model", launch.model());
        facts.put("launch.permissionMode", launch.permissionMode());
        facts.put("launch.cwd", launch.cwd());
        Path info = sessionDir.resolve(INFO);
        try {
            write(info, facts);
        } catch (IOException e) {
            lock.release();
            channel.close();
            throw e;
        }
        return new HostDiscovery(info, lockFile, channel, lock);
    }

    private static void write(Path info, Map<String, String> facts) throws IOException {
        StringBuilder text = new StringBuilder();
        facts.forEach((k, v) -> text.append(k).append('=').append(v.replace('\r', ' ').replace('\n', ' '))
                .append('\n'));
        Path tmp = info.resolveSibling(INFO + ".tmp");
        Files.writeString(tmp, text, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, info, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, info, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** The files go and the lock is let go: no window finds this host from now on. */
    @Override
    public void close() {
        remove();
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException e) {
            // Shutting down already: the hook is running or has run.
        }
    }

    private synchronized void remove() {
        if (closed) {
            return;
        }
        closed = true;
        deleteQuietly(info);
        try {
            lock.release();
            channel.close();
        } catch (IOException e) {
            LOG.debug("letting go of {}: {}", lockFile, e.getMessage());
        }
        deleteQuietly(lockFile);
    }

    // ------------------------------------------------------------------ reading: which hosts are running

    /**
     * A running host, as its info file says.
     *
     * @param dir      its session's folder
     * @param endpoint where it listens
     * @param pid      its process
     * @param started  when its process started, ISO-8601
     * @param launch   what its agents are started with
     */
    public record Entry(Path dir, String endpoint, long pid, String started, Launch launch) {
    }

    /**
     * The host of {@code sessionDir}, if one is running. A host that has ended, however it ended, leaves files whose
     * lock can be taken: they are deleted, its socket with them, and none is returned.
     */
    public static Optional<Entry> read(Path sessionDir) {
        Path info = sessionDir.resolve(INFO);
        Path lockFile = sessionDir.resolve(LOCK);
        if (!Files.exists(info)) {
            return Optional.empty();
        }
        if (!held(lockFile)) {
            deleteQuietly(info);
            deleteQuietly(lockFile);
            deleteQuietly(sessionDir.resolve(SOCKET));
            return Optional.empty();
        }
        Map<String, String> facts = new LinkedHashMap<>();
        try {
            for (String line : Files.readAllLines(info, StandardCharsets.UTF_8)) {
                int eq = line.indexOf('=');
                if (eq > 0) {
                    facts.put(line.substring(0, eq).strip(), line.substring(eq + 1));
                }
            }
        } catch (IOException e) {
            // Gone between the check and the read: it ended meanwhile.
            return Optional.empty();
        }
        if (!PROTOCOL.equals(facts.get("protocol"))) {
            LOG.warn("{} speaks {}, not {}; not attaching to it", info, facts.get("protocol"), PROTOCOL);
            return Optional.empty();
        }
        String endpoint = facts.getOrDefault("endpoint", "");
        if (endpoint.isBlank()) {
            return Optional.empty();
        }
        long pid;
        try {
            pid = Long.parseLong(facts.getOrDefault("pid", "-1").strip());
        } catch (NumberFormatException e) {
            pid = -1;
        }
        Launch launch = new Launch(facts.get("launch.claude"), facts.get("launch.model"),
                facts.get("launch.permissionMode"), facts.get("launch.cwd"));
        return Optional.of(new Entry(sessionDir, endpoint, pid, facts.getOrDefault("started", ""), launch));
    }

    /** Every host running under {@code sessions}, one folder per session: oldest first, stale files cleared. */
    public static List<Entry> live(Path sessions) {
        List<Entry> found = new ArrayList<>();
        if (!Files.isDirectory(sessions)) {
            return found;
        }
        try (DirectoryStream<Path> dirs = Files.newDirectoryStream(sessions, Files::isDirectory)) {
            for (Path dir : dirs) {
                read(dir).ifPresent(found::add);
            }
        } catch (IOException e) {
            LOG.warn("cannot list {}: {}", sessions, e.getMessage());
        }
        found.sort(Comparator.comparing(Entry::started).thenComparingLong(Entry::pid));
        return found;
    }

    /** Whether some process holds {@code lockFile}; this JVM holding it counts, and a file that cannot be judged is held. */
    private static boolean held(Path lockFile) {
        if (!Files.exists(lockFile)) {
            return false;
        }
        try (FileChannel ch = FileChannel.open(lockFile, StandardOpenOption.WRITE)) {
            FileLock taken = ch.tryLock();
            if (taken == null) {
                return true;
            }
            taken.release();
            return false;
        } catch (OverlappingFileLockException e) {
            return true;
        } catch (NoSuchFileException e) {
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    private static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException e) {
            // Held by a reader, or gone: the next reader clears it.
        }
    }
}
