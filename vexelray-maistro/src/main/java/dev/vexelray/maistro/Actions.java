package dev.vexelray.maistro;

import dev.vexelray.maistro.agent.AuthLogin;
import dev.vexelray.maistro.archive.Summary;
import sibarum.atchung.Sender;

/**
 * Every command Maistro has. The chords for them are {@link Screen}'s, declared in its keymap.
 *
 * <p>Commands arrive on the GUI thread: a chord, a press, a submitted composer, each heard in the frame. So nothing here
 * waits. Talking to the agent is the {@link Client}'s, a message to the session host that never blocks the caller,
 * so a slow start of Claude Code is a slow reply rather than a frozen window. Reading the disk and asking the CLI whether it is
 * signed in are jobs' ({@link Work}): this sends the request, and {@link Screen} hands the reply back to the method
 * here that acts on it, on the GUI thread again.
 */
final class Actions {

    private final Model model;
    private final Ui ui;
    private final Client client;
    private final Archive archive;
    private final Sender<Work.AccountCheck> checks;
    private final Sender<Work.SignIn> signIns;
    private final Sender<Work.StopSignIn> stopSignIns;

    Actions(Model model, Ui ui, Client client, Archive archive, Sender<Work.AccountCheck> checks,
            Sender<Work.SignIn> signIns, Sender<Work.StopSignIn> stopSignIns) {
        this.model = model;
        this.ui = ui;
        this.client = client;
        this.archive = archive;
        this.checks = checks;
        this.signIns = signIns;
        this.stopSignIns = stopSignIns;
        ui.conversation().onSend(client::send);
        ui.conversation().onAnswer(client::answer);
        ui.conversation().onAlways(client::answerAlways);
        ui.conversation().onResume(this::resume);
        ui.conversation().onStrands(client::show, this::merge, client::abandon);
        ui.context().onBranch(this::branch);
        ui.context().onAssets(this::addAsset, client::removeAsset, client::noteAsset);
        ui.context().data().onChange(client::changeData);
        ui.context().data().onFork(client::keepListsCurrent, client::updateListsNow);
        ui.context().data().onUndo(client::undoData);
        ui.context().onCompaction(client::compactAs);
        ui.conversation().onCheckAccount(this::checkAccount);
        ui.conversation().onSignIn(this::signIn, this::cancelSignIn);
        ui.conversation().onResumeHost(this::resumeHost);
    }

    /** Add what was typed in the ASSETS section: sent, the field is emptied for the next. */
    void addAsset(String address) {
        if (client.addAsset(address)) {
            ui.context().clearAssetField();
        }
    }

    /** Ask Claude Code whether it is signed in. At startup, and on Check again; the answer is {@link CheckAccount}'s. */
    void checkAccount() {
        checks.send(client.checkAccount());
    }

    /** Sign Claude Code in, in the browser, with {@code method}: the sign-in card's buttons. */
    void signIn(AuthLogin.Method method) {
        signIns.send(client.signIn(method));
    }

    /** Stop the sign-in in progress: the card's Cancel. */
    void cancelSignIn() {
        if (client.cancelSignIn()) {
            stopSignIns.send(new Work.StopSignIn());
        }
    }

    /** A sign-in ended; signed in, ask the CLI again, which is what says so. */
    void signInEnded(Work.SignInEnded ended) {
        if (client.signInEnded(ended.attempt(), ended.stopped(), ended.signedIn(), ended.problem())) {
            checkAccount();
        }
    }

    /** Merge branch {@code id} into the main strand, or say why not. */
    void merge(String id) {
        if (!client.merge(id)) {
            ui.alert();
        }
    }

    /** Stop the session host: its agents end, and the conversation is paused until Resume. */
    void stopHost() {
        if (!client.stop()) {
            ui.alert();
        }
    }

    /** Carry on with the paused conversation in a new session host, and put the keyboard back in the composer. */
    void resumeHost() {
        if (client.resumeHost()) {
            ui.conversation().focusComposer();
        }
    }

    /** Start a branch from the focused node, and put the keyboard in the composer to say its first thing. */
    void branch() {
        if (!client.branch()) {
            ui.alert();
        } else {
            ui.conversation().focusComposer();
        }
    }

    /**
     * Start a new conversation in a host of its own. The one on screen goes on in its host, even mid-turn: nothing it
     * is doing is cut off, and Ctrl+O lists it as running.
     */
    void newConversation() {
        client.newConversation();
        ui.conversation().focusComposer();
    }

    /** Open the list of conversations, or close it if it is open. Its rows are read by a job. */
    void conversations() {
        if (model.doc().library().open()) {
            closeConversations();
            return;
        }
        model.change(d -> d.withLibrary(l -> Doc.Library.OPENING));
        ui.conversation().focusLibrary();
        archive.list();
    }

    /** The conversations' rows were read. */
    void listed(Work.Listed listed) {
        model.change(d -> d.withLibrary(l -> l.loaded(listed.rows())));
    }

    private void closeConversations() {
        model.change(d -> d.withLibrary(l -> Doc.Library.CLOSED));
        ui.conversation().focusComposer();
    }

    /**
     * A session host's icon asked this window to show {@code conversation} (Open in Maistro): it does, closing the list
     * if it is open, and puts the keyboard in the composer. The conversation on screen goes on in its host. Raising the
     * window is the host's, which has the right to just then (framework-notes FN-17). With {@code onAsk} (the host's
     * notice of an ask was clicked, slice 4b), it lands on the strand holding the ask, so Allow and Deny are on screen.
     */
    void showAsked(String conversation, boolean onAsk) {
        if (model.doc().library().open()) {
            model.change(d -> d.withLibrary(l -> Doc.Library.CLOSED));
        }
        client.openConversation(conversation, onAsk);
        ui.conversation().focusComposer();
    }

    /**
     * Show conversation {@code s}: attach to its host, or start one on its folder. The one on screen goes on in its
     * own host. Picking the one already on screen just closes the list.
     */
    void resume(Summary s) {
        if (!client.openConversation(s.id())) {
            closeConversations();
            return;
        }
        ui.conversation().focusComposer();
    }

    /** Escape: close the list of conversations if it is open, else stop the agent's turn if it has one. */
    void escape() {
        if (model.doc().library().open()) {
            closeConversations();
        } else if (model.doc().busy()) {
            client.interrupt();
        }
    }
}
