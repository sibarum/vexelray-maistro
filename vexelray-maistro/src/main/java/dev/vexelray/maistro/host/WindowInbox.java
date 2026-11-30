package dev.vexelray.maistro.host;

import dev.vexelray.maistro.wire.Inbox;
import dev.vexelray.maistro.wire.Wire;
import sibarum.elektro.queue.Conduit;
import sibarum.elektro.queue.DefaultConduit;
import sibarum.elektro.queue.ElektroException;
import sibarum.elektro.queue.message.PeerId;
import sibarum.probe.Log;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/**
 * A window's inbox (docs/sessions.md, slice 4a): how a session host asks a window already running to show a
 * conversation, so its icon's Open in Maistro switches that window rather than opening another. The window listens
 * ({@link #listen}) on a socket in a folder of its own, {@code windows/<pid>/}, and says where in its discovery files
 * ({@link HostDiscovery#WINDOW}); a host finds the newest started with its launch and asks it ({@link #show}).
 *
 * <h2>Threads</h2>
 *
 * <p>A {@link Inbox.Show} is heard on the conduit's receive thread and handed to the window's {@code shown}, which
 * must return at once (it sends a message to the GUI thread). Asking blocks the asker for at most {@link #ASK_TIMEOUT}.
 */
public final class WindowInbox implements AutoCloseable {

    private static final Log LOG = Log.of("vexelray-maistro.inbox");

    /** How long a host waits for a window to say it took a {@link Inbox.Show}. */
    static final Duration ASK_TIMEOUT = Duration.ofSeconds(3);

    private final Conduit conduit;
    private final HostDiscovery discovery;
    private final String endpoint;

    private WindowInbox(Conduit conduit, HostDiscovery discovery, String endpoint) {
        this.conduit = conduit;
        this.discovery = discovery;
        this.endpoint = endpoint;
    }

    /**
     * Listen for hosts asking this window to show a conversation, in {@code windows/<this pid>/}, and say so in its
     * discovery files; each conversation asked for is handed to {@code shown}, with whether it is to be shown on its
     * waiting ask.
     *
     * @param launch the window's launch: a host asks only a window started as it was
     * @throws IOException when the inbox could not listen, or say where
     */
    public static WindowInbox listen(Path windows, Launch launch, BiConsumer<String, Boolean> shown) throws IOException {
        Path dir = windows.resolve(Long.toString(ProcessHandle.current().pid()));
        Endpoint.Listening l;
        try {
            l = Endpoint.listening(HostDiscovery.WINDOW.socket(dir));
        } catch (ElektroException e) {
            throw new IOException(e.getMessage(), e);
        }
        Conduit conduit = new DefaultConduit("maistro-window-inbox", l.transport(), Wire.inboxRegistry());
        conduit.subscribe(Wire.SHOW, (m, ctx) -> {
            LOG.info("a session host asks this window to show {}", m.conversation());
            shown.accept(m.conversation(), m.onAsk());
            ctx.reply(Wire.SHOWING, new Inbox.Showing(true));
        });
        try {
            conduit.start().toCompletableFuture().get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            conduit.close();
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new IOException("the window's inbox could not listen: " + cause.getMessage(), cause);
        }
        String endpoint = l.endpoint().get();
        HostDiscovery discovery;
        try {
            discovery = HostDiscovery.publish(HostDiscovery.WINDOW, dir, endpoint, launch);
        } catch (IOException e) {
            conduit.close();
            throw e;
        }
        LOG.info("the window's inbox listens at {}", endpoint);
        return new WindowInbox(conduit, discovery, endpoint);
    }

    /** Where it listens. */
    public String endpoint() {
        return endpoint;
    }

    /** No host finds it from now on, and it hears nothing more. */
    @Override
    public void close() {
        conduit.close();
        discovery.close();
    }

    // ------------------------------------------------------------------ the host's side

    /**
     * Ask the newest window running under {@code windows} that was started with {@code launch} to show
     * {@code conversation}, on its waiting ask if {@code onAsk}.
     *
     * @return the window that took it, by its discovery entry; empty when none runs, or none answered
     */
    public static Optional<HostDiscovery.Entry> show(Path windows, Launch launch, String conversation,
                                                    boolean onAsk) {
        List<HostDiscovery.Entry> running = HostDiscovery.live(HostDiscovery.WINDOW, windows).stream()
                .filter(e -> e.launch().equals(launch)).toList();
        for (int i = running.size() - 1; i >= 0; i--) {
            HostDiscovery.Entry w = running.get(i);
            if (ask(w.endpoint(), conversation, onAsk)) {
                return Optional.of(w);
            }
        }
        return Optional.empty();
    }

    /** Ask the window at {@code endpoint} to show {@code conversation}: whether it said it would. */
    static boolean ask(String endpoint, String conversation, boolean onAsk) {
        Conduit conduit;
        try {
            conduit = new DefaultConduit("maistro-host-asks", Endpoint.connecting(endpoint), Wire.inboxRegistry(),
                    ASK_TIMEOUT);
        } catch (ElektroException e) {
            LOG.debug("{} is not an inbox's address: {}", endpoint, e.getMessage());
            return false;
        }
        try {
            conduit.start().toCompletableFuture().get(ASK_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            PeerId window = conduit.peers().stream().findFirst()
                    .orElseThrow(() -> new ElektroException("no window at " + endpoint));
            return conduit.action(Wire.SHOW).request(new Inbox.Show(conversation, onAsk), window, Wire.SHOWING)
                    .toCompletableFuture().get(ASK_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).ok();
        } catch (Exception e) {
            LOG.debug("the window at {} did not take it: {}", endpoint, e.getMessage());
            return false;
        } finally {
            conduit.close();
        }
    }
}
