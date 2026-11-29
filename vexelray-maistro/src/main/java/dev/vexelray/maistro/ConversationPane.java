package dev.vexelray.maistro;

import dev.vexelray.maistro.session.Strand;
import dev.vexelray.canvas.Color;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.gui.core.layout.LayoutEnums.Direction;
import dev.vexelray.gui.core.layout.LayoutEnums.Justify;
import dev.vexelray.gui.core.layout.LayoutEnums.ScrollLock;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.icons.Icon;
import dev.vexelray.gui.widget.Button;
import dev.vexelray.gui.widget.IconButton;
import dev.vexelray.gui.widget.ListView;
import dev.vexelray.gui.widget.Nodes;
import dev.vexelray.gui.widget.SelectionModel;
import dev.vexelray.maistro.agent.AuthLogin;
import dev.vexelray.maistro.archive.Summary;
import dev.vexelray.gui.widget.TextField;
import dev.vexelray.maistro.chat.Transcript;
import dev.vexelray.maistro.chat.Turn;
import dev.vexelray.maistro.map.MapProtocol;
import dev.vexelray.maistro.text.Markdown;
import sibarum.atchung.Subscription;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The conversation: the transcript, tailing as it grows, over the composer.
 *
 * <h2>One view per turn, kept</h2>
 *
 * <p>A turn's nodes are built the first time it is shown and kept, keyed by the turn's id, so a reply streaming in
 * rewrites one text node per delta rather than rebuilding the transcript. The transcript itself is the model's;
 * this holds widgets, never the conversation.
 *
 * <h2>The composer</h2>
 *
 * <p>A single-line field for now: Enter sends. The canvas's predictive composer (ghost text, Tab to accept) and the
 * daydreaming candidates under it are later slices; see docs/TODO.md.
 */
final class ConversationPane {

    private final Gui gui;
    private final Node transcript;
    private final Node root;
    private final TextField composer;
    private final Markdown.Style markup;
    private final Map<Long, TurnView> views = new HashMap<>();
    private final Node empty;
    /** Each speaker's heading colour: the human in ink, the agent in amber, a tool in teal, a note faint. */
    private final Map<Turn.Who, Color> headings = new EnumMap<>(Turn.Who.class);

    /** Over the composer while the next message starts from a node: which node, and a button to let it go. */
    private final Node from;
    private final Node fromLabel;

    /** A saved conversation's row: its title over when it was saved. */
    private static final float LIBRARY_ROW_REM = 3.25f;

    private Node strands;
    private Node strandButtons;
    private Node abandonRow;
    private final Map<String, Node> strandNodes = new java.util.LinkedHashMap<>();
    private final List<Subscription> strandPresses = new ArrayList<>();
    private List<String> strandSays = List.of();
    private volatile String shownStrand = Doc.MAIN;
    private volatile Consumer<String> showStrand = id -> { };
    private volatile Consumer<String> merge = id -> { };
    private volatile Consumer<String> abandon = id -> { };

    private ListView<Summary> list;
    private Node library;
    private Node libraryHint;
    private List<Summary> listed = List.of();
    private volatile Consumer<Summary> resume = s -> { };

    private Node signInWrap;
    private Node signInCard;
    private Node signInTitle;
    private Node signInBody;
    private Node signInCommand;
    private Node signInCommandBox;
    private Node signInDetail;
    private Node signInChoices;
    private Node signInManual;
    private Node signInWaiting;
    private Node signInLink;
    private Node signInFoot;
    private Button copy;
    private Button copyLink;
    /** The account the card last said something about, so checking again keeps the card up. */
    private volatile Doc.Account shownAccount;
    private volatile Runnable checkAccount = () -> { };
    private volatile Consumer<AuthLogin.Method> signIn = m -> { };
    private volatile Runnable cancelSignIn = () -> { };

    private volatile Consumer<String> send = text -> { };
    /** What Resume does: carry the paused conversation on in a new session host. */
    private volatile Runnable resumeHost = () -> { };
    private final IconButton sendButton;
    private final Button resumeButton;
    private volatile Answer answer = (turn, allow) -> { };

    private volatile Always always = (turn, offer) -> { };

