# Sessions: a host per conversation, its assets and its data

Agreed in outline on 2026-11-28. Slices 1 and 2 are built: the split in one process, then the host as its own process,
keeping the conversation and sending a snapshot; so is all of slice 3: Stop, paused and Resume from the window and from the host's
icon, and one host per conversation in its session folder; and all of slice 4: a running window told to show a
conversation, and the notice of an ask with nobody attached; and slice 5, the assets as the person and the agent keep them, but for the folders' say over the mutating tools,
which waits for those tools; all of slice 6, the session data as the person and the main agent keep it; and slice 7a, the fork that keeps
it current, measured. The rest is not. It sits under [design.md](design.md), whose
milestones set the order, and it changes three things the other documents assume: where an agent's process lives,
what a session is, and what the window is. When this and another document disagree, the other is fixed to match.

## Why

Today every agent is a child of Maistro's window process. Closing the window ends every agent mid-turn, and a crash
of the window is a crash of the work. Three things follow from moving the agents out:

- **The work outlives the window.** An agent keeps going while Maistro is closed, and the person can stop it without
  opening Maistro at all.
- **The window becomes a client**, attached to a session and detached from it at will, through typed messages. The
  thin client of [orchestration.md](orchestration.md) (a phone, a browser) is then the same messages over another
  transport, not a second design.
- **A session gets a definite meaning:** the host process and what it keeps on disk. The journal, blast radius and
  locks of [agent-tools.md](agent-tools.md) are each "one per session", and now say one per what.

It is also the first real test of the stack's transport-agnostic messaging: `elektroq` has moved typed messages
between processes over local, Unix-socket, TCP and UDP transports for a while, and nothing in an application has used
it yet.

On top of the host, a session keeps two lists the person and the agent share: its **assets**, and its **data**, kept
current by a background fork of the conversation so that it follows the conversation without costing it context.

## The shape

```
 window (client) ──┐                       ┌── thin client, later (through the relay)
                   │   typed messages       │
                   ▼   (elektroq)           ▼
 ┌──────────────────── session host (one per conversation) ────────────────────┐
 │  the CLI processes (strands) · toolsets (MCP) · journal · permission asks    │
 │  the conversation's event log · assets · session data · its forks            │
 │  notification-area icon: Open in Maistro, Stop                               │
 └──────────────────────────────────────────────────────────────────────────────┘
                   │
                   ▼
   ~/.maistro/sessions/<id>/   everything the host knows, so a new host can carry on
```

## The session host

**One host per conversation**, and later one per main agent with its tree of tasks. Not one per strand: a tree of
ten agents would put ten icons in the notification area. Not one for the machine: one crash would take every
conversation down, and the icon could no longer stop one of them.

**What it owns:**

- the Claude Code processes, one per strand, with the toolsets they reach over their own pipes. The toolsets must
  live here: the CLI speaks MCP only to the process that started it.
- the journal, and every other per-session record of agent-tools.md;
- the permission asks waiting for an answer;
- the conversation as an event log, which is what clients fold into what they show;
- the assets and the session data, and the forks that keep the data current.

