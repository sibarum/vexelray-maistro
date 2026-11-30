package dev.vexelray.maistro.host;

import dev.vexelray.gui.core.app.AppHome;
import dev.vexelray.maistro.session.SessionState;
import dev.vexelray.maistro.spi.Detacher;
import dev.vexelray.maistro.spi.Tray;
import dev.vexelray.maistro.tools.Toolset;
import sibarum.probe.Log;
import sibarum.probe.Logging;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A session host as a process of its own (docs/sessions.md, slice 2): the same program as the window, started with
 * {@code --session-host=<session folder>}, which serves one session and draws nothing.
 *
 * <pre>
 * maistro --session-host=&lt;dir&gt; --hop ...   start the host below, detached, and exit
 * maistro --session-host=&lt;dir&gt; ...         serve the session in &lt;dir&gt; until nobody needs it
 * </pre>
 *
 * <p>The window starts the first, never the second ({@link RemoteHost}). Whatever ends the window may end its
 * children too: {@code ottermate} ends a run by ending every descendant of the process it started, and a terminal's
 * hang-up reaches its whole session. So the window starts the hop, which starts the host detached
 * ({@link Detacher}: outside any job object on Windows, in a session of its own elsewhere) and exits, leaving the
 * host with no parent in the window's tree. The stack has no such launcher (framework-notes FN-15). The rest of the arguments are the host's {@link Launch}: {@code --claude}, {@code --model},
 * {@code --permissionMode}, {@code --cwd}, each possibly empty.
 *
 * <h2>Its life</h2>
 *
 * <p>It listens on {@code host.sock} in its folder, then says so in {@link HostDiscovery}'s files, so a window that
 * finds it can always dial it. It ends itself once no window has been attached and no strand has been working for
 * {@link #IDLE} ({@code --idle=<seconds>} for a test): its icon and Stop are slice 3, and until then nothing else
 * would ever end a host nobody looks at. Ending it loses nothing: it saves the conversation as it
 * ends ({@link Keeper}). Ended from outside (a shutdown signal), it ends its CLI processes and saves
 * on the way out.
 *
 * <h2>Threads</h2>
 *
 * <p>The main thread only watches for idleness, every {@link #CHECK}. Commands arrive on the conduit's thread and the
 * CLI processes are read on their own, as in the window ({@link HostServer}). It logs to its own file, beside the
 * window's,
 * {@code <app>-host.log}.
 */
public final class HostProcess {

    private static final Log LOG = Log.of("vexelray-maistro.host");

    /** The argument that makes this process a session host: {@code --session-host=<session folder>}. */
    public static final String SESSION_HOST = "session-host";

    /** With {@link #SESSION_HOST}: start the host detached, and exit. */
    static final String HOP = "hop";

    /** How long a host with no window and nothing working waits before it ends itself. */
    static final Duration IDLE = Duration.ofMinutes(10);

    /** How often it looks. */
    static final Duration CHECK = Duration.ofSeconds(5);

    private HostProcess() {
    }

    /**
     * If {@code args} make this process a session host or its hop, be that, and return true once it is over; return
     * false at once otherwise, and the window starts as usual. Called first in {@code main}.
     *
     * @param app          the application's name, which names its home and its log
     * @param iconResource the application's icon on the class path ({@code .ico}), which the host's icon shows
     */
    public static boolean run(String app, String iconResource, String[] args) {
        Map<String, String> opts = options(args);
        String dir = opts.get(SESSION_HOST);
        if (dir == null) {
            return false;
        }
        if (opts.containsKey(HOP)) {
            hop(args);
        } else {
            serve(app, iconResource, Path.of(dir).toAbsolutePath().normalize(), opts);
        }
        return true;
    }

    /** The arguments that start the host of {@code sessionDir} with {@code launch}, by way of the hop. */
    public static List<String> hopArguments(Path sessionDir, Launch launch) {
        return List.of("--" + SESSION_HOST + "=" + sessionDir.toAbsolutePath().normalize(), "--" + HOP,
                "--claude=" + launch.claude(), "--model=" + launch.model(),
                "--permissionMode=" + launch.permissionMode(), "--cwd=" + launch.cwd());
    }

    static Map<String, String> options(String[] args) {
        Map<String, String> opts = new LinkedHashMap<>();
        for (String a : args) {
            if (!a.startsWith("--")) {
                continue;
            }
            int eq = a.indexOf('=');
            opts.put(eq < 0 ? a.substring(2) : a.substring(2, eq), eq < 0 ? "" : a.substring(eq + 1));
        }
        return opts;
    }

    /**
     * Start this program again without {@code --hop}, detached, and exit. Its standard output and error are the
     * window's {@code hop.log}: the pid on success, the reason on failure, which the window reads back.
     */
    private static void hop(String[] args) {
        try {
            List<String> command = new ArrayList<>(HostCommand.current());
            for (String a : args) {
                if (!a.equals("--" + HOP)) {
                    command.add(a);
                }
            }
            Detacher.Started started = Detacher.current().start(command, Path.of("").toAbsolutePath());
            System.out.println("host: " + started.pid() + (started.note().isEmpty() ? "" : "; " + started.note()));
            System.exit(0);
        } catch (IOException | RuntimeException e) {
            System.err.println("could not start the session host: " + e);
            System.exit(1);
        }
    }

    /**
     * What puts {@code <app>-host.log} in the folder the window's {@code <app>.log} is in. The log's folder follows
     * the application's name ({@code LogConfig}: {@code log.dir}, then {@code <app>.home/logs}, then
     * {@code <build.dir>/logs}, then {@code ~/.<app>/logs}), and the host's name is not the window's, so the window's
     * home is handed over under the host's name, and with neither a home nor a build named, the window's own folder.
     */
    private static Map<String, String> logFolder(String app) {
        String home = System.getProperty(app + ".home");
        if (home != null && !home.isBlank()) {
            return Map.of(app + "-host.home", home);
        }
        String build = System.getProperty("build.dir");
        if (build != null && !build.isBlank()) {
            return Map.of();
        }
        return Map.of("log.dir", AppHome.of(app).file("logs").toString());
    }

    private static void serve(String app, String iconResource, Path dir, Map<String, String> opts) {
        Logging.configure(app + "-host", null, logFolder(app));
        Launch launch = new Launch(opts.get("claude"), opts.get("model"), opts.get("permissionMode"),
                opts.get("cwd"));
        Duration idle = IDLE;
        if (opts.containsKey("idle")) {
            try {
                idle = Duration.ofSeconds(Long.parseLong(opts.get("idle").strip()));
            } catch (NumberFormatException e) {
                LOG.warn("--idle={} is not a number of seconds; ending after {}", opts.get("idle"), IDLE);
            }
        }
        Toolset tools = Tools.standard(app, launch.cwd(), dir.resolve("mcp.json"));
        HostServer server;
        try {
            server = HostServer.listen(HostDiscovery.socket(dir), launch, tools, dir);
        } catch (RuntimeException e) {
            LOG.error("the session host for " + dir + " could not listen", e);
            tools.close();
            Logging.flush();
            System.exit(1);
            return;
        }
        Tray.Icon icon = showIcon(dir, iconResource, launch, server, AppHome.of(app).file("windows"));
        // What ending the host does is in place before it says where it listens: a window can attach and send Stop
        // the moment the discovery file is written, and a Stop with nothing to run would leave the host running.
        AtomicReference<HostDiscovery> found = new AtomicReference<>();
        AtomicBoolean closed = new AtomicBoolean();
        Runnable end = () -> {
            if (closed.compareAndSet(false, true)) {
                icon.close();
                HostDiscovery d = found.get();
                if (d != null) {
                    d.close();
                }
                server.close();
                Logging.flush();
            }
        };
        Runtime.getRuntime().addShutdownHook(new Thread(end, "maistro-host-end"));
        server.whenStopped(() -> {
            LOG.info("stopped, from a window or the icon: the session host ends");
            end.run();
            System.exit(0);
        });
        try {
            found.set(HostDiscovery.publish(dir, server.endpoint(), launch));
        } catch (IOException e) {
            LOG.error("the session host for " + dir + " could not say where it listens: " + e.getMessage());
            end.run();
            System.exit(1);
            return;
        }
        LOG.info("session host for {} running as pid {}, at {}", dir, ProcessHandle.current().pid(),
                server.endpoint());

        Duration quiet = Duration.ZERO;
        while (quiet.compareTo(idle) < 0) {
            try {
                Thread.sleep(CHECK);
            } catch (InterruptedException e) {
                break;
            }
            quiet = server.quiet() ? quiet.plus(CHECK) : Duration.ZERO;
        }
        LOG.info("no window attached and nothing working for {}: the session host ends", idle);
        end.run();
        System.exit(0);
    }

    // ------------------------------------------------------------------ the icon (slice 3c)

    /** The menu's first item: a window on this conversation; also what double-clicking the icon does. */
    static final String OPEN = "Open in Maistro";

    /** The menu's second item: end the host, as Ctrl+Shift+Q in a window does. */
    static final String STOP = "Stop";

    /**
     * What names a host's icon to the operating system, and its hidden window ({@code FindWindowW}): unique to the
     * conversation, so a check can find the icon of the host it started.
     */
    public static String iconName(String conversation) {
        return "maistro-session " + conversation;
    }

    /** What the icon says when the pointer rests on it. */
    static String tooltip(String title) {
        return "Maistro · " + (title.isBlank() ? "a new conversation" : title);
    }

    /** What the icon says when the pointer rests on it, {@code waiting} for an answer to an ask or not (slice 4b). */
    static String tooltip(String title, boolean waiting) {
        return waiting ? "Waiting for you · " + tooltip(title) : tooltip(title);
    }

    /** What the notice of {@code ask} says under its title: the tool, its first line, and the branch if on one. */
    static String noticeText(SessionState.WaitingAsk ask) {
        String detail = ask.detail().strip();
        int nl = detail.indexOf('\n');
        String first = nl < 0 ? detail : detail.substring(0, nl).strip();
        String text = "Waiting for you: " + ask.tool() + (first.isEmpty() ? "" : " · " + first);
        return SessionState.MAIN.equals(ask.strand()) ? text : text + " (on a branch)";
    }

    /**
     * The arguments that start a window on {@code conversation} with {@code launch}: what Open in Maistro starts this
     * program with; {@code onAsk}, on its waiting ask, as clicking the notice of one does.
     */
    static List<String> windowArguments(String conversation, Launch launch, boolean onAsk) {
        List<String> args = new ArrayList<>(List.of("--open=" + conversation, "--claude=" + launch.claude(),
                "--model=" + launch.model(), "--permissionMode=" + launch.permissionMode(), "--cwd=" + launch.cwd()));
        if (onAsk) {
            args.add("--openOnAsk=true");
        }
        return List.copyOf(args);
    }

    /**
     * Show this host's icon in the notification area (docs/sessions.md, <i>The icon</i>): the conversation's title on
     * it, Open in Maistro and Stop in its menu. Where there is no icon, the host runs on without one and says so.
     */
    private static Tray.Icon showIcon(Path dir, String iconResource, Launch launch, HostServer server,
                                      Path windows) {
        String conversation = dir.getFileName().toString();
        Tray.Icon icon;
        try {
            List<Tray.Item> menu = List.of(
                    new Tray.Item(OPEN, () -> openInMaistro(windows, conversation, launch, false)),
                    new Tray.Item(STOP, server::stop));
            icon = Tray.current().show(iconName(conversation), iconFile(dir, iconResource),
                    tooltip(server.state().meta().title()), menu);
        } catch (RuntimeException e) {
            LOG.warn("no notification-area icon: " + e.getMessage());
            return Tray.none(e.getMessage());
        }
        if (!icon.note().isEmpty()) {
            LOG.info("the session host's icon: {}", icon.note());
        } else {
            LOG.info("the session host's icon is in the notification area");
        }
        // The tooltip says the title, and whether an ask waits; each changes on its own, so both are kept here.
        AtomicReference<String> title = new AtomicReference<>("");
        AtomicBoolean waiting = new AtomicBoolean();
        server.onTitle(t -> {
            title.set(t);
            icon.tooltip(tooltip(t, waiting.get()));
        });
        // An ask waiting with no window attached (slice 4b): a notice, which opens the conversation on it when clicked.
        server.onAsks(
                ask -> icon.notice(tooltip(title.get()), noticeText(ask),
                        () -> openInMaistro(windows, conversation, launch, true)),
                w -> {
                    waiting.set(w);
                    icon.tooltip(tooltip(title.get(), w));
                });
        return icon;
    }

    /** The application's icon, written into the session folder for the notification area to load; null if it is not. */
    private static Path iconFile(Path dir, String iconResource) {
        Path file = dir.resolve("icon.ico");
        try (java.io.InputStream in = HostProcess.class.getResourceAsStream(iconResource)) {
            if (in == null) {
                LOG.warn("the icon {} is not on the class path; the host's icon shows Windows' own", iconResource);
                return null;
            }
            java.nio.file.Files.copy(in, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return file;
        } catch (IOException e) {
            LOG.warn("could not write the host's icon to " + file + ": " + e.getMessage());
            return null;
        }
    }

    /**
     * Open in Maistro (slice 4a): the newest window running with this launch is asked to show this conversation and
     * brought to the front ({@link WindowInbox}); with none, a window is started on it, as this program with
     * {@link #windowArguments}. With {@code onAsk} (its notice was clicked, slice 4b), on the strand holding the ask.
     */
    private static void openInMaistro(Path windows, String conversation, Launch launch, boolean onAsk) {
        java.util.Optional<HostDiscovery.Entry> told = WindowInbox.show(windows, launch, conversation, onAsk);
        if (told.isPresent()) {
            long pid = told.get().pid();
            boolean raised = Tray.current().raise(pid);
            LOG.info("asked the window running as pid {} to show {}{}", pid, conversation,
                    raised ? ", and brought it to the front" : "; it could not be brought to the front");
            return;
        }
        try {
            List<String> command = new ArrayList<>(HostCommand.current());
            command.addAll(windowArguments(conversation, launch, onAsk));
            Process p = new ProcessBuilder(command)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            p.getOutputStream().close();
            LOG.info("no window running: opened one on {} from the icon, pid {}", conversation, p.pid());
        } catch (IOException | RuntimeException e) {
            LOG.warn("could not open a window on " + conversation + " from the icon: " + e.getMessage());
        }
    }
}
