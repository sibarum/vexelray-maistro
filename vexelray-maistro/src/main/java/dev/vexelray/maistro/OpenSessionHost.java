package dev.vexelray.maistro;

import dev.vexelray.framework.api.Job;
import dev.vexelray.maistro.archive.ConversationFiles;
import dev.vexelray.maistro.host.RemoteHost;

import java.io.IOException;

/**
 * Finds the session host in a process of its own that this window asks for, or starts one (docs/sessions.md, slices
 * 3a and 3b), on the job lane: starting one is a process to wait on, up to {@code RemoteHost.START_WAIT}, and the GUI
 * thread must not wait. The conversations saved before session folders are moved into them first, so a host started
 * on a folder finds its conversation there. {@link RemoteHost} is the work.
 */
@Job
public final class OpenSessionHost {

    public Work.HostOpened run(Work.OpenHost r) {
        ConversationFiles.migrate(r.old(), r.sessions());
        try {
            RemoteHost h = r.conversation().isEmpty()
                    ? RemoteHost.attachOrStart(r.sessions(), r.launch())
                    : RemoteHost.open(ConversationFiles.folder(r.sessions(), r.conversation()), r.launch());
            return new Work.HostOpened(r.attempt(), h.endpoint(), "");
        } catch (IOException | RuntimeException e) {
            return new Work.HostOpened(r.attempt(), "", "The session host could not start: " + e.getMessage());
        }
    }
}