    /** What pressing Allow or Deny under a tool turn does. */
    interface Answer {
        void answer(long turn, boolean allow);
    }

    /** What pressing one of a tool turn's standing-permission offers does: allow, and set up offer {@code offer}. */
    interface Always {
        void always(long turn, int offer);
    }

    /** What the offers under a waiting tool turn do. */
    void onAlways(Always handler) {
        this.always = handler;
    }

    /** The conversation; {@code unanchor} is pressing the ✕ on the {@code from} chip. */
    ConversationPane(Gui gui, Runnable unanchor) {
        this.gui = gui;
        this.markup = new Markdown.Style(
                gui.theme().color(Role.ACCENT),
                gui.theme().color(Role.FAINT),
                Look.EMPHASIS,
                gui.theme().color(Role.ACCENT),
                gui.theme().color(Role.DIM),
                gui.theme().color(Role.INK),
                gui.theme().color(Role.RAISED));

        headings.put(Turn.Who.HUMAN, gui.theme().color(Role.DIM));
        headings.put(Turn.Who.AGENT, gui.theme().color(Role.ACCENT));
        headings.put(Turn.Who.TOOL, Look.SETTLED);
        headings.put(Turn.Who.NOTE, gui.theme().color(Role.FAINT));

        empty = gui.text("Say what you want done. Maistro runs Claude Code, which can drive the VexelRay apps.")
                .font(Type.UI).textSize(Type.BODY).textColor(gui.theme().color(Role.FAINT))
                .wordWrap(true).width(Length.FILL);

        transcript = gui.column()
                .width(Length.FILL).height(Length.grow(1f))
                .padding(Type.GUTTER, Type.GUTTER)
                .gap(Type.GUTTER)
                .alignItems(AlignItems.STRETCH)
                .scroll(false, true)
                .scrollLock(ScrollLock.BOTTOM)
                .children(empty);
        gui.landmark(Landmarks.TRANSCRIPT, transcript);

        composer = new TextField(gui, "");
        Presses.submitted(gui, composer, this::submit);
        composer.node().width(Length.grow(1f)).font(Type.UI).textSize(Type.BODY);
        gui.landmark(Landmarks.COMPOSER, composer.node());

        sendButton = new IconButton(gui, Icon.ARROW_UP, "Send")
                .size(Type.TARGET, Type.ICON)
                .tip("Send (Enter)");
        Presses.on(gui, sendButton, () -> submit(composer.text()));
        gui.landmark(Landmarks.SEND, sendButton.node());
        resumeButton = new Button(gui, "Resume").kind(Button.Kind.PRIMARY);
        Presses.on(gui, resumeButton, () -> resumeHost.run());
        resumeButton.node().visible(false);
        gui.landmark(Landmarks.RESUME_HOST, resumeButton.node());

        Node composerRow = gui.row()
                .width(Length.FILL)
                .padding(Type.TIGHT, Type.GUTTER)
                .gap(Type.TIGHT)
                .alignItems(AlignItems.CENTER)
                .border(Length.dp(1), Look.RULE)
                .children(composer.node(), sendButton.node(), resumeButton.node());

        fromLabel = gui.text("").font(Type.MONO).textSize(Type.LABEL).textColor(gui.theme().color(Role.ACCENT));
        gui.landmark(Landmarks.COMPOSER_FROM, fromLabel);
        IconButton clear = new IconButton(gui, Icon.CLOSE, "Start from nowhere in particular")
                .size(Type.TARGET, Type.ICON)
                .tip("Start from nowhere in particular");
        Presses.on(gui, clear, unanchor);
        gui.landmark(Landmarks.COMPOSER_FROM_CLEAR, clear.node());
        from = gui.row()
                .width(Length.FILL)
                .padding(Length.dp(0), Type.GUTTER)
                .gap(Type.TIGHT)
                .alignItems(AlignItems.CENTER)
                .children(fromLabel, clear.node())
                .visible(false);

        root = gui.column()
                .width(Type.CONVERSATION).height(Length.FILL)
                .background(gui.theme().color(Role.PANEL))
                .border(Length.dp(1), Look.RULE)
                .alignItems(AlignItems.STRETCH)
                .children(header(gui, "CONVERSATION"), strandBar(), signIn(), transcript, library(), from,
                        composerRow);
        gui.landmark(Landmarks.CONVERSATION, root);
    }