**On disk**, under `~/.maistro/sessions/<id>/`, all of it, written as it happens: `session.json` (the strands, each
one's Claude Code session id, the working folder, the state), the event log, `data.jsonl`, and the journal. Since
slice 3c the session is kept in `conversation.json`, and since slice 5a its assets are kept there with it: one file
written whole, one codec, and the snapshot a window is sent already carries them. Everything a host knows is there, so a new host started on the folder carries on where the last left off.
Crash recovery and Resume are therefore the same path. Today's saved conversations become these folders; the archive
moves into the host.

**Started detached.** The window starts a host as a process that does not end with it, and it outlives the window.
On Windows that means outside any job object the window is in. It also means outside the window's process tree,
since `ottermate` (and anything else that ends a tree) ends every descendant: so the window starts a short-lived
*hop*, which starts the host detached and exits. The host writes `~/.maistro/sessions/<id>/host.info` (`key=value`:
its pid, when it started, the address it listens on, and the launch it was started with) and holds `host.lock`
locked while it runs, as the automation sockets do (framework-notes FN-13); a window opened later reads them to find
every running session. A lock is the operating system's word that the process lives, which a pid is not once
Windows reuses it.

**It needs no window.** It draws nothing. Its one visible part is its icon.

## Clients and the messages

A client attaches to a host, gets a snapshot, and then hears every change as it happens. Several clients may be
attached at once: two windows, or a window and a thin client.

**Down, client to host:** say (a message to a strand), interrupt, answer (an ask: allow, deny, or allow and keep the
CLI's standing rule), branch, merge, abandon, stop, and changes to the assets and the data. **Up, host to client:**
the snapshot on attach, then events, each with a sequence number: a turn added or changed, a strand's activity, an
ask opened or settled, the account lost, the assets or data changed, the host stopping.

**Snapshot, then events, then reattach from a number.** A client that loses the host and finds it again gives the
last number it saw and gets what it missed, or a fresh snapshot if the host has let that much go.

**What is folded where.** The host keeps the log; each client folds it into what it shows, with the same pure code
(`chat/`, `map/`, and since slice 2b `session/SessionFold`, which the host folds its own log with too), so a
thin client builds the same map from the same events. The model of the window keeps its
shape for a conversation, and gains one thing: each conversation's connection, *starting*, *attached*, *paused* or
*gone*.

**The transport is elektroq's**, by the stack's own rule that crossing a lane already has the semantics of crossing
a wire (vexelray-framework, architecture.md, *What may cross a lane*): message types are records whose codecs are
generated, so nothing reflects and a native image needs no configuration. The local transport for the first slice,
the Unix-domain socket transport between processes on one machine (Windows has had `AF_UNIX` since 1803), and TCP
through the relay later. Only the transport changes between them.

**Signing in stays the window's.** The CLI's credentials are shared by every copy on the machine, so the window's
check and its sign-in card stand. A host reports a lost sign-in as an event, and holds the message that failed. The window tells the host whether
the account holds messages back (`AccountState`) whenever it changes; the host does the holding and the letting go.

## Paused and Resume

A conversation is in one of four states, which the conversation list and the status line show:

| State | Means | The way on |
| --- | --- | --- |
| starting | a host is being started or attached to | — |
| attached | a host is running and this window hears it | Stop |
| paused | no host is running; the folder holds everything | Resume |
| ended | the person ended the conversation; kept to read and resume | Resume |

**Stop**, from the icon or from the window, ends the host: its CLI processes are ended, an open turn is ended as
interrupted, and the asks waiting are dropped and recorded as such. The window sees the host go and shows the
conversation as paused, with Resume where the composer's send is.

**Resume** starts a new host on the folder. It resumes each strand's Claude Code session (`--resume <id>`, as Maistro
does today), and a message said while paused waits, held, and goes when the host is attached, as a message said while
signed out does.

**A host that dies** is found by its pid: the discovery file names a process that is gone. It is shown as paused
with the reason, and Resume is the way on, the same as after Stop.

## The icon

One icon per host, where the taskbar keeps them (the notification area on Windows; a process with no window has no
taskbar button). Its tooltip is the conversation's title and state. Its menu:

- **Open in Maistro**: starts Maistro if it is not running, and shows this conversation.
- **Stop**: as above.

**An ask with nobody attached** waits, as the CLI does, and the icon says so with a notice; clicking it opens the
conversation on the ask. Answering from the menu could come later; it would need the ask shown somewhere it can be
read first.

The framework's icon (vexelray-os `Win32Tray`, `BackgroundRun.MenuItem`) belongs to a background run's window, and
a process with no window has none, so the host's icon is Maistro's own, in its OS modules (framework-notes FN-16).

## Assets

A session's assets are what it works on: folders, files, and other resources (a URL, a running VexelRay
application, a git repository). The person changes the list at any time, in the window; the agent changes it through
its tools. Each entry has a kind, an address, an optional note, and who added it.

- **A folder does real work.** It is passed to each strand's CLI as `--add-dir`, and it is one of the folders
  agent-tools.md lets the mutating tools write in, beside the working folder. So the list of assets is also the
  list of where the agent may change things.
- **The rest are pointers, not content.** The agent sees the list and reads what it needs with its tools, so an asset
  costs a line of context, not a file's worth.
- **A change reaches the agent at its next turn.** A folder added while a CLI is running is given to it when the
  strand is next started; until then its tools can already write there.

## Session data

Lists of short free-text items, each list under a heading the person names: *Objectives*, *Tasks*, *Requirements*,
*Decisions*, *Open questions*, offered at first and each one renamed or removed at will. It is the session's current
state in a form a person reads at a glance and the agent reads when it needs to.

**Kept as a log.** Every change is a line in `data.jsonl`: add, edit, remove or move an item; add, rename, remove or
move a heading. Each line has who made it (the person, the agent, or the fork) and the version it was made against.
The current lists are the log folded, so every change can be seen and undone.

**The person's edits win.** A change is made against a version. One that touches an item someone else has changed
since that version is dropped and reported, not applied over the other. In practice that is the fork losing to the
person: the fork never undoes what the person just did. It is the same rule `expect_sha256` holds a file write to.

### Undo

