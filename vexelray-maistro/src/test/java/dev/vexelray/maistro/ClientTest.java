package dev.vexelray.maistro;

import dev.vexelray.maistro.agent.AgentEvent;
import dev.vexelray.maistro.agent.AuthLogin;
import dev.vexelray.maistro.agent.Json;
import dev.vexelray.maistro.chat.Turn;
import dev.vexelray.maistro.host.Host;
import dev.vexelray.maistro.host.HostServer;
import dev.vexelray.maistro.host.Launch;
import dev.vexelray.maistro.tools.McpServer;
import dev.vexelray.maistro.tools.Toolset;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The window's side against a real session host, over the real wire (elektro-Q's in-VM transport): a command goes
 * down as a message, the host's events come back up and are folded into the model. {@link Client#sync} is the
 * barrier: once it returns, everything the host made of the commands sent before it is in the model. The host's own
 * work (starting a process) waits in a queue the test runs, so no CLI is ever looked for unless a test asks.
 */
class ClientTest {

    @TempDir
    Path home;

    private final List<Runnable> queued = new CopyOnWriteArrayList<>();
    private HostServer server;
    private Model model;
    private Client client;

    @BeforeEach
    void setUp() {
        Toolset tools = new Toolset(List.of(new McpServer("maistro", "test", List.of())), home.resolve("mcp.json"));
        server = HostServer.start("client-test-" + UUID.randomUUID(),
                new Launch(home.resolve("no-claude.exe").toString(), "", "", ""), desk -> tools, queued::add, null);
        model = new Model();
        client = Client.connect(model, server.endpoint(), home.resolve("no-claude.exe").toString());
    }

    @AfterEach
    void tearDown() {
        client.close();
        server.close();
    }

    private void runQueued() {
        List<Runnable> now = new ArrayList<>(queued);
        queued.clear();
        now.forEach(Runnable::run);
    }

    private void sync() throws InterruptedException {
        assertTrue(client.sync(), "the host answered, and its events were folded");
    }

    private void signedIn() throws InterruptedException {
        client.accountChecked(client.checkAccount().check(),
                new Doc.Account(Doc.Account.State.SIGNED_IN, "test", "", ""));
        sync();
    }

    private Host host() {
        return server.host();
    }

    private List<String> transcript() {
        return model.doc().strand(Doc.MAIN).orElseThrow().transcript().turns().stream().map(Turn::text).toList();
    }

    private Turn human(String text) {
        return model.doc().strand(Doc.MAIN).orElseThrow().transcript().turns().stream()
                .filter(t -> t.who() == Turn.Who.HUMAN && t.text().equals(text)).findFirst().orElseThrow();
    }

    private Doc.Account account() {
        return model.doc().account();
    }

    @Test
    void whatIsSaidComesBackAsTheHumansTurnsAndStartsNothingYet() throws Exception {
        signedIn();
        client.send("one");
        client.send("two");
        sync();
        assertEquals(List.of("one", "two"), transcript());
        assertEquals("one", model.doc().meta().title());
        assertEquals(2, model.doc().mind().turn());
        assertEquals(1, queued.size(), "one delivery is waiting to start the process; it has not run");
    }

    @Test
    void untilTheAccountIsKnownAMessageIsHeld() throws Exception {
        client.send("hello");
        sync();
        assertEquals(List.of(Doc.Account.HELD), human("hello").chips());
        assertEquals(Fold.WAITING_FOR_SIGN_IN, model.doc().activity());
        assertFalse(model.doc().busy(), "a held message is not a turn in progress");
        assertTrue(queued.isEmpty());

        signedIn();
        assertTrue(human("hello").chips().isEmpty(), "signed in, it goes");
        assertEquals(1, queued.size());
    }

    /** As the CLI ends a turn it could not take for want of a sign-in (real-not-logged-in.jsonl). */
    private void notLoggedIn() throws InterruptedException {
        String why = "Not logged in · Please run /login";
        host().lane(Host.MAIN).onApiError(new AgentEvent.ApiError(Host.AUTHENTICATION_FAILED, why));
        host().lane(Host.MAIN).onResult(new AgentEvent.Result(false, "success", why, "s-1", 0, 0, 0, 1,
                new AgentEvent.Usage(0, 0, 0, 0), "", Json.parse("{}")));
        sync();
    }

    @Test
    void losingTheSignInMidSessionShowsTheCardAndKeepsTheMessage() throws Exception {
        signedIn();
        client.send("hello");
        sync();
        host().lane(Host.MAIN).wrote("hello");
        notLoggedIn();
        Doc d = model.doc();
        assertEquals(Doc.Account.State.SIGNED_OUT, d.account().state());
        assertTrue(d.account().state().card());
        assertTrue(human("hello").chips().contains(Doc.Account.HELD));
        assertEquals(Fold.WAITING_FOR_SIGN_IN, d.strand(Doc.MAIN).orElseThrow().activity());
        assertEquals(List.of("hello"), transcript(), "no red notes: the card says it");
    }

    @Test
    void signingInAgainSendsTheKeptMessage() throws Exception {
        signedIn();
        client.send("hello");
        sync();
        runQueued();                               // the delivery is done with; here it finds no CLI
        host().lane(Host.MAIN).wrote("hello");     // as if it had written it
        notLoggedIn();
        signedIn();
        assertEquals(1, queued.size(), "the kept message is on its way again");
        assertFalse(human("hello").chips().contains(Doc.Account.HELD));
    }

