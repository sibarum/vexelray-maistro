package dev.vexelray.maistro;

import dev.vexelray.framework.shell.VexelApplication;


/**
 * Claude Code with hands: an agent that drives the VexelRay apps.
 *
 * <h2>What this class is</h2>
 *
 * <p>The entry point, and the constants the rest of this package reads. That is all it is, and the reason is
 * worth knowing before anything else here: <b>the application edge is the framework's.</b> Opening an input
 * backend, installing a clipboard, remembering where the window was, attaching a clock, wiring the frame loop with
 * its wakes and its pacing, installing the dialogs, parsing the command line and closing everything in the right
 * order are all done for you.
 *
 * <p>What this application builds — a Claude Code client with a mind map — is in {@link Recipes}, one
 * method per part. {@code MaistroAppWiring}, which builds those parts in order, is generated from them and from
 * the {@code @VexelApp} on {@code MaistroApp} while the project compiles — so the facts below are stated once,
 * here, and the wiring reads them.
 *
 * <pre>
 * Maistro                     a new conversation, with the panes last shown
 * Maistro &lt;frames&gt;            run a fixed number of frames and quit (a script, not a session)
 * Maistro --key=value         override a setting for this launch: --claude, --model, --permissionMode, --cwd
 * Maistro --host=local        run the session host inside this window, ending with it, not as its own process
 * Maistro --session-host=&lt;dir&gt; be the session host of &lt;dir&gt;, with no window: the window starts this
 * </pre>
 *
 * <p>A misspelled flag is refused by name with the alternatives listed, rather than a stack trace before any
 * window. Needs {@code --enable-native-access=ALL-UNNAMED}.
 *
 * <p><b>{@code MaistroApp} declares the application.</b> Its {@code starters} is everything configuring this
 * application beyond {@link Recipes}, listed rather than discovered: {@code AutomationStarter}, the automation
 * sockets, in every build, the release one included — off until the launch or the title bar's plug switches them on.
 */
public final class Maistro {

    /**
     * The application's own name: its settings directory, and its installer id (installer.json), which the build
     * checks are the same. Stable across releases; a rename lists the old one in {@link #FORMER}.
     */
    static final String APP = "maistro";

    /** The names it had before, whose settings directory moves to {@link #APP}'s on the first launch after. */
    static final String FORMER = "vexelray-maistro";

    /** The window's title. */
    static final String TITLE = "Maistro";

    /** Window size on a first run, in the engine's logical coordinates. */
    static final int W = 1440;
    static final int H = 900;

    /**
     * The mark, from the class path's root: {@code src/main/rc/vexelray-maistro.ico}, which the pom also puts there and
     * the executable links. It starts as the framework's own; replace the file, and the window, its taskbar button
     * and the {@code .exe} all change together.
     */
    static final String ICON = "/vexelray-maistro.ico";

    /**
     * The smallest this UI is still coherent at, in root ems — a floor, not the design size: the rail, the
     * conversation and the context stream at their widths ({@link Type}), and a sliver of map between them.
     *
     * <p>Named here rather than written at each use because it is read from two places that have to agree:
     * {@link Recipes#look} declares it to the framework, and a screenshot at exactly the minimum
     * ({@code ottermate --size 66emx20em shot}) is the picture that shows a panel outgrowing it.
     */
    static final float MIN_W_EM = 66;
    static final float MIN_H_EM = 20;

    /**
     * Entry point.
     *
     * <p>There is no screenshot flag here on purpose. A picture of a running window, at a chosen size, zoom and
     * density, is {@code ottermate}'s, because it photographs the application's own device and so is correct
     * about content as well as chrome. See the README, <i>Taking a screenshot</i>.
     */
    public static void main(String[] args) {
        String[] cleaned = java.util.Arrays.stream(args).filter(s -> !s.isBlank()).toArray(String[]::new);
        // A session host, or the hop that starts one, is this same program with no window (docs/sessions.md).
        if (dev.vexelray.maistro.host.HostProcess.run(APP, ICON, cleaned)) {
            return;
        }
        VexelApplication.run(new MaistroAppWiring(), cleaned);
    }

    private Maistro() {
    }
}