An undo is a change like any other, made by the person and appended to the log, which only grows. It is the change
that reverses an earlier one, worked out as that one is applied, from the lists just before it: an add is undone by a
remove, an edit, tick, rename or move by one back to what was there, and a removal by `restore_item` or
`restore_heading`, which put it back with its own id, in its place, ticked as it was, and (for an item) as the one
who added it. Only an undo makes a restore, so the agent's `change_data` does not offer them. The line names the
version it undoes (`"undoes": 7`).

A heading is removed with its items (the agent's removal is refused if someone else changed one of them since the
version it read). Its undo is several lines, each naming the same version: `restore_heading`, then a `restore_item`
for each item, in order. The first takes the change off the stack and leaves it in `SessionData.undoing`, which
lets the rest follow it until any other change is made; the host makes them one after another under its lock.

What can be undone is a stack, `SessionData.undoable`: each change applied goes on top with its reverse, an undo takes
the top off, and an undo of anything but the top is refused. So Undo walks back one change at a time, whoever made
it: the person's, the agent's, or a bad one of the fork's. Since everything above the top has been undone already,
what an undo puts back is exactly as it was. The stack is folded from the log like the rest, so the window and the
host agree on it without asking, and it is kept fifty deep (`UNDO_DEPTH`); the snapshot carries it. Undoing an undo
(a redo) is not offered.

In the window, an Undo line under the lists names what it would undo ("removed "Fix the build"", with "(the agent)"
when it was not yours) and is hidden while there is nothing. A press sends `Down.UndoData` with the version the line
named; if anything was changed since, the host undoes nothing and the status line says what Undo names now.

### The fork that keeps it current

Once the conversation rests after a turn of the main strand (*When it runs*, below), the host runs a throwaway copy
of the conversation:

```
claude -p --resume <session> --fork-session --no-session-persistence <the main strand's own options and tools>
```

- **It sees the whole conversation and can do one thing.** It is started as the main strand is, the same system
  prompt and the same tools, because those are the start of every request and so what Claude Code's prompt cache
  holds (see *What it costs*). It is kept to the data by the permission prompt instead: nothing runs without asking,
  and the host refuses every tool it asks for but `data` and `change_data`. A built-in that never asks (Claude Code's
  tool search, which loads the deferred MCP tools) runs; nothing that changes anything does. It cannot say anything to
  the person, and it leaves no session file behind.
- **Its prompt** says what the data is for, gives it the current lists with their version, and asks it to bring them
  in line with the conversation: add what was decided or asked for, mark what was done, and change nothing the
  conversation does not support.
- **It costs the main strand nothing.** The main agent's context is untouched, which is the point.
- **What it costs.** A fork reads the whole conversation again. Started as soon as the turn ends, on the same model
  and the same prompt, most of it is read from the prompt cache. Measured on 2026-11-30 (Claude Code 2.1.330, Opus
  5.5, a three-turn conversation, each fork a few calls of `data` and `change_data`): started as the strand is, a fork
  read 130,000 to 176,000 tokens from the cache, wrote about 7,000 to it, and cost $0.086 to $0.104; started lean
  (`--tools ""` and only `maistro-session`) it read 30,000 to 55,000 from the cache but wrote about 20,000 and cost
  $0.164 to $0.180, about 1.8 times as much. The main strand's own turns cost $0.011 to $0.135 each, the first the
  dearest, $0.20 for the three, so forks after every turn ($0.29) more than double a short conversation's cost. Both setups made the same, sensible changes. Each fork's usage
  is in `forks.jsonl` in the session folder; `-Dmaistro.fork=lean` (or `off`) runs the other setup (or none).
- **One at a time.** A turn that ends while a fork runs is not given a fork of its own: one more runs when the current
  one finishes, from the conversation as it is then. A fork that fails is logged and shown as a chip on the data, and
  touches nothing it had not already changed. One that runs five minutes is ended.
- **When it runs** (`host/Pacing`): once the conversation rests, not after every turn. When a turn of the main strand
  ends, a fork waits three minutes; a message to the main strand meanwhile cancels the wait, and the next turn's end
  starts it again, so a quick exchange gets one fork at its end, which reads every turn since the last. After four
  turns without one, one runs at once, so the lists are never far behind. Three minutes is inside the five minutes the
  prompt cache lasts from its last use. While turns wait, the lists say how many ("2 turns not in the lists yet, until
  the conversation rests"). Stopping the host drops the wait: the turns behind are caught up by Update now, or by the
  next turn's fork, since a host started again does not know how many there were. `-Dmaistro.fork.rest` (`90s`,
  `3m`, `0s` for after every turn) and `-Dmaistro.fork.every` change the two numbers. Measured on 2026-11-30 (Claude Code 2.1.330, Opus 5.5,
  `measure-each.txt` and `measure-rest.txt`, the same six short turns sent one after another): after every turn, six
  forks cost $0.637 together ($0.095 to $0.110 each) and made ten changes; at rest, two forks (one forced after the
  fourth turn, one three minutes after the sixth) cost $0.232 and made eight, about a third of the cost. The six turns
  themselves cost $0.25 and $0.23, so at rest the lists about double the conversation's cost, where after every turn
  they more than tripled it. The fork that
  ran three minutes after its turn read 178,852 tokens from the cache and wrote 8,415, as one run at once does, and
  cost $0.112: the cache held. Nothing was missed. The lists ended the same: the same objective, five decisions, the
  requirement and the open question about time zones, worded a little differently. The ten changes were more because
  the forks after each turn added an open question (photos with no date) and then ticked it when the next turn
  decided it; at rest, the fork saw the decision and noted only that.
