package dev.vexelray.maistro.host;

/**
 * A session host, as the window holds it: where its client attaches. {@link HostServer} is one in this process (a
 * test, or {@code --host=local}); {@link RemoteHost} is one in a process of its own (docs/sessions.md, slice 2), which
 * goes on when the window closes.
 */
public interface SessionHost extends AutoCloseable {

    /** Where a client attaches: {@code local:}, {@code uds:} or {@code tcp:} ({@link Endpoint}). */
    String endpoint();

    /**
     * The window is done with the host. One in this process ends with it: every process ends, the tools close, and
     * the clients are let go. One in a process of its own is left running.
     */
    @Override
    void close();
}