    /**
     * Over the transcript while Claude Code is not signed in, or not found: what is wrong and what puts it right. Signed
     * out, that is Sign in, which opens the browser ({@code claude auth login}, with SSO and a Console account beside
     * it), and below it the same done by hand: the command, and Check again. Signing in, it is what to do in the
     * browser, the page's address for a browser that did not open, and Cancel. Not an error in the transcript, since
     * nothing has failed yet, and not in the way of the composer: a message sent meanwhile is kept until it can go.
     * Built once; {@link #showAccount} fills it.
     */
    private Node signIn() {
        signInTitle = gui.text("").font(Type.UI).textSize(Type.BODY).textColor(gui.theme().color(Role.INK))
                .wordWrap(true).width(Length.FILL);
        gui.landmark(Landmarks.SIGN_IN_TITLE, signInTitle);
        signInBody = gui.text("").font(Type.UI).textSize(Type.BODY).textColor(gui.theme().color(Role.DIM))
                .wordWrap(true).width(Length.FILL);
        signInDetail = gui.text("").font(Type.UI).textSize(Type.BODY).textColor(gui.theme().color(Role.INK))
                .wordWrap(true).width(Length.FILL);
        gui.landmark(Landmarks.SIGN_IN_DETAIL, signInDetail);

        Button browser = new Button(gui, "Sign in").kind(Button.Kind.PRIMARY);
        Presses.on(gui, browser, () -> signIn.accept(AuthLogin.Method.SUBSCRIPTION));
        gui.landmark(Landmarks.SIGN_IN_BROWSER, browser.node());
        Button sso = new Button(gui, "Use SSO").kind(Button.Kind.SECONDARY);
        Presses.on(gui, sso, () -> signIn.accept(AuthLogin.Method.SSO));
        gui.landmark(Landmarks.SIGN_IN_SSO, sso.node());
        Button console = new Button(gui, "Use a Console account").kind(Button.Kind.SECONDARY);
        Presses.on(gui, console, () -> signIn.accept(AuthLogin.Method.CONSOLE));
        gui.landmark(Landmarks.SIGN_IN_CONSOLE, console.node());
        signInChoices = gui.row().gap(Type.TIGHT).alignItems(AlignItems.CENTER)
                .children(browser.node(), sso.node(), console.node());

        signInCommand = gui.text("").font(Type.MONO).textSize(Type.CODE).textColor(gui.theme().color(Role.INK))
                .wordWrap(true).width(Length.FILL);
        signInCommandBox = codeBox(signInCommand);
        gui.landmark(Landmarks.SIGN_IN_COMMAND, signInCommand);
        Button check = new Button(gui, "Check again").kind(Button.Kind.SECONDARY);
        Presses.on(gui, check, () -> checkAccount.run());
        gui.landmark(Landmarks.SIGN_IN_CHECK, check.node());
        copy = new Button(gui, "Copy command").kind(Button.Kind.SECONDARY);
        Presses.on(gui, copy,
                () -> gui.clipboard().set(signInCommand(shownAccount == null ? "" : shownAccount.cli())));
        gui.landmark(Landmarks.SIGN_IN_COPY, copy.node());
        signInManual = gui.column()
                .width(Length.FILL)
                .gap(Type.TIGHT)
                .alignItems(AlignItems.STRETCH)
                .children(faint("Or sign in from a terminal, then press Check again:"), signInCommandBox,
                        gui.row().gap(Type.TIGHT).alignItems(AlignItems.CENTER).children(check.node(), copy.node()));

        signInLink = gui.text("").font(Type.MONO).textSize(Type.CODE).textColor(gui.theme().color(Role.INK))
                .wordWrap(true).width(Length.FILL);
        gui.landmark(Landmarks.SIGN_IN_LINK, signInLink);
        copyLink = new Button(gui, "Copy link").kind(Button.Kind.SECONDARY);
        Presses.on(gui, copyLink, () -> {
            Doc.Account a = shownAccount;
            if (a != null && !a.link().isEmpty()) {
                gui.clipboard().set(a.link());
            }
        });
        gui.landmark(Landmarks.SIGN_IN_COPY_LINK, copyLink.node());
        Button cancel = new Button(gui, "Cancel").kind(Button.Kind.SECONDARY);
        Presses.on(gui, cancel, () -> cancelSignIn.run());
        gui.landmark(Landmarks.SIGN_IN_CANCEL, cancel.node());
        signInWaiting = gui.column()
                .width(Length.FILL)
                .gap(Type.TIGHT)
                .alignItems(AlignItems.STRETCH)
                .children(faint("Browser didn't open? Open this address in it:"), codeBox(signInLink),
                        gui.row().gap(Type.TIGHT).alignItems(AlignItems.CENTER)
                                .children(copyLink.node(), cancel.node()));

        signInFoot = faint("Messages you send meanwhile are kept, and go out once it is signed in.");
        signInCard = gui.column()
                .width(Length.FILL)
                .padding(Type.GUTTER, Type.GUTTER)
                .gap(Type.TIGHT)
                .alignItems(AlignItems.STRETCH)
                .border(Length.dp(1), gui.theme().color(Role.ACCENT))
                .corner(Length.dp(6))
                .children(signInTitle, signInBody, signInDetail, signInChoices, signInWaiting, signInManual,
                        signInFoot);
        gui.landmark(Landmarks.SIGN_IN, signInCard);
        signInWrap = gui.column()
                .width(Length.FILL)
                .padding(Type.TIGHT, Type.GUTTER)
                .alignItems(AlignItems.STRETCH)
                .children(signInCard)
                .visible(false);
        return signInWrap;
    }