- **It can be turned off** per conversation, and run on demand. A switch at the top of the lists ("keep the lists
  current") is the conversation's, saved with it (`keepLists` in `conversation.json`, format 4; an older file
  reads as on). Turned off, no fork runs after a turn, none waiting runs, and one running is ended: what it changed
  stays, the chip says it stopped, and it is counted as a run that cost nothing, because Claude Code says what a run
  cost only in its result. **Update now** runs one fork of the main strand as it last ended, switch on or off (one more
  after the one running, if one is); before the agent has answered there is nothing to copy, and the status line says
  so. `-Dmaistro.fork=off` turns forks off for a run of Maistro, and the build runs its tests with it, so only a test
  that builds a fork (`host/ForkTest`) has one; no switch turns them back on.

### How the main agent uses it

The main agent has `maistro-session` too: `data` to read the lists, and the same changes the fork makes, so it can
tick off a task itself. It is told the data exists and how to read it, not given it every turn. When a strand is
resumed, after a pause or a compaction, the data is given to it once, as the start of what it knows.

### Compaction

Claude Code compacts a strand's conversation when it fills: everything before becomes one summary. Maistro sets
when, and what the summary keeps; Claude Code alone decides how short it is (`agent/Compaction`, seen in 2.1.330):

- **When.** Each conversation has its own, in SESSION's "compacts at" field: `off`, `Claude Code's`, a share such
  as `70%`, and `of 200k` for the window the share is of. Saved with the conversation (format 5), it is taken by each
  strand's Claude Code as it next starts, so a change starts a running one again with `--resume` before its next
  message, as an asset change does. A new conversation starts from `-Dmaistro.compact` (`off` or a share) and
  `-Dmaistro.compact.window`, which a native image forwards to the host it starts. Unsaid, Claude Code's own threshold
  holds, and so do the person's own `CLAUDE_AUTOCOMPACT_PCT_OVERRIDE`, `CLAUDE_CODE_AUTO_COMPACT_WINDOW` and
  `DISABLE_AUTO_COMPACT`, which is what Maistro sets in each strand's environment. A fork ignores the share.
- **What it keeps.** The system prompt ends with a `## Compact Instructions` section, which the summary follows (a
  test line asked for in it ended every summary of `real-auto-compact.jsonl`). By default it keeps error messages,
  paths, commands, numbers, the person's words, decisions with their reasons, and what failed, and leaves the lists to
  Maistro. `-Dmaistro.compact.keep=<instructions>` replaces it for a new conversation, and `none` drops it; it is saved
  with the conversation too, and the window does not change it yet.
- **Where it falls.** An automatic compaction comes at the start of a turn, after the message that set it off and
  before the reply. While it runs, the strand's activity is "compacting the conversation". With one turn before it,
  it failed (`too_few_groups`, `real-compact-failed.jsonl`) and the turn went on as it was; the transcript notes that
  too. A compaction that worked is noted with the tokens before and after, and the next message is given the lists;
  a slash command is never given them, since Claude Code runs one only when it begins the message, so they wait for
  the message after it.

### Briefs, reports and memory

A task's brief in orchestration.md is its *Objectives* and *Requirements* by another name, and a report's
`decided` and `next` are *Decisions* and *Tasks*. When the agent tree is built, a task's brief is its session data,
written by the agent that spawned it, and its reports are made from it, rather than two forms of one thing kept in
step by hand. The memory graph (design.md, milestone *Memory*) is separate: it keeps what lasts beyond a session;
this is a session's state now.

## The window

- **The conversation list** shows each conversation's state, and the running ones first.
- **The context pane** gets its first real sections: the assets, and the session data with its headings, each list
  editable in place, the fork's changes marked as its own, and a chip when the fork is running or failed.
- **A paused conversation** reads as it was, with Resume in the composer's place.

## The framework

Three gaps, each to go in `docs/framework-notes.md` at the moment its workaround is written, as the project's rules
require:

