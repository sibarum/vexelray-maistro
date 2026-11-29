package dev.vexelray.maistro.spi;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;

/**
 * How this operating system starts a process that does not end with the one that started it (docs/sessions.md,
 * <i>Started detached</i>): outside any job object on Windows, in a session of its own elsewhere, with no terminal and
 * its output nowhere. One {@code vexelray-maistro-<os>} module provides it through {@link ServiceLoader}, as
 * {@link ClaudeInstall} is provided; the session host's start ({@code host/HostProcess}) names no OS.
 *
 * <p>Detaching is not enough on its own to outlive a process: whatever ends that process may end its children too
 * ({@code ottermate} ends every descendant of what it started), so the caller starts this from a short-lived process of
 * its own, which exits and leaves the detached one with no parent in the tree.
 */
public interface Detacher {

    /**
     * A process started.
     *
     * @param pid  its process id
     * @param note what the caller should know about how it was started (it could not leave a job, say); empty when
     *             nothing
     */
    record Started(long pid, String note) {
    }

    /** Start {@code command}, program first, in {@code cwd}, detached. */
    Started start(List<String> command, Path cwd) throws IOException;

    /** The one detacher on the class path. */
    static Detacher current() {
        List<Detacher> found = ServiceLoader.load(Detacher.class).stream().map(ServiceLoader.Provider::get).toList();
        if (found.size() != 1) {
            throw new IllegalStateException((found.isEmpty() ? "no" : found.size() + "")
                    + " vexelray-maistro OS modules on the class path; the application's OS-activated profile adds one");
        }
        return found.getFirst();
    }
}
