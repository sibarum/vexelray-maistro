package dev.vexelray.maistro;

import dev.vexelray.framework.api.Closer;
import dev.vexelray.framework.api.Source;
import dev.vexelray.maistro.host.WindowInbox;
import sibarum.atchung.Sender;

import java.io.IOException;

/**
 * This window's inbox, open for as long as the window runs (docs/sessions.md, slice 4a): a session host's icon asks a
 * window already running to show its conversation, rather than opening another. A source, as a socket is: one run,
 * on a thread of its own, from the window opening ({@link Work.OpenInbox}) until shutdown stops it; each conversation
 * asked for is sent to the GUI thread as {@link Work.ShowAsked}. {@link WindowInbox} is the work.
 */
@Source(stop = Work.CloseInbox.class)
public final class ListenForHosts {

    private final Sender<Work.ShowAsked> asks;

    public ListenForHosts(Sender<Work.ShowAsked> asks) {
        this.asks = asks;
    }

    public Work.InboxClosed run(Work.OpenInbox request, Closer closer) {
        WindowInbox inbox;
        try {
            inbox = WindowInbox.listen(request.windows(), request.launch(),
                    (conversation, onAsk) -> asks.send(new Work.ShowAsked(conversation, onAsk)));
        } catch (IOException e) {
            return new Work.InboxClosed(e.getMessage());
        }
        closer.closeOnStop(inbox);
        try {
            // Nothing to read here: the conduit's own thread hears the hosts. This run is what keeps the inbox open,
            // and the stop's interrupt ends it.
            Thread.sleep(Long.MAX_VALUE);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } finally {
            inbox.close();
        }
        return new Work.InboxClosed("");
    }
}