    /** A line of small print on the card. */
    private Node faint(String text) {
        return gui.text(text).font(Type.UI).textSize(Type.BODY).textColor(gui.theme().color(Role.FAINT))
                .wordWrap(true).width(Length.FILL);
    }

    /** {@code text}, a command or an address, on the raised ground code is shown on. */
    private Node codeBox(Node text) {
        return gui.row()
                .width(Length.FILL)
                .padding(Type.TIGHT, Type.TIGHT)
                .corner(Length.dp(4))
                .background(gui.theme().color(Role.RAISED))
                .children(text);
    }

    /** What Check again does. */
    void onCheckAccount(Runnable handler) {
        this.checkAccount = handler;
    }

    /** What Resume, in the send button's place while the conversation is paused, does. */
    void onResumeHost(Runnable handler) {
        this.resumeHost = handler;
    }

    /**
     * Whether the conversation is paused, with no session host: then Resume takes Send's place. Enter in the composer
     * still sends, and a message said while paused starts a host and waits for it.
     */
    void showConnection(Doc.Connection c) {
        sendButton.node().visible(!c.isPaused());
        resumeButton.node().visible(c.isPaused());
    }

    /** What the sign-in buttons do, given the account to sign in with, and what Cancel does. */
    void onSignIn(Consumer<AuthLogin.Method> handler, Runnable cancel) {
        this.signIn = handler;
        this.cancelSignIn = cancel;
    }

    /** Show the sign-in card for {@code a}, or hide it. */
    synchronized void showAccount(Doc.Account a) {
        boolean out = a.state() == Doc.Account.State.SIGNED_OUT;
        boolean signingIn = a.state() == Doc.Account.State.SIGNING_IN;
        boolean checking = a.state() == Doc.Account.State.CHECKING;
        boolean shown = a.state().card() || checking && shownAccount != null && shownAccount.state().card();
        signInWrap.visible(shown);
        if (checking || !shown) {
            // Checking again leaves the card as it was, so it does not blink away and back.
            return;
        }
        shownAccount = a;
        if (signingIn) {
            signInTitle.text("Finish signing in in your browser");
            signInBody.text("Claude Code opened its sign-in page in your browser. Maistro carries on by itself once"
                    + " you are done there.");
            signInLink.text(a.link().isEmpty() ? "Waiting for Claude Code to say where the page is…" : a.link());
            copyLink.node().visible(!a.link().isEmpty());
        } else {
            signInTitle.text(out ? "Claude Code isn't signed in" : "Maistro needs Claude Code");
            signInBody.text(out
                    ? "Maistro runs Claude Code as it is set up on this machine, and it is not signed in. Sign in"
                            + " once, in your browser; every copy of Claude Code here shares it."
                    : "Claude Code was not found: " + a.detail() + ".");
            signInCommand.text(out ? signInCommand(a.cli()) : "");
        }
        signInDetail.text(out && !a.detail().isEmpty() ? "Claude Code said: " + a.detail() : "");
        signInDetail.visible(out && !a.detail().isEmpty());
        signInChoices.visible(out);
        signInManual.visible(out);
        signInWaiting.visible(signingIn);
        signInFoot.visible(out || signingIn);
    }


