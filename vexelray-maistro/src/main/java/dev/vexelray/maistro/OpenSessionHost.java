package dev.vexelray.maistro;

import dev.vexelray.framework.api.Job;
import dev.vexelray.maistro.host.HostCommand;
import dev.vexelray.maistro.host.RemoteHost;

import java.io.IOException;
import java.util.UUID;

/**
 * Finds a session host in a process of its own for this window, or starts one (docs/sessions.md, slice 3a), on the
 * job lane: starting one is a process to wait on, up to {@code RemoteHost.START_WAIT}, and the GUI thread must not
 * wait. {@link RemoteHost} is the work.
 */
@Job
public final class OpenSessionHost {

    public Work.HostOpened run(Work.OpenHost r) {
        try {
            RemoteHost h = r.fresh()
                    ? RemoteHost.start(r.sessions().resolve(UUID.randomUUID().toString()), r.launch(),
                            HostCommand.current())
                    : RemoteHost.attachOrStart(r.sessions(), r.launch());
            return new Work.HostOpened(r.attempt(), h.endpoint(), "");
        } catch (IOException | RuntimeException e) {
            return new Work.HostOpened(r.attempt(), "", "The session host could not start: " + e.getMessage());
        }
    }
}
