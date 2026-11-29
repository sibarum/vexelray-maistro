package dev.vexelray.maistro.host;

import sibarum.elektro.queue.ElektroException;
import sibarum.elektro.queue.transport.Transport;
import sibarum.elektro.queue.transport.local.LocalTransport;
import sibarum.elektro.queue.transport.tcp.TcpTransport;
import sibarum.elektro.queue.transport.uds.UdsTransport;

import java.net.InetAddress;
import java.nio.file.Path;
import java.time.Duration;

/**
 * Where a session host listens, as one string a discovery file can carry and a client can dial:
 * {@code local:<name>} in this process's in-VM switch, {@code uds:<path>} a Unix-domain socket, {@code tcp:<port>} a
 * loopback port. The same three spellings as the Inspector link's {@code stream=} (vexelray-gui-inspector-link,
 * {@code LinkClient}).
 */
public final class Endpoint {

    /**
     * The longest {@code AF_UNIX} path, measured on Windows (atchung, docs/spikes/elektroq-inspector-stream.md §1, and
     * {@code InspectorLink.MAX_SOCKET_PATH}). A socket under a deeper home than that listens on loopback TCP instead.
     */
    static final int MAX_SOCKET_PATH = 106;

    /**
     * How long a write to one client may block before that client is let go. The host sends under one lock
     * ({@link HostServer}), so a window that stops reading must not hold up every other client and every strand.
     */
    static final Duration SEND_TIMEOUT = Duration.ofSeconds(5);

    private static final String LOCAL = "local:";
    private static final String UDS = "uds:";
    private static final String TCP = "tcp:";

    private Endpoint() {
    }

    /** {@code name} in this process's in-VM switch. */
    public static String local(String name) {
        return LOCAL + name;
    }

    /** Whether {@code socket} is short enough to listen on as a Unix-domain socket. */
    static boolean fitsSocket(Path socket) {
        return socket.toAbsolutePath().toString().length() <= MAX_SOCKET_PATH;
    }

    static String uds(Path socket) {
        return UDS + socket.toAbsolutePath();
    }

    static String tcp(int port) {
        return TCP + port;
    }

    /** A transport that dials {@code endpoint}. */
    public static Transport connecting(String endpoint) {
        if (endpoint.startsWith(LOCAL)) {
            return LocalTransport.connecting(endpoint.substring(LOCAL.length()));
        }
        if (endpoint.startsWith(UDS)) {
            return UdsTransport.connecting(Path.of(endpoint.substring(UDS.length()))).sendTimeout(SEND_TIMEOUT);
        }
        if (endpoint.startsWith(TCP)) {
            return TcpTransport.connecting(InetAddress.getLoopbackAddress().getHostAddress(), port(endpoint))
                    .sendTimeout(SEND_TIMEOUT);
        }
        throw new ElektroException("not a session host's address: " + endpoint
                + " (expected local:<name>, uds:<path> or tcp:<port>)");
    }

    private static int port(String endpoint) {
        try {
            return Integer.parseInt(endpoint.substring(TCP.length()).strip());
        } catch (NumberFormatException e) {
            throw new ElektroException("not a port: " + endpoint, e);
        }
    }
}