    /** The command that signs {@code cli} in, quoted only where it must be, so it pastes into cmd and PowerShell. */
    static String signInCommand(String cli) {
        String exe = cli.isEmpty() ? "claude" : cli;
        return (exe.contains(" ") ? "& \"" + exe + "\"" : exe) + " auth login";
    }

    /**
     * One button per strand over the transcript, the one on screen filled, a working one marked with a dot, and
     * Merge and Abandon at the end while a branch is on screen. Hidden while there is only the main strand. Built
     * once; {@link #showStrands} fills it.
     */
    private Node strandBar() {
        strandButtons = gui.row().gap(Type.TIGHT).alignItems(AlignItems.CENTER);
        Button mergeButton = new Button(gui, "Merge into main").kind(Button.Kind.SECONDARY);
        Presses.on(gui, mergeButton, () -> merge.accept(shownStrand));
        gui.landmark(Landmarks.BRANCH_MERGE, mergeButton.node());
        Button abandonButton = new Button(gui, "Abandon").kind(Button.Kind.GHOST);
        Presses.on(gui, abandonButton, () -> abandon.accept(shownStrand));
        gui.landmark(Landmarks.BRANCH_ABANDON, abandonButton.node());
        abandonRow = gui.row().gap(Type.TIGHT).alignItems(AlignItems.CENTER)
                .children(mergeButton.node(), abandonButton.node());
        strands = gui.row()
                .width(Length.FILL)
                .padding(Length.dp(0), Type.GUTTER)
                .gap(Type.TIGHT)
                .alignItems(AlignItems.CENTER)
                .justify(Justify.SPACE_BETWEEN)
                .children(strandButtons, abandonRow)
                .visible(false);
        return strands;
    }

    /** What pressing a strand's button, Merge or Abandon does; the last two are handed the branch on screen. */
    void onStrands(Consumer<String> show, Consumer<String> merge, Consumer<String> abandon) {
        this.showStrand = show;
        this.merge = merge;
        this.abandon = abandon;
    }

    /** Bring the strand bar up to {@code all}, with {@code shown} on screen. Rebuilt only when what it says changes. */
    synchronized void showStrands(List<Strand> all, String shown) {
        shownStrand = shown;
        List<String> says = new ArrayList<>();
        for (Strand s : all) {
            says.add(s.id() + "|" + strandTitle(s) + "|" + s.id().equals(shown));
        }
        if (!says.equals(strandSays)) {
            // children(...) appends, so the old buttons are taken out first.
            for (Map.Entry<String, Node> e : strandNodes.entrySet()) {
                gui.clearLandmark(Landmarks.strand(e.getKey()));
                e.getValue().remove();
            }
            strandNodes.clear();
            strandPresses.forEach(Subscription::close);
            strandPresses.clear();
            for (Strand s : all) {
                String id = s.id();
                Button b = new Button(gui, strandTitle(s))
                        .kind(id.equals(shown) ? Button.Kind.PRIMARY : Button.Kind.GHOST);
                strandPresses.add(Presses.on(gui, b, () -> showStrand.accept(id)));
                gui.landmark(Landmarks.strand(id), b.node());
                strandButtons.append(b.node());
                strandNodes.put(id, b.node());
            }
            strandSays = says;
        }
        strands.visible(all.size() > 1);
        abandonRow.visible(!shown.equals(Doc.MAIN));
    }

