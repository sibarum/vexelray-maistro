package dev.vexelray.maistro.host;

/**
 * A running session host, as the rest of the application holds it: where a client attaches, and the {@link Host}
 * itself for a test to drive as a process's reader would. {@link HostServer} is the one there is: in this process for
 * now, its own process later (docs/sessions.md, slice 2), when this is what a window holds of a host it started.
 */
public interface SessionHost extends AutoCloseable {

    /** Where a client attaches. */
    String endpoint();

    /** The host itself. */
    Host host();

    /** Every process ends, the tools close, and the clients are let go. */
    @Override
    void close();
}
