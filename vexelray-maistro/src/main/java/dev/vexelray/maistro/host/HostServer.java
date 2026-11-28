package dev.vexelray.maistro.host;

import dev.vexelray.maistro.tools.Toolset;
import dev.vexelray.maistro.wire.Down;
import dev.vexelray.maistro.wire.Up;
import dev.vexelray.maistro.wire.Wire;
import sibarum.elektro.queue.Conduit;
import sibarum.elektro.queue.ElektroException;
import sibarum.elektro.queue.message.MessageType;
import sibarum.elektro.queue.message.PeerId;
import sibarum.elektro.queue.transport.PeerListener;
import sibarum.elektro.queue.transport.local.ElektroLocal;
import sibarum.probe.Log;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.LongFunction;

/**
 * A {@link Host} on the wire: an elektro-Q conduit that hears {@link Down} commands from its clients and sends them
 * the host's {@link Up} events, numbered, in one order, kept so a client attaching late is told what it missed.
 *
 * <p>For now the conduit is on elektro-Q's in-VM transport, and the host lives in the window's process: the split is
 * proved before a process boundary is added (docs/sessions.md, slice 1). The transport is the one line that changes
 * when the host becomes its own process.
 *
 * <h2>Threads</h2>
 *
 * <p>Commands are heard on the conduit's receive thread, one at a time and in the order sent, and handed to the host,
 * which returns at once. Events are numbered and sent under this object's lock, from whichever thread made them; a
 * send blocks only while a client's inbox is full, and a client's thread folding events never waits on this one, so
 * nothing here can wait in a circle.
 */
public final class HostServer implements Events, SessionHost {

    private static final Log LOG = Log.of("vexelray-maistro.host");

    private final String endpoint;
    private final Conduit conduit;
    /** The host's own threads for its processes, shut down with it; null when it was handed its executor. */
    private final ExecutorService owned;
    private final Host host;

    /** The events kept, oldest first, back to the last that started the conversation over. Guarded by this. */
    private final List<Kept<?>> log = new ArrayList<>();
    /** The number of the newest event; 0 before the first. Guarded by this. */
    private long seq;
    /** The clients hearing events. Guarded by this. */
    private final Set<PeerId> attached = new LinkedHashSet<>();

    private HostServer(String endpoint, Conduit conduit, Launch launch, Toolset toolset, Executor work,
                       ExecutorService owned) {
        this.endpoint = endpoint;
        this.conduit = conduit;
        this.owned = owned;
        this.host = new Host(launch, toolset, this, work);
    }

    /**
     * Start a host serving at {@code endpoint}, a name in this process's local switch, with {@code toolset} for its
     * agents. It owns the toolset from here, and closes it. Its processes are started and written to on virtual
     * threads of its own.
     */
    public static HostServer start(String endpoint, Launch launch, Toolset toolset) {
        ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
        return start(endpoint, launch, toolset, threads, threads);
    }

    /**
     * As {@link #start(String, Launch, Toolset)}, with the host's processes started and written to on {@code work}:
     * for a test that runs that work itself, when it chooses.
     */
    public static HostServer start(String endpoint, Launch launch, Toolset toolset, Executor work) {
        return start(endpoint, launch, toolset, work, null);
    }

    private static HostServer start(String endpoint, Launch launch, Toolset toolset, Executor work,
                                    ExecutorService owned) {
        Conduit conduit = ElektroLocal.server("maistro-host", endpoint, Wire.registry());
        HostServer server = new HostServer(endpoint, conduit, launch, toolset, work, owned);
        server.listen();
        try {
            conduit.start().toCompletableFuture().get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            server.close();
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new ElektroException("could not start the session host at " + endpoint + ": " + cause.getMessage(),
                    cause);
        }
        LOG.info("session host serving at {}", endpoint);
        return server;
    }

    @Override
    public String endpoint() {
        return endpoint;
    }

    @Override
    public Host host() {
        return host;
    }

    private void listen() {
        conduit.subscribe(Wire.ATTACH, (m, ctx) -> attach(ctx.source(), m.fromSeq()));
        conduit.subscribe(Wire.SYNC, (m, ctx) -> ctx.reply(Wire.SYNCED, new Down.Synced(newest())));
        conduit.subscribe(Wire.ACCOUNT_STATE, (m, ctx) -> host.account(m.holds()));
        conduit.subscribe(Wire.SAY, (m, ctx) -> host.say(m));
        conduit.subscribe(Wire.INTERRUPT, (m, ctx) -> host.interrupt(m.strand()));
        conduit.subscribe(Wire.ANSWER, (m, ctx) -> host.answer(m.strand(), m.askId(), m.allow()));
        conduit.subscribe(Wire.ANSWER_ALWAYS, (m, ctx) -> host.answerAlways(m.strand(), m.askId(), m.offer()));
        conduit.subscribe(Wire.BRANCH, (m, ctx) -> host.branch(m.nodeId()));
        conduit.subscribe(Wire.MERGE, (m, ctx) -> host.merge(m.strand()));
        conduit.subscribe(Wire.ABANDON, (m, ctx) -> host.abandon(m.strand()));
        conduit.subscribe(Wire.RESTART, (m, ctx) -> host.restart());
        conduit.subscribe(Wire.RESUME, (m, ctx) -> host.resume(m.conversation()));
        conduit.addPeerListener(new PeerListener() {
            @Override
            public void onConnected(PeerId peer) {
                LOG.debug("client {} connected", peer.handle());
            }

            @Override
            public void onDisconnected(PeerId peer) {
                detach(peer);
            }
        });
    }

    private synchronized long newest() {
        return seq;
    }

    /** Client {@code peer} hears every kept event from {@code fromSeq} on, then each new one. */
    private synchronized void attach(PeerId peer, long fromSeq) {
        for (Kept<?> k : log) {
            if (k.seq() >= fromSeq) {
                k.sendTo(conduit, peer);
            }
        }
        attached.add(peer);
        LOG.info("client {} attached from event {}", peer.handle(), fromSeq);
    }

    private synchronized void detach(PeerId peer) {
        if (attached.remove(peer)) {
            LOG.info("client {} detached", peer.handle());
        }
    }

    @Override
    public <T extends Up.Event> void emit(MessageType<T> type, LongFunction<T> event) {
        send(type, event, false);
    }

    @Override
    public <T extends Up.Event> void startOver(MessageType<T> type, LongFunction<T> event) {
        send(type, event, true);
    }

    private synchronized <T extends Up.Event> void send(MessageType<T> type, LongFunction<T> event, boolean over) {
        T e = event.apply(++seq);
        if (over) {
            log.clear();
        }
        Kept<T> kept = new Kept<>(type, e, seq);
        log.add(kept);
        for (PeerId p : attached) {
            kept.sendTo(conduit, p);
        }
    }

    @Override
    public void close() {
        host.close();
        conduit.close();
        if (owned != null) {
            owned.shutdown();
        }
    }

    /** An event as kept: its type, so it can be sent again without asking what it is. */
    private record Kept<T>(MessageType<T> type, T event, long seq) {

        void sendTo(Conduit conduit, PeerId peer) {
            conduit.action(type).emit(event, peer);
        }
    }
}