    /** {@code Main}, or {@code Branch · <node label>}, with a dot while its agent works. */
    static String strandTitle(Strand s) {
        return (s.isMain() ? "Main" : "Branch · " + s.label()) + (s.busy() ? " •" : "");
    }

    /**
     * The saved conversations (Ctrl+O), in the transcript's place while open: newest first, each row its title and
     * when it was last saved. A click, or Enter on the selected row, resumes one. Built once; {@link #showLibrary}
     * fills it.
     */
    private Node library() {
        list = new ListView<Summary>(gui, LIBRARY_ROW_REM, this::libraryRow, SelectionModel.single());
        gui.mailbox(ListView.CLICKED, list.address(), c -> resumeRow(c.item()));
        gui.mailbox(ListView.ACTIVATED, list.address(), a -> resumeRow(a.item()));
        list.node().width(Length.FILL).height(Length.grow(1f));
        gui.landmark(Landmarks.CONVERSATIONS, list.node());
        libraryHint = gui.text("").font(Type.UI).textSize(Type.BODY).textColor(gui.theme().color(Role.FAINT))
                .wordWrap(true).width(Length.FILL);
        library = gui.column()
                .width(Length.FILL).height(Length.grow(1f))
                .padding(Type.GUTTER, Type.GUTTER)
                .gap(Type.TIGHT)
                .alignItems(AlignItems.STRETCH)
                .children(gui.text("SAVED CONVERSATIONS · click or Enter to resume · Escape to close")
                                .font(Type.MONO).textSize(Type.LABEL).textColor(gui.theme().color(Role.DIM)),
                        libraryHint, list.node())
                .visible(false);
        return library;
    }

    private Node libraryRow(Nodes n, Summary s) {
        Node row = n.column()
                .width(Length.FILL)
                .padding(Length.dp(4), Length.dp(8))
                .gap(Length.dp(2))
                .children(n.text(s.shownTitle()).font(Type.UI).textSize(Type.BODY)
                                .textColor(n.theme().color(Role.INK)),
                        n.text(s.detail(ZoneId.systemDefault())).font(Type.MONO).textSize(Type.LABEL)
                                .textColor(n.theme().color(Role.FAINT)));
        gui.landmark(Landmarks.conversationRow(s.id()), row);
        return row;
    }

    /** A saved conversation's row was clicked, or Enter pressed on it. */
    private void resumeRow(Object item) {
        if (item instanceof Summary s) {
            resume.accept(s);
        }
    }

    /** What clicking a saved conversation does. */
    void onResume(Consumer<Summary> handler) {
        this.resume = handler;
    }

    /** Show the list of saved conversations in the transcript's place, or the transcript. */
    synchronized void showLibrary(Doc.Library l) {
        library.visible(l.open());
        transcript.visible(!l.open());
        boolean nothing = !l.loading() && l.rows().isEmpty();
        libraryHint.text(l.loading() ? "Reading saved conversations…"
                : nothing ? "No saved conversations yet. One is saved each time a reply ends." : "");
        libraryHint.visible(l.open() && (l.loading() || nothing));
        if (!l.rows().equals(listed)) {
            listed = l.rows();
            list.items(listed);
            if (!listed.isEmpty()) {
                list.selection().at(listed.getFirst());
            }
        }
    }

    /** Put the keyboard in the list of saved conversations, so arrows and Enter work at once. */
    void focusLibrary() {
        gui.focus(list.node());
    }

    /** A pane's label: the mono, small, uppercase and faint, as the canvas heads every pane. */
    static Node header(Gui gui, String label) {
        return gui.row()
                .width(Length.FILL)
                .padding(Type.TIGHT, Type.GUTTER)
                .children(gui.text(label).font(Type.MONO).textSize(Type.LABEL)
                        .textColor(gui.theme().color(Role.FAINT)));
    }

    Node node() {
        return root;
    }

    /** What submitting the composer does. Handed the text, never empty. */
    void onSend(Consumer<String> handler) {
        this.send = handler;
    }

    /** What Allow and Deny under a waiting tool turn do. */
    void onAnswer(Answer handler) {
        this.answer = handler;
    }

