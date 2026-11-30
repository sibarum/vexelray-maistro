package dev.vexelray.maistro;

import dev.vexelray.maistro.agent.AuthLogin;
import dev.vexelray.maistro.archive.Summary;
import sibarum.atchung.Topic;

import dev.vexelray.maistro.host.Launch;
import java.nio.file.Path;
import java.util.List;

/**
 * Slow work, as messages: each request is heard by a {@code @Job} on the framework's job lane, and each reply by
 * {@link Screen} on the GUI thread. The disk and the CLI's sign-in check go here, never on the GUI thread, whose time
 * is the frame's. Signing in waits on the person in the browser, for as long as they take, so it is a source's
 * ({@link SignInWithBrowser}), on a thread of its own, rather than a job holding one of the job lane's few.
 *
 * <p>Until vexelray-gui 0.2 this was the {@code Gui}'s offload executor, handed a lambda. A job is not a closure: its
 * request and its reply are deeply immutable values, so nothing of a caller's state can be reached from the job lane.
 * A job promises no order between two requests, so where order matters (two saves of one conversation) the caller
 * sends the next when the last one's reply arrives.
 */
final class Work {

    private Work() {
    }

    /**
     * Read every conversation in the session folders under {@code sessions}, for the list (Ctrl+O), each saying
     * whether its host runs; the ones still in {@code old}, from before session folders, are moved in first.
     */
    record ListAll(Path old, Path sessions) {
        static final Topic<ListAll> TOPIC = Topic.edge(ListAll.class);
    }

    /** Every conversation, the running ones first, then newest first. */
    record Listed(List<Summary> rows) {
        static final Topic<Listed> TOPIC = Topic.edge(Listed.class);

        Listed {
            rows = List.copyOf(rows);
        }
    }

    /** Ask the CLI {@code claude} (empty: find it) whether it is signed in: the {@code check}th time of asking. */
    record AccountCheck(long check, String claude) {
        static final Topic<AccountCheck> TOPIC = Topic.edge(AccountCheck.class);
    }

    /** What the CLI said, for check {@code check}. */
    record AccountChecked(long check, Doc.Account account) {
        static final Topic<AccountChecked> TOPIC = Topic.edge(AccountChecked.class);
    }

    /**
     * Sign the CLI {@code claude} (empty: find it) in, in the browser, with {@code method}: the {@code attempt}th time
     * of asking. Heard by the {@link SignInWithBrowser} source, which runs {@code claude auth login} on a thread of its
     * own for as long as the person takes; a newer request stops the run in progress first.
     */
    record SignIn(long attempt, String claude, AuthLogin.Method method) {
        static final Topic<SignIn> TOPIC = Topic.edge(SignIn.class);
    }

    /** Stop the sign-in in progress, ending the CLI's {@code auth login}: Cancel on the card. */
    record StopSignIn() {
        static final Topic<StopSignIn> TOPIC = Topic.edge(StopSignIn.class);
    }

    /** The sign-in page for attempt {@code attempt} is at {@code url}, for a browser that did not open. */
    record SignInLink(long attempt, String url) {
        static final Topic<SignInLink> TOPIC = Topic.edge(SignInLink.class);
    }

    /**
     * Sign-in attempt {@code attempt} ended: {@code stopped} before the CLI did, or the CLI ended saying it is
     * {@code signedIn}, or not, for the reason in {@code problem}.
     */
    record SignInEnded(long attempt, boolean stopped, boolean signedIn, String problem) {
        static final Topic<SignInEnded> TOPIC = Topic.edge(SignInEnded.class);
    }


    /**
     * Find a session host for this window, or start one ({@link OpenSessionHost}): the host of {@code conversation},
     * started on its session folder under {@code sessions} if none runs it; or, {@code conversation} empty, the newest
     * running with this launch, else one on a new conversation. The saved conversations still in {@code old} are moved
     * into session folders first. The {@code attempt}th time of asking: only the newest attempt's answer counts.
     */
    record OpenHost(long attempt, Path sessions, Path old, Launch launch, String conversation) {
        static final Topic<OpenHost> TOPIC = Topic.edge(OpenHost.class);
    }

    /** Attempt {@code attempt}'s host listens at {@code endpoint}; or none could be found or started, for {@code problem}. */
    record HostOpened(long attempt, String endpoint, String problem) {
        static final Topic<HostOpened> TOPIC = Topic.edge(HostOpened.class);
    }

    /**
     * Open this window's inbox ({@link ListenForHosts}) under {@code windows}, so a session host's icon can ask it to
     * show a conversation; for as long as the window runs. Hosts started with {@code launch} ask it.
     */
    record OpenInbox(Path windows, Launch launch) {
        static final Topic<OpenInbox> TOPIC = Topic.edge(OpenInbox.class);
    }

    /** Close the inbox: no host asks this window anything more. Sent by nothing yet but shutdown, which stops it too. */
    record CloseInbox() {
        static final Topic<CloseInbox> TOPIC = Topic.edge(CloseInbox.class);
    }

    /**
     * A session host asked this window to show {@code conversation}: its icon's Open in Maistro was chosen, or, with
     * {@code onAsk}, its notice of an ask was clicked.
     */
    record ShowAsked(String conversation, boolean onAsk) {
        static final Topic<ShowAsked> TOPIC = Topic.edge(ShowAsked.class);
    }

    /** The inbox closed: stopped, or it could not listen, for {@code problem}. */
    record InboxClosed(String problem) {
        static final Topic<InboxClosed> TOPIC = Topic.edge(InboxClosed.class);
    }

    /** Write the settings store to disk: what is remembered between runs changed in memory. */
    record SaveSettings() {
        static final Topic<SaveSettings> TOPIC = Topic.edge(SaveSettings.class);
    }
}