    @Test
    void theMessageKeptIsTheOneThatFailedNotTheLastSaid() throws Exception {
        signedIn();
        client.send("one");
        client.send("two");
        sync();
        host().lane(Host.MAIN).wrote("one");
        host().lane(Host.MAIN).wrote("two");
        notLoggedIn();
        assertTrue(human("one").chips().contains(Doc.Account.HELD));
        assertFalse(human("two").chips().contains(Doc.Account.HELD));
    }

    @Test
    void anotherErrorIsStillANote() throws Exception {
        signedIn();
        host().lane(Host.MAIN).onApiError(new AgentEvent.ApiError("rate_limit", "Slow down"));
        sync();
        assertEquals(Doc.Account.State.SIGNED_IN, account().state());
        assertEquals(List.of("Slow down"), transcript());
    }

    @Test
    void aDeliveryThatFindsNoCliSaysSo() throws Exception {
        signedIn();
        client.send("one");
        sync();
        runQueued();
        sync();
        assertTrue(transcript().stream().anyMatch(t -> t.startsWith("Claude Code was not found")));
        assertTrue(model.doc().status().startsWith("Claude Code was not found"));
    }

    @Test
    void aMessageFromANodeCarriesItAndLetsTheAnchorGo() throws Exception {
        signedIn();
        host().lane(Host.MAIN).onAssistantText(new AgentEvent.AssistantText("m1",
                "```maistro-map\nnode a \"Alpha\"\nnode b \"Beta\"\nedge a b\n```", ""));
        sync();
        model.pick("a");
        client.send("Why?");
        assertEquals("", model.doc().anchor(), "let go as the message is written");
        sync();
        assertEquals(List.of("from · Alpha"), human("Why?").chips());
    }

    @Test
    void aClientAttachingLaterFoldsTheSameConversation() throws Exception {
        signedIn();
        client.send("hello");
        host().lane(Host.MAIN).onAssistantText(new AgentEvent.AssistantText("m1",
                "Hi.\n\n```maistro-map\nnode a \"Alpha\"\nfocus a\n```", ""));
        host().lane(Host.MAIN).onResult(new AgentEvent.Result(true, "success", "", "s-1", 0.5, 0, 0, 1,
                new AgentEvent.Usage(1, 2, 0, 0), "", Json.parse("{}")));
        sync();

        Model second = new Model();
        try (Client late = Client.connect(second, server.endpoint(), "")) {
            assertTrue(late.sync());
            assertEquals(model.doc().strands(), second.doc().strands());
            assertEquals(model.doc().mind().graph(), second.doc().mind().graph());
        }
    }

    // ------------------------------------------------------------------ signing in, the window's own

    @Test
    void signingInShowsItsLinkThenChecksAgain() throws Exception {
        signedIn();
        Work.SignIn s = client.signIn(AuthLogin.Method.SSO);
        assertEquals(AuthLogin.Method.SSO, s.method());
        assertEquals(Doc.Account.State.SIGNING_IN, account().state());
        assertTrue(account().state().holds(), "messages wait for the sign-in");
        assertTrue(account().state().card());
        assertEquals("signing in", account().says());
        client.signInLink(s.attempt(), "https://claude.ai/x");
        assertEquals("https://claude.ai/x", account().link());
        assertTrue(client.signInEnded(s.attempt(), false, true, ""), "signed in: ask the CLI, which says so");
    }

    @Test
    void aFailedSignInIsSignedOutWithTheClisReason() {
        Work.SignIn s = client.signIn(AuthLogin.Method.SUBSCRIPTION);
        assertFalse(client.signInEnded(s.attempt(), false, false, "Couldn't log in"));
        assertEquals(Doc.Account.State.SIGNED_OUT, account().state());
        assertEquals("Couldn't log in", account().detail());
    }

    @Test
    void cancellingIsSignedOutAtOnceAndTheRunsEndSaysNothing() {
        Work.SignIn s = client.signIn(AuthLogin.Method.SUBSCRIPTION);
        assertTrue(client.cancelSignIn());
        assertEquals(Doc.Account.State.SIGNED_OUT, account().state());
        assertEquals("", account().detail(), "a cancel is not a failure to explain");
        client.signInLink(s.attempt(), "https://claude.ai/late");
        assertEquals("", account().link());
        assertFalse(client.signInEnded(s.attempt(), true, false, ""));
        assertEquals(Doc.Account.State.SIGNED_OUT, account().state());
        assertFalse(client.cancelSignIn(), "nothing left to stop");
    }

    @Test
    void aNewerSignInOvertakesAnOlderOne() {
        Work.SignIn first = client.signIn(AuthLogin.Method.SUBSCRIPTION);
        Work.SignIn second = client.signIn(AuthLogin.Method.CONSOLE);
        assertFalse(client.signInEnded(first.attempt(), true, false, ""), "the first was stopped for the second");
        assertEquals(Doc.Account.State.SIGNING_IN, account().state());
        assertTrue(client.signInEnded(second.attempt(), false, true, ""));
    }

    @Test
    void aCheckStillOutCannotPutTheCardBackUnderASignIn() {
        Work.AccountCheck check = client.checkAccount();
        client.signIn(AuthLogin.Method.SUBSCRIPTION);
        client.accountChecked(check.check(), new Doc.Account(Doc.Account.State.SIGNED_OUT, "", "", ""));
        assertEquals(Doc.Account.State.SIGNING_IN, account().state());
    }
}