- **elektroq has nowhere to attach in an application.** The framework ruled on 2026-11-16 that an extension is a
  component in a starter (vexelray-framework, TODO.md, *the extension seam*), and no starter for elektroq exists.
  Maistro writes the bridge as its own component, and the note proposes it as the starter.
- **No application without a window.** The host uses vexelray-os's icon directly.
- **Reading a socket is a source.** The window reads the host's messages on a `@Source`, as the Inspector's
  `LinkRows` reads its link; that is a precedent, not a gap.

## What it changes in the code

- **`Conductor` splits.** Its lanes, the CLI sessions, the toolset and the asks move into the host; what folds events
  into the `Model` stays in the window. Today's `AgentListener` callbacks, which change the model directly, become
  events sent to clients.
- **`Recipes`** gains the client part and loses the toolset; the host has wiring of its own. The model's shape gains
  each conversation's connection state.
- **Threads.** The host's CLI readers and tool threads are as they are today. The window gains one source thread per
  attached host, which commits to the model as the conductor's events do now. Nothing new runs in the frame loop.
- **The archive** moves into the host, and saved conversations become session folders.
- **The test stand-in** `src/test/relay/` is renamed before the real relay is built (design.md's open question).

## Slices, in order

1. **The split in one process.** The protocol's records and the elektroq bridge; the conductor's work moved behind
   them, host and window talking only through messages over the local transport. Every test stays headless; nothing
   visible changes. This proves the split before any process is involved.
   *Built 2026-11-28.* The host is `host/` (`Host`, its `Lane`s, `HostServer` on the in-VM transport), the records
   `wire/` (intrabuf, since elektro-Q's own records allow no lists), the window's side `Client` and `Fold`. Things
   it settled that this page did not: the host names branches; a message carries how many news items it told, so
   a merge landing while it is written is not lost; a `Turn` carries its tool call's id and its ask's id, so the
   host never needs a turn number; `Sync` is a barrier a test (and later a reattaching window) waits on; the event
   log is let go at each new or resumed conversation. The archive and the account check stayed in the window then;
   the archive moved into the host in slice 2b.
2. **The host as its own process**, over a Unix-domain socket: started detached, found by its discovery file,
   attached to, detached from. Closing the window leaves the agent working; opening it again shows where it got to.
   *2a built 2026-11-28.* `host/HostProcess` (the `--session-host` mode and its hop), `RemoteHost` (found or started,
   and waited for, before the window opens), `HostDiscovery`, `Endpoint` (`uds:`, or loopback `tcp:` where the path is
   past the 106 characters `AF_UNIX` allows on Windows, as it is under a project's `target/`), and the `Detacher` SPI
   in the OS modules (FN-15). Things it settled that this page did not: a window attaches only to a host started
   with the same launch (CLI, model, permission mode, folder), so a run on a stand-in never takes over a real
   conversation; a host with no window attached and nothing working for ten minutes ends itself, since until slice
   3 nothing else would ever end one; and `--host=local` keeps the host in the window's process, for the headless
   tests and for the UI checks that need a fresh conversation each run. The window still blocks until a new host
   is up (half a second on a JVM), and a window that loses its host only says so; both are slice 3's.
   *2b built 2026-11-28.* The session's state and its fold moved out of the window into `session/` (`SessionState`,
   `SessionFold`, `SessionCodec`), and the host folds its own events with the same code the window does, so the two
   agree on the session by construction; `Doc` keeps only what is the window's (which strand it shows, the node
   picked, panes, account, status). A window attaching from nothing is sent one `Up.Snapshot` (the session, live
   state and open asks included) and then live events; the host keeps only the last thousand events, for slice 3's
   reattach from a number. The host writes the conversation (`host/Keeper`) each time the session comes to rest and
   once more as it ends, on a writer thread of its own; the window only lists and reads them. Things it settled
   that this page did not: saved conversations stay `~/.maistro/conversations/<id>.json`, in the same format, until
   slice 3 gives each conversation a host of its own and its folder (a host still carries several conversations in a
   row, Ctrl+N and Resume switching inside it); and a new conversation is named by the host (`Restarted` carries its
   id), so the host and every window file it alike.
3. **Stop, paused and Resume**, from the window and from the icon, and a host that died found and shown as paused.
   Split in three, in this order:
   *3a built 2026-11-28: the connection's life, in the window.* The window opens at once and attaches once it has a
   host: a process host is found or started by the `OpenSessionHost` job, an in-process one (`--host=local`) at
   once (`HostOpener`), and the conduit connects without being waited for. `Doc.Connection` is *starting*,
   *attached* or *paused* with why, on the status line (`status.host`); while paused, Resume takes Send's place. A
   message said while starting or paused is held, and goes once a host is attached; said while paused, it starts
   one. Stop (Ctrl+Shift+Q, `Down.Stop`) ends every agent, and the host says `Up.Stopping` before it saves and
   goes, which settles every turn in progress as interrupted and lapses every ask; a host that goes without saying
   so died, and the window says that instead. Resume starts a new host and gives it the conversation as the
   window last had it (`Down.Resume`, sent before attaching, so the snapshot is of the conversation carried on);
   each strand resumes its Claude Code session. Each connection is a `Link` in the `Client`, and only the newest
   one's events fold. What it settled that this page did not: Resume carries on from the window's own copy, not
   from the saved file, so a host that died mid-turn loses nothing the window had folded; and a host that cannot be
   started leaves the conversation paused with the reason, rather than falling back into the window's process.
   *3b built 2026-11-28: one host per conversation.* Each conversation is a folder
   `~/.maistro/sessions/<conversation id>/`, holding `conversation.json` and, while it runs, its host's files; a
   host started on a folder carries on with the conversation there (`HostServer.load`), or begins it under the
   folder's name, and its `Keeper` writes only there. Ctrl+N opens a new conversation in a host of its own and
   leaves the one on screen running, mid-turn or not; Ctrl+O lists every folder's conversation, the running ones
   first (its lock held), and picking one attaches to its host or starts one on its folder
   (`Client.openConversation`, `RemoteHost.open`). The conversations saved before folders are moved in, never over
   one already there, before a host is found and before the list is read. `Down.Restart` and `Up.Restarted` are
   gone, and the discovery protocol is `maistro-host/2`, so a host from before is not attached to. Things it
   settled that this page did not: the host saves as each message is said as well as at rest, so a conversation
   still in its first turn is listed, and a host that dies in it leaves what was asked; switching drops a message
   held for the conversation left, and says so; `Down.Resume` stays, only for Resume to hand a new host the window's
   own copy; and an in-process host (`--host=local`) writes no lock file, so the list calls it paused.
   *3c built 2026-11-29: the icon.* Each host process shows one (`HostProcess.showIcon`), through a `Tray` SPI in
   the OS modules: on Windows `WindowsTray`, `Shell_NotifyIconW` through the foreign function API, a hidden window
   of class `MaistroSessionTray` named `maistro-session <conversation id>` on a platform thread of its own running
   its message loop, the window procedure an upcall; on Linux and macOS none yet, and the host says so (FN-16). Its
   tooltip is "Maistro · <title>", kept current from the host's fold (`HostServer.onTitle`); its menu is Open in
   Maistro (also a double-click), which starts a window with `--open=<conversation id>` and the host's launch, and
   Stop, which is `HostServer.stop`, what `Down.Stop` does. It goes as the host ends, however it ends but killed.
   Things it settled that this page did not: Open in Maistro opens a second window when one is already running,
   since nothing yet tells a running window to switch; the icon's tooltip has the title but not the state, which
   the slice-4 notice will carry; and a check reaches the menu without a pointer by posting the hidden window
   `WM_COMMAND` (`src/test/ottermate/TrayClick.java`).
4. **An ask with nobody attached**: the icon's notice, and Open in Maistro landing on the ask.
   Split in two:
   *4a built 2026-11-29: a running window switches when a host asks.* Each window opens an inbox as it opens
   (`ListenForHosts`, a framework source; `host/WindowInbox`): a socket in `~/.maistro/windows/<pid>/`, said in
   `window.info` beside a held `window.lock` (`HostDiscovery.WINDOW`, the host's rule for another kind of
   process). It hears one message, `Inbox.Show(conversation)`, which the GUI thread turns into
   `Client.openConversation`. A host's Open in Maistro asks the newest window running with its launch, and starts a
   window with `--open` only when none takes it; then it brings that window to the front itself
   (`Tray.raise(pid)`: `FindWindowExW` and `SetForegroundWindow`), since the person just chose from its menu and a
   window cannot raise itself through the framework (framework-notes FN-17). Only windows on host processes have an
   inbox: an in-process host shows no icon to ask from. Not yet seen: the raise from a real click; in a check the
   choice is a posted message to a cloaked window, which Windows does not bring forward.
   *4b built 2026-11-29: the notice.* An ask opened with no window attached, or a last window leaving with an ask
   waiting, shows a notice from the icon, once for each ask (`HostServer.onAsks`, over `SessionState.waitingAsks`):
   "Waiting for you: Bash · rm -rf build", and "(on a branch)" when it is one. While any ask waits, the tooltip starts
   "Waiting for you". On Windows the notice is the icon's balloon (`NIF_INFO`), shown by Windows as a toast; clicking
   it (`NIN_BALLOONUSERCLICK` on the icon's callback) does what Open in Maistro does, with `onAsk`: `Inbox.Show`
   carries it to a running window, and a window started for it gets `--openOnAsk=true`. The window marks the doc
   landing (`Doc.landingOnAsk`), and the host's snapshot lands it (`Doc.landed`, in `Fold` on `SNAPSHOT`): the strand
   holding the first ask waiting goes on screen, so Allow and Deny are there; on the conversation already on screen
   it lands at once. Checked both ways: a window switched back from another conversation, and one started when none
   ran. Not yet seen: the toast itself, and a real click on it (a check posts the click to the icon's window); Linux
   and macOS show no notice, as they show no icon.
5. **Assets**: the list, its editing, `--add-dir`, and the folders the mutating tools may write in. Split in two:
   *5a built 2026-11-29: the list, kept by the host and edited in the window.* `assets/` holds `Asset` (a kind,
   an address, a note, who added it and when; the kinds are folder, repository, file and url, each saying whether
   it is a folder), `Assets` and `AssetCheck`. `SessionState` carries the list, folded from `Up.AssetAdded`,
   `AssetRemoved` and `AssetNoted`; the window asks with `Down.AddAsset`, `RemoveAsset` and `NoteAsset`. The host
   checks an address against its disk on a thread of its own, in order (a path on a server that has gone must not
   hold up the commands after it): a web address needs a host; a path, absolute or relative to the working folder,
   must exist and is listed by its real path, so two spellings are one asset; a folder holding `.git` is a
   repository. A refusal says why on the status line. Each change is saved at once, mid-turn or not, and a
   conversation with an asset is kept though nothing is said. Each strand's Claude Code gets every folder as
   `--add-dir` and the list in its appended system prompt; after a change, a running process is started again
   with `--resume` before the strand's next message (never mid-turn). The context pane's first section is ASSETS:
   a row each (kind, where, a remove button, the note, which a press turns into a field), and a field with Add.
   The working folder is the SESSION section's `folder`, not a row. A running VexelRay application as a kind waits
   for the milestone that drives the apps.
   *5b built 2026-11-29: the agent's side.* A `maistro-session` MCP server (`tools/SessionTools`) with `assets`
   and `note_asset`, which run without asking, and `add_asset` and `remove_asset`, which go through the permission
   prompt, since a folder widens where the agent may work. They change the list through `AssetDesk`, which the host
   is, so the agent's changes are checked, said and saved as the person's are; a change completes a future, and the
   tool waits for it (30 s at most) so the agent reads what it came to: what was listed, or why not. The agent may
   name an asset by another spelling of its path. The agent's refusals are said to it, not on the status line. The
   host makes its toolset once it exists (`Host` takes a function from its desk to the toolset). "Allow working in
   <dir>", taken on an ask, adds each folder as the person's, whatever the offer's scope. Left for agent-tools.md
   slice 2: `Assets.writable()`, the working folder and the folder assets, as where the mutating tools may write;
   until a tool writes, nothing would call it.
6. **Session data**: the log and its fold, the context pane's lists, and `maistro-session` for the main agent.
   Split in two:
   *6a built 2026-11-29: the log, the host, and the lists in the window.* `data/` holds `Change` (an op and its
   fields: add, edit, tick, remove and move an item; add, rename, remove and move a heading; who made it, the version
   it was made against, and when), `SessionData` (the fold, the same code in the host and the window), `DataFile`
   (`data.jsonl` in the session folder, one change a line, only appended to) and `DataCodec`. The fold of an empty log
   is the five headings offered at first, so a session that changes none writes nothing. An id is the version that
   made it (`i7`, `h12`). A heading is removed with its items. A change of
   anyone but the person is refused when what it touches was changed since its version by someone else; the person's
   never is. `SessionState` carries the data, folded from `Up.DataChanged`; the window asks with `Down.ChangeData`;
   the snapshot carries it whole, and a resume keeps it, since it is not in `conversation.json` but in its own log.
   The host reads the log as it starts on its folder (a log it cannot read is not written to either), and makes each
   change on the session desk, the thread the assets' changes are made on: applied, appended, then said. The first
   change makes a conversation worth keeping, as an asset does. A refusal of the person's is said on the status line.
   The context pane shows the lists after ASSETS (`DataPane`): each heading in the pane's section style with add,
   rename and remove (disabled while it has items), each item with its tick (faint while not done), its text
   (pressed, a field), "agent" when the agent added it, and remove; then a field for a new heading. Headings and
   items are kept in step by key (`Keyed`), so a field being typed in survives a change elsewhere. Who made a change
   is `Asset.By` for now. An item moves from its row's ⋯ menu (up, down, or to the end of another heading's list),
   and a heading from its own (up or down), greyed where it would not move. Undo walks the changes back one at a
   time from a line under the lists (*Undo*, above). *Undo built 2026-12-01.*
   *6b built 2026-11-29: the main agent's side.* `maistro-session` gains `data` (the lists, each heading and item
   with its id, and the version) and `change_data` (up to 50 changes, made in order as the agent's against the version
   it read; each answered applied with its id, or refused saying why, then the data after; an error only when none
   was made). Both run without asking, since they change only Maistro's own state. The host's desk is a
   `SessionDesk`, an `AssetDesk` and a `DataDesk`. The agent's system prompt says the data exists and what the two
   tools are for; it is not given the lists each turn. A process started with `--resume` (after Stop and Resume, an
   asset change, or anything else that starts a strand again) has its first message begin with the lists
   (`SessionData.prompt`: each heading and item with its id, ticked or not, and the version), once; the transcript
   keeps what the person said. The first message after Claude Code compacts the conversation begins with them too
   (its `system/compact_boundary`, recorded from 2.1.330 in `real-compact.jsonl`); a compaction in the middle of a turn
   leaves the rest of that turn without the lists, which the agent can still read with `data`. The transcript notes each
   compaction, manual or automatic, with the conversation's tokens before and after. An item's text
   wraps, and is edited or removed from its row's ⋯ menu, as a heading is renamed or removed from its own; the row keeps
   only its tick and that button beside the text (`ListAction`, heard by `Screen`).
7. **The fork**, and its measured cost. Split in two:
   *7a built 2026-11-30: the fork runs, and is measured.* `host/Fork`: after a turn of the main strand ends with a
   session id, one fork at a time (one more after it for any turns that ended meanwhile), on the host's work, started
   from `Host.agentOptions` as every strand is, with `--resume`, `--fork-session` and `--no-session-persistence`. Its
   asks are answered by a gate (only `data` and `change_data`), its `maistro-session` calls by a server of its own
   whose changes are the fork's (`Author.FORK`, which replaces `Asset.By`), every other server's by the strand's
   toolset, which answers the handshake alike. It is told its task in one message (`Fork.TASK`), and ended after its
   result or five minutes. `Up.ForkState` says it is running, done (with how many changes) or failed (with why), with
   the runs and their cost so far; `SessionState.fork` folds it, and a host carrying a conversation on starts from
   `forks.jsonl`'s totals. The lists show a chip while it runs and when it failed, its items say "added by the fork",
   and SESSION reads "lists kept: $0.0123 in 1". A fork that never started a process (no Claude Code) says why and is
   not counted. Measured as *What it costs* says; the same setup stays.
   *7b built 2026-11-30: the switch, and Update now.* `Forking.on` is the conversation's switch: `Conversation.keepLists`
   saves it (format 4), `SessionState.resumed` and `saved` carry it, the snapshot has it, the keeper saves a change
   to it alone, and a conversation with only the switch turned off is worth keeping. `Down.SetForking` turns it
   (`Up.ForkSwitched` says it turned), and `Down.RunFork` runs one now from the main lane's last session id
   (`Lane.lastSessionId`). `Fork.switchTo(false)` drops one waiting and ends the one running on a thread of its own;
   that run ends `Forking.STOPPED`. Closing a fork now waits for a run in progress to finish ending, so nothing of it
   is written into the session's folder after the host has gone (7a's fork could write `mcp.json` there after a
   test had deleted it). The lists' top row is the switch (an icon toggle, which moves when the host says it did, as
   the items' ticks do), its words and Update now (landmarks `data.fork.switch`, `data.fork.now`).

Then the rest of the tools foundation (agent-tools.md, slice 2 on), with a session meaning a host.

Each slice gets unit tests and an `ottermate` check. From slice 2, a check starts the window, closes it while a turn
runs, opens it again and looks: the same turn, finished.

## Open questions

- **Per conversation, or per main?** Per conversation now. When a main has a tree of tasks, the tasks could live in
  main's host or each in its own; the icon count says main's.
- **The fork's model and frequency.** Measured: on the same model, the same prompt costs about half what a different
  one does, and a fork costs about as much as a short turn. Run at rest (*When it runs*), six quick turns cost a
  third of what a fork after each did, and the lists ended the same. Still open: whether a cheaper model, which
  loses the cache, is cheaper still for a long conversation, and whether three minutes' rest suits a person who
  answers slowly, where most turns still get a fork of their own.
- **Two clients and one ask.** The first answer wins and the other client sees it settled; whether a second
  window should even be offered the buttons is open.
- **The local socket's safety.** A Unix-domain socket under the person's profile is reachable only by their own
  processes on Windows and elsewhere; whether a host should also check the peer's user is open.
- **How long an ended conversation's folder is kept**, which is agent-tools.md's journal retention question too.
