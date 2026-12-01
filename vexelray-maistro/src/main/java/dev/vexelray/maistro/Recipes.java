package dev.vexelray.maistro;

import dev.vexelray.framework.api.Configuration;
import dev.vexelray.framework.api.Provides;
import dev.vexelray.framework.api.Setting;
import dev.vexelray.framework.shell.Appearance;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.app.AppHome;
import dev.vexelray.gui.core.app.Settings;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.widget.TitleBar;
import dev.vexelray.maistro.host.Launch;
import dev.vexelray.maistro.host.Tools;
import sibarum.atchung.Sender;


/**
 * What this application builds — one recipe per part — and nothing about when.
 *
 * <h2>The wiring is generated from this</h2>
 *
 * <p>{@code MaistroAppWiring} is written by {@code vexelray-framework-processor} while this project compiles, and
 * lands in {@code target/generated-sources/annotations}. It calls each method below once, in the phase its
 * parameters put it in: <b>a part's phase is the latest phase of anything it takes.</b> So the look, the model and
 * the session store exist before the {@code Gui} does; the window's contents wait for the {@code Gui}, its clock and
 * its title bar. There is no phase to declare and none to get wrong. Open the generated file after a build to see
 * the order.
 *
 * <p>Nothing here waits for the window itself: what happens once it exists (bringing back last time's panes) is
 * {@link Screen}, the view that hears the framework's {@code WindowOpened}. No part takes the {@code Shell}, which the
 * processor refuses.
 *
 * <p>The automation sockets are not here. They come from {@code AutomationStarter}, which {@code MaistroApp}
 * names in its {@code @VexelApp} (see {@link Maistro}).
 *
 * <h2>What is not here is the point</h2>
 *
 * <p>Opening an input backend, installing a clipboard, remembering where the window was, attaching a clock, wiring
 * the frame loop with its wakes and its pacing, parsing the command line, installing the dialogs, and closing
 * everything in the right order are all {@code vexelray-framework}'s. So is closing the parts that are
 * {@code AutoCloseable}.
 *
 * <p>Adding a part is a method here. It returns an interface when other code should be able to swap it; this
 * package's own classes may be returned as they are, because nothing outside the package could hold a call site
 * against them anyway.
 */
@Configuration
final class Recipes {

    /**
     * The look, and the smallest window this UI is still coherent in. Built from nothing the framework makes, so it
     * exists in the first phase and the framework applies it the moment it creates the {@code Gui}: "the theme is
     * applied before the first widget" is structural rather than a comment somebody has to keep obeying.
     */
    @Provides
    Appearance look() {
        return Appearance.of(Look.THEME, Length.rem(Maistro.MIN_W_EM), Length.rem(Maistro.MIN_H_EM));
    }

    /** The one authoritative state, built before the tree because every label is a view onto it. */
    @Provides
    Model model() {
        return new Model();
    }

    /** What is remembered between runs, over the framework's one settings store. */
    @Provides
    Session session(Settings settings, Model model, Sender<Work.SaveSettings> saves) {
        return new Session(settings, model, saves);
    }

    /**
     * The window's contents. Needs the {@code Gui}, its clock and its title bar, and no window — so a test can build
     * the real tree headless ({@code VexelApplication.tree}), which {@code UiTest} does.
     *
     * <p>The clock is for motion: {@link Motion} holds the tempi every widget here animates with. A change to the
     * session is committed on whichever thread made it, and a widget may be written on the GUI thread only, so a
     * commit says {@link Changed} and {@link Screen} redraws in the next frame. What is remembered for next time is
     * noted on the same thread, and written to disk by a job.
 * A list row's ⋯ menu sends a {@link ListAction} through {@code lists}, which {@link Screen} hears.
     */
    @Provides
    Ui ui(Gui gui, Model model, TitleBar titleBar, Session session, Sender<Changed> changed,
          Sender<ListAction> lists) {
        Ui ui = new Ui(gui, new Motion(gui), model, titleBar, lists);
        model.onChange(doc -> {
            changed.send(new Changed(model.version()));
            session.remember();
        });
        return ui;
    }