    /** Say which node the next message starts from: its label, or empty for none. */
    void showAnchor(String label) {
        fromLabel.text(label.isEmpty() ? "" : "from · " + label);
        from.visible(!label.isEmpty());
    }

    /** Put the keyboard in the composer. */
    void focusComposer() {
        gui.focus(composer.node());
    }

    private void submit(String text) {
        String message = text.strip();
        if (message.isEmpty()) {
            return;
        }
        composer.text("");
        send.accept(message);
    }

    /**
     * Bring the widgets up to {@code t}: build a view for each turn not seen before, rewrite the ones that changed.
     * Called on the GUI thread, by {@link Screen}; synchronized anyway, since a test may call it
     * directly.
     */
    synchronized void show(Transcript t) {
        empty.visible(t.size() == 0);
        // A new conversation drops every turn, and its ids start again: views of turns that are gone go first.
        java.util.Set<Long> present = new java.util.HashSet<>();
        for (Turn turn : t.turns()) {
            present.add(turn.id());
        }
        for (java.util.Iterator<Map.Entry<Long, TurnView>> it = views.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Long, TurnView> e = it.next();
            if (!present.contains(e.getKey())) {
                e.getValue().forget();
                it.remove();
            }
        }
        boolean grew = false;
        for (Turn turn : t.turns()) {
            TurnView view = views.get(turn.id());
            if (view == null) {
                view = new TurnView(turn);
                views.put(turn.id(), view);
                transcript.append(view.root);
                grew = true;
            } else {
                view.update(turn);
            }
        }
        if (grew) {
            transcript.scrollToEdge();
        }
        List<Turn> asking = t.asking();
        if (asking.isEmpty()) {
            gui.clearLandmark(Landmarks.ASK_ALLOW);
            gui.clearLandmark(Landmarks.ASK_DENY);
            gui.clearLandmark(Landmarks.ASK_ALWAYS);
        } else {
            TurnView oldest = views.get(asking.getFirst().id());
            gui.landmark(Landmarks.ASK_ALLOW, oldest.allow.node());
            gui.landmark(Landmarks.ASK_DENY, oldest.deny.node());
            if (oldest.offerButtons.isEmpty()) {
                gui.clearLandmark(Landmarks.ASK_ALWAYS);
            } else {
                gui.landmark(Landmarks.ASK_ALWAYS, oldest.offerButtons.getFirst().node());
            }
        }
    }

    /** One turn's nodes: its heading, its body, and the chips saying what it touched. */
    private final class TurnView {

        final Node root;
        final Node heading;
        final Node body;
        final Node chips;
        /** Allow and Deny, shown while the tool waits on the human. */
        final Node ask;
        final Button allow;
        final Button deny;
        /** The standing permissions on offer, one button each, under Allow and Deny. */
        final Node offers;
        List<Button> offerButtons = List.of();
        List<String> offerLabels = List.of();
        /** Allow's and Deny's routes, for as long as the turn is on screen. */
        final List<Subscription> presses = new ArrayList<>();
        /** The offers' routes, closed whenever the offers are rebuilt. */
        final List<Subscription> offerPresses = new ArrayList<>();
        Turn shown;
        /** The chips on show, and what they say. */
        Node[] chipList = new Node[0];
        List<String> chipLabels = List.of();

        TurnView(Turn turn) {
            heading = gui.text("").font(Type.MONO).textSize(Type.LABEL);
            body = gui.text("").wordWrap(true).width(Length.FILL);
            chips = gui.row().gap(Type.TIGHT);
            long id = turn.id();
            allow = new Button(gui, "Allow").kind(Button.Kind.PRIMARY);
            deny = new Button(gui, "Deny").kind(Button.Kind.SECONDARY);
            presses.add(Presses.on(gui, allow, () -> answer.answer(id, true)));
            presses.add(Presses.on(gui, deny, () -> answer.answer(id, false)));
            gui.landmark(Landmarks.askAllow(id), allow.node());
            gui.landmark(Landmarks.askDeny(id), deny.node());
            ask = gui.row().gap(Type.TIGHT).alignItems(AlignItems.CENTER)
                    .children(allow.node(), deny.node())
                    .visible(false);
            offers = gui.column().gap(Type.TIGHT).alignItems(AlignItems.START).visible(false);
            root = gui.column().width(Length.FILL).gap(Type.TIGHT).alignItems(AlignItems.STRETCH)
                    .children(heading, body, ask, offers, chips);
            update(turn);
        }

