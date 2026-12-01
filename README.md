# Maistro

Claude Code with hands: an agent that drives the VexelRay apps.

A VexelRay desktop client for Claude Code. It runs the Claude Code CLI as a child process in its streaming mode and
shows the conversation beside a mind map that the agent's replies grow, with the session itself in a context stream
on the right: what it works on (its assets), its lists (objectives, tasks, decisions, ...) and its machinery (model,
cost, tokens). Each conversation runs in a session host of its own, a process that outlives the window
([docs/sessions.md](docs/sessions.md)). The layout, palette and ideas come from the design canvas, summarised in
[docs/gui-design-guide.md](docs/gui-design-guide.md). It was generated from the `vexel-desktop` template; the editor
that template starts as is gone.

Where it is going is [docs/design.md](docs/design.md): one main agent the human talks to, running a large project
through task and subtask agents, with tools that need no shell, and with memory and coordination kept in files
that can be audited.

## Run it

```
mvn compile exec:exec
```

`exec:exec` rather than `exec:java`, so native access can be enabled for Panama FFM. The window comes up where you
last left it, at 1440x900 the first time, with the panes you last had up.

Maistro needs a Claude Code CLI that is logged in. It looks for `claude.exe` on `PATH`, then for the copy the Claude
desktop app keeps under `%APPDATA%\Claude\claude-code\`, then in `~/.local/bin`. At startup it asks that CLI
(`claude auth status`); signed out, the conversation shows a card with the command that signs it in
(`<that claude.exe> auth login`, once, in a terminal) and Check again, and a message sent meanwhile is held until then.
The bundled copy is signed out until you do that, or name another with `--claude`.

```
mvn compile exec:exec "-Dapp.args=--claude=C:/path/claude.exe"   # which CLI to run
mvn compile exec:exec "-Dapp.args=--model=sonnet --cwd=C:/work"  # its model, and the folder it works in
mvn compile exec:exec "-Dapp.args=--permissionMode=acceptEdits"  # default is "default": Maistro asks before anything needing approval
mvn compile exec:exec "-Dapp.args=--host=local"                  # keep the session host in the window, ending with it
mvn compile exec:exec "-Dapp.args=--open=<conversation id>"      # open on that conversation (its folder under sessions/)
mvn compile exec:exec -Dautomation=0                             # a driving socket on a free port (see Taking a screenshot)
mvn test                                                         # the agent protocol, the map, the real tree headless
```

The fork that keeps the lists current (below) is set with system properties, through `-Dapp.jvmArgs`, and a host
started by the window runs under the same ones:

```
mvn compile exec:exec "-Dapp.jvmArgs=-Dmaistro.fork=off"         # no forks in this run (lean: the other setup, measured dearer)
mvn compile exec:exec "-Dapp.jvmArgs=-Dmaistro.fork.rest=0s"     # a fork after every turn, not once the conversation rests (3m)
mvn compile exec:exec "-Dapp.jvmArgs=-Dmaistro.fork.every=2"     # at most 2 turns without one before one runs at once (4)
mvn compile exec:exec "-Dapp.jvmArgs=-Dmaistro.home=C:/elsewhere" # where conversations, settings and logs live (~/.maistro)
```

## A native executable

Two builds, made with GraalVM native-image (a GraalVM JDK as `JAVA_HOME`, and a Visual Studio developer prompt,
which native-image needs for `link.exe` and the icon step needs for `rc.exe`):

```
mvn -Pnative-release package -DskipTests      # vexelray-maistro/target/vexelray-maistro.exe        what ships: no console
mvn -Pnative package -DskipTests              # vexelray-maistro/target/vexelray-maistro-debug.exe  a console: prints the automation port line
```

Both carry the automation sockets, off until asked for ([Automation](#automation)), so ottermate can drive either.

This program's own native-image metadata is `vexelray-maistro/src/main/resources/META-INF/native-image/.../reachability-metadata.json`,
and it is short because almost nothing is this program's: the libraries register their own, and the processor
registers the icon. If a native run fails on something the JVM run did not (a `Missing...RegistrationError`), run it
on a JVM under `-agentlib:native-image-agent=config-output-dir=...`, do the thing that failed, and add
only the entries that name this program.

## The icon

`src/main/rc/vexelray-maistro.ico` is the application's mark, and it is one file read three ways: the window and its
taskbar button wear it (`@VexelApp(icon = Maistro.ICON)`; the pom puts it on the class path), and so does the
title bar the framework draws; the `.exe` links it (`src/main/rc/vexelray-maistro.rc`), and so Explorer, a shortcut and a
pinned button show it too. Its source is `vexelray-maistro.svg` beside it (and `-light.svg` for light taskbars): the
suite canvas's Maistro board, "App in the graph", copied from `vexelray-icons/apps/maistro/`.

A second window — a viewer, a settings window — wears the window mark, on the taskbar and in its title bar, with
nothing to write: declare it in a recipe with `windows.named(...)`, and the framework builds its tree and claims it
wearing `shell.windowMark()`. That mark is this same one unless
a `vexelray-maistro-window.ico` sits beside it, which is then found by name and registered for the native image with
the mark. The VexelRay suite's applications ship one: a band of the application's colour over its glyph, so a
second window reads as its own and is still told apart from the main one.

To change it, redraw it on the canvas, extract it into `vexelray-icons`, copy the SVGs here and render the dark one at
every size Windows asks for, 16 to 256 px, into that `.ico` — `vex-suite-common`'s `tools/Ico.java` does exactly this,
from each size's own rasterisation rather than shrinking the largest. Replace the file, and the window and the
executable change together. An `.ico` or `.png` that is missing is
a compile error; one that does not decode costs the window its mark, logged, and nothing else.

Run from `mvn exec:exec`, the process is `java.exe`, so the window and its taskbar button wear the mark but Windows
groups the button with other Java programs, and pinning it pins Java. The native executable has neither problem.

## Using it

| Keys | Does |
| --- | --- |
| Enter (in the composer) | send |
| Escape | close the list of conversations if it is open, else interrupt the agent's turn |
| Ctrl+L | put the keyboard in the composer |
| Ctrl+N | a new conversation, in a session host of its own; the one on screen goes on in its host, mid-turn or not |
| Ctrl+O | every conversation, the running ones first, then newest first; click one, or Enter, to open it (attaching to its host, or starting one on it) |
| Ctrl+B | a branch from the focused node of the map (also "Branch from here" in the context stream) |
| Ctrl+Shift+Q | stop the session host: every agent ends and the conversation is paused; Resume (in Send's place) carries it on in a new host |
| Ctrl+1 / Ctrl+2 / Ctrl+3 | show or hide the conversation, the mind map, the context stream |
| Ctrl+= / Ctrl+- / Ctrl+0 | zoom |

The first message starts Claude Code; it stays up for the conversation, and if its process ends, the next message
starts it again with `--resume`, so the conversation carries on. Each tool the agent runs is a turn of its own,
in teal, that ends with the first line of its result. The agent is asked (in its system prompt) to end a reply with
a `maistro-map` block; Maistro strips it from the transcript, adds what it names to the map, and puts a chip under
the reply saying what changed. The map's nodes from the last turn are outlined in amber, and the focus is filled.

Clicking a node focuses it, and the next message starts from it: `from · <label>` shows over the composer (✕ lets
it go), and the agent is told which node and given its neighbourhood, the node and what it links to directly, as a
`maistro-map` block ahead of the message. It is used once. The agent still has the whole conversation; this says
where to look, and is not a fork.

When the agent wants to run a tool that needs approval, its tool turn waits with **Allow** and **Deny** under it,
and the status line says `waiting for you: <tool>`. Claude Code is started with `--permission-prompt-tool stdio`,
so it asks Maistro instead of refusing. Allow runs the tool as asked; Deny tells the agent not to retry and to ask
instead. A turn interrupted or a process gone while it waits leaves the ask `not answered`.

Under Allow and Deny are Claude Code's own suggestions for not being asked again, from the request's
`permission_suggestions`, each in words with its scope: `until Claude Code restarts`, `in this project, for me`,
`in this project, for everyone` or `everywhere, for me`. A scope written to a settings file is marked `(saved to
settings)`. Choosing one allows the tool and sends the suggestion back unchanged as `updatedPermissions`, and the
turn keeps a chip saying what was set up. Maistro offers only the kinds it can put into words, and makes no rule of
its own.

A **branch** is a second Claude Code session started from a node: Ctrl+B with a node focused. It is given that
node's neighbourhood (the node and what it links to directly) and nothing of the conversation, and has its own
transcript, process and cost. Its tab sits beside `Main` over the transcript, with a dot while it works, and the
composer, Escape and the permission buttons act on the strand on screen. What a branch adds to the map is
**staged**: kept in the branch, drawn outlined in teal with dashed links while the branch is on screen, and not
part of the map. **Abandon** ends its process and drops it, staged nodes and all. **Merge into main** brings it
back: a branch only adds, so a node the map has as it is stays put, an id the branch used for something else
comes in renamed as `id~<branch>` with its links following, and nothing carved comes back. The main transcript
gets a note saying what came in, and the main agent, which never saw the branch, is told with its next message
what the branch last said and what it added (the message wears `told · 1 merged branch`). A conversation
keeps its branches in its session folder, each resuming its own session when a host is started on it.

**Assets** are what the session works on, listed at the top of the context stream: type a folder, a file or a web
address and press Add, and give any of them a note. A folder does real work: it is passed to Claude Code as
`--add-dir`, so it is where the agent may change things beside its working folder. A file or a web address is a
pointer the agent is told of and reads with its tools. The host checks each against its disk and keeps one entry per
real path. One added while the agent runs reaches it when its strand is next started, with `--resume`, before the
next message. Each row says who added it.

**The lists** sit below the assets: short items under headings, at first *Objectives*, *Tasks*, *Requirements*,
*Decisions* and *Open questions*, each renamed or removed at will. Items are added, edited, ticked and taken out in
place; a heading can be added at the end. Every change is a line of the session folder's `data.jsonl`, and the lists
are those lines folded. The person's edits win: a change of the agent's or the fork's made against an older version
of what the person has since changed is refused, never applied over it. A row the agent or the fork added says so.

The main agent reaches both through its `maistro-session` tools (`assets`, `add_asset`, `remove_asset`,
`note_asset`, `data`, `change_data`). Adding or taking out a folder changes where it may work, so those two ask
first, as any tool needing approval does; the rest run without asking. Resumed, it is given the lists once, as the
start of what it knows.

**The fork** keeps the lists current without costing the main agent's context: once the conversation rests after a
turn of `Main` (three minutes with no new message, or at once after four turns without one), the host runs a
throwaway copy of the conversation that may only read and change the lists, and ends it. The lists say how many turns
are not in them yet, and a chip while a fork runs, fails or is stopped. The **keep the lists current** switch above
them turns forks off for this conversation (saved with it), and **Update now** runs one whatever the switch says.
SESSION's `lists kept` reads what the forks have cost and how many ran; each run's usage is in the session folder's
`forks.jsonl`. What it costs, measured, is in docs/sessions.md, *The fork that keeps it current*.

**Each session host shows an icon** in the notification area, "Maistro · <title>". Its menu has **Open in
Maistro**, which switches a running window to that conversation or starts one on it, and **Stop**. An ask waiting
with no window attached shows a notice from the icon, and clicking it opens the conversation on the ask.

## How it is put together

Read these in this order.

| File | What belongs in it |
| --- | --- |
| `Recipes.java` | **what this application builds.** One `@Provides` method per part; `MaistroAppWiring`, which builds them in order, is generated from it while the project compiles. A part's phase is the latest phase of anything it takes, so there is none to declare. New parts go here. |
| `Doc.java`, `Model.java` | everything the window knows, as one immutable value changed only by functions of the current value, committed through atchung's `State`: the session it folds (`session/SessionState`), and what is the window's own (the strand on screen, the node picked, the panes, the account, the saved list, the status line). |
| `Client.java`, `Fold.java` | the window's side of the session: `Client` gets a host from `HostOpener` (a process host found or started by the `OpenSessionHost` job, or one in this process), attaches to it without waiting, holds what is said until then, and sends the human's commands (what a message is sent with is worked out here), Stop and Resume; it checks the account; `Fold` turns each event the host sends into one commit to the model. |
| `Archive.java` | the conversations as the window lists them for Ctrl+O, one session folder each under `~/.maistro/sessions/<id>/` (`conversation.json`, and its host's files while one runs). The session hosts write them (`host/Keeper`), never the window; those saved before session folders (`~/.maistro/conversations/*.json`) are moved in. |
| `Ui.java` and its panes | the window: `PaneRail`, `ConversationPane`, `MapPane`, `ContextPane` (with the lists in `DataPane`). Hold no state; `show(Doc)` writes everything derived from the session. |
| `Screen.java`, `Presses.java`, `Intent.java` | the GUI thread's side: `Screen` hears the model's `Changed`, the chords' `Intent`s (its keymap declares them) and the jobs' replies; `Presses` is what each button's press or field's Enter does. |
| `Actions.java` | every command, called from `Screen` for a chord or a press. |
| `Work.java` and its jobs | slow work as messages, answered on the GUI thread: `ListConversations`, `SaveSettings`, `CheckAccount`, `OpenSessionHost`; and two sources on threads of their own, `SignInWithBrowser` (`claude auth login`, with Cancel) and `ListenForHosts` (the window's inbox, so a host's icon can switch it). |
| `Session.java` | what comes back next time (the panes), in the framework's one settings store. |
| `Motion.java` | the one tempo every widget moves at, on the framework's clock. |
| `host/` | **no `Gui`:** the session host (docs/sessions.md): a Claude Code process per strand (a `Lane`) and the tools they reach, each of their events sent as a numbered `Up` event. `HostServer` puts it on an elektro-Q conduit. By default it is a process of its own (`HostProcess`: the same program with `--session-host`, started detached through a short-lived hop so it outlives the window, found again by `HostDiscovery`'s `host.info` and `host.lock` in `~/.maistro/sessions/<id>/`, on a Unix-domain socket or loopback TCP), which `RemoteHost` finds or starts before the window opens; a window attaches only to a host started with its own launch options, and a host with no window and nothing working for ten minutes ends itself. `--host=local` keeps it in the window's process, on the in-VM transport, as the headless tests do. The host keeps the conversation on disk (`Keeper`), changes the assets and the lists for the window and the agent alike, and runs the fork that keeps the lists current (`Fork`, paced by `Pacing`, its costs in `ForkLog`). `WindowInbox` is how it asks a running window to show its conversation. Its log is `maistro-host.log`, beside the window's. |
| `session/` | **no `Gui`:** the session as one value (`SessionState`: its strands, the map, which conversation it is, its assets and lists, the fork's state as `Forking`), the fold of the host's events into it (`SessionFold`), shared by the host and every window, and its snapshot (`SessionCodec`). |
| `assets/` | **no `Gui`:** what a session works on (`Assets`, each an `Asset`: a folder, a file or a web address, with a note and who added it), each address checked against the host's disk (`AssetCheck`), and where they are changed (`AssetDesk`). |
| `data/` | **no `Gui`:** the session's lists as a log of `Change`s (`data.jsonl`, `DataFile`), folded into `SessionData` by the host and every window alike, with its versions and the rule that the person's edits win; where they are changed (`DataDesk`), and their JSON (`DataCodec`). |
| `author/` | **no `Gui`:** who made something: the person, the agent, or the fork. |
| `wire/` | **no `Gui`:** what the host and its clients say to each other, as intrabuf records: `Down` commands, `Up` events, and `Wire`'s types and registry; and `Inbox`, what a host asks a running window. |
| `agent/` | **no `Gui`:** finding the CLI, its stream-json protocol as typed events, a strict JSON reader, the process. |
| `tools/` | **no `Gui`:** the tools Maistro gives the agent, one MCP server per toolset in this process, which the CLI reaches over its own pipes: `maistro`, the read-only ones that look at the other running VexelRay applications through their automation sockets, and `maistro-fs` (`tools/files/`), which reads files and folders (`stat`, `list`, `tree`, `read`, `search`) with structured results and declared encodings, and `maistro-session` (`SessionTools`), which reads and changes the session's assets and lists, given to the fork as well. |
| `map/` | **no `Gui`:** the concept graph as a value, the `maistro-map` block format and its parser, a deterministic layout that keeps old nodes still. |
| `chat/` | **no `Gui`:** the transcript and its turns. |
| `archive/` | **no `Gui`:** a conversation as it is kept, and its JSON, written field by field, and the folder of them (`ConversationFiles`). |
| `text/Markdown.java` | **no `Gui`:** Markdown as spans, for the agent's replies. |

`Maistro.java` is the entry point and the constants, and nothing else. The application edge — input, the
clipboard, window memory, the clock, the frame loop with its wakes and its pacing, the dialogs, the command line and
the shutdown order — is `vexelray-framework`'s. `Look.java`, `Type.java` and `Landmarks.java` are the three
vocabularies: colour, size, and the names an automation script is allowed to depend on.

### Phases

A phase is a **correctness** constraint rather than a scheduling detail, and having them as a type is what makes the
constraints structural instead of remembered:

| phase | what exists by then |
| --- | --- |
| `CONFIG` | the settings store and the look — values, before there is a `Gui` to apply them to |
| `MODEL` | what the application knows, before there is anything to draw it with |
| `GUI` | the `Gui` and the clock; the theme applied and the zoom range set, before the first widget |
| `TREE` | the widgets. Buildable with no window, which is what lets a test build it with no GPU |
| `WINDOW` | the device and the window handle. Main-thread from here on |
| `ATTACH` | anything that needed the handle: chrome controls, the close gate, the driving socket |

Open `target/generated-sources/annotations/.../MaistroAppWiring.java` after a build to see which part landed where.

### Threading, in one paragraph

Every press, chord and submitted message is heard on the GUI thread, in the frame (`Presses`, `Screen`), so nothing
there waits. Slow work is a framework `@Job` (`Work` holds the messages): writing, listing and reading conversations,
saving settings, and the sign-in check, each answered by a message `Screen` hears. Starting Claude Code and writing
a strand's messages to it is the session host's, on threads of its own (in its own process, unless `--host=local`): a command is a message to the host
(`Client`), which returns at once, and the host's events come back on the conduit's receive thread, one at a time and in
the order the host made them, where `Fold` commits each. Nothing is sent to the host from that thread, so the two never
wait on each other in a circle. The GUI thread and the fold meet at `Model`, whose
compare-and-set puts concurrent changes in an order. A listener registered with `Model.onChange` fires on the
committing thread, and a widget may be built or written on the GUI thread only, so the listener sends `Changed` (a
state topic: a burst of commits is one redraw) and `Screen` redraws from `Model.doc()` in the next frame. Nothing
commits to the model while holding a lock a model listener takes.

### Spans

`Markdown.spans` is a pure function from text to `Span`s (foreground, background, underline); the conversation pane
hands an agent reply's spans to its text node each time the reply grows.

### Motion

The widgets animate only when handed a ramp, and without one they cut, so leaving the clock out costs no error,
only a stiffer window. `Motion` makes the ramps from the framework's clock; today only the status line's alert cue
uses them.

## The stack

Everything below is installed locally rather than downloaded, so `mvn install` in each of those projects has to have
happened at least once. If the build cannot resolve them, that is why.

| what | why it is here |
| --- | --- |
| `vexelray-framework-shell`, `-automation`, `-processor` | the application edge, the driving socket, and the processor that writes the wiring |
| `vexelray-gui-widget` | the widgets: `Tabs`, `TreeView`, `TextField`, `SplitPane`, `StatusBar`, `Cues` |
| `vexelray-gui-krono` | the clock: every transition and cue |
| `vexelray-gui-automation` | driving the running app the way a person does — a debugging instrument |
| `tactroller-atchung` | keyboard and pointer input onto an atchung bus (brings `atchung-core`) |
| `tactroller-clipboard` | the OS clipboard, with no input-subsystem coupling |
| `vexelray-os-*`, `tactroller-*` | picked by an OS-activated profile; exactly one activates |

## Automation

Maistro can be driven and read from outside, by a script, a macro or an agent, through the framework's two loopback
sockets: **remote control** (the keys, clicks and reads a person has) and **diagnostics** (the flight recorder, the
log, the Inspector). Both are in every build, the release one too, and both start off.

- **Switched on by hand**: the plug in the title bar opens the switches, one per socket, each with a port (blank for
  a free one).
- **Switched on at launch**, for an agent that means to: `--automation=0` (both, on a free port),
  `--automation.control=<port>`, `--automation.diagnostics=<port>`, or `VEXELRAY_AUTOMATION=0` in the environment.
- **Not there at all**: `--automation.available=none` (or `control`, or `diagnostics`), or
  `VEXELRAY_AUTOMATION_AVAILABLE` in the environment. A socket that is not available cannot be switched on by
  anything, and with neither available the plug is gone.

Whatever turned it on, **the plug's lamps say what each socket is doing**, remote control's (red) left of the plug and
diagnostics' (blue) right:

| Lamp | Means |
| --- | --- |
| none | off, and nothing has connected to it this session |
| ring | open, and nothing has connected yet |
| filled ring | open, and something is connected now |
| ring with a grey dot | open; something was connected and has gone |
| grey dot | off, after something had connected to it this session |

The plug's tooltip and the switches' window say the same in words, with the port and how many are connected.

## Taking a screenshot

Screenshots are `ottermate`'s, and only its: it photographs the running window on the application's own device, so
the picture is right about content as well as chrome. There is no `--capture` flag in this project on purpose.

```
ottermate shot out.png --launch mvn compile exec:exec -Dautomation=0
```

Say what the picture is *of* with options, and `ottermate` sets it first and stops if it cannot. Everything before
`--launch` is ottermate's; everything after it is the application's command line (on Windows, `mvn.cmd`):

```
ottermate --zoom 1.5 --dpi 2 --size 1600x900 shot big.png --launch ...   # pixels
ottermate --size 66emx20em shot smallest.png --launch ...                # the minimum, in em
```

The landmarks in `Landmarks.java` are the names a script uses: `await status.agent idle` waits for a reply to
finish, and `click composer` then `type ...` and `key ENTER` sends one. `ottermate help` lists every verb.

### Without a logged-in Claude Code

`src/test/ottermate/` holds a check that needs no login and no network. `fake-claude.cmd` stands in for the CLI
(it runs `FakeClaude.java` as a single source file, so it needs `java` on `PATH`): it answers every message with
one recorded turn (`replay-map-turn.jsonl`) whose `maistro-map` block puts three nodes on the map, and writes what
it was sent to `target/fake-claude-stdin.txt`, which is how to see what the agent is really told. `map-focus.txt`
sends a message, clicks a node, sends a second message from it, then picks another node and lets it go with ✕,
leaving its screenshots in `target/`. Copy it to check anything that needs a reply on screen.

```
ottermate --script src/test/ottermate/map-focus.txt --launch mvn.cmd compile exec:exec -Dautomation=0 "-Dapp.args=--claude=src/test/ottermate/fake-claude.cmd --host=local"
```

`fake-claude-permission.cmd` plays `replay-permission-turn.jsonl` instead, a turn that asks to run Bash and waits
for the answer (a `#await control_response` line in the replay) with two standing-permission suggestions;
`always-allow.txt` takes the first of them, and `permission.txt` allows it once and denies it
once:

```
ottermate --script src/test/ottermate/permission.txt --launch mvn.cmd compile exec:exec -Dautomation=0 "-Dapp.args=--claude=src/test/ottermate/fake-claude-permission.cmd --host=local"
```

Every stand-in answers `auth status` as signed in, except `fake-claude-signed-out.cmd`, which is signed out the first
time a Maistro asks and signed in after. `signin.txt` uses it: the sign-in card, a message held, then Check again
letting it go:

```
ottermate --script src/test/ottermate/signin.txt --launch mvn.cmd compile exec:exec -Dautomation=0 "-Dapp.args=--claude=src/test/ottermate/fake-claude-signed-out.cmd --host=local"
```

`fake-claude-login.cmd` is signed out until its `auth login` signs it in, and prints the sign-in page's address as the
real CLI does. The first `auth login` a Maistro runs waits until it is ended, as if nobody finished in the browser;
every one after signs in at once. `signin-browser.txt` uses it: Sign in, the card waiting with the link, Cancel, then
Sign in again letting the held message go:

```
ottermate --script src/test/ottermate/signin-browser.txt --launch mvn.cmd compile exec:exec -Dautomation=0 "-Dapp.args=--claude=src/test/ottermate/fake-claude-login.cmd --host=local"
```

`fake-claude-expired.cmd` says it is signed in and then answers every message as the real CLI answers one it
cannot take (`replay-not-logged-in.jsonl`, recorded): `expired.txt` checks that losing the sign-in mid-session shows
the card and keeps the message, with no red notes.

A replay can answer some messages differently: a `#when <text>` line starts the lines played instead when a message
contains `<text>`. `replay-map-turn.jsonl` answers a branch's first message (`#when You are a branch`) with a node
of its own, and `branch.txt` uses it: it starts a branch from a node, asks it something, looks at the staged map,
switches to `Main` and abandons the branch; `branch-from-composer.txt` presses Ctrl+B with a draft in the composer,
which keeps the keyboard and lets the chord through; `merge.txt` merges one instead and checks what the main agent is told. The stand-in appends to `target/fake-claude-stdin.txt` and never empties
it, one `#process` line per process, so a branch's messages land below main's.

A run under `ottermate` that ends a turn saves the conversation into your real `~/.maistro`. To keep a check
out of it, give the run a home of its own. That moves the settings and the log there too
(`target/ottermate-home/logs/`), so read the log there. `new-conversation.txt` (with `fake-claude.cmd`) and
`new-conversation-mid-turn.txt` (with `fake-claude-permission.cmd`) check Ctrl+N that way: the second presses it while
the agent waits on an ask, finds that conversation running in Ctrl+O, and opens it again to the same ask. `resume.txt`
(with `fake-claude.cmd`) opens a conversation again from Ctrl+O, and `switch.txt` (with `fake-claude.cmd`, and no
`--host=local`) has two conversations running in two host processes and switches between them. A host carrying a
conversation on from its folder starts the agent with `--resume`, which `stop-resume.txt` checks (in the host's log):

```
ottermate --script src/test/ottermate/new-conversation.txt --launch mvn.cmd compile exec:exec -Dautomation=0 "-Dapp.jvmArgs=-Dmaistro.home=C:/path/to/vexelray-maistro/target/ottermate-home" "-Dapp.args=--claude=src/test/ottermate/fake-claude.cmd --host=local"
```

The checks above pass `--host=local`, so each run starts a fresh conversation in the window's own process. Without
it, a run attaches to the session host an earlier run on the same stand-in left behind, for the ten minutes that host
waits before it ends itself. The session host as its own process is checked in two runs over one home, with
`fake-claude-slow.cmd`, whose turn takes eight seconds (a `#sleep 8000` line in `replay-slow-turn.jsonl`):
`detach-close.txt` sends a message and is ended while the turn runs, which ends the window's whole process tree but
not the host; `detach-reopen.txt`, run straight after, attaches to the same host and finds the reply that arrived
while no window was open. Read `maistro-host.log` beside the window's log for the host's side, and stop the host
afterwards (its pid is in `sessions/<id>/host.info`), or it ends itself ten minutes later:

```
ottermate --script src/test/ottermate/detach-close.txt --launch mvn.cmd compile exec:exec -Dautomation=0 "-Dapp.jvmArgs=-Dmaistro.home=C:/path/to/vexelray-maistro/target/ottermate-home-detach" "-Dapp.args=--claude=src/test/ottermate/fake-claude-slow.cmd"
ottermate --script src/test/ottermate/detach-reopen.txt --launch mvn.cmd exec:exec -Dautomation=0 "-Dapp.jvmArgs=-Dmaistro.home=C:/path/to/vexelray-maistro/target/ottermate-home-detach" "-Dapp.args=--claude=src/test/ottermate/fake-claude-slow.cmd"
```

`stop-resume.txt` (with `fake-claude.cmd`, and a home of its own) stops the host with Ctrl+Shift+Q, checks the
conversation is paused with Resume in Send's place, resumes it in a new host and sends again; the new host's log
shows the agent started with `--resume`. `host-died.txt` is the second half of a check that kills the host from
outside: start the window with `ottermate start --launch ...`, send a message, end the host's process (its pid is in
`sessions/<id>/host.info`), then run it to see the conversation paused saying the host ended unexpectedly, and
resumed. Stop the hosts a check leaves by their pid, not by name: a real one of yours may be running.

Each session host shows an icon in the notification area, "Maistro · <title>", whose menu has Open in Maistro (a window
on that conversation, started with `--open=<conversation id>`) and Stop. `ottermate` cannot reach the notification
area, so `TrayClick.java` chooses from the icon's menu by posting its hidden window the item's command:
`java --enable-native-access=ALL-UNNAMED src/test/ottermate/TrayClick.java <conversation id> find|open|stop|notice`. The check
runs `icon-start.txt` in a window started with `ottermate start` (no `--host=local`), then `TrayClick ... open`, then
`icon-opened.txt` in the new window (`ottermate --pid <its pid>`; `ottermate list` shows it), then `TrayClick ... stop`
and `icon-stopped.txt` in the first, and `TrayClick ... find`, which then says there is no icon. The conversation id
is the folder under `sessions/`. A window running asks first: with one open, Open in Maistro switches it rather than opening another
(`inbox-new.txt` makes a second conversation in it, then `TrayClick <the first's id> open` and `inbox-switched.txt`
see it back on the first, with no window started with `--open`).

An ask waiting with no window attached shows a notice from its icon, and clicking it opens the conversation on the
ask. `TrayClick <id> notice` posts that click. With `fake-claude-permission.cmd` and a home of its own,
`notice-left.txt` asks, then leaves the ask for a new conversation (the host logs "an ask waits with no window
attached"); `TrayClick <the first's id> notice` and `notice-landed.txt` see the window back on the ask, Allow and
Deny on screen. With the window stopped, the same click starts one with `--openOnAsk=true`, and `notice-landed.txt`
in it (`ottermate --pid`) sees the same. The window a host starts is not `ottermate`'s to stop: end it by its pid.

The ASSETS section is checked with `fake-claude.cmd` and a home of its own. `assets.txt` adds a folder, a file and a
web address, notes one, takes one out, is refused one that is not there, and sends a message (the host's log shows
the agent started with `--add-dir`). Stop the host (`TrayClick <id> stop`), then start a window with
`--open=<id>` and run `assets-resumed.txt`: the list came back with the new host, and an asset added after the
agent started has it started again with `--resume` before the next message ("starting strand main's Claude Code
again" in the host's log).

The session data is checked with `fake-claude.cmd`, `--host=local` and a home of its own. `data.txt` adds two tasks,
ticks one, edits the other, renames a heading, removes an empty one, adds a heading and an item under it and removes
that item, then stops the host (Ctrl+Shift+Q) and resumes: the lists come back from the session folder's
`data.jsonl`, which reads as the nine changes made. Edit, Rename and Remove are lines of each row's ⋯ menu
(`data.<h>.more`, `data.<h>.<i>.more`), which the script opens and then picks a line of by its landmark
(`menu.edit`, `menu.rename`, `menu.remove`: ottermate names each line that can be chosen; a greyed one has none).
`data-move.txt`, the same way, adds two tasks, moves the first down (`menu.move-down`), moves it to Decisions through
the "Move to" submenu (`menu.move-to`, then `menu.decisions`), and moves Objectives below Tasks; `data.jsonl` reads
as two adds, two `move_item` and one `move_heading`.
`data-undo.txt` adds two tasks, removes the first, and presses Undo (`data.undo`) twice: the line under the lists
(`data.undo.what`) names "removed" and then "added", the item comes back in its place, and `data.jsonl` reads as
three changes and two undos, a `restore_item` and a `remove_item`, each with the version it `undoes`. Then it
removes the Tasks heading with its item (the line names "the heading Tasks and its item") and undoes that: one
`restore_heading` and one `restore_item`, both undoing the same version.
`data-agent.txt`, with `fake-claude-data.cmd`, has the agent tick off a task the person added and note a decision
through `change_data` (the rows show "added by the agent"), then adds an asset, which starts the agent again with
`--resume`: the next message reaches it beginning with the lists (`target/fake-claude-stdin.txt`).
`compact.txt`, with `fake-claude-compact.cmd`, adds a task, sends a message, then `/compact`, which the stand-in
answers as Claude Code 2.1.330 does (`real-compact.jsonl`), taking a second and a half, during which the status line
says "agent: compacting the conversation"; the transcript notes "Compacted the conversation: 5,664 tokens to 2,245".
Then `/compact please fail`, which the stand-in fails as the real one did (`real-compact-failed.jsonl`), and the
transcript notes that it "could not compact the conversation (too_few_groups)". Then "after": in
`target/fake-claude-stdin.txt` only that last message begins with the lists, since a slash command is sent as typed.
`compact-real.txt` sees an automatic one from a signed-in Claude Code, with `-Dmaistro.compact=50%`,
`-Dmaistro.compact.window=60000` and `-Dmaistro.fork=off` in `-Dapp.jvmArgs` and `--model=claude-haiku-5-5`: the
third of three one-word turns starts with a compaction, noted above its reply.
`compact-setting.txt`, with `fake-claude-cost.cmd`, `--host=local` and a home of its own, types into SESSION's
"compacts at": `seventy` is refused on the status line, `70% of 200k` reads back as `70% of 200,000`, and the next
message starts the agent again ("the conversation's compaction changed" in the log), whose lines in
`target/fake-claude-stdin.txt` show `CLAUDE_AUTOCOMPACT_PCT_OVERRIDE=70`; after Stop and Resume the field still says
so. The field is below the context pane's fold, so the script brings it into view (`go`) before each click (FN-18).

The fork that keeps the lists current is checked with `fake-claude-fork.cmd`, `--host=local` and a home of its own.
A fork waits for the conversation to rest, three minutes by default, so `fork.txt`, `fork-switch.txt`,
`measure.txt` and `measure-each.txt` run with `-Dmaistro.fork.rest=0s` in `-Dapp.jvmArgs`, a fork after every turn. `fork.txt` adds a task and sends a message; after the turn the fork (the stand-in told it is a "background copy") is
refused Bash and notes a decision with `change_data`, which the lists show "added by the fork", and SESSION reads
"lists kept: $0.0123 in 1"; `forks.jsonl` has the run. `measure.txt` measures the real cost: against a signed-in
Claude Code, with `--keep-going` and `-Dmaistro.fork=same` or `lean` in `-Dapp.jvmArgs`, three short turns, each
followed by a fork; compare the two runs' `forks.jsonl`. `fork-switch.txt`, the same way, turns the switch off and
sends a message (no fork runs: SESSION still reads "-"), presses Update now (the fork's decision comes up, "$0.0123
in 1"), then stops the host and resumes: the switch comes back off, and the next turn gets no fork.
`fork-rest.txt`, with `-Dmaistro.fork.rest=5s` instead, sends two messages one after the other: the lists say "1 turn",
then "2 turns not in the lists yet", and five seconds after the second turn one fork runs for both. `measure-each.txt`
(with `-Dmaistro.fork.rest=0s`) and `measure-rest.txt` (with the default pacing) play the same six short turns against
a signed-in Claude Code, with `--keep-going`; compare their `forks.jsonl` and `data.jsonl`.

What a turn costs is checked with `fake-claude-cost.cmd`, `--host=local` and a home of its own. Claude Code's
`total_cost_usd` is what its process has spent since it started, not what the turn did; the stand-in ends a first
message at $0.01 and a second, "again", at $0.03. `cost.txt` sends both, and SESSION's `cost` reads $0.0100, then
$0.0300, not the $0.0400 the two totals add up to.

The agent's side is checked with `fake-claude-assets.cmd`, `--host=local` and a home of its own. `assets-agent.txt` has
the agent call `add_asset` through the permission prompt (the row comes up marked "agent", with its note), then
answers a Bash ask with "Allow working in src/main", which lists that folder as yours. The next message starts the
agent again with both folders as `--add-dir`; what `add_asset` answered is in `target/fake-claude-stdin.txt`.

`ottermate` kills the application when a script ends, and a script cannot close its window, so nothing that runs
at shutdown is seen in these checks.

### Playing the model by hand: the relay

A replay can only say what was written down in advance. `src/test/relay/relay-claude.cmd` is a stand-in whose
answers come from whoever is at the other end, usually an agent testing a change: Maistro talks to it as it talks
to the CLI, and every message it sends waits for that agent's `relay next`. Start Maistro on it, leave it running,
and drive both ends:

```
mvn.cmd compile exec:exec -Dautomation=0 "-Dapp.args=--claude=src/test/relay/relay-claude.cmd"
```

```
ottermate --app maistro --script ask.txt                  # the human: click composer, type, key ENTER
src/test/relay/relay next                                 # the model: prints the message, opens the turn
echo '{"app":"maistro"}' | src/test/relay/relay tool shot # calls Maistro's own tool, as the CLI would
echo '{"path":"README.md"}' | src/test/relay/relay tool maistro-fs/read  # server/tool where a name is in two
src/test/relay/relay say <<'EOF'                          # the reply, maistro-map block and all; ends the turn
...
EOF
```

`relay help` lists the rest: `text` and `think` (the turn stays open), `ask <Tool>` (a permission prompt that waits for
Allow or Deny and prints the answer), `end`, `status`, and `exit <code>` (the CLI crashing). Like the real CLI, the
stand-in does Maistro's MCP handshake when the first message arrives, so `status` shows the tools Maistro gave it,
and `tool` runs them for real over the control channel. A picture a tool returns is saved under `target/relay/images/`
to look at. What Maistro sent is in `target/relay/stdin-<pid>.txt`.

The stand-in is `RelayClaude.java`, run as a single source file with `target/classes` on the class path for
Maistro's own JSON, so compile first. It is not passed Maistro's arguments, because `cmd` would re-read the system
prompt's `<` and `>` as redirections. An interrupt ends an open turn as `error_during_execution`, which is a guess:
no real interrupted turn has been recorded yet.

## Logging

The framework configures logging for you, before anything else runs, and the defaults follow what kind of run it is:

| Run | Console | File |
| --- | --- | --- |
| a test | warnings | none |
| from your checkout (`mvn exec:exec`) | info | `target/logs/maistro.log`, debug |
| driven by `ottermate` or `-Dautomation` | debug | `…/maistro.log`, **trace**, with a probe trace beside it |
| a native image | warnings | `~/.maistro/logs/maistro.log`, info |

Write to it with a logger, not `System.out` — `Actions` does, as `vexelray-maistro.files`:

```java
private static final Log LOG = Log.of("vexelray-maistro.files");   // sibarum.probe.Log
LOG.warn("could not save {}", path, exception);               // the exception goes last; its stack reaches the file
```

`--log=debug` (or `off`) changes the level for one launch, and `-Dlog.level.vexelray-maistro.files=trace` raises one
logger. Levels, settings and the rules for what belongs at which level are in `atchung/docs/logging.md`.

## The three documents

`docs/framework-notes.md` and `docs/TODO.md` start nearly empty and are meant to be filled in as you go. See the note
at the top of the first one — it is the more important of the two. `docs/retrospective.md` is filled in at the end of
each milestone: the pass over the notes that looks for what they have in common, and the one the framework reads
first.