    /**
     * Where the window gets its session host (docs/sessions.md): the agents, a Claude Code process for each strand,
     * with the tools they reach, and the events they make. The host knows nothing of the window; the {@link Client}
     * attaches to it over an elektro-Q conduit, and everything between them is a message.
     *
     * <p>By default ({@code --host=process}) a host is a process of its own, which goes on when the window closes: the
     * newest one running under {@code ~/.maistro/sessions} with this launch is attached to, or a new one is started
     * detached, by the {@link OpenSessionHost} job, so the window opens without waiting for it. {@code --host=local}
     * runs it in this process instead, on the in-VM transport, under a name of its own so two trees built in one test
     * run never meet; it starts no process until a message is sent and the account lets it go, so a tree built
     * headless for a test never launches one. A misspelt {@code --host} is refused at startup.
     *
     * <p>Each launch option is a setting, so {@code --claude=C:/path/claude.exe}, {@code --model=opus} or
     * {@code --permissionMode=acceptEdits} on the command line changes it for one run. An empty {@code claude}
     * looks for the CLI on {@code PATH} and then in the Claude desktop app's own copy. A host found running keeps the
     * options it was started with.
     */
    @Provides
    HostOpener hosts(@Setting(value = "host", def = PROCESS) String where,
                     @Setting(value = "claude", def = "") String claude,
                     @Setting(value = "model", def = "") String agentModel,
                     @Setting(value = "permissionMode", def = "default") String permissionMode,
                     @Setting(value = "cwd", def = "") String cwd,
                     Sender<Work.OpenHost> opens) {
        Launch launch = new Launch(claude, agentModel, permissionMode, cwd);
        AppHome home = AppHome.of(Maistro.APP);
        if (where.equals(PROCESS)) {
            return new HostOpener.Processes(opens, home.file("sessions"), home.file("conversations"),
                    home.file("windows"), launch);
        }
        if (!where.equals(LOCAL)) {
            throw new IllegalArgumentException("--host=" + where + ": expected " + PROCESS + " or " + LOCAL);
        }
        return new HostOpener.InProcess(launch,
                (folder, desk) -> Tools.standard(Maistro.APP, cwd, desk, folder.resolve("mcp.json")),
                home.file("sessions"));
    }

    /** {@code --host=process}: the session host is a process of its own. */
    static final String PROCESS = "process";

    /** {@code --host=local}: the session host is in this process, and ends with it. */
    static final String LOCAL = "local";

    /**
     * The window's side of the session: it attaches to a host from {@code hosts} once the window is open
     * ({@link Screen}), sends the human's commands and folds the host's events into the model, and it checks Claude
     * Code's account, which is the machine's rather than a session's. {@code --open=<conversation id>} opens that
     * conversation rather than the newest running: what a host's icon starts a window with (Open in Maistro).
     * {@code --openOnAsk=true} shows it on its waiting ask: what a host's notice of an ask starts a window with.
     */
    @Provides
    Client client(Model model, HostOpener hosts, @Setting(value = "claude", def = "") String claude,
                  @Setting(value = "open", def = "") String open,
                  @Setting(value = "openOnAsk", def = "false") boolean openOnAsk) {
        return new Client(model, hosts, claude, open, openOnAsk);
    }

    /**
     * The conversations, one session folder each under the application's home ({@code ~/.maistro/sessions}, or under
     * {@code -Dmaistro.home}), as the window lists them for Ctrl+O. The session hosts write them, never the window;
     * those saved before session folders, in {@code conversations}, are moved in as the list is read.
     */
    @Provides
    Archive archive(Sender<Work.ListAll> lists) {
        AppHome home = AppHome.of(Maistro.APP);
        return new Archive(home.file("sessions"), home.file("conversations"), lists);
    }

    /** Every command. The chords for them, zoom's among them, are {@link Screen}'s. */
    @Provides
    Actions actions(Model model, Ui ui, Client client, Archive archive, Sender<Work.AccountCheck> checks,
                    Sender<Work.SignIn> signIns, Sender<Work.StopSignIn> stopSignIns) {
        return new Actions(model, ui, client, archive, checks, signIns, stopSignIns);
    }
}