        /** Take this turn out of the window, with the landmarks of its buttons. */
        void forget() {
            gui.clearLandmark(Landmarks.askAllow(shown.id()));
            gui.clearLandmark(Landmarks.askDeny(shown.id()));
            for (int i = 0; i < offerButtons.size(); i++) {
                gui.clearLandmark(Landmarks.askAlways(shown.id(), i));
            }
            presses.forEach(Subscription::close);
            offerPresses.forEach(Subscription::close);
            root.remove();
        }

        /** One button per offer, rebuilt only when the offers change; {@code children(...)} appends, so old go. */
        private void showOffers(Turn turn) {
            if (!turn.offers().equals(offerLabels)) {
                for (int i = 0; i < offerButtons.size(); i++) {
                    gui.clearLandmark(Landmarks.askAlways(turn.id(), i));
                    offerButtons.get(i).node().remove();
                }
                offerPresses.forEach(Subscription::close);
                offerPresses.clear();
                List<Button> made = new ArrayList<>();
                for (int i = 0; i < turn.offers().size(); i++) {
                    long id = turn.id();
                    int n = i;
                    Button b = new Button(gui, turn.offers().get(i)).kind(Button.Kind.SECONDARY);
                    offerPresses.add(Presses.on(gui, b, () -> always.always(id, n)));
                    gui.landmark(Landmarks.askAlways(id, i), b.node());
                    offers.append(b.node());
                    made.add(b);
                }
                offerButtons = List.copyOf(made);
                offerLabels = turn.offers();
            }
            offers.visible(turn.asking() && !offerButtons.isEmpty());
        }

        void update(Turn turn) {
            if (turn.equals(shown)) {
                return;
            }
            shown = turn;
            heading.text(turn.heading() + (turn.live() ? "  …" : "")).textColor(headingColour(turn));
            boolean prose = turn.who() == Turn.Who.HUMAN || turn.who() == Turn.Who.AGENT;
            // A reply still streaming may be part-way into its map block; the finished one has it stripped.
            String text = turn.who() == Turn.Who.AGENT && turn.live()
                    ? MapProtocol.parse(turn.text()).prose()
                    : turn.text();
            body.font(prose ? Type.UI : Type.MONO)
                    .textSize(prose ? Type.BODY : Type.CODE)
                    .textColor(gui.theme().color(prose ? Role.INK : Role.DIM))
                    .text(text);
            body.visible(!text.isEmpty());
            if (turn.who() == Turn.Who.AGENT) {
                body.spans(Markdown.spans(text, markup));
            }
            ask.visible(turn.asking());
            showOffers(turn);
            List<String> labels = new ArrayList<>(turn.chips());
            if (!turn.ask().chip().isEmpty()) {
                labels.add(turn.ask().chip());
            }
            if (!labels.equals(chipLabels)) {
                // children(...) appends, so the old chips are taken out first.
                for (Node old : chipList) {
                    old.remove();
                }
                chipList = chipNodes(labels);
                chipLabels = labels;
                chips.children(chipList);
            }
            chips.visible(!labels.isEmpty());
        }

        private Node[] chipNodes(List<String> labels) {
            Node[] nodes = new Node[labels.size()];
            for (int i = 0; i < nodes.length; i++) {
                nodes[i] = gui.row()
                        .padding(Length.dp(2), Length.dp(8))
                        .corner(Length.dp(4))
                        .border(Length.dp(1), Look.RULE)
                        .direction(Direction.ROW)
                        .children(gui.text(labels.get(i)).font(Type.MONO).textSize(Type.LABEL)
                                .textColor(Look.SETTLED));
            }
            return nodes;
        }

        private Color headingColour(Turn turn) {
            if (turn.failed()) {
                return gui.theme().color(Role.DANGER);
            }
            return headings.get(turn.who());
        }
    }
}
